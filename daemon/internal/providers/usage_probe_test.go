package providers

import (
	"encoding/json"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
)

func TestParseAgyUsageJSONAndCountdown(t *testing.T) {
	now := time.Date(2026, 11, 30, 1, 50, 0, 0, time.UTC)
	raw := []byte(`{
	  "status":"SUCCESS",
	  "command":{
	    "name":"usage",
	    "data":{
	      "groups":[
	        {
	          "name":"Gemini Models",
	          "buckets":[
	            {"window":"weekly","remaining_fraction":0.7526,"reset_time":"2026-12-03T11:18:38Z"},
	            {"window":"5h","remaining_fraction":0.9907,"reset_time":"2026-11-30T03:39:29Z"}
	          ]
	        },
	        {
	          "name":"Claude and GPT models",
	          "buckets":[
	            {"window":"weekly","remaining_fraction":0.0,"reset_time":"2026-12-02T17:56:44Z"},
	            {"window":"5h","disabled":true,"remaining_fraction":1.0}
	          ]
	        }
	      ]
	    }
	  }
	}`)
	got, ok := parseAgyUsageJSON(raw, now)
	if !ok || !got.HasQuota {
		t.Fatalf("expected parseAgyUsageJSON ok, got ok=%v %+v", ok, got)
	}
	if got.RemainingPct != 75 {
		t.Fatalf("expected min gemini remaining 75%%, got %d", got.RemainingPct)
	}
	if !got.HasThirdPartyQuota || got.ThirdPartyWeekPct != 0 {
		t.Fatalf("expected 3p weekly 0%%, got %+v", got)
	}
	if len(got.Windows) != 3 {
		t.Fatalf("expected 3 agy quota windows, got %d (%+v)", len(got.Windows), got.Windows)
	}
	if got.Windows[0].ID != "gemini_5h" || got.Windows[0].RemainingPercent != 99 || got.Windows[0].Label != "Gemini 5h" || got.Windows[0].ResetLabel != "1h 49m" {
		t.Fatalf("unexpected gemini_5h window: %+v", got.Windows[0])
	}
	if got.Windows[1].ID != "gemini_weekly" || got.Windows[1].RemainingPercent != 75 || got.Windows[1].Label != "Gemini 周" || got.Windows[1].ResetLabel != "3d 9h" {
		t.Fatalf("unexpected gemini_weekly window: %+v", got.Windows[1])
	}
	if got.Windows[2].ID != "3p_weekly" || got.Windows[2].RemainingPercent != 0 || got.Windows[2].Label != "Claude/GPT 周" || got.Windows[2].ResetLabel != "2d 16h" {
		t.Fatalf("unexpected 3p_weekly window: %+v", got.Windows[2])
	}
}

func TestFormatResetCountdownNeverShowsResettingSoonAndHandlesEpochZero(t *testing.T) {
	now := time.Date(2026, 12, 3, 16, 0, 0, 0, time.UTC)

	if got := formatResetCountdown(time.Time{}, now); got != "" {
		t.Fatalf("expected empty countdown for zero time, got %q", got)
	}
	epochZero, _ := time.Parse(time.RFC3339, "1970-01-01T00:00:00Z")
	if got := formatResetCountdown(epochZero, now); got != "" {
		t.Fatalf("expected empty countdown for Unix epoch 0 (unset 100%% bucket), got %q", got)
	}
	if got := formatResetCountdown(now.Add(-5*time.Second), now); got != "" {
		t.Fatalf("expected empty countdown for past reset time (never 即将重置), got %q", got)
	}
	if got := formatResetCountdown(now.Add(42*time.Second), now); got != "42s" {
		t.Fatalf("expected exact seconds 42s, got %q", got)
	}
	if got := formatResetCountdown(now.Add(15*time.Minute), now); got != "15m" {
		t.Fatalf("expected 15m, got %q", got)
	}
	if got := formatResetCountdown(now.Add(2*time.Hour+59*time.Minute), now); got != "2h 59m" {
		t.Fatalf("expected 2h 59m, got %q", got)
	}
	if got := formatResetCountdown(now.Add(4*24*time.Hour+14*time.Hour), now); got != "4d 14h" {
		t.Fatalf("expected 4d 14h, got %q", got)
	}
	// Verify Antigravity 3p-weekly with 1970-01-01T00:00:00Z never emits "即将重置"
	raw := []byte(`{
	  "status":"SUCCESS",
	  "command":{"name":"usage","data":{"groups":[
	    {"name":"Gemini Models","buckets":[
	      {"window":"weekly","remaining_fraction":0.44,"reset_time":"2026-12-08T06:00:00Z"},
	      {"window":"5h","remaining_fraction":0.95,"reset_time":"2026-12-03T18:06:00Z"}
	    ]},
	    {"name":"Claude and GPT models","buckets":[
	      {"window":"weekly","remaining_fraction":1.0,"reset_time":"1970-01-01T00:00:00Z"}
	    ]}
	  ]}}
	}`)
	got, ok := parseAgyUsageJSON(raw, now)
	if !ok || len(got.Windows) != 3 {
		t.Fatalf("expected 3 windows, got ok=%v %+v", ok, got)
	}
	if got.Windows[2].ResetLabel != "" {
		t.Fatalf("expected empty reset label for epoch-0 unused bucket, got %q", got.Windows[2].ResetLabel)
	}
}

