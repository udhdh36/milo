package tunnel

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"errors"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"
)

func TestTunnelNormalizeAndCustomLifecycle(t *testing.T) {
	var mu sync.Mutex
	var events []TunnelState
	mgr := NewManager(func(st TunnelState) {
		mu.Lock()
		events = append(events, st)
		mu.Unlock()
	})

	wsU, httpU, err := NormalizePublicWSURL("https://my-mac.trycloudflare.com")
	if err != nil || wsU != "wss://my-mac.trycloudflare.com/ws" || httpU != "https://my-mac.trycloudflare.com" {
		t.Fatalf("unexpected normalized urls: ws=%q http=%q err=%v", wsU, httpU, err)
	}

	if err := mgr.SetCustomURL("my-host.example.com:8443"); err != nil {
		t.Fatalf("SetCustomURL failed: %v", err)
	}
	st := mgr.Status()
	if st.Status != "running" || st.Provider != "custom" || st.PublicWSURL != "wss://my-host.example.com:8443/ws" {
		t.Fatalf("unexpected custom tunnel status: %+v", st)
	}

	if ok := mgr.FeedLineForTest("INF |  https://fast-fox-42.trycloudflare.com  |"); !ok {
		t.Fatalf("expected trycloudflare URL extraction")
	}
	st = mgr.Status()
	if st.PublicWSURL != "wss://fast-fox-42.trycloudflare.com/ws" || st.Provider != "cloudflared" {
		t.Fatalf("unexpected parsed cloudflared status: %+v", st)
	}

	mgr.Stop()
	st = mgr.Status()
	if st.Status != "stopped" || st.PublicWSURL != "" {
		t.Fatalf("expected stopped status after Stop(): %+v", st)
	}
}

func TestExtractCloudflaredFromTgz(t *testing.T) {
	var buf bytes.Buffer
	gzw := gzip.NewWriter(&buf)
	tw := tar.NewWriter(gzw)
	payload := []byte("#!/bin/sh\necho ok\n")
	if err := tw.WriteHeader(&tar.Header{
		Name:     "cloudflared",
		Mode:     0o755,
		Size:     int64(len(payload)),
		Typeflag: tar.TypeReg,
	}); err != nil {
		t.Fatalf("tar header: %v", err)
	}
	if _, err := tw.Write(payload); err != nil {
		t.Fatalf("tar write: %v", err)
	}
	if err := tw.Close(); err != nil {
		t.Fatalf("tar close: %v", err)
	}
	if err := gzw.Close(); err != nil {
		t.Fatalf("gzip close: %v", err)
	}

	dst := filepath.Join(t.TempDir(), "cloudflared")
	if err := extractCloudflaredFromTgz(&buf, dst); err != nil {
		t.Fatalf("extractCloudflaredFromTgz failed: %v", err)
	}
	got, err := os.ReadFile(dst)
	if err != nil {
		t.Fatalf("read extracted: %v", err)
	}
	if !bytes.Equal(got, payload) {
		t.Fatalf("extracted mismatch: got %q", got)
	}
	if !isExecutableFile(dst) {
		t.Fatalf("expected extracted file to be executable")
	}
}

func TestStartCloudflaredAutoInstallAndCancel(t *testing.T) {
	doneCh := make(chan struct{}, 1)
	mgr := NewManager(func(st TunnelState) {
		if st.Status == "error" {
			select {
			case doneCh <- struct{}{}:
			default:
			}
		}
	})
	mgr.findBinary = func() (string, error) {
		return "", errors.New("missing")
	}
	mgr.ensureInstall = func(ctx context.Context) (string, error) {
		return "", errors.New("offline")
	}

	if err := mgr.StartCloudflared(context.Background(), 8787); err != nil {
		t.Fatalf("expected async auto-install start, got err: %v", err)
	}
	select {
	case <-doneCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for error state after failed auto-install")
	}
	if st := mgr.Status(); st.Status != "error" || st.Error == "" {
		t.Fatalf("expected error state, got %+v", st)
	}

	// Verify Stop() cleanly cancels an in-flight install without overwriting stopped state.
	startedInstall := make(chan struct{})
	mgr.ensureInstall = func(ctx context.Context) (string, error) {
		close(startedInstall)
		<-ctx.Done()
		return "", ctx.Err()
	}
	if err := mgr.StartCloudflared(context.Background(), 8787); err != nil {
		t.Fatalf("StartCloudflared: %v", err)
	}
	<-startedInstall
	mgr.Stop()
	time.Sleep(50 * time.Millisecond)
	if st := mgr.Status(); st.Status != "stopped" {
		t.Fatalf("expected stopped state after cancel, got %+v", st)
	}
}
