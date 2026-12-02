package server

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"milo.nexusai/daemon/internal/orchestrator"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
)

func TestOrchestratorHTTPAuthAndModels(t *testing.T) {
	st, err := store.New(t.TempDir(), 18790, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.ProviderSubscriptions = []proto.ProviderSubscription{
			{Provider: "ChatGPT", IsEnabled: true, Installed: true, Authenticated: true},
			{Provider: "Antigravity", IsEnabled: true, Installed: true, Authenticated: true},
			{Provider: "Claude", IsEnabled: false, Installed: false, Authenticated: false},
		}
		d.ModelCatalog = []proto.ModelOption{
			{Provider: "ChatGPT", Name: "GPT-6.2-Sol", Slug: "gpt-6.2-sol"},
			{Provider: "Antigravity", Name: "Gemini 4 Hydrogen", Slug: "gemini-4-hydrogen"},
			{Provider: "Claude", Name: "Claude Opus 4.6", Slug: "claude-opus-4-6"},
		}
		return proto.DeltaPatch{}
	})
	eng := orchestrator.New(st)
	srv := New(st, eng, nil)
	h := srv.Handler()

	// 1. Reject missing auth token
	req := httptest.NewRequest(http.MethodGet, "http://127.0.0.1:18790/v1/orchestrator/models", nil)
	req.RemoteAddr = "127.0.0.1:54321"
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 without token, got %d", rec.Code)
	}

	// 2. Reject Origin header even with valid token (anti-CSWSH/CSRF)
	req2 := httptest.NewRequest(http.MethodGet, "http://127.0.0.1:18790/v1/orchestrator/models", nil)
	req2.RemoteAddr = "127.0.0.1:54321"
	req2.Header.Set("Authorization", "Bearer "+st.LocalAuthToken())
	req2.Header.Set("Origin", "https://evil.example")
	rec2 := httptest.NewRecorder()
	h.ServeHTTP(rec2, req2)
	if rec2.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 with Origin header, got %d", rec2.Code)
	}

	// 3. Accept valid loopback token and return only enabled models
	req3 := httptest.NewRequest(http.MethodGet, "http://127.0.0.1:18790/v1/orchestrator/models", nil)
	req3.RemoteAddr = "127.0.0.1:54321"
	req3.Header.Set("Authorization", "Bearer "+st.LocalAuthToken())
	rec3 := httptest.NewRecorder()
	h.ServeHTTP(rec3, req3)
	if rec3.Code != http.StatusOK {
		t.Fatalf("expected 200 with valid loopback token, got %d (%s)", rec3.Code, rec3.Body.String())
	}
	var payload struct {
		OK     bool                                 `json:"ok"`
		Models []orchestrator.OrchestratorModelInfo `json:"models"`
	}
	if err := json.Unmarshal(rec3.Body.Bytes(), &payload); err != nil {
		t.Fatalf("decode models response: %v", err)
	}
	if !payload.OK || len(payload.Models) != 2 {
		t.Fatalf("expected 2 enabled models, got %+v", payload)
	}

	// 4. Reject unauthenticated POST /v1/orchestrator/delegate
	req4 := httptest.NewRequest(http.MethodPost, "http://127.0.0.1:18790/v1/orchestrator/delegate", bytes.NewBufferString(`{"parentSessionId":"p1","model":"gpt6.2sol","prompt":"hi"}`))
	req4.RemoteAddr = "127.0.0.1:54321"
	rec4 := httptest.NewRecorder()
	h.ServeHTTP(rec4, req4)
	if rec4.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401 on delegate without token, got %d", rec4.Code)
	}

	// 5. UDS handler still enforces Bearer token AND rejects Origin headers
	udsH := srv.OrchestratorUDSHandler()
	req5 := httptest.NewRequest(http.MethodGet, "http://milo.local/v1/orchestrator/profiles", nil)
	rec5 := httptest.NewRecorder()
	udsH.ServeHTTP(rec5, req5)
	if rec5.Code != http.StatusUnauthorized {
		t.Fatalf("expected UDS 401 without token, got %d", rec5.Code)
	}
	req6 := httptest.NewRequest(http.MethodGet, "http://milo.local/v1/orchestrator/profiles", nil)
	req6.Header.Set("Authorization", "Bearer "+st.LocalAuthToken())
	req6.Header.Set("Origin", "https://evil.example")
	rec6 := httptest.NewRecorder()
	udsH.ServeHTTP(rec6, req6)
	if rec6.Code != http.StatusUnauthorized {
		t.Fatalf("expected UDS 401 with Origin header, got %d", rec6.Code)
	}
	req7 := httptest.NewRequest(http.MethodGet, "http://milo.local/v1/orchestrator/profiles", nil)
	req7.Header.Set("Authorization", "Bearer "+st.LocalAuthToken())
	rec7 := httptest.NewRecorder()
	udsH.ServeHTTP(rec7, req7)
	if rec7.Code != http.StatusOK {
		t.Fatalf("expected UDS 200 with valid token, got %d (%s)", rec7.Code, rec7.Body.String())
	}
}
