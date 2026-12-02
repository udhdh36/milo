package orchestrator

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func TestResolveOrchestratorModelFuzzy(t *testing.T) {
	models := []OrchestratorModelInfo{
		{Provider: "ChatGPT", Name: "GPT-6.2-Sol", Slug: "gpt-6.2-sol", Tag: "默认主力"},
		{Provider: "ChatGPT", Name: "GPT-6.2-Astra", Slug: "gpt-6.2-astra"},
		{Provider: "Antigravity", Name: "Gemini 4 Neon", Slug: "gemini-4-neon", Tag: "默认主力"},
		{Provider: "Antigravity", Name: "Gemini 4 Carbon", Slug: "gemini-4-carbon"},
		{Provider: "Antigravity", Name: "Gemini 4 Hydrogen", Slug: "gemini-4-hydrogen", Tag: "旗舰多模态"},
		{Provider: "Antigravity", Name: "Orchestrator (Neon)", Slug: "gemini-pro-orchestrator-neon"},
		{Provider: "Antigravity", Name: "Claude Opus 5.5", Slug: "claude-opus-5-5"},
		{Provider: "OpenCode", Name: "DeepSeek V4.1 Flash", Slug: "opencode/deepseek-v4.1-flash-free"},
	}

	cases := []struct {
		reqProv   string
		reqModel  string
		wantProv  string
		wantModel string
	}{
		{"", "gpt6.2sol", "ChatGPT", "GPT-6.2-Sol"},
		{"", "GPT-6.2-Sol", "ChatGPT", "GPT-6.2-Sol"},
		{"codex", "6.2 sol", "ChatGPT", "GPT-6.2-Sol"},
		{"", "hydrogen", "Antigravity", "Gemini 4 Hydrogen"},
		{"", "Gemini 4 Hydrogen", "Antigravity", "Gemini 4 Hydrogen"},
		{"", "neon", "Antigravity", "Gemini 4 Neon"},
		{"", "orchestrator neon", "Antigravity", "Orchestrator (Neon)"},
		{"Claude", "Claude Opus 5.5", "Antigravity", "Claude Opus 5.5"},
		{"", "deepseek", "OpenCode", "DeepSeek V4.1 Flash"},
		{"ChatGPT", "", "ChatGPT", "GPT-6.2-Sol"},
	}
	for _, tc := range cases {
		got, err := ResolveOrchestratorModel(models, tc.reqProv, tc.reqModel)
		if err != nil {
			t.Fatalf("ResolveOrchestratorModel(%q, %q) failed: %v", tc.reqProv, tc.reqModel, err)
		}
		if got.Provider != tc.wantProv || got.Name != tc.wantModel {
			t.Errorf("ResolveOrchestratorModel(%q, %q) = %s/%s, want %s/%s",
				tc.reqProv, tc.reqModel, got.Provider, got.Name, tc.wantProv, tc.wantModel)
		}
	}

	if _, err := ResolveOrchestratorModel(models, "", "nonexistent-model-xyz"); err == nil {
		t.Fatal("expected error for unknown model")
	} else if !strings.Contains(err.Error(), "GPT-6.2-Sol") || !strings.Contains(err.Error(), "Gemini 4 Hydrogen") {
		t.Fatalf("expected error to list available models, got: %v", err)
	}
}

func TestClampSubagentPermissionNeverEscalates(t *testing.T) {
	if perm, plan, _, useWT := clampSubagentPermission("READ_ONLY", false, "worktree"); perm != "READ_ONLY" || !plan || useWT {
		t.Fatalf("READ_ONLY parent must force read-only child, got perm=%s plan=%v wt=%v", perm, plan, useWT)
	}
	if perm, plan, _, useWT := clampSubagentPermission("FULL_ACCESS", true, "local"); perm != "READ_ONLY" || !plan || useWT {
		t.Fatalf("PlanMode parent must force read-only child, got perm=%s plan=%v wt=%v", perm, plan, useWT)
	}
	if perm, plan, _, _ := clampSubagentPermission("AUTO_EDIT", false, "local"); perm != "AUTO_EDIT" || plan {
		t.Fatalf("AUTO_EDIT parent must stay AUTO_EDIT, got perm=%s plan=%v", perm, plan)
	}
	if perm, plan, _, useWT := clampSubagentPermission("APPROVAL", false, "worktree"); perm != "APPROVAL" || plan || !useWT {
		t.Fatalf("APPROVAL parent must keep APPROVAL with worktree, got perm=%s plan=%v wt=%v", perm, plan, useWT)
	}
}

