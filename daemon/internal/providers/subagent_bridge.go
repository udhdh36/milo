package providers

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

// SubagentEvent describes a native subagent spawned or updated by an underlying AI CLI
// (e.g. Antigravity invoke_subagent or Claude Code Agent/Task tool).
type SubagentEvent struct {
	ExternalID           string
	Status               string // "running", "completed", "failed"
	Title                string
	Role                 string
	Provider             string
	Model                string
	Prompt               string
	IsolationBadge       string
	NativeConversationID string
	LogPath              string
	FinalText            string
	ThinkingText         string
	ProcessSteps         []proto.BotProcessStep
	ErrorText            string
	StartedAtMs          int64
	DurationMs           int64
}

// AgySubagentCall holds metadata parsed from an ACP tool_call / tool_call_update for invoke_subagent.
type AgySubagentCall struct {
	ToolCallID     string
	Title          string
	Role           string
	Prompt         string
	Model          string
	TypeName       string
	Workspace      string
	IsolationBadge string
	ToolStatus     string // raw ACP tool status ("in_progress", "completed", "failed", ...)
	ConversationID string
	LogPath        string
	ErrorText      string
}

var (
	agyCreatedSubagentJSONRe = regexp.MustCompile(`(?s)Created the following subagent:\s*(\{.*?\})`)
	agyConversationLinkRe    = regexp.MustCompile(`conversation://([A-Za-z0-9_-]+)`)
)

// ParseAgySubagentUpdate extracts native subagent spawn/status metadata when an Antigravity ACP
// update represents an invoke_subagent tool call. Returns nil for ordinary non-subagent updates.
func ParseAgySubagentUpdate(raw json.RawMessage) *AgySubagentCall {
	var u struct {
		SessionUpdate string          `json:"sessionUpdate"`
		ToolCallID    string          `json:"toolCallId"`
		Name          string          `json:"name"`
		Title         string          `json:"title"`
		Status        string          `json:"status"`
		Args          json.RawMessage `json:"args"`
		RawInput      json.RawMessage `json:"rawInput"`
		RawOutput     json.RawMessage `json:"rawOutput"`
		Output        json.RawMessage `json:"output"`
		Content       json.RawMessage `json:"content"`
	}
	if json.Unmarshal(raw, &u) != nil {
		return nil
	}
	if u.SessionUpdate != "tool_call" && u.SessionUpdate != "tool_call_update" {
		return nil
	}
	nameLower := strings.ToLower(strings.TrimSpace(u.Name))
	titleLower := strings.ToLower(strings.TrimSpace(u.Title))
	isInvokeSubagent := nameLower == "invoke_subagent" ||
		(nameLower == "" && strings.Contains(titleLower, "invoke_subagent"))
	if !isInvokeSubagent {
		return nil
	}
	if strings.TrimSpace(u.ToolCallID) == "" {
		return nil
	}

	call := &AgySubagentCall{
		ToolCallID: strings.TrimSpace(u.ToolCallID),
		ToolStatus: strings.ToLower(strings.TrimSpace(u.Status)),
	}

	argRaw := u.Args
	if len(argRaw) == 0 || string(argRaw) == "null" {
		argRaw = u.RawInput
	}
	if len(argRaw) > 0 && string(argRaw) != "null" {
		var args struct {
			Role      string `json:"Role"`
			Prompt    string `json:"Prompt"`
			Model     string `json:"Model"`
			TypeName  string `json:"TypeName"`
			Workspace string `json:"Workspace"`
			// Also accept lowerCamelCase variants defensively.
			RoleLower      string `json:"role"`
			PromptLower    string `json:"prompt"`
			ModelLower     string `json:"model"`
			TypeNameLower  string `json:"typeName"`
			WorkspaceLower string `json:"workspace"`
		}
		if json.Unmarshal(argRaw, &args) == nil {
			call.Role = strings.TrimSpace(firstNonEmpty(args.Role, args.RoleLower))
			call.Prompt = strings.TrimSpace(firstNonEmpty(args.Prompt, args.PromptLower))
			call.Model = strings.TrimSpace(firstNonEmpty(args.Model, args.ModelLower))
			call.TypeName = strings.TrimSpace(firstNonEmpty(args.TypeName, args.TypeNameLower))
			call.Workspace = strings.TrimSpace(firstNonEmpty(args.Workspace, args.WorkspaceLower))
		}
	}

	call.Title = call.Role
	if call.Title == "" && call.TypeName != "" && !strings.EqualFold(call.TypeName, "self") {
		call.Title = call.TypeName
	}
	call.IsolationBadge = agySubagentIsolationBadge(call.TypeName, call.Workspace)

	outText := extractAgyToolOutputText(u.RawOutput, u.Output, u.Content)
	if outText != "" {
		if cid, lp := parseAgyCreatedSubagentText(outText); cid != "" {
			call.ConversationID = cid
			call.LogPath = lp
		}
		if isFailedToolStatus(call.ToolStatus) {
			call.ErrorText = cleanToolOutputBoilerplate(outText)
		}
	}
	return call
}

