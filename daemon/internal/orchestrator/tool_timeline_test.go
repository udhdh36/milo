package orchestrator

import (
	"testing"
	"unicode/utf8"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestEmitSessionProcessStepRecordsUnicodeRuneOffsetAndSettlesRunningSteps(t *testing.T) {
	dir := t.TempDir()
	st, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New failed: %v", err)
	}

	preToolText := "\n  开始。先确认 G4 会跳过 Flow 已经出好的镜头🎬："
	trimmedPre := "开始。先确认 G4 会跳过 Flow 已经出好的镜头🎬："
	wantOffset := utf8.RuneCountInString(trimmedPre)

	activeID := "msg_asst_1"
	st.UpdateNoEmit(func(d *store.DiskState) {
		d.Sessions = []proto.ChatSession{{
			ID:              "sess_timeline",
			Title:           "Timeline Test",
			IsRunning:       true,
			ActiveMessageID: &activeID,
			Messages: []proto.ChatMessage{
				{ID: "msg_u_0", IsUser: true, Text: "旧消息"},
				{ID: "msg_a_blank_old", IsUser: false, Text: ""},
				{ID: "msg_u_1", IsUser: true, Text: "可"},
				{ID: "msg_asst_1", IsUser: false, Text: preToolText},
			},
		}}
	})

	// Emit a running MCP tool step after preToolText
	emitSessionProcessStep(st, "sess_timeline", "msg_asst_1", proto.BotProcessStep{
		UID:           "toolu_flow_1",
		Title:         "调用工具 · mcp__flow__list_completed_shots",
		ToolName:      "mcp__flow__list_completed_shots",
		Status:        "running",
		DurationLabel: "运行中",
	})

	snap := st.Snapshot()
	var msg *proto.ChatMessage
	for i := range snap.Sessions[0].Messages {
		if snap.Sessions[0].Messages[i].ID == "msg_asst_1" {
			msg = &snap.Sessions[0].Messages[i]
			break
		}
	}
	if msg == nil || len(msg.ProcessSteps) != 1 {
		t.Fatalf("expected 1 step recorded on msg_asst_1, got %+v", msg)
	}
	step := msg.ProcessSteps[0]
	if step.AfterTextOffset == nil || *step.AfterTextOffset != wantOffset {
		t.Fatalf("expected AfterTextOffset=%d (Unicode runes after TrimLeft), got %+v", wantOffset, step.AfterTextOffset)
	}
	if step.ToolKind != "mcp" || step.Status != "running" || step.StartedAtMs <= 0 {
		t.Fatalf("expected enriched running mcp step with StartedAtMs, got %+v", step)
	}

	// Simulate more text appended after tool starts, then a second step starts and turn aborts while still running
	st.UpdateNoEmit(func(d *store.DiskState) {
		for i := range d.Sessions[0].Messages {
			if d.Sessions[0].Messages[i].ID == "msg_asst_1" {
				d.Sessions[0].Messages[i].Text += "\n好的，接下来继续检查第二个接口："
			}
		}
	})

	// Updating toolu_flow_1 to completed must keep its original AfterTextOffset
	emitSessionProcessStep(st, "sess_timeline", "msg_asst_1", proto.BotProcessStep{
		UID:           "toolu_flow_1",
		Status:        "completed",
		DurationLabel: "已完成",
		OutputLog:     "ok",
	})
	// Emit a second step that stays running until settleRunningSteps
	emitSessionProcessStep(st, "sess_timeline", "msg_asst_1", proto.BotProcessStep{
		UID:           "toolu_flow_2",
		Title:         "调用工具 · Bash",
		ToolName:      "Bash",
		Command:       "ls -la",
		Status:        "running",
		DurationLabel: "运行中",
	})

	snap2 := st.Snapshot()
	steps := snap2.Sessions[0].Messages[3].ProcessSteps
	if len(steps) != 2 {
		t.Fatalf("expected 2 steps, got %d", len(steps))
	}
	if steps[0].AfterTextOffset == nil || *steps[0].AfterTextOffset != wantOffset {
		t.Fatalf("first step AfterTextOffset shifted! got %+v want %d", steps[0].AfterTextOffset, wantOffset)
	}
	if steps[0].ToolKind != "mcp" {
		t.Fatalf("completion update without ToolKind must preserve existing ToolKind=mcp, got %q", steps[0].ToolKind)
	}
	if steps[1].ToolKind != "shell" {
		t.Fatalf("expected second step ToolKind=shell, got %q", steps[1].ToolKind)
	}
	// Completing Bash step with bare tool_result delta must preserve ToolKind=shell
	emitSessionProcessStep(st, "sess_timeline", "msg_asst_1", proto.BotProcessStep{
		UID:           "toolu_flow_2",
		Status:        "completed",
		DurationLabel: "已完成",
		OutputLog:     "total 8",
	})
	if gotKind := st.Snapshot().Sessions[0].Messages[3].ProcessSteps[1].ToolKind; gotKind != "shell" {
		t.Fatalf("Bash completion delta must preserve ToolKind=shell, got %q", gotKind)
	}
	// Re-open running state for settleRunningSteps check below
	emitSessionProcessStep(st, "sess_timeline", "msg_asst_1", proto.BotProcessStep{
		UID:           "toolu_flow_2",
		Status:        "running",
		DurationLabel: "运行中",
	})
	snap2 = st.Snapshot()
	steps = snap2.Sessions[0].Messages[3].ProcessSteps
	if steps[1].AfterTextOffset == nil || *steps[1].AfterTextOffset <= wantOffset {
		t.Fatalf("second step AfterTextOffset should be > %d, got %+v", wantOffset, steps[1].AfterTextOffset)
	}

	// Settle orphaned running steps on turn abort
	settled := settleRunningSteps(steps, true)
	if len(settled) != 2 {
		t.Fatalf("expected 2 settled steps, got %d", len(settled))
	}
	if settled[0].Status != "completed" {
		t.Fatalf("already completed step must stay completed, got %q", settled[0].Status)
	}
	if settled[1].Status != "failed" || !settled[1].IsWarning || settled[1].DurationLabel != "已停止" {
		t.Fatalf("aborted running step must settle to failed/已停止, got %+v", settled[1])
	}
}

