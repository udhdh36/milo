package gitops

import (
	"context"
	"os"
	"path/filepath"
	"testing"
)

func TestBackendAuditWorktreeSameNameDifferentRepositories(t *testing.T) {
	root := t.TempDir()
	t.Setenv("HOME", root)
	ctx := context.Background()
	checkout := func(parent string) (string, string) {
		repo, _, err := EnsureProjectRepo(ctx, filepath.Join(root, parent, "sample"), true)
		if err != nil {
			t.Fatal(err)
		}
		wt, _, err := EnsureSessionWorktreeWithStrategy(ctx, repo, "sample", "s", "CENTRAL_CACHE", "feat/", "branch-off", "", false)
		if err != nil {
			t.Fatal(err)
		}
		if !IsProjectWorktree(repo, wt) {
			t.Fatalf("invalid worktree %s for %s", wt, repo)
		}
		return repo, wt
	}
	a, wa := checkout("a")
	note := filepath.Join(wa, "uncommitted.txt")
	if err := os.WriteFile(note, []byte("keep me"), 0600); err != nil {
		t.Fatal(err)
	}
	b, wb := checkout("b")
	_, again := checkout("b")
	if wa == wb || wb != again || IsProjectWorktree(a, wb) || IsProjectWorktree(b, wa) || IsProjectWorktree(a, a) {
		t.Fatalf("incorrect reuse: %s, %s, %s", wa, wb, again)
	}
	if _, err := MergeWorktreeBranch(ctx, b, wa, "feat/s"); err == nil {
		t.Fatal("cross-project merge accepted")
	}
	if raw, err := os.ReadFile(note); err != nil || string(raw) != "keep me" {
		t.Fatal("original work was lost")
	}
}