func agySubagentIsolationBadge(typeName, workspace string) string {
	ws := strings.ToLower(strings.TrimSpace(workspace))
	if ws == "branch" || ws == "share" || ws == "worktree" {
		return "独立 Worktree"
	}
	switch strings.ToLower(strings.TrimSpace(typeName)) {
	case "research":
		return "只读调研"
	case "image-generator":
		return "图像生成"
	default:
		return "并行子代理"
	}
}

func resolveAgySubagentModel(rawModel, parentModel string) string {
	m := strings.TrimSpace(rawModel)
	if m == "" || strings.EqualFold(m, "inherit") {
		return parentModel
	}
	switch strings.ToLower(m) {
	case "flash":
		return "Gemini 3 Flash"
	case "flash_lite", "flash-lite":
		return "Gemini 3 Flash Lite"
	case "pro":
		return "Gemini 3.1 Pro"
	}
	if _, display := ResolveModelSlug("Antigravity", m); display != "" {
		return display
	}
	return m
}

func isFailedToolStatus(status string) bool {
	switch strings.ToLower(strings.TrimSpace(status)) {
	case "failed", "error", "rejected", "cancelled", "canceled":
		return true
	default:
		return false
	}
}

func extractAgyToolOutputText(rawOutput, output, content json.RawMessage) string {
	if s := extractTextContent(rawOutput); s != "" {
		return s
	}
	if s := extractTextContent(output); s != "" {
		return s
	}
	if len(content) > 0 && content[0] == '[' {
		var arr []struct {
			Content json.RawMessage `json:"content"`
			Text    string          `json:"text"`
		}
		if json.Unmarshal(content, &arr) == nil {
			for _, item := range arr {
				if item.Text != "" {
					return item.Text
				}
				if s := extractTextContent(item.Content); s != "" {
					return s
				}
			}
		}
	}
	return ""
}

func parseAgyCreatedSubagentText(content string) (conversationID, logPath string) {
	m := agyCreatedSubagentJSONRe.FindStringSubmatch(content)
	if len(m) < 2 {
		return "", ""
	}
	var payload struct {
		ConversationID string `json:"conversationId"`
		LogAbsoluteURI string `json:"logAbsoluteUri"`
	}
	if json.Unmarshal([]byte(m[1]), &payload) != nil {
		return "", ""
	}
	cid := strings.TrimSpace(payload.ConversationID)
	if cid == "" {
		return "", ""
	}
	return cid, fileURIToPath(payload.LogAbsoluteURI)
}

func fileURIToPath(rawURI string) string {
	trimmed := strings.TrimSpace(rawURI)
	if trimmed == "" {
		return ""
	}
	if !strings.HasPrefix(trimmed, "file://") {
		return trimmed
	}
	u, err := url.Parse(trimmed)
	if err != nil {
		return strings.TrimPrefix(trimmed, "file://")
	}
	if u.Host != "" && u.Host != "localhost" {
		return "/" + u.Host + u.Path
	}
	return u.Path
}

func unquoteMaybeJSONString(s string) string {
	trimmed := strings.TrimSpace(s)
	if len(trimmed) >= 2 && trimmed[0] == '"' && trimmed[len(trimmed)-1] == '"' {
		var unq string
		if json.Unmarshal([]byte(trimmed), &unq) == nil {
			return unq
		}
	}
	return s
}

func preferFullTranscriptPath(p string) string {
	if p == "" {
		return ""
	}
	if strings.HasSuffix(p, "transcript.jsonl") {
		full := filepath.Join(filepath.Dir(p), "transcript_full.jsonl")
		if info, err := os.Stat(full); err == nil && !info.IsDir() {
			return full
		}
	}
	return p
}

func findAgyTranscriptPath(sessionID string) string {
	sid := strings.TrimSpace(sessionID)
	if sid == "" || strings.Contains(sid, "/") || strings.Contains(sid, "..") {
		return ""
	}
	var roots []string
	if custom := strings.TrimSpace(os.Getenv("MILO_AGY_BRAIN_DIR")); custom != "" {
		roots = append(roots, custom)
	}
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		roots = append(roots,
			filepath.Join(home, ".gemini", "antigravity-cli", "brain"),
			filepath.Join(home, ".gemini", "antigravity-acp", "brain"),
			filepath.Join(home, ".gemini", "antigravity", "brain"),
		)
	}
	for _, root := range roots {
		logDir := filepath.Join(root, sid, ".system_generated", "logs")
		fullPath := filepath.Join(logDir, "transcript_full.jsonl")
		if info, err := os.Stat(fullPath); err == nil && !info.IsDir() {
			return fullPath
		}
		compactPath := filepath.Join(logDir, "transcript.jsonl")
		if info, err := os.Stat(compactPath); err == nil && !info.IsDir() {
			return compactPath
		}
	}
	return ""
}

