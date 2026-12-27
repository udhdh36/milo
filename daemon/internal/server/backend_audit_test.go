package server

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func auditRPC(t *testing.T, s *Server, method string, params any) proto.RpcEnvelope {
	t.Helper()
	res := s.executeSyncRPC(proto.RpcEnvelope{ID: "audit", Method: method, Params: mustJSON(params)})
	if res.Error != "" {
		t.Fatal(method, res.Error)
	}
	return res
}

func TestBackendAuditAndroidClearThenPin(t *testing.T) {
	s, _ := setupTestServer(t)
	base := proto.ChatSession{ID: "s", MessageSeq: 10, Messages: []proto.ChatMessage{{ID: "a", Text: "answer"}}}
	upsertSession(t, s, base)
	phone := sessionByID(s, "s")
	// Legacy Android versions counted streamed chunks as durable message versions.
	phone.MessageSeq += 3
	auditRPC(t, s, "chat.clear", map[string]string{"sessionId": "s"})
	before := sessionByID(s, "s")
	if len(before.Messages) != 0 || before.MessageSeq != 11 {
		t.Fatal("clear fixture")
	}
	phone.IsPinned = true
	upsertSession(t, s, phone)
	got := sessionByID(s, "s")
	if !got.IsPinned || got.MessageSeq != before.MessageSeq || len(got.Messages) != 0 {
		t.Errorf("delayed pin restored %d messages, server seq %d -> %d", len(got.Messages), before.MessageSeq, got.MessageSeq)
	}
}

func TestBackendAuditClearProviderSession(t *testing.T) {
	s, _ := setupTestServer(t)
	base := proto.ChatSession{ID: "s", ProviderName: "ChatGPT", ProviderSessionID: "old-provider-session", MessageSeq: 10, Messages: []proto.ChatMessage{{ID: "a", Text: "answer"}}}
	upsertSession(t, s, base)
	stale := sessionByID(s, "s")
	auditRPC(t, s, "chat.clear", map[string]string{"sessionId": "s"})
	if sessionByID(s, "s").ProviderSessionID != "" {
		t.Fatal("clear fixture")
	}
	stale.Title = "renamed"
	upsertSession(t, s, stale)
	got := sessionByID(s, "s")
	if got.ProviderSessionID != "" {
		t.Errorf("seq %d < %d yet stale rename restored providerSessionId=%q with %d visible messages", stale.MessageSeq, got.MessageSeq, got.ProviderSessionID, len(got.Messages))
	}
}

func TestBackendAuditRemoveQueuedPrompt(t *testing.T) {
	s, _ := setupTestServer(t)
	base := proto.ChatSession{ID: "s", ProviderName: "Custom", ModelName: "test-model", Permission: "READ_ONLY", MessageSeq: 5, QueuedPrompts: []proto.BotQueuedPrompt{{ID: "q", Text: "cancel me"}}}
	upsertSession(t, s, base)
	stale := sessionByID(s, "s")
	auditRPC(t, s, "chat.queueRemove", map[string]string{"sessionId": "s", "promptId": "q"})
	if len(sessionByID(s, "s").QueuedPrompts) != 0 {
		t.Fatal("queueRemove fixture")
	}
	stale.IsPinned = true
	upsertSession(t, s, stale)
	got := sessionByID(s, "s")
	if len(got.QueuedPrompts) != 0 {
		t.Errorf("stale pin restored canceled prompt: %+v", got.QueuedPrompts)
	}
}

