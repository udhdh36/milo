package main

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestMCPOrchestratorBotRoleProxy(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/v1/orchestrator/bot/tools":
			if r.URL.Query().Get("botId") != "bot_chief" {
				t.Errorf("expected botId=bot_chief, got %q", r.URL.Query().Get("botId"))
			}
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok": true,
				"tools": []map[string]any{
					{
						"name":        "memory_upsert",
						"description": "Update Bot MEMORY.md",
						"parameters":  map[string]any{"type": "object", "properties": map[string]any{"content": map[string]any{"type": "string"}}},
					},
					{
						"name":        "ask_teammate",
						"description": "Delegate task to peer bot",
						"parameters":  map[string]any{"type": "object", "properties": map[string]any{"teammate": map[string]any{"type": "string"}}},
					},
				},
			})
		case "/v1/orchestrator/bot/tools/call":
			var req struct {
				BotID string         `json:"botId"`
				Name  string         `json:"name"`
				Args  map[string]any `json:"arguments"`
			}
			_ = json.NewDecoder(r.Body).Decode(&req)
			if req.BotID != "bot_chief" || req.Name != "memory_upsert" {
				t.Errorf("unexpected tool call body: %+v", req)
			}
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok":     true,
				"output": "已写入长期记忆",
			})
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer srv.Close()

	lines := []string{
		`{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}`,
		`{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}`,
		`{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"memory_upsert","arguments":{"content":"先给结论"}}}`,
	}

	pr, pw := ioPipeForTest()
	var out bytes.Buffer
	var outMu sync.Mutex
	safeOut := &syncWriter{w: &out, mu: &outMu}

	done := make(chan struct{})
	go func() {
		defer close(done)
		serveMCPOrchestrator(context.Background(), pr, safeOut, mcpOrchestratorConfig{
			DaemonURL: srv.URL,
			AuthToken: "tok_test",
			Role:      "bot",
			BotID:     "bot_chief",
			BotConvID: "bconv_chief_main",
		})
	}()

	for _, ln := range lines {
		_, _ = pw.Write([]byte(ln + "\n"))
	}
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		outMu.Lock()
		n := strings.Count(out.String(), "\n")
		outMu.Unlock()
		if n >= 3 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	_ = pw.Close()
	<-done

	got := out.String()
	if !strings.Contains(got, `"name":"memory_upsert"`) || !strings.Contains(got, `"name":"ask_teammate"`) {
		t.Fatalf("expected bot tools advertised in tools/list, got:\n%s", got)
	}
	if !strings.Contains(got, "已写入长期记忆") {
		t.Fatalf("expected proxied bot tool result, got:\n%s", got)
	}
}

func TestMCPOrchestratorBotRoleForwardsAllowedTools(t *testing.T) {
	var seenQueryAllowed string
	var seenBodyAllowed []string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/v1/orchestrator/bot/tools":
			seenQueryAllowed = r.URL.Query().Get("allowedTools")
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok": true,
				"tools": []map[string]any{
					{"name": "memory_search", "description": "Search", "parameters": map[string]any{"type": "object"}},
				},
			})
		case "/v1/orchestrator/bot/tools/call":
			var req struct {
				AllowedTools []string `json:"allowedTools"`
			}
			_ = json.NewDecoder(r.Body).Decode(&req)
			seenBodyAllowed = req.AllowedTools
			_ = json.NewEncoder(w).Encode(map[string]any{"ok": true, "output": "ok"})
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer srv.Close()

	pr, pw := ioPipeForTest()
	var out bytes.Buffer
	var outMu sync.Mutex
	safeOut := &syncWriter{w: &out, mu: &outMu}

	done := make(chan struct{})
	go func() {
		defer close(done)
		serveMCPOrchestrator(context.Background(), pr, safeOut, mcpOrchestratorConfig{
			DaemonURL:       srv.URL,
			AuthToken:       "tok_test",
			Role:            "bot",
			BotID:           "bot_chief",
			BotConvID:       "bconv_chief_main",
			BotAllowedTools: []string{"memory_search", "web_search"},
		})
	}()

	for _, ln := range []string{
		`{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}`,
		`{"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}`,
		`{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"memory_search","arguments":{"query":"x"}}}`,
	} {
		_, _ = pw.Write([]byte(ln + "\n"))
	}
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		outMu.Lock()
		n := strings.Count(out.String(), "\n")
		outMu.Unlock()
		if n >= 3 {
			break
		}
		time.Sleep(10 * time.Millisecond)
	}
	_ = pw.Close()
	<-done

	if seenQueryAllowed != "memory_search,web_search" {
		t.Fatalf("expected allowedTools query param forwarded, got %q", seenQueryAllowed)
	}
	if len(seenBodyAllowed) != 2 || seenBodyAllowed[0] != "memory_search" || seenBodyAllowed[1] != "web_search" {
		t.Fatalf("expected allowedTools body field forwarded, got %+v", seenBodyAllowed)
	}
}
