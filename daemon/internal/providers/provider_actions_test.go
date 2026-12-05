package providers

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"

	"milo.nexusai/daemon/internal/proto"
)

func TestCleanAndCompareSemver(t *testing.T) {
	if got := CleanSemverString("2.1.332 (Claude Code)"); got != "2.1.332" {
		t.Fatalf("CleanSemverString claude = %q, want 2.1.332", got)
	}
	if got := CleanSemverString("codex-cli 0.171.0"); got != "0.171.0" {
		t.Fatalf("CleanSemverString codex = %q, want 0.171.0", got)
	}
	if got := CleanSemverString("installed"); got != "" {
		t.Fatalf("CleanSemverString installed = %q, want empty", got)
	}
	if CompareSemver("2.1.332", "2.1.336") >= 0 {
		t.Fatalf("expected 2.1.332 < 2.1.336")
	}
	if CompareSemver("0.174.0", "0.174.0") != 0 {
		t.Fatalf("expected 0.174.0 == 0.174.0")
	}
	if CompareSemver("1.19.6", "1.18.21") <= 0 {
		t.Fatalf("expected 1.19.6 > 1.18.21")
	}
}

func TestParseOpenCodeSQLiteRowAndMergeUsageStats(t *testing.T) {
	st, ok := parseOpenCodeSQLiteRow("12500|0.0|48000|0.12|2360000|0.0|5100000|1.50")
	if !ok {
		t.Fatalf("expected parseOpenCodeSQLiteRow ok")
	}
	if st.Today.Tokens != 12500 || st.Week.Tokens != 48000 || st.Month.Tokens != 2360000 || st.Total.Tokens != 5100000 {
		t.Fatalf("unexpected parsed token stats: %+v", st)
	}
	if st.Total.CostUSD != 1.50 {
		t.Fatalf("unexpected parsed cost: %+v", st)
	}
	merged := MergeUsageStats(st, proto.ProviderUsageStats{
		Today: proto.UsagePeriodMetrics{Tokens: 20000, CostUSD: 0.05},
		Week:  proto.UsagePeriodMetrics{Tokens: 30000, CostUSD: 0.05},
		Month: proto.UsagePeriodMetrics{Tokens: 1000000, CostUSD: 0.10},
		Total: proto.UsagePeriodMetrics{Tokens: 6000000, CostUSD: 2.00},
	})
	if merged.Today.Tokens != 20000 || merged.Week.Tokens != 48000 || merged.Month.Tokens != 2360000 || merged.Total.Tokens != 6000000 {
		t.Fatalf("unexpected merged usage stats: %+v", merged)
	}
	if merged.Week.CostUSD != 0.12 || merged.Total.CostUSD != 2.00 {
		t.Fatalf("unexpected merged cost stats: %+v", merged)
	}
}

func TestCheckProviderCLIUpdateAgainstMockRegistry(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/@anthropic-ai/claude-code/latest":
			_, _ = w.Write([]byte(`{"version":"2.1.336"}`))
		case "/@openai/codex/latest":
			_, _ = w.Write([]byte(`{"version":"0.173.0"}`))
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	prevBase := npmRegistryBaseURL
	npmRegistryBaseURL = srv.URL
	defer func() {
		npmRegistryBaseURL = prevBase
		cliUpdateCacheMu.Lock()
		cliUpdateCache = map[string]cliUpdateCacheEntry{}
		cliUpdateCacheMu.Unlock()
	}()

	latest, status, err := CheckProviderCLIUpdate(context.Background(), "Claude", "2.1.332", "/usr/local/bin/claude")
	if err != nil || latest != "2.1.336" || status != "available" {
		t.Fatalf("Claude check = (%q, %q, %v), want (2.1.336, available, nil)", latest, status, err)
	}
	cLatest, cStatus := CachedCLIUpdateInfo("Claude", "2.1.332")
	if cLatest != "2.1.336" || cStatus != "available" {
		t.Fatalf("CachedCLIUpdateInfo = (%q, %q), want (2.1.336, available)", cLatest, cStatus)
	}

	latest2, status2, err2 := CheckProviderCLIUpdate(context.Background(), "ChatGPT", "0.173.0", "/usr/local/bin/codex")
	if err2 != nil || latest2 != "0.173.0" || status2 != "latest" {
		t.Fatalf("ChatGPT check = (%q, %q, %v), want (0.173.0, latest, nil)", latest2, status2, err2)
	}
}

func TestOpenCodeModelConfigRoundTripWithJSONC(t *testing.T) {
	home := t.TempDir()
	cfgDir := filepath.Join(home, ".config", "opencode")
	if err := os.MkdirAll(cfgDir, 0o755); err != nil {
		t.Fatal(err)
	}
	initial := `{
  // Keep URL strings intact while stripping comments!
  "$schema": "https://opencode.ai/config.json",
  /* custom user key */
  "autoupdate": true,
  "model": "opencode/mimo-v2.5-free",
  "small_model": "opencode/nemotron-3.5-lightning-free"
}`
	if err := os.WriteFile(filepath.Join(cfgDir, "opencode.jsonc"), []byte(initial), 0o600); err != nil {
		t.Fatal(err)
	}

	got, err := ReadOpenCodeModelConfig(home, []proto.ModelOption{
		{Provider: "OpenCode", Slug: "opencode/big-pickle", Name: "Big Pickle"},
	})
	if err != nil {
		t.Fatalf("ReadOpenCodeModelConfig error: %v", err)
	}
	if got.Model != "opencode/mimo-v2.5-free" || got.SmallModel != "opencode/nemotron-3.5-lightning-free" {
		t.Fatalf("unexpected read config: %+v", got)
	}
	if len(got.AvailableModels) < 3 {
		t.Fatalf("expected catalog + configured models merged, got %+v", got.AvailableModels)
	}

	if _, err := WriteOpenCodeModelConfig(home, "opencode/big-pickle", "opencode/mimo-v2.5-free"); err != nil {
		t.Fatalf("WriteOpenCodeModelConfig error: %v", err)
	}
	raw, err := os.ReadFile(filepath.Join(cfgDir, "opencode.jsonc"))
	if err != nil {
		t.Fatal(err)
	}
	var doc map[string]any
	if err := json.Unmarshal(raw, &doc); err != nil {
		t.Fatalf("written JSON invalid: %v (%s)", err, string(raw))
	}
	if doc["$schema"] != "https://opencode.ai/config.json" || doc["autoupdate"] != true {
		t.Fatalf("expected existing keys preserved, got %+v", doc)
	}
	if doc["model"] != "opencode/big-pickle" || doc["small_model"] != "opencode/mimo-v2.5-free" {
		t.Fatalf("unexpected written model keys: %+v", doc)
	}
}
