package server

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
	"milo.nexusai/daemon/internal/ws"
)

func TestFourModelAuditSecurityRegressions(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	// 1. P0-4: Unauthenticated loopback HTTP/WS and browser Origin/CSWSH MUST be rejected.
	if resp, err := http.Get(hs.URL + "/v1/pair/offer"); err != nil {
		t.Fatal(err)
	} else {
		resp.Body.Close()
		if resp.StatusCode != http.StatusForbidden {
			t.Fatalf("expected 403 for unauthenticated loopback /v1/pair/offer, got %d", resp.StatusCode)
		}
	}
	if resp, err := http.Get(hs.URL + "/v1/pair/code"); err != nil {
		t.Fatal(err)
	} else {
		resp.Body.Close()
		if resp.StatusCode != http.StatusNotFound {
			t.Fatalf("expected 404 for removed /v1/pair/code, got %d", resp.StatusCode)
		}
	}
	if conn, err := ws.Dial(wsAddr, "/ws", nil, 2*time.Second); err == nil {
		conn.Close()
		t.Fatalf("expected unauthenticated loopback /ws to fail")
	}
	// Browser Origin header MUST be rejected even with valid local auth token!
	originHeaders := map[string]string{
		"Authorization": "Bearer " + srv.Store.LocalAuthToken(),
		"Origin":        "https://evil.example",
	}
	if conn, err := ws.Dial(wsAddr, "/ws", originHeaders, 2*time.Second); err == nil {
		conn.Close()
		t.Fatalf("SECURITY VIOLATION: CSWSH Origin header was not rejected")
	}
	// Cross-site POST /v1/attachments MUST be rejected even with valid token.
	csReq, _ := http.NewRequest(http.MethodPost, hs.URL+"/v1/attachments?name=x.txt", strings.NewReader("hi"))
	csReq.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
	csReq.Header.Set("Origin", "https://evil.example")
	if csResp, err := http.DefaultClient.Do(csReq); err != nil {
		t.Fatal(err)
	} else {
		csResp.Body.Close()
		if csResp.StatusCode != http.StatusForbidden {
			t.Fatalf("expected 403 for cross-origin POST /v1/attachments, got %d", csResp.StatusCode)
		}
	}

	// 2. P0-5: Direct /ws?offerToken= MUST be rejected.
	// Direct /v1/pair/exchange without offerToken auto-approves when RequireDeviceApproval == false (default),
	// and strictly enforces pendingApproval=true without issuing a token when RequireDeviceApproval == true.
	srv.Store.SetRequireDeviceApproval(false)
	offer, _ := srv.Store.BuildPairingOffer(store.OfferTTL)
	if conn, err := ws.Dial(wsAddr, "/ws?offerToken="+offer.OfferToken, nil, 2*time.Second); err == nil {
		conn.Close()
		t.Fatalf("SECURITY VIOLATION: raw /ws?offerToken= must be rejected; require /v1/pair/exchange deviceToken")
	}
	directExResp, err := http.Post(hs.URL+"/v1/pair/exchange", "application/json", strings.NewReader(`{"deviceName":"RemotePhone","clientPubKey":"pubDirect1"}`))
	if err != nil {
		t.Fatal(err)
	}
	var directEx struct {
		OK              bool   `json:"ok"`
		PendingApproval bool   `json:"pendingApproval"`
		DeviceToken     string `json:"deviceToken"`
	}
	_ = json.NewDecoder(directExResp.Body).Decode(&directEx)
	directExResp.Body.Close()
	if !directEx.OK || directEx.PendingApproval || directEx.DeviceToken == "" {
		t.Fatalf("direct /v1/pair/exchange should auto-approve when RequireDeviceApproval=false, got %+v", directEx)
	}

	srv.Store.SetRequireDeviceApproval(true)
	unauthExResp, err := http.Post(hs.URL+"/v1/pair/exchange", "application/json", strings.NewReader(`{"deviceName":"Stranger"}`))
	if err != nil {
		t.Fatal(err)
	}
	var unauthEx struct {
		OK              bool   `json:"ok"`
		PendingApproval bool   `json:"pendingApproval"`
		DeviceToken     string `json:"deviceToken"`
	}
	_ = json.NewDecoder(unauthExResp.Body).Decode(&unauthEx)
	unauthExResp.Body.Close()
	if unauthEx.OK || !unauthEx.PendingApproval || unauthEx.DeviceToken != "" {
		t.Fatalf("SECURITY VIOLATION: unauthenticated /v1/pair/exchange must require approval when RequireDeviceApproval=true, got %+v", unauthEx)
	}
	srv.Store.SetRequireDeviceApproval(false)

	// 3. P0-2 & P0-3: Bilateral clientNonce+serverNonce produces distinct keys on reconnect,
	// and nk-v2 closes connection fail-closed on plaintext/corrupted frames.
	conn1, err := ws.Dial(wsAddr, "/ws?e2ee=1", localAuthHeaders(srv), 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn1.Close()

	priv, cliPub, _ := crypto.GenerateX25519KeyPair()
	cn1, err := crypto.GenerateRandomNonceB64(32)
	if err != nil {
		t.Fatal(err)
	}
	upg1, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "u1",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]string{
			"clientPubKey": cliPub,
			"protocol":     "nk-v2",
			"clientNonce":  cn1,
		}),
	})
	if err := conn1.WriteText(upg1); err != nil {
		t.Fatal(err)
	}
	_, raw1, err := conn1.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var env1 proto.RpcEnvelope
	_ = json.Unmarshal(raw1, &env1)
	var upgRes1 struct {
		HostPubKey  string `json:"hostPubKey"`
		ServerID    string `json:"serverId"`
		ServerNonce string `json:"serverNonce"`
	}
	_ = json.Unmarshal(env1.Result, &upgRes1)
	if upgRes1.ServerNonce == "" {
		t.Fatalf("expected non-empty serverNonce on bilateral nk-v2 upgrade, got %s", string(raw1))
	}
	c2s1, s2c1, _, err := crypto.DeriveDirectionalSessionWithNonces(priv, upgRes1.HostPubKey, upgRes1.ServerID, cn1, upgRes1.ServerNonce)
	if err != nil {
		t.Fatal(err)
	}

	// Verify encrypted RPC works with bilateral nonce keys
	rpcPlain, _ := json.Marshal(proto.RpcEnvelope{ID: "rpc_bn1", Method: "device.list", Params: mustJSON(map[string]any{})})
	sealed1, _ := crypto.SealCounterFrameAppend(nil, c2s1[:], crypto.DirClientToServer, 1, rpcPlain)
	f1, _ := json.Marshal(map[string]string{"e2ee2": base64.StdEncoding.EncodeToString(sealed1)})
	if err := conn1.WriteText(f1); err != nil {
		t.Fatal(err)
	}
	_, encResp1, err := conn1.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var b1 struct{ E2EE2 string `json:"e2ee2"` }
	_ = json.Unmarshal(encResp1, &b1)
	p1, _ := base64.StdEncoding.DecodeString(b1.E2EE2)
	var w1 crypto.ReplayWindow
	plainResp1, err := crypto.OpenCounterFrame(s2c1[:], crypto.DirServerToClient, &w1, p1)
	if err != nil || !strings.Contains(string(plainResp1), "rpc_bn1") {
		t.Fatalf("failed opening bilateral-nonce response: err=%v raw=%s", err, string(plainResp1))
	}

	// Sending plaintext after nk-v2 upgrade MUST cause fail-closed disconnect!
	_ = conn1.WriteText([]byte(`{"id":"bad_plain","method":"device.list"}`))
	conn1.SetReadTimeout(2 * time.Second)
	if _, _, rErr := conn1.ReadMessage(); rErr == nil {
		t.Fatalf("SECURITY VIOLATION: nk-v2 connection stayed open after plaintext frame")
	}

	// Reconnect with the SAME keypair but fresh clientNonce -> MUST derive completely different keys!
	conn2, err := ws.Dial(wsAddr, "/ws?e2ee=1", localAuthHeaders(srv), 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn2.Close()
	cn2, err := crypto.GenerateRandomNonceB64(32)
	if err != nil {
		t.Fatal(err)
	}
	upg2, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "u2",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]string{
			"clientPubKey": cliPub,
			"protocol":     "nk-v2",
			"clientNonce":  cn2,
		}),
	})
	_ = conn2.WriteText(upg2)
	_, raw2, err := conn2.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var env2 proto.RpcEnvelope
	_ = json.Unmarshal(raw2, &env2)
	var upgRes2 struct {
		HostPubKey  string `json:"hostPubKey"`
		ServerID    string `json:"serverId"`
		ServerNonce string `json:"serverNonce"`
	}
	_ = json.Unmarshal(env2.Result, &upgRes2)
	c2s2, s2c2, _, err := crypto.DeriveDirectionalSessionWithNonces(priv, upgRes2.HostPubKey, upgRes2.ServerID, cn2, upgRes2.ServerNonce)
	if err != nil {
		t.Fatal(err)
	}
	if c2s1 == c2s2 || s2c1 == s2c2 || upgRes1.ServerNonce == upgRes2.ServerNonce {
		t.Fatalf("SECURITY VIOLATION: reconnect reused session keys or serverNonce!")
	}

	// 4. P0-1: Non-git project MUST NEVER be deleted by RemoveSessionWorktree.
	nonGitDir := filepath.Join(t.TempDir(), "plain-project")
	_ = os.MkdirAll(nonGitDir, 0o755)
	marker := filepath.Join(nonGitDir, "important.txt")
	_ = os.WriteFile(marker, []byte("precious"), 0o600)
	if rErr := gitops.RemoveSessionWorktree(context.Background(), nonGitDir, nonGitDir); rErr == nil {
		t.Fatalf("expected error when removing non-git project directory")
	}
	if _, statErr := os.Stat(marker); statErr != nil {
		t.Fatalf("SECURITY VIOLATION: non-git project file was deleted!")
	}

	// 5. P0-11: http.proxy MUST block SSRF to loopback/private/link-local IPs.
	ssrfRes := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "ssrf_1",
		Method: "http.proxy",
		Params: mustJSON(map[string]any{"method": "GET", "url": "http://127.0.0.1:8787/v1/health"}),
	})
	if strings.Contains(string(ssrfRes.Result), `"ok":true`) {
		t.Fatalf("SECURITY VIOLATION: http.proxy allowed SSRF to loopback: %s", string(ssrfRes.Result))
	}

	// 6. P2-4: Raw .json file upload with ?name=config.json & Content-Type: application/json succeeds.
	rawJSONPayload := []byte(`{"hello":"world","nested":[1,2,3]}`)
	jsonUpReq, _ := http.NewRequest(http.MethodPost, hs.URL+"/v1/attachments?name=config.json&kind=FILE", bytes.NewReader(rawJSONPayload))
	jsonUpReq.Header.Set("Content-Type", "application/json")
	jsonUpReq.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
	jsonUpResp, err := http.DefaultClient.Do(jsonUpReq)
	if err != nil {
		t.Fatal(err)
	}
	var jsonUpOut struct {
		OK           bool   `json:"ok"`
		LocalPath    string `json:"localPath"`
		DownloadPath string `json:"downloadPath"`
	}
	_ = json.NewDecoder(jsonUpResp.Body).Decode(&jsonUpOut)
	jsonUpResp.Body.Close()
	if jsonUpResp.StatusCode != http.StatusOK || !jsonUpOut.OK {
		t.Fatalf("raw .json attachment upload failed: status=%d out=%+v", jsonUpResp.StatusCode, jsonUpOut)
	}
	savedJSON, _ := os.ReadFile(jsonUpOut.LocalPath)
	if !bytes.Equal(savedJSON, rawJSONPayload) {
		t.Fatalf("raw .json content mismatch: %q", string(savedJSON))
	}
	// Fetching non-media attachment (.json) MUST force Content-Disposition: attachment + default-src 'none'; sandbox
	dlJSON := doAuthGet(t, hs.URL+jsonUpOut.DownloadPath, srv.Store.LocalAuthToken())
	dlJSON.Body.Close()
	if !strings.Contains(dlJSON.Header.Get("Content-Disposition"), "attachment") {
		t.Fatalf("expected attachment disposition for .json, got %q", dlJSON.Header.Get("Content-Disposition"))
	}
	if !strings.Contains(dlJSON.Header.Get("Content-Security-Policy"), "default-src 'none'") {
		t.Fatalf("expected strict CSP default-src 'none'; sandbox, got %q", dlJSON.Header.Get("Content-Security-Policy"))
	}

	// 7. P0-12: provider.configure returns ok=true, preserves API key when omitted, and saves defaultModel.
	cfg1 := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "pc1",
		Method: "provider.configure",
		Params: mustJSON(map[string]any{
			"provider":     "DeepSeek",
			"apiKey":       "sk-secret-test-key",
			"baseUrl":      "https://api.deepseek.com",
			"defaultModel": "deepseek-reasoner",
		}),
	})
	if cfg1.OK == nil || !*cfg1.OK || !strings.Contains(string(cfg1.Result), `"ok":true`) {
		t.Fatalf("provider.configure 1 failed: %+v %s", cfg1, string(cfg1.Result))
	}
	cfg2 := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "pc2",
		Method: "provider.configure",
		Params: mustJSON(map[string]any{
			"provider":     "DeepSeek",
			"baseUrl":      "https://api.deepseek.com/v1",
			"defaultModel": "deepseek-chat",
		}),
	})
	if cfg2.OK == nil || !*cfg2.OK {
		t.Fatalf("provider.configure 2 failed: %+v", cfg2)
	}
	sec := srv.Store.ProviderSecrets()["DeepSeek"]
	if sec.APIKey != "sk-secret-test-key" || sec.DefaultModel != "deepseek-chat" {
		t.Fatalf("expected API key preserved and defaultModel updated, got %+v", sec)
	}

	// 8. P2-4: chat.editResend on missing userMessageId MUST fail cleanly without mutating session.
	editErr := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "edit_missing",
		Method: "chat.editResend",
		Params: mustJSON(map[string]any{
			"sessionId":     "sess_home",
			"userMessageId": "nonexistent_msg_id",
			"newText":       "hello",
		}),
	})
	if editErr.OK == nil || *editErr.OK {
		t.Fatalf("expected chat.editResend to fail on missing userMessageId, got %+v", editErr)
	}

	// 9. P1-8: Pair rate limiter returns 429 after repeated failed attempts.
	for i := 0; i < 21; i++ {
		badBody := strings.NewReader(`{"offerToken":"0.forged","deviceName":"Attacker"}`)
		req, _ := http.NewRequest(http.MethodPost, hs.URL+"/v1/pair/exchange", badBody)
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("X-Forwarded-For", "198.51.100.77")
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if i == 20 && resp.StatusCode != http.StatusTooManyRequests {
			t.Fatalf("expected 429 Too Many Requests on 21st failed pair attempt, got %d", resp.StatusCode)
		}
	}
}

