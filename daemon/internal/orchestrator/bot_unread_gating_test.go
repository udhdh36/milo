package orchestrator

import (
	"context"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func TestBotApprovalRequestBumpsUnreadAndResolveClearsUnread(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_ops"
	convID := "bconv_appr_unread"
	bubbleID := "ba_live_1"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{ID: botID, Name: "运维助手", Permission: "APPROVAL"}}
		d.BotConversations = []proto.BotConversation{{
			ID:       convID,
			BotID:    botID,
			Title:    "运维助手",
			Kind:     "DIRECT",
			RunState: "RUNNING",
			Messages: []proto.BotChatBubble{
				{ID: "bu_1", IsFromUser: true, Text: "重启服务", DeliveryStatus: "READ", CreatedAtMs: 1000},
				{ID: bubbleID, IsFromUser: false, Text: "", DeliveryStatus: "REPLYING", SpeakerBotID: &botID, CreatedAtMs: 2000},
			},
		}}
		return proto.DeltaPatch{}
	})

	done := make(chan bool, 1)
	go func() {
		done <- eng.requestBotApproval(context.Background(), convID, nil, nil, bubbleID, "运维助手", providers.PermissionRequest{
			Title:  "执行重启命令",
			Detail: "systemctl restart app",
			Risk:   "需要人工确认",
		})
	}()

	var conv proto.BotConversation
	for i := 0; i < 100; i++ {
		for _, c := range st.Snapshot().BotConversations {
			if c.ID == convID && c.RunState == "APPROVAL_PAUSED" {
				conv = c
				break
			}
		}
		if conv.ID != "" {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if conv.RunState != "APPROVAL_PAUSED" {
		t.Fatalf("expected APPROVAL_PAUSED, got %q", conv.RunState)
	}
	if conv.UnreadCount != 1 {
		t.Fatalf("expected UnreadCount=1 when paused for human approval, got %d", conv.UnreadCount)
	}

	// Resolving approval clears unread immediately.
	if !eng.ResolveApproval(convID, bubbleID, true) {
		t.Fatalf("expected ResolveApproval to return true")
	}
	if approved := <-done; !approved {
		t.Fatalf("expected approved=true")
	}
	after := st.Snapshot().BotConversations[0]
	if after.UnreadCount != 0 {
		t.Fatalf("expected UnreadCount=0 after ResolveApproval, got %d", after.UnreadCount)
	}
}

func TestStopBotRunNeverLeavesUnreadAndClearsExistingUnread(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_colab"
	convID := "bconv_stop_unread"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{ID: botID, Name: "colab抢机专员"}}
		d.BotConversations = []proto.BotConversation{{
			ID:          convID,
			BotID:       botID,
			Title:       "colab抢机专员",
			Kind:        "DIRECT",
			RunState:    "RUNNING",
			UnreadCount: 1,
			DraftText:   "怎么又显示中断",
			Messages: []proto.BotChatBubble{
				{ID: "bu_1", IsFromUser: true, Text: "继续抢", DeliveryStatus: "READ", CreatedAtMs: 1000},
				{ID: "ba_1", IsFromUser: false, Text: "", DeliveryStatus: "REPLYING", SpeakerBotID: &botID, CreatedAtMs: 2000},
			},
		}}
		return proto.DeltaPatch{}
	})

	eng.StopBotRun(convID)
	after := st.Snapshot().BotConversations[0]
	if after.UnreadCount != 0 {
		t.Fatalf("expected StopBotRun to leave UnreadCount=0, got %d", after.UnreadCount)
	}
	if after.RunState != "IDLE" {
		t.Fatalf("expected RunState=IDLE after StopBotRun, got %q", after.RunState)
	}
	if after.Messages[1].DeliveryStatus != "INTERRUPTED" {
		t.Fatalf("expected REPLYING bubble marked INTERRUPTED, got %q", after.Messages[1].DeliveryStatus)
	}
}

