package orchestrator

import (
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestSchedulerCronStepRangesSunday7AndOnceDate(t *testing.T) {
	// Step ranges a-b/s
	if !matchCronToken("1-10/3", 1, false) || !matchCronToken("1-10/3", 4, false) || !matchCronToken("1-10/3", 7, false) || !matchCronToken("1-10/3", 10, false) {
		t.Fatalf("expected 1-10/3 to match 1,4,7,10")
	}
	if matchCronToken("1-10/3", 2, false) || matchCronToken("1-10/3", 11, false) {
		t.Fatalf("expected 1-10/3 to reject 2 and 11")
	}

	// Sunday=7 equivalence
	if !matchCronToken("7", 0, true) {
		t.Fatalf("expected cron dow '7' to match Sunday (0)")
	}
	if !matchCronToken("5-7", 0, true) {
		t.Fatalf("expected cron dow '5-7' to match Sunday (0)")
	}

	// Multi-space 5-field cron expression
	sun0900 := time.Date(2026, 12, 6, 9, 0, 0, 0, time.Local) // Sunday 09:00
	if !matchCron5Field("0   9   *   *   7", sun0900) {
		t.Fatalf("expected multi-space cron with dow=7 to match Sunday 09:00")
	}

	// Bot cron label padding: "9:00" matches 09:00, "19:00" does NOT match 09:00
	if !matchBotCronLabel("每天 9:00 汇报", sun0900) {
		t.Fatalf("expected '每天 9:00 汇报' to match 09:00")
	}
	if matchBotCronLabel("每天 19:00 汇报", sun0900) {
		t.Fatalf("expected '每天 19:00 汇报' NOT to match 09:00")
	}

	// ONCE task scheduled for tomorrow must NOT fire today
	tomorrowTask := proto.ScheduledTask{
		ID:           "t_once",
		IsEnabled:    true,
		Cadence:      "ONCE",
		TimeLabel:    "2026-12-07 09:00",
		NextRunLabel: "2026-12-07 09:00",
	}
	if isScheduledTaskDue(tomorrowTask, sun0900) {
		t.Fatalf("ONCE task scheduled for 2026-12-07 must NOT fire on 2026-12-06")
	}
	mon0900 := time.Date(2026, 12, 7, 9, 0, 0, 0, time.Local)
	if !isScheduledTaskDue(tomorrowTask, mon0900) {
		t.Fatalf("ONCE task scheduled for 2026-12-07 09:00 should fire on 2026-12-07 09:00")
	}

	// WEEKLY task honors explicit weekday instead of hardcoding Monday
	wedTask := proto.ScheduledTask{
		ID:        "t_wed",
		IsEnabled: true,
		Cadence:   "WEEKLY",
		TimeLabel: "周三 09:00",
	}
	if isScheduledTaskDue(wedTask, mon0900) {
		t.Fatalf("Wednesday WEEKLY task should NOT fire on Monday")
	}
	wed0900 := time.Date(2026, 12, 9, 9, 0, 0, 0, time.Local)
	if !isScheduledTaskDue(wedTask, wed0900) {
		t.Fatalf("Wednesday WEEKLY task should fire on Wednesday 09:00")
	}

	// Localized/mixed-case cadence tokens and HOURLY must fire cleanly (Linux/macOS/Android parity)
	if !isScheduledTaskDue(proto.ScheduledTask{ID: "t_zh_daily", IsEnabled: true, Cadence: "每天", TimeLabel: "09:00"}, mon0900) {
		t.Fatalf("localized '每天' cadence should normalize to DAILY")
	}
	if !isScheduledTaskDue(proto.ScheduledTask{ID: "t_en_daily", IsEnabled: true, Cadence: "Daily", TimeLabel: "09:00"}, mon0900) {
		t.Fatalf("mixed-case 'Daily' cadence should normalize to DAILY")
	}
	if !isScheduledTaskDue(proto.ScheduledTask{ID: "t_hourly", IsEnabled: true, Cadence: "HOURLY", TimeLabel: "14:15"}, time.Date(2026, 12, 7, 16, 15, 0, 0, time.Local)) {
		t.Fatalf("HOURLY cadence should fire at matching minute")
	}
	if isScheduledTaskDue(proto.ScheduledTask{ID: "t_hourly_miss", IsEnabled: true, Cadence: "每小时", TimeLabel: "14:15"}, time.Date(2026, 12, 7, 16, 20, 0, 0, time.Local)) {
		t.Fatalf("HOURLY cadence should not fire at non-matching minute")
	}
}

func TestRunScheduledTaskNowDoesNotRecreateDeletedSession(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	eng := New(st)
	t.Cleanup(func() { eng.Stop() })

	st.MutateAndEmit("scheduleUpsert", func(d *store.DiskState) proto.DeltaPatch {
		tk := proto.ScheduledTask{
			ID:        "task_missing_sess",
			Title:     "Ghost Task",
			SessionID: "sess_does_not_exist",
			Cadence:   "DAILY",
			TimeLabel: "09:00",
			ModelName: "GPT-5.4",
			IsEnabled: true,
		}
		d.ScheduledTasks = append(d.ScheduledTasks, tk)
		return proto.DeltaPatch{ScheduledTask: &tk}
	})

	if eng.RunScheduledTaskNow("task_missing_sess") {
		t.Fatalf("expected RunScheduledTaskNow to return false for deleted session")
	}
	snap := st.Snapshot()
	for _, s := range snap.Sessions {
		if s.ID == "sess_does_not_exist" {
			t.Fatalf("RunScheduledTaskNow must NOT recreate a deleted session")
		}
	}
	for _, tk := range snap.ScheduledTasks {
		if tk.ID == "task_missing_sess" && tk.IsEnabled {
			t.Fatalf("expected task targeting deleted session to be disabled")
		}
	}
}

func TestCoalescerCloseAndFlushPreventsLateAppend(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	st.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{
			ID: "sess_coal",
			Messages: []proto.ChatMessage{
				{ID: "msg_a", IsUser: false, Text: ""},
			},
		}
		d.Sessions = append(d.Sessions, sess)
		return proto.DeltaPatch{Session: &sess}
	})

	coal := newSessionDeltaCoalescer(st, "sess_coal", "msg_a")
	coal.Append("hello ")
	coal.Append("world")
	coal.CloseAndFlush()
	// Late append after close must be ignored
	coal.Append(" STALE_DUPLICATE")
	time.Sleep(40 * time.Millisecond)

	snap := st.Snapshot()
	for _, s := range snap.Sessions {
		if s.ID == "sess_coal" {
			got := s.Messages[0].Text
			if got != "hello world" {
				t.Fatalf("expected exact 'hello world' without stale trailing text, got %q", got)
			}
			return
		}
	}
	t.Fatalf("sess_coal not found")
}
