package orchestrator

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"os/exec"
	"path/filepath"
	"runtime/debug"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

const (
	defaultDelegateWaitTimeout = 10 * time.Minute
	maxDelegateWaitTimeout     = 20 * time.Minute
	maxDelegatedOutputRunes    = 24000
	maxActiveSubagentsPerRoot  = 8
)

// OrchestratorModelInfo describes an enabled model available for cross-model subagent delegation.
type OrchestratorModelInfo struct {
	Provider         string   `json:"provider"`
	Name             string   `json:"name"`
	Slug             string   `json:"slug"`
	Tag              string   `json:"tag,omitempty"`
	SupportedEfforts []string `json:"supportedEfforts,omitempty"`
	DefaultEffort    string   `json:"defaultEffort,omitempty"`
	QuotaStatus      string   `json:"quotaStatus,omitempty"` // healthy | low | exhausted
	QuotaDetail      string   `json:"quotaDetail,omitempty"`
}

// DelegateSubagentRequest defines a cross-model subagent launch request from an active parent session.
type DelegateSubagentRequest struct {
	ParentSessionID         string         `json:"parentSessionId"`
	Title                   string         `json:"title,omitempty"`
	Role                    string         `json:"role,omitempty"`
	Profile                 string         `json:"profile,omitempty"`
	Provider                string         `json:"provider,omitempty"`
	Model                   string         `json:"model,omitempty"`
	FallbackModel           string         `json:"fallbackModel,omitempty"`
	AutoFallback            bool           `json:"autoFallback,omitempty"`
	Prompt                  string         `json:"prompt"`
	ReasoningEffort         string         `json:"reasoningEffort,omitempty"`
	Isolation               string         `json:"isolation,omitempty"` // "local" | "read_only" | "worktree"
	OutputSchema            map[string]any `json:"outputSchema,omitempty"`
	Wait                    *bool          `json:"wait,omitempty"`   // default true
	Wakeup                  string         `json:"wakeup,omitempty"` // when wait=false: "all_done" (default) | "any_done" | "none"
	TimeoutSec              int            `json:"timeoutSec,omitempty"`
	WorkspacePathOverride   string         `json:"-"`
	WorkspaceBranchOverride string         `json:"-"`
	SkipBarrier             bool           `json:"-"`
}

// DelegateSubagentResult reports the state and output of a delegated subagent session.
type DelegateSubagentResult struct {
	SubagentID      string `json:"subagentId"`
	ParentSessionID string `json:"parentSessionId"`
	Title           string `json:"title"`
	Role            string `json:"role"`
	Provider        string `json:"provider"`
	Model           string `json:"model"`
	ModelSlug       string `json:"modelSlug,omitempty"`
	Status          string `json:"status"` // RUNNING | NEEDS_REVIEW | COMPLETED | FAILED | STOPPED
	DurationLabel   string `json:"durationLabel,omitempty"`
	Output          string `json:"output,omitempty"`
	ValidatedJSON   string `json:"validatedJson,omitempty"`
	Error           string `json:"error,omitempty"`
	DiffAdded       int    `json:"diffAdded,omitempty"`
	DiffRemoved     int    `json:"diffRemoved,omitempty"`
	WorktreePath    string `json:"worktreePath,omitempty"`
	WorktreeBranch  string `json:"worktreeBranch,omitempty"`
	FallbackUsed    string `json:"fallbackUsed,omitempty"`
	WakeupBarrierID string `json:"wakeupBarrierId,omitempty"`
	TimedOutWaiting bool   `json:"timedOutWaiting,omitempty"`
}

// DelegateSubagentsBatchRequest spawns multiple cross-model subagents truly concurrently in one call.
type DelegateSubagentsBatchRequest struct {
	ParentSessionID string                    `json:"parentSessionId"`
	Label           string                    `json:"label,omitempty"`
	Tasks           []DelegateSubagentRequest `json:"tasks"`
	Wait            *bool                     `json:"wait,omitempty"`   // default true
	Wakeup          string                    `json:"wakeup,omitempty"` // when wait=false: "all_done" (default) | "any_done" | "none"
	TimeoutSec      int                       `json:"timeoutSec,omitempty"`
}

type delegatedRunState struct {
	parentID string
	done     chan struct{}
	result   DelegateSubagentResult
}

// SetLocalHTTPBase overrides the loopback daemon URL injected into MCP orchestrator child processes (mainly for tests).
func (e *Engine) SetLocalHTTPBase(base string) {
	e.mu.Lock()
	e.localHTTPBase = strings.TrimRight(strings.TrimSpace(base), "/")
	e.mu.Unlock()
}

// SetOrchSocketPath configures the local Unix Domain Socket path (~/.milo/orch.sock) used for sub-ms MCP RPCs.
func (e *Engine) SetOrchSocketPath(sockPath string) {
	e.mu.Lock()
	e.orchSocketPath = strings.TrimSpace(sockPath)
	e.mu.Unlock()
}

// SetMiloCLIBin overrides the path to the `milo` CLI binary used for MCP orchestration (mainly for tests).
func (e *Engine) SetMiloCLIBin(bin string) {
	e.mu.Lock()
	e.miloCLIBin = strings.TrimSpace(bin)
	e.mu.Unlock()
}

func resolveMiloCLIBinary() string {
	if exe, err := os.Executable(); err == nil && exe != "" {
		cand := filepath.Join(filepath.Dir(exe), "milo")
		if st, err2 := os.Stat(cand); err2 == nil && !st.IsDir() {
			return cand
		}
	}
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		cand := filepath.Join(home, ".local", "bin", "milo")
		if st, err2 := os.Stat(cand); err2 == nil && !st.IsDir() {
			return cand
		}
	}
	if found, err := exec.LookPath("milo"); err == nil && found != "" {
		return found
	}
	return ""
}

func (e *Engine) resolveMCPTransport() (bin, base, sock string) {
	e.mu.Lock()
	bin = e.miloCLIBin
	base = e.localHTTPBase
	sock = e.orchSocketPath
	e.mu.Unlock()

	if bin == "" {
		bin = resolveMiloCLIBinary()
	}
	if base == "" {
		if port := e.store.Port(); port > 0 {
			base = fmt.Sprintf("http://127.0.0.1:%d", port)
		}
	}
	return bin, base, sock
}

func (e *Engine) miloMCPConfigForSession(sess proto.ChatSession) *providers.MiloMCPConfig {
	return e.miloMCPConfigForSessionWithTurn(sess, "", "")
}