func TestStoreHydrationClearsActiveMessageIDAndOrphanedRunningSteps(t *testing.T) {
	dataDir := t.TempDir()
	st1, err := store.New(dataDir, 0, "")
	if err != nil {
		t.Fatalf("store.New(1) failed: %v", err)
	}
	aid := "msg_a_live"
	off := 10
	st1.UpdateNoEmit(func(d *store.DiskState) {
		d.Sessions = []proto.ChatSession{{
			ID:              "sess_crash",
			Title:           "Crash Recovery",
			IsRunning:       true,
			ActiveMessageID: &aid,
			Messages: []proto.ChatMessage{{
				ID:     "msg_a_live",
				IsUser: false,
				Text:   "正在检查接口状态：",
				ProcessSteps: []proto.BotProcessStep{{
					UID:             "tool_live_1",
					Title:           "调用 Flow",
					ToolKind:        "mcp",
					Status:          "running",
					DurationLabel:   "运行中",
					AfterTextOffset: &off,
				}},
			}},
		}}
	})
	st1.FlushNow()

	// Re-open store from disk (simulating daemon restart after crash)
	st2, err := store.New(dataDir, 0, "")
	if err != nil {
		t.Fatalf("store.New(2) failed: %v", err)
	}
	snap := st2.Snapshot()
	if len(snap.Sessions) != 1 {
		t.Fatalf("expected 1 hydrated session, got %d", len(snap.Sessions))
	}
	sess := snap.Sessions[0]
	if sess.IsRunning {
		t.Fatalf("hydrated session must not remain IsRunning=true after restart")
	}
	if sess.ActiveMessageID != nil {
		t.Fatalf("hydrated session must clear ActiveMessageID, got %q", *sess.ActiveMessageID)
	}
	step := sess.Messages[0].ProcessSteps[0]
	if step.Status != "failed" || !step.IsWarning || step.DurationLabel != "已中断" {
		t.Fatalf("orphaned running step must be settled on hydrate, got %+v", step)
	}
}

func TestEmitProcessStepDropsSyntheticThoughtUsageStep(t *testing.T) {
	dir := t.TempDir()
	st, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New failed: %v", err)
	}
	st.UpdateNoEmit(func(d *store.DiskState) {
		d.Sessions = []proto.ChatSession{{
			ID:    "sess_no_thought_pill",
			Title: "No Synthetic Thought Pill",
			Messages: []proto.ChatMessage{{
				ID:     "asst_1",
				IsUser: false,
				Text:   "确实，谷歌生态很强。",
			}},
		}}
		d.BotConversations = []proto.BotConversation{{
			ID: "bot_conv_1",
			Messages: []proto.BotChatBubble{{
				ID:         "bb_1",
				IsFromUser: false,
				Text:       "收到。",
			}},
		}}
	})

	emitSessionProcessStep(st, "sess_no_thought_pill", "asst_1", proto.BotProcessStep{
		UID:           "agy_thought_usage",
		Title:         "模型内部深度思考",
		Command:       "已消耗 90 thought tokens",
		DurationLabel: "已完成",
	})
	emitBotProcessStep(st, "bot_conv_1", nil, nil, "bb_1", proto.BotProcessStep{
		UID:           "agy_thought_usage",
		Title:         "模型内部深度思考",
		Command:       "已消耗 90 thought tokens",
		DurationLabel: "已完成",
	})

	snap := st.Snapshot()
	if got := snap.Sessions[0].Messages[0].ProcessSteps; len(got) != 0 {
		t.Fatalf("expected synthetic agy_thought_usage dropped in chat session, got %+v", got)
	}
	if got := snap.BotConversations[0].Messages[0].ProcessSteps; len(got) != 0 {
		t.Fatalf("expected synthetic agy_thought_usage dropped in bot conversation, got %+v", got)
	}
}
