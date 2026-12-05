package gitops

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestPureGoGitHelpersAndFastPaths(t *testing.T) {
	ctx := context.Background()
	nonRepo := t.TempDir()
	if IsGitRepo(nonRepo) {
		t.Fatalf("expected non-git temp dir not to be detected as repo")
	}

	repo := filepath.Join(t.TempDir(), "pure-go-repo")
	resolved, br, err := EnsureProjectRepo(ctx, repo, true)
	if err != nil {
		t.Fatalf("EnsureProjectRepo failed: %v", err)
	}
	if br != "main" || !IsGitRepo(resolved) {
		t.Fatalf("expected initialized main repo, got branch=%q isRepo=%v", br, IsGitRepo(resolved))
	}
	// Subdirectory must be detected as inside work tree; .git dir itself must NOT.
	sub := filepath.Join(resolved, "a", "b")
	if err := os.MkdirAll(sub, 0o755); err != nil {
		t.Fatal(err)
	}
	if !IsGitRepo(sub) {
		t.Fatalf("expected subdirectory inside git repo to return IsGitRepo=true")
	}
	if IsGitRepo(filepath.Join(resolved, ".git")) {
		t.Fatalf("expected .git metadata directory itself to return IsGitRepo=false")
	}

	gotBr, detached, bErr := CurrentBranchStrict(sub)
	if bErr != nil || detached || gotBr != "main" {
		t.Fatalf("CurrentBranchStrict(sub) = (%q, %v, %v), want (main, false, nil)", gotBr, detached, bErr)
	}

	// Clean working tree fast-paths for CaptureTurnCheckpointWithMode & ComputeDualDiffs.
	headTree, err := runGit(ctx, resolved, nil, "rev-parse", "HEAD^{tree}")
	if err != nil || headTree == "" {
		t.Fatalf("rev-parse HEAD^{tree} failed: %v", err)
	}
	cpTree, err := CaptureTurnCheckpointWithMode(ctx, resolved, "clean-sess", false)
	if err != nil || cpTree != headTree {
		t.Fatalf("clean checkpoint got (%q, %v), want %q", cpTree, err, headTree)
	}
	if files, addN, delN := ComputeDualDiffs(ctx, resolved, cpTree); len(files) != 0 || addN != 0 || delN != 0 {
		t.Fatalf("expected clean ComputeDualDiffs empty, got files=%d add=%d del=%d", len(files), addN, delN)
	}
	if base := resolveBaseRef(ctx, resolved); base != "HEAD" {
		t.Fatalf("expected resolveBaseRef=HEAD on main, got %q", base)
	}

	// Create a linked worktree, add an unreachable remote, and confirm reusing existing
	// worktree with autoPull=true fast-paths in pure Go without running `git fetch`.
	wt, wtBranch, err := EnsureSessionWorktreeWithStrategy(ctx, resolved, "pure", "wt-fast-1", "REPO_HIDDEN", "feat/", "branch-off", "", false)
	if err != nil {
		t.Fatalf("EnsureSessionWorktreeWithStrategy create failed: %v", err)
	}
	if !IsGitRepo(wt) || CurrentBranch(wt) != wtBranch {
		t.Fatalf("worktree pure-Go check mismatch: isRepo=%v branch=%q want=%q", IsGitRepo(wt), CurrentBranch(wt), wtBranch)
	}
	// Configure an unreachable remote URL that would stall if `git fetch` were invoked on reuse.
	if _, err := runGit(ctx, resolved, nil, "remote", "add", "origin", "http://10.255.255.1:1/unreachable.git"); err != nil {
		t.Fatalf("git remote add failed: %v", err)
	}
	t0 := time.Now()
	wt2, wtBranch2, err := EnsureSessionWorktreeWithStrategy(ctx, resolved, "pure", "wt-fast-1", "REPO_HIDDEN", "feat/", "branch-off", "", true)
	elapsed := time.Since(t0)
	if err != nil || wt2 != wt || wtBranch2 != wtBranch {
		t.Fatalf("worktree reuse mismatch: (%q,%q,%v) vs (%q,%q)", wt2, wtBranch2, err, wt, wtBranch)
	}
	if elapsed > 2*time.Second {
		t.Fatalf("existing worktree reuse stalled for %v (should skip git fetch)", elapsed)
	}

	// Commit on feature worktree + pack refs -> pure-Go resolveBaseRef must detect "main".
	if err := os.WriteFile(filepath.Join(wt, "feature.txt"), []byte("hello\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := runGit(ctx, wt, nil, "add", "feature.txt"); err != nil {
		t.Fatal(err)
	}
	if _, err := runGit(ctx, wt, []string{
		"GIT_AUTHOR_NAME=Milo", "GIT_AUTHOR_EMAIL=milo@local",
		"GIT_COMMITTER_NAME=Milo", "GIT_COMMITTER_EMAIL=milo@local",
	}, "commit", "-m", "feat: add file"); err != nil {
		t.Fatal(err)
	}
	if _, err := runGit(ctx, resolved, nil, "pack-refs", "--all"); err != nil {
		t.Fatal(err)
	}
	if base := resolveBaseRef(ctx, wt); base != "main" {
		t.Fatalf("expected resolveBaseRef=main on feature worktree with packed-refs, got %q", base)
	}

	// Detached HEAD pure-Go check.
	headSHA, err := runGit(ctx, wt, nil, "rev-parse", "HEAD")
	if err != nil {
		t.Fatal(err)
	}
	cmd := exec.Command("git", "checkout", "--detach", headSHA)
	cmd.Dir = wt
	if out, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("detach failed: %v %s", err, out)
	}
	db, isDet, dErr := CurrentBranchStrict(wt)
	if dErr != nil || !isDet || db != "" {
		t.Fatalf("detached CurrentBranchStrict = (%q, %v, %v), want ('', true, nil)", db, isDet, dErr)
	}
	if got := CurrentBranch(wt); !strings.HasPrefix(got, "detached@"+headSHA[:7]) {
		t.Fatalf("detached CurrentBranch = %q, want prefix detached@%s", got, headSHA[:7])
	}
}

func BenchmarkIsGitRepoPureGo(b *testing.B) {
	repo := filepath.Join(b.TempDir(), "bench-repo")
	resolved, _, err := EnsureProjectRepo(context.Background(), repo, true)
	if err != nil {
		b.Fatal(err)
	}
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		if !IsGitRepo(resolved) {
			b.Fatal("expected git repo")
		}
	}
}

func BenchmarkCurrentBranchPureGo(b *testing.B) {
	repo := filepath.Join(b.TempDir(), "bench-repo")
	resolved, _, err := EnsureProjectRepo(context.Background(), repo, true)
	if err != nil {
		b.Fatal(err)
	}
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		if CurrentBranch(resolved) == "" {
			b.Fatal("expected branch")
		}
	}
}
