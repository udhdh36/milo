package providers

import (
	"context"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"unicode/utf8"
)

func TestReadFileToolInvertedBoundsAndSizeLimit(t *testing.T) {
	dir := t.TempDir()
	sample := filepath.Join(dir, "sample.txt")
	if err := os.WriteFile(sample, []byte("line1\nline2\nline3\nline4\n"), 0o600); err != nil {
		t.Fatal(err)
	}

	// Inverted bounds (start_line > end_line) must NOT panic (both past-EOF and in-range).
	out, _ := executeBuiltInTool(context.Background(), dir, "read_file", `{"path":"sample.txt","start_line":50,"end_line":10}`, false, StreamCallbacks{})
	if out != "" {
		t.Fatalf("expected empty clean result for inverted out-of-range bounds, got: %q", out)
	}
	outInRange, _ := executeBuiltInTool(context.Background(), dir, "read_file", `{"path":"sample.txt","start_line":3,"end_line":1}`, false, StreamCallbacks{})
	if outInRange != "" {
		t.Fatalf("expected empty clean result for inverted in-range bounds, got: %q", outInRange)
	}

	// Negative end_line must NOT panic.
	outNeg, _ := executeBuiltInTool(context.Background(), dir, "read_file", `{"path":"sample.txt","start_line":2,"end_line":-5}`, false, StreamCallbacks{})
	if strings.Contains(outNeg, "panic") {
		t.Fatalf("unexpected panic output: %q", outNeg)
	}

	// Oversized (>2 MiB) file must be rejected/capped safely without OOM.
	big := filepath.Join(dir, "big.bin")
	f, err := os.Create(big)
	if err != nil {
		t.Fatal(err)
	}
	if err := f.Truncate(maxReadFileBytes + 4096); err != nil {
		f.Close()
		t.Fatal(err)
	}
	f.Close()
	outBig, _ := executeBuiltInTool(context.Background(), dir, "read_file", `{"path":"big.bin"}`, false, StreamCallbacks{})
	if !strings.Contains(strings.ToLower(outBig), "too large") && !strings.Contains(strings.ToLower(outBig), "exceed") {
		t.Fatalf("expected oversized file rejection, got: %q", outBig)
	}
}

func TestWebFetchSSRFBlockedAndRedirectBlocked(t *testing.T) {
	// Local sensitive server mimicking milod /v1/pair/offer on loopback
	localSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_, _ = w.Write([]byte(`{"offerToken":"secret-offer-token"}`))
	}))
	defer localSrv.Close()

	dir := t.TempDir()
	blockedURLs := []string{
		localSrv.URL + "/v1/pair/offer",
		"http://127.0.0.1:8787/v1/pair/offer",
		"http://localhost:8787/v1/pair/offer",
		"http://[::1]:8787/v1/pair/offer",
		"http://169.254.169.254/latest/meta-data/",
		"http://10.0.0.1/internal",
		"http://172.16.0.1/internal",
		"http://192.168.1.1/internal",
		"http://0.0.0.0:8787/",
	}
	for _, u := range blockedURLs {
		out, _ := executeBuiltInTool(context.Background(), dir, "web_fetch", `{"url":"`+u+`"}`, false, StreamCallbacks{})
		if strings.Contains(out, "secret-offer-token") {
			t.Fatalf("SSRF leak for %s: %s", u, out)
		}
		if !strings.Contains(strings.ToLower(out), "blocked") && !strings.Contains(strings.ToLower(out), "error") {
			t.Fatalf("expected SSRF block error for %s, got: %q", u, out)
		}
	}

	// Verify CheckRedirect on safePublicHTTPClient blocks redirect to loopback
	cl := safePublicHTTPClient(2 * 1e9)
	req, _ := http.NewRequest(http.MethodGet, localSrv.URL, nil)
	if err := cl.CheckRedirect(req, nil); err == nil {
		t.Fatalf("expected CheckRedirect to block loopback target")
	}
}

