package store

import (
	"context"
	"os"
	"path/filepath"
	"testing"

	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
)

func TestBackendAuditOfflineBotEdit(t *testing.T) {
	dir := t.TempDir()
	s, err := New(dir, 0, "")
	if err != nil {
		t.Fatal(err)
	}
	bot := proto.BotContact{ID: "local", SoulPrompt: "old persona", MemoryMarkdown: "- old note"}
	s.UpdateNoEmit(func(d *DiskState) { d.Bots = []proto.BotContact{bot} })
	s.SyncBotFiles(bot)
	s.Close()
	for _, name := range []string{"SOUL.md", "MEMORY.md"} {
		if err := os.WriteFile(filepath.Join(dir, "bots", bot.ID, name), []byte("- edited offline"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	s, err = New(dir, 0, "")
	if err != nil {
		t.Fatal(err)
	}
	defer s.Close()
	got, changed := s.SyncBotFilesFromDisk(bot.ID)
	if changed || got.SoulPrompt != "- edited offline" || got.MemoryMarkdown != "- edited offline" || len(got.Memories) != 1 || got.Memories[0] != "edited offline" {
		t.Fatalf("edited files must be loaded on startup: %+v", got)
	}
	for _, name := range []string{"SOUL.md", "MEMORY.md"} {
		b, err := os.ReadFile(filepath.Join(dir, "bots", bot.ID, name))
		if err != nil {
			t.Fatal(err)
		}
		if string(b) != "- edited offline" {
			t.Errorf("%s offline change overwritten by %q, loaded bot=%q/%q", name, b, got.SoulPrompt, got.MemoryMarkdown)
		}
	}
}

func TestBackendAuditBotFilesConflictAndInvalidFile(t *testing.T) {
	dir := t.TempDir()
	s, err := New(dir, 0, "")
	if err != nil {
		t.Fatal(err)
	}
	bot := proto.BotContact{ID: "conflict", SoulPrompt: "baseline", MemoryMarkdown: "- original"}
	s.SyncBotFiles(bot)
	bot.SoulPrompt = "snapshot change"
	s.UpdateNoEmit(func(d *DiskState) { d.Bots = []proto.BotContact{bot} })
	s.Close()
	botDir := filepath.Join(dir, "bots", bot.ID)
	soul, mem := filepath.Join(botDir, "SOUL.md"), filepath.Join(botDir, "MEMORY.md")
	if err = os.WriteFile(soul, []byte("offline change"), 0600); err != nil {
		t.Fatal(err)
	}
	if err = os.WriteFile(mem, make([]byte, 128*1024+1), 0600); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 2; i++ {
		s, err = New(dir, 0, "")
		if err != nil {
			t.Fatal(err)
		}
		got := s.Snapshot().Bots[0]
		s.Close()
		if got.SoulPrompt != "offline change" || got.MemoryMarkdown != "- original" {
			t.Fatalf("unexpected snapshot %+v", got)
		}
		if st, err := os.Stat(mem); err != nil || st.Size() != 128*1024+1 {
			t.Fatal("invalid file overwritten")
		}
		backups, err := filepath.Glob(soul + ".conflict-*")
		if err != nil || len(backups) != 1 {
			t.Fatalf("expected a single conflict backup: %v", backups)
		}
		if raw, err := os.ReadFile(backups[0]); err != nil || string(raw) != "snapshot change" {
			t.Fatal("conflicting snapshot lost")
		}
	}
}

func TestBackendAuditRestartInvalidatesInterruptedCopies(t *testing.T) {
	s := &Store{}
	loaded := s.hydrateLoadedDiskState(DiskState{
		Rev: 8, Sessions: []proto.ChatSession{{ID: "chat", MessageSeq: 4, IsRunning: true}},
		BotConversations: []proto.BotConversation{{ID: "bot", RunState: "RUNNING", MessageSeq: 6, Messages: []proto.BotChatBubble{{ID: "b", DeliveryStatus: "REPLYING"}}}},
	})
	if loaded.Sessions[0].MessageSeq <= 4 || loaded.BotConversations[0].MessageSeq <= 6 || loaded.BotConversations[0].Messages[0].DeliveryStatus != "INTERRUPTED" {
		t.Fatal("restart left pre-interruption versions current")
	}
}

func TestBackendAuditLegacyMovedSessionOnRestart(t *testing.T) {
	ctx := context.Background()
	dir := t.TempDir()
	a, _, err := gitops.EnsureProjectRepo(ctx, filepath.Join(dir, "a"), true)
	if err != nil {
		t.Fatal(err)
	}
	b, _, err := gitops.EnsureProjectRepo(ctx, filepath.Join(dir, "b"), true)
	if err != nil {
		t.Fatal(err)
	}
	wa, br, err := gitops.EnsureSessionWorktreeWithStrategy(ctx, a, "a", "old", "REPO_HIDDEN", "feat/", "branch-off", "", false)
	if err != nil {
		t.Fatal(err)
	}
	aid, bid := "a", "b"
	loaded := (&Store{}).hydrateLoadedDiskState(DiskState{
		Rev: 10, Projects: []proto.Project{{ID: aid, WorkspacePath: a}, {ID: bid, WorkspacePath: b}},
		Sessions: []proto.ChatSession{
			{ID: "moved", ProjectID: &bid, WorktreePath: wa, WorktreeBranch: br, ProviderSessionID: "old", DiffAdded: 5},
			{ID: "same", ProjectID: &aid, WorktreePath: wa, WorktreeBranch: br, ProviderSessionID: "valid"},
		},
	})
	if got := loaded.Sessions[0]; got.WorktreePath != "" || got.ProviderSessionID != "" || got.DiffAdded != 0 || got.MessageSeq == 0 {
		t.Fatal("legacy binding survived restart")
	}
	if got := loaded.Sessions[1]; got.WorktreePath != wa || got.ProviderSessionID != "valid" {
		t.Fatal("valid binding lost")
	}
	if _, err := os.Stat(wa); err != nil {
		t.Fatal("old checkout removed")
	}
}