type agyTranscriptEntry struct {
	StepIndex int             `json:"step_index"`
	Source    string          `json:"source"`
	Type      string          `json:"type"`
	Status    string          `json:"status"`
	CreatedAt string          `json:"created_at"`
	Model     string          `json:"model"`
	Content   string          `json:"content"`
	Thinking  string          `json:"thinking"`
	ToolCalls []agyToolCallJS `json:"tool_calls"`
}

type agyToolCallJS struct {
	Name string                    `json:"name"`
	Args map[string]json.RawMessage `json:"args"`
}

func readAgyTranscriptEntriesFromOffset(path string, offset int64) ([]agyTranscriptEntry, error) {
	f, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer f.Close()

	if offset > 0 {
		if st, sErr := f.Stat(); sErr == nil {
			if st.Size() == offset {
				return nil, nil
			}
			if st.Size() < offset {
				offset = 0
			}
		}
		if offset > 0 {
			if _, sErr := f.Seek(offset, io.SeekStart); sErr != nil {
				return nil, sErr
			}
		}
	}

	var entries []agyTranscriptEntry
	sc := bufio.NewScanner(f)
	sc.Buffer(make([]byte, 64*1024), 8*1024*1024)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" {
			continue
		}
		var e agyTranscriptEntry
		if json.Unmarshal([]byte(line), &e) == nil {
			entries = append(entries, e)
		}
	}
	return entries, sc.Err()
}

func readAgyTranscriptEntries(path string) ([]agyTranscriptEntry, error) {
	return readAgyTranscriptEntriesFromOffset(path, 0)
}

func decodeRawJSONString(raw json.RawMessage) string {
	trimmed := strings.TrimSpace(string(raw))
	if trimmed == "" || trimmed == "null" {
		return ""
	}
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return unquoteMaybeJSONString(s)
	}
	return trimmed
}

type agyParentDiscoveredSubagent struct {
	ConversationID string
	LogPath        string
}

type agyParentTranscriptScan struct {
	Created           []agyParentDiscoveredSubagent
	MessagesBySender  map[string]string
	TotalEntriesCount int
}

func scanAgyParentTranscriptFromOffset(path string, startOffset int64) agyParentTranscriptScan {
	res := agyParentTranscriptScan{
		MessagesBySender: make(map[string]string),
	}
	entries, err := readAgyTranscriptEntriesFromOffset(path, startOffset)
	if err != nil {
		return res
	}
	res.TotalEntriesCount = len(entries)
	for _, e := range entries {
		switch e.Type {
		case "GENERIC":
			if cid, lp := parseAgyCreatedSubagentText(e.Content); cid != "" {
				res.Created = append(res.Created, agyParentDiscoveredSubagent{
					ConversationID: cid,
					LogPath:        lp,
				})
			}
		case "SYSTEM_MESSAGE":
			if sender, msg := parseAgySystemMessageFromSubagent(e.Content); sender != "" && msg != "" {
				if prev := res.MessagesBySender[sender]; prev != "" {
					res.MessagesBySender[sender] = prev + "\n\n" + msg
				} else {
					res.MessagesBySender[sender] = msg
				}
			}
		}
	}
	return res
}

// scanAgyParentTranscript scans entries from startIndex onward in the parent's Antigravity
// transcript to find newly created subagents and incoming subagent completion messages.
func scanAgyParentTranscript(path string, startIndex int) agyParentTranscriptScan {
	res := agyParentTranscriptScan{
		MessagesBySender: make(map[string]string),
	}
	entries, err := readAgyTranscriptEntries(path)
	if err != nil {
		return res
	}
	res.TotalEntriesCount = len(entries)
	if startIndex < 0 {
		startIndex = 0
	}
	if startIndex >= len(entries) {
		return res
	}
	for _, e := range entries[startIndex:] {
		switch e.Type {
		case "GENERIC":
			if cid, lp := parseAgyCreatedSubagentText(e.Content); cid != "" {
				res.Created = append(res.Created, agyParentDiscoveredSubagent{
					ConversationID: cid,
					LogPath:        lp,
				})
			}
		case "SYSTEM_MESSAGE":
			if sender, msg := parseAgySystemMessageFromSubagent(e.Content); sender != "" && msg != "" {
				if prev := res.MessagesBySender[sender]; prev != "" {
					res.MessagesBySender[sender] = prev + "\n\n" + msg
				} else {
					res.MessagesBySender[sender] = msg
				}
			}
		}
	}
	return res
}

