package server

import (
	"encoding/base64"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
	"milo.nexusai/daemon/internal/ws"
)

func TestE2EEv1RejectsPlaintextRPCsAfterUpgrade(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	var pairInfo struct {
		ServerID string `json:"serverId"`
		PubKey   string `json:"pubKey"`
	}
	r := doAuthGet(t, hs.URL+"/v1/pair/offer", srv.Store.LocalAuthToken())
	_ = json.NewDecoder(r.Body).Decode(&pairInfo)
	r.Body.Close()

	priv, cliPub, _ := crypto.GenerateX25519KeyPair()
	sharedKey, err := crypto.DeriveSharedKey(priv, pairInfo.PubKey, pairInfo.ServerID)
	if err != nil {
		t.Fatal(err)
	}

	conn, err := ws.Dial(wsAddr, "/ws", localAuthHeaders(srv), 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	_, _, _ = conn.ReadMessage() // initial loopback snapshot

	upg, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "upg_v1",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]string{"clientPubKey": cliPub}),
	})
	if err := conn.WriteText(upg); err != nil {
		t.Fatal(err)
	}
	_, _, err = conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}

	// Send injected PLAINTEXT RPC after v1 upgrade — MUST be dropped!
	plainInjected, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "injected_plain",
		Method: "device.list",
		Params: mustJSON(map[string]any{}),
	})
	if err := conn.WriteText(plainInjected); err != nil {
		t.Fatal(err)
	}

	// Immediately send a valid encrypted RPC so we can observe responses without hanging
	validRPC, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "valid_enc",
		Method: "device.list",
		Params: mustJSON(map[string]any{}),
	})
	sealed, _ := crypto.SealWithRandomNonce(sharedKey[:], nil, validRPC)
	frame, _ := json.Marshal(map[string]string{"e2ee": base64.StdEncoding.EncodeToString(sealed)})
	if err := conn.WriteText(frame); err != nil {
		t.Fatal(err)
	}

	_, rawResp, err := conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var box struct {
		E2EE string `json:"e2ee"`
	}
	if json.Unmarshal(rawResp, &box) != nil || box.E2EE == "" {
		t.Fatalf("expected encrypted response, got: %s", string(rawResp))
	}
	pkt, _ := base64.StdEncoding.DecodeString(box.E2EE)
	plain, err := crypto.OpenChaCha20Poly1305(sharedKey[:], nil, pkt)
	if err != nil {
		t.Fatal(err)
	}
	var env proto.RpcEnvelope
	_ = json.Unmarshal(plain, &env)
	if env.ID == "injected_plain" {
		t.Fatalf("SECURITY VIOLATION: E2EE v1 executed injected plaintext RPC!")
	}
	if env.ID != "valid_enc" {
		t.Fatalf("expected valid_enc response, got %+v", env)
	}
}

func TestWSUpgradeEnforcesRequireDeviceApproval(t *testing.T) {
	srv, hs := setupTestServer(t)
	srv.Store.SetRequireDeviceApproval(true)
	offer, _ := srv.Store.BuildPairingOffer(store.OfferTTL)

	wsAddr := strings.TrimPrefix(hs.URL, "http://")
	// Spoof non-loopback via X-Forwarded-For so trustedLoopback == false
	headers := map[string]string{"X-Forwarded-For": "203.0.113.55"}
	if conn, err := ws.Dial(wsAddr, "/ws?offerToken="+offer.OfferToken, headers, 2*time.Second); err == nil {
		conn.Close()
		t.Fatalf("SECURITY VIOLATION: /ws?offerToken= bypassed RequireDeviceApproval=true")
	}
}

