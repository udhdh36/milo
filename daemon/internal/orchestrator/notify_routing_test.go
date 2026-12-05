package orchestrator

import (
	"context"
	"encoding/json"
	"sync"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

type notifyCaptureSub struct {
	mu      sync.Mutex
	notifies []*proto.NotifyEvent
}

func (c *notifyCaptureSub) SendBytes(frame []byte) {
	var env proto.RpcEnvelope
	if err := json.Unmarshal(frame, &env); err == nil && env.Type == proto.EventNotify && env.Notify != nil {
		c.mu.Lock()
		c.notifies = append(c.notifies, env.Notify)
		c.mu.Unlock()
	}
}

func (c *notifyCaptureSub) snapshot() []*proto.NotifyEvent {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := make([]*proto.NotifyEvent, len(c.notifies))
	copy(out, c.notifies)
	return out
}

func TestRequestChatApprovalEmitsSingleSessionAttributedNotify(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	sub := &notifyCaptureSub{}
	st.AddSubscriber(sub)
	defer st.RemoveSubscriber(sub)

	e := New(st)
	projID := "proj_backend"
	st.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{
			ID:        "sess_deploy_1",
			Title:     "线上发布排查",
			ProjectID: &projID,
			Messages:  []proto.ChatMessage{{ID: "msg_a1", Text: "checking"}},
		}
		d.Sessions = append(d.Sessions, sess)
		return proto.DeltaPatch{Session: &sess}
	})

	done := make(chan bool, 1)
	go func() {
		done <- e.requestChatApproval(context.Background(), "sess_deploy_1", "msg_a1", providers.PermissionRequest{
			Title:  "执行迁移脚本",
			Detail: "go test ./...",
			Risk:   "执行命令",
		})
	}()

	var card *proto.BotApprovalCard
	for i := 0; i < 100; i++ {
		if card = pendingCard(t, st, "sess_deploy_1", "msg_a1"); card != nil && card.Decision == "PENDING" {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if card == nil {
		t.Fatalf("expected pending chat approval card")
	}

	if !e.ResolveChatApproval(card.ID, true) {
		t.Fatalf("expected ResolveChatApproval to succeed")
	}
	if !<-done {
		t.Fatalf("expected approved result")
	}

	notes := sub.snapshot()
	if len(notes) != 1 {
		t.Fatalf("expected exactly 1 approval_required notify (not duplicated on resolve), got %d: %+v", len(notes), notes)
	}
	n := notes[0]
	if n.Kind != "approval_required" || n.TargetType != "session" || n.TargetID != "sess_deploy_1" {
		t.Fatalf("unexpected notify routing: %+v", n)
	}
	if n.SenderName != "线上发布排查" || n.ConversationName != "线上发布排查" || n.BubbleID != "msg_a1" || n.ProjectID != projID {
		t.Fatalf("missing session attribution fields: %+v", n)
	}
}

func TestRequestBotApprovalEmitsBotAttributedNotifyForDMAndGroup(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	sub := &notifyCaptureSub{}
	st.AddSubscriber(sub)
	defer st.RemoveSubscriber(sub)

	e := New(st)
	topicID := "topic_ops"
	sideID := "side_gpu"
	foxID := "bot_fox"
	st.MutateAndEmit("botUpsert", func(d *store.DiskState) proto.DeltaPatch {
		fox := proto.BotContact{
			ID:          foxID,
			Name:        "小狐狸运维",
			AvatarStyle: "KITSUNE_FOX",
			AvatarColor: "#EA580C",
		}
		d.Bots = append(d.Bots, fox)
		dm := proto.BotConversation{
			ID:    "bconv_dm_fox",
			BotID: foxID,
			Title: "小狐狸运维",
			Kind:  "DIRECT",
			SideChats: []proto.BotSideChat{{
				ID:       sideID,
				Title:    "GPU 抢卡",
				Messages: []proto.BotChatBubble{{ID: "bb_dm_1", Text: "preparing"}},
			}},
		}
		grp := proto.BotConversation{
			ID:           "bconv_grp_ops",
			Title:        "SRE 作战室",
			Kind:         "GROUP",
			MemberBotIDs: []string{foxID},
			Topics: []proto.BotGroupTopic{{
				ID:    topicID,
				Title: "故障排查",
				Messages: []proto.BotChatBubble{{
					ID:           "bb_grp_1",
					SpeakerBotID: &foxID,
					Text:         "analyzing",
				}},
			}},
		}
		d.BotConversations = append(d.BotConversations, dm, grp)
		return proto.DeltaPatch{Bot: &fox}
	})

	// 1. DM SideChat approval
	dmDone := make(chan bool, 1)
	go func() {
		dmDone <- e.requestBotApproval(context.Background(), "bconv_dm_fox", nil, &sideID, "bb_dm_1", "小狐狸运维", providers.PermissionRequest{
			Title:  "重启 GPU 容器",
			Detail: "docker restart trainer",
		})
	}()
	var dmCardID string
	for i := 0; i < 100 && dmCardID == ""; i++ {
		for _, c := range st.Snapshot().BotConversations {
			if c.ID == "bconv_dm_fox" {
				for _, sc := range c.SideChats {
					if sc.ID == sideID && len(sc.Messages) > 0 && sc.Messages[0].ApprovalCard != nil {
						dmCardID = sc.Messages[0].ApprovalCard.ID
					}
				}
			}
		}
		time.Sleep(10 * time.Millisecond)
	}
	if dmCardID == "" {
		t.Fatalf("expected DM side-chat approval card")
	}
	if !e.ResolveApproval("bconv_dm_fox", "bb_dm_1", true) {
		t.Fatalf("failed to resolve DM bot approval")
	}
	<-dmDone

	// 2. Group Topic approval
	grpDone := make(chan bool, 1)
	go func() {
		grpDone <- e.requestBotApproval(context.Background(), "bconv_grp_ops", &topicID, nil, "bb_grp_1", "小狐狸运维", providers.PermissionRequest{
			Title:  "清理旧日志",
			Detail: "rm -rf /tmp/old.log",
		})
	}()
	var grpCardID string
	for i := 0; i < 100 && grpCardID == ""; i++ {
		for _, c := range st.Snapshot().BotConversations {
			if c.ID == "bconv_grp_ops" {
				for _, tp := range c.Topics {
					if tp.ID == topicID && len(tp.Messages) > 0 && tp.Messages[0].ApprovalCard != nil {
						grpCardID = tp.Messages[0].ApprovalCard.ID
					}
				}
			}
		}
		time.Sleep(10 * time.Millisecond)
	}
	if grpCardID == "" {
		t.Fatalf("expected group topic approval card")
	}
	if !e.ResolveApproval("bconv_grp_ops", "bb_grp_1", false) {
		t.Fatalf("failed to resolve group bot approval")
	}
	<-grpDone

	notes := sub.snapshot()
	if len(notes) != 2 {
		t.Fatalf("expected 2 bot approval notifications, got %d: %+v", len(notes), notes)
	}
	dmNote := notes[0]
	if dmNote.TargetType != "bot" || dmNote.TargetID != "bconv_dm_fox" || dmNote.SideChatID != sideID ||
		dmNote.BubbleID != "bb_dm_1" || dmNote.SenderID != "bot_fox" || dmNote.SenderName != "小狐狸运维" ||
		dmNote.SenderAvatarStyle != "KITSUNE_FOX" || dmNote.SenderAvatarColor != "#EA580C" || dmNote.IsGroup {
		t.Fatalf("unexpected DM bot approval notify: %+v", dmNote)
	}
	grpNote := notes[1]
	if grpNote.TargetType != "bot" || grpNote.TargetID != "bconv_grp_ops" || grpNote.TopicID != topicID ||
		grpNote.BubbleID != "bb_grp_1" || grpNote.SenderID != "bot_fox" || grpNote.SenderName != "小狐狸运维" ||
		grpNote.SenderAvatarStyle != "KITSUNE_FOX" || grpNote.ConversationName != "SRE 作战室" || !grpNote.IsGroup {
		t.Fatalf("unexpected Group bot approval notify: %+v", grpNote)
	}
}