func parseAgySystemMessageFromSubagent(raw string) (senderID, message string) {
	body := raw
	if idx := strings.Index(body, "<SYSTEM_MESSAGE>"); idx >= 0 {
		body = body[idx+len("<SYSTEM_MESSAGE>"):]
	}
	if idx := strings.LastIndex(body, "</SYSTEM_MESSAGE>"); idx >= 0 {
		body = body[:idx]
	}
	body = strings.TrimSpace(body)
	// [Message] timestamp=... sender=<uuid> priority=... content=<multiline text>
	start := strings.Index(body, "[Message]")
	if start < 0 {
		return "", ""
	}
	body = body[start:]
	sIdx := strings.Index(body, "sender=")
	if sIdx < 0 {
		return "", ""
	}
	afterSender := body[sIdx+len("sender="):]
	spIdx := strings.IndexAny(afterSender, " \t\r\n")
	if spIdx <= 0 {
		return "", ""
	}
	senderID = strings.TrimSpace(afterSender[:spIdx])
	cIdx := strings.Index(afterSender[spIdx:], "content=")
	if cIdx < 0 {
		return "", ""
	}
	message = strings.TrimSpace(afterSender[spIdx+cIdx+len("content="):])
	return senderID, message
}

type agyChildTranscriptSnapshot struct {
	Prompt       string
	Model        string
	ThinkingText string
	Steps        []proto.BotProcessStep
	ReportText   string
	Done         bool
}

// ParseAgyChildTranscript reads an Antigravity subagent's transcript.jsonl / transcript_full.jsonl
// and extracts its prompt, real-time thinking, tool steps, report text, and completion state.
func ParseAgyChildTranscript(path, convID string) agyChildTranscriptSnapshot {
	var snap agyChildTranscriptSnapshot
	resolved := preferFullTranscriptPath(path)
	if resolved == "" && convID != "" {
		resolved = findAgyTranscriptPath(convID)
	}
	if resolved == "" {
		return snap
	}
	entries, err := readAgyTranscriptEntries(resolved)
	if err != nil || len(entries) == 0 {
		return snap
	}

	shortID := convID
	if len(shortID) > 8 {
		shortID = shortID[:8]
	}
	if shortID == "" {
		shortID = "sub"
	}

	var thinkBuf strings.Builder
	var sendMessages []string
	var plannerContents []string
	sentToParent := false

	for idx, e := range entries {
		if e.Model != "" && snap.Model == "" {
			baseKey, _ := NormalizeLegacyAgyModel(e.Model)
			lookup := firstNonEmpty(baseKey, e.Model)
			if opt := ResolveModelOption("Antigravity", lookup); opt != nil && opt.Name != "" {
				snap.Model = opt.Name
			} else if _, display := ResolveModelSlug("Antigravity", lookup); display != "" && !strings.EqualFold(display, lookup) {
				snap.Model = display
			} else {
				snap.Model = lookup
			}
		}
		switch e.Type {
		case "SYSTEM_MESSAGE":
			if snap.Prompt == "" && idx == 0 {
				if _, msg := parseAgySystemMessageFromSubagent(e.Content); msg != "" {
					snap.Prompt = msg
				}
			}
		case "PLANNER_RESPONSE":
			if t := strings.TrimSpace(e.Thinking); t != "" {
				if thinkBuf.Len() > 0 {
					thinkBuf.WriteString("\n\n")
				}
				thinkBuf.WriteString(t)
			}
			for tIdx, tc := range e.ToolCalls {
				name := strings.TrimSpace(tc.Name)
				if name == "" {
					continue
				}
				if strings.EqualFold(name, "send_message") {
					if rawMsg, ok := tc.Args["Message"]; ok {
						if msg := strings.TrimSpace(decodeRawJSONString(rawMsg)); msg != "" {
							sendMessages = append(sendMessages, msg)
							sentToParent = true
						}
					}
					continue
				}
				preview := agyChildToolPreview(name, tc.Args)
				dur := "已完成"
				if strings.EqualFold(e.Status, "RUNNING") || strings.EqualFold(e.Status, "IN_PROGRESS") {
					dur = "运行中"
				}
				snap.Steps = append(snap.Steps, proto.BotProcessStep{
					UID:           fmt.Sprintf("agysa_%s_s%d_t%d", shortID, e.StepIndex, tIdx),
					Title:         "调用工具 · " + name,
					Command:       preview,
					DurationLabel: dur,
				})
			}
			if c := strings.TrimSpace(e.Content); c != "" {
				plannerContents = append(plannerContents, c)
			}
		}
	}

	snap.ThinkingText = strings.TrimSpace(thinkBuf.String())
	if len(sendMessages) > 0 {
		snap.ReportText = strings.Join(sendMessages, "\n\n")
	} else if len(plannerContents) > 0 {
		snap.ReportText = strings.Join(plannerContents, "\n\n")
	}
	if sentToParent {
		// Child already delivered its message back to parent; check if last step is DONE.
		last := entries[len(entries)-1]
		if strings.EqualFold(last.Status, "DONE") || last.Type == "GENERIC" {
			snap.Done = true
		}
	}
	return snap
}

