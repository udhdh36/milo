package orchestrator

import (
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func TestNativeSubagentTrackerLifecycle(t *testing.T) {
	st, err := store.New(t.TempDir(), 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	eng := New(st)

	parentID := "sess_parent_native"
	runID := "crun_native_1"
	parentSess := proto.ChatSession{
		ID:              parentID,
		Title:           "调研新闻",
		GroupLabel:      "今天",
		ProviderName:    "Antigravity",
		ModelName:       "Gemini 4 Neon",
		ReasoningEffort: "MEDIUM",
		Permission:      "FULL_ACCESS",
		IsRunning:       true,
	}
	st.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		d.Sessions = append([]proto.ChatSession{parentSess}, d.Sessions...)
		cp := parentSess
		return proto.DeltaPatch{Session: &cp}
	})
	eng.mu.Lock()
	eng.activeChatRuns[parentID] = runID
	eng.mu.Unlock()

	tracker := newNativeSubagentTracker(eng, parentID, runID, parentSess)

	// 1. Spawn two native subagents.
	tracker.HandleEvent(providers.SubagentEvent{
		ExternalID:     "call_1",
		Status:         "running",
		Title:          "中文新闻调研 Neon",
		Role:           "中文新闻调研 Neon",
		Provider:       "Antigravity",
		Model:          "Gemini 4 Neon",
		Prompt:         "检索中文新闻",
		IsolationBadge: "并行子代理",
		StartedAtMs:    time.Now().Add(-2 * time.Second).UnixMilli(),
	})
	tracker.HandleEvent(providers.SubagentEvent{
		ExternalID:     "call_2",
		Status:         "running",
		Title:          "English News Research Neon",
		Role:           "English News Research Neon",
		Provider:       "Antigravity",
		Model:          "Gemini 4 Neon",
		Prompt:         "Search English news",
		IsolationBadge: "只读调研",
		StartedAtMs:    time.Now().Add(-2 * time.Second).UnixMilli(),
	})

	snap := st.Snapshot()
	var children []proto.ChatSession
	for _, s := range snap.Sessions {
		if s.ParentSessionID != nil && *s.ParentSessionID == parentID {
			children = append(children, s)
		}
	}
	if len(children) != 2 {
		t.Fatalf("expected 2 spawned child sessions, got %d", len(children))
	}
	for _, ch := range children {
		if !ch.IsRunning || ch.SubagentStatus != "RUNNING" {
			t.Fatalf("expected child %s to be RUNNING, got running=%v status=%s", ch.Title, ch.IsRunning, ch.SubagentStatus)
		}
	}

	// 2. Live update on call_1: bind native conversationId, stream thinking & steps, then complete.
	tracker.HandleEvent(providers.SubagentEvent{
		ExternalID:           "call_1",
		Status:               "running",
		Title:                "中文新闻调研 Neon",
		Role:                 "中文新闻调研 Neon",
		Provider:             "Antigravity",
		Model:                "Gemini 4 Neon",
		NativeConversationID: "ad67f343-b068-4554-bcd2-154692279edc",
		ThinkingText:         "检索中文新闻中",
		ProcessSteps: []proto.BotProcessStep{
			{UID: "agysa_ad67f343_s1_t0", Title: "调用工具 · search_web", Command: "search_web 科技新闻", DurationLabel: "已完成"},
		},
	})
	tracker.HandleEvent(providers.SubagentEvent{
		ExternalID:           "call_1",
		Status:               "completed",
		Title:                "中文新闻调研 Neon",
		Role:                 "中文新闻调研 Neon",
		Provider:             "Antigravity",
		Model:                "Gemini 4 Neon",
		NativeConversationID: "ad67f343-b068-4554-bcd2-154692279edc",
		ThinkingText:         "检索中文新闻中\n\n整理完毕",
		FinalText:            "中文新闻完整汇总",
		DurationMs:           3400,
	})

	// 3. Finalize on cancellation -> call_2 (still running) must stop cleanly without staying zombie RUNNING.
	tracker.Finalize(true)

	snap = st.Snapshot()
	byTitle := make(map[string]proto.ChatSession)
	for _, s := range snap.Sessions {
		if s.ParentSessionID != nil && *s.ParentSessionID == parentID {
			byTitle[s.Title] = s
		}
	}
	cn := byTitle["中文新闻调研 Neon"]
	if cn.IsRunning || cn.SubagentStatus != "NEEDS_REVIEW" {
		t.Fatalf("expected cn NEEDS_REVIEW and not running, got %+v", cn)
	}
	if cn.ProviderSessionID != "ad67f343-b068-4554-bcd2-154692279edc" {
		t.Fatalf("expected cn ProviderSessionID bound, got %q", cn.ProviderSessionID)
	}
	if len(cn.Messages) != 2 || !strings.Contains(cn.Messages[1].Text, "中文新闻完整汇总") || len(cn.Messages[1].ProcessSteps) != 1 {
		t.Fatalf("unexpected cn messages: %+v", cn.Messages)
	}
	if cn.DurationLabel == nil || *cn.DurationLabel != "3.4s" {
		t.Fatalf("expected duration 3.4s, got %v", cn.DurationLabel)
	}

	en := byTitle["English News Research Neon"]
	if en.IsRunning || en.SubagentStatus != "COMPLETED" || en.DurationLabel == nil || *en.DurationLabel != "已停止" {
		t.Fatalf("expected en finalized as stopped on cancel, got running=%v status=%s dur=%v", en.IsRunning, en.SubagentStatus, en.DurationLabel)
	}
}
