package server

import (
	"encoding/json"
	"fmt"
	"net/http/httptest"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestRateLimitKeyIgnoresSpoofedForwardingHeadersFromLAN(t *testing.T) {
	r := httptest.NewRequest("POST", "/v1/pair/exchange", nil)
	r.RemoteAddr = "192.168.1.50:5555"
	r.Header.Set("X-Forwarded-For", "10.9.9.9")
	r.Header.Set("CF-Connecting-IP", "1.2.3.4")
	if got := clientRateLimitKey(r); got != "ip:192.168.1.50" {
		t.Fatalf("LAN peer must be keyed by socket address, got %q", got)
	}
	r2 := httptest.NewRequest("POST", "/v1/pair/exchange", nil)
	r2.RemoteAddr = "127.0.0.1:4444"
	r2.Header.Set("CF-Connecting-IP", "1.2.3.4")
	if got := clientRateLimitKey(r2); got != "ip:1.2.3.4" {
		t.Fatalf("loopback tunnel peer should use CF-Connecting-IP, got %q", got)
	}
}

// Failures spread across many distinct caller keys must still exhaust the global budget.
func TestGlobalPairFailureBudget(t *testing.T) {
	s := &Server{pairFailTimes: make(map[string][]time.Time)}
	for i := 0; i < pairGlobalMaxFailWin; i++ {
		key := fmt.Sprintf("pair:ip:10.0.0.%d", i)
		if s.pairAttemptBlocked(key) {
			t.Fatalf("blocked too early at attempt %d", i)
		}
		s.notePairFailure(key)
	}
	if !s.pairAttemptBlocked("pair:ip:10.9.9.9") {
		t.Fatalf("expected global budget to block a fresh caller after %d failures", pairGlobalMaxFailWin)
	}
}

func upsertSession(t *testing.T, srv *Server, sess proto.ChatSession) {
	t.Helper()
	raw, _ := json.Marshal(sess)
	res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "u", Method: "session.upsert", Params: raw})
	if res.Error != "" {
		t.Fatalf("session.upsert: %s", res.Error)
	}
}

func sessionByID(srv *Server, id string) proto.ChatSession {
	for _, s := range srv.Store.Snapshot().Sessions {
		if s.ID == id {
			return s
		}
	}
	return proto.ChatSession{}
}

// A metadata edit from a device holding an older copy must not roll back newer messages, while an
// up-to-date client edit (e.g. deleting a message) is accepted and bumps the version.
func TestSessionUpsertRejectsStaleMessageCopy(t *testing.T) {
	srv, _ := setupTestServer(t)
	base := proto.ChatSession{ID: "sess_seq", Title: "t", MessageSeq: 1, Messages: []proto.ChatMessage{
		{ID: "u1", IsUser: true, Text: "hi"}, {ID: "a1", Text: "hello"},
	}}
	upsertSession(t, srv, base)

	// Daemon-side change (e.g. another device sent a message / a turn finished).
	srv.Store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		for i := range d.Sessions {
			if d.Sessions[i].ID == "sess_seq" {
				d.Sessions[i].Messages = append(d.Sessions[i].Messages, proto.ChatMessage{ID: "u2", IsUser: true, Text: "new"}, proto.ChatMessage{ID: "a2", Text: "newer"})
				d.Sessions[i].MessageSeq++
				cp := d.Sessions[i]
				return proto.DeltaPatch{Session: &cp}
			}
		}
		return proto.DeltaPatch{}
	})

	stale := base
	stale.Title = "renamed"
	upsertSession(t, srv, stale)
	got := sessionByID(srv, "sess_seq")
	if got.Title != "renamed" || len(got.Messages) != 4 {
		t.Fatalf("stale copy must keep daemon messages but apply metadata: title=%q msgs=%d", got.Title, len(got.Messages))
	}

	fresh := got
	fresh.Messages = fresh.Messages[:2] // client deleted the last exchange
	upsertSession(t, srv, fresh)
	got2 := sessionByID(srv, "sess_seq")
	if len(got2.Messages) != 2 || got2.MessageSeq <= got.MessageSeq {
		t.Fatalf("up-to-date edit should apply and bump seq: msgs=%d seq=%d (was %d)", len(got2.Messages), got2.MessageSeq, got.MessageSeq)
	}

	// The other device still holds the pre-delete copy: it must not resurrect deleted messages.
	upsertSession(t, srv, got)
	if n := len(sessionByID(srv, "sess_seq").Messages); n != 2 {
		t.Fatalf("older copy resurrected deleted messages: %d", n)
	}
}

// chat.regenerate and chat.editResend mutate session.Messages on the daemon and must bump MessageSeq
// so clients holding optimistic local bumps never reject the authoritative daemon sessionUpsert.
func TestChatRegenerateAndEditResendAdvanceMessageSeq(t *testing.T) {
	srv, _ := setupTestServer(t)
	base := proto.ChatSession{
		ID:         "sess_regen_seq",
		Title:      "regen",
		MessageSeq: 3,
		Messages: []proto.ChatMessage{
			{ID: "u1", IsUser: true, Text: "first"},
			{ID: "a1", Text: "reply 1"},
			{ID: "u2", IsUser: true, Text: "second"},
			{ID: "a2", Text: "reply 2"},
		},
	}
	upsertSession(t, srv, base)
	seqBefore := sessionByID(srv, "sess_regen_seq").MessageSeq

	regenEnv := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "rpc_regen_seq",
		Method: "chat.regenerate",
		Params: mustJSON(map[string]any{
			"sessionId":          "sess_regen_seq",
			"assistantMessageId": "a1",
		}),
	})
	if regenEnv.OK == nil || !*regenEnv.OK {
		t.Fatalf("chat.regenerate failed: %s", regenEnv.Error)
	}
	srv.Engine.StopChat("sess_regen_seq")
	afterRegen := sessionByID(srv, "sess_regen_seq")
	if afterRegen.MessageSeq <= seqBefore {
		t.Fatalf("chat.regenerate must advance MessageSeq: before=%d after=%d", seqBefore, afterRegen.MessageSeq)
	}

	seqBeforeEdit := afterRegen.MessageSeq
	editEnv := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "rpc_edit_seq",
		Method: "chat.editResend",
		Params: mustJSON(map[string]any{
			"sessionId":     "sess_regen_seq",
			"userMessageId": "u1",
			"newText":       "edited prompt",
		}),
	})
	if editEnv.OK == nil || !*editEnv.OK {
		t.Fatalf("chat.editResend failed: %s", editEnv.Error)
	}
	srv.Engine.StopChat("sess_regen_seq")
	afterEdit := sessionByID(srv, "sess_regen_seq")
	if afterEdit.MessageSeq <= seqBeforeEdit {
		t.Fatalf("chat.editResend must advance MessageSeq: before=%d after=%d", seqBeforeEdit, afterEdit.MessageSeq)
	}
}