func TestSendBotMessageClearsUnreadAndStripsDrafts(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_colab"
	convID := "bconv_send_clears"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{ID: botID, Name: "colab抢机专员", ProviderName: "Antigravity", Model: "Gemini 4 Neon"}}
		d.BotConversations = []proto.BotConversation{{
			ID:          convID,
			BotID:       botID,
			Title:       "colab抢机专员",
			Kind:        "DIRECT",
			RunState:    "RUNNING", // queued path avoids spawning external CLI
			UnreadCount: 2,
			DraftText:   "怎么又显示中断",
			Messages: []proto.BotChatBubble{
				{ID: "ba_prev", IsFromUser: false, Text: "旧消息", DeliveryStatus: "REPLIED", SpeakerBotID: &botID, CreatedAtMs: 1000},
			},
		}}
		return proto.DeltaPatch{}
	})

	// Put a dummy active run so SendBotMessage takes the queue path without invoking any real CLI.
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	eng.mu.Lock()
	eng.botCancels[convID] = cancel
	eng.mu.Unlock()
	_ = ctx

	if _, msg := eng.SendBotMessage(ctx, BotSendParams{ConversationID: convID, Text: "再看一眼"}); msg != "" {
		t.Fatalf("SendBotMessage queued: %s", msg)
	}
	after := st.Snapshot().BotConversations[0]
	if after.UnreadCount != 0 {
		t.Fatalf("expected SendBotMessage to clear UnreadCount=0, got %d", after.UnreadCount)
	}
	if after.DraftText != "" {
		t.Fatalf("expected SendBotMessage to clear DraftText, got %q", after.DraftText)
	}
}

func TestSendBotMessageSyncsActiveSideChatScopeForUnreadAndRouting(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	defer eng.Stop()

	botID := "bot_ops"
	convID := "bconv_side_scope"
	sideID := "side_exp"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = []proto.BotContact{{ID: botID, Name: "运维助手", ProviderName: "Antigravity", Model: "Gemini 4 Neon"}}
		d.BotConversations = []proto.BotConversation{{
			ID:       convID,
			BotID:    botID,
			Title:    "运维助手",
			Kind:     "DIRECT",
			RunState: "RUNNING", // queued path avoids spawning external CLI
			SideChats: []proto.BotSideChat{
				{ID: sideID, Title: "实验旁聊", HasUnread: true},
			},
		}}
		return proto.DeltaPatch{}
	})

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	eng.mu.Lock()
	eng.botCancels[convID] = cancel
	eng.mu.Unlock()

	// 1. Sending into side_exp must sync ActiveSideChatID=side_exp and clear side_exp.HasUnread.
	if _, msg := eng.SendBotMessage(ctx, BotSendParams{
		ConversationID: convID,
		SideChatID:     &sideID,
		Text:           "旁聊问题",
	}); msg != "" {
		t.Fatalf("SendBotMessage(side): %s", msg)
	}
	afterSide := st.Snapshot().BotConversations[0]
	if afterSide.ActiveSideChatID == nil || *afterSide.ActiveSideChatID != sideID {
		t.Fatalf("expected ActiveSideChatID=%q after side send, got %v", sideID, afterSide.ActiveSideChatID)
	}
	if afterSide.SideChats[0].HasUnread {
		t.Fatalf("expected active sideChat HasUnread=false after sending inside it")
	}

	// 2. Switching back to main chat (SideChatID==nil, Conversation.ActiveSideChatID==nil) clears ActiveSideChatID and routes to main.
	mainConv := afterSide
	mainConv.ActiveSideChatID = nil
	if _, msg := eng.SendBotMessage(ctx, BotSendParams{
		ConversationID: convID,
		Conversation:   &mainConv,
		Text:           "回到主聊",
	}); msg != "" {
		t.Fatalf("SendBotMessage(main): %s", msg)
	}
	afterMain := st.Snapshot().BotConversations[0]
	if afterMain.ActiveSideChatID != nil {
		t.Fatalf("expected ActiveSideChatID=nil after sending in main chat, got %q", *afterMain.ActiveSideChatID)
	}
	if len(afterMain.Messages) == 0 || afterMain.Messages[len(afterMain.Messages)-1].Text != "回到主聊" {
		t.Fatalf("expected main chat bubble routed to main Messages, got %+v", afterMain.Messages)
	}
}
