package orchestrator

import (
	"context"
	"encoding/binary"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func TestExecuteSilentRoutineNoDoubleUnlockWithMultipleOrZeroRoutines(t *testing.T) {
	mockLLM := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/event-stream")
		_, _ = w.Write([]byte("data: {\"id\":\"chatcmpl-rt\",\"choices\":[{\"delta\":{\"content\":\"HEARTBEAT_OK\"}}]}\n\ndata: [DONE]\n\n"))
	}))
	defer mockLLM.Close()

	dir := t.TempDir()
	st, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	enabledTrue := true
	providers.SetRuntimeSecrets(map[string]providers.SecretConfig{
		"Custom": {
			APIKey:  "sk-test-routine",
			BaseURL: mockLLM.URL,
			Enabled: &enabledTrue,
		},
	})
	bot := proto.BotContact{
		ID:           "bot_routine_fix",
		Name:         "Routine Fix Bot",
		Handle:       "@routinefix",
		ProviderName: "Custom",
		Model:        "routine-mock-model",
		Permission:   "READ_ONLY",
	}
	conv := proto.BotConversation{ID: "bconv_rt", BotID: bot.ID}
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.ProviderSubscriptions = []proto.ProviderSubscription{
			{Provider: "Custom", IsEnabled: true, Installed: true, Authenticated: true},
		}
		d.ModelCatalog = []proto.ModelOption{
			{Provider: "Custom", Name: "routine-mock-model", Slug: "routine-mock-model", DefaultEffort: "LOW"},
		}
		d.Bots = []proto.BotContact{bot}
		d.BotConversations = []proto.BotConversation{conv}
		return proto.DeltaPatch{}
	})
	defer func() {
		eng.Stop()
		providers.SetRuntimeSecrets(nil)
	}()

	r1 := BotRoutine{
		ID:                  "rt_1",
		BotID:               bot.ID,
		Title:               "First Routine",
		Prompt:              "summarize status",
		Schedule:            "0 * * * *",
		NotifyOnlyIfChanged: true,
		Enabled:             true,
	}
	r2 := BotRoutine{
		ID:                  "rt_2",
		BotID:               bot.ID,
		Title:               "Second Routine",
		Prompt:              "check alerts",
		Schedule:            "0 */2 * * *",
		NotifyOnlyIfChanged: false,
		Enabled:             true,
	}
	eng.routineMu.Lock()
	if err := eng.saveBotRoutinesLocked(bot.ID, []BotRoutine{r1, r2}); err != nil {
		eng.routineMu.Unlock()
		t.Fatalf("saveBotRoutinesLocked: %v", err)
	}
	eng.routineMu.Unlock()

	// Matching index 0 when len(list) == 2 previously unlocked inside the loop and double-unlocked after!
	eng.executeSilentRoutine(context.Background(), bot, conv, r1)
	// Non-matching routine ID (or empty list) must also unlock cleanly once without deadlock.
	eng.executeSilentRoutine(context.Background(), bot, conv, BotRoutine{ID: "rt_missing", BotID: bot.ID, Title: "Missing", Prompt: "noop"})

	// Verify routineMu is unlocked and state was saved via the non-error path.
	eng.routineMu.Lock()
	saved := eng.loadBotRoutinesLocked(bot.ID)
	eng.routineMu.Unlock()
	if len(saved) != 2 {
		t.Fatalf("expected 2 routines preserved, got %d", len(saved))
	}
	if saved[0].LastDigestHash == "" || saved[0].LastStatus == "" {
		t.Fatalf("expected first routine execution metadata persisted, got %+v", saved[0])
	}
}

func TestNormalizeBotPermissionUnknownFailsClosedToReadOnly(t *testing.T) {
	if got := normalizeBotPermission(""); got != "" {
		t.Fatalf("empty permission must stay empty for default resolution, got %q", got)
	}
	for _, unknown := range []string{"SUPER_ADMIN", "invalid_mode", "root"} {
		if got := normalizeBotPermission(unknown); got != "READ_ONLY" {
			t.Fatalf("unknown permission %q must fail closed to READ_ONLY, got %q", unknown, got)
		}
		if rank := permissionRank(unknown); rank != 0 {
			t.Fatalf("unknown permission %q must have rank 0, got %d", unknown, rank)
		}
	}
}

