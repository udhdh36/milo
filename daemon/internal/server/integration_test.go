package server

import (
	"bytes"
	"crypto/ecdh"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/orchestrator"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/relay"
	"milo.nexusai/daemon/internal/store"
	"milo.nexusai/daemon/internal/ws"
)

func setupTestServer(t *testing.T) (*Server, *httptest.Server) {
	t.Helper()
	st, err := store.New(t.TempDir(), 0, "")
	if err != nil {
		t.Fatal(err)
	}
	// Fresh installs require device approval; most tests exercise the open pairing path and opt in
	// to approval explicitly where they test it.
	st.SetRequireDeviceApproval(false)
	eng := orchestrator.New(st)
	hub := relay.NewHub()
	srv := New(st, eng, hub)
	hs := httptest.NewServer(srv.Handler())
	t.Cleanup(func() {
		hs.Close()
		srv.StopRelayClient()
		eng.Stop()
		st.Close()
	})
	return srv, hs
}

func localAuthHeaders(srv *Server) map[string]string {
	return map[string]string{"Authorization": "Bearer " + srv.Store.LocalAuthToken()}
}

func doAuthGet(t *testing.T, rawURL, token string) *http.Response {
	t.Helper()
	req, err := http.NewRequest(http.MethodGet, rawURL, nil)
	if err != nil {
		t.Fatal(err)
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	return resp
}

func TestHTTPPairWSUpgradeE2EEAndRPC(t *testing.T) {
	srv, hs := setupTestServer(t)

	// 1. Check /v1/health
	resp, err := http.Get(hs.URL + "/v1/health")
	if err != nil || resp.StatusCode != 200 {
		t.Fatalf("health check failed: %v", err)
	}
	resp.Body.Close()

	// 2. Fetch signed pairing offer and exchange for HMAC device token
	var pairInfo struct {
		Offer    crypto.PairingOffer `json:"offer"`
		OfferURI string              `json:"offerUri"`
		ServerID string              `json:"serverId"`
		PubKey   string              `json:"pubKey"`
	}
	r2 := doAuthGet(t, hs.URL+"/v1/pair/offer", srv.Store.LocalAuthToken())
	_ = json.NewDecoder(r2.Body).Decode(&pairInfo)
	r2.Body.Close()
	if pairInfo.Offer.OfferToken == "" || pairInfo.ServerID == "" {
		t.Fatalf("empty pair offer info: %+v", pairInfo)
	}

	priv, cliPub, _ := crypto.GenerateX25519KeyPair()
	exReq, _ := json.Marshal(map[string]string{
		"offerToken":   pairInfo.Offer.OfferToken,
		"clientPubKey": cliPub,
		"deviceName":   "TestPhone",
	})
	r3, err := http.Post(hs.URL+"/v1/pair/exchange", "application/json", strings.NewReader(string(exReq)))
	if err != nil || r3.StatusCode != 200 {
		t.Fatalf("pair exchange failed: %v", err)
	}
	var exResp struct {
		OK          bool   `json:"ok"`
		DeviceToken string `json:"deviceToken"`
		HostPubKey  string `json:"hostPubKey"`
		ServerID    string `json:"serverId"`
	}
	_ = json.NewDecoder(r3.Body).Decode(&exResp)
	r3.Body.Close()
	if !exResp.OK || exResp.DeviceToken == "" || exResp.HostPubKey == "" {
		t.Fatalf("bad pair exchange resp: %+v", exResp)
	}

	// 3. Connect WS client and receive initial sync.snapshot
	wsAddr := strings.TrimPrefix(hs.URL, "http://")
	conn, err := ws.Dial(wsAddr, "/ws", localAuthHeaders(srv), 3*time.Second)
	if err != nil {
		t.Fatalf("ws dial: %v", err)
	}
	defer conn.Close()

	_, rawSnap, err := conn.ReadMessage()
	if err != nil {
		t.Fatalf("read initial snapshot: %v", err)
	}
	var snapEnv proto.RpcEnvelope
	if err := json.Unmarshal(rawSnap, &snapEnv); err != nil || snapEnv.Type != proto.EventSyncSnapshot || snapEnv.Snapshot == nil {
		t.Fatalf("expected sync.snapshot, got: %s", string(rawSnap))
	}

	// 4. Upgrade channel to E2EE ChaCha20-Poly1305
	upgBytes, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "rpc_upg",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]string{"clientPubKey": cliPub}),
	})
	if err := conn.WriteText(upgBytes); err != nil {
		t.Fatal(err)
	}
	_, rawUpg, err := conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var upgResp proto.RpcEnvelope
	_ = json.Unmarshal(rawUpg, &upgResp)
	if upgResp.ID != "rpc_upg" || upgResp.OK == nil || !*upgResp.OK {
		t.Fatalf("e2ee.upgrade failed: %s", string(rawUpg))
	}
	sharedKey, err := crypto.DeriveSharedKey(priv, exResp.HostPubKey, exResp.ServerID)
	if err != nil {
		t.Fatal(err)
	}

	sendEncryptedRPC := func(id, method string, params any) {
		rawRPC, _ := json.Marshal(proto.RpcEnvelope{
			ID:     id,
			Method: method,
			Params: mustJSON(params),
		})
		sealed, err := crypto.SealWithRandomNonce(sharedKey[:], nil, rawRPC)
		if err != nil {
			t.Fatal(err)
		}
		frame, _ := json.Marshal(map[string]string{
			"e2ee": base64.StdEncoding.EncodeToString(sealed),
		})
		if err := conn.WriteText(frame); err != nil {
			t.Fatal(err)
		}
	}

	readDecrypted := func() proto.RpcEnvelope {
		_, raw, err := conn.ReadMessage()
		if err != nil {
			t.Fatal(err)
		}
		var box struct {
			E2EE string `json:"e2ee"`
		}
		if json.Unmarshal(raw, &box) != nil || box.E2EE == "" {
			t.Fatalf("expected e2ee encrypted frame after upgrade, got: %s", string(raw))
		}
		pkt, _ := base64.StdEncoding.DecodeString(box.E2EE)
		plain, err := crypto.OpenChaCha20Poly1305(sharedKey[:], nil, pkt)
		if err != nil {
			t.Fatalf("failed decrypting server E2EE frame: %v", err)
		}
		var out proto.RpcEnvelope
		_ = json.Unmarshal(plain, &out)
		return out
	}

	// 5. Execute real encrypted RPC: sandbox.eval with zsh + python3
	sendEncryptedRPC("rpc_sb", "sandbox.eval", map[string]string{
		"language": "zsh",
		"code":     "echo $((21 * 2))",
	})
	seenResult := false
	for i := 0; i < 4 && !seenResult; i++ {
		ev := readDecrypted()
		if ev.ID == "rpc_sb" && ev.Type == proto.EventRpcResult {
			var sbOut struct {
				Output string `json:"output"`
			}
			_ = json.Unmarshal(ev.Result, &sbOut)
			if sbOut.Output != "42" {
				t.Fatalf("expected sandbox output 42, got %q", sbOut.Output)
			}
			seenResult = true
		}
	}
	if !seenResult {
		t.Fatalf("did not receive encrypted sandbox.eval rpc.result")
	}

	// 6. Test subscriber delta broadcast across session.upsert -> chat.fork
	sendEncryptedRPC("rpc_fork", "chat.fork", map[string]any{
		"sourceSessionId": snapEnv.Snapshot.Sessions[0].ID,
	})
	gotForkDelta := false
	gotForkResult := false
	for i := 0; i < 6 && (!gotForkDelta || !gotForkResult); i++ {
		ev := readDecrypted()
		if ev.Type == proto.EventSyncDelta && ev.Delta != nil && ev.Delta.Session != nil {
			gotForkDelta = true
		}
		if ev.ID == "rpc_fork" && ev.Type == proto.EventRpcResult {
			gotForkResult = true
		}
	}
	if !gotForkDelta || !gotForkResult {
		t.Fatalf("expected both fork delta & rpc result: delta=%v result=%v", gotForkDelta, gotForkResult)
	}
	_ = srv
}