func TestCompactPlanLabel(t *testing.T) {
	cases := [][3]string{
		{"Claude", "Claude Pro", "Pro"},
		{"Claude", "Claude Max 20x", "Max 20x"},
		{"ChatGPT", "ChatGPT Plus", "Plus"},
		{"Antigravity", "Google AI Ultra", "Ultra"},
		{"Antigravity", "Google AI Pro", "Pro"},
		{"Antigravity", "Antigravity", ""},
		{"OpenCode", "OpenCode 免费", "免费"},
		{"DeepSeek", "API Key 按需", "API"},
		{"Ollama", "本地 Ollama", "本地"},
	}
	for _, tc := range cases {
		if got := CompactPlanLabel(tc[0], tc[1]); got != tc[2] {
			t.Fatalf("CompactPlanLabel(%q, %q) = %q, want %q", tc[0], tc[1], got, tc[2])
		}
	}
}

func TestParseCodexUsagePayloads(t *testing.T) {
	now := time.Date(2026, 11, 30, 1, 50, 0, 0, time.UTC)
	acc := []byte(`{"account":{"type":"chatgpt","planType":"plus"}}`)
	rl := []byte(`{"rateLimits":{"planType":"plus","primary":{"usedPercent":3,"windowDurationMins":300,"resetsAt":1796010600},"secondary":{"usedPercent":1,"windowDurationMins":10080,"resetsAt":1796557154}}}`)
	got := parseCodexUsagePayloads(acc, rl, now)
	if !got.HasQuota || got.RemainingPct != 97 || got.PlanLabel != "Plus" {
		t.Fatalf("unexpected codex usage parse: %+v", got)
	}
	if len(got.Windows) != 2 {
		t.Fatalf("expected 2 codex quota windows, got %d (%+v)", len(got.Windows), got.Windows)
	}
	if got.Windows[0].ID != "5h" || got.Windows[0].Label != "5 小时" || got.Windows[0].RemainingPercent != 97 || got.Windows[0].ResetLabel == "" {
		t.Fatalf("unexpected codex 5h window: %+v", got.Windows[0])
	}
	if got.Windows[1].ID != "weekly" || got.Windows[1].Label != "每周" || got.Windows[1].RemainingPercent != 99 || got.Windows[1].ResetLabel == "" {
		t.Fatalf("unexpected codex weekly window: %+v", got.Windows[1])
	}
}

func TestComputeAggregateQuota(t *testing.T) {
	subs := []proto.ProviderSubscription{
		{Provider: "Claude", IsEnabled: false, Authenticated: false, HasQuotaWindow: false, WindowRemainingPercent: 0},
		{
			Provider:               "ChatGPT",
			PlanLabel:              "ChatGPT Plus",
			IsEnabled:              true,
			Authenticated:          true,
			HasQuotaWindow:         true,
			WindowRemainingPercent: 60,
			QuotaWindows: []proto.QuotaWindow{
				{ID: "5h", Label: "5 小时余量", RemainingPercent: 60, ResetLabel: "2 小时后重置"},
				{ID: "weekly", Label: "周余量", RemainingPercent: 97, ResetLabel: "5 天后重置"},
			},
		},
		{
			Provider:               "Antigravity",
			PlanLabel:              "Google AI Ultra",
			IsEnabled:              true,
			Authenticated:          true,
			HasQuotaWindow:         true,
			WindowRemainingPercent: 40,
			QuotaWindows: []proto.QuotaWindow{
				{ID: "gemini_5h", Label: "Gemini 5 小时", RemainingPercent: 40, ResetLabel: "1 小时后重置"},
				{ID: "gemini_weekly", Label: "Gemini 周余量", RemainingPercent: 75, ResetLabel: "4 天后重置"},
				{ID: "3p_weekly", Label: "Claude/GPT 周余量", RemainingPercent: 20, ResetLabel: "4 天后重置"},
			},
		},
		{Provider: "OpenCode", PlanLabel: "OpenCode 免费", IsEnabled: true, Authenticated: true, HasQuotaWindow: false, WindowRemainingPercent: 100},
		{Provider: "DeepSeek", PlanLabel: "未配置", IsEnabled: false, Authenticated: false, HasQuotaWindow: false, WindowRemainingPercent: 0},
	}
	if got := WeeklyRemainingPercent(subs[1]); got != 97 {
		t.Fatalf("expected ChatGPT weekly quota 97 (not 5h 60), got %d", got)
	}
	if got := WeeklyRemainingPercent(subs[2]); got != 75 {
		t.Fatalf("expected Antigravity primary gemini_weekly quota 75 (not 5h 40 or 3p 20), got %d", got)
	}
	prev := proto.QuotaSnapshot{TokensUsed: 0, DrawingCredits: 0}
	q := ComputeAggregateQuota(subs, prev)
	if q.RemainingPercent != 75 {
		t.Fatalf("expected bottleneck weekly quota min(97, 75) = 75 without averaging, got %d", q.RemainingPercent)
	}
	if q.FastRequestsRemaining != 3 || q.FastRequestsTotal != 3 {
		t.Fatalf("expected online 3/3 authenticated channels, got %d/%d", q.FastRequestsRemaining, q.FastRequestsTotal)
	}
	if q.TokenBalanceLabel != "0" || q.DrawingCredits != 0 {
		t.Fatalf("expected preserved counters 0/0, got %+v", q)
	}
	if q.PlanName != "2 个订阅" || q.ResetCountdown != "各模型周余量" {
		t.Fatalf("expected weekly non-average multi-sub labels, got plan=%q countdown=%q", q.PlanName, q.ResetCountdown)
	}

	single := ComputeAggregateQuota([]proto.ProviderSubscription{
		{
			Provider:               "Claude",
			PlanLabel:              "Claude Pro",
			IsEnabled:              true,
			Authenticated:          true,
			HasQuotaWindow:         true,
			WindowRemainingPercent: 84,
			QuotaWindows: []proto.QuotaWindow{
				{ID: "5h", RemainingPercent: 84, ResetLabel: "2 小时后重置"},
				{ID: "weekly", RemainingPercent: 95, ResetLabel: "4 天后重置"},
			},
		},
	}, prev)
	if single.PlanName != "Claude Pro" || single.ResetCountdown != "4 天后重置" || single.RemainingPercent != 95 {
		t.Fatalf("unexpected single-sub weekly aggregate quota: %+v", single)
	}
}