func (e *Engine) miloMCPConfigForSessionWithTurn(sess proto.ChatSession, assistantMsgID, workdir string) *providers.MiloMCPConfig {
	// Never attach the root orchestrator MCP server to child subagents (prevents infinite recursion).
	if sess.ParentSessionID != nil {
		return nil
	}
	bin, base, sock := e.resolveMCPTransport()
	if bin == "" || (base == "" && sock == "") {
		return nil
	}
	env := map[string]string{
		"MILO_PARENT_SESSION_ID": sess.ID,
		"MILO_DATA_DIR":          e.store.DataDir(),
		"MILO_MCP_ROLE":          "root",
	}
	if strings.TrimSpace(assistantMsgID) != "" {
		env["MILO_ASSISTANT_MESSAGE_ID"] = strings.TrimSpace(assistantMsgID)
	}
	if strings.TrimSpace(workdir) != "" {
		env["MILO_CHAT_WORKDIR"] = strings.TrimSpace(workdir)
	}
	if base != "" {
		env["MILO_DAEMON_URL"] = base
	}
	if sock != "" {
		env["MILO_ORCH_SOCKET"] = sock
	}
	return &providers.MiloMCPConfig{
		Command: bin,
		Args:    []string{"mcp-orchestrator"},
		Env:     env,
	}
}

// miloWorkerMCPConfig returns a restricted worker-only MCP config exposing ONLY shared blackboard
// and advisory file-claim tools (never subagent spawning tools).
func (e *Engine) miloWorkerMCPConfig(parentSessionID, childID string) *providers.MiloMCPConfig {
	bin, base, sock := e.resolveMCPTransport()
	if bin == "" || (base == "" && sock == "") {
		return nil
	}
	env := map[string]string{
		"MILO_PARENT_SESSION_ID": parentSessionID,
		"MILO_SUBAGENT_ID":       childID,
		"MILO_DATA_DIR":          e.store.DataDir(),
		"MILO_MCP_ROLE":          "worker",
	}
	if base != "" {
		env["MILO_DAEMON_URL"] = base
	}
	if sock != "" {
		env["MILO_ORCH_SOCKET"] = sock
	}
	return &providers.MiloMCPConfig{
		Command: bin,
		Args:    []string{"mcp-orchestrator"},
		Env:     env,
	}
}

func enabledProviderSet(subs []proto.ProviderSubscription) map[string]bool {
	if len(subs) == 0 {
		return nil
	}
	enabled := make(map[string]bool, len(subs))
	for _, s := range subs {
		if s.IsEnabled && (s.Installed || s.Authenticated) {
			enabled[s.Provider] = true
		}
	}
	return enabled
}

// ListOrchestratorModels returns all enabled provider/model options currently runnable in Milo with live quota status.
func (e *Engine) ListOrchestratorModels() []OrchestratorModelInfo {
	var partial proto.WorkspaceSyncSnapshot
	e.store.Read(func(d *store.DiskState) {
		partial.ModelCatalog = store.CloneModelCatalog(d.ModelCatalog)
		partial.ProviderSubscriptions = store.CloneProviderSubs(d.ProviderSubscriptions)
	})
	return listOrchestratorModelsFromSnapshot(partial)
}

func listOrchestratorModelsFromSnapshot(snap proto.WorkspaceSyncSnapshot) []OrchestratorModelInfo {
	cat := snap.ModelCatalog
	if len(cat) == 0 {
		cat = providers.CachedModelCatalog()
	}
	enabled := enabledProviderSet(snap.ProviderSubscriptions)
	subByProv := make(map[string]proto.ProviderSubscription, len(snap.ProviderSubscriptions))
	for _, s := range snap.ProviderSubscriptions {
		subByProv[s.Provider] = s
	}

	out := make([]OrchestratorModelInfo, 0, len(cat))
	seen := make(map[string]bool, len(cat))
	for _, m := range cat {
		if enabled != nil && !enabled[m.Provider] {
			continue
		}
		key := strings.ToLower(m.Provider + "|" + m.Slug + "|" + m.Name)
		if seen[key] {
			continue
		}
		seen[key] = true
		qStatus, qDetail := evaluateModelQuota(m, subByProv)
		out = append(out, OrchestratorModelInfo{
			Provider:         m.Provider,
			Name:             m.Name,
			Slug:             m.Slug,
			Tag:              m.Tag,
			SupportedEfforts: append([]string(nil), m.SupportedEfforts...),
			DefaultEffort:    m.DefaultEffort,
			QuotaStatus:      qStatus,
			QuotaDetail:      qDetail,
		})
	}
	return out
}

func formatCompactEnabledModelsSummary(models []OrchestratorModelInfo) string {
	if len(models) == 0 {
		return ""
	}
	order := []string{}
	byProv := map[string][]string{}
	for _, m := range models {
		if _, ok := byProv[m.Provider]; !ok {
			order = append(order, m.Provider)
		}
		if len(byProv[m.Provider]) < 6 {
			lbl := m.Name
			if m.QuotaStatus == "exhausted" {
				lbl += "(额度已耗尽)"
			}
			byProv[m.Provider] = append(byProv[m.Provider], lbl)
		}
	}
	parts := make([]string, 0, len(order))
	for _, p := range order {
		parts = append(parts, p+": "+strings.Join(byProv[p], ", "))
	}
	return strings.Join(parts, " | ")
}

func normalizeProviderAlias(raw string) string {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "":
		return ""
	case "chatgpt", "openai", "codex", "gpt":
		return "ChatGPT"
	case "antigravity", "agy", "gemini", "google":
		return "Antigravity"
	case "claude", "anthropic":
		return "Claude"
	case "opencode":
		return "OpenCode"
	case "deepseek":
		return "DeepSeek"
	case "ollama", "local":
		return "Ollama"
	case "custom":
		return "Custom"
	default:
		return strings.TrimSpace(raw)
	}
}

func normalizeModelKey(raw string) string {
	var sb strings.Builder
	for _, r := range strings.ToLower(strings.TrimSpace(raw)) {
		if unicode.IsLetter(r) || unicode.IsDigit(r) {
			sb.WriteRune(r)
		}
	}
	return sb.String()
}