type noopSub struct{ count int }

func (n *noopSub) SendBytes(b []byte) { n.count += len(b) }

func BenchmarkWSBroadcastDelta(b *testing.B) {
	st, err := store.New(b.TempDir(), 0, "")
	if err != nil {
		b.Fatal(err)
	}
	sub := &noopSub{}
	st.AddSubscriber(sub)
	defer st.RemoveSubscriber(sub)
	env := proto.RpcEnvelope{
		Type: proto.EventSyncDelta,
		Delta: &proto.DeltaPatch{
			Kind:       "messageChunk",
			SessionID:  "sess_home",
			MessageID:  "m_1",
			TextAppend: "token ",
		},
		TimestampMs: time.Now().UnixMilli(),
	}
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		st.BroadcastEnvelope(env)
	}
}

func TestConcurrentE2EEClientsSoak(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	var pairInfo struct {
		ServerID string `json:"serverId"`
		PubKey   string `json:"pubKey"`
	}
	resp := doAuthGet(t, hs.URL+"/v1/pair/offer", srv.Store.LocalAuthToken())
	_ = json.NewDecoder(resp.Body).Decode(&pairInfo)
	resp.Body.Close()

	const numClients = 12
	var wg sync.WaitGroup
	errs := make(chan error, numClients)

	for cid := 0; cid < numClients; cid++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			priv, cliPub, kErr := crypto.GenerateX25519KeyPair()
			if kErr != nil {
				errs <- kErr
				return
			}
			sharedKey, kErr := crypto.DeriveSharedKey(priv, pairInfo.PubKey, pairInfo.ServerID)
			if kErr != nil {
				errs <- kErr
				return
			}
			conn, dErr := ws.Dial(wsAddr, "/ws", localAuthHeaders(srv), 5*time.Second)
			if dErr != nil {
				errs <- dErr
				return
			}
			defer conn.Close()

			if _, _, rErr := conn.ReadMessage(); rErr != nil {
				errs <- rErr
				return
			}
			upgBytes, _ := json.Marshal(proto.RpcEnvelope{
				ID:     fmt.Sprintf("upg_%d", idx),
				Method: "e2ee.upgrade",
				Params: mustJSON(map[string]string{"clientPubKey": cliPub}),
			})
			if wErr := conn.WriteText(upgBytes); wErr != nil {
				errs <- wErr
				return
			}
			upgID := fmt.Sprintf("upg_%d", idx)
			gotUpg := false
			for tries := 0; tries < 100 && !gotUpg; tries++ {
				_, rawUpg, rErr := conn.ReadMessage()
				if rErr != nil {
					errs <- rErr
					return
				}
				var upgEnv proto.RpcEnvelope
				if json.Unmarshal(rawUpg, &upgEnv) == nil && upgEnv.ID == upgID && upgEnv.Type == proto.EventRpcResult {
					gotUpg = true
				}
			}
			if !gotUpg {
				errs <- fmt.Errorf("client %d did not receive %s rpc.result", idx, upgID)
				return
			}

			for round := 0; round < 5; round++ {
				rpcID := fmt.Sprintf("c%d_r%d", idx, round)
				plainRPC, _ := json.Marshal(proto.RpcEnvelope{
					ID:     rpcID,
					Method: "chat.fork",
					Params: mustJSON(map[string]any{"sourceSessionId": "sess_home"}),
				})
				sealed, sErr := crypto.SealWithRandomNonce(sharedKey[:], nil, plainRPC)
				if sErr != nil {
					errs <- sErr
					return
				}
				frame, _ := json.Marshal(map[string]string{
					"e2ee": base64.StdEncoding.EncodeToString(sealed),
				})
				if wErr := conn.WriteText(frame); wErr != nil {
					errs <- wErr
					return
				}
				gotRPC := false
				for tries := 0; tries < 250 && !gotRPC; tries++ {
					_, raw, rErr := conn.ReadMessage()
					if rErr != nil {
						errs <- rErr
						return
					}
					var box struct {
						E2EE string `json:"e2ee"`
					}
					if json.Unmarshal(raw, &box) != nil || box.E2EE == "" {
						errs <- fmt.Errorf("client %d received plaintext after upgrade: %s", idx, string(raw))
						return
					}
					pkt, _ := base64.StdEncoding.DecodeString(box.E2EE)
					dec, oErr := crypto.OpenChaCha20Poly1305(sharedKey[:], nil, pkt)
					if oErr != nil {
						errs <- oErr
						return
					}
					var ev proto.RpcEnvelope
					if json.Unmarshal(dec, &ev) == nil && ev.ID == rpcID && ev.Type == proto.EventRpcResult {
						gotRPC = true
					}
				}
				if !gotRPC {
					errs <- fmt.Errorf("client %d round %d missed rpc result", idx, round)
					return
				}
			}
		}(cid)
	}
	wg.Wait()
	close(errs)
	for err := range errs {
		if err != nil {
			t.Fatalf("concurrent E2EE soak failure: %v", err)
		}
	}
	_ = srv
}