func TestBackendAuditBotConversationScope(t *testing.T) {
	for _, kind := range []string{"DIRECT", "GROUP"} {
		t.Run(kind, func(t *testing.T) {
			s, _ := setupTestServer(t)
			upsertBotConv(t, s, proto.BotConversation{ID: "c", Kind: kind, RunState: "IDLE", MessageSeq: 4})
			stale := botConvByID(s, "c")
			newer := botConvByID(s, "c")
			bubbles := []proto.BotChatBubble{{ID: "b", Text: "keep me"}}
			if kind == "DIRECT" {
				newer.SideChats = []proto.BotSideChat{{ID: "sc", Title: "side", Messages: bubbles}}
			} else {
				newer.Topics = []proto.BotGroupTopic{{ID: "tp", Title: "topic", Messages: bubbles}}
			}
			upsertBotConv(t, s, newer)
			prev := botConvByID(s, "c")
			if prev.MessageSeq <= stale.MessageSeq {
				t.Fatal("bad fixture")
			}
			stale.IsPinned = true
			upsertBotConv(t, s, stale)
			got := botConvByID(s, "c")
			if len(got.SideChats)+len(got.Topics) != 1 {
				t.Errorf("pin from seq=%d dropped an entire conversation scope including messages at seq=%d", stale.MessageSeq, got.MessageSeq)
			}
		})
	}
}

func TestBackendAuditBotCompletedTurn(t *testing.T) {
	s, _ := setupTestServer(t)
	mock := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/event-stream")
		fmt.Fprint(w, "data: {\"choices\":[{\"delta\":{\"content\":\"audit-reply\"}}]}\n\ndata: [DONE]\n\n")
	}))
	defer mock.Close()
	providers.SetRuntimeSecrets(map[string]providers.SecretConfig{"Custom": {APIKey: "test", BaseURL: mock.URL}})
	defer providers.SetRuntimeSecrets(nil)
	dir := t.TempDir()
	s.Store.UpdateNoEmit(func(d *store.DiskState) {
		d.ProviderSubscriptions = []proto.ProviderSubscription{{Provider: "Custom", IsEnabled: true, Installed: true, Authenticated: true}}
		d.ModelCatalog = []proto.ModelOption{{Provider: "Custom", Name: "test-model", Slug: "test-model"}}
		d.Bots = []proto.BotContact{{ID: "bot", Name: "local", ProviderName: "Custom", Model: "test-model", Permission: "READ_ONLY", WorkspacePath: dir}}
	})
	upsertBotConv(t, s, proto.BotConversation{ID: "c", BotID: "bot", Kind: "DIRECT", RunState: "IDLE", MessageSeq: 4})
	stale := botConvByID(s, "c")
	auditRPC(t, s, "bot.send", map[string]string{"conversationId": "c", "text": "hello", "userBubbleId": "user", "botBubbleId": "bot-msg"})
	deadline := time.Now().Add(6 * time.Second)
	var done proto.BotConversation
	for time.Now().Before(deadline) {
		done = botConvByID(s, "c")
		if done.RunState == "IDLE" && len(done.Messages) == 2 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if len(done.Messages) != 2 || done.Messages[1].Text != "audit-reply" {
		b, _ := json.Marshal(done)
		t.Fatalf("mock turn did not complete: %s", b)
	}
	stale.IsPinned = true
	upsertBotConv(t, s, stale)
	got := botConvByID(s, "c")
	if len(got.Messages) != 2 || got.UnreadCount != done.UnreadCount || done.MessageSeq <= stale.MessageSeq || !got.IsPinned {
		t.Errorf("pin erased completed turn: messages %d -> %d, unread %d -> %d, seq before send=%d after reply=%d", len(done.Messages), len(got.Messages), done.UnreadCount, got.UnreadCount, stale.MessageSeq, done.MessageSeq)
	}
}

func TestBackendAuditBotStopped(t *testing.T) {
	s, _ := setupTestServer(t)
	upsertBotConv(t, s, proto.BotConversation{ID: "c", Kind: "DIRECT", RunState: "RUNNING", MessageSeq: 4, Messages: []proto.BotChatBubble{{ID: "a", Text: "partial", DeliveryStatus: "REPLYING"}}})
	stale := botConvByID(s, "c")
	auditRPC(t, s, "bot.stop", map[string]string{"conversationId": "c"})
	prev := botConvByID(s, "c")
	if prev.RunState != "IDLE" {
		t.Fatal("stop fixture")
	}
	stale.IsPinned = true
	upsertBotConv(t, s, stale)
	got := botConvByID(s, "c")
	if got.RunState != "IDLE" {
		t.Errorf("delayed pin after stop changed runState %s -> %s, messages %d -> %d", prev.RunState, got.RunState, len(prev.Messages), len(got.Messages))
	}
}

