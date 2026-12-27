package server

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func TestChatRegenerateRejectsReadOnlyAndInvalidTargetsWithoutMutatingState(t *testing.T) {
	srv, ts := setupTestServer(t)
	defer ts.Close()

	// 1. Locked, archived, and orphan-assistant regular sessions must all reject chat.regenerate
	//    without clearing text, truncating subsequent turns, or bumping MessageSeq.
	for _, mode := range []string{"locked", "archived", "orphan_regular"} {
		id := "sess_regen_guard_" + mode
		upsertSession(t, srv, proto.ChatSession{
			ID:         id,
			Title:      "Guard " + mode,
			IsLocked:   mode == "locked",
			IsArchived: mode == "archived",
			IsRunning:  true,
			MessageSeq: 4,
			Messages: []proto.ChatMessage{
				{ID: "a1", IsUser: false, Text: "original reply"},
				{ID: "u1", IsUser: true, Text: "followup question"},
				{ID: "a2", IsUser: false, Text: "second reply"},
			},
		})
		before := sessionByID(srv, id)
		targetID := "a1"
		if mode == "locked" || mode == "archived" {
			// Even with a valid preceding user message ("u1"), locked/archived must reject!
			targetID = "a2"
		}
		p, _ := json.Marshal(map[string]any{"sessionId": id, "assistantMessageId": targetID})
		res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "probe_" + mode, Method: "chat.regenerate", Params: p})
		if res.OK != nil && *res.OK {
			t.Fatalf("mode=%s expected chat.regenerate rejection, got ok", mode)
		}
		if res.Error == "" {
			t.Fatalf("mode=%s expected non-empty error message", mode)
		}
		after := sessionByID(srv, id)
		if len(after.Messages) != len(before.Messages) {
			t.Fatalf("mode=%s messages truncated: before=%d after=%d", mode, len(before.Messages), len(after.Messages))
		}
		for idx := range before.Messages {
			if after.Messages[idx].Text != before.Messages[idx].Text {
				t.Fatalf("mode=%s msg[%d] text mutated: %q -> %q", mode, idx, before.Messages[idx].Text, after.Messages[idx].Text)
			}
		}
		if after.MessageSeq != before.MessageSeq {
			t.Fatalf("mode=%s MessageSeq mutated: before=%d after=%d", mode, before.MessageSeq, after.MessageSeq)
		}
		if !after.IsRunning {
			t.Fatalf("mode=%s rejected chat.regenerate must not clear IsRunning state", mode)
		}
	}

	// 2. Whitespace-only user prompt with no attachments & non-existent / user target IDs must reject cleanly
	idBlank := "sess_regen_blank_prompt"
	upsertSession(t, srv, proto.ChatSession{
		ID:         idBlank,
		Title:      "Blank Prompt",
		MessageSeq: 7,
		Messages: []proto.ChatMessage{
			{ID: "u_blank", IsUser: true, Text: "   \n\t  "},
			{ID: "a_blank", IsUser: false, Text: "keep intact"},
		},
	})
	for _, target := range []string{"a_blank", "u_blank", "nonexistent_id"} {
		p, _ := json.Marshal(map[string]any{"sessionId": idBlank, "assistantMessageId": target})
		res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "blank_" + target, Method: "chat.regenerate", Params: p})
		if res.OK != nil && *res.OK {
			t.Fatalf("target=%s expected rejection, got ok", target)
		}
		after := sessionByID(srv, idBlank)
		if after.MessageSeq != 7 || len(after.Messages) != 2 || after.Messages[1].Text != "keep intact" {
			t.Fatalf("target=%s mutated state unexpectedly: seq=%d msgs=%+v", target, after.MessageSeq, after.Messages)
		}
	}

	// 3. Locked and archived sessions must also reject chat.editResend without mutating history
	for _, mode := range []string{"locked", "archived"} {
		id := "sess_edit_guard_" + mode
		upsertSession(t, srv, proto.ChatSession{
			ID:         id,
			IsLocked:   mode == "locked",
			IsArchived: mode == "archived",
			MessageSeq: 3,
			Messages: []proto.ChatMessage{
				{ID: "u1", IsUser: true, Text: "orig"},
				{ID: "a1", IsUser: false, Text: "reply"},
			},
		})
		p, _ := json.Marshal(map[string]any{"sessionId": id, "userMessageId": "u1", "newText": "tampered"})
		res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "edit_" + mode, Method: "chat.editResend", Params: p})
		if res.OK != nil && *res.OK {
			t.Fatalf("mode=%s expected chat.editResend rejection", mode)
		}
		after := sessionByID(srv, id)
		if after.MessageSeq != 3 || len(after.Messages) != 2 || after.Messages[0].Text != "orig" {
			t.Fatalf("mode=%s chat.editResend mutated read-only session: %+v", mode, after)
		}
	}
}

