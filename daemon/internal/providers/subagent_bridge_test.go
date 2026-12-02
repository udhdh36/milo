package providers

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestParseAgySubagentUpdate(t *testing.T) {
	// Non-subagent tools must be ignored.
	if got := ParseAgySubagentUpdate(json.RawMessage(`{"sessionUpdate":"tool_call","toolCallId":"c1","name":"run_command","args":{"CommandLine":"ls"}}`)); got != nil {
		t.Fatalf("expected nil for run_command, got %+v", got)
	}
	if got := ParseAgySubagentUpdate(json.RawMessage(`{"sessionUpdate":"tool_call","toolCallId":"c2","name":"define_subagent","args":{"Name":"x"}}`)); got != nil {
		t.Fatalf("expected nil for define_subagent, got %+v", got)
	}

	raw := json.RawMessage(`{
		"sessionUpdate": "tool_call",
		"toolCallId": "call_379649239133778859",
		"name": "invoke_subagent",
		"title": "Run invoke_subagent",
		"status": "in_progress",
		"args": {
			"Role": "中文新闻调研 Neon",
			"Prompt": "请调研近期中文热点新闻",
			"Model": "inherit",
			"TypeName": "self",
			"Workspace": "share"
		}
	}`)
	got := ParseAgySubagentUpdate(raw)
	if got == nil {
		t.Fatal("expected parsed invoke_subagent call")
	}
	if got.ToolCallID != "call_379649239133778859" {
		t.Fatalf("unexpected ToolCallID: %q", got.ToolCallID)
	}
	if got.Title != "中文新闻调研 Neon" || got.Role != "中文新闻调研 Neon" {
		t.Fatalf("unexpected title/role: %+v", got)
	}
	if got.Prompt != "请调研近期中文热点新闻" {
		t.Fatalf("unexpected prompt: %q", got.Prompt)
	}
	if got.IsolationBadge != "独立 Worktree" {
		t.Fatalf("expected worktree isolation badge for workspace=share, got %q", got.IsolationBadge)
	}
	if gotModel := resolveAgySubagentModel(got.Model, "Gemini 4 Neon"); gotModel != "Gemini 4 Neon" {
		t.Fatalf("expected inherited model Gemini 4 Neon, got %q", gotModel)
	}
}

