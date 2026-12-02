package gitops

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
)

func runGitTestCmd(t *testing.T, dir string, args ...string) {
	t.Helper()
	cmd := exec.Command("git", args...)
	cmd.Dir = dir
	cmd.Env = append(os.Environ(),
		"GIT_AUTHOR_NAME=MiloTest",
		"GIT_AUTHOR_EMAIL=test@milo.local",
		"GIT_COMMITTER_NAME=MiloTest",
		"GIT_COMMITTER_EMAIL=test@milo.local",
	)
	out, err := cmd.CombinedOutput()
	if err != nil {
		t.Fatalf("git %v failed: %v\n%s", args, err, string(out))
	}
}

func TestPorcelainFirstCharAndUntrackedAndChinesePaths(t *testing.T) {
	dir := t.TempDir()
	runGitTestCmd(t, dir, "init", "-b", "main")
	if err := os.WriteFile(filepath.Join(dir, "foo.go"), []byte("package main\nfunc main() {}\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	runGitTestCmd(t, dir, "add", ".")
	runGitTestCmd(t, dir, "commit", "-m", "init")

	// Modify tracked file AND create untracked ASCII + Chinese files
	if err := os.WriteFile(filepath.Join(dir, "foo.go"), []byte("package main\nfunc main() { println(1) }\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "new_file.go"), []byte("package main\nvar x = 42\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(dir, "中文说明.txt"), []byte("第一行中文内容\n第二行内容\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	ctx := context.Background()
	status := InspectRepoStatus(ctx, dir)
	if status.DirtyCount < 3 {
		t.Fatalf("expected at least 3 dirty files, got %d (%+v)", status.DirtyCount, status)
	}

	diffs, _, _ := ComputeDualDiffs(ctx, dir, "")
	found := map[string]bool{}
	for _, f := range diffs {
		found[f.Path] = true
		if f.Path == "oo.go" {
			t.Fatalf("leading character stripped from dirty filename: got %q", f.Path)
		}
	}
	if !found["foo.go"] {
		t.Fatalf("expected tracked modified foo.go in diffs, got %+v", diffs)
	}
	if !found["new_file.go"] {
		t.Fatalf("expected untracked new_file.go alongside tracked diffs, got %+v", diffs)
	}
	if !found["中文说明.txt"] {
		t.Fatalf("expected unquoted UTF-8 Chinese filename 中文说明.txt in diffs, got %+v", diffs)
	}
}

func TestRemoveSessionWorktreeRefusesArbitraryDir(t *testing.T) {
	nonGitProj := t.TempDir()
	innocentDir := t.TempDir()
	marker := filepath.Join(innocentDir, "important.txt")
	if err := os.WriteFile(marker, []byte("keep me"), 0o600); err != nil {
		t.Fatal(err)
	}

	err := RemoveSessionWorktree(context.Background(), nonGitProj, innocentDir)
	if err == nil {
		t.Fatalf("expected RemoveSessionWorktree to refuse deleting arbitrary unmanaged directory")
	}
	if _, statErr := os.Stat(marker); statErr != nil {
		t.Fatalf("innocent directory was deleted! stat err: %v", statErr)
	}
}

func TestCommitAllPushRefusesDetachedHEAD(t *testing.T) {
	dir := t.TempDir()
	runGitTestCmd(t, dir, "init", "-b", "main")
	if err := os.WriteFile(filepath.Join(dir, "a.txt"), []byte("v1\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	runGitTestCmd(t, dir, "add", ".")
	runGitTestCmd(t, dir, "commit", "-m", "v1")
	runGitTestCmd(t, dir, "checkout", "--detach", "HEAD")

	if br, detached, err := CurrentBranchStrict(dir); err != nil || !detached || br != "" {
		t.Fatalf("expected detached HEAD, got br=%q detached=%v err=%v", br, detached, err)
	}

	if err := os.WriteFile(filepath.Join(dir, "a.txt"), []byte("v2\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	_, err := CommitAll(context.Background(), dir, "detached commit", true)
	if err == nil || (!strings.Contains(strings.ToLower(err.Error()), "head") && !strings.Contains(strings.ToLower(err.Error()), "detached")) {
		t.Fatalf("expected detached HEAD push rejection, got err=%v", err)
	}
}