func TestNKv2OfferPairingAndDeviceApprovalLifecycle(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	// 1. Enable T3-style RequireDeviceApproval
	srv.Store.SetRequireDeviceApproval(true)

	// 2. Fetch #offer= pairing URI
	offerResp := doAuthGet(t, hs.URL+"/v1/pair/offer", srv.Store.LocalAuthToken())
	var offerDoc struct {
		OK       bool   `json:"ok"`
		OfferURI string `json:"offerUri"`
	}
	_ = json.NewDecoder(offerResp.Body).Decode(&offerDoc)
	offerResp.Body.Close()
	if !offerDoc.OK || !strings.HasPrefix(offerDoc.OfferURI, "milo://pair#offer=") {
		t.Fatalf("invalid /v1/pair/offer response: %+v", offerDoc)
	}
	parsedOffer, err := crypto.DecodePairingOfferURI(offerDoc.OfferURI)
	if err != nil {
		t.Fatal(err)
	}

	// 3. Exchange offerToken with clientPubKey -> returns pendingApproval=true
	cliPriv, cliPub, _ := crypto.GenerateX25519KeyPair()
	exReq, _ := json.Marshal(map[string]string{
		"offerToken":   parsedOffer.OfferToken,
		"clientPubKey": cliPub,
		"deviceName":   "MyPhone",
		"deviceId":     "mob_approval_1",
	})
	rEx, err := http.Post(hs.URL+"/v1/pair/exchange", "application/json", strings.NewReader(string(exReq)))
	if err != nil {
		t.Fatal(err)
	}
	var exRes struct {
		OK              bool   `json:"ok"`
		PendingApproval bool   `json:"pendingApproval"`
		DeviceID        string `json:"deviceId"`
		ApprovalCode    string `json:"approvalCode"`
		SafetyFP        string `json:"safetyFingerprint"`
	}
	_ = json.NewDecoder(rEx.Body).Decode(&exRes)
	rEx.Body.Close()
	if exRes.OK || !exRes.PendingApproval || exRes.ApprovalCode == "" || exRes.SafetyFP == "" {
		t.Fatalf("expected pending approval, got: %+v", exRes)
	}

	// 4. Approve via approvalCode, poll /v1/pair/status -> receives valid token
	dev, _, ok := srv.Store.ApprovePairedDevice(exRes.ApprovalCode)
	if !ok || dev == nil || dev.Status != "APPROVED" {
		t.Fatalf("ApprovePairedDevice failed")
	}
	stResp, err := http.Get(hs.URL + "/v1/pair/status?deviceId=" + exRes.DeviceID + "&approvalCode=" + exRes.ApprovalCode)
	if err != nil {
		t.Fatal(err)
	}
	var stBody struct {
		OK          bool   `json:"ok"`
		Status      string `json:"status"`
		DeviceToken string `json:"deviceToken"`
	}
	_ = json.NewDecoder(stResp.Body).Decode(&stBody)
	stResp.Body.Close()
	if !stBody.OK || stBody.Status != "APPROVED" || stBody.DeviceToken == "" {
		t.Fatalf("expected approved token from /v1/pair/status, got %+v", stBody)
	}

	// 5. Connect /ws?e2ee=1 (NO plaintext snapshot before e2ee.upgrade!) and upgrade to nk-v2
	conn, err := ws.Dial(wsAddr, "/ws?e2ee=1", map[string]string{"Authorization": "Bearer " + stBody.DeviceToken}, 3*time.Second)
	if err != nil {
		t.Fatalf("ws dial failed: %v", err)
	}
	defer conn.Close()

	upgBytes, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "upg_v2",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]string{"clientPubKey": cliPub, "protocol": "nk-v2"}),
	})
	if err := conn.WriteText(upgBytes); err != nil {
		t.Fatal(err)
	}
	_, rawUpg, err := conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var upgEnv proto.RpcEnvelope
	if err := json.Unmarshal(rawUpg, &upgEnv); err != nil || upgEnv.ID != "upg_v2" || upgEnv.OK == nil || !*upgEnv.OK {
		t.Fatalf("expected upg_v2 as FIRST WS frame under ?e2ee=1, got: %s", string(rawUpg))
	}

	c2s, s2c, fp, err := crypto.DeriveDirectionalSession(cliPriv, parsedOffer.HostPubKey, parsedOffer.ServerID)
	if err != nil || crypto.FormatSafetyCode(fp) != exRes.SafetyFP {
		t.Fatalf("safety fingerprint mismatch: %v", err)
	}

	// Send counter-nonced hello over {"e2ee2":...}
	helloBytes, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "hello_v2",
		Method: "hello",
		Params: mustJSON(map[string]any{"lastRev": 0}),
	})
	sealedHello, _ := crypto.SealCounterFrameAppend(nil, c2s[:], crypto.DirClientToServer, 1, helloBytes)
	frame, _ := json.Marshal(map[string]string{"e2ee2": base64.StdEncoding.EncodeToString(sealedHello)})
	if err := conn.WriteText(frame); err != nil {
		t.Fatal(err)
	}
	_, encSnapRaw, err := conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var box struct {
		E2EE2 string `json:"e2ee2"`
	}
	if json.Unmarshal(encSnapRaw, &box) != nil || box.E2EE2 == "" {
		t.Fatalf("expected e2ee2 encrypted hello snapshot, got %s", string(encSnapRaw))
	}
	pkt, _ := base64.StdEncoding.DecodeString(box.E2EE2)
	var win crypto.ReplayWindow
	plainSnap, err := crypto.OpenCounterFrame(s2c[:], crypto.DirServerToClient, &win, pkt)
	if err != nil {
		t.Fatalf("open e2ee2 snapshot failed: %v", err)
	}
	var snapEnv proto.RpcEnvelope
	if err := json.Unmarshal(plainSnap, &snapEnv); err != nil || snapEnv.Type != proto.EventSyncSnapshot || snapEnv.Snapshot == nil {
		t.Fatalf("expected sync.snapshot inside e2ee2, got %s", string(plainSnap))
	}

	// 6. Revoke device -> token must immediately become invalid
	if !srv.Store.RevokePairedDevice(exRes.DeviceID) {
		t.Fatalf("RevokePairedDevice failed")
	}
	if srv.Store.VerifyDeviceToken(stBody.DeviceToken) {
		t.Fatalf("revoked device token must be rejected")
	}
}