func agyChildToolPreview(name string, args map[string]json.RawMessage) string {
	for _, k := range []string{"query", "Query", "CommandLine", "command", "Path", "path", "Url", "url", "toolSummary"} {
		if raw, ok := args[k]; ok {
			if s := strings.TrimSpace(decodeRawJSONString(raw)); s != "" {
				return clipProcessLog(name+" "+s, 150)
			}
		}
	}
	return name
}

// agySubagentWatcher tracks native Antigravity invoke_subagent calls during a single ACP turn,
// correlates them with parent/child transcript.jsonl files, and emits live SubagentEvents.
type agySubagentWatcher struct {
	parentModel string
	onEvent     func(SubagentEvent)

	mu                sync.Mutex
	parentSessionID   string
	parentTranscript  string
	parentStartIdx    int
	parentStartOffset int64
	seenConvIDs       map[string]bool
	order             []string
	byCallID          map[string]*agyTrackedSubagent
	watcherStarted    bool
	watchCancel       context.CancelFunc
	watchWG           sync.WaitGroup
}

type agyTrackedSubagent struct {
	externalID     string
	title          string
	role           string
	prompt         string
	model          string
	isolationBadge string
	convID         string
	logPath        string
	startedAt      time.Time
	status         string // "running", "completed", "failed"
	finalText      string
	thinkingText   string
	steps          []proto.BotProcessStep
	errorText      string
	lastSig        string
}

func newAgySubagentWatcher(parentModel string, onEvent func(SubagentEvent)) *agySubagentWatcher {
	return &agySubagentWatcher{
		parentModel: parentModel,
		onEvent:     onEvent,
		seenConvIDs: make(map[string]bool),
		byCallID:    make(map[string]*agyTrackedSubagent),
	}
}

// OnParentSessionBound records the bound ACP session ID and its pre-turn transcript byte offset
// via O(1) os.Stat so normal turns without invoke_subagent avoid reading/parsing multi-MB JSONL files.
func (w *agySubagentWatcher) OnParentSessionBound(sessionID string) {
	if w == nil || w.onEvent == nil {
		return
	}
	w.mu.Lock()
	defer w.mu.Unlock()
	w.parentSessionID = strings.TrimSpace(sessionID)
	if path := findAgyTranscriptPath(w.parentSessionID); path != "" {
		fullPath := preferFullTranscriptPath(path)
		w.parentTranscript = fullPath
		if st, err := os.Stat(fullPath); err == nil && !st.IsDir() {
			w.parentStartOffset = st.Size()
		}
	}
}

// HandleACPUpdate processes a live ACP session/update payload and emits SubagentEvent if it is
// an invoke_subagent call.
func (w *agySubagentWatcher) HandleACPUpdate(ctx context.Context, raw json.RawMessage) {
	if w == nil || w.onEvent == nil {
		return
	}
	call := ParseAgySubagentUpdate(raw)
	if call == nil {
		return
	}

	var evToEmit *SubagentEvent
	startLoop := false

	w.mu.Lock()
	tr, exists := w.byCallID[call.ToolCallID]
	if !exists {
		modelName := resolveAgySubagentModel(call.Model, w.parentModel)
		title := firstNonEmpty(call.Title, call.Role, "子代理")
		role := firstNonEmpty(call.Role, call.Title, "子代理")
		tr = &agyTrackedSubagent{
			externalID:     call.ToolCallID,
			title:          title,
			role:           role,
			prompt:         call.Prompt,
			model:          modelName,
			isolationBadge: firstNonEmpty(call.IsolationBadge, "并行子代理"),
			startedAt:      time.Now(),
			status:         "running",
		}
		w.byCallID[call.ToolCallID] = tr
		w.order = append(w.order, call.ToolCallID)
	} else {
		if call.Title != "" && (tr.title == "" || tr.title == "子代理") {
			tr.title = call.Title
		}
		if call.Role != "" && (tr.role == "" || tr.role == "子代理") {
			tr.role = call.Role
		}
		if call.Prompt != "" && tr.prompt == "" {
			tr.prompt = call.Prompt
		}
		if call.Model != "" {
			tr.model = resolveAgySubagentModel(call.Model, w.parentModel)
		}
		if call.IsolationBadge != "" {
			tr.isolationBadge = call.IsolationBadge
		}
	}

	if call.ConversationID != "" && tr.convID == "" {
		tr.convID = call.ConversationID
		w.seenConvIDs[call.ConversationID] = true
	}
	if call.LogPath != "" && tr.logPath == "" {
		tr.logPath = call.LogPath
	}
	if isFailedToolStatus(call.ToolStatus) {
		tr.status = "failed"
		if call.ErrorText != "" {
			tr.errorText = call.ErrorText
		}
	}

	if ev, changed := w.buildEventIfChangedLocked(tr); changed {
		evToEmit = &ev
	}
	if !w.watcherStarted && w.parentSessionID != "" {
		w.watcherStarted = true
		startLoop = true
	}
	w.mu.Unlock()

	if evToEmit != nil {
		w.onEvent(*evToEmit)
	}
	if startLoop {
		w.startTranscriptLoop(ctx)
	}
}

