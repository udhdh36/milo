package orchestrator

import (
	"context"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestBotReportRechecksOwnerBeforePublishing(t *testing.T) {
	st, e := setupTeamAndProactiveEngine(t)
	defer st.Close()
	sub := &notifyCaptureSub{}
	st.AddSubscriber(sub)
	defer st.RemoveSubscriber(sub)
	e.SetProactiveRunnersForTest(
		func(context.Context, proto.BotContact, ProactiveConfig, []string, string, []ProactiveHistoryEntry, bool) (ProactiveScoutProposal, string, error) {
			return ProactiveScoutProposal{ShouldSend: true, Bucket: proactiveBucketMemoryEcho, UsefulnessScore: 9, Angle: "git-only"}, "scout", nil
		},
		func(_ context.Context, bot proto.BotContact, conv proto.BotConversation, _ ProactiveConfig, _ ProactiveScoutProposal, _ string) (string, string, error) {
			// Simulate a delete and recreation with the same conversation ID during inference.
			st.UpdateNoEmit(func(d *store.DiskState) {
				d.BotConversations[1] = proto.BotConversation{ID: conv.ID, BotID: "bot_x", Kind: "DIRECT", RunState: "IDLE"}
			})
			return "git-only", "writer", nil
		},
	)
	result, err := e.RunBotProactivePulse(context.Background(), "bot_git", true)
	if err != nil {
		t.Fatal(err)
	}
	c := st.Snapshot().BotConversations[1]
	if result.Sent || len(c.Messages) != 0 || c.UnreadCount != 0 || len(sub.snapshot()) != 0 || len(e.loadProactiveHistoryLocked("bot_git")) != 0 {
		t.Fatalf("stale report sent=%t messages=%d unread=%d notifications=%d", result.Sent, len(c.Messages), c.UnreadCount, len(sub.snapshot()))
	}
}

func TestBotReportChiefReceivesAttributedResultsWithoutSideChats(t *testing.T) {
	st, e := setupTeamAndProactiveEngine(t)
	defer st.Close()
	st.UpdateNoEmit(func(d *store.DiskState) {
		c := &d.BotConversations[2]
		c.Messages = append(c.Messages,
			proto.BotChatBubble{ID: "ba_pr_1", ProactiveKind: "memory_echo", Text: "private-pulse"},
			proto.BotChatBubble{ID: "ba_rt_2", Text: "private-routine"},
			proto.BotChatBubble{ID: "bu_3", IsFromUser: true, Text: "⏱ [定时主动汇报 · private-schedule]"},
			proto.BotChatBubble{ID: "ba_4", Text: "private-result"})
	})
	check := func(brief string) {
		if !strings.Contains(brief, "X探长: private-result") || !strings.Contains(brief, "X探长: private-routine") ||
			!strings.Contains(brief, "SQLITE_BUSY") || !strings.Contains(brief, "持续追踪") ||
			strings.Contains(brief, "private-schedule") || strings.Contains(brief, "SIDE_SECRET") {
			t.Errorf("missing attributed team updates or leaked instructions/side chat: %s", brief)
		}
	}
	e.SetProactiveRunnersForTest(
		func(_ context.Context, _ proto.BotContact, _ ProactiveConfig, _ []string, brief string, _ []ProactiveHistoryEntry, _ bool) (ProactiveScoutProposal, string, error) {
			check(brief)
			return ProactiveScoutProposal{ShouldSend: true, Bucket: proactiveBucketCeoRadar, UsefulnessScore: 9, Angle: "review"}, "scout", nil
		},
		func(_ context.Context, _ proto.BotContact, _ proto.BotConversation, _ ProactiveConfig, _ ProactiveScoutProposal, brief string) (string, string, error) {
			check(brief)
			return "X探长已完成调研，建议本周内核查结果。", "writer", nil
		},
	)
	if r, err := e.RunBotProactivePulse(context.Background(), "bot_chief", true); err != nil || !r.Sent {
		t.Fatalf("%+v %v", r, err)
	}
	snap := st.Snapshot()
	last := snap.BotConversations[0].Messages[len(snap.BotConversations[0].Messages)-1]
	if last.SpeakerBotID == nil || *last.SpeakerBotID != "bot_chief" || !strings.Contains(last.Text, "X探长") || len(snap.BotConversations[2].Messages) != 6 {
		t.Fatal("team summary must be authored by and delivered to the chief alone")
	}
	if s, err := e.ReadTeamConversation(snap, "@x", 10); err != nil || !strings.Contains(s, "private-result") {
		t.Fatal("explicit team lookup lost original history")
	}
}

func TestBotReportQueuedDuringSideChatUsesMain(t *testing.T) {
	st, e := setupTeamAndProactiveEngine(t)
	defer st.Close()
	now := time.Date(2026, 12, 1, 9, 0, 0, 0, time.Local)
	cron := "每天 09:00"
	st.UpdateNoEmit(func(d *store.DiskState) {
		d.Bots[1].CronLabel = &cron
		c := &d.BotConversations[1]
		c.ActiveSideChatID = &c.SideChats[0].ID
	})
	snap := st.Snapshot()
	// Another turn starts after the scheduler took its snapshot.
	st.UpdateNoEmit(func(d *store.DiskState) { d.BotConversations[1].RunState = "RUNNING" })
	e.tickBotRoutines(now.Add(-time.Minute), now, snap)
	c := st.Snapshot().BotConversations[1]
	if len(c.QueuedPrompts) != 1 || c.QueuedPrompts[0].SideChatID != nil || len(c.SideChats[0].Messages) != 1 || len(c.Messages) != 3 {
		t.Fatalf("scheduled report escaped main scope: queued=%d side=%d main=%d", len(c.QueuedPrompts), len(c.SideChats[0].Messages), len(c.Messages))
	}
}

func TestBotReportsFinishOutOfOrder(t *testing.T) {
	st, e := setupTeamAndProactiveEngine(t)
	defer st.Close()
	sub := &notifyCaptureSub{}
	st.AddSubscriber(sub)
	defer st.RemoveSubscriber(sub)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	firstWriting, resume := make(chan struct{}), make(chan struct{})
	e.SetProactiveRunnersForTest(
		func(_ context.Context, b proto.BotContact, _ ProactiveConfig, _ []string, _ string, _ []ProactiveHistoryEntry, _ bool) (ProactiveScoutProposal, string, error) {
			return ProactiveScoutProposal{ShouldSend: true, Bucket: proactiveBucketMemoryEcho, UsefulnessScore: 9, Angle: b.ID}, "scout", nil
		},
		func(ctx context.Context, b proto.BotContact, _ proto.BotConversation, _ ProactiveConfig, p ProactiveScoutProposal, _ string) (string, string, error) {
			if b.ID == "bot_git" {
				close(firstWriting)
				select {
				case <-resume:
				case <-ctx.Done():
					return "", "", ctx.Err()
				}
			}
			return "report-" + p.Angle, "writer", nil
		},
	)
	done := make(chan bool, 1)
	go func() {
		got, err := e.RunBotProactivePulse(ctx, "bot_git", true)
		done <- got.Sent && err == nil
	}()
	select {
	case <-firstWriting:
	case <-ctx.Done():
		t.Fatal("first bot never reached writer")
	}
	st.UpdateNoEmit(func(d *store.DiskState) {
		c := &d.BotConversations[1]
		c.ActiveSideChatID = &c.SideChats[0].ID
		d.BotConversations[1], d.BotConversations[2] = d.BotConversations[2], d.BotConversations[1]
	})
	second, err := e.RunBotProactivePulse(ctx, "bot_x", true)
	close(resume)
	if !<-done || err != nil || !second.Sent {
		t.Fatalf("report delivery failed: %+v %v", second, err)
	}
	notes := sub.snapshot()
	if len(notes) != 2 || notes[0].SenderID != "bot_x" || notes[1].SenderID != "bot_git" {
		t.Fatalf("unexpected notifications: %+v", notes)
	}
	for i, c := range st.Snapshot().BotConversations[1:] {
		n := notes[i]
		h := e.loadProactiveHistoryLocked(c.BotID)
		last := c.Messages[len(c.Messages)-1]
		if last.Text != "report-"+c.BotID || last.SpeakerBotID == nil || *last.SpeakerBotID != c.BotID ||
			n.TargetID != c.ID || n.BubbleID != last.ID || n.SenderID != c.BotID || n.SideChatID != "" ||
			len(h) != 1 || h[0].ConvID != c.ID || h[0].BubbleID != last.ID || c.UnreadCount != 1 || c.MessageSeq == 0 {
			t.Fatalf("mismatched message, notification or history for %s: %+v %+v %+v", c.BotID, last, n, h)
		}
	}
}

func TestBotReportCannotTargetGroupOrDeletedContact(t *testing.T) {
	st, e := setupTeamAndProactiveEngine(t)
	defer st.Close()
	st.UpdateNoEmit(func(d *store.DiskState) {
		d.BotConversations[1].Kind = "GROUP"
		d.Bots = d.Bots[:2]
	})
	for _, c := range st.Snapshot().BotConversations[1:] {
		if e.appendBotReport(c.BotID, c.ID, proto.BotChatBubble{ID: "ba_rt_stale", Text: "wrong"}) {
			t.Fatalf("published report into %s", c.ID)
		}
	}
}

func TestBotReportToolScopeMatchesOwner(t *testing.T) {
	st, e := setupTeamAndProactiveEngine(t)
	defer st.Close()
	cid := st.Snapshot().BotConversations[1].ID
	if _, err := e.ResolveBotToolContext("bot_x", cid, "", ""); err == nil {
		t.Fatal("accepted root tool binding to another bot's DM")
	}
	if _, err := e.ResolveBotToolContextWithMeta("bot_x", cid, "", "", "peer", 1); err != nil {
		t.Fatalf("explicit delegation to a teammate was blocked: %v", err)
	}
	if _, err := e.ResolveBotToolContext("bot_git", cid, "", ""); err != nil {
		t.Fatal(err)
	}
}

func TestBotReportChiefOnlyAndNoVerbatimReplay(t *testing.T) {
	st, e := setupTeamAndProactiveEngine(t)
	defer st.Close()
	st.UpdateNoEmit(func(d *store.DiskState) {
		c := &d.BotConversations[2]
		c.Messages = append(c.Messages, proto.BotChatBubble{ID: "ba_pr_other", ProactiveKind: "memory_echo", Text: "这是 X 探长的原始汇报。"})
	})
	snap := st.Snapshot()
	prompt := BuildBotSystemContext(BotPromptContext{Bot: snap.Bots[0], BackgroundReport: true, TeamIntelBrief: "team-marker"})
	if !strings.Contains(prompt, "team-marker") || !strings.Contains(prompt, "注明来源") || strings.Contains(prompt, "只作背景") {
		t.Fatal("chief must be able to initiate attributed summaries")
	}
	e.SetProactiveRunnersForTest(
		func(_ context.Context, bot proto.BotContact, _ ProactiveConfig, _ []string, brief string, _ []ProactiveHistoryEntry, _ bool) (ProactiveScoutProposal, string, error) {
			if bot.ID != "bot_chief" && brief != "" {
				t.Error("specialist saw team brief")
			}
			return ProactiveScoutProposal{ShouldSend: true, Bucket: proactiveBucketMemoryEcho, UsefulnessScore: 9, Angle: "test"}, "scout", nil
		},
		func(_ context.Context, _ proto.BotContact, _ proto.BotConversation, _ ProactiveConfig, _ ProactiveScoutProposal, _ string) (string, string, error) {
			return "这是 X 探长的原始汇报。", "writer", nil
		},
	)
	for _, id := range []string{"bot_chief", "bot_git"} {
		r, err := e.RunBotProactivePulse(context.Background(), id, true)
		if err != nil || r.Sent || len(e.loadProactiveHistoryLocked(id)) != 0 {
			t.Fatalf("replayed another bot's report in %s: %+v %v", id, r, err)
		}
	}
}
