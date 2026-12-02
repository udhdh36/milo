package orchestrator

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/providers"
	"milo.nexusai/daemon/internal/store"
)

func setupV3MockEnv(t *testing.T, handler http.HandlerFunc) (*store.Store, *Engine, func()) {
	t.Helper()
	srv := httptest.NewServer(handler)
	st, err := store.New(t.TempDir(), 18801, "")
	if err != nil {
		srv.Close()
		t.Fatalf("store.New: %v", err)
	}
	eng := New(st)
	providers.SetRuntimeSecrets(map[string]providers.SecretConfig{
		"Custom": {APIKey: "test-key", BaseURL: srv.URL},
	})
	st.MutateAndEmit("seed", func(d *store.DiskState) proto.DeltaPatch {
		d.ProviderSubscriptions = []proto.ProviderSubscription{
			{Provider: "Custom", IsEnabled: true, Installed: true, Authenticated: true},
		}
		d.ModelCatalog = []proto.ModelOption{
			{Provider: "Custom", Name: "GPT-6.2-Sol", Slug: "gpt-6.2-sol", DefaultEffort: "MEDIUM", SupportedEfforts: []string{"LOW", "MEDIUM", "HIGH"}},
			{Provider: "Custom", Name: "Gemini 4 Hydrogen", Slug: "gemini-4-hydrogen", DefaultEffort: "MEDIUM", SupportedEfforts: []string{"LOW", "MEDIUM", "HIGH"}},
			{Provider: "Custom", Name: "Claude Exhausted", Slug: "claude-exhausted", Tag: "周额度 0%", DefaultEffort: "MEDIUM"},
		}
		d.Sessions = []proto.ChatSession{
			{
				ID:           "p_v3",
				Title:        "Root V3",
				ProviderName: "Custom",
				ModelName:    "GPT-6.2-Sol",
				Permission:   "AUTO_EDIT",
			},
		}
		return proto.DeltaPatch{}
	})
	return st, eng, func() {
		providers.SetRuntimeSecrets(nil)
		srv.Close()
	}
}

func writeSSEText(w http.ResponseWriter, text string) {
	w.Header().Set("Content-Type", "text/event-stream")
	flusher, _ := w.(http.Flusher)
	chunk := map[string]any{
		"choices": []map[string]any{
			{"delta": map[string]any{"content": text}},
		},
	}
	b, _ := json.Marshal(chunk)
	_, _ = fmt.Fprintf(w, "data: %s\n\ndata: [DONE]\n\n", b)
	if flusher != nil {
		flusher.Flush()
	}
}