func TestAgySubagentWatcherTranscriptLifecycle(t *testing.T) {
	brainDir := t.TempDir()
	t.Setenv("MILO_AGY_BRAIN_DIR", brainDir)

	parentSID := "parent-conv-0001"
	oldChildSID := "old-child-0000"
	child1SID := "ad67f343-b068-4554-bcd2-154692279edc"
	child2SID := "6fccd10f-326c-4a9f-89ec-d80c5c5522a3"

	parentLogDir := filepath.Join(brainDir, parentSID, ".system_generated", "logs")
	if err := os.MkdirAll(parentLogDir, 0o755); err != nil {
		t.Fatal(err)
	}
	parentFullPath := filepath.Join(parentLogDir, "transcript_full.jsonl")
	// Pre-turn entry from an earlier turn that must NOT be re-matched during this turn.
	preTurnLine := `{"step_index":0,"source":"MODEL","type":"GENERIC","status":"DONE","content":"Created the following subagent:\n{\"conversationId\":\"` + oldChildSID + `\",\"logAbsoluteUri\":\"file://` + filepath.Join(brainDir, oldChildSID, ".system_generated", "logs", "transcript.jsonl") + `\"}"}` + "\n"
	if err := os.WriteFile(parentFullPath, []byte(preTurnLine), 0o644); err != nil {
		t.Fatal(err)
	}

	var mu sync.Mutex
	var events []SubagentEvent
	watcher := newAgySubagentWatcher("Gemini 4 Neon", func(ev SubagentEvent) {
		mu.Lock()
		events = append(events, ev)
		mu.Unlock()
	})
	watcher.OnParentSessionBound(parentSID)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	// Spawn two parallel invoke_subagent calls.
	watcher.HandleACPUpdate(ctx, json.RawMessage(`{
		"sessionUpdate":"tool_call",
		"toolCallId":"call_cn",
		"name":"invoke_subagent",
		"status":"in_progress",
		"args":{"Role":"中文新闻调研 Neon","Prompt":"调研中文新闻","Model":"inherit","TypeName":"self"}
	}`))
	watcher.HandleACPUpdate(ctx, json.RawMessage(`{
		"sessionUpdate":"tool_call",
		"toolCallId":"call_en",
		"name":"invoke_subagent",
		"status":"in_progress",
		"args":{"Role":"English News Research Neon","Prompt":"Research English news","Model":"inherit","TypeName":"research"}
	}`))

	// invoke_subagent tool_call_update returning "completed" only means the background subagent was launched, NOT finished!
	watcher.HandleACPUpdate(ctx, json.RawMessage(`{
		"sessionUpdate":"tool_call_update",
		"toolCallId":"call_cn",
		"name":"invoke_subagent",
		"status":"completed"
	}`))

	mu.Lock()
	if len(events) != 2 {
		t.Fatalf("expected 2 initial running events, got %d: %+v", len(events), events)
	}
	for _, ev := range events {
		if ev.Status != "running" {
			t.Fatalf("expected subagent to stay running after tool launch, got %+v", ev)
		}
	}
	mu.Unlock()

	// Write child transcripts & parent "Created the following subagent" + completion messages.
	child1Dir := filepath.Join(brainDir, child1SID, ".system_generated", "logs")
	child2Dir := filepath.Join(brainDir, child2SID, ".system_generated", "logs")
	if err := os.MkdirAll(child1Dir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(child2Dir, 0o755); err != nil {
		t.Fatal(err)
	}
	child1Compact := filepath.Join(child1Dir, "transcript.jsonl")
	child1Full := filepath.Join(child1Dir, "transcript_full.jsonl")
	child2Compact := filepath.Join(child2Dir, "transcript.jsonl")
	child2Full := filepath.Join(child2Dir, "transcript_full.jsonl")

	child1Content := strings.Join([]string{
		`{"step_index":0,"source":"SYSTEM","type":"SYSTEM_MESSAGE","status":"DONE","content":"<SYSTEM_MESSAGE>\n[Message] timestamp=2026-12-01T05:03:23Z sender=` + parentSID + ` priority=HIGH content=调研中文新闻\n</SYSTEM_MESSAGE>"}`,
		`{"step_index":1,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","model":"gemini-4-neon-medium","thinking":"先检索中文科技与财经新闻","tool_calls":[{"name":"search_web","args":{"query":"最新 科技 AI 新闻"}}]}`,
		`{"step_index":2,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","model":"gemini-4-neon-medium","thinking":"整理摘要并回传","tool_calls":[{"name":"send_message","args":{"Recipient":"` + parentSID + `","Message":"中文新闻调研完整报告：机器人出口管制与大模型迭代"}}]}`,
	}, "\n") + "\n"
	if err := os.WriteFile(child1Full, []byte(child1Content), 0o644); err != nil {
		t.Fatal(err)
	}

	child2Content := strings.Join([]string{
		`{"step_index":0,"source":"SYSTEM","type":"SYSTEM_MESSAGE","status":"DONE","content":"<SYSTEM_MESSAGE>\n[Message] timestamp=2026-12-01T05:03:25Z sender=` + parentSID + ` priority=HIGH content=Research English news\n</SYSTEM_MESSAGE>"}`,
		`{"step_index":1,"source":"MODEL","type":"PLANNER_RESPONSE","status":"DONE","model":"gemini-4-neon-medium","thinking":"Searching English headlines","tool_calls":[{"name":"search_web","args":{"query":"EU AI Act Dec 2026"}}]}`,
	}, "\n") + "\n"
	if err := os.WriteFile(child2Full, []byte(child2Content), 0o644); err != nil {
		t.Fatal(err)
	}

	// Append parent creation & completion records for both children.
	appendParent := strings.Join([]string{
		`{"step_index":1,"source":"MODEL","type":"GENERIC","status":"DONE","content":"Created the following subagent:\n{\"conversationId\":\"` + child1SID + `\",\"logAbsoluteUri\":\"file://` + child1Compact + `\"}"}`,
		`{"step_index":2,"source":"MODEL","type":"GENERIC","status":"DONE","content":"Created the following subagent:\n{\"conversationId\":\"` + child2SID + `\",\"logAbsoluteUri\":\"file://` + child2Compact + `\"}"}`,
		`{"step_index":3,"source":"SYSTEM","type":"SYSTEM_MESSAGE","status":"DONE","content":"<SYSTEM_MESSAGE>\n[Message] timestamp=2026-12-01T05:04:39Z sender=` + child2SID + ` priority=HIGH content=# English News Summary\nEU AI Act milestone\n</SYSTEM_MESSAGE>"}`,
	}, "\n") + "\n"
	f, err := os.OpenFile(parentFullPath, os.O_APPEND|os.O_WRONLY, 0o644)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := f.WriteString(appendParent); err != nil {
		f.Close()
		t.Fatal(err)
	}
	f.Close()

	// Wait briefly for poll loop, then Finish synchronously.
	time.Sleep(100 * time.Millisecond)
	watcher.Finish(false)

	mu.Lock()
	defer mu.Unlock()

	latest := make(map[string]SubagentEvent)
	for _, ev := range events {
		latest[ev.ExternalID] = ev
	}
	cn := latest["call_cn"]
	if cn.NativeConversationID != child1SID {
		t.Fatalf("expected call_cn bound to %s, got %+v", child1SID, cn)
	}
	if cn.Status != "completed" {
		t.Fatalf("expected call_cn completed, got %q", cn.Status)
	}
	if !strings.Contains(cn.FinalText, "中文新闻调研完整报告") {
		t.Fatalf("expected call_cn final report, got %q", cn.FinalText)
	}
	if !strings.Contains(cn.ThinkingText, "先检索中文科技与财经新闻") {
		t.Fatalf("expected call_cn thinking, got %q", cn.ThinkingText)
	}
	if len(cn.ProcessSteps) != 1 || !strings.Contains(cn.ProcessSteps[0].Command, "search_web") {
		t.Fatalf("expected 1 search_web step (excluding send_message), got %+v", cn.ProcessSteps)
	}

	en := latest["call_en"]
	if en.NativeConversationID != child2SID {
		t.Fatalf("expected call_en bound to %s, got %+v", child2SID, en)
	}
	if en.Status != "completed" || !strings.Contains(en.FinalText, "EU AI Act milestone") {
		t.Fatalf("expected call_en completed with parent SYSTEM_MESSAGE report, got %+v", en)
	}
	if en.IsolationBadge != "只读调研" {
		t.Fatalf("expected research isolation badge, got %q", en.IsolationBadge)
	}
}

func TestParseClaudeSubagentEvents(t *testing.T) {
	active := make(map[string]bool)

	startLine := `{"type":"stream_event","event":{"type":"content_block_start","content_block":{"type":"tool_use","id":"toolu_01","name":"Agent"}}}`
	evs := ParseClaudeSubagentEvents(startLine, "Claude 4.6 Opus", active)
	if len(evs) != 1 || evs[0].ExternalID != "toolu_01" || evs[0].Status != "running" {
		t.Fatalf("unexpected start events: %+v", evs)
	}

	asstLine := `{"type":"assistant","message":{"content":[{"type":"tool_use","id":"toolu_01","name":"Agent","input":{"description":"Explore backend auth","prompt":"Inspect auth middleware","subagent_type":"Explore","isolation":"worktree"}}]}}`
	evs = ParseClaudeSubagentEvents(asstLine, "Claude 4.6 Opus", active)
	if len(evs) != 1 || evs[0].Title != "Explore backend auth" || evs[0].Role != "Explore" || evs[0].IsolationBadge != "独立 Worktree" {
		t.Fatalf("unexpected assistant tool_use events: %+v", evs)
	}

	resLine := `{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"toolu_01","content":"Auth middleware is in http.go"}]}}`
	evs = ParseClaudeSubagentEvents(resLine, "Claude 4.6 Opus", active)
	if len(evs) != 1 || evs[0].Status != "completed" || !strings.Contains(evs[0].FinalText, "Auth middleware") {
		t.Fatalf("unexpected tool_result events: %+v", evs)
	}

	// Non-subagent tool_result must not emit anything.
	otherRes := `{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"toolu_other","content":"ok"}]}}`
	if got := ParseClaudeSubagentEvents(otherRes, "Claude 4.6 Opus", active); len(got) != 0 {
		t.Fatalf("expected no events for non-subagent tool_result, got %+v", got)
	}
}