func TestParseAgyACPModelsAllCanonicalModelsAndThoughtLevels(t *testing.T) {
	rawNew := `{
	  "sessionId": "s1",
	  "models": {
	    "currentModelId": "gemini-4-neon-high",
	    "availableModels": [
	      {"modelId": "gemini-4-neon-high", "name": "Gemini 4 Neon (High)"},
	      {"modelId": "gemini-4-neon-xhigh", "name": "Gemini 4 Neon (XHigh)"},
	      {"modelId": "gemini-4-hydrogen-medium", "name": "Gemini 4 Hydrogen (Medium)"},
	      {"modelId": "gpt-oss-120b-medium", "name": "GPT-OSS 120B (Medium)"}
	    ]
	  },
	  "configOptions": [
	    {
	      "id": "model",
	      "currentValue": "gemini-4-neon",
	      "options": [
	        {"value": "gemini-4-neon", "name": "Gemini 4 Neon"},
	        {"value": "gemini-4-carbon", "name": "Gemini 4 Carbon"},
	        {"value": "gemini-4-argon", "name": "Gemini 4 Argon"},
	        {"value": "gemini-4-hydrogen", "name": "Gemini 4 Hydrogen"},
	        {"value": "gemini-pro-orchestrator-neon", "name": "Orchestrator (Neon)"},
	        {"value": "gemini-pro-orchestrator", "name": "Orchestrator (Carbon)"},
	        {"value": "gemini-pro-orchestrator-argon", "name": "Orchestrator (Argon)"},
	        {"value": "gemini-3.8-flash", "name": "Gemini 3.8 Flash"},
	        {"value": "claude-opus-5-5", "name": "Claude Opus 5.5"},
	        {"value": "claude-sonnet-5-5", "name": "Claude Sonnet 5.5"},
	        {"value": "gpt-oss-120b-medium", "name": "GPT-OSS 120B (Medium)"}
	      ]
	    },
	    {
	      "id": "thought_level",
	      "currentValue": "high",
	      "options": [{"value": "low"}, {"value": "medium"}, {"value": "high"}, {"value": "xhigh"}]
	    }
	  ],
	  "_meta": {"antigravity": {"tier": {"name": "Google AI Ultra"}}}
	}`
	var res acpSessionNewResult
	if err := json.Unmarshal([]byte(rawNew), &res); err != nil {
		t.Fatal(err)
	}
	perModel := map[string]acpThoughtLevelSpec{
		"gemini-4-neon":               {Found: true, Options: []string{"LOW", "MEDIUM", "HIGH", "XHIGH"}, CurrentValue: "HIGH"},
		"gemini-4-carbon":             {Found: true, Options: []string{"LOW", "MEDIUM", "HIGH"}, CurrentValue: "HIGH"},
		"gemini-4-argon":              {Found: true, Options: []string{"LOW", "MEDIUM", "HIGH"}, CurrentValue: "HIGH"},
		"gemini-4-hydrogen":           {Found: true, Options: []string{"LOW", "MEDIUM", "HIGH", "XHIGH"}, CurrentValue: "MEDIUM"},
		"gemini-pro-orchestrator-neon": {Found: true, Options: []string{}},
		"gemini-pro-orchestrator":      {Found: true, Options: []string{}},
		"gemini-pro-orchestrator-argon": {Found: true, Options: []string{}},
		"gemini-3.8-flash":            {Found: true, Options: []string{"LOW", "MEDIUM", "HIGH"}, CurrentValue: "MEDIUM"},
		"claude-opus-5-5":             {Found: true, Options: []string{"LOW", "MEDIUM", "HIGH"}, CurrentValue: "MEDIUM"},
		"claude-sonnet-5-5":           {Found: true, Options: []string{"LOW", "MEDIUM", "HIGH"}, CurrentValue: "MEDIUM"},
		"gpt-oss-120b-medium":         {Found: true, Options: []string{}},
	}
	info := parseAgyACPModels(res, perModel)
	if info.TierName != "Google AI Ultra" {
		t.Fatalf("expected tier Google AI Ultra, got %q", info.TierName)
	}
	if len(info.Models) != 11 {
		t.Fatalf("expected all 11 AGY models without 10-cap, got %d", len(info.Models))
	}
	bySlug := map[string]proto.ModelOption{}
	for _, m := range info.Models {
		bySlug[m.Slug] = m
	}
	neon := bySlug["gemini-4-neon"]
	if strings.Join(neon.SupportedEfforts, ",") != "LOW,MEDIUM,HIGH,XHIGH" || neon.DefaultEffort != "HIGH" {
		t.Fatalf("unexpected neon config: %+v", neon)
	}
	hydro := bySlug["gemini-4-hydrogen"]
	if strings.Join(hydro.SupportedEfforts, ",") != "LOW,MEDIUM,HIGH,XHIGH" || hydro.DefaultEffort != "MEDIUM" {
		t.Fatalf("unexpected hydrogen config: %+v", hydro)
	}
	orch := bySlug["gemini-pro-orchestrator"]
	if orch.SupportedEfforts == nil || len(orch.SupportedEfforts) != 0 || orch.DefaultEffort != "NONE" {
		t.Fatalf("expected non-nil empty efforts [] + NONE for Orchestrator, got %+v", orch)
	}
	encoded, _ := json.Marshal(orch)
	if !strings.Contains(string(encoded), `"supportedEfforts":[]`) {
		t.Fatalf("expected wire JSON to carry \"supportedEfforts\":[], got %s", string(encoded))
	}
}