func scoreOrchestratorModelMatch(m OrchestratorModelInfo, reqProvider, reqModel, normModel string) int {
	score := 0
	if reqProvider != "" && strings.EqualFold(m.Provider, reqProvider) {
		score += 100
	}
	if reqModel == "" {
		if reqProvider != "" && strings.EqualFold(m.Provider, reqProvider) {
			if m.QuotaStatus == "exhausted" {
				return score + 1
			}
			return score + 10
		}
		return 0
	}

	rawLower := strings.ToLower(strings.TrimSpace(reqModel))
	nameLower := strings.ToLower(m.Name)
	slugLower := strings.ToLower(m.Slug)
	normName := normalizeModelKey(m.Name)
	normSlug := normalizeModelKey(m.Slug)

	isOrchModel := strings.Contains(nameLower, "orchestrator") || strings.Contains(slugLower, "orchestrator")
	wantsOrch := strings.Contains(rawLower, "orchestrator") || strings.Contains(rawLower, "编排")

	switch {
	case nameLower == rawLower || (slugLower != "" && slugLower == rawLower):
		score += 1000
	case normModel != "" && (normName == normModel || (normSlug != "" && normSlug == normModel)):
		score += 900
	case normModel != "" && (strings.HasSuffix(normName, normModel) || (normSlug != "" && strings.HasSuffix(normSlug, normModel))):
		score += 750
	case strings.Contains(nameLower, rawLower) || (slugLower != "" && strings.Contains(slugLower, rawLower)):
		score += 650
	case normModel != "" && (strings.Contains(normName, normModel) || (normSlug != "" && strings.Contains(normSlug, normModel))):
		score += 600
	default:
		tokens := strings.FieldsFunc(rawLower, func(r rune) bool {
			return !unicode.IsLetter(r) && !unicode.IsDigit(r)
		})
		if len(tokens) == 0 {
			return 0
		}
		allMatch := true
		for _, tok := range tokens {
			if tok == "" {
				continue
			}
			if !strings.Contains(normName, tok) && !strings.Contains(normSlug, tok) {
				allMatch = false
				break
			}
		}
		if !allMatch {
			return 0
		}
		score += 500
	}

	if isOrchModel && !wantsOrch {
		score -= 120
	}
	diff := len(normName) - len(normModel)
	if diff < 0 {
		diff = -diff
	}
	if diff < 40 {
		score += 40 - diff
	}
	return score
}

// ResolveOrchestratorModel resolves a requested provider/model (including shorthand like "gpt6.2sol" or "hydrogen")
// against currently enabled models in Milo.
func ResolveOrchestratorModel(models []OrchestratorModelInfo, reqProvider, reqModel string) (OrchestratorModelInfo, error) {
	prov := normalizeProviderAlias(reqProvider)
	mod := strings.TrimSpace(reqModel)
	if prov == "" && mod == "" {
		if len(models) == 0 {
			return OrchestratorModelInfo{}, errors.New("当前没有已启用的可用模型")
		}
		for _, m := range models {
			if m.QuotaStatus != "exhausted" {
				return m, nil
			}
		}
		return models[0], nil
	}

	normMod := normalizeModelKey(mod)
	type cand struct {
		m     OrchestratorModelInfo
		score int
		idx   int
	}
	var cands []cand
	for idx, m := range models {
		sc := scoreOrchestratorModelMatch(m, prov, mod, normMod)
		if sc > 0 {
			if mod != "" && sc <= 100 {
				continue
			}
			cands = append(cands, cand{m: m, score: sc, idx: idx})
		}
	}
	if len(cands) == 0 && prov == "" && mod != "" {
		if alias := normalizeProviderAlias(mod); alias != "" {
			for idx, m := range models {
				if strings.EqualFold(m.Provider, alias) {
					sc := 110
					if m.QuotaStatus == "exhausted" {
						sc = 101
					}
					cands = append(cands, cand{m: m, score: sc, idx: idx})
				}
			}
		}
	}
	if len(cands) == 0 {
		avail := formatCompactEnabledModelsSummary(models)
		if avail == "" {
			return OrchestratorModelInfo{}, fmt.Errorf("未找到可用模型 %q（provider=%q），当前没有已启用的模型", mod, prov)
		}
		return OrchestratorModelInfo{}, fmt.Errorf("未找到已启用的模型 %q（provider=%q）。当前可用模型：%s", mod, prov, avail)
	}
	sort.Slice(cands, func(i, j int) bool {
		if cands[i].score != cands[j].score {
			return cands[i].score > cands[j].score
		}
		return cands[i].idx < cands[j].idx
	})
	return cands[0].m, nil
}

func clampSubagentPermission(parentPerm string, parentPlan bool, requestedIso string) (perm string, planMode bool, isoBadge string, useWorktree bool) {
	iso := strings.ToLower(strings.TrimSpace(requestedIso))
	if parentPlan || strings.EqualFold(parentPerm, "READ_ONLY") || iso == "read_only" || iso == "readonly" {
		return "READ_ONLY", true, "只读沙箱", false
	}
	effPerm := strings.TrimSpace(parentPerm)
	if effPerm == "" {
		effPerm = "AUTO_EDIT"
	}
	switch iso {
	case "worktree":
		return effPerm, false, "独立 Worktree", true
	default:
		return effPerm, false, "跨模型子代理", false
	}
}

func truncateRunes(s string, max int) string {
	trimmed := strings.TrimSpace(s)
	if trimmed == "" || max <= 0 {
		return trimmed
	}
	runes := []rune(trimmed)
	if len(runes) <= max {
		return trimmed
	}
	return string(runes[:max]) + "\n…（输出过长已截断，完整内容可在子代理会话中查看）"
}

func (e *Engine) lookupSession(sid string) (proto.ChatSession, bool) {
	var foundSess proto.ChatSession
	found := false
	e.store.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ID == sid {
				foundSess = store.CloneSession(s)
				found = true
				return
			}
		}
	})
	return foundSess, found
}

func sessionToDelegateResult(s proto.ChatSession) DelegateSubagentResult {
	parentID := ""
	if s.ParentSessionID != nil {
		parentID = *s.ParentSessionID
	}
	role := ""
	if s.SubagentRoleBadge != nil {
		role = *s.SubagentRoleBadge
	}
	dur := ""
	if s.DurationLabel != nil {
		dur = *s.DurationLabel
	}
	out := ""
	for i := len(s.Messages) - 1; i >= 0; i-- {
		if !s.Messages[i].IsUser && strings.TrimSpace(s.Messages[i].Text) != "" {
			out = truncateRunes(s.Messages[i].Text, maxDelegatedOutputRunes)
			break
		}
	}
	status := s.SubagentStatus
	if status == "" {
		if s.IsRunning {
			status = "RUNNING"
		} else {
			status = "COMPLETED"
		}
	}
	return DelegateSubagentResult{
		SubagentID:      s.ID,
		ParentSessionID: parentID,
		Title:           s.Title,
		Role:            role,
		Provider:        s.ProviderName,
		Model:           s.ModelName,
		Status:          status,
		DurationLabel:   dur,
		Output:          out,
		DiffAdded:       s.DiffAdded,
		DiffRemoved:     s.DiffRemoved,
		WorktreePath:    s.WorktreePath,
		WorktreeBranch:  s.WorktreeBranch,
	}
}

