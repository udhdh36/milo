package orchestrator

import (
	"context"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func pendingCard(t *testing.T, st *store.Store, sid, aID string) *proto.BotApprovalCard {
	t.Helper()
	for _, s := range st.Snapshot().Sessions {
		if s.ID != sid {
			continue
		}
		for _, m := range s.Messages {
			if m.ID == aID {
				return m.ApprovalCard
			}
		}
	}
	return nil
}

func TestChatApprovalCardRoundTrip(t *testing.T) {
	st, err := store.New(t.TempDir(), 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	e := New(st)
	st.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{ID: "sess_appr", Messages: []proto.ChatMessage{{ID: "a1", Text: "working"}}}
		d.Sessions = append(d.Sessions, sess)
		return proto.DeltaPatch{Session: &sess}
	})

	for _, approve := range []bool{true, false} {
		done := make(chan bool, 1)
		go func() {
			done <- e.requestChatApproval(context.Background(), "sess_appr", "a1", providers.PermissionRequest{Title: "运行测试", Detail: "npm test", Risk: "执行命令"})
		}()
		var card *proto.BotApprovalCard
		for i := 0; i < 100; i++ {
			if card = pendingCard(t, st, "sess_appr", "a1"); card != nil && card.Decision == "PENDING" {
				break
			}
			time.Sleep(10 * time.Millisecond)
		}
		if card == nil || card.Decision != "PENDING" || card.CommandPreview != "npm test" {
			t.Fatalf("expected pending card, got %+v", card)
		}
		if !e.ResolveChatApproval(card.ID, approve) {
			t.Fatalf("resolve returned false for live card")
		}
		if got := <-done; got != approve {
			t.Fatalf("approval result %v, want %v", got, approve)
		}
		want := "REJECTED"
		if approve {
			want = "APPROVED"
		}
		if c := pendingCard(t, st, "sess_appr", "a1"); c == nil || c.Decision != want {
			t.Fatalf("card decision %+v, want %s", c, want)
		}
		if e.ResolveChatApproval(card.ID, true) {
			t.Fatalf("resolving an already-decided card must return false")
		}
	}

	// Stopping the turn (ctx cancel) rejects the pending request.
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan bool, 1)
	go func() { done <- e.requestChatApproval(ctx, "sess_appr", "a1", providers.PermissionRequest{Title: "x"}) }()
	time.Sleep(50 * time.Millisecond)
	cancel()
	select {
	case got := <-done:
		if got {
			t.Fatalf("cancelled request must be rejected")
		}
	case <-time.After(2 * time.Second):
		t.Fatalf("cancelled request did not return")
	}
}