func TestParseClaudeUsagePayloadAndPlanLabels(t *testing.T) {
	now := time.Date(2026, 12, 1, 11, 0, 0, 0, time.UTC)
	raw := []byte(`{
		"five_hour": {"utilization": 1.0, "resets_at": "2026-12-01T15:50:00.000000+00:00"},
		"seven_day": {"utilization": 16.0, "resets_at": "2026-12-04T01:00:00.000000+00:00"},
		"seven_day_opus": {"utilization": 40.0, "resets_at": "2026-12-04T01:00:00.000000+00:00"}
	}`)
	res := parseClaudeUsagePayload(raw, now, false)
	if !res.HasQuota {
		t.Fatalf("expected HasQuota=true")
	}
	if len(res.Windows) != 3 {
		t.Fatalf("expected 3 quota windows (5h, weekly, opus), got %d", len(res.Windows))
	}
	if res.Windows[0].ID != "5h" || res.Windows[0].RemainingPercent != 99 {
		t.Fatalf("unexpected 5h window: %+v", res.Windows[0])
	}
	if res.Windows[1].ID != "weekly" || res.Windows[1].RemainingPercent != 84 {
		t.Fatalf("unexpected weekly window: %+v", res.Windows[1])
	}
	if res.Windows[2].ID != "opus_weekly" || res.Windows[2].RemainingPercent != 60 {
		t.Fatalf("unexpected opus window: %+v", res.Windows[2])
	}
	if res.RemainingPct != 60 {
		t.Fatalf("expected min RemainingPct=60, got %d", res.RemainingPct)
	}
	if !strings.Contains(res.ResetLabel, "5h 余 99%") || !strings.Contains(res.ResetLabel, "周余 84%") {
		t.Fatalf("unexpected ResetLabel: %s", res.ResetLabel)
	}
	if got := formatClaudePlanLabel("pro", ""); got != "Pro" {
		t.Fatalf("expected Pro, got %q", got)
	}
	if got := formatClaudePlanLabel("max", "default_claude_max_20x"); got != "Max 20x" {
		t.Fatalf("expected Max 20x, got %q", got)
	}
}

