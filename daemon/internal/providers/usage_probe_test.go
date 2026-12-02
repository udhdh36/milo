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
	if got.Windows[0].ID != "gemini_5h" || got.Windows[0].RemainingPercent != 99 {
		t.Fatalf("unexpected gemini_5h window: %+v", got.Windows[0])
	}
	if got.Windows[1].ID != "gemini_weekly" || got.Windows[1].RemainingPercent != 75 {
		t.Fatalf("unexpected gemini_weekly window: %+v", got.Windows[1])
	}
	if got.Windows[2].ID != "3p_weekly" || got.Windows[2].RemainingPercent != 0 {
		t.Fatalf("unexpected 3p_weekly window: %+v", got.Windows[2])
	}
}

func TestParseCodexUsagePayloads(t *testing.T) {
	now := time.Date(2026, 11, 30, 1, 50, 0, 0, time.UTC)
	acc := []byte(`{"account":{"type":"chatgpt","planType":"plus"}}`)
	rl := []byte(`{"rateLimits":{"planType":"plus","primary":{"usedPercent":3,"windowDurationMins":300,"resetsAt":1796010600},"secondary":{"usedPercent":1,"windowDurationMins":10080,"resetsAt":1796557154}}}`)
	got := parseCodexUsagePayloads(acc, rl, now)
	if !got.HasQuota || got.RemainingPct != 97 || got.PlanLabel != "ChatGPT Plus" {
		t.Fatalf("unexpected codex usage parse: %+v", got)
	}
	if len(got.Windows) != 2 {
		t.Fatalf("expected 2 codex quota windows, got %d (%+v)", len(got.Windows), got.Windows)
	}
	if got.Windows[0].ID != "5h" || got.Windows[0].RemainingPercent != 97 || got.Windows[0].ResetLabel == "" {
		t.Fatalf("unexpected codex 5h window: %+v", got.Windows[0])
	}
	if got.Windows[1].ID != "weekly" || got.Windows[1].RemainingPercent != 99 || got.Windows[1].ResetLabel == "" {
		t.Fatalf("unexpected codex weekly window: %+v", got.Windows[1])
	}
}

func TestComputeAggregateQuota(t *testing.T) {
	subs := []proto.ProviderSubscription{
		{Provider: "Claude", IsEnabled: false, Authenticated: false, HasQuotaWindow: false, WindowRemainingPercent: 0},
		{Provider: "ChatGPT", PlanLabel: "ChatGPT Plus", IsEnabled: true, Authenticated: true, HasQuotaWindow: true, WindowRemainingPercent: 97},
		{Provider: "Antigravity", PlanLabel: "Google AI Ultra", IsEnabled: true, Authenticated: true, HasQuotaWindow: true, WindowRemainingPercent: 75},
		{Provider: "OpenCode", PlanLabel: "OpenCode 免费", IsEnabled: true, Authenticated: true, HasQuotaWindow: false, WindowRemainingPercent: 100},
		{Provider: "DeepSeek", PlanLabel: "未配置", IsEnabled: false, Authenticated: false, HasQuotaWindow: false, WindowRemainingPercent: 0},
	}
	prev := proto.QuotaSnapshot{TokensUsed: 0, DrawingCredits: 0}
	q := ComputeAggregateQuota(subs, prev)
	if q.RemainingPercent != 86 {
		t.Fatalf("expected average of windowed quotas (97+75)/2 = 86, got %d", q.RemainingPercent)
	}
	if q.FastRequestsRemaining != 3 || q.FastRequestsTotal != 3 {
		t.Fatalf("expected online 3/3 authenticated channels, got %d/%d", q.FastRequestsRemaining, q.FastRequestsTotal)
	}
	if q.TokenBalanceLabel != "0" || q.DrawingCredits != 0 {
		t.Fatalf("expected preserved counters 0/0, got %+v", q)
	}
	if q.PlanName != "2 个订阅" || q.ResetCountdown != "多订阅综合均值" {
		t.Fatalf("expected concise non-duplicate multi-sub labels, got plan=%q countdown=%q", q.PlanName, q.ResetCountdown)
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
	if single.PlanName != "Claude Pro" || single.ResetCountdown != "2 小时后重置" || single.RemainingPercent != 84 {
		t.Fatalf("unexpected single-sub aggregate quota: %+v", single)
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
	if got := formatClaudePlanLabel("pro", ""); got != "Claude Pro" {
		t.Fatalf("expected Claude Pro, got %q", got)
	}
	if got := formatClaudePlanLabel("max", "default_claude_max_20x"); got != "Claude Max 20x" {
		t.Fatalf("expected Claude Max 20x, got %q", got)
	}
}
