package providers

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestStreamProviderErrorRetainsPartialTextAndStops(t *testing.T) {
	for _, tc := range []struct{ name, first string }{
		{"OpenAI", `{"choices":[{"delta":{"content":"first"}}]}`},
		{"Claude", `{"type":"content_block_delta","delta":{"type":"text_delta","text":"first"}}`},
		{"Antigravity", `{"candidates":[{"content":{"parts":[{"text":"first"}]}}]}`},
	} {
		t.Run(tc.name, func(t *testing.T) {
			srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				w.Header().Set("Content-Type", "text/event-stream")
				fmt.Fprintf(w, "data: %s\n\ndata: {\"error\":{\"message\":\"private detail\"}}\n\ndata: %s\n\n", tc.first, tc.first)
			}))
			defer srv.Close()
			req := TurnRequest{Provider: tc.name, Prompt: "test"}
			var res TurnResult
			switch tc.name {
			case "OpenAI":
				res = runOpenAICompatSSE(context.Background(), srv.URL, "key", "model", req, StreamCallbacks{}, false)
			case "Claude":
				res = runAnthropicSSE(context.Background(), srv.URL, "key", "model", req, StreamCallbacks{})
			default:
				old := getRuntimeSecret("Antigravity")
				SetRuntimeSecrets(map[string]SecretConfig{"Antigravity": {APIKey: "key", BaseURL: srv.URL}})
				defer SetRuntimeSecrets(map[string]SecretConfig{"Antigravity": old})
				res = runGeminiHTTP(context.Background(), "key", "gemini-2.5-pro", req, StreamCallbacks{})
			}
			if res.Error == nil || res.FullText != "first" || strings.Contains(res.Error.Error(), "private detail") {
				t.Fatalf("partial=%q error=%v", res.FullText, res.Error)
			}
		})
	}
}

func TestStreamIgnoresNullOrEmptyErrorAndDetectsRawJSONErrorBody(t *testing.T) {
	t.Run("benign null/empty error fields do not fail stream", func(t *testing.T) {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "text/event-stream")
			fmt.Fprint(w, "data: {\"error\":null,\"choices\":[{\"delta\":{\"content\":\"hel\"}}]}\n\n")
			fmt.Fprint(w, "data: {\"error\":\"\",\"choices\":[{\"delta\":{\"content\":\"lo\"}}]}\n\n")
			fmt.Fprint(w, "data: {\"error\":false,\"choices\":[{\"delta\":{\"content\":\"!\"}}]}\n\n")
			fmt.Fprint(w, "data: [DONE]\n\n")
		}))
		defer srv.Close()
		res := runOpenAICompatSSE(context.Background(), srv.URL, "key", "model", TurnRequest{Provider: "OpenAI", Prompt: "hi"}, StreamCallbacks{}, false)
		if res.Error != nil || res.FullText != "hello!" {
			t.Fatalf("expected clean hello!, got partial=%q err=%v", res.FullText, res.Error)
		}
	})

	t.Run("raw HTTP 200 JSON error without data prefix fails stream", func(t *testing.T) {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "application/json")
			fmt.Fprint(w, "{\"error\":{\"message\":\"secret token detail\"}}\n")
		}))
		defer srv.Close()
		res := runOpenAICompatSSE(context.Background(), srv.URL, "key", "model", TurnRequest{Provider: "OpenAI", Prompt: "hi"}, StreamCallbacks{}, false)
		if res.Error == nil || strings.Contains(res.Error.Error(), "secret token detail") {
			t.Fatalf("expected generic error, got partial=%q err=%v", res.FullText, res.Error)
		}
	})

	t.Run("RunTurn retains partial text on mid-stream error", func(t *testing.T) {
		srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "text/event-stream")
			fmt.Fprint(w, "data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n")
			fmt.Fprint(w, "data: {\"error\":{\"message\":\"upstream reset\"}}\n\n")
		}))
		defer srv.Close()
		old := getRuntimeSecret("Custom")
		SetRuntimeSecrets(map[string]SecretConfig{"Custom": {APIKey: "key", BaseURL: srv.URL, CustomModels: []string{"m"}}})
		defer SetRuntimeSecrets(map[string]SecretConfig{"Custom": old})
		res := RunTurn(context.Background(), TurnRequest{Provider: "Custom", Model: "m", Prompt: "hi"}, StreamCallbacks{})
		if res.Error == nil || res.FullText != "partial" {
			t.Fatalf("RunTurn must preserve partial text and error, got full=%q err=%v", res.FullText, res.Error)
		}
	})
}
