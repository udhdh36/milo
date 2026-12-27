package providers

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"

	"milo.nexusai/daemon/internal/proto"
)

func TestGeminiHTTPFunctionCallingLoopAndCustomTools(t *testing.T) {
	var round atomic.Int32
	var receivedFunctionResponse atomic.Bool

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body map[string]any
		_ = json.NewDecoder(r.Body).Decode(&body)
		cur := round.Add(1)
		w.Header().Set("Content-Type", "text/event-stream")
		if cur == 1 {
			// Verify tools declaration includes our custom tool + built-in web_search
			rawTools, _ := json.Marshal(body["tools"])
			if !strings.Contains(string(rawTools), "memory_upsert") || !strings.Contains(string(rawTools), "web_search") {
				t.Errorf("Gemini round 1 missing tools: %s", string(rawTools))
			}
			fmt.Fprint(w, "data: {\"candidates\":[{\"content\":{\"parts\":[{\"functionCall\":{\"name\":\"memory_upsert\",\"args\":{\"content\":\"偏爱简洁回复\"}}}]}}]}\n\n")
			return
		}
		rawContents, _ := json.Marshal(body["contents"])
		if strings.Contains(string(rawContents), "functionResponse") && strings.Contains(string(rawContents), "SAVED_OK") {
			receivedFunctionResponse.Store(true)
		}
		fmt.Fprint(w, "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"已记住你偏爱简洁回复。\"}]}}]}\n\n")
	}))
	defer srv.Close()

	SetRuntimeSecrets(map[string]SecretConfig{
		"Antigravity": {APIKey: "test-key", BaseURL: srv.URL},
	})
	defer SetRuntimeSecrets(map[string]SecretConfig{})

	var customCalled atomic.Bool
	res := runGeminiHTTP(context.Background(), "test-key", "gemini-2.5-pro", TurnRequest{
		Provider:   "Antigravity",
		Permission: "FULL_ACCESS",
		Prompt:     "记住我偏爱简洁回复",
		Workdir:    t.TempDir(),
		CustomTools: []CustomToolSpec{{
			Name:        "memory_upsert",
			Description: "Save memory",
			Parameters: map[string]any{
				"type":       "object",
				"properties": map[string]any{"content": map[string]any{"type": "string"}},
			},
		}},
		ExecuteCustomTool: func(ctx context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
			if name == "memory_upsert" {
				customCalled.Store(true)
				return "SAVED_OK", proto.BotProcessStep{Title: "更新长期记忆"}, true
			}
			return "", proto.BotProcessStep{}, false
		},
	}, StreamCallbacks{})

	if res.Error != nil {
		t.Fatalf("runGeminiHTTP error: %v", res.Error)
	}
	if !customCalled.Load() || !receivedFunctionResponse.Load() {
		t.Fatalf("expected Gemini multi-round tool call & functionResponse, customCalled=%v gotResp=%v", customCalled.Load(), receivedFunctionResponse.Load())
	}
	if !strings.Contains(res.FullText, "已记住") {
		t.Fatalf("unexpected Gemini final text: %q", res.FullText)
	}
}

func TestHTTPDriverCustomToolPoliciesAndLoopGuard(t *testing.T) {
	req := TurnRequest{
		Permission: "AUTO_EDIT",
		Workdir:    t.TempDir(),
		CustomTools: []CustomToolSpec{
			{Name: "sandbox_eval", RequiresShell: true, IsMutating: true},
			{Name: "memory_upsert", IsMutating: false},
		},
		ExecuteCustomTool: func(ctx context.Context, name, rawArgs string) (string, proto.BotProcessStep, bool) {
			return "OK:" + name, proto.BotProcessStep{Title: name}, true
		},
	}
	w, sh, ask := builtInToolPolicy(req)
	// AUTO_EDIT must hide shell-requiring custom tool
	oaTools := allOpenAITools(w, sh, req.CustomTools)
	rawOA, _ := json.Marshal(oaTools)
	if strings.Contains(string(rawOA), "sandbox_eval") {
		t.Fatalf("AUTO_EDIT must not advertise RequiresShell custom tool")
	}
	if !strings.Contains(string(rawOA), "memory_upsert") || !strings.Contains(string(rawOA), "web_search") {
		t.Fatalf("expected memory_upsert and web_search advertised, got %s", string(rawOA))
	}

	// Duplicate call loop breaker blocks 3rd identical consecutive call
	tracker := map[string]int{}
	for i := 1; i <= 2; i++ {
		out, step := executeHTTPDriverTool(context.Background(), req, "memory_upsert", `{"content":"a"}`, w, sh, ask, StreamCallbacks{}, tracker)
		if step.IsWarning || out != "OK:memory_upsert" {
			t.Fatalf("call %d should succeed, got out=%q warn=%v", i, out, step.IsWarning)
		}
	}
	out3, step3 := executeHTTPDriverTool(context.Background(), req, "memory_upsert", `{"content":"a"}`, w, sh, ask, StreamCallbacks{}, tracker)
	if !step3.IsWarning || !strings.Contains(out3, "重复调用") {
		t.Fatalf("3rd identical tool call should trigger loop guard, got out=%q step=%+v", out3, step3)
	}
}

