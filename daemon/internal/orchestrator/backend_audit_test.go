package orchestrator

import (
	"context"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestBackendAuditOneShotAlias(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	eng := New(st)
	defer eng.Stop()
	st.UpdateNoEmit(func(d *store.DiskState) {
		d.Settings.MidTurnSendMode = "QUEUE"
		d.Sessions = []proto.ChatSession{{ID: "s", IsRunning: true}}
		d.ScheduledTasks = []proto.ScheduledTask{{ID: "task", SessionID: "s", Cadence: "单次", TimeLabel: "09:00", IsEnabled: true}}
	})
	today := time.Date(2026, 12, 19, 9, 0, 0, 0, time.Local)
	if !isScheduledTaskDue(st.Snapshot().ScheduledTasks[0], today) {
		t.Fatal("invalid fixture")
	}
	if !eng.RunScheduledTaskNow("task") {
		t.Fatal("task not accepted")
	}
	snap := st.Snapshot()
	if isScheduledTaskDue(snap.ScheduledTasks[0], today.AddDate(0, 0, 1)) {
		t.Errorf("cadence normalized to %s, task due again tomorrow at 09:00", normalizeScheduledCadence(snap.ScheduledTasks[0].Cadence))
	}
}

func TestBackendAuditLockedChildRejectsFollowupAndSchedule(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	defer st.Close()
	eng := New(st)
	defer eng.Stop()
	pid := "parent"
	st.UpdateNoEmit(func(d *store.DiskState) {
		d.Sessions = []proto.ChatSession{{ID: pid}, {ID: "child", IsLocked: true, ParentSessionID: &pid, MessageSeq: 3, QueuedPrompts: []proto.BotQueuedPrompt{{ID: "q", Text: "hold"}}}}
		d.ScheduledTasks = []proto.ScheduledTask{{ID: "task", SessionID: "child", Cadence: "ONCE", IsEnabled: true}}
	})
	if _, err := eng.SendToSubagent(context.Background(), SendToSubagentRequest{ParentSessionID: pid, SubagentID: "child", Message: "blocked"}); err == nil {
		t.Fatal("locked child accepted follow-up")
	}
	if eng.RunScheduledTaskNow("task") || eng.DrainNextChatQueuedPrompt("child") {
		t.Fatal("locked chat dispatched")
	}
	snap := st.Snapshot()
	if snap.Sessions[1].MessageSeq != 3 || len(snap.Sessions[1].QueuedPrompts) != 1 || !snap.ScheduledTasks[0].IsEnabled {
		t.Fatal("blocked request consumed work")
	}
}