func TestV3AsyncWakeupBarrierAndMultiTurnDebate(t *testing.T) {
	var callCount atomic.Int32
	_, eng, cleanup := setupV3MockEnv(t, func(w http.ResponseWriter, r *http.Request) {
		n := callCount.Add(1)
		var body struct {
			Model    string `json:"model"`
			Messages []struct {
				Role    string `json:"role"`
				Content string `json:"content"`
			} `json:"messages"`
		}
		_ = json.NewDecoder(r.Body).Decode(&body)
		last := ""
		if len(body.Messages) > 0 {
			last = body.Messages[len(body.Messages)-1].Content
		}
		switch {
		case strings.Contains(last, "匿名交叉质询"):
			writeSSEText(w, fmt.Sprintf("Round2 critique by %s (#%d)", body.Model, n))
		case strings.Contains(last, "辩论裁判裁决"):
			writeSSEText(w, "Final Judge Consensus: adopt hybrid approach")
		case strings.Contains(last, "🔔"):
			writeSSEText(w, "Parent synthesized async wakeup successfully")
		default:
			writeSSEText(w, fmt.Sprintf("Reply from %s (#%d)", body.Model, n))
		}
	})
	defer cleanup()

	// 1. Native Go 2-round blind debate + Judge verdict
	deb, err := eng.RunDebate(context.Background(), DebateRequest{
		ParentSessionID: "p_v3",
		Topic:           "Go vs Rust for Milo daemon",
		Models:          []string{"gpt6.2sol", "hydrogen"},
		Rounds:          2,
		JudgeModel:      "gpt6.2sol",
	})
	if err != nil {
		t.Fatalf("RunDebate failed: %v", err)
	}
	if deb.Status != "COMPLETED" || deb.RoundsCompleted != 2 {
		t.Fatalf("unexpected debate state: %+v", deb)
	}
	if len(deb.Transcript) != 4 {
		t.Fatalf("expected 4 transcript entries (2 models x 2 rounds), got %d", len(deb.Transcript))
	}
	if deb.JudgeVerdict == nil || !strings.Contains(deb.JudgeVerdict.Output, "Final Judge Consensus") {
		t.Fatalf("expected judge verdict, got %+v", deb.JudgeVerdict)
	}
	if !strings.Contains(deb.Transcript[2].Output, "Round2 critique") {
		t.Fatalf("expected round 2 critique output, got %+v", deb.Transcript[2])
	}

	// 2. Multi-turn follow-up on existing participant via SendToSubagent
	follow, err := eng.SendToSubagent(context.Background(), SendToSubagentRequest{
		ParentSessionID: "p_v3",
		SubagentID:      deb.Participants[0].SubagentID,
		Message:         "Please add one concrete metric",
		Mode:            "queue",
	})
	if err != nil {
		t.Fatalf("SendToSubagent failed: %v", err)
	}
	if follow.Status != "NEEDS_REVIEW" || !strings.Contains(follow.Output, "Reply from") {
		t.Fatalf("unexpected follow-up result: %+v", follow)
	}

	// 3. Async batch delegation with WakeupBarrier automatically wakes parent session ONCE
	waitFalse := false
	batch, err := eng.DelegateSubagentsBatch(context.Background(), DelegateSubagentsBatchRequest{
		ParentSessionID: "p_v3",
		Label:           "后台对比调研",
		Wait:            &waitFalse,
		Wakeup:          WakeupAllDone,
		Tasks: []DelegateSubagentRequest{
			{Title: "Sol", Model: "gpt6.2sol", Prompt: "check A"},
			{Title: "Hydro", Model: "hydrogen", Prompt: "check B"},
		},
	})
	if err != nil {
		t.Fatalf("async batch failed: %v", err)
	}
	if len(batch) != 2 || batch[0].WakeupBarrierID == "" {
		t.Fatalf("expected armed wakeup barrier, got %+v", batch)
	}

	deadline := time.Now().Add(5 * time.Second)
	wokeUp := false
	for time.Now().Before(deadline) {
		pSess, _ := eng.lookupSession("p_v3")
		for _, m := range pSess.Messages {
			if !m.IsUser && strings.Contains(m.Text, "Parent synthesized async wakeup successfully") {
				wokeUp = true
				break
			}
		}
		if wokeUp {
			break
		}
		time.Sleep(25 * time.Millisecond)
	}
	if !wokeUp {
		pSess, _ := eng.lookupSession("p_v3")
		t.Fatalf("expected parent session to auto-wake and synthesize async batch, msgs=%+v", pSess.Messages)
	}
}