func TestForwardingHeaderLoopbackSpoofAndOrphanCleanup(t *testing.T) {
	srv, hs := setupTestServer(t)

	// 1. Clean loopback request with local auth token to /v1/host/info returns non-empty pairingOfferUri
	respClean := doAuthGet(t, hs.URL+"/v1/host/info", srv.Store.LocalAuthToken())
	var cleanInfo proto.HostInfo
	_ = json.NewDecoder(respClean.Body).Decode(&cleanInfo)
	respClean.Body.Close()
	if respClean.StatusCode != http.StatusOK || cleanInfo.PairingOfferURI == "" {
		t.Fatalf("expected 200 with pairingOfferUri on authorized loopback /v1/host/info, got status=%d uri=%q", respClean.StatusCode, cleanInfo.PairingOfferURI)
	}

	// 2. Spoofed proxy headers over loopback must strip secrets on /v1/host/info and reject /v1/pair/offer & /v1/attachments/
	for _, hdr := range []string{"X-Forwarded-For", "Forwarded", "CF-Connecting-IP"} {
		val := "203.0.113.10"
		if hdr == "Forwarded" {
			val = "for=203.0.113.10"
		}
		req, _ := http.NewRequest(http.MethodGet, hs.URL+"/v1/host/info", nil)
		req.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
		req.Header.Set(hdr, val)
		respSpoof, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		var spoofInfo proto.HostInfo
		_ = json.NewDecoder(respSpoof.Body).Decode(&spoofInfo)
		respSpoof.Body.Close()
		if spoofInfo.PairingOfferURI != "" {
			t.Fatalf("expected secrets redacted when %s header present on /v1/host/info, got %+v", hdr, spoofInfo)
		}

		offerReq, _ := http.NewRequest(http.MethodGet, hs.URL+"/v1/pair/offer", nil)
		offerReq.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
		offerReq.Header.Set(hdr, val)
		offerResp, err := http.DefaultClient.Do(offerReq)
		if err != nil {
			t.Fatal(err)
		}
		offerResp.Body.Close()
		if offerResp.StatusCode == http.StatusOK {
			t.Fatalf("expected non-200 when %s header present on /v1/pair/offer", hdr)
		}

		attReq, _ := http.NewRequest(http.MethodGet, hs.URL+"/v1/attachments/test.txt", nil)
		attReq.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
		attReq.Header.Set(hdr, val)
		attResp, err := http.DefaultClient.Do(attReq)
		if err != nil {
			t.Fatal(err)
		}
		attResp.Body.Close()
		if attResp.StatusCode != http.StatusUnauthorized {
			t.Fatalf("expected 401 on unauthenticated /v1/attachments/ with %s, got %d", hdr, attResp.StatusCode)
		}
	}

	// 3. DeltasSince edge cases (0 or future rev must fail cleanly)
	if _, ok := srv.Store.DeltasSince(0); ok {
		t.Fatalf("expected DeltasSince(0) to return ok=false")
	}
	if _, ok := srv.Store.DeltasSince(999999); ok {
		t.Fatalf("expected DeltasSince(future) to return ok=false")
	}

	// 4. Reloading persisted workspace_state.json sanitizes orphan RUNNING flags
	dir := t.TempDir()
	seeded := map[string]any{
		"serverId": "srv_orphan_test",
		"rev":      12,
		"sessions": []map[string]any{
			{
				"id":             "s_orphan",
				"title":          "Interrupted",
				"isRunning":      true,
				"updatedAt":      "进行中",
				"subagentStatus": "RUNNING",
				"messages":       []any{},
			},
		},
		"bots": []map[string]any{
			{
				"id":       "b_orphan",
				"name":     "OrphanBot",
				"runState": "RUNNING",
			},
		},
		"botConversations": []map[string]any{
			{
				"id":       "bc_orphan",
				"botId":    "b_orphan",
				"runState": "RUNNING",
				"messages": []any{},
			},
		},
	}
	rawSeed, _ := json.Marshal(seeded)
	if err := os.WriteFile(filepath.Join(dir, "workspace_state.json"), rawSeed, 0o600); err != nil {
		t.Fatal(err)
	}
	reloaded, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatal(err)
	}
	defer reloaded.FlushNow()
	snap := reloaded.Snapshot()
	if len(snap.Sessions) == 0 || snap.Sessions[0].IsRunning || snap.Sessions[0].UpdatedAt == "进行中" || snap.Sessions[0].SubagentStatus == "RUNNING" {
		t.Fatalf("expected orphan running session flags sanitized on load, got %+v", snap.Sessions)
	}
	if len(snap.Bots) == 0 || snap.Bots[0].RunState == "RUNNING" {
		t.Fatalf("expected orphan running bot sanitized on load, got %+v", snap.Bots)
	}
	if len(snap.BotConversations) == 0 || snap.BotConversations[0].RunState == "RUNNING" {
		t.Fatalf("expected orphan running botConv sanitized on load, got %+v", snap.BotConversations)
	}
}

