package server

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/gitops"
	"milo.nexusai/daemon/internal/orchestrator"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/relay"
	"milo.nexusai/daemon/internal/store"
	"milo.nexusai/daemon/internal/ws"
)

func TestCleanProductionStateAndPersistentE2EEIdentity(t *testing.T) {
	dir := t.TempDir()
	st1, err := store.New(dir, 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	eng1 := orchestrator.New(st1)
	srv1 := New(st1, eng1, nil)
	snap1 := st1.Snapshot()

	if len(snap1.Projects) != 0 {
		t.Fatalf("expected 0 demo projects on fresh start, got %d", len(snap1.Projects))
	}
	if len(snap1.Sessions) != 1 || len(snap1.Sessions[0].Messages) != 0 || snap1.Sessions[0].Title != "新对话" {
		t.Fatalf("expected 1 clean blank session, got %+v", snap1.Sessions)
	}
	if snap1.Quota.TokenBalanceLabel != "0" || snap1.Quota.DrawingCredits != 0 {
		t.Fatalf("expected clean zero initial quota counters, got %+v", snap1.Quota)
	}
	for _, b := range snap1.Bots {
		if strings.HasPrefix(b.WorkspacePath, "/Users/") {
			t.Fatalf("found hardcoded developer path in bot %s: %s", b.ID, b.WorkspacePath)
		}
	}
	pub1 := srv1.pubB64
	eng1.Stop()
	st1.FlushNow()

	// Restart daemon on same dataDir -> host X25519 pubKey and ServerID must persist
	st2, err := store.New(dir, 18787, "")
	if err != nil {
		t.Fatal(err)
	}
	eng2 := orchestrator.New(st2)
	srv2 := New(st2, eng2, nil)
	defer func() {
		eng2.Stop()
		st2.FlushNow()
	}()
	if srv2.pubB64 != pub1 || st2.HostInfo().ServerID != snap1.HostInfo.ServerID {
		t.Fatalf("expected persisted identity across restart: pub1=%s pub2=%s", pub1, srv2.pubB64)
	}
}

func TestRelayLiveDeltaStreamingAndOfferRotation(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	srv.StartRelayClient(ctx, wsAddr, "/v1/relay/host")

	serverID := srv.Store.HostInfo().ServerID
	var clientConn *ws.Conn
	var ctrl relay.RelayControl
	var err error
	for i := 0; i < 40; i++ {
		clientConn, err = ws.Dial(wsAddr, "/v1/relay/client?serverId="+serverID, nil, 2*time.Second)
		if err == nil {
			_, readyRaw, rErr := clientConn.ReadMessage()
			if rErr == nil && json.Unmarshal(readyRaw, &ctrl) == nil && ctrl.Type == "relay.ready" {
				break
			}
			_ = clientConn.Close()
			clientConn = nil
		}
		time.Sleep(50 * time.Millisecond)
	}
	if clientConn == nil {
		t.Fatalf("relay client failed to connect: %v", err)
	}
	defer clientConn.Close()

	priv, cliPub, _ := crypto.GenerateX25519KeyPair()
	cliPubRaw, _ := base64.StdEncoding.DecodeString(cliPub)
	shared, err := crypto.DeriveSharedKey(priv, ctrl.PubKey, ctrl.ServerID)
	if err != nil {
		t.Fatal(err)
	}
	// Relay peers are authorized only by an approved device public key (the relay-asserted
	// codeVerified flag is untrusted), so register this client as a previously paired device.
	if _, _, ok := srv.Store.RegisterOrRequestDevice("dev_relay_stream", "Relay Test", "Android", "ANDROID", cliPub, "fp", "RELAY", ""); !ok {
		t.Fatalf("pre-pairing relay test device failed")
	}

	sendRelayRPC := func(id, method string, params any) {
		pBytes, _ := json.Marshal(params)
		rpcBytes, _ := json.Marshal(proto.RpcEnvelope{ID: id, Method: method, Params: pBytes})
		sealed, _ := crypto.SealWithRandomNonce(shared[:], nil, rpcBytes)
		pkt := append(append([]byte(nil), cliPubRaw...), sealed...)
		outCtrl, _ := json.Marshal(relay.RelayControl{
			Type:    "relay.msg",
			Payload: base64.StdEncoding.EncodeToString(pkt),
		})
		if wErr := clientConn.WriteText(outCtrl); wErr != nil {
			t.Fatal(wErr)
		}
	}

	readRelayEnv := func() proto.RpcEnvelope {
		_, raw, rErr := clientConn.ReadMessage()
		if rErr != nil {
			t.Fatal(rErr)
		}
		var rc relay.RelayControl
		_ = json.Unmarshal(raw, &rc)
		pkt, _ := base64.StdEncoding.DecodeString(rc.Payload)
		plain, oErr := crypto.OpenChaCha20Poly1305(shared[:], nil, pkt)
		if oErr != nil {
			t.Fatal(oErr)
		}
		var out proto.RpcEnvelope
		_ = json.Unmarshal(plain, &out)
		return out
	}

	// Register subscriber session via hello RPC over relay
	sendRelayRPC("r_hello", "hello", map[string]any{"lastRev": 0})
	helloResp := readRelayEnv()
	if helloResp.ID != "r_hello" || helloResp.Snapshot == nil {
		t.Fatalf("expected snapshot on relay hello, got %+v", helloResp)
	}

	// Server-initiated delta (from host/desktop mutation) MUST stream proactively to relay peer!
	srv.Store.MutateAndEmit("messageChunk", func(d *store.DiskState) proto.DeltaPatch {
		return proto.DeltaPatch{
			Kind:       "messageChunk",
			SessionID:  "sess_home",
			MessageID:  "m_stream_1",
			TextAppend: "live-chunk-via-relay",
		}
	})

	deltaEnv := readRelayEnv()
	if deltaEnv.Type != proto.EventSyncDelta || deltaEnv.Delta == nil || deltaEnv.Delta.TextAppend != "live-chunk-via-relay" {
		t.Fatalf("expected proactive EventSyncDelta over NAT relay, got %+v", deltaEnv)
	}

	// Verify offer rotation invalidates old offer tokens while relay room remains reachable by serverId.
	oldOffer, _ := srv.Store.BuildPairingOffer(store.OfferTTL)
	srv.Store.RotateOffer()
	if srv.Store.VerifyOfferToken(oldOffer.OfferToken) {
		t.Fatalf("expected old offerToken to be invalidated after RotateOffer")
	}
	conn2, err := ws.Dial(wsAddr, "/v1/relay/client?serverId="+serverID, nil, 2*time.Second)
	if err != nil {
		t.Fatalf("failed dialing relay serverId %s after rotate: %v", serverID, err)
	}
	_, ready2, err := conn2.ReadMessage()
	conn2.Close()
	if err != nil || !strings.Contains(string(ready2), "relay.ready") {
		t.Fatalf("expected relay.ready on serverId %s, got %s err=%v", serverID, string(ready2), err)
	}
}

func TestNonLoopbackAuthAndBinaryAttachmentsGitScriptsAndStudio(t *testing.T) {
	srv, hs := setupTestServer(t)

	// 1. Simulate non-loopback request using Handler directly
	nonLoopPairReq := httptest.NewRequest(http.MethodGet, "/v1/pair/offer", nil)
	nonLoopPairReq.RemoteAddr = "192.168.1.99:54321"
	rec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(rec, nonLoopPairReq)
	if rec.Code != http.StatusForbidden {
		t.Fatalf("expected 403 for non-loopback /v1/pair/offer, got %d", rec.Code)
	}
	// Legacy /v1/pair/code endpoint must be completely removed (404).
	legacyCodeReq := httptest.NewRequest(http.MethodGet, "/v1/pair/code", nil)
	legacyCodeRec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(legacyCodeRec, legacyCodeReq)
	if legacyCodeRec.Code != http.StatusNotFound {
		t.Fatalf("expected 404 for removed /v1/pair/code, got %d", legacyCodeRec.Code)
	}

	// Exchange valid signed offerToken for Bearer device token
	offer, _ := srv.Store.BuildPairingOffer(store.OfferTTL)
	exBody, _ := json.Marshal(map[string]string{"offerToken": offer.OfferToken, "deviceName": "Pixel"})
	exResp, err := http.Post(hs.URL+"/v1/pair/exchange", "application/json", bytes.NewReader(exBody))
	if err != nil || exResp.StatusCode != 200 {
		t.Fatalf("pair exchange failed: %v", err)
	}
	var exJSON struct {
		DeviceToken string `json:"deviceToken"`
	}
	_ = json.NewDecoder(exResp.Body).Decode(&exJSON)
	exResp.Body.Close()

	// SSH / loopback auto-auth with local_auth_token succeeds immediately even when RequireDeviceApproval == true.
	srv.Store.SetRequireDeviceApproval(true)
	sshBody, _ := json.Marshal(map[string]string{"deviceName": "SSH-Phone", "transport": "SSH"})
	sshReq, _ := http.NewRequest(http.MethodPost, hs.URL+"/v1/pair/exchange", bytes.NewReader(sshBody))
	sshReq.Header.Set("Content-Type", "application/json")
	sshReq.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
	sshResp, err := http.DefaultClient.Do(sshReq)
	if err != nil || sshResp.StatusCode != http.StatusOK {
		t.Fatalf("SSH loopback auto-auth pair exchange failed: %v", err)
	}
	var sshJSON struct {
		OK          bool   `json:"ok"`
		DeviceToken string `json:"deviceToken"`
	}
	_ = json.NewDecoder(sshResp.Body).Decode(&sshJSON)
	sshResp.Body.Close()
	if !sshJSON.OK || sshJSON.DeviceToken == "" {
		t.Fatalf("expected immediate deviceToken for SSH loopback auto-auth, got %+v", sshJSON)
	}
	srv.Store.SetRequireDeviceApproval(false)

	// Non-loopback with Bearer token is allowed to upload binary attachments
	attReqBody, _ := json.Marshal(map[string]string{
		"name":       "notes.txt",
		"kind":       "FILE",
		"dataBase64": base64.StdEncoding.EncodeToString([]byte("hello from mobile")),
	})
	attReq := httptest.NewRequest(http.MethodPost, "/v1/attachments", bytes.NewReader(attReqBody))
	attReq.RemoteAddr = "192.168.1.99:54321"
	attReq.Header.Set("Content-Type", "application/json")
	attReq.Header.Set("Authorization", "Bearer "+exJSON.DeviceToken)
	attRec := httptest.NewRecorder()
	srv.Handler().ServeHTTP(attRec, attReq)
	if attRec.Code != http.StatusOK {
		t.Fatalf("expected 200 for authenticated attachment upload, got %d (%s)", attRec.Code, attRec.Body.String())
	}
	var upRes struct {
		OK           bool   `json:"ok"`
		LocalPath    string `json:"localPath"`
		DownloadPath string `json:"downloadPath"`
	}
	_ = json.Unmarshal(attRec.Body.Bytes(), &upRes)
	if !upRes.OK || upRes.LocalPath == "" {
		t.Fatalf("bad upload response: %+v", upRes)
	}
	content, err := os.ReadFile(upRes.LocalPath)
	if err != nil || string(content) != "hello from mobile" {
		t.Fatalf("uploaded file mismatch: %v %q", err, string(content))
	}

	// Download attachment via HTTP with authenticated Bearer token
	dlResp := doAuthGet(t, hs.URL+upRes.DownloadPath, srv.Store.LocalAuthToken())
	if dlResp.StatusCode != 200 {
		t.Fatalf("attachment fetch failed: status=%d", dlResp.StatusCode)
	}
	dlResp.Body.Close()

	// 2. Test Git, Workspace Scripts, Terminal Exec, Studio Image & Chat Compact via executeSyncRPC
	repoDir := filepath.Join(t.TempDir(), "test-repo")
	_, _, gErr := gitops.EnsureProjectRepo(context.Background(), repoDir, true)
	if gErr != nil {
		t.Fatal(gErr)
	}
	pkgJSON := `{"name":"demo","scripts":{"test":"echo script_ok"}}`
	_ = os.WriteFile(filepath.Join(repoDir, "package.json"), []byte(pkgJSON), 0o644)

	runRPC := func(method string, params any) proto.RpcEnvelope {
		b, _ := json.Marshal(params)
		return srv.executeSyncRPC(proto.RpcEnvelope{ID: "t_" + method, Method: method, Params: b})
	}

	if r := runRPC("project.create", map[string]any{
		"id": "p_test", "name": "test-repo", "workspacePath": repoDir,
	}); r.OK == nil || !*r.OK {
		t.Fatalf("project.create failed: %+v", r)
	}

	if r := runRPC("git.status", map[string]any{"projectId": "p_test"}); r.OK == nil || !*r.OK || !strings.Contains(string(r.Result), "main") {
		t.Fatalf("git.status unexpected: %s", string(r.Result))
	}

	if r := runRPC("workspace.scripts.list", map[string]any{"projectId": "p_test"}); r.OK == nil || !*r.OK || !strings.Contains(string(r.Result), "npm_test") {
		t.Fatalf("workspace.scripts.list missing npm_test: %s", string(r.Result))
	}

	if r := runRPC("terminal.exec", map[string]any{"projectId": "p_test", "command": "echo term_ok"}); r.OK == nil || !*r.OK || !strings.Contains(string(r.Result), "term_ok") {
		t.Fatalf("terminal.exec failed: %s", string(r.Result))
	}

	// Studio image gen (falls back cleanly to raster PNG if no image API key in test env)
	if r := runRPC("studio.generateImage", map[string]any{"prompt": "minimalist monochrome architecture", "style": "极简几何", "ratio": "1:1"}); r.OK == nil || !*r.OK || !strings.Contains(string(r.Result), ".png") {
		t.Fatalf("studio.generateImage failed: %+v %s", r.Error, string(r.Result))
	}

	// Provider configure sets API key cleanly without leaking raw key in snapshot
	if r := runRPC("provider.configure", map[string]any{
		"provider": "Custom", "apiKey": "sk-test-secret", "baseUrl": "http://127.0.0.1:9999/v1", "customModels": []string{"m1"},
	}); r.OK == nil || !*r.OK {
		t.Fatalf("provider.configure failed: %s", r.Error)
	}
	snap := srv.Store.Snapshot()
	if snap.ProviderConfigs["Custom"].APIKey != "" || !snap.ProviderConfigs["Custom"].HasAPIKey {
		t.Fatalf("provider config leaked secret or missed HasAPIKey: %+v", snap.ProviderConfigs["Custom"])
	}
}