// ObserveAssistantText extracts any conversation://<id> links emitted in the parent's reply as an
// additional fallback signal if the transcript file wasn't visible yet.
func (w *agySubagentWatcher) ObserveAssistantText(delta string) {
	if w == nil || w.onEvent == nil || !strings.Contains(delta, "conversation://") {
		return
	}
	matches := agyConversationLinkRe.FindAllStringSubmatch(delta, -1)
	if len(matches) == 0 {
		return
	}
	var events []SubagentEvent
	w.mu.Lock()
	for _, m := range matches {
		if len(m) < 2 {
			continue
		}
		cid := strings.TrimSpace(m[1])
		if cid == "" || w.seenConvIDs[cid] {
			continue
		}
		for _, id := range w.order {
			tr := w.byCallID[id]
			if tr.convID == "" {
				tr.convID = cid
				w.seenConvIDs[cid] = true
				if tr.logPath == "" {
					tr.logPath = findAgyTranscriptPath(cid)
				}
				if ev, changed := w.buildEventIfChangedLocked(tr); changed {
					events = append(events, ev)
				}
				break
			}
		}
	}
	w.mu.Unlock()
	for _, ev := range events {
		w.onEvent(ev)
	}
}

func (w *agySubagentWatcher) startTranscriptLoop(parentCtx context.Context) {
	watchCtx, cancel := context.WithCancel(parentCtx)
	w.mu.Lock()
	w.watchCancel = cancel
	w.mu.Unlock()

	w.watchWG.Add(1)
	go func() {
		defer w.watchWG.Done()
		ticker := time.NewTicker(450 * time.Millisecond)
		defer ticker.Stop()
		// Immediate first pass
		w.pollOnce(false)
		for {
			select {
			case <-watchCtx.Done():
				return
			case <-ticker.C:
				w.pollOnce(false)
			}
		}
	}()
}

// Finish stops the background watcher and performs one final synchronous scan of all transcripts
// so every subagent receives its final report and leaves "running" cleanly.
func (w *agySubagentWatcher) Finish(cancelled bool) {
	if w == nil || w.onEvent == nil {
		return
	}
	w.mu.Lock()
	cancel := w.watchCancel
	hasAny := len(w.order) > 0
	w.mu.Unlock()

	if cancel != nil {
		cancel()
	}
	w.watchWG.Wait()
	if !hasAny {
		return
	}
	w.pollOnce(true)

	// Ensure no tracked subagent remains in "running" after the turn ends.
	var finalEvents []SubagentEvent
	w.mu.Lock()
	for _, id := range w.order {
		tr := w.byCallID[id]
		if tr.status == "running" {
			if cancelled {
				tr.status = "completed"
			} else if tr.errorText != "" && tr.finalText == "" {
				tr.status = "failed"
			} else {
				tr.status = "completed"
			}
			if ev, changed := w.buildEventIfChangedLocked(tr); changed {
				finalEvents = append(finalEvents, ev)
			}
		}
	}
	w.mu.Unlock()
	for _, ev := range finalEvents {
		w.onEvent(ev)
	}
}