func TestBackendAuditProjectMove(t *testing.T) {
	s, _ := setupTestServer(t)
	dir := t.TempDir()
	ctx := context.Background()
	a, _, err := gitops.EnsureProjectRepo(ctx, filepath.Join(dir, "repo-A"), true)
	if err != nil {
		t.Fatal(err)
	}
	b, _, err := gitops.EnsureProjectRepo(ctx, filepath.Join(dir, "repo-B"), true)
	if err != nil {
		t.Fatal(err)
	}
	wt, br, err := gitops.EnsureSessionWorktreeWithStrategy(ctx, a, "repo-A", "s", "REPO_HIDDEN", "feat/", "branch-off", "", false)
	if err != nil {
		t.Fatal(err)
	}
	aid, bid := "a", "b"
	s.Store.UpdateNoEmit(func(d *store.DiskState) {
		d.Projects = []proto.Project{{ID: aid, WorkspacePath: a}, {ID: bid, WorkspacePath: b}}
		d.Sessions = []proto.ChatSession{{ID: "s", ProviderName: "Custom", ModelName: "test-model", Permission: "READ_ONLY", ProjectID: &aid, WorktreePath: wt, WorktreeBranch: br}}
		d.Settings.DefaultWorkspaceIsolation = "WORKTREE"
		d.Settings.WorktreeLocationMode = "REPO_HIDDEN"
		d.Plugins = []proto.PluginItem{{ID: "pl_rag", IsEnabled: true}}
		d.ProviderSubscriptions = []proto.ProviderSubscription{{Provider: "Custom", IsEnabled: true, Installed: true, Authenticated: true}}
		d.ModelCatalog = []proto.ModelOption{{Provider: "Custom", Name: "test-model", Slug: "test-model"}}
	})
	moved := sessionByID(s, "s")
	moved.ProjectID = &bid
	moved.WorktreePath = ""
	moved.WorktreeBranch = ""
	upsertSession(t, s, moved)
	after := sessionByID(s, "s")
	if after.WorktreePath != "" || after.WorktreeBranch != "" || after.ProviderSessionID != "" {
		t.Fatal("move kept previous bindings")
	}
	if after.ProjectID == nil || *after.ProjectID != bid {
		t.Fatal("move failed")
	}
	bodies := make(chan string, 1)
	mock := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		raw, _ := io.ReadAll(r.Body)
		select {
		case bodies <- string(raw):
		default:
		}
		w.Header().Set("Content-Type", "text/event-stream")
		fmt.Fprint(w, "data: {\"choices\":[{\"delta\":{\"content\":\"done\"}}]}\n\ndata: [DONE]\n\n")
	}))
	defer mock.Close()
	providers.SetRuntimeSecrets(map[string]providers.SecretConfig{"Custom": {APIKey: "test", BaseURL: mock.URL}})
	defer providers.SetRuntimeSecrets(nil)
	auditRPC(t, s, "chat.send", map[string]string{"sessionId": "s", "text": "hello"})
	select {
	case body := <-bodies:
		for deadline := time.Now().Add(3 * time.Second); time.Now().Before(deadline) && sessionByID(s, "s").IsRunning; {
			time.Sleep(10 * time.Millisecond)
		}
		if !strings.Contains(body, "# repo-B") {
			t.Errorf("after move to B, request contained README from A=%v, from B=%v, previous worktree retained=%v", strings.Contains(body, "# repo-A"), strings.Contains(body, "# repo-B"), after.WorktreePath == wt)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("mock was not called")
	}
}