func TestChatRegenerateSupportsAttachmentOnlyUserPrompt(t *testing.T) {
	srv, ts := setupTestServer(t)
	defer ts.Close()

	mockLLM := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/event-stream")
		chunk, _ := json.Marshal(map[string]any{
			"choices": []map[string]any{
				{"delta": map[string]any{"content": "described screenshot"}},
			},
		})
		_, _ = fmt.Fprintf(w, "data: %s\n\ndata: [DONE]\n\n", chunk)
		if flusher, ok := w.(http.Flusher); ok {
			flusher.Flush()
		}
	}))
	defer mockLLM.Close()

	providers.SetRuntimeSecrets(map[string]providers.SecretConfig{
		"Custom": {APIKey: "test-key", BaseURL: mockLLM.URL},
	})
	defer providers.SetRuntimeSecrets(nil)
	srv.Store.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.ProviderSubscriptions = []proto.ProviderSubscription{
			{Provider: "Custom", IsEnabled: true, Installed: true, Authenticated: true},
		}
		d.ModelCatalog = []proto.ModelOption{
			{Provider: "Custom", Name: "Mock-Vision", Slug: "mock-vision", DefaultEffort: "MEDIUM", SupportedEfforts: []string{"MEDIUM"}},
		}
		return proto.DeltaPatch{}
	})

	sessID := "sess_regen_att_only"
	upsertSession(t, srv, proto.ChatSession{
		ID:           sessID,
		Title:        "Attachment Only",
		ProviderName: "Custom",
		ModelName:    "Mock-Vision",
		MessageSeq:   2,
		Messages: []proto.ChatMessage{
			{
				ID:     "u_att",
				IsUser: true,
				Text:   "",
				Attachments: []proto.Attachment{
					{ID: "att_1", Kind: "IMAGE", Name: "spec.png"},
				},
			},
			{ID: "a_att", IsUser: false, Text: "old description"},
			{ID: "u_next", IsUser: true, Text: "later turn"},
		},
	})

	p, _ := json.Marshal(map[string]any{"sessionId": sessID, "assistantMessageId": "a_att"})
	res := srv.executeSyncRPC(proto.RpcEnvelope{ID: "regen_att", Method: "chat.regenerate", Params: p})
	if res.OK == nil || !*res.OK || res.Error != "" {
		t.Fatalf("expected attachment-only regenerate to succeed, got ok=%v err=%q", res.OK, res.Error)
	}
	srv.Engine.StopChat(sessID)

	after := sessionByID(srv, sessID)
	if len(after.Messages) != 2 {
		t.Fatalf("expected trailing turns truncated to 2 messages, got %d", len(after.Messages))
	}
	if after.MessageSeq <= 2 {
		t.Fatalf("expected MessageSeq to advance past 2, got %d", after.MessageSeq)
	}
}

func TestReadOnlyQueueActionsAndEmptyEditKeepOriginalConversation(t *testing.T) {
	srv, ts := setupTestServer(t)
	defer ts.Close()
	for _, mode := range []string{"locked", "archived", "editable"} {
		id := "queue_guard_" + mode
		upsertSession(t, srv, proto.ChatSession{
			ID: id, IsLocked: mode == "locked", IsArchived: mode == "archived", IsRunning: true, MessageSeq: 8,
			Messages:      []proto.ChatMessage{{ID: "u", IsUser: true, Text: "question"}, {ID: "a", Text: "answer"}},
			QueuedPrompts: []proto.BotQueuedPrompt{{ID: "q", Text: "next"}},
		})
		params, _ := json.Marshal(map[string]string{"sessionId": id, "promptId": "q", "userMessageId": "u", "newText": "   "})
		if mode == "editable" {
			reply := srv.executeSyncRPC(proto.RpcEnvelope{ID: "empty", Method: "chat.editResend", Params: params})
			if reply.Error == "" {
				t.Fatal("empty edit without attachments accepted")
			}
		} else {
			for method, key := range map[string]string{"chat.queueRemove": "removed", "chat.queuePromoteSteer": "promoted"} {
				reply := srv.executeSyncRPC(proto.RpcEnvelope{ID: method, Method: method, Params: params})
				var result map[string]any
				if json.Unmarshal(reply.Result, &result) != nil || result[key] != false {
					t.Fatalf("%s %s should report false, got %s", mode, method, reply.Result)
				}
			}
		}
		after := sessionByID(srv, id)
		if len(after.QueuedPrompts) != 1 || after.QueuedPrompts[0].ID != "q" || after.MessageSeq != 8 || len(after.Messages) != 2 || !after.IsRunning {
			t.Fatalf("unexpected state after %s: %+v", mode, after)
		}
	}
}
