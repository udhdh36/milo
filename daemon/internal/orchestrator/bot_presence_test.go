package orchestrator

import (
	"context"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestHumanizeBotProcessActivity(t *testing.T) {
	cases := []struct {
		step proto.BotProcessStep
		want string
	}{
		{proto.BotProcessStep{Title: "read_file", Command: "read_file /tmp/engine.go"}, "正在翻看 engine.go…"},
		{proto.BotProcessStep{Title: "edit_file", Command: "edit_file BotWorkspaceView.swift"}, "正在修改 BotWorkspaceView.swift…"},
		{proto.BotProcessStep{Title: "run_command", Command: "go test -race ./..."}, "正在运行测试验证…"},
		{proto.BotProcessStep{Title: "grep", Command: "rg -n BotChatBubble"}, "正在检索相关代码…"},
		{proto.BotProcessStep{Title: "web_search", Command: "search_web Muse UX"}, "正在查资料…"},
		{proto.BotProcessStep{Title: "git diff", Command: "git status"}, "正在检查代码变更…"},
		{proto.BotProcessStep{Title: "整理方案", Command: ""}, "正在整理方案…"},
	}
	for _, tc := range cases {
		if got := HumanizeBotProcessActivity(tc.step); got != tc.want {
			t.Errorf("HumanizeBotProcessActivity(%+v) = %q, want %q", tc.step, got, tc.want)
		}
	}
}

func TestReplyRhythmSystemPrompt(t *testing.T) {
	if got := ReplyRhythmSystemPrompt(""); got != "" {
		t.Fatalf("empty rhythm should return empty prompt, got %q", got)
	}
	if got := ReplyRhythmSystemPrompt("EFFICIENT"); got != "" {
		t.Fatalf("EFFICIENT rhythm should return empty prompt, got %q", got)
	}
	got := ReplyRhythmSystemPrompt("NATURAL")
	if !strings.Contains(got, "对话节奏约定") {
		t.Fatalf("NATURAL rhythm missing guidance: %q", got)
	}
}

func TestBotAutoReactionsUpgradeAndToggle(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)

	botID := "bot_arch"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Plugins = []proto.PluginItem{{ID: "pl_memory", Name: "长期记忆", IsEnabled: true}}
		d.Bots = []proto.BotContact{{
			ID:               botID,
			Name:             "架构师",
			AutoUpdateMemory: true,
			MemoryMarkdown:   "# 记忆\n",
		}}
		d.BotConversations = []proto.BotConversation{{
			ID:       "conv_1",
			BotID:    botID,
			Kind:     "DIRECT",
			RunState: "IDLE",
			Messages: []proto.BotChatBubble{
				{ID: "bu_1", IsFromUser: true, Text: "帮我看看代码", DeliveryStatus: "SENT"},
				{ID: "ba_1", IsFromUser: false, Text: "好的，核心瓶颈在序列化路径。", SpeakerBotID: &botID, DeliveryStatus: "REPLIED"},
			},
			SideChats: []proto.BotSideChat{{
				ID:    "sc_1",
				Title: "旁聊实验",
				Messages: []proto.BotChatBubble{
					{ID: "ba_side", IsFromUser: false, Text: "这是旁聊实验回答", SpeakerBotID: &botID, DeliveryStatus: "REPLIED"},
				},
			}},
		}}
		return proto.DeltaPatch{}
	})

	// 1. User bubble receipt & transient bot auto-reaction: 👀 added while working, cleared on finish (user reactions preserved)
	live := "正在翻看 engine.go…"
	eng.updateUserBubblePresence("conv_1", nil, nil, "bu_1", "READ", botID, "👀", "", &live)
	snap := st.Snapshot()
	u1 := snap.BotConversations[0].Messages[0]
	if u1.DeliveryStatus != "READ" {
		t.Fatalf("expected READ, got %q", u1.DeliveryStatus)
	}
	if !hasAutoBotReaction(u1.Reactions, botID, "👀") {
		t.Fatalf("expected 👀 auto reaction, got %+v", u1.Reactions)
	}
	if snap.BotConversations[0].LiveStatusText != live {
		t.Fatalf("expected live status %q, got %q", live, snap.BotConversations[0].LiveStatusText)
	}

	// Simulate user manual reaction alongside transient bot auto-reaction, then clear auto-reactions on completion
	withUser, _ := toggleUserBubbleReaction(u1.Reactions, "👍", time.Now().UnixMilli())
	cleaned := clearAutoBotReactions(withUser, "")
	if len(cleaned) != 1 || !cleaned[0].IsFromUser || cleaned[0].Emoji != "👍" {
		t.Fatalf("expected transient 👀 cleared while preserving user 👍, got %+v", cleaned)
	}
	emptyAfterClear := clearAutoBotReactions(u1.Reactions, "")
	if len(emptyAfterClear) != 0 {
		t.Fatalf("expected all transient auto-reactions cleared on task finish, got %+v", emptyAfterClear)
	}

	// 2. User reaction on main-chat bot bubble triggers preference learning into MEMORY.md
	convAfter, ok := eng.ToggleBotBubbleReaction("conv_1", "ba_1", "👍", nil, nil)
	if !ok {
		t.Fatalf("ToggleBotBubbleReaction failed")
	}
	if len(convAfter.Messages[1].Reactions) != 1 || convAfter.Messages[1].Reactions[0].Emoji != "👍" {
		t.Fatalf("expected user 👍 reaction, got %+v", convAfter.Messages[1].Reactions)
	}
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if strings.Contains(st.Snapshot().Bots[0].MemoryMarkdown, "正向反馈（👍）") {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	if !strings.Contains(st.Snapshot().Bots[0].MemoryMarkdown, "正向反馈（👍）") {
		t.Fatalf("expected memory preference cue from main-chat reaction, got %q", st.Snapshot().Bots[0].MemoryMarkdown)
	}

	// 3. Toggling same emoji removes it cleanly
	convAfter, ok = eng.ToggleBotBubbleReaction("conv_1", "ba_1", "👍", nil, nil)
	if !ok || len(convAfter.Messages[1].Reactions) != 0 {
		t.Fatalf("expected reaction removed on second toggle, got %+v", convAfter.Messages[1].Reactions)
	}

	// 4. Side-chat reaction MUST NOT leak into MEMORY.md
	scID := "sc_1"
	_, ok = eng.ToggleBotBubbleReaction("conv_1", "ba_side", "🔥", nil, &scID)
	if !ok {
		t.Fatalf("side chat reaction toggle failed")
	}
	time.Sleep(80 * time.Millisecond)
	if strings.Contains(st.Snapshot().Bots[0].MemoryMarkdown, "旁聊实验回答") {
		t.Fatalf("side-chat reaction leaked into MEMORY.md")
	}
}