func TestBackendAuditRegenerateSummary(t *testing.T) {
	s, _ := setupTestServer(t)
	mock := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/event-stream")
		fmt.Fprint(w, "data: {\"choices\":[{\"delta\":{\"content\":\"test summary\"}}]}\n\ndata: [DONE]\n\n")
	}))
	defer mock.Close()
	providers.SetRuntimeSecrets(map[string]providers.SecretConfig{"Custom": {APIKey: "test", BaseURL: mock.URL}})
	defer providers.SetRuntimeSecrets(nil)
	upsertSession(t, s, proto.ChatSession{ID: "s", MessageSeq: 10, ProviderName: "Custom", ModelName: "test-model", Messages: []proto.ChatMessage{
		{ID: "u1", IsUser: true, Text: "first question"}, {ID: "a1", Text: "first answer"},
		{ID: "u2", IsUser: true, Text: "second question"}, {ID: "a2", Text: "second answer"},
	}})
	auditRPC(t, s, "chat.compact", map[string]string{"sessionId": "s"})
	before := sessionByID(s, "s")
	if len(before.Messages) != 3 || before.Messages[0].IsUser || before.Messages[0].Text == "" {
		t.Fatal("compact fixture")
	}
	result := s.executeSyncRPC(proto.RpcEnvelope{ID: "audit", Method: "chat.regenerate", Params: mustJSON(map[string]string{"sessionId": "s", "assistantMessageId": before.Messages[0].ID})})
	after := sessionByID(s, "s")
	if result.Error == "" || after.MessageSeq != before.MessageSeq || len(after.Messages) != 3 || after.Messages[0].Text != before.Messages[0].Text {
		t.Errorf("regenerate on summary changed count %d -> %d, first text=%q, running=%v, rpc error=%q", len(before.Messages), len(after.Messages), after.Messages[0].Text, after.IsRunning, result.Error)
	}
}

func TestBackendAuditLockedChat(t *testing.T) {
	for _, method := range []string{"chat.clear", "session.delete", "deleteParent"} {
		t.Run(method, func(t *testing.T) {
			s, _ := setupTestServer(t)
			pid := "parent"
			upsertSession(t, s, proto.ChatSession{ID: pid})
			locked := proto.ChatSession{ID: "locked", IsLocked: true, Messages: []proto.ChatMessage{{ID: "a", Text: "keep"}}}
			target, rpc := "locked", method
			if method == "deleteParent" {
				locked.ParentSessionID = &pid
				target = pid
				rpc = "session.delete"
			}
			upsertSession(t, s, locked)
			s.executeSyncRPC(proto.RpcEnvelope{ID: "audit", Method: rpc, Params: mustJSON(map[string]string{"sessionId": target})})
			after := sessionByID(s, "locked")
			if after.ParentSessionID != nil || !after.IsLocked || len(after.Messages) != 1 || after.Messages[0].Text != "keep" {
				t.Errorf("locked chat lost: exists=%v, messages=%d", after.ID != "", len(after.Messages))
			}
		})
	}
}

func TestBackendAuditInvalidPromptLeavesActiveTurnUntouched(t *testing.T) {
	for _, method := range []string{"chat.regenerate", "chat.editResend"} {
		t.Run(method, func(t *testing.T) {
			s, _ := setupTestServer(t)
			aid := "assistant"
			upsertSession(t, s, proto.ChatSession{ID: "s", IsRunning: true, ActiveMessageID: &aid, ProviderSessionID: "bound", MessageSeq: 4, Messages: []proto.ChatMessage{
				{ID: "user", IsUser: true, Text: "  "}, {ID: aid, Text: "partial"},
			}})
			res := s.executeSyncRPC(proto.RpcEnvelope{ID: "retry", Method: method, Params: mustJSON(map[string]string{
				"sessionId": "s", "userMessageId": "user", "assistantMessageId": aid, "newText": " ",
			})})
			after := sessionByID(s, "s")
			if res.Error == "" || !after.IsRunning || after.MessageSeq != 4 || after.ProviderSessionID != "bound" || len(after.Messages) != 2 || after.Messages[1].Text != "partial" {
				t.Fatalf("invalid request changed active turn: %+v", after)
			}
		})
	}
}

