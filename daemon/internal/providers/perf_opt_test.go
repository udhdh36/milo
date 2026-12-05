package providers

import (
	"context"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestSharedPooledHTTPClientsAndSSRFGuard(t *testing.T) {
	c1 := newStreamingHTTPClient()
	c2 := newStreamingHTTPClient()
	if c1 != c2 || c1.Transport != sharedProviderTransport {
		t.Fatalf("expected newStreamingHTTPClient to return shared singleton client & transport")
	}

	g1 := safePublicHTTPClient(3 * time.Second)
	g2 := safePublicHTTPClient(5 * time.Second)
	if g1.Transport != g2.Transport || g1.Transport != sharedGuardedWebTransport {
		t.Fatalf("expected safePublicHTTPClient to reuse shared SSRF-guarded transport")
	}

	// SSRF guard must still reject loopback & metadata private IPs on the pooled transport.
	for _, blocked := range []string{"http://127.0.0.1:80/", "http://169.254.169.254/latest/meta-data/"} {
		req, _ := http.NewRequestWithContext(context.Background(), http.MethodGet, blocked, nil)
		resp, err := g1.Do(req)
		if resp != nil {
			resp.Body.Close()
		}
		if err == nil || !strings.Contains(err.Error(), "blocked SSRF") {
			t.Fatalf("expected SSRF block for %s, got err=%v", blocked, err)
		}
	}

	lp := pooledHTTPClient(2*time.Second, "http://127.0.0.1:11434/api/tags")
	if lp.Transport != sharedLoopbackTransport {
		t.Fatalf("expected loopback URL to use sharedLoopbackTransport")
	}
	pub := pooledHTTPClient(2*time.Second, "https://api.openai.com/v1/models")
	if pub.Transport != sharedProviderTransport {
		t.Fatalf("expected remote URL to use sharedProviderTransport")
	}
}

func TestAgyWorkerPoolKeyCrossWorkdirAndSecretsInvalidation(t *testing.T) {
	kA := agyWorkerPoolKey("/usr/local/bin/agy", "/tmp/project-a")
	kB := agyWorkerPoolKey("/usr/local/bin/agy", "/tmp/project-b-worktree")
	if kA != kB {
		t.Fatalf("expected agyWorkerPoolKey to reuse warm worker across workdirs: %q vs %q", kA, kB)
	}

	SetRuntimeSecrets(map[string]SecretConfig{"Antigravity": {APIKey: "test-key-1"}})
	defer SetRuntimeSecrets(map[string]SecretConfig{})
	kAfter := agyWorkerPoolKey("/usr/local/bin/agy", "/tmp/project-a")
	if kAfter == kA {
		t.Fatalf("expected SetRuntimeSecrets to invalidate agyWorkerPoolKey via secretsRevision")
	}
}

func TestSinglePassClaudeAndAgyStreamParsers(t *testing.T) {
	active := make(map[string]bool)
	// Plain text delta
	line := `{"type":"stream_event","session_id":"sid_1","event":{"type":"content_block_delta","delta":{"type":"text_delta","text":"hello"}}}`
	txt, think, steps, sid, partial, isTextStart, isRes, subs := parseClaudeStreamLineUnified(line, "Claude 4.6", active, true)
	if txt != "hello" || think != "" || len(steps) != 0 || sid != "sid_1" || !partial || isTextStart || isRes || len(subs) != 0 {
		t.Fatalf("unexpected text_delta parse: txt=%q sid=%q partial=%v", txt, sid, partial)
	}
	// Text block start
	startLine := `{"type":"stream_event","event":{"type":"content_block_start","content_block":{"type":"text"}}}`
	_, _, _, _, _, isTextStart, _, _ = parseClaudeStreamLineUnified(startLine, "Claude 4.6", active, true)
	if !isTextStart {
		t.Fatalf("expected isTextStart=true for content_block_start text")
	}
	// Result line
	resLine := `{"type":"result","result":"done"}`
	txt, _, _, _, partial, _, isRes, _ = parseClaudeStreamLineUnified(resLine, "Claude 4.6", active, true)
	if txt != "done" || partial || !isRes {
		t.Fatalf("unexpected result line parse: txt=%q partial=%v isRes=%v", txt, partial, isRes)
	}

	// Agy plain text chunk should set maybeMedia=false and maybeSubagent=false
	rawText := json.RawMessage(`{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"hi"}}`)
	atxt, athink, astep, maybeMedia, maybeSub := parseAgyACPUpdateFast(rawText)
	if atxt != "hi" || athink != "" || astep != nil || maybeMedia || maybeSub {
		t.Fatalf("unexpected agy plain text parse: txt=%q media=%v sub=%v", atxt, maybeMedia, maybeSub)
	}
	// Agy image chunk must set maybeMedia=true
	rawImg := json.RawMessage(`{"sessionUpdate":"agent_message_chunk","content":{"type":"image","data":"AAAA","mimeType":"image/png"}}`)
	_, _, _, maybeMedia, _ = parseAgyACPUpdateFast(rawImg)
	if !maybeMedia {
		t.Fatalf("expected maybeMedia=true for image content block")
	}
	// Agy invoke_subagent tool call must set maybeSubagent=true
	rawSub := json.RawMessage(`{"sessionUpdate":"tool_call","toolCallId":"c1","name":"invoke_subagent","status":"in_progress"}`)
	_, _, _, _, maybeSub = parseAgyACPUpdateFast(rawSub)
	if !maybeSub {
		t.Fatalf("expected maybeSubagent=true for invoke_subagent tool_call")
	}
}

func TestFindBinaryCacheRespectsPATHChange(t *testing.T) {
	dir1 := t.TempDir()
	bin1 := filepath.Join(dir1, "milo-fake-tool-xyz")
	if err := os.WriteFile(bin1, []byte("#!/bin/sh\nexit 0\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("PATH", dir1)
	if got := FindBinary("milo-fake-tool-xyz"); got != bin1 {
		t.Fatalf("FindBinary(dir1) = %q, want %q", got, bin1)
	}

	dir2 := t.TempDir()
	bin2 := filepath.Join(dir2, "milo-fake-tool-xyz")
	if err := os.WriteFile(bin2, []byte("#!/bin/sh\nexit 0\n"), 0o755); err != nil {
		t.Fatal(err)
	}
	t.Setenv("PATH", dir2)
	if got := FindBinary("milo-fake-tool-xyz"); got != bin2 {
		t.Fatalf("FindBinary(dir2) = %q, want %q after PATH switch", got, bin2)
	}
}
