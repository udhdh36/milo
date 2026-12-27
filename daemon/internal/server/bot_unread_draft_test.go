package server

import (
	"encoding/json"
	"testing"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func botConvByID(srv *Server, id string) proto.BotConversation {
	for _, c := range srv.Store.Snapshot().BotConversations {
		if c.ID == id {
			return c
		}
	}
	return proto.BotConversation{}
}

func upsertBotConv(t *testing.T, srv *Server, conv proto.BotConversation) {
	t.Helper()
	raw, err := json.Marshal(conv)
	if err != nil {
		t.Fatalf("marshal botConv: %v", err)
	}
	res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "bc_up", Method: "botConv.upsert", Params: raw})
	if res.Error != "" {
		t.Fatalf("botConv.upsert failed: %s", res.Error)
	}
}

func TestBotConvMarkReadStaleUpsertProtectionAndExplicitSetUnread(t *testing.T) {
	srv, _ := setupTestServer(t)

	convID := "bconv_unread_sync"
	topicID := "topic_alerts"
	sideID := "side_exp"
	upsertBotConv(t, srv, proto.BotConversation{
		ID:          convID,
		BotID:       "bot_test",
		Title:       "colab抢机专员",
		Kind:        "DIRECT",
		UnreadCount: 2,
		ReadSeq:     3,
		Messages: []proto.BotChatBubble{
			{ID: "b_u1", IsFromUser: true, Text: "帮我抢机器", DeliveryStatus: "READ", CreatedAtMs: 1000},
			{ID: "b_a1", IsFromUser: false, Text: "已完成抢机，拿到 A100 实例。", DeliveryStatus: "REPLIED", CreatedAtMs: 2000},
		},
		Topics: []proto.BotGroupTopic{
			{ID: topicID, Title: "告警", HasUnread: true},
		},
		SideChats: []proto.BotSideChat{
			{ID: sideID, Title: "实验", HasUnread: true},
		},
	})

	staleCopy := botConvByID(srv, convID)
	if staleCopy.UnreadCount != 2 {
		t.Fatalf("expected initial unreadCount=2, got %d", staleCopy.UnreadCount)
	}

	// 1. Mark read via dedicated RPC clears UnreadCount & scoped HasUnread and advances ReadSeq + LastReadBubbleID.
	markParams, _ := json.Marshal(map[string]any{
		"conversationId": convID,
		"topicId":        topicID,
		"sideChatId":     sideID,
	})
	res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "mr_bot_1", Method: "botConv.markRead", Params: markParams})
	if res.Error != "" {
		t.Fatalf("botConv.markRead failed: %s", res.Error)
	}

	afterRead := botConvByID(srv, convID)
	if afterRead.UnreadCount != 0 {
		t.Fatalf("expected unreadCount=0 after botConv.markRead, got %d", afterRead.UnreadCount)
	}
	if afterRead.Topics[0].HasUnread || afterRead.SideChats[0].HasUnread {
		t.Fatalf("expected scoped topic & sideChat hasUnread=false after markRead")
	}
	if afterRead.ReadSeq <= staleCopy.ReadSeq {
		t.Fatalf("expected ReadSeq to advance: got %d <= %d", afterRead.ReadSeq, staleCopy.ReadSeq)
	}
	if afterRead.LastReadBubbleID != "b_a1" {
		t.Fatalf("expected LastReadBubbleID=b_a1, got %q", afterRead.LastReadBubbleID)
	}

	// 2. A stale botConv.upsert from another device (with older ReadSeq and old UnreadCount=2 / HasUnread=true)
	// MUST NOT resurrect unread counts or topic/sideChat badges.
	staleCopy.IsPinned = true
	staleCopy.UnreadCount = 2
	staleCopy.Topics[0].HasUnread = true
	staleCopy.SideChats[0].HasUnread = true
	upsertBotConv(t, srv, staleCopy)

	afterStale := botConvByID(srv, convID)
	if afterStale.UnreadCount != 0 {
		t.Fatalf("stale botConv.upsert resurrected unreadCount=%d", afterStale.UnreadCount)
	}
	if afterStale.Topics[0].HasUnread || afterStale.SideChats[0].HasUnread {
		t.Fatalf("stale botConv.upsert resurrected scoped hasUnread")
	}
	if !afterStale.IsPinned {
		t.Fatalf("expected metadata change IsPinned=true to apply")
	}
	if afterStale.ReadSeq < afterRead.ReadSeq {
		t.Fatalf("expected monotonic ReadSeq >= %d, got %d", afterRead.ReadSeq, afterStale.ReadSeq)
	}

	// 3. Explicit botConv.setUnread sets unreadCount=1, clears LastReadBubbleID, advances ReadSeq.
	setParams, _ := json.Marshal(map[string]any{
		"conversationId": convID,
		"unreadCount":    1,
	})
	res2 := srv.executeSyncRPC(proto.RpcEnvelope{ID: "su_bot_1", Method: "botConv.setUnread", Params: setParams})
	if res2.Error != "" {
		t.Fatalf("botConv.setUnread failed: %s", res2.Error)
	}
	afterSetUnread := botConvByID(srv, convID)
	if afterSetUnread.UnreadCount != 1 {
		t.Fatalf("expected unreadCount=1 after botConv.setUnread, got %d", afterSetUnread.UnreadCount)
	}
	if afterSetUnread.LastReadBubbleID != "" {
		t.Fatalf("expected LastReadBubbleID cleared on explicit setUnread, got %q", afterSetUnread.LastReadBubbleID)
	}
	if afterSetUnread.ReadSeq <= afterStale.ReadSeq {
		t.Fatalf("expected ReadSeq to advance on setUnread: got %d <= %d", afterSetUnread.ReadSeq, afterStale.ReadSeq)
	}

	// 4. Calling botConv.setUnread with unreadCount=0 delegates to ClearBotConvUnread.
	clearParams, _ := json.Marshal(map[string]any{
		"conversationId": convID,
		"unreadCount":    0,
	})
	res3 := srv.executeSyncRPC(proto.RpcEnvelope{ID: "su_bot_0", Method: "botConv.setUnread", Params: clearParams})
	if res3.Error != "" {
		t.Fatalf("botConv.setUnread(0) failed: %s", res3.Error)
	}
	if got := botConvByID(srv, convID); got.UnreadCount != 0 || got.LastReadBubbleID != "b_a1" {
		t.Fatalf("expected unread=0 & LastReadBubbleID=b_a1 after setUnread(0), got unread=%d lastRead=%q", got.UnreadCount, got.LastReadBubbleID)
	}
}