func (w *agySubagentWatcher) pollOnce(isFinal bool) {
	w.mu.Lock()
	if len(w.order) == 0 {
		w.mu.Unlock()
		return
	}
	if w.parentTranscript == "" && w.parentSessionID != "" {
		w.parentTranscript = findAgyTranscriptPath(w.parentSessionID)
	}
	parentPath := preferFullTranscriptPath(w.parentTranscript)
	startOffset := w.parentStartOffset
	w.mu.Unlock()

	var parentScan agyParentTranscriptScan
	if parentPath != "" {
		parentScan = scanAgyParentTranscriptFromOffset(parentPath, startOffset)
	}

	var events []SubagentEvent
	w.mu.Lock()
	// 1. Bind newly discovered conversationIds to unmatched invoke_subagent calls.
	for _, created := range parentScan.Created {
		if created.ConversationID == "" || w.seenConvIDs[created.ConversationID] {
			continue
		}
		var target *agyTrackedSubagent
		// Prefer prompt match if child transcript step 0 is already readable.
		childSnap := ParseAgyChildTranscript(created.LogPath, created.ConversationID)
		if childSnap.Prompt != "" {
			for _, id := range w.order {
				tr := w.byCallID[id]
				if tr.convID == "" && tr.prompt != "" && strings.TrimSpace(tr.prompt) == strings.TrimSpace(childSnap.Prompt) {
					target = tr
					break
				}
			}
		}
		// Otherwise bind in launch order to the first unbound call.
		if target == nil {
			for _, id := range w.order {
				tr := w.byCallID[id]
				if tr.convID == "" {
					target = tr
					break
				}
			}
		}
		if target != nil {
			target.convID = created.ConversationID
			if created.LogPath != "" {
				target.logPath = created.LogPath
			}
			w.seenConvIDs[created.ConversationID] = true
		}
	}

	// 2. Collect child targets to read outside the lock.
	type childJob struct {
		callID  string
		convID  string
		logPath string
	}
	var jobs []childJob
	for _, id := range w.order {
		tr := w.byCallID[id]
		if tr.convID != "" {
			jobs = append(jobs, childJob{callID: id, convID: tr.convID, logPath: tr.logPath})
		}
	}
	w.mu.Unlock()

	childSnaps := make(map[string]agyChildTranscriptSnapshot, len(jobs))
	for _, j := range jobs {
		childSnaps[j.callID] = ParseAgyChildTranscript(j.logPath, j.convID)
	}

	w.mu.Lock()
	for _, id := range w.order {
		tr := w.byCallID[id]
		if snap, ok := childSnaps[id]; ok {
			if snap.Model != "" {
				curSlug, _ := ResolveModelSlug("Antigravity", tr.model)
				snapSlug, _ := ResolveModelSlug("Antigravity", snap.Model)
				if tr.model == "" || !strings.EqualFold(curSlug, snapSlug) {
					tr.model = snap.Model
				}
			}
			if snap.ThinkingText != "" && len(snap.ThinkingText) >= len(tr.thinkingText) {
				tr.thinkingText = snap.ThinkingText
			}
			if len(snap.Steps) > 0 {
				tr.steps = snap.Steps
			}
			if snap.ReportText != "" && len(snap.ReportText) >= len(tr.finalText) {
				tr.finalText = snap.ReportText
			}
			if snap.Done && tr.status == "running" {
				tr.status = "completed"
			}
		}
		if tr.convID != "" {
			if msg, ok := parentScan.MessagesBySender[tr.convID]; ok && msg != "" {
				if len(msg) >= len(tr.finalText) {
					tr.finalText = msg
				}
				if tr.status == "running" {
					tr.status = "completed"
				}
			}
		}
		if isFinal && tr.status == "running" && (tr.finalText != "" || len(tr.steps) > 0) {
			tr.status = "completed"
		}
		if ev, changed := w.buildEventIfChangedLocked(tr); changed {
			events = append(events, ev)
		}
	}
	w.mu.Unlock()

	for _, ev := range events {
		w.onEvent(ev)
	}
}

func (w *agySubagentWatcher) buildEventIfChangedLocked(tr *agyTrackedSubagent) (SubagentEvent, bool) {
	sig := tr.status + "|" + tr.convID + "|" + tr.model + "|" + tr.title + "|" +
		strconv.Itoa(len(tr.finalText)) + "|" + strconv.Itoa(len(tr.thinkingText)) + "|" +
		strconv.Itoa(len(tr.steps)) + "|" + tr.errorText
	if sig == tr.lastSig {
		return SubagentEvent{}, false
	}
	tr.lastSig = sig
	var durMs int64
	if !tr.startedAt.IsZero() {
		durMs = time.Since(tr.startedAt).Milliseconds()
	}
	stepsCopy := append([]proto.BotProcessStep(nil), tr.steps...)
	return SubagentEvent{
		ExternalID:           tr.externalID,
		Status:               tr.status,
		Title:                tr.title,
		Role:                 tr.role,
		Provider:             "Antigravity",
		Model:                tr.model,
		Prompt:               tr.prompt,
		IsolationBadge:       tr.isolationBadge,
		NativeConversationID: tr.convID,
		LogPath:              tr.logPath,
		FinalText:            tr.finalText,
		ThinkingText:         tr.thinkingText,
		ProcessSteps:         stepsCopy,
		ErrorText:            tr.errorText,
		StartedAtMs:          tr.startedAt.UnixMilli(),
		DurationMs:           durMs,
	}, true
}