func TestCorruptStateBackupRecoveryAndLegitimateFollowUpPreserved(t *testing.T) {
	// 1. P0-8: Corrupt workspace_state.json recovers cleanly from .bak instead of resetting user data.
	dir := t.TempDir()
	s1, err := store.New(dir, 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	s1.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		d.Sessions[0].Title = "Precious User Session"
		cp := d.Sessions[0]
		return proto.DeltaPatch{Session: &cp}
	})
	s1.FlushNow()
	// Second mutation ensures .bak holds the previously persisted good state with Precious User Session
	s1.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		d.Sessions[0].Title = "Precious User Session"
		d.Sessions[0].IsPinned = true
		cp := d.Sessions[0]
		return proto.DeltaPatch{Session: &cp}
	})
	s1.FlushNow()

	// Corrupt primary workspace_state.json (truncate to 0 bytes)
	if err := os.WriteFile(filepath.Join(dir, "workspace_state.json"), []byte{}, 0o600); err != nil {
		t.Fatal(err)
	}
	s2, err := store.New(dir, 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	defer s2.FlushNow()
	snap := s2.Snapshot()
	if len(snap.Sessions) == 0 || snap.Sessions[0].Title != "Precious User Session" {
		t.Fatalf("expected .bak recovery of 'Precious User Session', got %+v", snap.Sessions)
	}

	// 2. P1-4: Legitimate follow-up that intentionally extends a >=40-rune prior reply without
	// structural replay evidence (no replayed ThinkingText or duplicate ProcessStep UID) MUST NOT be truncated!
	longDraft := strings.Repeat("这是一段非常完整的项目架构设计文档正文内容，包含核心模块职责与接口约定。", 2)
	sess := proto.ChatSession{
		ID: "sess_followup",
		Messages: []proto.ChatMessage{
			{ID: "u1", IsUser: true, Text: "写一版初稿"},
			{ID: "a1", IsUser: false, Text: longDraft},
			{ID: "u2", IsUser: true, Text: "保留上一版原文，并在末尾追加部署步骤"},
			{ID: "a2", IsUser: false, Text: longDraft + "\n\n## 部署步骤\n1. 构建镜像"},
		},
	}
	if store.SanitizeSessionReplayDuplicates(&sess) {
		t.Fatalf("P1-4 VIOLATION: legitimate follow-up reply was erroneously truncated: %q", sess.Messages[3].Text)
	}
	if !strings.HasPrefix(sess.Messages[3].Text, longDraft) {
		t.Fatalf("expected legitimate follow-up to retain full prefix, got %q", sess.Messages[3].Text)
	}
}