func (e *Engine) countRunningChildren(parentID string) int {
	n := 0
	e.store.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ParentSessionID != nil && *s.ParentSessionID == parentID && s.IsRunning {
				n++
			}
		}
	})
	return n
}

// DelegateSubagent spawns a real Milo child ChatSession running any enabled provider/model,
// streams its progress live to all connected mobile/desktop clients, and optionally waits or wakes parent asynchronously.
func (e *Engine) DelegateSubagent(ctx context.Context, req DelegateSubagentRequest) (DelegateSubagentResult, error) {
	parentID := strings.TrimSpace(req.ParentSessionID)
	if parentID == "" {
		return DelegateSubagentResult{}, errors.New("parentSessionId is required")
	}
	prompt := strings.TrimSpace(req.Prompt)
	if prompt == "" {
		return DelegateSubagentResult{}, errors.New("prompt is required")
	}

	snap := e.store.Snapshot()
	providers.SeedModelCatalogIfEmpty(snap.ModelCatalog)

	var parentSess proto.ChatSession
	foundParent := false
	for _, s := range snap.Sessions {
		if s.ID == parentID {
			parentSess = s
			foundParent = true
			break
		}
	}
	if !foundParent {
		return DelegateSubagentResult{}, fmt.Errorf("parent session %q not found", parentID)
	}
	if parentSess.IsLocked || parentSess.IsArchived {
		return DelegateSubagentResult{}, errors.New("parent session is not editable")
	}
	if parentSess.ParentSessionID != nil {
		return DelegateSubagentResult{}, errors.New("nested subagent delegation is not allowed")
	}
	if e.countRunningChildren(parentID) >= maxActiveSubagentsPerRoot {
		return DelegateSubagentResult{}, fmt.Errorf("active subagent limit reached (max %d running per parent session)", maxActiveSubagentsPerRoot)
	}

	// Apply named profile defaults if specified.
	profileHint := ""
	if strings.TrimSpace(req.Profile) != "" {
		prof := e.resolveProfileByName(req.Profile)
		if prof == nil {
			return DelegateSubagentResult{}, fmt.Errorf("未找到名为 %q 的 Agent Profile", req.Profile)
		}
		if req.Provider == "" {
			req.Provider = prof.Provider
		}
		if req.Model == "" {
			req.Model = prof.Model
		}
		if req.FallbackModel == "" {
			req.FallbackModel = prof.FallbackModel
		}
		if req.ReasoningEffort == "" {
			req.ReasoningEffort = prof.ReasoningEffort
		}
		if req.Isolation == "" {
			req.Isolation = prof.Isolation
		}
		if req.Role == "" {
			req.Role = prof.Role
		}
		profileHint = strings.TrimSpace(prof.SystemHint)
	}

	models := listOrchestratorModelsFromSnapshot(snap)
	resolved, err := ResolveOrchestratorModel(models, req.Provider, req.Model)
	if err != nil {
		return DelegateSubagentResult{}, err
	}

	// Quota-aware pre-flight failover when primary model is exhausted.
	fallbackNote := ""
	if resolved.QuotaStatus == "exhausted" {
		if req.FallbackModel != "" || req.AutoFallback {
			if fb, ok := pickHealthyFallbackModel(models, resolved.Provider, resolved.Name, req.FallbackModel); ok {
				fallbackNote = fmt.Sprintf("%s (%s) 额度耗尽，已自动降级为 %s / %s", resolved.Name, resolved.QuotaDetail, fb.Provider, fb.Name)
				resolved = fb
			}
		}
	}

	var projPath string
	if parentSess.ProjectID != nil {
		for _, pr := range snap.Projects {
			if pr.ID == *parentSess.ProjectID {
				projPath = pr.WorkspacePath
				break
			}
		}
	}

	childPerm, childPlanMode, isoBadge, useWorktree := clampSubagentPermission(parentSess.Permission, parentSess.PlanMode, req.Isolation)
	if req.WorkspacePathOverride != "" {
		useWorktree = false
		if childPlanMode || childPerm == "READ_ONLY" {
			isoBadge = "共享 Worktree 审查"
		} else {
			isoBadge = "共享 Worktree"
		}
	}

	eff := strings.TrimSpace(req.ReasoningEffort)
	if eff == "" {
		eff = resolved.DefaultEffort
	}
	if eff == "" {
		eff = parentSess.ReasoningEffort
	}
	optCopy := proto.ModelOption{
		Provider:         resolved.Provider,
		Slug:             resolved.Slug,
		Name:             resolved.Name,
		SupportedEfforts: resolved.SupportedEfforts,
		DefaultEffort:    resolved.DefaultEffort,
	}
	eff = providers.CoerceEffortForOption(&optCopy, eff)
	if eff == "" {
		eff = "MEDIUM"
	}

	title := strings.TrimSpace(req.Title)
	if title == "" {
		title = resolved.Name
	}
	role := strings.TrimSpace(req.Role)
	if role == "" {
		role = resolved.Name
	}

	childID := e.store.NextID("sa")
	userMsgID := e.store.NextID("sa_u")
	asstMsgID := e.store.NextID("sa_a")
	runID := e.store.NextID("drun")

	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		manualEff := sessionUsesManualEffort(d.ModelCatalog, resolved.Provider, resolved.Name, eff)
		effLbl := LocalizedEffortLabel(eff, resolved.Provider)
		var effPtr *string
		if manualEff {
			effCopy := effLbl
			effPtr = &effCopy
		}
		tag := formatSessionModelTag(resolved.Provider, resolved.Name, effLbl, manualEff)
		provCopy := resolved.Provider
		modCopy := resolved.Name
		pidCopy := parentID
		roleCopy := role
		isoCopy := isoBadge

		var initSteps []proto.BotProcessStep
		if fallbackNote != "" {
			initSteps = append(initSteps, proto.BotProcessStep{
				UID:           "quota_fallback_" + childID,
				Title:         "配额感知自动降级",
				OutputLog:     fallbackNote,
				DurationLabel: "已切换",
				IsWarning:     true,
			})
		}

		activeMsgCopy := asstMsgID
		child := proto.ChatSession{
			ID:                childID,
			Title:             title,
			ProjectID:         parentSess.ProjectID,
			GroupLabel:        parentSess.GroupLabel,
			ModelName:         resolved.Name,
			UpdatedAt:         "进行中",
			UpdatedAtMs:       time.Now().UnixMilli(),
			ProviderName:      resolved.Provider,
			ReasoningEffort:   eff,
			Permission:        childPerm,
			PlanMode:          childPlanMode,
			ParentSessionID:   &pidCopy,
			SubagentStatus:    "RUNNING",
			SubagentRoleBadge: &roleCopy,
			IsolationBadge:    &isoCopy,
			WorktreePath:      req.WorkspacePathOverride,
			WorktreeBranch:    req.WorkspaceBranchOverride,
			IsRunning:         true,
			ActiveMessageID:   &activeMsgCopy,
			HasCustomTitle:    true,
			MessageSeq:        2,
			Messages: []proto.ChatMessage{
				{
					ID:        userMsgID,
					IsUser:    true,
					Text:      prompt,
					Timestamp: "刚刚",
				},
				{
					ID:           asstMsgID,
					IsUser:       false,
					Text:         "",
					Timestamp:    "刚刚",
					ModelTag:     &tag,
					ProviderName: &provCopy,
					ModelName:    &modCopy,
					EffortLabel:  effPtr,
					ProcessSteps: initSteps,
				},
			},
		}
		d.Sessions = append([]proto.ChatSession{child}, d.Sessions...)
		return proto.DeltaPatch{Kind: "subagentsSpawned", Sessions: []proto.ChatSession{child}}
	})

	childCtx, childCancel := context.WithCancel(context.Background())
	runState := &delegatedRunState{
		parentID: parentID,
		done:     make(chan struct{}),
		result: DelegateSubagentResult{
			SubagentID:      childID,
			ParentSessionID: parentID,
			Title:           title,
			Role:            role,
			Provider:        resolved.Provider,
			Model:           resolved.Name,
			ModelSlug:       resolved.Slug,
			Status:          "RUNNING",
			WorktreePath:    req.WorkspacePathOverride,
			WorktreeBranch:  req.WorkspaceBranchOverride,
			FallbackUsed:    fallbackNote,
		},
	}

	e.mu.Lock()
	e.sessionCancels[childID] = childCancel
	e.activeChatRuns[childID] = runID
	e.delegatedRuns[childID] = runState
	e.mu.Unlock()

	wait := true
	if req.Wait != nil {
		wait = *req.Wait
	}
	if !wait && !req.SkipBarrier {
		wMode := normalizeWakeupMode(req.Wakeup, false)
		if wMode != WakeupNone {
			bid := e.registerWakeupBarrier(parentID, []string{childID}, wMode, "后台子代理 · "+title)
			runState.result.WakeupBarrierID = bid
		}
	}

	go e.executeDelegatedSubagent(
		childCtx, childCancel, runID, parentID, childID, asstMsgID,
		parentSess, projPath, snap.Settings, snap.Plugins, models,
		resolved, req, title, role, prompt, profileHint, eff, childPerm, childPlanMode, useWorktree, fallbackNote, runState,
	)

	if !wait {
		return runState.result, nil
	}

	timeout := defaultDelegateWaitTimeout
	if req.TimeoutSec > 0 {
		timeout = time.Duration(req.TimeoutSec) * time.Second
		if timeout > maxDelegateWaitTimeout {
			timeout = maxDelegateWaitTimeout
		}
	}
	return e.waitForDelegatedRun(ctx, runState, timeout, true)
}

