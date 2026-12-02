package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestMCPOrchestratorProtocolAndParallelDelegation(t *testing.T) {
	var inFlight atomic.Int32
	var maxInFlight atomic.Int32
	gate := make(chan struct{})
	var arrived atomic.Int32

	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer secret-tok" {
			http.Error(w, "unauthorized", http.StatusUnauthorized)
			return
		}
		switch r.URL.Path {
		case "/v1/orchestrator/models":
			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok": true,
				"models": []map[string]any{
					{"provider": "ChatGPT", "name": "GPT-6.2-Sol", "slug": "gpt-6.2-sol"},
					{"provider": "Antigravity", "name": "Gemini 4 Hydrogen", "slug": "gemini-4-hydrogen"},
				},
			})
		case "/v1/orchestrator/delegate":
			cur := inFlight.Add(1)
			for {
				prev := maxInFlight.Load()
				if cur <= prev || maxInFlight.CompareAndSwap(prev, cur) {
					break
				}
			}
			defer inFlight.Add(-1)

			var req struct {
				ParentSessionID string `json:"parentSessionId"`
				Model           string `json:"model"`
				Prompt          string `json:"prompt"`
			}
			_ = json.NewDecoder(r.Body).Decode(&req)

			// Wait briefly for both concurrent calls to arrive simultaneously.
			if arrived.Add(1) == 2 {
				close(gate)
			} else {
				select {
				case <-gate:
				case <-time.After(1500 * time.Millisecond):
				}
			}

			_ = json.NewEncoder(w).Encode(map[string]any{
				"ok": true,
				"subagent": map[string]any{
					"subagentId":    "sa_" + req.Model,
					"title":         req.Model,
					"provider":      "Test",
					"model":         req.Model,
					"status":        "NEEDS_REVIEW",
					"durationLabel": "0.5s",
					"output":        "Done: " + req.Model + " -> " + req.Prompt,
				},
			})
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	inputLines := []string{
		`{"jsonrpc":"2.0","id":1,"method":"server/discover","params":{}}`,
		`{"jsonrpc":"2.0","id":2,"method":"initialize","params":{"protocolVersion":"2025-11-25"}}`,
		`{"jsonrpc":"2.0","method":"notifications/initialized","params":{}}`,
		`{"jsonrpc":"2.0","id":3,"method":"tools/list","params":{}}`,
		`{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"list_models","arguments":{}}}`,
		`{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"delegate_subagent","arguments":{"model":"gpt6.2sol","prompt":"check news"}}}`,
		`{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"delegate_subagent","arguments":{"model":"hydrogen","prompt":"check news"}}}`,
	}

	pr, pw := ioPipeForTest()
	var outBuf bytes.Buffer
	var outMu sync.Mutex
	safeOut := &syncWriter{w: &outBuf, mu: &outMu}

	done := make(chan struct{})
	go func() {
		defer close(done)
		serveMCPOrchestrator(context.Background(), pr, safeOut, mcpOrchestratorConfig{
			DaemonURL:       srv.URL,
			AuthToken:       "secret-tok",
			ParentSessionID: "parent_1",
		})
	}()

	for _, ln := range inputLines {
		_, _ = pw.Write([]byte(ln + "\n"))
	}

	// Wait until all 6 responses (ids 1..6) arrive before closing stdin (since closing stdin cancels in-flight calls).
	deadline := time.Now().Add(4 * time.Second)
	for time.Now().Before(deadline) {
		outMu.Lock()
		n := strings.Count(outBuf.String(), "\n")
		outMu.Unlock()
		if n >= 6 {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	_ = pw.Close()
	<-done

	if maxInFlight.Load() < 2 {
		t.Fatalf("expected 2 parallel delegate_subagent HTTP calls in flight concurrently, maxInFlight=%d", maxInFlight.Load())
	}

	byID := map[int]map[string]any{}
	sc := bufio.NewScanner(bytes.NewReader(outBuf.Bytes()))
	for sc.Scan() {
		var resp map[string]any
		if err := json.Unmarshal(sc.Bytes(), &resp); err != nil {
			t.Fatalf("invalid JSON-RPC response line %q: %v", sc.Text(), err)
		}
		if idf, ok := resp["id"].(float64); ok {
			byID[int(idf)] = resp
		}
	}

	for _, wantID := range []int{1, 2, 3, 4, 5, 6} {
		if _, ok := byID[wantID]; !ok {
			t.Fatalf("missing response for id=%d; raw output:\n%s", wantID, outBuf.String())
		}
	}
	// Verify tools/list advertises delegate_subagent and list_models
	rawTools, _ := json.Marshal(byID[3]["result"])
	if !strings.Contains(string(rawTools), "delegate_subagent") || !strings.Contains(string(rawTools), "list_models") {
		t.Fatalf("unexpected tools/list result: %s", string(rawTools))
	}
	// Verify list_models returned both models
	rawModels, _ := json.Marshal(byID[4]["result"])
	if !strings.Contains(string(rawModels), "GPT-6.2-Sol") || !strings.Contains(string(rawModels), "Gemini 4 Hydrogen") {
		t.Fatalf("unexpected list_models result: %s", string(rawModels))
	}
	// Verify both parallel delegate_subagent responses returned their outputs
	rawD1, _ := json.Marshal(byID[5]["result"])
	rawD2, _ := json.Marshal(byID[6]["result"])
	if !strings.Contains(string(rawD1), "Done: gpt6.2sol") || !strings.Contains(string(rawD2), "Done: hydrogen") {
		t.Fatalf("unexpected delegate responses: d1=%s d2=%s", string(rawD1), string(rawD2))
	}
}

func TestMCPOrchestratorWorkerRoleRestrictsTools(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/v1/orchestrator/blackboard":
			_ = json.NewEncoder(w).Encode(map[string]any{"ok": true, "entry": map[string]any{"key": "k1", "version": 1}})
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	pr, pw := ioPipeForTest()
	var outBuf bytes.Buffer
	var outMu sync.Mutex
	safeOut := &syncWriter{w: &outBuf, mu: &outMu}

	done := make(chan struct{})
	go func() {
		defer close(done)
		serveMCPOrchestrator(context.Background(), pr, safeOut, mcpOrchestratorConfig{
			DaemonURL:       srv.URL,
			AuthToken:       "tok",
			ParentSessionID: "parent_1",
			SubagentID:      "sa_1",
			Role:            "worker",
		})
	}()

	for _, ln := range []string{
		`{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}`,
		`{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"delegate_subagent","arguments":{"model":"gpt6.2sol","prompt":"recurse"}}}`,
		`{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"blackboard_put","arguments":{"key":"k1","value":"found"}}}`,
	} {
		_, _ = pw.Write([]byte(ln + "\n"))
	}

	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		outMu.Lock()
		n := strings.Count(outBuf.String(), "\n")
		outMu.Unlock()
		if n >= 3 {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	_ = pw.Close()
	<-done

	out := outBuf.String()
	if strings.Contains(out, `"name":"delegate_subagent"`) {
		t.Fatalf("worker role must not advertise delegate_subagent: %s", out)
	}
	if !strings.Contains(out, "not permitted for worker subagent") {
		t.Fatalf("worker role must reject delegate_subagent call: %s", out)
	}
	if !strings.Contains(out, `\"key\":\"k1\"`) {
		t.Fatalf("worker role should succeed on blackboard_put: %s", out)
	}
}

type syncWriter struct {
	mu *sync.Mutex
	w  *bytes.Buffer
}

func (s *syncWriter) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.w.Write(p)
}

func ioPipeForTest() (*bytesPipeReader, *bytesPipeWriter) {
	ch := make(chan []byte, 32)
	return &bytesPipeReader{ch: ch}, &bytesPipeWriter{ch: ch}
}

type bytesPipeReader struct {
	ch  chan []byte
	cur []byte
}

func (r *bytesPipeReader) Read(p []byte) (int, error) {
	for len(r.cur) == 0 {
		b, ok := <-r.ch
		if !ok {
			return 0, context.Canceled
		}
		r.cur = b
	}
	n := copy(p, r.cur)
	r.cur = r.cur[n:]
	return n, nil
}

type bytesPipeWriter struct {
	ch chan []byte
}

func (w *bytesPipeWriter) Write(p []byte) (int, error) {
	cp := append([]byte(nil), p...)
	w.ch <- cp
	return len(p), nil
}

func (w *bytesPipeWriter) Close() error {
	close(w.ch)
	return nil
}