func TestDaemonStripsDraftTextOnUpsertAndStartupSanitization(t *testing.T) {
	srv, _ := setupTestServer(t)

	// 1. session.upsert strips DraftText.
	upsertSession(t, srv, proto.ChatSession{
		ID:        "sess_draft_strip",
		Title:     "草稿测试",
		DraftText: "僵尸输入草稿",
	})
	if got := sessionByID(srv, "sess_draft_strip"); got.DraftText != "" {
		t.Fatalf("expected session.upsert to strip DraftText, got %q", got.DraftText)
	}

	// 2. botConv.upsert strips DraftText on main, topics, and sideChats.
	upsertBotConv(t, srv, proto.BotConversation{
		ID:        "bconv_draft_strip",
		BotID:     "bot_colab",
		Title:     "colab抢机专员",
		Kind:      "DIRECT",
		DraftText: "怎么又显示中断",
		Topics: []proto.BotGroupTopic{
			{ID: "tp_1", Title: "主频道", DraftText: "话题草稿"},
		},
		SideChats: []proto.BotSideChat{
			{ID: "sc_1", Title: "旁聊", DraftText: "旁聊草稿"},
		},
	})
	gotConv := botConvByID(srv, "bconv_draft_strip")
	if gotConv.DraftText != "" || gotConv.Topics[0].DraftText != "" || gotConv.SideChats[0].DraftText != "" {
		t.Fatalf("expected botConv.upsert to strip all drafts, got main=%q topic=%q side=%q",
			gotConv.DraftText, gotConv.Topics[0].DraftText, gotConv.SideChats[0].DraftText)
	}

	// 3. Startup store reload sanitizes legacy persisted DraftText and stale UnreadCount matching LastReadBubbleID.
	dir := t.TempDir()
	st1, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New #1: %v", err)
	}
	st1.MutateAndEmit("seedLegacy", func(d *store.DiskState) proto.DeltaPatch {
		d.Sessions = []proto.ChatSession{
			{ID: "legacy_s", Title: "Legacy", DraftText: "老草稿"},
		}
		d.BotConversations = []proto.BotConversation{
			{
				ID:               "legacy_bc",
				BotID:            "bot_1",
				Title:            "Legacy Bot",
				DraftText:        "怎么又显示中断",
				UnreadCount:      3,
				LastReadBubbleID: "b_done",
				Messages: []proto.BotChatBubble{
					{ID: "b_done", IsFromUser: false, Text: "已完成", DeliveryStatus: "REPLIED", CreatedAtMs: 5000},
				},
				Topics:    []proto.BotGroupTopic{{ID: "t1", Title: "T1", DraftText: "遗留话题草稿"}},
				SideChats: []proto.BotSideChat{{ID: "s1", Title: "S1", DraftText: "遗留旁聊草稿"}},
			},
		}
		return proto.DeltaPatch{}
	})
	st1.FlushNow()

	st2, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New #2: %v", err)
	}
	snap := st2.Snapshot()
	if snap.Sessions[0].DraftText != "" {
		t.Fatalf("expected legacy session DraftText sanitized on load, got %q", snap.Sessions[0].DraftText)
	}
	bc := snap.BotConversations[0]
	if bc.DraftText != "" || bc.Topics[0].DraftText != "" || bc.SideChats[0].DraftText != "" {
		t.Fatalf("expected legacy botConv drafts sanitized on load, got main=%q topic=%q side=%q",
			bc.DraftText, bc.Topics[0].DraftText, bc.SideChats[0].DraftText)
	}
	if bc.UnreadCount != 0 {
		t.Fatalf("expected stale UnreadCount cleared when LastReadBubbleID == latest bubble, got %d", bc.UnreadCount)
	}
}