func TestExternalMCPServersGatedByPermission(t *testing.T) {
	dir := t.TempDir()
	mcpCfg := `{"mcpServers":{"demo":{"command":"echo","args":["hi"],"env":{"SECRET_TOKEN":"top-secret-123"}}}}`
	if err := os.WriteFile(filepath.Join(dir, "mcp_servers.json"), []byte(mcpCfg), 0o600); err != nil {
		t.Fatal(err)
	}
	st, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatal(err)
	}
	eng := New(st)
	defer eng.Stop()

	plugins := []proto.PluginItem{{ID: "pl_mcp", IsEnabled: true}}
	if got := eng.externalMCPServersForPerm(plugins, "READ_ONLY", true); len(got) != 0 {
		t.Fatalf("READ_ONLY must not attach external MCP servers, got %d", len(got))
	}
	if got := eng.externalMCPServersForPerm(plugins, "AUTO_EDIT", true); len(got) != 0 {
		t.Fatalf("AUTO_EDIT must not attach external MCP servers (command execution ban), got %d", len(got))
	}
	if got := eng.externalMCPServersForPerm(plugins, "APPROVAL", false); len(got) != 0 {
		t.Fatalf("unattended APPROVAL turn must not attach external MCP servers, got %d", len(got))
	}
	if got := eng.externalMCPServersForPerm(plugins, "APPROVAL", true); len(got) != 1 {
		t.Fatalf("interactive APPROVAL turn should attach external MCP servers, got %d", len(got))
	}
	if got := eng.externalMCPServersForPerm(plugins, "FULL_ACCESS", false); len(got) != 1 {
		t.Fatalf("FULL_ACCESS should attach external MCP servers, got %d", len(got))
	}
}