// ParseClaudeSubagentEvents extracts native subagent spawn/completion events from a Claude Code
// stream-json line (supporting both "Agent" and legacy "Task" tools).
func ParseClaudeSubagentEvents(line, parentModel string, activeIDs map[string]bool) []SubagentEvent {
	var root struct {
		Type  string `json:"type"`
		Event *struct {
			Type         string `json:"type"`
			ContentBlock *struct {
				Type string `json:"type"`
				ID   string `json:"id"`
				Name string `json:"name"`
			} `json:"content_block"`
		} `json:"event"`
		Message *struct {
			Content []struct {
				Type      string          `json:"type"`
				ID        string          `json:"id"`
				ToolUseID string          `json:"tool_use_id"`
				Name      string          `json:"name"`
				Input     json.RawMessage `json:"input"`
				Content   json.RawMessage `json:"content"`
				IsError   bool            `json:"is_error"`
			} `json:"content"`
		} `json:"message"`
	}
	if json.Unmarshal([]byte(line), &root) != nil {
		return nil
	}

	isClaudeSubagentTool := func(name string) bool {
		n := strings.TrimSpace(name)
		return strings.EqualFold(n, "Agent") || strings.EqualFold(n, "Task")
	}

	var out []SubagentEvent
	if root.Type == "stream_event" && root.Event != nil &&
		root.Event.Type == "content_block_start" &&
		root.Event.ContentBlock != nil &&
		root.Event.ContentBlock.Type == "tool_use" &&
		isClaudeSubagentTool(root.Event.ContentBlock.Name) &&
		root.Event.ContentBlock.ID != "" {
		cb := root.Event.ContentBlock
		activeIDs[cb.ID] = true
		out = append(out, SubagentEvent{
			ExternalID:     cb.ID,
			Status:         "running",
			Title:          "子代理",
			Role:           "Claude 子代理",
			Provider:       "Claude",
			Model:          parentModel,
			IsolationBadge: "并行子代理",
			StartedAtMs:    time.Now().UnixMilli(),
		})
		return out
	}

	if root.Type == "assistant" && root.Message != nil {
		for _, c := range root.Message.Content {
			if c.Type != "tool_use" || !isClaudeSubagentTool(c.Name) || c.ID == "" {
				continue
			}
			activeIDs[c.ID] = true
			var inp struct {
				Description  string `json:"description"`
				Prompt       string `json:"prompt"`
				SubagentType string `json:"subagent_type"`
				Model        string `json:"model"`
				Isolation    string `json:"isolation"`
				Name         string `json:"name"`
			}
			_ = json.Unmarshal(c.Input, &inp)
			title := firstNonEmpty(strings.TrimSpace(inp.Description), strings.TrimSpace(inp.Name), strings.TrimSpace(inp.SubagentType), "子代理")
			role := firstNonEmpty(strings.TrimSpace(inp.SubagentType), strings.TrimSpace(inp.Name), "子代理")
			modelName := parentModel
			if m := strings.TrimSpace(inp.Model); m != "" {
				if _, disp := ResolveModelSlug("Claude", m); disp != "" {
					modelName = disp
				} else {
					modelName = m
				}
			}
			iso := "并行子代理"
			if strings.EqualFold(strings.TrimSpace(inp.Isolation), "worktree") {
				iso = "独立 Worktree"
			} else if strings.EqualFold(role, "Explore") || strings.EqualFold(role, "Plan") {
				iso = "只读调研"
			}
			out = append(out, SubagentEvent{
				ExternalID:     c.ID,
				Status:         "running",
				Title:          title,
				Role:           role,
				Provider:       "Claude",
				Model:          modelName,
				Prompt:         strings.TrimSpace(inp.Prompt),
				IsolationBadge: iso,
				StartedAtMs:    time.Now().UnixMilli(),
			})
		}
		return out
	}

	if root.Type == "user" && root.Message != nil {
		for _, c := range root.Message.Content {
			if c.Type != "tool_result" || c.ToolUseID == "" || !activeIDs[c.ToolUseID] {
				continue
			}
			status := "completed"
			txt := strings.TrimSpace(extractTextContent(c.Content))
			errTxt := ""
			if c.IsError {
				status = "failed"
				errTxt = txt
			}
			out = append(out, SubagentEvent{
				ExternalID: c.ToolUseID,
				Status:     status,
				Provider:   "Claude",
				FinalText:  txt,
				ErrorText:  errTxt,
			})
		}
	}
	return out
}