func TestLatestBotConvBubbleIDSkipsReplyingPlaceholderAndTracksCards(t *testing.T) {
	conv := proto.BotConversation{
		ID: "bconv_watermark",
		Messages: []proto.BotChatBubble{
			{ID: "u1", IsFromUser: true, Text: "run", DeliveryStatus: "SENT", CreatedAtMs: 1000},
			{ID: "a_streaming", IsFromUser: false, Text: "", DeliveryStatus: "REPLYING", CreatedAtMs: 2000},
		},
	}
	// Plain REPLYING placeholder must be skipped so sending a message does not mark the future reply as read.
	if got := store.LatestBotConvBubbleID(conv); got != "u1" {
		t.Fatalf("expected u1 while assistant is plain REPLYING, got %q", got)
	}

	// Pending approval card on a REPLYING bubble gets a distinct card watermark key.
	conv.Messages[1].ApprovalCard = &proto.BotApprovalCard{ID: "appr_1", Decision: "PENDING"}
	if got := store.LatestBotConvBubbleID(conv); got != "a_streaming:appr:appr_1" {
		t.Fatalf("expected approval card watermark key, got %q", got)
	}

	// Unresolved takeover card on a REPLYING bubble gets a distinct takeover watermark key.
	conv.Messages[1].ApprovalCard = nil
	conv.Messages[1].TakeoverCard = &proto.BotTakeoverCard{ID: "tk_1", IsResolved: false}
	if got := store.LatestBotConvBubbleID(conv); got != "a_streaming:takeover:tk_1" {
		t.Fatalf("expected takeover card watermark key, got %q", got)
	}

	// Once finalized to REPLIED, watermark becomes the bubble ID itself.
	conv.Messages[1].TakeoverCard = nil
	conv.Messages[1].DeliveryStatus = "REPLIED"
	conv.Messages[1].Text = "任务完成"
	if got := store.LatestBotConvBubbleID(conv); got != "a_streaming" {
		t.Fatalf("expected finalized bubble ID a_streaming, got %q", got)
	}
}

