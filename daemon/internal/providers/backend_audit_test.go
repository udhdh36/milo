package providers

import (
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestBackendAuditAgyPoolConfigChange(t *testing.T) {
	bin := filepath.Join(t.TempDir(), "no-executable")
	oldKey := agyWorkerPoolKey(bin, "")
	a := &agyACPWorker{key: oldKey, lastUsed: time.Now(), initialized: true}
	b := &agyACPWorker{key: oldKey, lastUsed: time.Now(), initialized: true}
	p := &agyACPWorkerPool{idle: []*agyACPWorker{a, b}}
	defer p.closeAll()
	SetRuntimeSecrets(nil)
	if w, _, err := p.acquire(bin, "", "", true); err == nil {
		w.Close()
		t.Fatal("unexpected process")
	}
	if len(p.idle) == 2 && p.idle[0] == p.idle[1] {
		t.Errorf("two pool entries point to the same worker; first worker closed=%v", a.closed.Load())
	}
	p.closeAll()
	if !a.closed.Load() || !b.closed.Load() {
		t.Errorf("closeAll skipped a worker, closed flags=%v,%v", a.closed.Load(), b.closed.Load())
	}
}

func TestBackendAuditManagedWorktreeAttachment(t *testing.T) {
	root := t.TempDir()
	uploads := filepath.Join(root, ".milo", "uploads")
	for _, dir := range []string{filepath.Join(root, "ordinary"), filepath.Join(root, ".milo", "standalone_workspaces", "s"), filepath.Join(root, ".milo", "worktrees", "example", "session")} {
		if err := os.MkdirAll(dir, 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(dir, "report.txt"), []byte("Public demo report"), 0600); err != nil {
			t.Fatal(err)
		}
		if _, _, err := PublishAttachmentFromPath(dir, uploads, "report.txt", "", "FILE"); err != nil {
			t.Errorf("regular text attachment blocked in %s: %v", filepath.Base(dir), err)
		}
	}
}

func TestBackendAuditManagedWorkspaceStillRejectsPrivateFiles(t *testing.T) {
	root := t.TempDir()
	uploads := filepath.Join(root, ".milo", "uploads")
	dir := filepath.Join(root, ".milo", "worktrees", "project", "session")
	for _, rel := range []string{".env", ".ssh/config", ".milo/uploads/note.txt", ".milo/private.txt", "../outside.txt"} {
		path := filepath.Join(dir, rel)
		if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte("private"), 0600); err != nil {
			t.Fatal(err)
		}
		for _, candidate := range []string{path, rel} {
			if _, _, err := PublishAttachmentFromPath(dir, uploads, candidate, "", "FILE"); err == nil {
				t.Errorf("published %s", candidate)
			}
		}
	}
	if err := os.Symlink(filepath.Join(dir, ".env"), filepath.Join(dir, "report.txt")); err != nil {
		t.Fatal(err)
	}
	if _, _, err := PublishAttachmentFromPath(dir, uploads, "report.txt", "", "FILE"); err == nil {
		t.Fatal("published symlink to sensitive file")
	}
}