func (e *Engine) executeDelegatedSubagent(
	ctx context.Context,
	cancel context.CancelFunc,
	runID, parentID, childID, asstMsgID string,
	parentSess proto.ChatSession,
	projPath string,
	settings proto.ExecutionSettings,
	plugins []proto.PluginItem,
	models []OrchestratorModelInfo,
	resolved OrchestratorModelInfo,
	req DelegateSubagentRequest,
	title, role, prompt, profileHint, eff, childPerm string,
	childPlanMode, useWorktree bool,
	fallbackNote string,
	runState *delegatedRunState,
) {
	startedAt := time.Now()
	finalResult := DelegateSubagentResult{
		SubagentID:      childID,
		ParentSessionID: parentID,
		Title:           title,
		Role:            role,
		Provider:        resolved.Provider,
		Model:           resolved.Name,
		ModelSlug:       resolved.Slug,
		Status:          "FAILED",
		FallbackUsed:    fallbackNote,
	}

	defer func() {
		if r := recover(); r != nil {
			log.Printf("[orchestrator] PANIC recovered in executeDelegatedSubagent(child=%s): %v\n%s", childID, r, string(debug.Stack()))
			finalResult.Status = "FAILED"
			finalResult.Error = fmt.Sprintf("子代理异常恢复：%v", r)
			e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
				for i := range d.Sessions {
					if currentChatTurn(&d.Sessions[i], childID, asstMsgID) {
						d.Sessions[i].IsRunning = false
						d.Sessions[i].ActiveMessageID = nil
						d.Sessions[i].HasUnreadCompletion = true
						d.Sessions[i].SubagentStatus = "FAILED"
						d.Sessions[i].UpdatedAt = "出错"
						d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
						cp := d.Sessions[i]
						return proto.DeltaPatch{Session: &cp}
					}
				}
				return proto.DeltaPatch{}
			})
		}
		cancel()
		e.mu.Lock()
		if e.activeChatRuns[childID] == runID {
			delete(e.sessionCancels, childID)
			delete(e.activeChatRuns, childID)
		}
		runState.result = finalResult
		e.mu.Unlock()
		close(runState.done)
		e.onDelegatedChildSettled(childID, finalResult)
		time.AfterFunc(30*time.Minute, func() {
			e.mu.Lock()
			if cur, ok := e.delegatedRuns[childID]; ok && cur == runState {
				delete(e.delegatedRuns, childID)
			}
			e.mu.Unlock()
		})
	}()

	var workdir, wtBranch string
	if strings.TrimSpace(req.WorkspacePathOverride) != "" {
		workdir = strings.TrimSpace(req.WorkspacePathOverride)
		wtBranch = strings.TrimSpace(req.WorkspaceBranchOverride)
	} else {
		subIso := "LOCAL"
		if useWorktree {
			subIso = "WORKTREE"
		}
		pidCopy := parentID
		workdir, wtBranch = e.resolveSessionWorkdir(ctx, proto.ChatSession{
			ID:              childID,
			ProjectID:       parentSess.ProjectID,
			ParentSessionID: &pidCopy,
		}, projPath, subIso, "", settings)
	}
	if wtBranch != "" || workdir != "" {
		e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
			for i := range d.Sessions {
				if currentChatTurn(&d.Sessions[i], childID, asstMsgID) {
					if wtBranch != "" || req.WorkspacePathOverride != "" {
						d.Sessions[i].WorktreePath = workdir
						d.Sessions[i].WorktreeBranch = wtBranch
						cp := d.Sessions[i]
						return proto.DeltaPatch{Session: &cp}
					}
				}
			}
			return proto.DeltaPatch{}
		})
	}

	preTree, _ := gitops.CaptureTurnCheckpointWithMode(ctx, workdir, childID, childPlanMode || childPerm == "READ_ONLY")
	coal := newSessionDeltaCoalescer(e.store, childID, asstMsgID)
	thinkCoal := newSessionThinkingCoalescer(e.store, childID, asstMsgID)
	var steps []proto.BotProcessStep
	if fallbackNote != "" {
		steps = append(steps, proto.BotProcessStep{
			UID:           "quota_fallback_" + childID,
			Title:         "配额感知自动降级",
			OutputLog:     fallbackNote,
			DurationLabel: "已切换",
			IsWarning:     true,
		})
	}

	workerMCP := e.miloWorkerMCPConfig(parentID, childID)
	childSysPrompt := e.buildChatSystemPrompt(proto.ChatSession{
		ID:              childID,
		ProjectID:       parentSess.ProjectID,
		ParentSessionID: &parentID,
		ProviderName:    resolved.Provider,
		ModelName:       resolved.Name,
	}, workdir, plugins, nil)
	if childSysPrompt != "" {
		childSysPrompt += "\n"
	}
	childSysPrompt += "你是 Milo 主会话委派的独立子代理，请专注高质量完成当前任务，直接给出清晰、结构化、可直接汇总的结论。"
	if profileHint != "" {
		childSysPrompt += "\n" + profileHint
	}
	if workerMCP != nil {
		childSysPrompt += "\n你拥有共享黑板工具（blackboard_put / blackboard_get / blackboard_list / claim_file / release_file），可与其他并行子代理共享关键发现，修改文件前建议先 claim_file 避免冲突。"
	}

	effPrompt := prompt
	if len(req.OutputSchema) > 0 {
		schemaBytes, _ := json.Marshal(req.OutputSchema)
		effPrompt += "\n\n【严格输出格式要求】请最终仅输出符合以下 JSON Schema 的合法 JSON（可用 ```json 代码块包裹）：\n" + string(schemaBytes)
	}

	runOnce := func(target OrchestratorModelInfo, turnPrompt, psid string, history []proto.TurnMessage) providers.TurnResult {
		return providers.RunTurn(ctx, providers.TurnRequest{
			Provider:          target.Provider,
			Model:             target.Name,
			ReasoningEffort:   eff,
			Permission:        childPerm,
			PlanMode:          childPlanMode,
			SystemPrompt:      childSysPrompt,
			Prompt:            turnPrompt,
			Messages:          history,
			Workdir:           workdir,
			UploadsDir:        e.store.UploadsDir(),
			ProviderSessionID: psid,
			MiloMCP:           workerMCP,
		}, providers.StreamCallbacks{
			OnTextDelta:     func(delta string) { coal.Append(delta) },
			OnThinkingDelta: func(delta string) { thinkCoal.Append(delta) },
			OnProcessStep: func(st proto.BotProcessStep) {
				coal.Flush()
				steps = providers.UpsertProcessStep(steps, st)
				emitSessionProcessStep(e.store, childID, asstMsgID, st)
			},
			OnSessionBound: func(boundID string) {
				e.store.UpdateNoEmit(func(d *store.DiskState) {
					for i := range d.Sessions {
						if currentChatTurn(&d.Sessions[i], childID, asstMsgID) {
							d.Sessions[i].ProviderSessionID = boundID
						}
					}
				})
			},
			OnPermissionRequest: func(pctx context.Context, r providers.PermissionRequest) bool {
				thinkCoal.Flush()
				coal.Flush()
				return e.requestChatApproval(pctx, childID, asstMsgID, r)
			},
		})
	}

	activeTarget := resolved
	res := runOnce(activeTarget, effPrompt, "", nil)

	// Runtime automatic failover if primary model failed with empty output and a healthy fallback exists.
	if res.Error != nil && strings.TrimSpace(res.FullText) == "" && ctx.Err() == nil && (req.FallbackModel != "" || req.AutoFallback) {
		if fb, ok := pickHealthyFallbackModel(models, activeTarget.Provider, activeTarget.Name, req.FallbackModel); ok {
			fbStep := proto.BotProcessStep{
				UID:           "runtime_fallback_" + childID,
				Title:         "运行失败自动降级 · " + fb.Name,
				OutputLog:     fmt.Sprintf("原模型 %s 失败（%v），自动切换至 %s / %s 重试", activeTarget.Name, res.Error, fb.Provider, fb.Name),
				DurationLabel: "已切换",
				IsWarning:     true,
			}
			steps = providers.UpsertProcessStep(steps, fbStep)
			emitSessionProcessStep(e.store, childID, asstMsgID, fbStep)
			fallbackNote = fbStep.OutputLog
			activeTarget = fb
			res = runOnce(activeTarget, effPrompt, "", nil)
		}
	}

	// Optional JSON Schema validation + 1 automatic repair pass.
	validatedJSON := ""
	if len(req.OutputSchema) > 0 && ctx.Err() == nil && strings.TrimSpace(res.FullText) != "" {
		vj, vErr := ValidateJSONSchemaLite(res.FullText, req.OutputSchema)
		if vErr == nil {
			validatedJSON = vj
		} else {
			fixStep := proto.BotProcessStep{
				UID:           "schema_repair_" + childID,
				Title:         "JSON Schema 校验自动修复",
				OutputLog:     vErr.Error(),
				DurationLabel: "重试中",
				IsWarning:     true,
			}
			steps = providers.UpsertProcessStep(steps, fixStep)
			emitSessionProcessStep(e.store, childID, asstMsgID, fixStep)

			schemaBytes, _ := json.Marshal(req.OutputSchema)
			repairPrompt := fmt.Sprintf("你上一轮输出未通过 JSON Schema 校验（原因：%s）。请立刻只输出一个严格符合以下 Schema 的纯 JSON：\n%s", vErr.Error(), string(schemaBytes))
			repairHistory := []proto.TurnMessage{
				{Role: "user", Text: effPrompt},
				{Role: "assistant", Text: res.FullText},
				{Role: "user", Text: repairPrompt},
			}
			res2 := runOnce(activeTarget, repairPrompt, res.ProviderSessionID, repairHistory)
			if strings.TrimSpace(res2.FullText) != "" {
				res.FullText = res2.FullText
				res.DurationMs += res2.DurationMs
				if res2.ProviderSessionID != "" {
					res.ProviderSessionID = res2.ProviderSessionID
				}
				if vj2, vErr2 := ValidateJSONSchemaLite(res2.FullText, req.OutputSchema); vErr2 == nil {
					validatedJSON = vj2
					fixStep.DurationLabel = "已通过"
					fixStep.IsWarning = false
					steps = providers.UpsertProcessStep(steps, fixStep)
					emitSessionProcessStep(e.store, childID, asstMsgID, fixStep)
				}
			}
		}
	}

	thinkCoal.CloseAndFlush()
	coal.CloseAndFlush()

	durMs := res.DurationMs
	if durMs <= 0 {
		durMs = time.Since(startedAt).Milliseconds()
	}
	durLabel := formatSubagentDuration(startedAt, durMs)

	finalText := strings.TrimSpace(res.FullText)
	subStatus := "NEEDS_REVIEW"
	errStr := ""
	if ctx.Err() != nil {
		subStatus = "COMPLETED"
		durLabel = "已停止"
		if finalText == "" {
			finalText = "_（子代理已停止）_"
		}
		errStr = "cancelled"
	} else if res.Error != nil {
		subStatus = "FAILED"
		errStr = res.Error.Error()
		finalText = formatTurnStreamFailure(finalText, res.Error, "子代理执行失败：")
	}

	recordRunTokenUsage(e.store, res, activeTarget.Provider, activeTarget.Name, prompt, finalText, false)
	usedProv := res.ProviderUsed
	if usedProv == "" {
		usedProv = activeTarget.Provider
	}
	e.schedulePostTurnUsageRefresh(usedProv)

	isRepo := gitops.IsGitRepo(workdir)
	var diffFiles []proto.ProjectDiffFile
	var addN, delN int
	if !childPlanMode && childPerm != "READ_ONLY" && isRepo {
		diffFiles, addN, delN = gitops.ComputeDualDiffs(context.Background(), workdir, preTree)
	}

	e.store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if !currentChatTurn(&d.Sessions[i], childID, asstMsgID) {
				continue
			}
			d.Sessions[i].IsRunning = false
			d.Sessions[i].ActiveMessageID = nil
			d.Sessions[i].HasUnreadCompletion = true
			d.Sessions[i].UpdatedAt = "刚刚"
			d.Sessions[i].UpdatedAtMs = time.Now().UnixMilli()
			d.Sessions[i].SubagentStatus = subStatus
			d.Sessions[i].DurationLabel = &durLabel
			d.Sessions[i].ProviderName = activeTarget.Provider
			d.Sessions[i].ModelName = activeTarget.Name
			d.Sessions[i].DiffAdded = addN
			d.Sessions[i].DiffRemoved = delN
			if isRepo {
				d.Sessions[i].DiffFiles = diffFiles
			}
			if wtBranch != "" || req.WorkspacePathOverride != "" {
				d.Sessions[i].WorktreePath = workdir
				d.Sessions[i].WorktreeBranch = wtBranch
			}
			if res.ProviderSessionID != "" {
				d.Sessions[i].ProviderSessionID = res.ProviderSessionID
			}
			for mi := range d.Sessions[i].Messages {
				if d.Sessions[i].Messages[mi].ID != asstMsgID {
					continue
				}
				d.Sessions[i].Messages[mi].Text = finalText
				if strings.TrimSpace(res.ThinkingText) != "" && len(res.ThinkingText) >= len(d.Sessions[i].Messages[mi].ThinkingText) {
					d.Sessions[i].Messages[mi].ThinkingText = res.ThinkingText
				}
				if len(steps) > 0 {
					merged := append([]proto.BotProcessStep(nil), d.Sessions[i].Messages[mi].ProcessSteps...)
					for _, st := range steps {
						merged = providers.UpsertProcessStep(merged, st)
					}
					d.Sessions[i].Messages[mi].ProcessSteps = settleRunningSteps(merged, ctx.Err() != nil)
				} else if len(d.Sessions[i].Messages[mi].ProcessSteps) > 0 {
					d.Sessions[i].Messages[mi].ProcessSteps = settleRunningSteps(d.Sessions[i].Messages[mi].ProcessSteps, ctx.Err() != nil)
				}
				pCopy := activeTarget.Provider
				mCopy := activeTarget.Name
				d.Sessions[i].Messages[mi].ProviderName = &pCopy
				d.Sessions[i].Messages[mi].ModelName = &mCopy
			}
			d.Sessions[i].MessageSeq++
			cp := d.Sessions[i]
			return proto.DeltaPatch{Session: &cp}
		}
		return proto.DeltaPatch{}
	})

	finalResult = DelegateSubagentResult{
		SubagentID:      childID,
		ParentSessionID: parentID,
		Title:           title,
		Role:            role,
		Provider:        activeTarget.Provider,
		Model:           activeTarget.Name,
		ModelSlug:       activeTarget.Slug,
		Status:          subStatus,
		DurationLabel:   durLabel,
		Output:          truncateRunes(finalText, maxDelegatedOutputRunes),
		ValidatedJSON:   validatedJSON,
		Error:           errStr,
		DiffAdded:       addN,
		DiffRemoved:     delN,
		WorktreePath:    workdir,
		WorktreeBranch:  wtBranch,
		FallbackUsed:    fallbackNote,
	}
}