func TestBackendAuditLockedSessionRejectsHistoryChanges(t *testing.T) {
	s, _ := setupTestServer(t)
	upsertSession(t, s, proto.ChatSession{ID: "s", IsLocked: true, MessageSeq: 8, Messages: []proto.ChatMessage{
		{ID: "u", IsUser: true, Text: "question"}, {ID: "a", Text: "answer"},
	}})
	for _, method := range []string{"chat.send", "chat.steer", "chat.regenerate", "chat.editResend"} {
		res := s.executeSyncRPC(proto.RpcEnvelope{ID: "locked", Method: method, Params: mustJSON(map[string]string{
			"sessionId": "s", "userMessageId": "u", "assistantMessageId": "a", "text": "noop", "newText": "noop",
		})})
		if res.Error == "" {
			t.Errorf("locked session accepted %s", method)
		}
	}
	locked := sessionByID(s, "s")
	locked.Messages = []proto.ChatMessage{}
	upsertSession(t, s, locked)
	got := sessionByID(s, "s")
	if len(got.Messages) != 2 || got.MessageSeq != 8 || got.IsRunning {
		t.Fatal("locked history changed")
	}
}

func TestBackendAuditWorkspacePathUpdateInvalidatesBinding(t *testing.T) {
	s, _ := setupTestServer(t)
	id := "project"
	s.Store.UpdateNoEmit(func(d *store.DiskState) {
		d.Projects = []proto.Project{{ID: id, WorkspacePath: t.TempDir()}}
		d.Sessions = []proto.ChatSession{{ID: "s", ProjectID: &id, MessageSeq: 3, ProviderSessionID: "old", WorktreePath: "old", WorktreeBranch: "old", DiffAdded: 1}}
	})
	old := sessionByID(s, "s")
	auditRPC(t, s, "project.update", proto.Project{ID: id, WorkspacePath: t.TempDir()})
	old.IsPinned = true
	upsertSession(t, s, old)
	got := sessionByID(s, "s")
	if got.WorktreePath != "" || got.WorktreeBranch != "" || got.ProviderSessionID != "" || got.DiffAdded != 0 || got.MessageSeq <= old.MessageSeq {
		t.Fatalf("stale workspace %+v", got)
	}
}

func TestBackendAuditPinCannotReplaceHistoryAtMatchingVersion(t *testing.T) {
	s, _ := setupTestServer(t)
	upsertSession(t, s, proto.ChatSession{ID: "s", MessageSeq: 6, Messages: []proto.ChatMessage{{ID: "a", Text: "original"}}})
	old := sessionByID(s, "s")
	auditRPC(t, s, "chat.clear", map[string]string{"sessionId": "s"})
	old.MessageSeq++
	old.IsPinned = true
	upsertSession(t, s, old)
	if got := sessionByID(s, "s"); len(got.Messages) != 0 || !got.IsPinned || got.MessageSeq != 7 {
		t.Fatalf("legacy metadata restored a message: %+v", got)
	}
}

func TestBackendAuditLockedChildSurvivesProjectDeletion(t *testing.T) {
	s, _ := setupTestServer(t)
	pid, parent := "project", "parent"
	s.Store.UpdateNoEmit(func(d *store.DiskState) {
		d.Projects = []proto.Project{{ID: pid}}
		d.Sessions = []proto.ChatSession{
			{ID: parent, ProjectID: &pid},
			{ID: "locked", ProjectID: &pid, ParentSessionID: &parent, IsLocked: true, ProviderSessionID: "old", Messages: []proto.ChatMessage{{ID: "answer", Text: "keep"}}},
		}
		d.ScheduledTasks = []proto.ScheduledTask{{ID: "timer", SessionID: "locked", IsEnabled: true}}
	})
	auditRPC(t, s, "project.delete", map[string]any{"projectId": pid, "deleteInnerSessions": true})
	got := sessionByID(s, "locked")
	if got.ParentSessionID != nil || got.ProjectID != nil || !got.IsLocked || got.ProviderSessionID != "" || len(got.Messages) != 1 || !s.Store.Snapshot().ScheduledTasks[0].IsEnabled {
		t.Fatalf("locked child or task lost: %+v", got)
	}
}