func TestBotQueuedPinReactionAndActivityDelta(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	botID := "bot_1"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{ID: botID, Name: "小助手"}}
		d.BotConversations = []proto.BotConversation{{
			ID:       "conv_busy",
			BotID:    botID,
			Kind:     "DIRECT",
			RunState: "RUNNING",
			Messages: []proto.BotChatBubble{
				{ID: "ba_cur", IsFromUser: false, Text: "", DeliveryStatus: "REPLYING", SpeakerBotID: &botID},
			},
		}}
		return proto.DeltaPatch{}
	})

	// Sending while RUNNING queues the message with 📌 auto-reaction
	conv, bid := eng.SendBotMessage(context.Background(), BotSendParams{
		ConversationID: "conv_busy",
		Text:           "顺便帮我查下日志",
		UserBubbleID:   "bu_q1",
	})
	if bid != "" {
		t.Fatalf("expected queued send with empty bot bubble id, got %q", bid)
	}
	last := conv.Messages[len(conv.Messages)-1]
	if last.DeliveryStatus != "QUEUED" {
		t.Fatalf("expected QUEUED status, got %q", last.DeliveryStatus)
	}
	if !hasAutoBotReaction(last.Reactions, botID, "📌") {
		t.Fatalf("expected 📌 auto reaction on queued bubble, got %+v", last.Reactions)
	}

	// emitBotActivity emits lightweight delta updating ActivityLabel and LiveStatusText
	beforeRev := st.Snapshot().Rev
	emitBotActivity(st, "conv_busy", nil, nil, "ba_cur", "正在翻看 store.go…", "正在翻看 store.go…")
	deltas, ok := st.DeltasSince(beforeRev)
	if !ok || len(deltas) == 0 {
		t.Fatalf("expected botActivity delta")
	}
	d := deltas[len(deltas)-1]
	if d.Kind != "botActivity" || d.ActivityLabel != "正在翻看 store.go…" || d.LiveStatusText == nil || *d.LiveStatusText != "正在翻看 store.go…" {
		t.Fatalf("unexpected botActivity delta: %+v", d)
	}
}

func TestDirectSendAtomicallyCreatesUserAndReplyingBotBubble(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	defer st.Close()
	eng := New(st)
	botID := "bot_atomic"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{
			ID:           botID,
			Name:         "搭档",
			Model:        "Claude 4.6 Opus",
			ProviderName: "Claude Code",
		}}
		d.BotConversations = []proto.BotConversation{{
			ID:       "conv_atomic",
			BotID:    botID,
			Kind:     "DIRECT",
			RunState: "IDLE",
		}}
		return proto.DeltaPatch{}
	})

	conv, bID := eng.SendBotMessage(context.Background(), BotSendParams{
		ConversationID: "conv_atomic",
		Text:           "你好",
		UserBubbleID:   "bu_atomic",
		BotBubbleID:    "ba_atomic",
	})
	defer func() {
		eng.StopBotRun("conv_atomic")
		for deadline := time.Now().Add(2 * time.Second); time.Now().Before(deadline); time.Sleep(15 * time.Millisecond) {
			snap := st.Snapshot()
			if len(snap.BotConversations) == 0 || snap.BotConversations[0].RunState == "IDLE" {
				break
			}
		}
	}()

	if bID != "ba_atomic" {
		t.Fatalf("expected bot bubble id ba_atomic, got %q", bID)
	}
	if len(conv.Messages) < 2 {
		t.Fatalf("expected atomic [user, replyingBot] pair in initial SendBotMessage snapshot, got %d bubbles", len(conv.Messages))
	}
	if conv.Messages[0].ID != "bu_atomic" || !conv.Messages[0].IsFromUser {
		t.Fatalf("expected user bubble first, got %+v", conv.Messages[0])
	}
	if conv.Messages[1].ID != "ba_atomic" || conv.Messages[1].IsFromUser || conv.Messages[1].DeliveryStatus != "REPLYING" {
		t.Fatalf("expected replying bot bubble second in atomic snapshot, got %+v", conv.Messages[1])
	}
}
