package providers

import (
	"context"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

func TestClassifyToolKindAndMCPParsing(t *testing.T) {
	cases := []struct {
		toolName string
		title    string
		cmd      string
		want     string
	}{
		{"Bash", "调用工具 · Bash", "git status", "shell"},
		{"Read", "调用工具 · Read", "Read /Users/alice/repo/main.go", "read"},
		{"Edit", "调用工具 · Edit", "Edit src/app.kt", "edit"},
		{"Grep", "调用工具 · Grep", "Grep foo", "search"},
		{"WebSearch", "调用工具 · WebSearch", "WebSearch golang", "web"},
		{"mcp__flow__list_completed_shots", "调用工具 · mcp__flow__list_completed_shots", "", "mcp"},
		{"Agent", "调用工具 · Agent", "", "subagent"},
		{"TodoWrite", "调用工具 · TodoWrite", "", "plan"},
		{"custom_widget", "调用工具 · custom_widget", "", "tool"},
	}
	for _, tc := range cases {
		if got := ClassifyToolKind(tc.toolName, tc.title, tc.cmd); got != tc.want {
			t.Errorf("ClassifyToolKind(%q, %q, %q) = %q, want %q", tc.toolName, tc.title, tc.cmd, got, tc.want)
		}
	}

	srv, act, ok := ParseMCPToolParts("mcp__flow__list_completed_shots")
	if !ok || srv != "Flow" || act != "list_completed_shots" {
		t.Fatalf("ParseMCPToolParts(mcp__flow__list_completed_shots) = (%q, %q, %v), want (Flow, list_completed_shots, true)", srv, act, ok)
	}
}

func TestEnrichToolStepRedactsHomePathAndExtractsStructuredFields(t *testing.T) {
	rawInput := json.RawMessage(`{"file_path":"/Users/alice/project/src/App.kt","offset":120,"limit":40}`)
	step := EnrichToolStep(proto.BotProcessStep{
		UID:           "toolu_read_1",
		Title:         "调用工具 · Read",
		Command:       "Read /Users/alice/project/src/App.kt",
		DurationLabel: "运行中",
		Status:        "running",
	}, "Read", rawInput, nil)

	if step.ToolKind != "read" {
		t.Fatalf("expected ToolKind=read, got %q", step.ToolKind)
	}
	if step.ToolName != "Read" {
		t.Fatalf("expected ToolName=Read, got %q", step.ToolName)
	}
	if step.Status != "running" {
		t.Fatalf("expected Status=running, got %q", step.Status)
	}
	if strings.Contains(step.Target, "/Users/alice") || !strings.Contains(step.Target, "~/project/src/App.kt") {
		t.Fatalf("expected redacted target containing ~/project/src/App.kt, got %q", step.Target)
	}
	if len(step.ArgsSummary) == 0 {
		t.Fatalf("expected structured ArgsSummary for non-shell tool, got empty")
	}

	// MCP tool should produce readable action target and preserve structured args
	mcpStep := EnrichToolStep(proto.BotProcessStep{
		UID:           "toolu_mcp_1",
		Title:         "调用工具 · mcp__flow__list_completed_shots",
		DurationLabel: "运行中",
		Status:        "running",
	}, "mcp__flow__list_completed_shots", json.RawMessage(`{"project":"demo_v1","status":"done"}`), nil)
	if mcpStep.ToolKind != "mcp" {
		t.Fatalf("expected ToolKind=mcp, got %q", mcpStep.ToolKind)
	}
	if mcpStep.Target == "" {
		t.Fatalf("expected MCP action target extracted, got empty")
	}
	if len(mcpStep.ArgsSummary) < 2 {
		t.Fatalf("expected MCP args summary extracted, got %+v", mcpStep.ArgsSummary)
	}
}

func TestUpsertProcessStepPreservesOffsetStartedAtAndComputesDuration(t *testing.T) {
	off := 26
	startMs := time.Now().Add(-1500 * time.Millisecond).UnixMilli()
	steps := UpsertProcessStep(nil, proto.BotProcessStep{
		UID:             "toolu_1",
		Title:           "调用工具 · mcp__flow__list_completed_shots",
		ToolKind:        "mcp",
		ToolName:        "mcp__flow__list_completed_shots",
		Target:          "list completed shots",
		Status:          "running",
		DurationLabel:   "运行中",
		StartedAtMs:     startMs,
		AfterTextOffset: &off,
	})
	if len(steps) != 1 || steps[0].AfterTextOffset == nil || *steps[0].AfterTextOffset != 26 {
		t.Fatalf("expected initial step with AfterTextOffset=26, got %+v", steps)
	}

	// Result update arrives without AfterTextOffset / StartedAtMs / Target: must preserve all original metadata
	newOff := 99
	steps = UpsertProcessStep(steps, proto.BotProcessStep{
		UID:             "toolu_1",
		Status:          "completed",
		DurationLabel:   "已完成",
		OutputLog:       `{"shots": 8}`,
		AfterTextOffset: &newOff,
	})
	if len(steps) != 1 {
		t.Fatalf("expected 1 merged step, got %d", len(steps))
	}
	st := steps[0]
	if st.AfterTextOffset == nil || *st.AfterTextOffset != 26 {
		t.Fatalf("AfterTextOffset must remain anchored at original 26, got %+v", st.AfterTextOffset)
	}
	if st.StartedAtMs != startMs {
		t.Fatalf("StartedAtMs must be preserved, got %d want %d", st.StartedAtMs, startMs)
	}
	if st.DurationMs <= 0 {
		t.Fatalf("expected DurationMs computed from StartedAtMs, got %d", st.DurationMs)
	}
	if st.Status != "completed" || st.ToolKind != "mcp" || st.Target != "list completed shots" {
		t.Fatalf("unexpected merged step: %+v", st)
	}
	if st.OutputLog != `{"shots": 8}` {
		t.Fatalf("expected OutputLog updated, got %q", st.OutputLog)
	}
}

func TestHTTPDriverToolEmitsRunningBeforeCompletedWithMatchingUID(t *testing.T) {
	req := TurnRequest{
		Permission: "AUTO_EDIT",
		Workdir:    t.TempDir(),
		CustomTools: []CustomToolSpec{
			{Name: "mcp__flow__list_shots", IsMutating: false},
		},
		ExecuteCustomTool: func(ctx context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
			time.Sleep(5 * time.Millisecond)
			return `{"count":4}`, proto.BotProcessStep{
				Title:     "调用 Flow · list_shots",
				OutputLog: `{"count":4}`,
			}, true
		},
	}

	var emitted []proto.BotProcessStep
	cb := StreamCallbacks{
		OnProcessStep: func(step proto.BotProcessStep) {
			emitted = append(emitted, step)
		},
	}
	w, sh, ask := builtInToolPolicy(req)
	out, finalStep := executeHTTPDriverToolWithID(
		context.Background(),
		req,
		"call_flow_99",
		"mcp__flow__list_shots",
		`{"limit":10}`,
		w,
		sh,
		ask,
		cb,
		map[string]int{},
	)
	if out != `{"count":4}` {
		t.Fatalf("unexpected output: %q", out)
	}
	if len(emitted) != 2 {
		t.Fatalf("expected 2 emitted steps (running + completed), got %d: %+v", len(emitted), emitted)
	}
	if emitted[0].UID != "call_flow_99" || emitted[0].Status != "running" || emitted[0].ToolKind != "mcp" {
		t.Fatalf("first emitted step must be running mcp step with matching UID, got %+v", emitted[0])
	}
	if emitted[1].UID != "call_flow_99" || emitted[1].Status != "completed" || emitted[1].ToolKind != "mcp" {
		t.Fatalf("second emitted step must be completed mcp step with matching UID, got %+v", emitted[1])
	}
	if emitted[1].DurationMs < 0 || finalStep.UID != "call_flow_99" || finalStep.Status != "completed" {
		t.Fatalf("unexpected finalStep: %+v / emitted[1]: %+v", finalStep, emitted[1])
	}
}

func TestParseAgyACPMultilineHeredocTitleSanitizedToSingleLine(t *testing.T) {
	raw := json.RawMessage(`{
		"sessionUpdate": "tool_call",
		"toolCallId": "tc_heredoc_1",
		"kind": "execute",
		"status": "in_progress",
		"title": "python3 << 'EOF'\nimport os, sys\nfor i in range(40):\n    print(i)\nEOF"
	}`)
	_, _, step := ParseAgyACPUpdate(raw)
	if step == nil {
		t.Fatalf("expected non-nil step from ParseAgyACPUpdate")
	}
	if strings.ContainsAny(step.Title, "\r\n") {
		t.Fatalf("step.Title must never contain embedded newlines, got %q", step.Title)
	}
	if step.Title != "python3 << 'EOF'" {
		t.Fatalf("expected first-line title \"python3 << 'EOF'\", got %q", step.Title)
	}
	if step.ToolKind != "shell" {
		t.Fatalf("expected kind=execute to map to ToolKind=shell, got %q", step.ToolKind)
	}
	if !strings.Contains(step.Command, "import os, sys") {
		t.Fatalf("expected full heredoc command preserved in step.Command, got %q", step.Command)
	}
}