func TestDeviceRevokeDisconnectsActiveWS(t *testing.T) {
	srv, hs := setupTestServer(t)
	srv.Store.SetRequireDeviceApproval(true)
	_, cliPub, _ := crypto.GenerateX25519KeyPair()

	dev, _, _ := srv.Store.RegisterOrRequestDevice("mob_rev_1", "RevokePhone", "ios", "iOS", cliPub, "123-456", "DIRECT", "10.0.0.8")
	_, tok, ok := srv.Store.ApprovePairedDevice(dev.DeviceID)
	if !ok || tok == "" {
		t.Fatalf("approve failed")
	}

	wsAddr := strings.TrimPrefix(hs.URL, "http://")
	headers := map[string]string{
		"Authorization":   "Bearer " + tok,
		"X-Forwarded-For": "198.51.100.9",
	}
	conn, err := ws.Dial(wsAddr, "/ws", headers, 3*time.Second)
	if err != nil {
		t.Fatalf("authenticated WS dial failed: %v", err)
	}
	defer conn.Close()

	// Verify connection works before revocation
	req, _ := json.Marshal(proto.RpcEnvelope{ID: "pre_rev", Method: "device.list", Params: mustJSON(map[string]any{})})
	if err := conn.WriteText(req); err != nil {
		t.Fatal(err)
	}
	if _, _, err := conn.ReadMessage(); err != nil {
		t.Fatalf("pre-revoke RPC failed: %v", err)
	}

	// Revoke device via RPC
	revRes := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "rev_1",
		Method: "device.revoke",
		Params: mustJSON(map[string]string{"deviceId": dev.DeviceID}),
	})
	if revRes.OK == nil || !*revRes.OK {
		t.Fatalf("device.revoke failed: %+v", revRes)
	}

	// Active WS connection must close promptly!
	closedCh := make(chan error, 1)
	go func() {
		for {
			_, _, rErr := conn.ReadMessage()
			if rErr != nil {
				closedCh <- rErr
				return
			}
		}
	}()
	select {
	case <-closedCh:
	case <-time.After(2 * time.Second):
		t.Fatalf("SECURITY VIOLATION: revoked device WS remained open after device.revoke")
	}
}

func TestRPCContractFlatOKErrorResultPreservationAndAttachmentXSS(t *testing.T) {
	srv, hs := setupTestServer(t)

	// 1. workspace.scripts.start & stop return flat "ok"
	tmpDir := t.TempDir()
	startEnv := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "sc_start",
		Method: "workspace.scripts.start",
		Params: mustJSON(map[string]string{
			"workdir":  tmpDir,
			"scriptId": "test_echo",
			"command":  "sleep 5",
		}),
	})
	if startEnv.OK == nil || !*startEnv.OK {
		t.Fatalf("workspace.scripts.start failed: %+v", startEnv)
	}
	var startMap map[string]any
	_ = json.Unmarshal(startEnv.Result, &startMap)
	if okVal, _ := startMap["ok"].(bool); !okVal {
		t.Fatalf("expected flat ok=true on workspace.scripts.start, got %s", string(startEnv.Result))
	}
	if startMap["script"] == nil || startMap["id"] != "test_echo" {
		t.Fatalf("expected flat fields + script object on workspace.scripts.start, got %s", string(startEnv.Result))
	}

	stopEnv := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "sc_stop",
		Method: "workspace.scripts.stop",
		Params: mustJSON(map[string]string{
			"workdir":  tmpDir,
			"scriptId": "test_echo",
		}),
	})
	var stopMap map[string]any
	_ = json.Unmarshal(stopEnv.Result, &stopMap)
	if okVal, _ := stopMap["ok"].(bool); !okVal {
		t.Fatalf("expected flat ok=true on workspace.scripts.stop, got %s", string(stopEnv.Result))
	}

	// 2. reply(res, errMsg) preserves Result even when OK == false (e.g. session.mergeSubagent on missing session)
	mergeEnv := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "m_err",
		Method: "session.mergeSubagent",
		Params: mustJSON(map[string]string{"sessionId": "nonexistent_sub"}),
	})
	if mergeEnv.OK == nil || *mergeEnv.OK || mergeEnv.Error == "" {
		t.Fatalf("expected error envelope on missing subagent, got %+v", mergeEnv)
	}
	if len(mergeEnv.Result) == 0 {
		t.Fatalf("expected reply(res, errMsg) to preserve Result JSON payload on error")
	}

	// 3. Same-ms attachment uploads never collide, and .html/.svg served with attachment + sandbox CSP
	fn1, p1, err1 := srv.saveAttachmentBytes("poc.html", "file", []byte("<script>alert(1)</script>"))
	fn2, p2, err2 := srv.saveAttachmentBytes("poc.html", "file", []byte("<script>alert(2)</script>"))
	if err1 != nil || err2 != nil {
		t.Fatalf("saveAttachmentBytes failed: %v / %v", err1, err2)
	}
	if fn1 == fn2 || p1 == p2 {
		t.Fatalf("same-ms attachment uploads collided: %q == %q", fn1, fn2)
	}
	resp := doAuthGet(t, hs.URL+"/v1/attachments/"+fn1, srv.Store.LocalAuthToken())
	defer resp.Body.Close()
	if !strings.Contains(resp.Header.Get("Content-Disposition"), "attachment") {
		t.Fatalf("expected Content-Disposition: attachment for .html, got %q", resp.Header.Get("Content-Disposition"))
	}
	if !strings.Contains(resp.Header.Get("Content-Security-Policy"), "sandbox") {
		t.Fatalf("expected sandbox CSP for attachment, got %q", resp.Header.Get("Content-Security-Policy"))
	}
	if resp.Header.Get("X-Content-Type-Options") != "nosniff" {
		t.Fatalf("expected X-Content-Type-Options: nosniff")
	}
	_ = filepath.Base(p1)
	_ = os.Remove(p1)
	_ = os.Remove(p2)
}