func TestSettingsUpdatePreservesDefaultModelAndPermissionAcrossPartialUpdates(t *testing.T) {
	srv, _ := setupTestServer(t)

	fullParams, _ := json.Marshal(proto.ExecutionSettings{
		DefaultWorkspaceIsolation: "WORKTREE",
		DefaultProjectsRootPath:   "~/Workspace",
		WorktreeLocationMode:      "CENTRAL_CACHE",
		DefaultBranchPrefix:       "feat/",
		AutoInitGitOnCreate:       true,
		AutoPullBeforeWorktree:    true,
		MidTurnSendMode:           "QUEUE",
		DefaultProviderName:       "ChatGPT",
		DefaultModelName:          "GPT-5.4 Pro",
		DefaultReasoningEffort:    "MAX",
		DefaultModelPermission:    "FULL_ACCESS",
		DefaultFastMode:           boolPtr(true),
		AppLanguage:               "en-US",
	})
	resp1 := srv.executeSyncRPC(proto.RpcEnvelope{
		Type:   "req",
		ID:     "r1",
		Method: "settings.update",
		Params: fullParams,
	})
	if resp1.OK == nil || !*resp1.OK {
		t.Fatalf("expected settings.update to succeed, got error=%q", resp1.Error)
	}

	partialParams, _ := json.Marshal(proto.ExecutionSettings{
		DefaultWorkspaceIsolation: "LOCAL",
		DefaultProjectsRootPath:   "~/Workspace",
		WorktreeLocationMode:      "CENTRAL_CACHE",
		DefaultBranchPrefix:       "feat/",
		AutoInitGitOnCreate:       true,
		AutoPullBeforeWorktree:    true,
		MidTurnSendMode:           "STEER",
	})
	resp2 := srv.executeSyncRPC(proto.RpcEnvelope{
		Type:   "req",
		ID:     "r2",
		Method: "settings.update",
		Params: partialParams,
	})
	if resp2.OK == nil || !*resp2.OK {
		t.Fatalf("expected partial settings.update to succeed, got error=%q", resp2.Error)
	}

	got := srv.Store.Snapshot().Settings
	if got.MidTurnSendMode != "STEER" || got.DefaultWorkspaceIsolation != "LOCAL" {
		t.Fatalf("expected execution settings updated, got %+v", got)
	}
	if got.DefaultProviderName != "ChatGPT" || got.DefaultModelName != "GPT-5.4 Pro" ||
		got.DefaultReasoningEffort != "MAX" || got.DefaultModelPermission != "FULL_ACCESS" ||
		got.DefaultFastMode == nil || !*got.DefaultFastMode || got.AppLanguage != "EN" {
		t.Fatalf("expected default model, permission & normalized appLanguage preserved across partial update, got %+v", got)
	}
}

