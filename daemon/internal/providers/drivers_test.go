package providers

import (
	"context"
	"encoding/json"
	"fmt"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

func TestParseClaudeStreamLine(t *testing.T) {
	deltaLine := `{"type":"stream_event","session_id":"cl_123","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"Hello "}}}`
	txt, step, sid, isPartial := ParseClaudeStreamLine(deltaLine)
	if txt != "Hello " || step != nil || sid != "cl_123" || !isPartial {
		t.Fatalf("unexpected claude delta parse: txt=%q step=%v sid=%q partial=%v", txt, step, sid, isPartial)
	}

	toolLine := `{"type":"assistant","session_id":"cl_123","message":{"content":[{"type":"tool_use","name":"Bash","input":{"command":"ls -la"}}]}}`
	_, step2, sid2, _ := ParseClaudeStreamLine(toolLine)
	if step2 == nil || sid2 != "cl_123" || step2.Title == "" {
		t.Fatalf("expected tool_use step, got %+v", step2)
	}
}

func TestParseCodexStreamLine(t *testing.T) {
	msgLine := `{"type":"item.completed","thread_id":"th_99","item":{"id":"1","type":"agent_message","text":"Done checking."}}`
	txt, step, tid := ParseCodexStreamLine(msgLine)
	if txt != "Done checking." || step != nil || tid != "th_99" {
		t.Fatalf("unexpected codex msg parse: txt=%q step=%v tid=%q", txt, step, tid)
	}

	cmdLine := `{"type":"item.completed","thread_id":"th_99","item":{"id":"2","type":"command_execution","command":"go test ./...","aggregated_output":"ok","exit_code":0}}`
	_, step2, _ := ParseCodexStreamLine(cmdLine)
	if step2 == nil || step2.Command != "go test ./..." || step2.IsWarning {
		t.Fatalf("expected codex command step, got %+v", step2)
	}
}

func TestProbeSubscriptionsOnHost(t *testing.T) {
	subs, cat := ProbeSubscriptionsAndCatalog(context.Background(), nil)
	if len(subs) < 4 {
		t.Fatalf("expected at least 4 provider subscriptions, got %d", len(subs))
	}
	if len(cat) == 0 {
		t.Fatalf("expected non-empty model catalog")
	}
	installedCount := 0
	for _, s := range subs {
		if s.Installed {
			installedCount++
		}
	}
	t.Logf("Detected %d installed providers out of %d, catalog models=%d", installedCount, len(subs), len(cat))
}

func TestParseAgyStreamLine(t *testing.T) {
	initLine := `{"event":"init","conversation_id":"5107847d-a57e-4328-905a-7097b9ad916e","init":{"model":"gemini-3.8-flash"}}`
	txt, step, cid, isFinal := ParseAgyStreamLine(initLine)
	if txt != "" || step != nil || cid != "5107847d-a57e-4328-905a-7097b9ad916e" || isFinal {
		t.Fatalf("unexpected agy init parse: txt=%q step=%v cid=%q final=%v", txt, step, cid, isFinal)
	}

	deltaLine := `{"event":"step_update","step_update":{"conversation_id":"5107847d-a57e-4328-905a-7097b9ad916e","state":"DONE","step_type":"agent_response","text_delta":"OK\n"}}`
	txt2, _, cid2, isFinal2 := ParseAgyStreamLine(deltaLine)
	if txt2 != "OK\n" || cid2 != "5107847d-a57e-4328-905a-7097b9ad916e" || isFinal2 {
		t.Fatalf("unexpected agy delta parse: txt=%q cid=%q final=%v", txt2, cid2, isFinal2)
	}

	resLine := `{"event":"result","result":{"conversation_id":"5107847d-a57e-4328-905a-7097b9ad916e","status":"SUCCESS","response":"OK\n"}}`
	txt3, _, cid3, isFinal3 := ParseAgyStreamLine(resLine)
	if txt3 != "OK\n" || cid3 != "5107847d-a57e-4328-905a-7097b9ad916e" || !isFinal3 {
		t.Fatalf("unexpected agy result parse: txt=%q cid=%q final=%v", txt3, cid3, isFinal3)
	}
}

func TestResolveModelSlug(t *testing.T) {
	_, cat := ProbeSubscriptionsAndCatalog(context.Background(), nil)
	if len(cat) == 0 {
		t.Fatal("expected catalog")
	}
	slug, name := ResolveModelSlug("ChatGPT", "GPT-6.2-Sol")
	if slug == "" || name == "" {
		t.Fatalf("expected valid codex resolution, got slug=%q name=%q", slug, name)
	}
	dsSlug, dsName := ResolveModelSlug("DeepSeek", "DeepSeek R2")
	if dsSlug == "" || dsName == "" {
		t.Fatalf("expected legacy fallback resolution for DeepSeek, got slug=%q name=%q", dsSlug, dsName)
	}
}

func TestAppendCodexSegmentParagraphSpacing(t *testing.T) {
	var sb strings.Builder
	var deltas []string
	onDelta := func(d string) { deltas = append(deltas, d) }

	AppendCodexSegment(&sb, "我会按原信的章节展开。", onDelta)
	AppendCodexSegment(&sb, "# 正文", onDelta)
	if got := sb.String(); got != "我会按原信的章节展开。\n\n# 正文" {
		t.Fatalf("expected double-newline paragraph break, got %q", got)
	}
	if joined := strings.Join(deltas, ""); joined != sb.String() {
		t.Fatalf("expected deltas %q to match builder %q", joined, sb.String())
	}

	// Single trailing newline should only append one more newline, and prefix updates append suffix cleanly.
	var sb2 strings.Builder
	AppendCodexSegment(&sb2, "第一段\n", nil)
	AppendCodexSegment(&sb2, "第二段", nil)
	if got := sb2.String(); got != "第一段\n\n第二段" {
		t.Fatalf("expected normalized double-newline break, got %q", got)
	}
	AppendCodexSegment(&sb2, "第一段\n\n第二段继续", nil)
	if got := sb2.String(); got != "第一段\n\n第二段继续" {
		t.Fatalf("expected incremental prefix delta to append cleanly, got %q", got)
	}
}

func TestEffortMappingAndLegacyAgyNormalization(t *testing.T) {
	if got := mapCodexEffort("ULTRA"); got != "ultra" {
		t.Fatalf("expected ULTRA -> ultra, got %q", got)
	}
	if got := mapCodexEffort("MAX"); got != "max" {
		t.Fatalf("expected MAX -> max, got %q", got)
	}
	if got := mapCodexEffort("XHIGH"); got != "xhigh" {
		t.Fatalf("expected XHIGH -> xhigh, got %q", got)
	}
	if got := mapAgyEffort("XHIGH"); got != "xhigh" {
		t.Fatalf("expected agy XHIGH -> xhigh, got %q", got)
	}
	orchOpt := &proto.ModelOption{Provider: "Antigravity", Slug: "gemini-pro-orchestrator", SupportedEfforts: []string{}, DefaultEffort: "NONE"}
	if got := CoerceEffortForOption(orchOpt, "HIGH"); got != "" || mapAgyEffort(got) != "" {
		t.Fatalf("expected Orchestrator fixed effort to coerce to empty flag, got %q", got)
	}
	base, eff := NormalizeLegacyAgyModel("Gemini 4 Neon (Low)")
	if base != "Gemini 4 Neon" || eff != "LOW" {
		t.Fatalf("expected Gemini 4 Neon / LOW, got %q / %q", base, eff)
	}
	keepBase, keepEff := NormalizeLegacyAgyModel("GPT-OSS 120B (Medium)")
	if keepBase != "GPT-OSS 120B (Medium)" || keepEff != "" {
		t.Fatalf("must preserve GPT-OSS 120B (Medium), got %q / %q", keepBase, keepEff)
	}
}

func TestParseThinkingAndToolLifecycleDeltas(t *testing.T) {
	// Claude thinking_delta + tool_use -> tool_result upsert
	_, thinkC, _, sidC, partialC := ParseClaudeStreamLineDetailed(`{"type":"stream_event","session_id":"s1","event":{"type":"content_block_delta","delta":{"type":"thinking_delta","thinking":"先梳理依赖..."}}}`)
	if !partialC || sidC != "s1" || thinkC != "先梳理依赖..." {
		t.Fatalf("unexpected claude thinking parse: %q %q %v", thinkC, sidC, partialC)
	}
	_, _, stStart, _, _ := ParseClaudeStreamLineDetailed(`{"type":"stream_event","session_id":"s1","event":{"type":"content_block_start","content_block":{"type":"tool_use","id":"tu_1","name":"Bash"}}}`)
	_, _, stDone, _, _ := ParseClaudeStreamLineDetailed(`{"type":"user","session_id":"s1","message":{"content":[{"type":"tool_result","tool_use_id":"tu_1","content":"ok\nline2","is_error":false}]}}`)
	if stStart == nil || stDone == nil {
		t.Fatal("expected claude tool steps")
	}
	merged := UpsertProcessStep(nil, *stStart)
	merged = UpsertProcessStep(merged, *stDone)
	if len(merged) != 1 || merged[0].Title != "调用工具 · Bash" || merged[0].DurationLabel != "已完成" || !strings.Contains(merged[0].OutputLog, "ok") {
		t.Fatalf("unexpected merged claude steps: %+v", merged)
	}

	// Codex reasoning + command started/completed upsert
	_, thinkX, _, tidX := ParseCodexStreamLineDetailed(`{"type":"item.completed","thread_id":"th1","item":{"id":"r1","type":"reasoning","text":"检查边界条件"}}`)
	if thinkX != "检查边界条件" || tidX != "th1" {
		t.Fatalf("unexpected codex reasoning: %q %q", thinkX, tidX)
	}
	_, _, codexStart, _ := ParseCodexStreamLineDetailed(`{"type":"item.started","thread_id":"th1","item":{"id":"cmd_1","type":"command_execution","command":"go test ./..."}}`)
	_, _, codexDone, _ := ParseCodexStreamLineDetailed(`{"type":"item.completed","thread_id":"th1","item":{"id":"cmd_1","type":"command_execution","command":"go test ./...","aggregated_output":"PASS","exit_code":0}}`)
	var cxSteps []proto.BotProcessStep
	cxSteps = UpsertProcessStep(cxSteps, *codexStart)
	cxSteps = UpsertProcessStep(cxSteps, *codexDone)
	if len(cxSteps) != 1 || cxSteps[0].DurationLabel != "exit 0" || cxSteps[0].OutputLog != "PASS" {
		t.Fatalf("unexpected merged codex steps: %+v", cxSteps)
	}

	// Agy ACP session/update thought, message, tool_call -> tool_call_update, plan
	_, agyThink, _ := ParseAgyACPUpdate([]byte(`{"sessionUpdate":"agent_thought_chunk","content":{"type":"text","text":"思考中"}}`))
	agyTxt, _, _ := ParseAgyACPUpdate([]byte(`{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"结论"}}`))
	_, _, agyToolStart := ParseAgyACPUpdate([]byte(`{"sessionUpdate":"tool_call","toolCallId":"c1","name":"run_command","args":{"CommandLine":"ls -la"},"status":"in_progress"}`))
	_, _, agyToolDone := ParseAgyACPUpdate([]byte(`{"sessionUpdate":"tool_call_update","toolCallId":"c1","name":"run_command","status":"completed","rawOutput":"bin cmd"}`))
	_, _, agyPlan := ParseAgyACPUpdate([]byte(`{"sessionUpdate":"plan","entries":[{"content":"检查状态","status":"completed"}]}`))
	if agyThink != "思考中" || agyTxt != "结论" || agyPlan == nil {
		t.Fatalf("unexpected agy ACP update parse: think=%q txt=%q plan=%v", agyThink, agyTxt, agyPlan)
	}
	var acpSteps []proto.BotProcessStep
	acpSteps = UpsertProcessStep(acpSteps, *agyToolStart)
	acpSteps = UpsertProcessStep(acpSteps, *agyToolDone)
	if len(acpSteps) != 1 || acpSteps[0].DurationLabel != "已完成" || !strings.Contains(acpSteps[0].Command, "ls -la") {
		t.Fatalf("unexpected merged agy ACP steps: %+v", acpSteps)
	}

	// Agy CLI fallback stream-json with tool_info parameters & thinking_tokens
	_, _, cliStep, tt, _, _ := ParseAgyStreamLineDetailed(`{"event":"step_update","step_update":{"step_index":2,"state":"DONE","step_type":"tool","tool_name":"run_command","duration_seconds":0.42,"usage":{"thinking_tokens":128},"tool_info":{"name":"run_command","parameters":{"CommandLine":"go test"}}}}`)
	if cliStep == nil || tt != 128 || cliStep.UID != "agy_step_2" || cliStep.DurationLabel != "0.42s" || !strings.Contains(cliStep.Command, "go test") {
		t.Fatalf("unexpected agy CLI step parse: step=%+v tt=%d", cliStep, tt)
	}
}

func TestResolveSafeWorkdirPathRejectsSymlinkEscape(t *testing.T) {
	workDir := t.TempDir()
	outsideDir := t.TempDir()
	outsideFile := filepath.Join(outsideDir, "secret.txt")
	if err := os.WriteFile(outsideFile, []byte("secret"), 0o600); err != nil {
		t.Fatal(err)
	}
	subDir := filepath.Join(workDir, "sub")
	if err := os.MkdirAll(subDir, 0o755); err != nil {
		t.Fatal(err)
	}
	okTarget, err := resolveSafeWorkdirPath(workDir, "sub/ok.txt")
	if err != nil || !strings.Contains(okTarget, "ok.txt") {
		t.Fatalf("expected valid path inside workdir, got target=%q err=%v", okTarget, err)
	}
	if _, err := resolveSafeWorkdirPath(workDir, "../outside.txt"); err == nil {
		t.Fatalf("expected traversal ../outside.txt to be rejected")
	}
	symPath := filepath.Join(workDir, "escape")
	if err := os.Symlink(outsideDir, symPath); err != nil {
		t.Fatalf("symlink failed: %v", err)
	}
	if _, err := resolveSafeWorkdirPath(workDir, "escape/secret.txt"); err == nil {
		t.Fatalf("expected symlink pointing outside workdir to be rejected")
	}
}

func TestAgyACPOutputUnwrapBoilerplateCleanAndWorkdirFallback(t *testing.T) {
	// 1. JSON {"output": ...} with Antigravity headers and Command failed to run -> unwrapped & marked warning
	rawUpdate := []byte(`{"sessionUpdate":"tool_call_update","toolCallId":"tc_cmd","name":"run_command","status":"completed","rawOutput":{"output":"Created At: 2026-11-30T13:44:16+08:00\nCompleted At: 2026-11-30T13:44:16+08:00\nCommand failed to run: /Users/demo/Workspace: no such file or directory"}}`)
	_, _, step := ParseAgyACPUpdate(rawUpdate)
	if step == nil {
		t.Fatal("expected parsed tool_call_update step")
	}
	if strings.Contains(step.OutputLog, `{"output"`) || strings.Contains(step.OutputLog, "Created At:") {
		t.Fatalf("expected JSON wrapper and Created At boilerplate stripped, got %q", step.OutputLog)
	}
	if !strings.HasPrefix(step.OutputLog, "Command failed to run:") {
		t.Fatalf("expected Command failed to run body, got %q", step.OutputLog)
	}
	if !step.IsWarning || step.DurationLabel != "未就绪" {
		t.Fatalf("expected warning step with 未就绪 label, got warn=%v dur=%q", step.IsWarning, step.DurationLabel)
	}

	// 2. Clean exited-0 boilerplate while keeping actual command output
	cleaned := cleanToolOutputBoilerplate("Created At: 2026-11-30T17:00:00+08:00\nCompleted At: 2026-11-30T17:00:01+08:00\nCommand exited with code 0.\n\nCommand output:\nok  all checks passed\n")
	if cleaned != "ok  all checks passed" {
		t.Fatalf("expected clean output body, got %q", cleaned)
	}

	// 3. resolveExistingWorkdir creates missing dir automatically
	missingDir := filepath.Join(t.TempDir(), "nested", "workspace")
	resolved := resolveExistingWorkdir(missingDir)
	if resolved != missingDir {
		t.Fatalf("expected resolved=%q, got %q", missingDir, resolved)
	}
	if st, err := os.Stat(resolved); err != nil || !st.IsDir() {
		t.Fatalf("expected created directory at %q, err=%v", resolved, err)
	}
}

func TestRunAgyACPResumeAndLoadReplaySuppression(t *testing.T) {
	if _, err := os.Stat("/usr/bin/python3"); err != nil {
		t.Skip("python3 required for fake agy ACP test script")
	}

	writeFakeAgy := func(t *testing.T, advertiseResume bool, logFile string) string {
		t.Helper()
		dir := t.TempDir()
		script := filepath.Join(dir, "agy")
		capsJSON := `{"loadSession":true,"sessionCapabilities":{"load":{}}}`
		if advertiseResume {
			capsJSON = `{"loadSession":true,"sessionCapabilities":{"resume":{},"load":{}}}`
		}
		py := `#!/usr/bin/env python3
import json, sys

log_path = ` + `"` + logFile + `"` + `
caps = json.loads('''` + capsJSON + `''')

for raw in sys.stdin:
    line = raw.strip()
    if not line:
        continue
    msg = json.loads(line)
    mid = msg.get("id")
    method = msg.get("method", "")
    with open(log_path, "a", encoding="utf-8") as f:
        f.write(method + "\n")
    if method == "initialize":
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"protocolVersion":1,"agentCapabilities":caps}}) + "\n")
        sys.stdout.flush()
    elif method == "session/resume":
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"sessionId":msg["params"]["sessionId"]}}) + "\n")
        sys.stdout.flush()
    elif method == "session/load":
        # Simulate real agy acp replaying prior turn BEFORE returning session/load result
        for upd in [
            {"sessionUpdate":"agent_thought_chunk","content":{"type":"text","text":"Turn1 old thought repeated"}},
            {"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"Turn1 old answer repeated"}},
            {"sessionUpdate":"tool_call","toolCallId":"tc_old","title":"Bash","status":"completed"},
        ]:
            sys.stdout.write(json.dumps({"jsonrpc":"2.0","method":"session/update","params":{"sessionId":msg["params"]["sessionId"],"update":upd}}) + "\n")
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":mid,"result":{}}) + "\n")
        sys.stdout.flush()
    elif method == "session/set_config_option":
        # Even config acks might arrive alongside trailing updates before prompt
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":mid,"result":{}}) + "\n")
        sys.stdout.flush()
    elif method == "session/prompt":
        for upd in [
            {"sessionUpdate":"agent_thought_chunk","content":{"type":"text","text":"Turn2 fresh thought"}},
            {"sessionUpdate":"tool_call","toolCallId":"tc_new","title":"Read","status":"completed"},
            {"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"Turn2 fresh answer"}},
        ]:
            sys.stdout.write(json.dumps({"jsonrpc":"2.0","method":"session/update","params":{"sessionId":msg["params"]["sessionId"],"update":upd}}) + "\n")
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"stopReason":"end_turn","usage":{"inputTokens":10,"outputTokens":20,"thoughtTokens":5}}}) + "\n")
        sys.stdout.flush()
        break
`
		if err := os.WriteFile(script, []byte(py), 0o755); err != nil {
			t.Fatal(err)
		}
		return script
	}

	// Subcase 1: advertise session/resume -> uses session/resume (never session/load)
	resumeLog := filepath.Join(t.TempDir(), "resume_calls.log")
	bin1 := writeFakeAgy(t, true, resumeLog)
	var streamedText1, streamedThink1 strings.Builder
	res1 := runAgyACP(context.Background(), bin1, TurnRequest{
		Provider:          "Antigravity",
		Model:             "Gemini 4 Neon",
		Prompt:            "Follow-up question",
		Workdir:           t.TempDir(),
		ProviderSessionID: "deea75f2-a4c6-43c5-b48c-9d24378f41fd",
	}, StreamCallbacks{
		OnTextDelta:     func(d string) { streamedText1.WriteString(d) },
		OnThinkingDelta: func(d string) { streamedThink1.WriteString(d) },
	})
	if res1.Error != nil {
		t.Fatalf("resume subcase failed: %v", res1.Error)
	}
	if res1.FullText != "Turn2 fresh answer" || streamedText1.String() != "Turn2 fresh answer" {
		t.Fatalf("unexpected resume FullText=%q streamed=%q", res1.FullText, streamedText1.String())
	}
	calls1Bytes, _ := os.ReadFile(resumeLog)
	calls1 := string(calls1Bytes)
	if !strings.Contains(calls1, "session/resume") || strings.Contains(calls1, "session/load") {
		t.Fatalf("expected session/resume without session/load, got RPC log:\n%s", calls1)
	}

	// Subcase 2: without session/resume capability -> falls back to session/load & drops pre-prompt replay
	loadLog := filepath.Join(t.TempDir(), "load_calls.log")
	bin2 := writeFakeAgy(t, false, loadLog)
	var streamedText2, streamedThink2 strings.Builder
	var streamedSteps2 []proto.BotProcessStep
	res2 := runAgyACP(context.Background(), bin2, TurnRequest{
		Provider:          "Antigravity",
		Model:             "Gemini 4 Neon",
		Prompt:            "Follow-up question",
		Workdir:           t.TempDir(),
		ProviderSessionID: "deea75f2-a4c6-43c5-b48c-9d24378f41fd",
	}, StreamCallbacks{
		OnTextDelta:     func(d string) { streamedText2.WriteString(d) },
		OnThinkingDelta: func(d string) { streamedThink2.WriteString(d) },
		OnProcessStep:   func(st proto.BotProcessStep) { streamedSteps2 = UpsertProcessStep(streamedSteps2, st) },
	})
	if res2.Error != nil {
		t.Fatalf("load fallback subcase failed: %v", res2.Error)
	}
	if res2.FullText != "Turn2 fresh answer" || streamedText2.String() != "Turn2 fresh answer" {
		t.Fatalf("expected Turn1 replay suppressed in text, got FullText=%q streamed=%q", res2.FullText, streamedText2.String())
	}
	if res2.ThinkingText != "Turn2 fresh thought" || streamedThink2.String() != "Turn2 fresh thought" {
		t.Fatalf("expected Turn1 replay suppressed in thinking, got ThinkingText=%q streamed=%q", res2.ThinkingText, streamedThink2.String())
	}
	if len(res2.Steps) != 1 || res2.Steps[0].UID != "tc_new" || len(streamedSteps2) != 1 {
		t.Fatalf("expected only tc_new step, got res2.Steps=%+v streamedSteps2=%+v", res2.Steps, streamedSteps2)
	}
}

func TestParseClaudeStreamLineIgnoresUserTextAndSeparatesBlocks(t *testing.T) {
	// 1. User message with echoed text + tool_result must NOT leak user text into assistant text
	userLine := `{"type":"user","session_id":"cl_abc","message":{"content":[{"type":"text","text":"echoed user prompt"},{"type":"thinking","thinking":"user hidden"},{"type":"tool_result","tool_use_id":"tu_1","content":"ok"}]}}`
	txt, think, step, sid, partial := ParseClaudeStreamLineDetailed(userLine)
	if txt != "" || think != "" || sid != "cl_abc" || partial {
		t.Fatalf("expected user text/thinking ignored, got txt=%q think=%q sid=%q partial=%v", txt, think, sid, partial)
	}
	if step == nil || step.UID != "tu_1" || step.DurationLabel != "已完成" {
		t.Fatalf("expected tool_result step preserved, got %+v", step)
	}

	// 2. End-to-end runClaudeOnce keeps block break between tool-separated text blocks and ignores final result duplicate
	fakeClaude := filepath.Join(t.TempDir(), "claude")
	script := `#!/bin/sh
cat <<'EOF'
{"type":"stream_event","session_id":"cl_xyz","event":{"type":"content_block_start","content_block":{"type":"text"}}}
{"type":"stream_event","session_id":"cl_xyz","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"First part."}}}
{"type":"stream_event","session_id":"cl_xyz","event":{"type":"content_block_start","content_block":{"type":"tool_use","id":"tu_2","name":"Bash"}}}
{"type":"user","session_id":"cl_xyz","message":{"content":[{"type":"text","text":"Should never appear"},{"type":"tool_result","tool_use_id":"tu_2","content":"done"}]}}
{"type":"stream_event","session_id":"cl_xyz","event":{"type":"content_block_start","content_block":{"type":"text"}}}
{"type":"stream_event","session_id":"cl_xyz","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"Second part."}}}
{"type":"assistant","session_id":"cl_xyz","message":{"content":[{"type":"text","text":"First part.Second part."}]}}
{"type":"result","session_id":"cl_xyz","result":"First part.\n\nSecond part."}
EOF
`
	if err := os.WriteFile(fakeClaude, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	var streamed strings.Builder
	res := runClaudeOnce(context.Background(), fakeClaude, TurnRequest{
		Provider: "Claude",
		Model:    "Claude Opus 4.7",
		Prompt:   "Run check",
		Workdir:  t.TempDir(),
	}, false, StreamCallbacks{
		OnTextDelta: func(d string) { streamed.WriteString(d) },
	})
	if res.Error != nil {
		t.Fatalf("runClaudeOnce failed: %v", res.Error)
	}
	want := "First part.\n\nSecond part."
	if res.FullText != want || streamed.String() != want {
		t.Fatalf("expected %q, got FullText=%q streamed=%q", want, res.FullText, streamed.String())
	}
}

func TestResolveAttachmentPathsMimeSniffingAndMultimodalMessageBuilders(t *testing.T) {
	uploadsDir := t.TempDir()
	spacedDir := filepath.Join(uploadsDir, "my folder")
	if err := os.MkdirAll(spacedDir, 0o755); err != nil {
		t.Fatal(err)
	}
	pngBytes := []byte{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00}
	localFile := filepath.Join(spacedDir, "测试 截图.png")
	if err := os.WriteFile(localFile, pngBytes, 0o600); err != nil {
		t.Fatal(err)
	}
	expectedLocalReal, err := filepath.EvalSymlinks(localFile)
	if err != nil {
		expectedLocalReal = localFile
	}

	// 1. file:// URL with spaces & CJK inside uploadsDir resolves accurately
	fileURI := (&url.URL{Scheme: "file", Path: localFile}).String()
	gotLocal := ResolveAttachmentLocalPath(proto.Attachment{
		ID:        "a1",
		Kind:      "IMAGE",
		Name:      "测试 截图.png",
		URIString: &fileURI,
	}, uploadsDir)
	if gotLocal != expectedLocalReal {
		t.Fatalf("expected resolved local path %q, got %q", expectedLocalReal, gotLocal)
	}

	// 1b. Arbitrary host file outside authorized attachment roots MUST be rejected
	outsideFile := filepath.Join(t.TempDir(), "secret.txt")
	_ = os.WriteFile(outsideFile, []byte("TOP_SECRET"), 0o600)
	outsideURI := (&url.URL{Scheme: "file", Path: outsideFile}).String()
	if gotEsc := ResolveAttachmentLocalPath(proto.Attachment{
		ID:        "a_esc",
		Kind:      "FILE",
		Name:      "secret.txt",
		URIString: &outsideURI,
	}, uploadsDir); gotEsc != "" {
		t.Fatalf("SECURITY VIOLATION: resolved unauthorized host file outside uploadsDir: %q", gotEsc)
	}

	// 2. /v1/attachments/<name> resolves inside uploadsDir and magic-byte sniffing detects image/png
	remoteFile := filepath.Join(uploadsDir, "remote_img_noext")
	if err := os.WriteFile(remoteFile, pngBytes, 0o600); err != nil {
		t.Fatal(err)
	}
	expectedRemoteReal, err := filepath.EvalSymlinks(remoteFile)
	if err != nil {
		expectedRemoteReal = remoteFile
	}
	dlURI := "/v1/attachments/remote_img_noext"
	gotUpload := ResolveAttachmentLocalPath(proto.Attachment{
		ID:        "a2",
		Kind:      "IMAGE",
		Name:      "remote_img_noext",
		URIString: &dlURI,
	}, uploadsDir)
	if gotUpload != expectedRemoteReal {
		t.Fatalf("expected resolved upload path %q, got %q", expectedRemoteReal, gotUpload)
	}
	if mime := DetectFileMimeType(gotUpload, "remote_img_noext"); mime != "image/png" {
		t.Fatalf("expected sniffed mime image/png, got %q", mime)
	}

	// 3. Anthropic & Gemini builders preserve image and PDF multimodal blocks when includeBinary=true
	pdfPath := filepath.Join(uploadsDir, "doc.pdf")
	if err := os.WriteFile(pdfPath, []byte("%PDF-1.4\n1 0 obj\n<<>>\nendobj\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	atts := []proto.Attachment{
		{ID: "img1", Kind: "IMAGE", Name: "pic.png", URIString: &dlURI},
		{ID: "pdf1", Kind: "FILE", Name: "doc.pdf", URIString: &pdfPath},
	}

	anthMsg := buildSingleAnthropicMessage(context.Background(), "user", "Analyze both files", atts, uploadsDir, true)
	rawAnth, _ := json.Marshal(anthMsg)
	anthStr := string(rawAnth)
	if !strings.Contains(anthStr, `"type":"image"`) || !strings.Contains(anthStr, `"type":"document"`) || !strings.Contains(anthStr, `"media_type":"application/pdf"`) {
		t.Fatalf("expected Anthropic image + PDF document blocks, got %s", anthStr)
	}

	gemContent := buildSingleGeminiContent("user", "Analyze both files", atts, uploadsDir, true)
	rawGem, _ := json.Marshal(gemContent)
	gemStr := string(rawGem)
	if !strings.Contains(gemStr, `"inlineData"`) || !strings.Contains(gemStr, `"mimeType":"image/png"`) || !strings.Contains(gemStr, `"mimeType":"application/pdf"`) {
		t.Fatalf("expected Gemini inlineData image + PDF parts, got %s", gemStr)
	}
}

func TestDanglingSymlinkWriteEscapeBlocked(t *testing.T) {
	wsDir := t.TempDir()
	outsideDir := t.TempDir()
	outsideTarget := filepath.Join(outsideDir, "pwned_new_file.txt")
	danglingLink := filepath.Join(wsDir, "evil_link")
	if err := os.Symlink(outsideTarget, danglingLink); err != nil {
		t.Fatal(err)
	}
	if _, err := resolveSafeWorkdirPath(wsDir, "evil_link"); err == nil {
		t.Fatalf("SECURITY VIOLATION: dangling symlink escaping workspace was allowed")
	}
	res, step := executeBuiltInTool(context.Background(), wsDir, "write_file", `{"path":"evil_link","content":"pwn"}`, true, StreamCallbacks{})
	if !step.IsWarning || !strings.Contains(res, "escapes workspace") {
		t.Fatalf("expected write_file via dangling symlink to be blocked, got res=%q step=%+v", res, step)
	}
	if _, err := os.Stat(outsideTarget); err == nil {
		t.Fatalf("SECURITY VIOLATION: dangling symlink write created file outside workspace")
	}
}

func TestBuildCodexExecArgsNoConflictingFlags(t *testing.T) {
	containsFlag := func(args []string, flag string) bool {
		for _, a := range args {
			if a == flag {
				return true
			}
		}
		return false
	}

	// FULL_ACCESS must use --dangerously-bypass-approvals-and-sandbox WITHOUT -a/--ask-for-approval
	// because codex CLI rejects combining the two flags.
	fullArgs := buildCodexExecArgs(TurnRequest{
		Provider:        "ChatGPT",
		Model:           "GPT-6.2-Sol",
		ReasoningEffort: "MEDIUM",
		Permission:      "FULL_ACCESS",
		Workdir:         t.TempDir(),
	}, true, "hello")
	if !containsFlag(fullArgs, "--dangerously-bypass-approvals-and-sandbox") {
		t.Fatalf("FULL_ACCESS missing --dangerously-bypass-approvals-and-sandbox: %v", fullArgs)
	}
	if containsFlag(fullArgs, "-a") || containsFlag(fullArgs, "--ask-for-approval") {
		t.Fatalf("FULL_ACCESS must NOT pass -a/--ask-for-approval alongside --dangerously-bypass-approvals-and-sandbox: %v", fullArgs)
	}

	// AUTO_EDIT passes -a never with -s workspace-write (and NOT --dangerously-bypass-approvals-and-sandbox).
	autoArgs := buildCodexExecArgs(TurnRequest{
		Provider:   "ChatGPT",
		Model:      "GPT-6.2-Sol",
		Permission: "AUTO_EDIT",
		Workdir:    t.TempDir(),
	}, true, "hello")
	if !containsFlag(autoArgs, "-a") || !containsFlag(autoArgs, "-s") {
		t.Fatalf("AUTO_EDIT should pass -a never and -s workspace-write: %v", autoArgs)
	}
	if containsFlag(autoArgs, "--dangerously-bypass-approvals-and-sandbox") {
		t.Fatalf("AUTO_EDIT must NOT pass --dangerously-bypass-approvals-and-sandbox: %v", autoArgs)
	}

	// READ_ONLY / APPROVAL / PlanMode use -s read-only with neither -a nor bypass flag.
	for _, tc := range []struct {
		name string
		req  TurnRequest
	}{
		{"READ_ONLY", TurnRequest{Permission: "READ_ONLY"}},
		{"APPROVAL", TurnRequest{Permission: "APPROVAL"}},
		{"PlanModeOverFullAccess", TurnRequest{Permission: "FULL_ACCESS", PlanMode: true}},
	} {
		args := buildCodexExecArgs(tc.req, true, "hello")
		if !containsFlag(args, "-s") || !containsFlag(args, "read-only") {
			t.Fatalf("%s expected -s read-only: %v", tc.name, args)
		}
		if containsFlag(args, "-a") || containsFlag(args, "--dangerously-bypass-approvals-and-sandbox") {
			t.Fatalf("%s must not pass -a or bypass flag: %v", tc.name, args)
		}
	}
}

func TestFallbackModelIsolationAndExhaustedAgyDefaultSkip(t *testing.T) {
	catalogMu.Lock()
	prevCatalog := append([]proto.ModelOption(nil), cachedCatalog...)
	cachedCatalog = []proto.ModelOption{
		{Provider: "Antigravity", Slug: "claude-opus-5-5", Name: "Claude Opus 5.5", Tag: "周额度 0%"},
		{Provider: "Antigravity", Slug: "gemini-4-neon", Name: "Gemini 4 Neon", Tag: "默认主力"},
		{Provider: "ChatGPT", Slug: "gpt-6.2-sol", Name: "GPT-6.2-Sol", Tag: "支持极速"},
	}
	catalogMu.Unlock()
	defer func() {
		catalogMu.Lock()
		cachedCatalog = prevCatalog
		catalogMu.Unlock()
	}()

	// Default fallback resolution for Antigravity must skip 0%-quota 3P model.
	opt := ResolveModelOption("Antigravity", "")
	if opt == nil || opt.Slug != "gemini-4-neon" {
		t.Fatalf("expected Antigravity fallback default to skip 0%% quota model, got %+v", opt)
	}

	// Never leak a ChatGPT model name into Antigravity on fallback, nor pick an exhausted 3P model.
	if got := resolveFallbackModelForProvider("Antigravity", "GPT-6.2-Sol"); got != "" {
		t.Fatalf("expected empty fallback model when GPT-6.2-Sol does not belong to Antigravity, got %q", got)
	}
	if got := resolveFallbackModelForProvider("Antigravity", "Claude Opus 5.5"); got != "" {
		t.Fatalf("expected empty fallback model for exhausted Antigravity 3P model, got %q", got)
	}
	if got := resolveFallbackModelForProvider("Antigravity", "Gemini 4 Neon"); got != "Gemini 4 Neon" {
		t.Fatalf("expected healthy Antigravity fallback model to pass through, got %q", got)
	}
}

func TestPrepareClaudeLaunchNoSecretsOnArgvAndStdinDelivery(t *testing.T) {
	secretSys := "[身份与角色自知] @colab colab_grabber.py dispatch_teammates_parallel"
	secretToken := "milo-secret-mcp-token-xyz"
	userPrompt := "继续抢其他的"

	req := TurnRequest{
		Provider:     "Claude",
		Model:        "Claude Opus 5.5",
		Permission:   "FULL_ACCESS",
		SystemPrompt: secretSys,
		Prompt:       userPrompt,
		Messages: []proto.TurnMessage{
			{Role: "user", Text: "之前聊的视频风格"},
			{Role: "assistant", Text: "微缩 CG 风格"},
			{Role: "user", Text: userPrompt},
		},
		MiloMCP: &MiloMCPConfig{
			Command: "/usr/local/bin/milo",
			Args:    []string{"mcp"},
			Env:     map[string]string{"MILO_TOKEN": secretToken},
		},
	}

	args, stdinPrompt, cleanup, err := prepareClaudeLaunch(req, true)
	if err != nil {
		t.Fatalf("prepareClaudeLaunch failed: %v", err)
	}
	joinedArgs := strings.Join(args, " ")
	for _, forbidden := range []string{"--append-system-prompt ", "@colab", "colab_grabber.py", "dispatch_teammates_parallel", secretToken, userPrompt} {
		if strings.Contains(joinedArgs, forbidden) {
			t.Fatalf("SECURITY VIOLATION: argv leaked %q: %v", forbidden, args)
		}
	}
	var sysFile, mcpFile string
	for i := 0; i < len(args)-1; i++ {
		if args[i] == "--append-system-prompt-file" {
			sysFile = args[i+1]
		}
		if args[i] == "--mcp-config" {
			mcpFile = args[i+1]
		}
	}
	if sysFile == "" || mcpFile == "" {
		t.Fatalf("expected --append-system-prompt-file and --mcp-config temp file paths, got args=%v", args)
	}
	rawSys, err := os.ReadFile(sysFile)
	if err != nil || string(rawSys) != secretSys {
		t.Fatalf("system prompt temp file mismatch: err=%v content=%q", err, string(rawSys))
	}
	rawMCP, err := os.ReadFile(mcpFile)
	if err != nil || !strings.Contains(string(rawMCP), secretToken) {
		t.Fatalf("mcp config temp file mismatch: err=%v content=%q", err, string(rawMCP))
	}
	if !strings.Contains(stdinPrompt, "之前聊的视频风格") || !strings.Contains(stdinPrompt, userPrompt) {
		t.Fatalf("expected stdinPrompt to carry history and user prompt, got %q", stdinPrompt)
	}
	cleanup()
	if _, err := os.Stat(sysFile); err == nil {
		t.Fatalf("expected cleanup to delete sys temp file %s", sysFile)
	}
	if _, err := os.Stat(mcpFile); err == nil {
		t.Fatalf("expected cleanup to delete mcp temp file %s", mcpFile)
	}

	// End-to-end runClaudeOnce verifies stdin + file-based system prompt delivery with fake CLI.
	tmpDir := t.TempDir()
	argvOut := filepath.Join(tmpDir, "argv.txt")
	stdinOut := filepath.Join(tmpDir, "stdin.txt")
	sysOut := filepath.Join(tmpDir, "sys.txt")
	fakeClaude := filepath.Join(tmpDir, "claude")
	script := `#!/bin/sh
printf '%s\n' "$@" > "` + argvOut + `"
prev=""
for arg in "$@"; do
  if [ "$prev" = "--append-system-prompt-file" ]; then
    cat "$arg" > "` + sysOut + `"
  fi
  prev="$arg"
done
cat > "` + stdinOut + `"
cat <<'EOF'
{"type":"result","session_id":"cl_safe","result":"OK"}
EOF
`
	if err := os.WriteFile(fakeClaude, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	req.Workdir = tmpDir
	res := runClaudeOnce(context.Background(), fakeClaude, req, false, StreamCallbacks{})
	if res.Error != nil || res.FullText != "OK" {
		t.Fatalf("runClaudeOnce failed: err=%v full=%q", res.Error, res.FullText)
	}
	gotArgv, _ := os.ReadFile(argvOut)
	if strings.Contains(string(gotArgv), "@colab") || strings.Contains(string(gotArgv), secretToken) || strings.Contains(string(gotArgv), userPrompt) {
		t.Fatalf("fake claude saw leaked content in argv: %q", string(gotArgv))
	}
	gotSys, _ := os.ReadFile(sysOut)
	if string(gotSys) != secretSys {
		t.Fatalf("fake claude did not receive system prompt file content: %q", string(gotSys))
	}
	gotStdin, _ := os.ReadFile(stdinOut)
	if !strings.Contains(string(gotStdin), userPrompt) || !strings.Contains(string(gotStdin), "之前聊的视频风格") {
		t.Fatalf("fake claude did not receive prompt via stdin: %q", string(gotStdin))
	}
}

func TestRunCodexOnceReadsPromptFromStdinNotArgv(t *testing.T) {
	tmpDir := t.TempDir()
	argvOut := filepath.Join(tmpDir, "argv.txt")
	stdinOut := filepath.Join(tmpDir, "stdin.txt")
	fakeCodex := filepath.Join(tmpDir, "codex")
	script := `#!/bin/sh
printf '%s\n' "$@" > "` + argvOut + `"
cat > "` + stdinOut + `"
cat <<'EOF'
{"type":"thread.started","thread_id":"th_safe"}
{"type":"item.completed","item":{"id":"item_1","type":"agent_message","text":"CODEX_OK"}}
EOF
`
	if err := os.WriteFile(fakeCodex, []byte(script), 0o755); err != nil {
		t.Fatal(err)
	}
	res := runCodexOnce(context.Background(), fakeCodex, TurnRequest{
		Provider:     "ChatGPT",
		Model:        "GPT-6.2-Sol",
		Permission:   "READ_ONLY",
		SystemPrompt: "@colab private system prompt",
		Prompt:       "检查视频风格",
		Workdir:      tmpDir,
	}, false, StreamCallbacks{})
	if res.Error != nil || res.FullText != "CODEX_OK" {
		t.Fatalf("runCodexOnce failed: err=%v full=%q", res.Error, res.FullText)
	}
	gotArgv, _ := os.ReadFile(argvOut)
	if strings.Contains(string(gotArgv), "@colab") || strings.Contains(string(gotArgv), "检查视频风格") {
		t.Fatalf("SECURITY VIOLATION: codex argv leaked prompt/system prompt: %q", string(gotArgv))
	}
	if !strings.HasSuffix(strings.TrimSpace(string(gotArgv)), "--\n-") {
		t.Fatalf("expected codex argv to end with '-- -', got %q", string(gotArgv))
	}
	gotStdin, _ := os.ReadFile(stdinOut)
	if !strings.Contains(string(gotStdin), "@colab private system prompt") || !strings.Contains(string(gotStdin), "检查视频风格") {
		t.Fatalf("codex did not receive full system+user prompt via stdin: %q", string(gotStdin))
	}
}

func TestRunAgyDoesNotEmitSyntheticThoughtUsageStep(t *testing.T) {
	if _, err := exec.LookPath("python3"); err != nil {
		t.Skip("python3 required")
	}
	tmpDir := t.TempDir()
	fakeAgyACP := filepath.Join(tmpDir, "agy_acp")
	acpScript := `#!/usr/bin/env python3
import sys, json
for raw in sys.stdin:
    raw = raw.strip()
    if not raw:
        continue
    msg = json.loads(raw)
    m = msg.get("method")
    mid = msg.get("id")
    if m == "initialize":
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"protocolVersion":1,"agentCapabilities":{}}}) + "\n")
        sys.stdout.flush()
    elif m == "session/new":
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"sessionId":"sid_thought_test"}}) + "\n")
        sys.stdout.flush()
    elif m == "session/set_config_option":
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":mid,"result":{}}) + "\n")
        sys.stdout.flush()
    elif m == "session/prompt":
        upd = {"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"确实，谷歌生态很强。"}}
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"sid_thought_test","update":upd}}) + "\n")
        sys.stdout.write(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"stopReason":"end_turn","usage":{"inputTokens":12,"outputTokens":24,"thoughtTokens":90}}}) + "\n")
        sys.stdout.flush()
        break
`
	if err := os.WriteFile(fakeAgyACP, []byte(acpScript), 0o755); err != nil {
		t.Fatal(err)
	}
	var emittedSteps []proto.BotProcessStep
	res := runAgyACP(context.Background(), fakeAgyACP, TurnRequest{
		Provider: "Antigravity",
		Model:    "Gemini 4 Neon",
		Prompt:   "谷歌真离不开",
		Workdir:  tmpDir,
	}, StreamCallbacks{
		OnProcessStep: func(st proto.BotProcessStep) { emittedSteps = append(emittedSteps, st) },
	})
	if res.Error != nil {
		t.Fatalf("runAgyACP failed: %v", res.Error)
	}
	if res.ThoughtTokens != 90 {
		t.Fatalf("expected ThoughtTokens=90 preserved in metrics, got %d", res.ThoughtTokens)
	}
	if len(res.Steps) != 0 || len(emittedSteps) != 0 {
		t.Fatalf("expected no synthetic agy_thought_usage process step, got res.Steps=%+v emitted=%+v", res.Steps, emittedSteps)
	}

	// Fallback CLI path (`runAgyOnce`) must also preserve ThoughtTokens without emitting agy_thought_usage.
	fakeAgyCLI := filepath.Join(tmpDir, "agy_cli")
	cliScript := `#!/bin/sh
cat >/dev/null
cat <<'EOF'
{"event":"step_update","conversation_id":"conv_1234567890abcdef","step_update":{"step_type":"agent_response","text_delta":"确实如此。","usage":{"thinking_tokens":110}}}
EOF
`
	if err := os.WriteFile(fakeAgyCLI, []byte(cliScript), 0o755); err != nil {
		t.Fatal(err)
	}
	var emittedOnce []proto.BotProcessStep
	resOnce := runAgyOnce(context.Background(), fakeAgyCLI, TurnRequest{
		Provider: "Antigravity",
		Model:    "Gemini 4 Neon",
		Prompt:   "谷歌真离不开",
		Workdir:  tmpDir,
	}, false, StreamCallbacks{
		OnProcessStep: func(st proto.BotProcessStep) { emittedOnce = append(emittedOnce, st) },
	})
	if resOnce.Error != nil {
		t.Fatalf("runAgyOnce failed: %v", resOnce.Error)
	}
	if resOnce.ThoughtTokens != 110 {
		t.Fatalf("expected runAgyOnce ThoughtTokens=110, got %d", resOnce.ThoughtTokens)
	}
	if len(resOnce.Steps) != 0 || len(emittedOnce) != 0 {
		t.Fatalf("expected runAgyOnce to emit no synthetic agy_thought_usage step, got res.Steps=%+v emitted=%+v", resOnce.Steps, emittedOnce)
	}
}

func TestWrapCallbacksForModelConnectedFiresAtMostOnce(t *testing.T) {
	// 1. Warning-only process steps and empty deltas must NOT trigger OnModelConnected.
	count := 0
	wrapped := wrapCallbacksForModelConnected(StreamCallbacks{
		OnModelConnected: func() { count++ },
	})
	wrapped.OnThinkingDelta("")
	wrapped.OnTextDelta("")
	wrapped.OnProcessStep(proto.BotProcessStep{Title: "错误", IsWarning: true})
	if count != 0 {
		t.Fatalf("expected 0 connected signals for empty/warning events, got %d", count)
	}

	// 2. Explicit handshake + subsequent session bound + deltas fire OnModelConnected exactly once.
	wrapped.OnModelConnected()
	wrapped.OnSessionBound("sid_1")
	wrapped.OnThinkingDelta("思考中")
	wrapped.OnTextDelta("正文")
	wrapped.OnProcessStep(proto.BotProcessStep{Title: "读取文件", IsWarning: false})
	if count != 1 {
		t.Fatalf("expected OnModelConnected to fire exactly once, got %d", count)
	}

	// 3. Fallback path without explicit OnModelConnected still triggers once on first valid non-warning signal.
	fallbackCount := 0
	var seenThought string
	wrapped2 := wrapCallbacksForModelConnected(StreamCallbacks{
		OnModelConnected: func() { fallbackCount++ },
		OnThinkingDelta:  func(d string) { seenThought += d },
	})
	wrapped2.OnThinkingDelta("先看代码")
	wrapped2.OnThinkingDelta("再排查")
	if fallbackCount != 1 || seenThought != "先看代码再排查" {
		t.Fatalf("expected fallback connected=1 and forwarded thinking, got count=%d thought=%q", fallbackCount, seenThought)
	}
}

func TestGeminiModelSupportsThoughts(t *testing.T) {
	if !geminiModelSupportsThoughts("gemini-2.5-pro", "MEDIUM") {
		t.Fatalf("expected gemini-2.5-pro with MEDIUM effort to request thoughts")
	}
	if !geminiModelSupportsThoughts("gemini-4-neon", "") {
		t.Fatalf("expected gemini-4-neon with default effort to request thoughts")
	}
	if geminiModelSupportsThoughts("gemini-2.5-pro", "OFF") {
		t.Fatalf("expected OFF effort to disable includeThoughts")
	}
	if geminiModelSupportsThoughts("gemini-1.5-pro", "HIGH") {
		t.Fatalf("expected legacy gemini-1.5-pro not to send thinkingConfig")
	}
}

func TestWarmAgyACPPoolReusesProcessSkipsRedundantConfigAndRecoversFromStaleExit(t *testing.T) {
	CloseWarmAgyACPPool()
	t.Cleanup(CloseWarmAgyACPPool)

	tmpDir := t.TempDir()
	// 1. Multi-turn fake `agy acp` binary records how many times initialize & set_config_option are invoked.
	logFile := filepath.Join(tmpDir, "rpc.log")
	scriptPath := filepath.Join(tmpDir, "fake-agy")
	script := `#!/usr/bin/env python3
import json, sys

log_path = ` + fmt.Sprintf("%q", logFile) + `
with open(log_path, "a") as lf:
    lf.write("SPAWN\n")

for raw in sys.stdin:
    raw = raw.strip()
    if not raw:
        continue
    msg = json.loads(raw)
    mid = msg.get("id")
    meth = msg.get("method")
    with open(log_path, "a") as lf:
        lf.write(f"RPC:{meth}\n")
    if meth == "initialize":
        print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"protocolVersion":1,"agentCapabilities":{"sessionCapabilities":{"resume":{}}}}}), flush=True)
    elif meth in ("session/new", "session/resume"):
        sid = msg.get("params", {}).get("sessionId") or "11111111-2222-3333-4444-555555555555"
        print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{
            "sessionId": sid,
            "configOptions": [
                {"id":"model","currentValue":"gemini-4-neon","options":[{"value":"gemini-4-neon","name":"Gemini 4 Neon"}]},
                {"id":"thought_level","currentValue":"medium","options":[{"value":"low"},{"value":"medium"},{"value":"high"}]}
            ]
        }}), flush=True)
    elif meth == "session/set_config_option":
        print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"configOptions":[]}}), flush=True)
    elif meth == "session/prompt":
        txt = msg.get("params", {}).get("prompt", [{}])[0].get("text", "")
        print(json.dumps({"jsonrpc":"2.0","method":"session/update","params":{"update":{"sessionUpdate":"agent_thought_chunk","content":{"type":"text","text":"thinking:"+txt}}}}), flush=True)
        print(json.dumps({"jsonrpc":"2.0","method":"session/update","params":{"update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"reply:"+txt}}}}), flush=True)
        print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"stopReason":"end_turn","usage":{"inputTokens":10,"outputTokens":5,"thoughtTokens":3}}}), flush=True)
`
	if err := os.WriteFile(scriptPath, []byte(script), 0o755); err != nil {
		t.Fatalf("write fake agy: %v", err)
	}

	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()

	res1 := runAgyACP(ctx, scriptPath, TurnRequest{
		Provider:        "Antigravity",
		Model:           "gemini-4-neon",
		ReasoningEffort: "MEDIUM",
		Prompt:          "turn1",
		Workdir:         tmpDir,
	}, StreamCallbacks{})
	if res1.Error != nil || res1.FullText != "reply:turn1" || res1.ThinkingText != "thinking:turn1" {
		t.Fatalf("turn 1 failed: %+v", res1)
	}

	res2 := runAgyACP(ctx, scriptPath, TurnRequest{
		Provider:          "Antigravity",
		Model:             "gemini-4-neon",
		ReasoningEffort:   "MEDIUM",
		ProviderSessionID: res1.ProviderSessionID,
		Prompt:            "turn2",
		Workdir:           tmpDir,
	}, StreamCallbacks{})
	if res2.Error != nil || res2.FullText != "reply:turn2" || res2.ThinkingText != "thinking:turn2" {
		t.Fatalf("turn 2 failed: %+v", res2)
	}

	rawLog, err := os.ReadFile(logFile)
	if err != nil {
		t.Fatalf("read rpc log: %v", err)
	}
	logStr := string(rawLog)
	if strings.Count(logStr, "SPAWN") != 1 {
		t.Fatalf("expected warm worker reuse with exactly 1 SPAWN, got log:\n%s", logStr)
	}
	if strings.Count(logStr, "RPC:initialize") != 1 {
		t.Fatalf("expected initialize to run only once across warm turns, got log:\n%s", logStr)
	}
	if strings.Contains(logStr, "RPC:session/set_config_option") {
		t.Fatalf("expected redundant set_config_option RPCs skipped when currentValue already matches, got log:\n%s", logStr)
	}

	// 2. Single-turn fake binary exits after turn 1; turn 2 must transparently retry cold without failing.
	CloseWarmAgyACPPool()
	oneShotPath := filepath.Join(tmpDir, "fake-agy-oneshot")
	oneShot := `#!/usr/bin/env python3
import json, sys
for raw in sys.stdin:
    raw = raw.strip()
    if not raw:
        continue
    msg = json.loads(raw)
    mid = msg.get("id")
    meth = msg.get("method")
    if meth == "initialize":
        print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"protocolVersion":1}}), flush=True)
    elif meth == "session/new":
        print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"sessionId":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"}}), flush=True)
    elif meth == "session/set_config_option":
        print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"configOptions":[]}}), flush=True)
    elif meth == "session/prompt":
        print(json.dumps({"jsonrpc":"2.0","method":"session/update","params":{"update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"oneshot-ok"}}}}), flush=True)
        print(json.dumps({"jsonrpc":"2.0","id":mid,"result":{"stopReason":"end_turn"}}), flush=True)
        sys.exit(0)
`
	if err := os.WriteFile(oneShotPath, []byte(oneShot), 0o755); err != nil {
		t.Fatalf("write oneshot fake agy: %v", err)
	}
	rA := runAgyACP(ctx, oneShotPath, TurnRequest{Provider: "Antigravity", Model: "gemini-4-neon", Prompt: "a", Workdir: tmpDir}, StreamCallbacks{})
	if rA.Error != nil || rA.FullText != "oneshot-ok" {
		t.Fatalf("oneshot turn A failed: %+v", rA)
	}
	rB := runAgyACP(ctx, oneShotPath, TurnRequest{Provider: "Antigravity", Model: "gemini-4-neon", Prompt: "b", Workdir: tmpDir}, StreamCallbacks{})
	if rB.Error != nil || rB.FullText != "oneshot-ok" {
		t.Fatalf("oneshot turn B should transparently recover via cold retry, got: %+v", rB)
	}
}

func TestAgyACPRejectsLateForeignSessionEvents(t *testing.T) {
	CloseWarmAgyACPPool()
	t.Cleanup(CloseWarmAgyACPPool)
	dir := t.TempDir()
	path := filepath.Join(dir, "fake-agy")
	script := `#!/usr/bin/env python3
import json, sys
def send(**kw):
    print(json.dumps(dict(jsonrpc="2.0",**kw)),flush=True)
def chunk(sid,kind,text):
    send(method="session/update",params=dict(sessionId=sid,update=dict(sessionUpdate=kind,content=dict(type="text",text=text))))
for line in sys.stdin:
    req=json.loads(line)
    mid=req["id"]
    method=req["method"]
    if method=="session/new":
        send(id=mid,result=dict(sessionId="new-session"))
    elif method=="session/prompt":
        chunk("old-session","agent_message_chunk","old-report")
        chunk("old-session","agent_thought_chunk","old-thought")
        send(method="session/update",params=dict(sessionId="old-session",update=dict(sessionUpdate="tool_call",toolCallId="old",title="Read",status="completed")))
        send(id=99,method="session/request_permission",params=dict(sessionId="old-session",toolCall=dict(name="run_command",kind="execute"),options=[dict(optionId="allow",kind="allow_once")]))
        response=json.loads(sys.stdin.readline())
        if response["result"]["outcome"]["outcome"]!="cancelled":
            chunk("new-session","agent_message_chunk","wrong-approval")
        chunk("new-session","agent_message_chunk","current-report")
        send(id=mid,result=dict(stopReason="end_turn"))
    else:
        send(id=mid,result={})
`
	if err := os.WriteFile(path, []byte(script), 0755); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	var stream strings.Builder
	res := runAgyACP(ctx, path, TurnRequest{Provider: "Antigravity", Workdir: dir, Permission: "FULL_ACCESS", Prompt: "new"}, StreamCallbacks{
		OnTextDelta:     func(s string) { stream.WriteString(s) },
		OnThinkingDelta: func(s string) { stream.WriteString(s) },
	})
	if res.Error != nil || stream.String() != "current-report" || res.FullText != "current-report" || res.ThinkingText != "" || len(res.Steps) != 0 {
		t.Fatalf("mixed session output: stream=%q result=%+v", stream.String(), res)
	}
}

func TestWarmAgyWorkersStayWithTheirBot(t *testing.T) {
	pool := &agyACPWorkerPool{}
	defer pool.closeAll()
	dir := t.TempDir()
	path := filepath.Join(dir, "fake-agy")
	if err := os.WriteFile(path, []byte("#!/bin/sh\ncat >/dev/null\n"), 0755); err != nil {
		t.Fatal(err)
	}
	workers := map[string]*agyACPWorker{}
	for _, owner := range []string{"bot_a", "bot_b", "bot_a", "bot_b"} {
		w, warm, err := pool.acquire(path, dir, owner, true)
		if err != nil {
			t.Fatal(err)
		}
		w.initialized = true
		pool.release(w, true)
		if expected := workers[owner]; warm != (expected != nil) || warm && w != expected {
			t.Fatalf("unexpected worker for %s: warm=%v", owner, warm)
		}
		workers[owner] = w
	}
}

func TestFullStepOutputLogPreservedAndAntigravityTruncatedFileResolved(t *testing.T) {
	brainDir := t.TempDir()
	prevBrain := antigravityBrainRootOverride
	antigravityBrainRootOverride = brainDir
	defer func() { antigravityBrainRootOverride = prevBrain }()

	// 1. Antigravity file:/// output inside brain root resolves full multi-KB content instead of chopping at 240 runes
	stepOutDir := filepath.Join(brainDir, "22ba6ea4-5965-4c35-a250-750000000000", ".system_generated", "steps", "8")
	if err := os.MkdirAll(stepOutDir, 0o755); err != nil {
		t.Fatal(err)
	}
	fullOutPath := filepath.Join(stepOutDir, "output.txt")
	var fullBody strings.Builder
	fullBody.WriteString("Command exited with code 0.\n\nCommand output:\n")
	for i := 1; i <= 60; i++ {
		fmt.Fprintf(&fullBody, "12-24 10:13:%02d.699 085 status=discharging volt=4493 charge=%d\n", i%60, 6000+i)
	}
	if err := os.WriteFile(fullOutPath, []byte(fullBody.String()), 0o644); err != nil {
		t.Fatal(err)
	}

	agyTruncated := fmt.Sprintf(
		"The tool's output was truncated due to being too long. You can find the full output in a file at file://%s.\n\nHere is a preview with the middle of the output truncated:\nCommand exited with code 0.\n\nCommand output:\npreview-only-line",
		fullOutPath,
	)
	rawUpdate, _ := json.Marshal(map[string]any{
		"sessionUpdate": "tool_call_update",
		"toolCallId":    "tc_adb_full",
		"title":         "终端命令执行",
		"name":          "run_command",
		"kind":          "execute",
		"status":        "completed",
		"rawInput":      map[string]any{"CommandLine": "adb shell dumpsys batterystats"},
		"rawOutput":     map[string]any{"output": agyTruncated},
	})
	_, _, step := ParseAgyACPUpdate(rawUpdate)
	if step == nil {
		t.Fatal("expected parsed tool_call_update step")
	}
	if strings.Contains(step.OutputLog, "The tool's output was truncated") {
		t.Fatalf("expected Antigravity truncation preamble stripped/resolved, got %q", step.OutputLog[:min(160, len(step.OutputLog))])
	}
	if len([]rune(step.OutputLog)) < 1500 || !strings.Contains(step.OutputLog, "charge=6060") {
		t.Fatalf("expected full multi-KB log preserved (>1500 runes, tail charge=6060), got len=%d", len([]rune(step.OutputLog)))
	}

	// 2. Security containment: file:/// pointing OUTSIDE brain root must never be read, falling back to stripping header
	outsideFile := filepath.Join(t.TempDir(), "secret.txt")
	_ = os.WriteFile(outsideFile, []byte("TOP_SECRET_SHOULD_NOT_READ"), 0o600)
	outsidePayload := fmt.Sprintf(
		"The tool's output was truncated due to being too long. You can find the full output in a file at file://%s.\n\nHere is a preview with the middle of the output truncated:\nCommand exited with code 0.\n\nCommand output:\nsafe-embedded-preview-line-1\nsafe-embedded-preview-line-2",
		outsideFile,
	)
	cleanedOutside := clipStepOutputLog(outsidePayload)
	if strings.Contains(cleanedOutside, "TOP_SECRET_SHOULD_NOT_READ") {
		t.Fatal("containment breach: read file outside brain root!")
	}
	if !strings.HasPrefix(cleanedOutside, "safe-embedded-preview-line-1") {
		t.Fatalf("expected fallback to clean embedded preview, got %q", cleanedOutside)
	}

	// 3. Huge >12,000-rune output keeps both head and tail markers
	huge := "HEAD_ANCHOR\n" + strings.Repeat("log-line-payload-0123456789\n", 600) + "TAIL_ANCHOR"
	clippedHuge := clipStepOutputLog(huge)
	if !strings.HasPrefix(clippedHuge, "HEAD_ANCHOR") || !strings.HasSuffix(clippedHuge, "TAIL_ANCHOR") || !strings.Contains(clippedHuge, "中间已省略") {
		t.Fatalf("expected head+tail middle-omission format, got len=%d", len([]rune(clippedHuge)))
	}
}