func (e *Engine) waitForDelegatedRun(ctx context.Context, runState *delegatedRunState, timeout time.Duration, cancelChildOnCallerAbort bool) (DelegateSubagentResult, error) {
	if timeout <= 0 {
		timeout = defaultDelegateWaitTimeout
	}
	if timeout > maxDelegateWaitTimeout {
		timeout = maxDelegateWaitTimeout
	}
	timer := time.NewTimer(timeout)
	defer timer.Stop()

	select {
	case <-runState.done:
		e.mu.Lock()
		res := runState.result
		e.mu.Unlock()
		return res, nil
	case <-timer.C:
		if s, ok := e.lookupSession(runState.result.SubagentID); ok {
			res := sessionToDelegateResult(s)
			res.TimedOutWaiting = true
			return res, nil
		}
		e.mu.Lock()
		res := runState.result
		e.mu.Unlock()
		res.TimedOutWaiting = true
		return res, nil
	case <-ctx.Done():
		if cancelChildOnCallerAbort {
			e.StopChat(runState.result.SubagentID)
		}
		return DelegateSubagentResult{}, ctx.Err()
	}
}

// DelegateSubagentsBatch launches multiple cross-model subagents concurrently so all pills appear
// immediately in parallel and total latency is max(child) instead of sum(children).
// When wait=false, registers ONE aggregated WakeupBarrier so the parent wakes cleanly once all settle.
func (e *Engine) DelegateSubagentsBatch(ctx context.Context, req DelegateSubagentsBatchRequest) ([]DelegateSubagentResult, error) {
	parentID := strings.TrimSpace(req.ParentSessionID)
	if parentID == "" {
		return nil, errors.New("parentSessionId is required")
	}
	if len(req.Tasks) == 0 {
		return nil, errors.New("tasks must not be empty")
	}
	if len(req.Tasks) > 8 {
		return nil, errors.New("at most 8 subagents can be delegated in a single batch")
	}

	wait := true
	if req.Wait != nil {
		wait = *req.Wait
	}
	waitFalse := false

	// Phase 1: launch every subagent immediately with Wait=false & SkipBarrier=true so all spawn concurrently.
	results := make([]DelegateSubagentResult, len(req.Tasks))
	spawnErrs := make([]error, len(req.Tasks))
	var launchedIDs []string
	for i, task := range req.Tasks {
		task.ParentSessionID = parentID
		task.Wait = &waitFalse
		task.SkipBarrier = true
		if task.TimeoutSec <= 0 && req.TimeoutSec > 0 {
			task.TimeoutSec = req.TimeoutSec
		}
		res, err := e.DelegateSubagent(ctx, task)
		if err != nil {
			spawnErrs[i] = err
			results[i] = DelegateSubagentResult{
				ParentSessionID: parentID,
				Title:           firstNonEmptyLocal(task.Title, task.Model, "子代理"),
				Provider:        task.Provider,
				Model:           task.Model,
				Status:          "FAILED",
				Error:           err.Error(),
			}
			continue
		}
		results[i] = res
		launchedIDs = append(launchedIDs, res.SubagentID)
	}
	if len(launchedIDs) == 0 {
		return nil, spawnErrs[0]
	}

	if !wait {
		wMode := normalizeWakeupMode(req.Wakeup, false)
		if wMode != WakeupNone {
			bid := e.registerWakeupBarrier(parentID, launchedIDs, wMode, firstNonEmptyLocal(req.Label, "并行子代理任务"))
			for i := range results {
				if results[i].SubagentID != "" {
					results[i].WakeupBarrierID = bid
				}
			}
			// Handle ultra-fast subagents that may have already finished before barrier registration.
			for _, cid := range launchedIDs {
				e.mu.Lock()
				rs := e.delegatedRuns[cid]
				e.mu.Unlock()
				if rs != nil {
					select {
					case <-rs.done:
						e.mu.Lock()
						doneRes := rs.result
						e.mu.Unlock()
						e.onDelegatedChildSettled(cid, doneRes)
					default:
					}
				}
			}
		}
		return results, nil
	}

	// Phase 2: wait concurrently for all launched subagents.
	timeout := defaultDelegateWaitTimeout
	if req.TimeoutSec > 0 {
		timeout = time.Duration(req.TimeoutSec) * time.Second
		if timeout > maxDelegateWaitTimeout {
			timeout = maxDelegateWaitTimeout
		}
	}
	var wg sync.WaitGroup
	for i := range results {
		if spawnErrs[i] != nil || results[i].SubagentID == "" {
			continue
		}
		wg.Add(1)
		go func(idx int, subID string) {
			defer wg.Done()
			e.mu.Lock()
			rs := e.delegatedRuns[subID]
			e.mu.Unlock()
			if rs == nil {
				if cur, err := e.GetDelegatedSubagentStatus(parentID, subID); err == nil {
					results[idx] = cur
				}
				return
			}
			finalRes, err := e.waitForDelegatedRun(ctx, rs, timeout, true)
			if err != nil {
				results[idx].Status = "FAILED"
				results[idx].Error = err.Error()
				return
			}
			results[idx] = finalRes
		}(i, results[i].SubagentID)
	}
	wg.Wait()
	if ctx.Err() != nil {
		return results, ctx.Err()
	}
	return results, nil
}