func TestWSSlowRPCDoesNotBlockControlRPC(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	conn, err := ws.Dial(wsAddr, "/ws", localAuthHeaders(srv), 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	_, _, _ = conn.ReadMessage() // initial snapshot

	// Launch a 2-second slow terminal.exec RPC
	slowReq, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "slow_exec",
		Method: "terminal.exec",
		Params: mustJSON(map[string]any{"command": "sleep 2 && echo done", "timeoutSec": 5}),
	})
	if err := conn.WriteText(slowReq); err != nil {
		t.Fatal(err)
	}

	// Immediately send a fast control RPC on the SAME WS connection
	t0 := time.Now()
	fastReq, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "fast_ctrl",
		Method: "device.list",
		Params: mustJSON(map[string]any{}),
	})
	if err := conn.WriteText(fastReq); err != nil {
		t.Fatal(err)
	}

	for {
		_, raw, rErr := conn.ReadMessage()
		if rErr != nil {
			t.Fatal(rErr)
		}
		var env proto.RpcEnvelope
		if json.Unmarshal(raw, &env) != nil {
			continue
		}
		if env.ID == "fast_ctrl" {
			elapsed := time.Since(t0)
			if elapsed > 1*time.Second {
				t.Fatalf("HoL blocking detected! fast control RPC took %v behind 2s terminal.exec", elapsed)
			}
			return
		}
		if env.ID == "slow_exec" {
			t.Fatalf("HoL blocking detected: slow_exec finished before fast_ctrl")
		}
	}
}