func TestClampWorkdirWithinConfiguredRootAndBotToolContext(t *testing.T) {
	base := t.TempDir()
	wsRoot := filepath.Join(base, "bot_ws")
	subDir := filepath.Join(wsRoot, "subdir")
	outsideDir := filepath.Join(base, "outside_secret")
	if err := os.MkdirAll(subDir, 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.MkdirAll(outsideDir, 0o755); err != nil {
		t.Fatal(err)
	}
	symlinkEscape := filepath.Join(wsRoot, "escape_link")
	if err := os.Symlink(outsideDir, symlinkEscape); err == nil {
		if clamped := clampWorkdirWithinConfiguredRoot(symlinkEscape, wsRoot); clamped != wsRoot {
			t.Fatalf("symlink escape must clamp back to wsRoot %q, got %q", wsRoot, clamped)
		}
	}
	if clamped := clampWorkdirWithinConfiguredRoot(outsideDir, wsRoot); clamped != wsRoot {
		t.Fatalf("outside workdirOverride must clamp to wsRoot %q, got %q", wsRoot, clamped)
	}
	if clamped := clampWorkdirWithinConfiguredRoot(subDir, wsRoot); clamped != subDir {
		t.Fatalf("valid subdirectory %q should be allowed, got %q", subDir, clamped)
	}
}

func TestCreatePrivateXauthorityFileFormatAndPermissions(t *testing.T) {
	p, err := createPrivateXauthorityFile(99)
	if err != nil {
		t.Fatalf("createPrivateXauthorityFile: %v", err)
	}
	defer os.Remove(p)

	info, err := os.Lstat(p)
	if err != nil {
		t.Fatalf("Lstat: %v", err)
	}
	if info.Mode().Perm() != 0o600 {
		t.Fatalf("expected 0600 Xauthority file permissions, got %o", info.Mode().Perm())
	}
	raw, err := os.ReadFile(p)
	if err != nil {
		t.Fatal(err)
	}
	if len(raw) < 2+2+2+2+2+18+2+16 {
		t.Fatalf("Xauthority record unexpectedly short: %d bytes", len(raw))
	}
	if fam := binary.BigEndian.Uint16(raw[0:2]); fam != 0xFFFF {
		t.Fatalf("expected FamilyWild 0xFFFF, got 0x%X", fam)
	}
}

func TestConcurrentChatApprovalsSerializeAndStopChatSettlesPending(t *testing.T) {
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	eng := New(st)
	defer eng.Stop()

	sid := "sess_appr_gate"
	aid := "msg_asst_1"
	st.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{
			ID:         sid,
			Title:      "Approval Gate Test",
			Permission: "APPROVAL",
			IsRunning:  true,
			MessageSeq: 1,
			Messages: []proto.ChatMessage{
				{ID: "msg_u1", IsUser: true, Text: "run two tools"},
				{ID: aid, IsUser: false, Text: ""},
			},
		}
		d.Sessions = append(d.Sessions, sess)
		return proto.DeltaPatch{Session: &sess}
	})

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	eng.mu.Lock()
	eng.sessionCancels[sid] = cancel
	eng.mu.Unlock()

	var wg sync.WaitGroup
	resCh := make(chan bool, 2)
	for i := 0; i < 2; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			ok := eng.requestChatApproval(ctx, sid, aid, providers.PermissionRequest{
				ToolName: "bash",
				Title:    "Run command",
				Detail:   "echo hi",
			})
			resCh <- ok
		}(i)
	}

	// Wait for the first approval card to become PENDING; verify only ONE waiter exists due to gate serialization.
	var firstCardID string
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		st.Read(func(d *store.DiskState) {
			for _, s := range d.Sessions {
				if s.ID == sid && len(s.Messages) > 1 && s.Messages[1].ApprovalCard != nil {
					if s.Messages[1].ApprovalCard.Decision == "PENDING" {
						firstCardID = s.Messages[1].ApprovalCard.ID
					}
				}
			}
		})
		if firstCardID != "" {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if firstCardID == "" {
		t.Fatalf("timed out waiting for first PENDING chat approval card")
	}
	eng.mu.Lock()
	waiterCount := len(eng.approvalWaiters)
	eng.mu.Unlock()
	if waiterCount != 1 {
		t.Fatalf("expected concurrent chat approvals to serialize (1 active waiter), got %d", waiterCount)
	}

	// Approve the first card; the second queued request must then surface its own distinct PENDING card.
	if !eng.ResolveChatApproval(firstCardID, true) {
		t.Fatalf("expected ResolveChatApproval(%s) to succeed", firstCardID)
	}

	var secondCardID string
	deadline = time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		st.Read(func(d *store.DiskState) {
			for _, s := range d.Sessions {
				if s.ID == sid && len(s.Messages) > 1 && s.Messages[1].ApprovalCard != nil {
					c := s.Messages[1].ApprovalCard
					if c.Decision == "PENDING" && c.ID != firstCardID {
						secondCardID = c.ID
					}
				}
			}
		})
		if secondCardID != "" {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	if secondCardID == "" {
		t.Fatalf("timed out waiting for serialized second PENDING chat approval card")
	}

	// Now call StopChat while the second card is PENDING; StopChat must settle it to REJECTED immediately.
	eng.StopChat(sid)
	wg.Wait()
	close(resCh)

	var seqAfter int
	var finalDecision string
	st.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ID == sid && len(s.Messages) > 1 && s.Messages[1].ApprovalCard != nil {
				seqAfter = s.MessageSeq
				finalDecision = s.Messages[1].ApprovalCard.Decision
			}
		}
	})
	if finalDecision != "REJECTED" {
		t.Fatalf("expected StopChat to settle pending ApprovalCard to REJECTED, got %q", finalDecision)
	}
	if seqAfter <= 1 {
		t.Fatalf("expected MessageSeq to advance cleanly, got %d", seqAfter)
	}
}