func boolPtr(b bool) *bool { return &b }

func TestAttachmentHTTPStreamingRangeChunkedAndWSRoundTrip(t *testing.T) {
	srv, hs := setupTestServer(t)

	// 1. Streaming HTTP upload with UTF-8/space filename + Range partial fetch (206)
	videoBytes := []byte("0123456789ABCDEFVIDEO")
	upReq, _ := http.NewRequest(http.MethodPost, hs.URL+"/v1/attachments?name=%E6%BC%94%E7%A4%BA%20%E8%A7%86%E9%A2%91.mp4&kind=VIDEO", bytes.NewReader(videoBytes))
	upReq.Header.Set("Content-Type", "application/octet-stream")
	upReq.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
	upResp, err := http.DefaultClient.Do(upReq)
	if err != nil {
		t.Fatal(err)
	}
	defer upResp.Body.Close()
	if upResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on streaming upload, got %d", upResp.StatusCode)
	}
	var upOut struct {
		OK           bool   `json:"ok"`
		FileName     string `json:"fileName"`
		LocalPath    string `json:"localPath"`
		DownloadPath string `json:"downloadPath"`
		SizeBytes    int64  `json:"sizeBytes"`
		MimeType     string `json:"mimeType"`
	}
	if err := json.NewDecoder(upResp.Body).Decode(&upOut); err != nil {
		t.Fatal(err)
	}
	if !upOut.OK || upOut.FileName == "" || upOut.LocalPath == "" || !strings.HasPrefix(upOut.DownloadPath, "/v1/attachments/") || upOut.SizeBytes != int64(len(videoBytes)) {
		t.Fatalf("unexpected streaming upload response: %+v", upOut)
	}

	rangeReq, _ := http.NewRequest(http.MethodGet, hs.URL+upOut.DownloadPath, nil)
	rangeReq.Header.Set("Range", "bytes=4-9")
	rangeReq.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
	rangeResp, err := http.DefaultClient.Do(rangeReq)
	if err != nil {
		t.Fatal(err)
	}
	defer rangeResp.Body.Close()
	partialBody, _ := io.ReadAll(rangeResp.Body)
	if rangeResp.StatusCode != http.StatusPartialContent || string(partialBody) != "456789" {
		t.Fatalf("expected 206 '456789', got status=%d body=%q", rangeResp.StatusCode, string(partialBody))
	}

	// 2. HTTP chunked append upload (uploadId/offset/eof)
	c1Req, _ := http.NewRequest(http.MethodPost, hs.URL+"/v1/attachments?name=chunked_note.txt&kind=FILE&uploadId=up_http_1&offset=0&eof=0", strings.NewReader("hello "))
	c1Req.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
	c1Resp, err := http.DefaultClient.Do(c1Req)
	if err != nil {
		t.Fatal(err)
	}
	c1Resp.Body.Close()
	if c1Resp.StatusCode != http.StatusOK {
		t.Fatalf("chunk 1 failed with status %d", c1Resp.StatusCode)
	}

	c2Req, _ := http.NewRequest(http.MethodPost, hs.URL+"/v1/attachments?name=chunked_note.txt&kind=FILE&uploadId=up_http_1&offset=6&eof=1", strings.NewReader("world"))
	c2Req.Header.Set("Authorization", "Bearer "+srv.Store.LocalAuthToken())
	c2Resp, err := http.DefaultClient.Do(c2Req)
	if err != nil {
		t.Fatal(err)
	}
	defer c2Resp.Body.Close()
	var c2Out struct {
		OK        bool   `json:"ok"`
		Done      bool   `json:"done"`
		LocalPath string `json:"localPath"`
		SizeBytes int64  `json:"sizeBytes"`
	}
	_ = json.NewDecoder(c2Resp.Body).Decode(&c2Out)
	if !c2Out.OK || !c2Out.Done || c2Out.SizeBytes != 11 {
		t.Fatalf("expected chunked upload completion size 11, got %+v", c2Out)
	}
	savedTxt, err := os.ReadFile(c2Out.LocalPath)
	if err != nil || string(savedTxt) != "hello world" {
		t.Fatalf("expected saved file 'hello world', got %q err=%v", string(savedTxt), err)
	}

	// 3. WS RPC attachment.uploadChunk + attachment.fetchChunk round-trip with PNG sniffing
	pngBytes := []byte{0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02, 0x03, 0x04}
	u1P, _ := json.Marshal(map[string]any{
		"uploadId":   "ws_up_1",
		"name":       "shot.png",
		"kind":       "IMAGE",
		"offset":     0,
		"dataBase64": base64.StdEncoding.EncodeToString(pngBytes[:6]),
		"eof":        false,
	})
	u1R := srv.executeSyncRPC(proto.RpcEnvelope{Type: "req", ID: "uc1", Method: "attachment.uploadChunk", Params: u1P})
	if u1R.OK == nil || !*u1R.OK {
		t.Fatalf("attachment.uploadChunk 1 failed: %s", u1R.Error)
	}
	u2P, _ := json.Marshal(map[string]any{
		"uploadId":   "ws_up_1",
		"name":       "shot.png",
		"kind":       "IMAGE",
		"offset":     6,
		"dataBase64": base64.StdEncoding.EncodeToString(pngBytes[6:]),
		"eof":        true,
	})
	u2R := srv.executeSyncRPC(proto.RpcEnvelope{Type: "req", ID: "uc2", Method: "attachment.uploadChunk", Params: u2P})
	if u2R.OK == nil || !*u2R.OK {
		t.Fatalf("attachment.uploadChunk 2 failed: %s", u2R.Error)
	}
	rawU2, _ := json.Marshal(u2R.Result)
	var wsUpRes struct {
		FileName string `json:"fileName"`
		MimeType string `json:"mimeType"`
	}
	_ = json.Unmarshal(rawU2, &wsUpRes)
	if wsUpRes.FileName == "" || wsUpRes.MimeType != "image/png" {
		t.Fatalf("expected PNG mimeType from uploadChunk, got %+v", wsUpRes)
	}

	var fetched bytes.Buffer
	offset := int64(0)
	for {
		fP, _ := json.Marshal(map[string]any{
			"fileName": wsUpRes.FileName,
			"offset":   offset,
			"length":   5,
		})
		fR := srv.executeSyncRPC(proto.RpcEnvelope{Type: "req", ID: fmt.Sprintf("fc_%d", offset), Method: "attachment.fetchChunk", Params: fP})
		if fR.OK == nil || !*fR.OK {
			t.Fatalf("attachment.fetchChunk failed: %s", fR.Error)
		}
		rawF, _ := json.Marshal(fR.Result)
		var fRes struct {
			DataBase64 string `json:"dataBase64"`
			EOF        bool   `json:"eof"`
		}
		_ = json.Unmarshal(rawF, &fRes)
		chunk, decErr := base64.StdEncoding.DecodeString(fRes.DataBase64)
		if decErr != nil {
			t.Fatal(decErr)
		}
		fetched.Write(chunk)
		offset += int64(len(chunk))
		if fRes.EOF {
			break
		}
	}
	if !bytes.Equal(fetched.Bytes(), pngBytes) {
		t.Fatalf("fetchChunk round-trip mismatch: got %x want %x", fetched.Bytes(), pngBytes)
	}
}

