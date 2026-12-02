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