func TestSearchCodeSymlinkEscapeBlocked(t *testing.T) {
	outside := t.TempDir()
	secretFile := filepath.Join(outside, "provider_secrets.json")
	if err := os.WriteFile(secretFile, []byte(`{"apiKey":"SUPER_SECRET_KEY_12345"}`), 0o600); err != nil {
		t.Fatal(err)
	}

	workdir := t.TempDir()
	if err := os.WriteFile(filepath.Join(workdir, "safe.txt"), []byte("hello world\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(secretFile, filepath.Join(workdir, "leak.txt")); err != nil {
		t.Skipf("symlinks unavailable: %v", err)
	}

	out, _ := executeBuiltInTool(context.Background(), workdir, "search_code", `{"pattern":"SUPER_SECRET_KEY"}`, false, StreamCallbacks{})
	if strings.Contains(out, "SUPER_SECRET_KEY_12345") {
		t.Fatalf("search_code leaked symlinked file outside workdir: %s", out)
	}
}

func TestMalformedBaseURLNoPanic(t *testing.T) {
	badURL := "http://bad host:11434"
	SetRuntimeSecrets(map[string]SecretConfig{
		"DeepSeek": {APIKey: "sk-test", BaseURL: badURL},
		"Custom":   {APIKey: "sk-test", BaseURL: badURL},
	})
	defer SetRuntimeSecrets(nil)

	if ok, _ := probeDeepSeekBalance(context.Background(), "sk-test"); ok {
		t.Fatalf("expected false for malformed DeepSeek BaseURL")
	}
	if models, _, ok := probeOllamaModels(context.Background(), badURL); ok || len(models) != 0 {
		t.Fatalf("expected empty models for malformed Ollama BaseURL, got %v", models)
	}
	if _, ok, _ := PingProviderQuick(context.Background(), "DeepSeek", "deepseek-chat"); ok {
		t.Fatalf("expected PingProviderQuick DeepSeek to fail cleanly on malformed URL")
	}
	if _, ok, _ := PingProviderQuick(context.Background(), "Custom", "my-model"); ok {
		t.Fatalf("expected PingProviderQuick Custom to fail cleanly on malformed URL")
	}
}

func TestUTF8RuneSafeTruncation(t *testing.T) {
	s := "你好世界，这是一段包含中文和🚀表情的长文本测试"
	for maxBytes := 0; maxBytes <= len(s)+5; maxBytes++ {
		out, _ := truncateUTF8Bytes(s, maxBytes)
		if !utf8.ValidString(out) {
			t.Fatalf("truncateUTF8Bytes(%d) produced invalid UTF-8: %q", maxBytes, out)
		}
		if len(out) > maxBytes {
			t.Fatalf("truncateUTF8Bytes(%d) exceeded byte limit: len=%d", maxBytes, len(out))
		}
	}
}

func TestLooksLikeAuthFailureNoFalsePositive(t *testing.T) {
	normalReply := "如果你遇到 invalid api key 错误，请检查环境变量，或者提示 not logged in 时重新登录即可。"
	if looksLikeAuthFailure(normalReply) {
		t.Fatalf("normal AI explanation should NOT be misclassified as CLI auth failure")
	}
	if !looksLikeAuthFailure("Error: 401 unauthorized: invalid api key") {
		t.Fatalf("real CLI stderr auth failure should be detected")
	}
}

func TestParseClaudeStreamLineAllStepsParallelTools(t *testing.T) {
	useLine := `{"type":"assistant","message":{"content":[{"type":"tool_use","id":"tu_1","name":"Read","input":{"file_path":"a.go"}},{"type":"tool_use","id":"tu_2","name":"Read","input":{"file_path":"b.go"}}]}}`
	_, _, steps1, _, _ := ParseClaudeStreamLineAllSteps(useLine)
	if len(steps1) != 2 {
		t.Fatalf("expected 2 parallel tool_use steps, got %d: %+v", len(steps1), steps1)
	}
	if steps1[0].UID != "tu_1" || steps1[1].UID != "tu_2" {
		t.Fatalf("unexpected tool_use step UIDs: %+v", steps1)
	}

	resLine := `{"type":"user","message":{"content":[{"type":"tool_result","tool_use_id":"tu_1","content":"ok1"},{"type":"tool_result","tool_use_id":"tu_2","content":"ok2"}]}}`
	_, _, steps2, _, _ := ParseClaudeStreamLineAllSteps(resLine)
	if len(steps2) != 2 {
		t.Fatalf("expected 2 parallel tool_result steps, got %d: %+v", len(steps2), steps2)
	}
	if steps2[0].UID != "tu_1" || steps2[1].UID != "tu_2" || steps2[0].DurationLabel != "已完成" || steps2[1].DurationLabel != "已完成" {
		t.Fatalf("expected both parallel tool_results completed: %+v", steps2)
	}
}

func TestEnrichedEnvDoesNotLeakProviderAPIKeys(t *testing.T) {
	SetRuntimeSecrets(map[string]SecretConfig{
		"DeepSeek": {APIKey: "sk-ds-secret-xyz"},
		"Claude":   {APIKey: "sk-ant-secret-abc"},
	})
	defer SetRuntimeSecrets(nil)

	generic := EnrichedEnv()
	for _, kv := range generic {
		if strings.Contains(kv, "sk-ds-secret-xyz") || strings.Contains(kv, "sk-ant-secret-abc") {
			t.Fatalf("EnrichedEnv leaked runtime provider API key: %s", kv)
		}
	}

	dsEnv := ProviderEnrichedEnv("DeepSeek")
	foundDS := false
	for _, kv := range dsEnv {
		if kv == "DEEPSEEK_API_KEY=sk-ds-secret-xyz" {
			foundDS = true
		}
		if strings.Contains(kv, "sk-ant-secret-abc") {
			t.Fatalf("ProviderEnrichedEnv(DeepSeek) leaked Claude key: %s", kv)
		}
	}
	if !foundDS {
		t.Fatalf("ProviderEnrichedEnv(DeepSeek) missing DEEPSEEK_API_KEY")
	}
}

func TestEnrichedEnvPreservesCallerPathAndSortsNvmDescending(t *testing.T) {
	fakeHome := t.TempDir()
	for _, ver := range []string{"v18.20.0", "v22.11.0", "v20.18.1"} {
		dir := filepath.Join(fakeHome, ".nvm", "versions", "node", ver, "bin")
		if err := os.MkdirAll(dir, 0o755); err != nil {
			t.Fatal(err)
		}
	}
	dirs := sortedNvmBinDirs(fakeHome)
	if len(dirs) != 3 || !strings.Contains(dirs[0], "v22.11.0") || !strings.Contains(dirs[1], "v20.18.1") || !strings.Contains(dirs[2], "v18.20.0") {
		t.Fatalf("expected descending nvm semver order, got %v", dirs)
	}
	t.Setenv("PATH", "/custom/active/bin:/usr/bin")
	env := EnrichedEnv()
	for _, kv := range env {
		if strings.HasPrefix(kv, "PATH=") {
			p := strings.TrimPrefix(kv, "PATH=")
			if !strings.HasPrefix(p, "/custom/active/bin"+string(os.PathListSeparator)) {
				t.Fatalf("expected caller active PATH to stay first, got %s", p)
			}
			if !strings.Contains(p, "/snap/bin") {
				t.Fatalf("expected Linux /snap/bin in enriched PATH, got %s", p)
			}
		}
	}
}