func TestV3DAGSchemaQuotaFallbackBlackboardAndProfiles(t *testing.T) {
	var schemaAttempts atomic.Int32
	_, eng, cleanup := setupV3MockEnv(t, func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Model    string `json:"model"`
			Messages []struct {
				Content string `json:"content"`
			} `json:"messages"`
		}
		_ = json.NewDecoder(r.Body).Decode(&body)
		last := ""
		if len(body.Messages) > 0 {
			last = body.Messages[len(body.Messages)-1].Content
		}
		if strings.Contains(last, "SCHEMA_TEST") {
			if schemaAttempts.Add(1) == 1 {
				// Return invalid JSON first to test 1-shot automatic schema repair!
				writeSSEText(w, "not json yet")
				return
			}
			writeSSEText(w, "```json\n{\"verdict\":\"approve\",\"score\":95}\n```")
			return
		}
		if strings.Contains(last, "未通过 JSON Schema 校验") {
			writeSSEText(w, `{"verdict":"approve","score":95}`)
			return
		}
		writeSSEText(w, "DAG_OK("+body.Model+"): "+truncateOneLine(last, 80))
	})
	defer cleanup()

	// 1. Quota-aware pre-flight auto-fallback from exhausted model (Tag: "周额度 0%")
	fbRes, err := eng.DelegateSubagent(context.Background(), DelegateSubagentRequest{
		ParentSessionID: "p_v3",
		Model:           "Claude Exhausted",
		AutoFallback:    true,
		Prompt:          "hello quota",
	})
	if err != nil {
		t.Fatalf("quota auto-fallback failed: %v", err)
	}
	if fbRes.Model == "Claude Exhausted" || fbRes.FallbackUsed == "" {
		t.Fatalf("expected automatic failover away from exhausted model, got %+v", fbRes)
	}

	// 2. JSON Schema validation with 1-shot auto-repair
	scRes, err := eng.DelegateSubagent(context.Background(), DelegateSubagentRequest{
		ParentSessionID: "p_v3",
		Model:           "gpt6.2sol",
		Prompt:          "SCHEMA_TEST",
		OutputSchema: map[string]any{
			"type":     "object",
			"required": []any{"verdict", "score"},
			"properties": map[string]any{
				"verdict": map[string]any{"type": "string", "enum": []any{"approve", "reject"}},
				"score":   map[string]any{"type": "integer"},
			},
		},
	})
	if err != nil {
		t.Fatalf("schema-validated delegation failed: %v", err)
	}
	if !strings.Contains(scRes.ValidatedJSON, `"approve"`) {
		t.Fatalf("expected repaired ValidatedJSON, got %+v", scRes)
	}

	// 3. Native Go DAG pipeline with parallel stage 1 -> interpolated stage 2 + cycle rejection
	if _, err := eng.RunDAG(context.Background(), DAGRequest{
		ParentSessionID: "p_v3",
		Nodes: []DAGNodeSpec{
			{ID: "a", Model: "gpt6.2sol", Prompt: "x", DependsOn: []string{"b"}},
			{ID: "b", Model: "hydrogen", Prompt: "y", DependsOn: []string{"a"}},
		},
	}); err == nil {
		t.Fatal("expected DAG cycle detection error")
	}

	dagRes, err := eng.RunDAG(context.Background(), DAGRequest{
		ParentSessionID: "p_v3",
		Name:            "调研+综合",
		Nodes: []DAGNodeSpec{
			{ID: "r1", Title: "调研A", Model: "gpt6.2sol", Prompt: "find A"},
			{ID: "r2", Title: "调研B", Model: "hydrogen", Prompt: "find B"},
			{ID: "synth", Title: "合并结论", Model: "gpt6.2sol", DependsOn: []string{"r1", "r2"}, Prompt: "combine: {{r1.output}} + {{r2.output}}", VerifyCmd: "echo should_not_run_in_auto_edit"},
		},
	})
	if err != nil {
		t.Fatalf("RunDAG failed: %v", err)
	}
	if dagRes.Status != "COMPLETED" || len(dagRes.Nodes) != 3 {
		t.Fatalf("unexpected DAG result: %+v", dagRes)
	}
	// Verify REVIEW_FIXES.md compliance: AUTO_EDIT must NEVER execute verify_cmd!
	if dagRes.Nodes[2].VerifyPassed != nil || !strings.Contains(dagRes.Nodes[2].VerifyOutput, "已跳过 verify_cmd") {
		t.Fatalf("AUTO_EDIT must skip verify_cmd, got passed=%v out=%q", dagRes.Nodes[2].VerifyPassed, dagRes.Nodes[2].VerifyOutput)
	}
	if !strings.Contains(dagRes.Nodes[2].Output, "DAG_OK") {
		t.Fatalf("expected interpolated upstream output in synth node, got %+v", dagRes.Nodes[2])
	}

	// 4. Shared Blackboard + Advisory File Claim Lock
	e1, err := eng.BlackboardPut("p_v3", "sa_1", "root_cause", "timeout in handshake")
	if err != nil || e1.Version != 1 {
		t.Fatalf("BlackboardPut failed: %+v %v", e1, err)
	}
	e2, _ := eng.BlackboardPut("p_v3", "sa_2", "root_cause", "timeout + 50MB state")
	if e2.Version != 2 {
		t.Fatalf("expected version 2, got %+v", e2)
	}
	if _, conflict, acq, err := eng.ClaimFile("p_v3", "sa_1", "Sol", "daemon/http.go"); err != nil || !acq || conflict != nil {
		t.Fatalf("expected claim acquired by sa_1, got acq=%v conflict=%+v err=%v", acq, conflict, err)
	}
	if _, conflict, acq, err := eng.ClaimFile("p_v3", "sa_2", "Hydro", "daemon/http.go"); err != nil || acq || conflict == nil || conflict.OwnerID != "sa_1" {
		t.Fatalf("expected conflict with sa_1, got acq=%v conflict=%+v err=%v", acq, conflict, err)
	}
	eng.ReleaseFile("p_v3", "sa_1", "daemon/http.go")
	if _, _, acq, _ := eng.ClaimFile("p_v3", "sa_2", "Hydro", "daemon/http.go"); !acq {
		t.Fatal("expected sa_2 to acquire claim after sa_1 release")
	}

	// 5. Named Agent Profiles CRUD
	if _, err := eng.UpsertProfile(OrchestratorProfile{Name: "custom_auditor", Model: "gpt6.2sol", Isolation: "read_only"}); err != nil {
		t.Fatalf("UpsertProfile failed: %v", err)
	}
	if prof := eng.resolveProfileByName("custom_auditor"); prof == nil || prof.Model != "gpt6.2sol" {
		t.Fatalf("expected custom_auditor profile, got %+v", prof)
	}
	if !eng.DeleteProfile("custom_auditor") {
		t.Fatal("expected DeleteProfile true")
	}
}
