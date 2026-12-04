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

	// SanitizeModelCatalog heals poisoned [] on tunable models while preserving real tiers when present
	poisoned := []proto.ModelOption{
		{Provider: "Antigravity", Slug: "gemini-4-carbon", Name: "Gemini 4 Carbon", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
		{Provider: "Claude", Slug: "claude-opus-5-5", Name: "Claude Opus 5.5", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
		{Provider: "Claude", Slug: "claude-haiku-4-5", Name: "Claude Haiku 4.5", SupportedEfforts: []string{"LOW", "HIGH"}, DefaultEffort: "HIGH"},
		{Provider: "ChatGPT", Slug: "gpt-6.2-sol", Name: "GPT-6.2-Sol", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
		{Provider: "OpenCode", Slug: "opencode/deepseek-v4.1-flash-free", Name: "DeepSeek V4.1 Flash", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
		{Provider: "DeepSeek", Slug: "deepseek-reasoner", Name: "DeepSeek Reasoner", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
		{Provider: "Custom", Slug: "my-model", Name: "my-model", SupportedEfforts: []string{}, DefaultEffort: "NONE"},
	}
	healed, changed := SanitizeModelCatalogChanged(poisoned)
	if !changed {
		t.Fatalf("expected changed=true when healing poisoned catalog")
	}
	for _, m := range healed {
		if len(m.SupportedEfforts) == 0 || (m.DefaultEffort == "NONE" && m.Provider != "OpenCode") {
			t.Fatalf("model %s/%s must retain or heal non-empty SupportedEfforts: %+v", m.Provider, m.Name, m)
		}
	}

	// Live Codex app-server model/list parser
	codexModels := parseCodexLiveModelList([]byte(`{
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
	    }
	  ]
	}`))
	if len(codexModels) != 1 || strings.Join(codexModels[0].SupportedEfforts, ",") != "LOW,MEDIUM,HIGH,XHIGH,MAX,ULTRA" || !codexModels[0].SupportsFastMode {
		t.Fatalf("unexpected codex live model/list parse: %+v", codexModels)
	}
}