func TestPairLandingRespectsAcceptLanguageAndAppLanguage(t *testing.T) {
	srv, hs := setupTestServer(t)

	// 1. Default ZH_CN without Accept-Language renders Chinese landing page.
	reqZh, _ := http.NewRequest(http.MethodGet, hs.URL+"/pair", nil)
	respZh, err := http.DefaultClient.Do(reqZh)
	if err != nil {
		t.Fatal(err)
	}
	bodyZh, _ := io.ReadAll(respZh.Body)
	respZh.Body.Close()
	if !strings.Contains(string(bodyZh), "连接 Milo 电脑工作区") {
		t.Fatalf("expected Chinese pair landing page by default, got: %s", string(bodyZh))
	}

	// 2. English Accept-Language header renders English landing page.
	reqEnHdr, _ := http.NewRequest(http.MethodGet, hs.URL+"/pair", nil)
	reqEnHdr.Header.Set("Accept-Language", "en-US,en;q=0.9")
	respEnHdr, err := http.DefaultClient.Do(reqEnHdr)
	if err != nil {
		t.Fatal(err)
	}
	bodyEnHdr, _ := io.ReadAll(respEnHdr.Body)
	respEnHdr.Body.Close()
	if !strings.Contains(string(bodyEnHdr), "Connect to Milo Desktop Workspace") {
		t.Fatalf("expected English pair landing page for en-US Accept-Language, got: %s", string(bodyEnHdr))
	}

	// 3. Switching daemon settings.appLanguage to EN switches /pair even without Accept-Language.
	enParams, _ := json.Marshal(proto.ExecutionSettings{
		DefaultWorkspaceIsolation: "WORKTREE",
		DefaultProjectsRootPath:   "~/Workspace",
		WorktreeLocationMode:      "CENTRAL_CACHE",
		DefaultBranchPrefix:       "feat/",
		MidTurnSendMode:           "QUEUE",
		AppLanguage:               "EN",
	})
	rpcRes := srv.executeSyncRPC(proto.RpcEnvelope{Type: "req", ID: "lang_en", Method: "settings.update", Params: enParams})
	if rpcRes.OK == nil || !*rpcRes.OK {
		t.Fatalf("settings.update failed: %s", rpcRes.Error)
	}
	reqEnSetting, _ := http.NewRequest(http.MethodGet, hs.URL+"/pair", nil)
	respEnSetting, err := http.DefaultClient.Do(reqEnSetting)
	if err != nil {
		t.Fatal(err)
	}
	bodyEnSetting, _ := io.ReadAll(respEnSetting.Body)
	respEnSetting.Body.Close()
	if !strings.Contains(string(bodyEnSetting), "Connect to Milo Desktop Workspace") {
		t.Fatalf("expected English pair landing page when daemon appLanguage=EN, got: %s", string(bodyEnSetting))
	}

	for _, page := range []struct {
		body []byte
		open string
		copy string
	}{
		{bodyZh, "打开 Milo App", "复制配对链接"},
		{bodyEnHdr, "Open Milo App", "Copy Pairing Link"},
		{bodyEnSetting, "Open Milo App", "Copy Pairing Link"},
	} {
		for _, markup := range []string{
			`id="openBtn" class="btn" href="milo://pair">` + page.open + `</a>`,
			`id="copyBtn" class="btn sub" type="button">` + page.copy + `</button>`,
			`"milo://pair" + (window.location.hash || window.location.search || "")`,
		} {
			if !bytes.Contains(page.body, []byte(markup)) {
				t.Errorf("pairing page missing %q", markup)
			}
		}
	}
}