func TestBotConvTimestampBackfillOnReloadAndUpsertPreservation(t *testing.T) {
	srv, _ := setupTestServer(t)

	histMs := int64(1764420000000) // valid >= 2020 epoch ms
	topicMs := histMs + 180000
	convID := "bconv_ts_preserve"
	upsertBotConv(t, srv, proto.BotConversation{
		ID:       convID,
		BotID:    "bot_chief",
		Title:    "幕僚长",
		Kind:     "GROUP",
		LastTime: "刚刚",
		Messages: []proto.BotChatBubble{
			{ID: "bu_1_1764420000000", IsFromUser: true, Text: "早上好", Timestamp: "刚刚", CreatedAtMs: 0},
		},
		Topics: []proto.BotGroupTopic{
			{
				ID:    "tp_1",
				Title: "排期",
				Messages: []proto.BotChatBubble{
					{ID: "ba_2", IsFromUser: false, Text: "已排好", Timestamp: "刚刚", CreatedAtMs: topicMs},
				},
			},
		},
		MessageSeq: 1,
	})

	saved := botConvByID(srv, convID)
	if saved.Messages[0].CreatedAtMs != histMs {
		t.Fatalf("expected embedded ID epoch ms %d backfilled on upsert, got %d", histMs, saved.Messages[0].CreatedAtMs)
	}
	if saved.UpdatedAtMs != topicMs {
		t.Fatalf("expected conv UpdatedAtMs=%d from latest topic bubble, got %d", topicMs, saved.UpdatedAtMs)
	}

	// Subsequent client upsert sending CreatedAtMs=0 / UpdatedAtMs=0 (e.g. toggling pin) preserves timestamps.
	pinCopy := saved
	pinCopy.IsPinned = true
	pinCopy.UpdatedAtMs = 0
	pinCopy.Topics[0].Messages[0].CreatedAtMs = 0
	upsertBotConv(t, srv, pinCopy)

	afterPin := botConvByID(srv, convID)
	if !afterPin.IsPinned {
		t.Fatalf("expected IsPinned=true")
	}
	if afterPin.Topics[0].Messages[0].CreatedAtMs != topicMs {
		t.Fatalf("expected bubble CreatedAtMs=%d preserved across upsert, got %d", topicMs, afterPin.Topics[0].Messages[0].CreatedAtMs)
	}
	if afterPin.UpdatedAtMs != topicMs {
		t.Fatalf("expected conv UpdatedAtMs=%d preserved across upsert, got %d", topicMs, afterPin.UpdatedAtMs)
	}

	// Disk reload backfills legacy Sessions and BotConversations lacking UpdatedAtMs.
	dir := t.TempDir()
	st1, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New #1: %v", err)
	}
	st1.MutateAndEmit("seedLegacyTs", func(d *store.DiskState) proto.DeltaPatch {
		d.Sessions = []proto.ChatSession{{
			ID:        "sess_legacy",
			Title:     "Legacy Chat",
			UpdatedAt: "刚刚",
			Messages: []proto.ChatMessage{
				{ID: "msg_a_1_1764420000000", IsUser: false, Text: "done", Timestamp: "刚刚"},
			},
		}}
		d.BotConversations = []proto.BotConversation{{
			ID:       "bconv_legacy",
			BotID:    "bot_chief",
			LastTime: "刚刚",
			Messages: []proto.BotChatBubble{
				{ID: "ba_9_1764420180000", IsFromUser: false, Text: "妥妥的", Timestamp: "刚刚", CreatedAtMs: 0},
			},
		}}
		return proto.DeltaPatch{}
	})
	st1.FlushNow()

	st2, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New #2: %v", err)
	}
	reloaded := st2.Snapshot()
	if reloaded.Sessions[0].UpdatedAtMs != histMs {
		t.Fatalf("expected reloaded session UpdatedAtMs=%d, got %d", histMs, reloaded.Sessions[0].UpdatedAtMs)
	}
	if reloaded.BotConversations[0].Messages[0].CreatedAtMs != topicMs {
		t.Fatalf("expected reloaded bubble CreatedAtMs=%d, got %d", topicMs, reloaded.BotConversations[0].Messages[0].CreatedAtMs)
	}
	if reloaded.BotConversations[0].UpdatedAtMs != topicMs {
		t.Fatalf("expected reloaded botConv UpdatedAtMs=%d, got %d", topicMs, reloaded.BotConversations[0].UpdatedAtMs)
	}
}

func TestClearBotConvUnreadFallsBackToFirstGroupTopicAndMonotonicMaxTs(t *testing.T) {
	conv := proto.BotConversation{
		ID:          "bconv_grp_default_topic",
		BotID:       "bot_1",
		Kind:        "GROUP",
		UnreadCount: 1,
		Topics: []proto.BotGroupTopic{
			{
				ID:        "tp_first",
				Title:     "主话题",
				HasUnread: true,
				Messages: []proto.BotChatBubble{
					{ID: "u1", IsFromUser: true, Text: "hi", DeliveryStatus: "READ", CreatedAtMs: 5000},
					{ID: "a1", IsFromUser: false, Text: "hello", DeliveryStatus: "REPLIED", CreatedAtMs: 6000},
				},
			},
			{
				ID:        "tp_other",
				Title:     "其它话题",
				HasUnread: true,
			},
		},
	}
	if maxTs := store.MaxBotConvBubbleCreatedAtMs(conv); maxTs != 6000 {
		t.Fatalf("expected MaxBotConvBubbleCreatedAtMs=6000, got %d", maxTs)
	}
	if !store.ClearBotConvUnread(&conv, nil, nil, false) {
		t.Fatalf("expected ClearBotConvUnread to report changed")
	}
	if conv.UnreadCount != 0 {
		t.Fatalf("expected UnreadCount=0, got %d", conv.UnreadCount)
	}
	if conv.Topics[0].HasUnread {
		t.Fatalf("expected default first group topic HasUnread cleared when ActiveTopicID is nil")
	}
	if !conv.Topics[1].HasUnread {
		t.Fatalf("expected non-default second topic HasUnread preserved when clearAllScopes=false")
	}
	if conv.LastReadBubbleID != "a1" {
		t.Fatalf("expected LastReadBubbleID=a1, got %q", conv.LastReadBubbleID)
	}
}
