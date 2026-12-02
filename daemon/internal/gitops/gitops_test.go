package gitops

import (
	"context"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"milo.nexusai/daemon/internal/proto"
)

func TestGitWorktreeCheckpointAndDualDiffs(t *testing.T) {
	ctx := context.Background()
	tmp := t.TempDir()
	repo := filepath.Join(tmp, "sample-repo")

	resolved, branch, err := EnsureProjectRepo(ctx, repo, true)
	if err != nil {
		t.Fatalf("EnsureProjectRepo failed: %v", err)
	}
	if branch == "" || !IsGitRepo(resolved) {
		t.Fatalf("expected initialized git repo, got branch=%q", branch)
	}

	wt, wtBranch, err := EnsureSessionWorktree(ctx, resolved, "sample", "sess-wt-1", "REPO_HIDDEN", "feat/", false)
	if err != nil {
		t.Fatalf("EnsureSessionWorktree failed: %v", err)
	}
	if !strings.Contains(wtBranch, "feat/") || !IsGitRepo(wt) {
		t.Fatalf("unexpected worktree: %s (%s)", wt, wtBranch)
	}

	// Stage one user file in real index before capturing turn checkpoint
	stagedPath := filepath.Join(wt, "user_staged.txt")
	if err := os.WriteFile(stagedPath, []byte("staged-line\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	cmdAdd := exec.Command("git", "add", "user_staged.txt")
	cmdAdd.Dir = wt
	if out, err := cmdAdd.CombinedOutput(); err != nil {
		t.Fatalf("git add failed: %v %s", err, out)
	}

	preTree, err := CaptureTurnCheckpoint(ctx, wt, "sess-wt-1")
	if err != nil || preTree == "" {
		t.Fatalf("CaptureTurnCheckpoint failed: %v", err)
	}

	// Modify working file after checkpoint without touching user's staged index
	readme := filepath.Join(wt, "README.md")
	if err := os.WriteFile(readme, []byte("# updated\nline 2\nline 3\n"), 0o644); err != nil {
		t.Fatal(err)
	}

	// Verify README.md is NOT accidentally staged in real index!
	cmdStatus := exec.Command("git", "diff", "--cached", "--name-only")
	cmdStatus.Dir = wt
	stagedOut, _ := cmdStatus.Output()
	if strings.Contains(string(stagedOut), "README.md") {
		t.Fatalf("CaptureTurnCheckpoint polluted real index with README.md: %s", stagedOut)
	}

	files, addN, delN := ComputeDualDiffs(ctx, wt, preTree)
	if len(files) == 0 || addN == 0 {
		t.Fatalf("expected non-empty diffs, got files=%d add=%d del=%d", len(files), addN, delN)
	}
	foundLastTurn := false
	for _, f := range files {
		if f.Path == "README.md" && f.TurnScope == "last_turn" {
			foundLastTurn = true
		}
	}
	if !foundLastTurn {
		t.Fatalf("expected README.md last_turn diff in %+v", files)
	}
}

func TestParseUnifiedDiff(t *testing.T) {
	sample := `diff --git a/foo.go b/foo.go
index 111..222 100644
--- a/foo.go
+++ b/foo.go
@@ -1,3 +1,4 @@
 package main
-var old = 1
+var next = 2
+var extra = 3
`
	files, addN, delN := ParseUnifiedDiff(sample, "last_turn")
	if len(files) != 1 || addN != 2 || delN != 1 || files[0].Path != "foo.go" {
		t.Fatalf("unexpected diff parse: files=%+v add=%d del=%d", files, addN, delN)
	}
}

func TestPruneCheckpoints(t *testing.T) {
	ctx := context.Background()
	repo := filepath.Join(t.TempDir(), "prune-repo")
	resolved, _, err := EnsureProjectRepo(ctx, repo, true)
	if err != nil {
		t.Fatalf("EnsureProjectRepo failed: %v", err)
	}
	treeHash, err := runGit(ctx, resolved, nil, "rev-parse", "HEAD^{tree}")
	if err != nil || treeHash == "" {
		t.Fatalf("failed getting HEAD tree: %v", err)
	}
	for i := 1; i <= 70; i++ {
		ref := fmt.Sprintf("refs/milo/checkpoints/s-%03d/last", i)
		if _, err := runGit(ctx, resolved, nil, "update-ref", ref, treeHash); err != nil {
			t.Fatalf("update-ref failed: %v", err)
		}
	}
	pruned, err := PruneCheckpoints(ctx, resolved, 64)
	if err != nil {
		t.Fatalf("PruneCheckpoints failed: %v", err)
	}
	if pruned != 6 {
		t.Fatalf("expected pruned=6, got %d", pruned)
	}
}

func TestEnsureDirectoryExists(t *testing.T) {
	base := t.TempDir()
	target := filepath.Join(base, "Workspace")
	got := EnsureDirectoryExists(target)
	if got != target {
		t.Fatalf("expected %q, got %q", target, got)
	}
	if st, err := os.Stat(got); err != nil || !st.IsDir() {
		t.Fatalf("expected created directory at %q, err=%v", got, err)
	}
}

func TestCapDiffFilesBoundsCountAndTotalBytes(t *testing.T) {
	var huge []proto.ProjectDiffFile
	chunk := strings.Repeat("x", 4096)
	for i := 0; i < 600; i++ {
		scope := "last_turn"
		if i%2 == 1 {
			scope = "branch"
		}
		huge = append(huge, proto.ProjectDiffFile{
			UID:       fmt.Sprintf("df_%d", i),
			Path:      fmt.Sprintf("dir/file_%d.txt", i),
			Status:    "added",
			Additions: 10,
			TurnScope: scope,
			Hunk:      chunk,
		})
	}
	capped, trimmed := CapDiffFiles(huge)
	if !trimmed {
		t.Fatal("expected huge diffFiles slice to be trimmed")
	}
	if len(capped) > MaxTotalDiffFiles {
		t.Fatalf("expected <= %d files, got %d", MaxTotalDiffFiles, len(capped))
	}
	totalBytes := 0
	for _, f := range capped {
		totalBytes += len(f.Hunk)
	}
	if totalBytes > MaxTotalDiffBytes+4096 {
		t.Fatalf("expected total hunk bytes bounded near %d, got %d", MaxTotalDiffBytes, totalBytes)
	}
}

func BenchmarkParseUnifiedDiff(b *testing.B) {
	chunk := `diff --git a/src/engine.go b/src/engine.go
index 111..222 100644
--- a/src/engine.go
+++ b/src/engine.go
@@ -10,5 +10,7 @@
 context line
-old line 1
-old line 2
+new line 1
+new line 2
+new line 3
+new line 4
`
	raw := strings.Repeat(chunk, 32)
	b.SetBytes(int64(len(raw)))
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		_, _, _ = ParseUnifiedDiff(raw, "branch")
	}
}