func TestHelloCaughtUpSyncDeltaBatchEmitsExplicitEmptyArray(t *testing.T) {
	srv, _ := setupTestServer(t)
	curRev := srv.Store.Snapshot().Rev
	if curRev == 0 {
		// Ensure rev >= 1 so hello(lastRev == curRev) hits the caught-up delta_batch branch.
		enParams, _ := json.Marshal(proto.ExecutionSettings{
			DefaultWorkspaceIsolation: "WORKTREE",
			DefaultProjectsRootPath:   "~/Workspace",
			WorktreeLocationMode:      "CENTRAL_CACHE",
			DefaultBranchPrefix:       "feat/",
			MidTurnSendMode:           "QUEUE",
		})
		res := srv.executeSyncRPC(proto.RpcEnvelope{Type: "req", ID: "seed_rev", Method: "settings.update", Params: enParams})
		if res.OK == nil || !*res.OK {
			t.Fatalf("settings.update failed: %s", res.Error)
		}
		curRev = srv.Store.Snapshot().Rev
	}
	helloParams, _ := json.Marshal(map[string]any{"lastRev": curRev})
	env := srv.executeSyncRPC(proto.RpcEnvelope{Type: "req", ID: "hello_caught_up", Method: "hello", Params: helloParams})
	if env.Type != proto.EventSyncBatch || env.OK == nil || !*env.OK {
		t.Fatalf("expected ok sync.delta_batch for caught-up hello, got %+v", env)
	}
	wireBytes, err := json.Marshal(env)
	if err != nil {
		t.Fatalf("marshal caught-up sync.delta_batch: %v", err)
	}
	if !bytes.Contains(wireBytes, []byte(`"deltas":[]`)) {
		t.Fatalf("expected caught-up sync.delta_batch wire JSON to contain explicit \"deltas\":[], got %s", string(wireBytes))
	}

	// Non-batch envelopes must still omit "deltas" when empty.
	okTrue := true
	rpcWire, err := json.Marshal(proto.RpcEnvelope{ID: "r1", Type: proto.EventRpcResult, OK: &okTrue})
	if err != nil {
		t.Fatalf("marshal rpc.result: %v", err)
	}
	if bytes.Contains(rpcWire, []byte(`"deltas"`)) {
		t.Fatalf("non-batch envelope must omit empty deltas, got %s", string(rpcWire))
	}
}


var _ *ecdh.PrivateKey