func TestModelEffortLivePassthroughAndFallbackHealing(t *testing.T) {
	// 1. availableModels lists carbon out of rank order (medium, high, low);
	// 2. perModelTL has a raced/poisoned empty thought_level ([] / NONE) for gemini-4-carbon and claude-opus-5-5,
	//    is missing gemini-4-argon (timeout), AND reports real thought_level options for gemini-pro-orchestrator-argon!
	//    All real backend options (including on Orchestrator!) MUST be preserved without any hardcoded blacklist.
	rawNew := `{
	  "sessionId": "s_live",
	  "models": {
	    "currentModelId": "gemini-4-neon-high",
	    "availableModels": [
	      {"modelId": "gemini-4-neon-high", "name": "Gemini 4 Neon (High)"},
	      {"modelId": "gemini-4-neon-xhigh", "name": "Gemini 4 Neon (XHigh)"},
	      {"modelId": "gemini-4-neon-low", "name": "Gemini 4 Neon (Low)"},
	      {"modelId": "gemini-4-neon-medium", "name": "Gemini 4 Neon (Medium)"},
	      {"modelId": "gemini-4-carbon-medium", "name": "Gemini 4 Carbon (Medium)"},
	      {"modelId": "gemini-4-carbon-high", "name": "Gemini 4 Carbon (High)"},
	      {"modelId": "gemini-4-carbon-low", "name": "Gemini 4 Carbon (Low)"}
	    ]
	  },
	  "configOptions": [
	    {
	      "id": "model",
	      "currentValue": "gemini-4-neon",
	      "options": [
	        {"value": "gemini-4-neon", "name": "Gemini 4 Neon"},
	        {"value": "gemini-4-carbon", "name": "Gemini 4 Carbon"},
	        {"value": "gemini-4-argon", "name": "Gemini 4 Argon"},
	        {"value": "gemini-pro-orchestrator-argon", "name": "Orchestrator (Argon)"},
	        {"value": "claude-opus-5-5", "name": "Claude Opus 5.5"}
	      ]
	    },
	    {
	      "id": "thought_level",
	      "currentValue": "high",
	      "options": [{"value": "low"}, {"value": "medium"}, {"value": "high"}, {"value": "xhigh"}]
	    }
	  ]
	}`
	var res acpSessionNewResult
	if err := json.Unmarshal([]byte(rawNew), &res); err != nil {
		t.Fatal(err)
	}
	livePerModel := map[string]acpThoughtLevelSpec{
		"gemini-4-carbon":               {Found: true, Options: []string{}},
		"claude-opus-5-5":               {Found: true, Options: []string{}},
		"gemini-pro-orchestrator-argon": {Found: true, Options: []string{"LOW", "MEDIUM", "HIGH"}, CurrentValue: "MEDIUM"},
	}
	info := parseAgyACPModels(res, livePerModel)
	bySlug := map[string]proto.ModelOption{}
	for _, m := range info.Models {
		bySlug[m.Slug] = m
	}

	carbon := bySlug["gemini-4-carbon"]
	if strings.Join(carbon.SupportedEfforts, ",") != "LOW,MEDIUM,HIGH" || carbon.DefaultEffort != "HIGH" {
		t.Fatalf("expected Gemini 4 Carbon healed and rank-sorted to LOW,MEDIUM,HIGH (default HIGH), got %+v", carbon)
	}
	argon := bySlug["gemini-4-argon"]
	if strings.Join(argon.SupportedEfforts, ",") != "LOW,MEDIUM,HIGH" || argon.DefaultEffort != "HIGH" {
		t.Fatalf("expected timed-out Gemini 4 Argon fallback LOW,MEDIUM,HIGH (default HIGH), got %+v", argon)
	}
	opus := bySlug["claude-opus-5-5"]
	if strings.Join(opus.SupportedEfforts, ",") != "LOW,MEDIUM,HIGH" || opus.DefaultEffort != "MEDIUM" {
		t.Fatalf("expected AGY Claude Opus 5.5 healed to LOW,MEDIUM,HIGH, got %+v", opus)
	}
	orchArgon := bySlug["gemini-pro-orchestrator-argon"]
	if strings.Join(orchArgon.SupportedEfforts, ",") != "LOW,MEDIUM,HIGH" || orchArgon.DefaultEffort != "MEDIUM" {
		t.Fatalf("expected live backend effort options on Orchestrator (Argon) to be preserved verbatim, got %+v", orchArgon)
	}
	if strings.Contains(orchArgon.Tag, "自适应") {
		t.Fatalf("expected Orchestrator tag never to contain 自适应, got %q", orchArgon.Tag)
	}

	// Empty/error configOptions slice must mark Found=false
	if spec := extractThoughtLevelSpec(nil); spec.Found {
		t.Fatalf("expected Found=false for empty configOptions, got %+v", spec)
	}

	// SanitizeModelCatalog:
	//  - heals nil (omitted/unprobed) SupportedEfforts via fallback
	//  - heals legacy poisoned [] on Antigravity tunable models (e.g. Gemini 4 Carbon)
	//  - preserves explicit non-nil [] from live backends on non-thinking / no-variant models (e.g. Haiku 4.5, OpenCode big-pickle, Ollama llama3, Custom)
	//  - preserves live non-empty tiers verbatim (even on Haiku / Orchestrator if backend offers them)
	mixed := []proto.ModelOption{
		{Provider: "Antigravity", Slug: "gemini-4-carbon", Name: "Gemini 4 Carbon", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
		{Provider: "Claude", Slug: "claude-opus-5-5", Name: "Claude Opus 5.5", SupportedEfforts: nil, DefaultEffort: ""},
		{Provider: "Claude", Slug: "claude-haiku-4-5", Name: "Claude Haiku 4.5", SupportedEfforts: []string{"LOW", "HIGH"}, DefaultEffort: "HIGH"},
		{Provider: "Claude", Slug: "claude-haiku-4-5-20251001", Name: "Claude Haiku 4.5", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
		{Provider: "ChatGPT", Slug: "gpt-6.2-sol", Name: "GPT-6.2-Sol", SupportedEfforts: nil, DefaultEffort: ""},
		{Provider: "OpenCode", Slug: "opencode/big-pickle", Name: "Big Pickle", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
		{Provider: "DeepSeek", Slug: "deepseek-reasoner", Name: "DeepSeek Reasoner", SupportedEfforts: nil, DefaultEffort: ""},
		{Provider: "Custom", Slug: "my-model", Name: "my-model", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
	}
	healed, changed := SanitizeModelCatalogChanged(mixed)
	if !changed {
		t.Fatalf("expected changed=true when healing omitted/poisoned catalog entries")
	}
	healedByKey := map[string]proto.ModelOption{}
	for _, m := range healed {
		healedByKey[m.Provider+"/"+m.Slug] = m
	}
	for _, k := range []string{"Antigravity/gemini-4-carbon", "Claude/claude-opus-5-5", "Claude/claude-haiku-4-5", "ChatGPT/gpt-6.2-sol", "DeepSeek/deepseek-reasoner"} {
		if len(healedByKey[k].SupportedEfforts) == 0 {
			t.Fatalf("expected %s to retain/heal non-empty SupportedEfforts, got %+v", k, healedByKey[k])
		}
	}
	for _, k := range []string{"Claude/claude-haiku-4-5-20251001", "OpenCode/opencode/big-pickle", "Custom/my-model"} {
		if len(healedByKey[k].SupportedEfforts) != 0 || healedByKey[k].DefaultEffort != "NONE" {
			t.Fatalf("expected explicit live [] preserved on %s, got %+v", k, healedByKey[k])
		}
	}

	// Live Codex app-server model/list parser merged with models_cache.json context_window (500K / 272K)
	codexModels := parseCodexLiveModelListWithCache([]byte(`{
	  "data": [
	    {
	      "id": "gpt-6.2-sol",
	      "model": "gpt-6.2-sol",
	      "displayName": "GPT-6.2-Sol",
	      "isDefault": true,
	      "defaultReasoningEffort": "low",
	      "supportedReasoningEfforts": [
	        {"reasoningEffort": "ultra"},
	        {"reasoningEffort": "low"},
	        {"reasoningEffort": "high"},
	        {"reasoningEffort": "medium"},
	        {"reasoningEffort": "xhigh"},
	        {"reasoningEffort": "max"}
	      ],
	      "serviceTiers": [{"id": "priority", "name": "Fast"}]
	    },
	    {
	      "id": "gpt-6.2-astra",
	      "model": "gpt-6.2-astra",
	      "displayName": "GPT-6.2-Astra",
	      "defaultReasoningEffort": "low",
	      "supportedReasoningEfforts": [
	        {"reasoningEffort": "low"},
	        {"reasoningEffort": "medium"},
	        {"reasoningEffort": "high"}
	      ]
	    }
	  ]
	}`), map[string]int{
		"gpt-6.2-sol":   500_000,
		"gpt-6.2-astra": 272_000,
	})
	if len(codexModels) != 2 {
		t.Fatalf("expected 2 codex models, got %d", len(codexModels))
	}
	if strings.Join(codexModels[0].SupportedEfforts, ",") != "LOW,MEDIUM,HIGH,XHIGH,MAX,ULTRA" || !codexModels[0].SupportsFastMode || codexModels[0].ContextWindowTokens != 500_000 {
		t.Fatalf("unexpected codex gpt-6.2-sol parse: %+v", codexModels[0])
	}
	if codexModels[1].ContextWindowTokens != 272_000 {
		t.Fatalf("expected gpt-6.2-astra context=272000 from cache merge, got %+v", codexModels[1])
	}
}

func TestClaudeLiveModelsMergeAndAnthropicAPI(t *testing.T) {
	apiRaw := []byte(`{
	  "data": [
	    {
	      "id": "claude-opus-5-5",
	      "display_name": "Claude Opus 5.5",
	      "max_input_tokens": 1000000,
	      "max_tokens": 128000,
	      "capabilities": {
	        "effort": {"supported": true, "low": {"supported": true}, "medium": {"supported": true}, "high": {"supported": true}, "xhigh": {"supported": true}, "max": {"supported": true}},
	        "thinking": {"types": {"enabled": {"supported": false}}}
	      }
	    },
	    {
	      "id": "claude-fable-5-2",
	      "display_name": "Claude Fable 5.2",
	      "max_input_tokens": 1000000,
	      "max_tokens": 128000,
	      "capabilities": {
	        "effort": {"supported": true, "low": {"supported": true}, "medium": {"supported": true}, "high": {"supported": true}, "xhigh": {"supported": true}, "max": {"supported": true}},
	        "thinking": {"types": {"enabled": {"supported": false}}}
	      }
	    },
	    {
	      "id": "claude-haiku-5-5",
	      "display_name": "Claude Haiku 5.5",
	      "max_input_tokens": 1000000,
	      "max_tokens": 128000,
	      "capabilities": {
	        "effort": {"supported": true, "low": {"supported": true}, "medium": {"supported": true}, "high": {"supported": true}, "xhigh": {"supported": true}, "max": {"supported": true}},
	        "thinking": {"types": {"enabled": {"supported": false}}}
	      }
	    },
	    {
	      "id": "claude-opus-4-6",
	      "display_name": "Claude Opus 4.6",
	      "max_input_tokens": 1000000,
	      "max_tokens": 128000,
	      "capabilities": {
	        "effort": {"supported": true, "low": {"supported": true}, "medium": {"supported": true}, "high": {"supported": true}, "max": {"supported": true}},
	        "thinking": {"types": {"enabled": {"supported": true}}}
	      }
	    },
	    {
	      "id": "claude-haiku-4-5-20251001",
	      "display_name": "Claude Haiku 4.5",
	      "max_input_tokens": 200000,
	      "max_tokens": 64000,
	      "capabilities": {
	        "effort": {"supported": false},
	        "thinking": {"types": {"enabled": {"supported": true}}}
	      }
	    }
	  ]
	}`)
	apiModels := parseAnthropicModelsResponse(apiRaw)
	if len(apiModels) != 5 {
		t.Fatalf("expected 5 parsed Anthropic API models, got %d", len(apiModels))
	}

	cliModels := []claudeCLIModelEntry{
		{Value: "default", ResolvedModel: "claude-opus-5-5", DisplayName: "Default (recommended)", SupportsEffort: true, SupportedEffortLevels: []string{"low", "medium", "high", "xhigh", "max"}, SupportsFastMode: true},
		{Value: "opus", ResolvedModel: "claude-opus-5-5", DisplayName: "Opus 5.5", SupportsEffort: true, SupportedEffortLevels: []string{"low", "medium", "high", "xhigh", "max"}, SupportsFastMode: true},
		{Value: "fable", ResolvedModel: "claude-fable-5-2", DisplayName: "Fable 5.2", SupportsEffort: true, SupportedEffortLevels: []string{"low", "medium", "high", "xhigh", "max"}, SupportsFastMode: true},
		{Value: "haiku", ResolvedModel: "claude-haiku-5-5", DisplayName: "Haiku 5.5", SupportsEffort: true, SupportedEffortLevels: []string{"low", "medium", "high", "xhigh", "max"}},
		{Value: "claude-opus-4-6", ResolvedModel: "claude-opus-4-6", DisplayName: "Opus 4.6", Overflow: true, SupportsEffort: true, SupportedEffortLevels: []string{"low", "medium", "high", "max"}},
		{Value: "claude-haiku-4-5-20251001", ResolvedModel: "claude-haiku-4-5-20251001", DisplayName: "Haiku 4.5", Overflow: true},
	}
	// Simulate Pro CLI returning 200000 for claude-opus-4-6 while 5.x models are 1M from API
	merged := mergeClaudeLiveModels(cliModels, map[string]int{"claude-opus-4-6": 200_000}, apiModels, "claude-opus-5-5", true)
	if len(merged) != 5 {
		t.Fatalf("expected 5 deduplicated Claude models (skipping 'default' alias), got %d", len(merged))
	}
	bySlug := map[string]proto.ModelOption{}
	for _, m := range merged {
		bySlug[m.Slug] = m
	}
	if bySlug["claude-opus-5-5"].ContextWindowTokens != 1_000_000 || !bySlug["claude-opus-5-5"].SupportsFastMode || bySlug["claude-opus-5-5"].Tag != "默认主力" {
		t.Fatalf("unexpected Opus 5.5: %+v", bySlug["claude-opus-5-5"])
	}
	if bySlug["claude-fable-5-2"].ContextWindowTokens != 1_000_000 || bySlug["claude-fable-5-2"].Name != "Claude Fable 5.2" || !bySlug["claude-fable-5-2"].SupportsFastMode {
		t.Fatalf("unexpected Fable 5.2: %+v", bySlug["claude-fable-5-2"])
	}
	if bySlug["claude-haiku-5-5"].ContextWindowTokens != 1_000_000 || strings.Join(bySlug["claude-haiku-5-5"].SupportedEfforts, ",") != "LOW,MEDIUM,HIGH,XHIGH,MAX" {
		t.Fatalf("unexpected Haiku 5.5: %+v", bySlug["claude-haiku-5-5"])
	}
	if bySlug["claude-opus-4-6"].ContextWindowTokens != 200_000 || strings.Join(bySlug["claude-opus-4-6"].SupportedEfforts, ",") != "LOW,MEDIUM,HIGH,MAX" {
		t.Fatalf("expected CLI-verified 200K for Opus 4.6 on Pro, got %+v", bySlug["claude-opus-4-6"])
	}
	if bySlug["claude-haiku-4-5-20251001"].ContextWindowTokens != 200_000 || len(bySlug["claude-haiku-4-5-20251001"].SupportedEfforts) != 0 {
		t.Fatalf("expected 200K + empty efforts for Haiku 4.5, got %+v", bySlug["claude-haiku-4-5-20251001"])
	}

	// API-key-only path (no CLI installed): builds all 5 models directly from Anthropic /v1/models
	apiOnly := mergeClaudeLiveModels(nil, nil, apiModels, "", true)
	if len(apiOnly) != 5 {
		t.Fatalf("expected 5 models in API-only mode, got %d", len(apiOnly))
	}
	if apiOnly[0].ContextWindowTokens != 1_000_000 {
		t.Fatalf("expected 1M context in API-only mode, got %+v", apiOnly[0])
	}
}

func TestOpenCodeVerboseAndOllamaShowParsing(t *testing.T) {
	ocRaw := `opencode/beam-free
{
  "id": "beam-free",
  "name": "Beam Free",
  "status": "active",
  "limit": { "context": 1048576, "output": 131072 },
  "variants": {
    "low": { "reasoningEffort": "low" },
    "medium": { "reasoningEffort": "medium" },
    "high": { "reasoningEffort": "high" },
    "xhigh": { "reasoningEffort": "xhigh" },
    "max": { "reasoningEffort": "max" }
  }
}
opencode/big-pickle
{
  "id": "big-pickle",
  "name": "Big Pickle",
  "status": "active",
  "limit": { "context": 200000, "output": 32000 },
  "variants": {}
}
opencode/flint-40b-free
{
  "id": "flint-40b-free",
  "name": "Flint 40B Free",
  "status": "active",
  "limit": { "context": 262144, "output": 32768 },
  "variants": {
    "low": { "reasoningEffort": "low" },
    "high": { "reasoningEffort": "high" }
  }
}
`
	ocModels := parseOpenCodeVerboseModels(ocRaw)
	if len(ocModels) != 3 {
		t.Fatalf("expected 3 opencode models, got %d", len(ocModels))
	}
	bySlug := map[string]proto.ModelOption{}
	for _, m := range ocModels {
		bySlug[m.Slug] = m
	}
	if bySlug["opencode/beam-free"].ContextWindowTokens != 1_048_576 || strings.Join(bySlug["opencode/beam-free"].SupportedEfforts, ",") != "LOW,MEDIUM,HIGH,XHIGH,MAX" {
		t.Fatalf("unexpected beam-free: %+v", bySlug["opencode/beam-free"])
	}
	if bySlug["opencode/big-pickle"].ContextWindowTokens != 200_000 || len(bySlug["opencode/big-pickle"].SupportedEfforts) != 0 {
		t.Fatalf("expected big-pickle 200K + empty efforts, got %+v", bySlug["opencode/big-pickle"])
	}
	if bySlug["opencode/flint-40b-free"].ContextWindowTokens != 262_144 || strings.Join(bySlug["opencode/flint-40b-free"].SupportedEfforts, ",") != "LOW,HIGH" {
		t.Fatalf("unexpected flint-40b-free: %+v", bySlug["opencode/flint-40b-free"])
	}

	// Ollama /api/show metadata extraction
	ctxQ, effQ, defQ := parseOllamaShowMetadata([]byte(`{"capabilities":["completion","tools","thinking"],"model_info":{"qwen3.context_length":262144}}`), "qwen3:32b")
	if ctxQ != 262144 || strings.Join(effQ, ",") != "LOW,MEDIUM,HIGH" || defQ != "MEDIUM" {
		t.Fatalf("unexpected qwen3 ollama show parse: ctx=%d eff=%v def=%s", ctxQ, effQ, defQ)
	}
	ctxL, effL, defL := parseOllamaShowMetadata([]byte(`{"capabilities":["completion","tools"],"model_info":{"llama.context_length":131072}}`), "llama3.2:latest")
	if ctxL != 131072 || len(effL) != 0 || defL != "NONE" {
		t.Fatalf("expected llama3.2 non-thinking empty efforts + 131072 ctx, got ctx=%d eff=%v def=%s", ctxL, effL, defL)
	}
}