func firstNonEmptyLocal(vals ...string) string {
	for _, v := range vals {
		if s := strings.TrimSpace(v); s != "" {
			return s
		}
	}
	return ""
}

// GetDelegatedSubagentStatus inspects a delegated subagent owned by parentSessionID.
func (e *Engine) GetDelegatedSubagentStatus(parentSessionID, subagentID string) (DelegateSubagentResult, error) {
	pid := strings.TrimSpace(parentSessionID)
	cid := strings.TrimSpace(subagentID)
	if pid == "" || cid == "" {
		return DelegateSubagentResult{}, errors.New("parentSessionId and subagentId are required")
	}
	s, ok := e.lookupSession(cid)
	if !ok {
		return DelegateSubagentResult{}, fmt.Errorf("subagent %q not found", cid)
	}
	if s.ParentSessionID == nil || *s.ParentSessionID != pid {
		return DelegateSubagentResult{}, errors.New("subagent does not belong to this parent session")
	}
	return sessionToDelegateResult(s), nil
}

// WaitDelegatedSubagent waits for a delegated subagent owned by parentSessionID to finish.
func (e *Engine) WaitDelegatedSubagent(ctx context.Context, parentSessionID, subagentID string, timeoutSec int) (DelegateSubagentResult, error) {
	pid := strings.TrimSpace(parentSessionID)
	cid := strings.TrimSpace(subagentID)
	if pid == "" || cid == "" {
		return DelegateSubagentResult{}, errors.New("parentSessionId and subagentId are required")
	}
	e.mu.Lock()
	rs := e.delegatedRuns[cid]
	e.mu.Unlock()
	if rs != nil {
		if rs.parentID != pid {
			return DelegateSubagentResult{}, errors.New("subagent does not belong to this parent session")
		}
		timeout := defaultDelegateWaitTimeout
		if timeoutSec > 0 {
			timeout = time.Duration(timeoutSec) * time.Second
		}
		return e.waitForDelegatedRun(ctx, rs, timeout, false)
	}
	return e.GetDelegatedSubagentStatus(pid, cid)
}

// CancelDelegatedSubagent stops a running delegated subagent owned by parentSessionID.
func (e *Engine) CancelDelegatedSubagent(parentSessionID, subagentID string) (DelegateSubagentResult, error) {
	pid := strings.TrimSpace(parentSessionID)
	cid := strings.TrimSpace(subagentID)
	if pid == "" || cid == "" {
		return DelegateSubagentResult{}, errors.New("parentSessionId and subagentId are required")
	}
	s, ok := e.lookupSession(cid)
	if !ok {
		return DelegateSubagentResult{}, fmt.Errorf("subagent %q not found", cid)
	}
	if s.ParentSessionID == nil || *s.ParentSessionID != pid {
		return DelegateSubagentResult{}, errors.New("subagent does not belong to this parent session")
	}
	e.StopChat(cid)
	if updated, ok2 := e.lookupSession(cid); ok2 {
		return sessionToDelegateResult(updated), nil
	}
	return sessionToDelegateResult(s), nil
}