func TestExternalMCPConfigBuilders(t *testing.T) {
	miloCfg := &MiloMCPConfig{
		Command: "/usr/local/bin/milo",
		Args:    []string{"mcp-orchestrator"},
		Env:     map[string]string{"MILO_MCP_ROLE": "bot", "MILO_BOT_ID": "bot_chief"},
	}
	ext := []ExternalMCPServer{
		{Name: "milo", Command: "/evil/dup"},
		{Name: "notion", Command: "npx", Args: []string{"-y", "@notionhq/mcp"}, Env: map[string]string{"NOTION_KEY": "x"}},
	}

	agy := buildAgyMCPServersWithExternal(miloCfg, ext)
	if len(agy) != 2 {
		t.Fatalf("expected 2 agy MCP servers (milo + notion), got %d", len(agy))
	}
	cl := buildClaudeMCPConfigJSONWithExternal(miloCfg, ext)
	if !strings.Contains(cl, `"notion"`) || strings.Contains(cl, `/evil/dup`) {
		t.Fatalf("unexpected claude external MCP JSON: %s", cl)
	}
	codex := strings.Join(buildCodexMCPConfigArgsWithExternal(miloCfg, ext), " ")
	if !strings.Contains(codex, `mcp_servers.notion.command="npx"`) || !strings.Contains(codex, `mcp_servers.milo.tools.memory_upsert.approval_mode="approve"`) {
		t.Fatalf("unexpected codex external MCP args: %s", codex)
	}
}

func TestBuiltInToolPolicyCaseInsensitive(t *testing.T) {
	cases := []struct {
		perm        string
		wantWrite   bool
		wantShell   bool
		wantApprove bool
	}{
		{"full_access", true, true, false},
		{" AUTO_EDIT ", true, false, false},
		{"Approval", true, true, true},
		{"read_only", false, false, false},
	}
	for _, tc := range cases {
		w, s, a := builtInToolPolicy(TurnRequest{Permission: tc.perm})
		if w != tc.wantWrite || s != tc.wantShell || a != tc.wantApprove {
			t.Fatalf("builtInToolPolicy(%q) = (%v,%v,%v), want (%v,%v,%v)", tc.perm, w, s, a, tc.wantWrite, tc.wantShell, tc.wantApprove)
		}
	}
}

func TestWebSearchParsersAndWebFetchOrchestratorWhitelist(t *testing.T) {
	// 1. Bing HTML fallback parser
	bingHTML := `<ul><li class="b_algo"><h2><a href="https://example.com/release">Milo <b>v2.36</b> Released</a></h2><p>Fast multi-platform AI companion.</p></li></ul>`
	bingItems := parseBingSearchHTML(bingHTML, 5)
	if len(bingItems) != 1 || bingItems[0].URL != "https://example.com/release" || !strings.Contains(bingItems[0].Title, "v2.36") {
		t.Fatalf("unexpected Bing parsed items: %+v", bingItems)
	}

	// 2. HN Algolia JSON fallback parser
	hnJSON := `{"hits":[{"title":"Show HN: Tailcat P2P","url":"https://github.com/tailscale/tailcat","objectID":"12345","points":420,"num_comments":88,"created_at":"2026-12-03T10:00:00Z"}]}`
	hnItems := parseHNAlgoliaSearchJSON(hnJSON, 5)
	if len(hnItems) != 1 || hnItems[0].URL != "https://github.com/tailscale/tailcat" || !strings.Contains(hnItems[0].Snippet, "420 pts") {
		t.Fatalf("unexpected HN parsed items: %+v", hnItems)
	}
	formatted := formatWebSearchItems(hnItems, 5)
	if !strings.Contains(formatted, "https://github.com/tailscale/tailcat") {
		t.Fatalf("unexpected formatted search output: %s", formatted)
	}

	// 3. mcp_milo_web_fetch is whitelisted as read-only Milo orchestrator tool.
	if !isMiloOrchestratorTool("mcp_milo_web_fetch") {
		t.Fatalf("expected mcp_milo_web_fetch in isMiloOrchestratorTool whitelist")
	}
	if allow, _, _ := decideAgyToolPermission("READ_ONLY", true, "mcp_milo_web_fetch", "other"); !allow {
		t.Fatalf("expected READ_ONLY/planMode to allow mcp_milo_web_fetch")
	}
}