func TestRepeatE2EEUpgradeRepliesAndResetsCounters(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	var pairInfo struct {
		ServerID string `json:"serverId"`
		PubKey   string `json:"pubKey"`
	}
	r := doAuthGet(t, hs.URL+"/v1/pair/offer", srv.Store.LocalAuthToken())
	_ = json.NewDecoder(r.Body).Decode(&pairInfo)
	r.Body.Close()

	conn, err := ws.Dial(wsAddr, "/ws?e2ee=1", localAuthHeaders(srv), 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()

	// First nk-v2 upgrade
	priv1, pub1, _ := crypto.GenerateX25519KeyPair()
	c2s1, s2c1, _, err := crypto.DeriveDirectionalSession(priv1, pairInfo.PubKey, pairInfo.ServerID)
	if err != nil {
		t.Fatal(err)
	}
	upg1, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "upg_1",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]string{"clientPubKey": pub1, "protocol": "nk-v2"}),
	})
	if err := conn.WriteText(upg1); err != nil {
		t.Fatal(err)
	}
	_, raw1, err := conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var env1 proto.RpcEnvelope
	_ = json.Unmarshal(raw1, &env1)
	if env1.ID != "upg_1" || env1.OK == nil || !*env1.OK {
		t.Fatalf("first upgrade failed: %s", string(raw1))
	}

	// Send SECOND nk-v2 upgrade encrypted under session 1 keys
	priv2, pub2, _ := crypto.GenerateX25519KeyPair()
	c2s2, s2c2, _, err := crypto.DeriveDirectionalSession(priv2, pairInfo.PubKey, pairInfo.ServerID)
	if err != nil {
		t.Fatal(err)
	}
	upg2Plain, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "upg_2",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]string{"clientPubKey": pub2, "protocol": "nk-v2"}),
	})
	sealedUpg2, _ := crypto.SealCounterFrameAppend(nil, c2s1[:], crypto.DirClientToServer, 1, upg2Plain)
	frameUpg2, _ := json.Marshal(map[string]string{"e2ee2": base64.StdEncoding.EncodeToString(sealedUpg2)})
	if err := conn.WriteText(frameUpg2); err != nil {
		t.Fatal(err)
	}

	// Reply to upg_2 MUST arrive encrypted under session 1 s2c1 counter 1
	_, raw2, err := conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var box2 struct {
		E2EE2 string `json:"e2ee2"`
	}
	if json.Unmarshal(raw2, &box2) != nil || box2.E2EE2 == "" {
		t.Fatalf("expected encrypted upg_2 reply under prior cipher, got %s", string(raw2))
	}
	pkt2, _ := base64.StdEncoding.DecodeString(box2.E2EE2)
	var win1 crypto.ReplayWindow
	plain2, err := crypto.OpenCounterFrame(s2c1[:], crypto.DirServerToClient, &win1, pkt2)
	if err != nil {
		t.Fatalf("failed decrypting upg_2 reply under session 1: %v", err)
	}
	var env2 proto.RpcEnvelope
	_ = json.Unmarshal(plain2, &env2)
	if env2.ID != "upg_2" || env2.OK == nil || !*env2.OK {
		t.Fatalf("second upgrade reply invalid: %+v", env2)
	}

	// Subsequent RPC encrypted under session 2 keys starting at counter 1 MUST work cleanly!
	rpcPlain, _ := json.Marshal(proto.RpcEnvelope{ID: "post_rekey", Method: "device.list", Params: mustJSON(map[string]any{})})
	sealedRPC, _ := crypto.SealCounterFrameAppend(nil, c2s2[:], crypto.DirClientToServer, 1, rpcPlain)
	frameRPC, _ := json.Marshal(map[string]string{"e2ee2": base64.StdEncoding.EncodeToString(sealedRPC)})
	if err := conn.WriteText(frameRPC); err != nil {
		t.Fatal(err)
	}

	_, raw3, err := conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var box3 struct {
		E2EE2 string `json:"e2ee2"`
	}
	_ = json.Unmarshal(raw3, &box3)
	pkt3, _ := base64.StdEncoding.DecodeString(box3.E2EE2)
	var win2 crypto.ReplayWindow
	plain3, err := crypto.OpenCounterFrame(s2c2[:], crypto.DirServerToClient, &win2, pkt3)
	if err != nil {
		t.Fatalf("failed decrypting post-rekey RPC reply under session 2 counter 1: %v", err)
	}
	var env3 proto.RpcEnvelope
	_ = json.Unmarshal(plain3, &env3)
	if env3.ID != "post_rekey" || env3.OK == nil || !*env3.OK {
		t.Fatalf("post-rekey RPC failed: %+v", env3)
	}
}

func TestProviderConfigureClearKeyPreservesBaseURLAndCustomModels(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	enabled := true
	srv.Store.SetProviderSecret("DeepSeek", store.ProviderSecretEntry{
		APIKey:       "sk-test-123456",
		BaseURL:      "https://proxy.example.com/v1",
		DefaultModel: "deepseek-reasoner",
		CustomModels: []string{"deepseek-v4"},
		Enabled:      &enabled,
	})

	conn, err := ws.Dial(wsAddr, "/ws", localAuthHeaders(srv), 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	_, _, _ = conn.ReadMessage() // initial loopback snapshot

	reqBytes, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "clr_1",
		Method: "provider.configure",
		Params: mustJSON(map[string]any{"provider": "DeepSeek", "clearApiKey": true}),
	})
	if err := conn.WriteText(reqBytes); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 6; i++ {
		_, raw, rErr := conn.ReadMessage()
		if rErr != nil {
			t.Fatal(rErr)
		}
		var env proto.RpcEnvelope
		if json.Unmarshal(raw, &env) == nil && env.ID == "clr_1" {
			if env.OK == nil || !*env.OK {
				t.Fatalf("provider.configure clearApiKey failed: %+v", env)
			}
			break
		}
	}
	sec := srv.Store.ProviderSecrets()["DeepSeek"]
	if sec.APIKey != "" {
		t.Fatalf("expected APIKey cleared, got %q", sec.APIKey)
	}
	if sec.BaseURL != "https://proxy.example.com/v1" || sec.DefaultModel != "deepseek-reasoner" || len(sec.CustomModels) != 1 || sec.CustomModels[0] != "deepseek-v4" || sec.Enabled == nil || !*sec.Enabled {
		t.Fatalf("expected clearApiKey to preserve baseUrl/defaultModel/customModels/enabled, got %+v", sec)
	}
}