func TestDelegateSubagentLifecycleAndCancellation(t *testing.T) {
	blockCh := make(chan struct{})
	mockLLM := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Model    string `json:"model"`
			Messages []struct {
				Content string `json:"content"`
			} `json:"messages"`
		}
		_ = json.NewDecoder(r.Body).Decode(&body)
		for _, m := range body.Messages {
			if strings.Contains(m.Content, "BLOCK_FOREVER") {
				select {
				case <-blockCh:
				case <-r.Context().Done():
					return
				}
			}
		}
		w.Header().Set("Content-Type", "text/event-stream")
		flusher, _ := w.(http.Flusher)
		chunk := map[string]any{
			"choices": []map[string]any{
				{"delta": map[string]any{"content": "Report from " + body.Model}},
			},
		}
		b, _ := json.Marshal(chunk)
		_, _ = fmt.Fprintf(w, "data: %s\n\ndata: [DONE]\n\n", b)
		if flusher != nil {
			flusher.Flush()
		}
	}))
	defer func() {
		close(blockCh)
		mockLLM.Close()
	}()

	st, err := store.New(t.TempDir(), 18789, "")
	if err != nil {
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	providers.SetRuntimeSecrets(map[string]providers.SecretConfig{
		"Custom": {APIKey: "test-key", BaseURL: mockLLM.URL},
	})
	defer providers.SetRuntimeSecrets(nil)

	parentID := "sess_parent_1"
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.ProviderSubscriptions = []proto.ProviderSubscription{
			{Provider: "Custom", IsEnabled: true, Installed: true, Authenticated: true},
			{Provider: "Claude", IsEnabled: false, Installed: false, Authenticated: false},
		}
		d.ModelCatalog = []proto.ModelOption{
			{Provider: "Custom", Name: "GPT-6.2-Sol", Slug: "gpt-6.2-sol", DefaultEffort: "MEDIUM", SupportedEfforts: []string{"LOW", "MEDIUM", "HIGH"}},
			{Provider: "Custom", Name: "Gemini 4 Hydrogen", Slug: "gemini-4-hydrogen", DefaultEffort: "MEDIUM", SupportedEfforts: []string{"LOW", "MEDIUM", "HIGH"}},
			{Provider: "Claude", Name: "Claude Opus 4.6", Slug: "claude-opus-4-6"},
		}
		d.Sessions = []proto.ChatSession{
			{
				ID:           parentID,
				Title:        "Parent Session",
				ProviderName: "Custom",
				ModelName:    "Gemini 4 Neon",
				Permission:   "AUTO_EDIT",
			},
		}
		return proto.DeltaPatch{}
	})

	// 1. Synchronous delegation with fuzzy shorthand "gpt6.2sol"
	res, err := eng.DelegateSubagent(context.Background(), DelegateSubagentRequest{
		ParentSessionID: parentID,
		Title:           "GPT-6.2-Sol 调研",
		Role:            "对比调研",
		Model:           "gpt6.2sol",
		Prompt:          "Analyze the news",
	})
	if err != nil {
		t.Fatalf("DelegateSubagent failed: %v", err)
	}
	if res.Status != "NEEDS_REVIEW" {
		t.Fatalf("expected NEEDS_REVIEW, got %q (err=%q)", res.Status, res.Error)
	}
	if res.Model != "GPT-6.2-Sol" || res.Provider != "Custom" {
		t.Fatalf("unexpected model resolution: %+v", res)
	}
	if !strings.Contains(res.Output, "Report from") {
		t.Fatalf("expected streamed output, got %q", res.Output)
	}

	// Verify child session exists in store with ParentSessionID and inherited permission
	childSess, ok := eng.lookupSession(res.SubagentID)
	if !ok {
		t.Fatalf("child session %s missing from store", res.SubagentID)
	}
	if childSess.ParentSessionID == nil || *childSess.ParentSessionID != parentID {
		t.Fatalf("child ParentSessionID mismatch: %+v", childSess.ParentSessionID)
	}
	if childSess.Permission != "AUTO_EDIT" {
		t.Fatalf("expected inherited AUTO_EDIT permission, got %q", childSess.Permission)
	}
	if eng.miloMCPConfigForSession(childSess) != nil {
		t.Fatal("child subagent session must never receive MiloMCP config")
	}

	// 2. Nested delegation from a child session must be rejected
	if _, err := eng.DelegateSubagent(context.Background(), DelegateSubagentRequest{
		ParentSessionID: res.SubagentID,
		Model:           "hydrogen",
		Prompt:          "Recursive attempt",
	}); err == nil {
		t.Fatal("expected nested delegation to be rejected")
	}

	// 3. Disabled provider model must be rejected
	if _, err := eng.DelegateSubagent(context.Background(), DelegateSubagentRequest{
		ParentSessionID: parentID,
		Model:           "Claude Opus 4.6",
		Prompt:          "Disabled provider attempt",
	}); err == nil {
		t.Fatal("expected disabled provider model to be rejected")
	}

	// 4. Async launch + StopChat(parentID) cancels running delegated child cleanly
	waitFalse := false
	asyncRes, err := eng.DelegateSubagent(context.Background(), DelegateSubagentRequest{
		ParentSessionID: parentID,
		Title:           "Hydrogen 调研",
		Model:           "hydrogen",
		Prompt:          "BLOCK_FOREVER",
		Wait:            &waitFalse,
	})
	if err != nil {
		t.Fatalf("async DelegateSubagent failed: %v", err)
	}
	if asyncRes.Status != "RUNNING" || asyncRes.Model != "Gemini 4 Hydrogen" {
		t.Fatalf("unexpected async result: %+v", asyncRes)
	}

	eng.StopChat(parentID)

	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		stRes, err := eng.GetDelegatedSubagentStatus(parentID, asyncRes.SubagentID)
		if err == nil && stRes.Status != "RUNNING" {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	finalSt, err := eng.GetDelegatedSubagentStatus(parentID, asyncRes.SubagentID)
	if err != nil {
		t.Fatalf("GetDelegatedSubagentStatus failed: %v", err)
	}
	if finalSt.Status == "RUNNING" {
		t.Fatalf("expected StopChat(parent) to stop delegated child, still RUNNING")
	}

	// 5. Verify system prompt includes MCP orchestration guidance for root sessions only
	eng.SetMiloCLIBin("/usr/local/bin/milo")
	rootSess, _ := eng.lookupSession(parentID)
	rootMCP := eng.miloMCPConfigForSession(rootSess)
	if rootMCP == nil {
		t.Fatal("expected root session to receive MiloMCP config")
	}
	rootPrompt := eng.buildChatSystemPrompt(rootSess, "", nil, rootMCP)
	if !strings.Contains(rootPrompt, "delegate_subagent") || !strings.Contains(rootPrompt, "GPT-6.2-Sol") {
		t.Fatalf("expected root system prompt to advertise delegate_subagent and enabled models, got:\n%s", rootPrompt)
	}
	childPrompt := eng.buildChatSystemPrompt(childSess, "", nil, nil)
	if strings.Contains(childPrompt, "delegate_subagent") {
		t.Fatalf("child prompt must not advertise delegate_subagent, got:\n%s", childPrompt)
	}

	// 6. Batch delegation launches both models in parallel and returns both outputs
	batchRes, err := eng.DelegateSubagentsBatch(context.Background(), DelegateSubagentsBatchRequest{
		ParentSessionID: parentID,
		Tasks: []DelegateSubagentRequest{
			{Title: "Sol", Model: "gpt6.2sol", Prompt: "task A"},
			{Title: "Hydrogen", Model: "hydrogen", Prompt: "task B"},
		},
	})
	if err != nil {
		t.Fatalf("DelegateSubagentsBatch failed: %v", err)
	}
	if len(batchRes) != 2 || batchRes[0].Model != "GPT-6.2-Sol" || batchRes[1].Model != "Gemini 4 Hydrogen" {
		t.Fatalf("unexpected batch results: %+v", batchRes)
	}
	if batchRes[0].Status != "NEEDS_REVIEW" || batchRes[1].Status != "NEEDS_REVIEW" {
		t.Fatalf("expected both batch subagents NEEDS_REVIEW, got %+v", batchRes)
	}
}
