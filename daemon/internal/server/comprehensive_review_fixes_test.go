package server

import (
	"bytes"
	"context"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/relay"
	"milo.nexusai/daemon/internal/store"
	"milo.nexusai/daemon/internal/ws"
)

func TestRelayForgedHeaderCannotTeardownActivePeerAndEnforcesApprovalIsolation(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	srv.StartRelayClient(ctx, wsAddr, "/v1/relay/host")

	info := srv.Store.HostInfo()
	priv, cliPub, err := crypto.GenerateX25519KeyPair()
	if err != nil {
		t.Fatal(err)
	}
	cliPubRaw, _ := base64.StdEncoding.DecodeString(cliPub)
	legitDev, legitTok, approved := srv.Store.RegisterOrRequestDeviceAutoApproved(
		"mob_relay_legit", "LegitPhone", "Android", "ANDROID", cliPub, "111-222", "RELAY", "relay",
	)
	if !approved || legitTok == "" {
		t.Fatalf("expected legit device auto-approved")
	}

	var clientConn *ws.Conn
	var readyCtrl relay.RelayControl
	for i := 0; i < 40; i++ {
		c, dErr := ws.Dial(wsAddr, "/v1/relay/client?serverId="+info.ServerID, nil, 2*time.Second)
		if dErr == nil {
			_, raw, rErr := c.ReadMessage()
			if rErr == nil && json.Unmarshal(raw, &readyCtrl) == nil && readyCtrl.Type == "relay.ready" {
				clientConn = c
				break
			}
			_ = c.Close()
		}
		time.Sleep(50 * time.Millisecond)
	}
	if clientConn == nil {
		t.Fatalf("relay host never became ready")
	}
	defer clientConn.Close()

	c2s, s2c, _, dErr := crypto.DeriveDirectionalSession(priv, readyCtrl.PubKey, readyCtrl.ServerID)
	if dErr != nil {
		t.Fatal(dErr)
	}
	var recvWin crypto.ReplayWindow
	var sendSeq uint64

	sendRelayV2 := func(pubRaw []byte, key [32]byte, seq uint64, env proto.RpcEnvelope) {
		plain, _ := json.Marshal(env)
		sealed, sErr := crypto.SealCounterFrameAppend(nil, key[:], crypto.DirClientToServer, seq, plain)
		if sErr != nil {
			t.Fatal(sErr)
		}
		pkt := append(append([]byte(nil), pubRaw...), sealed...)
		ctrlBytes, _ := json.Marshal(relay.RelayControl{
			Type:    "relay.msg2",
			Payload: base64.StdEncoding.EncodeToString(pkt),
		})
		if wErr := clientConn.WriteText(ctrlBytes); wErr != nil {
			t.Fatal(wErr)
		}
	}

	readRelayV2 := func() proto.RpcEnvelope {
		for {
			_, raw, rErr := clientConn.ReadMessage()
			if rErr != nil {
				t.Fatalf("readRelayV2: %v", rErr)
			}
			var ctrl relay.RelayControl
			if json.Unmarshal(raw, &ctrl) != nil || ctrl.Type != "relay.msg2" {
				continue
			}
			pkt, _ := base64.StdEncoding.DecodeString(ctrl.Payload)
			plain, oErr := crypto.OpenCounterFrame(s2c[:], crypto.DirServerToClient, &recvWin, pkt)
			if oErr != nil {
				t.Fatalf("OpenCounterFrame: %v", oErr)
			}
			var env proto.RpcEnvelope
			if json.Unmarshal(plain, &env) == nil {
				return env
			}
		}
	}

	// 1. Establish authorized Relay v2 peer session.
	sendSeq++
	sendRelayV2(cliPubRaw, c2s, sendSeq, proto.RpcEnvelope{ID: "ping_1", Method: "ping"})
	if got := readRelayV2(); got.ID != "ping_1" {
		t.Fatalf("expected ping_1 reply, got %+v", got)
	}

	// 2. Inject both a garbage forged-pubkey frame AND a valid-AEAD frame from an unapproved key on the SAME connection/TargetID.
	_, atkPub, _ := crypto.GenerateX25519KeyPair()
	atkPubRaw, _ := base64.StdEncoding.DecodeString(atkPub)
	forgedGarbage := append(append([]byte(nil), atkPubRaw...), make([]byte, 48)...)
	forgedCtrl, _ := json.Marshal(relay.RelayControl{
		Type:    "relay.msg2",
		Payload: base64.StdEncoding.EncodeToString(forgedGarbage),
	})
	_ = clientConn.WriteText(forgedCtrl)

	atkPriv2, atkPub2, _ := crypto.GenerateX25519KeyPair()
	atkPub2Raw, _ := base64.StdEncoding.DecodeString(atkPub2)
	atkC2S, _, _, _ := crypto.DeriveDirectionalSession(atkPriv2, readyCtrl.PubKey, readyCtrl.ServerID)
	sendRelayV2(atkPub2Raw, atkC2S, 1, proto.RpcEnvelope{ID: "atk_ping", Method: "ping"})

	// 3. Legitimate peer session (and its recvWin sequence state!) MUST remain intact.
	sendSeq++
	sendRelayV2(cliPubRaw, c2s, sendSeq, proto.RpcEnvelope{ID: "ping_2", Method: "ping"})
	if got := readRelayV2(); got.ID != "ping_2" {
		t.Fatalf("expected active peer to survive forged/unapproved frames and reply ping_2, got %+v", got)
	}

	// 4. Enable RequireDeviceApproval and verify an unauthenticated Relay pair.exchange on a separate connection
	// cannot overwrite legitDev's slot or revoke legitTok.
	srv.Store.SetRequireDeviceApproval(true)
	strangerConn, err := ws.Dial(wsAddr, "/v1/relay/client?serverId="+info.ServerID, nil, 2*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer strangerConn.Close()
	_, _, _ = strangerConn.ReadMessage() // relay.ready

	sPriv, sPub, _ := crypto.GenerateX25519KeyPair()
	sPubRaw, _ := base64.StdEncoding.DecodeString(sPub)
	sC2S, sS2C, _, _ := crypto.DeriveDirectionalSession(sPriv, readyCtrl.PubKey, readyCtrl.ServerID)
	exPlain, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "relay_spoof_ex",
		Method: "pair.exchange",
		Params: mustJSON(map[string]string{
			"deviceId":   legitDev.DeviceID,
			"deviceName": "SpoofRelay",
		}),
	})
	exSealed, _ := crypto.SealCounterFrameAppend(nil, sC2S[:], crypto.DirClientToServer, 1, exPlain)
	exCtrl, _ := json.Marshal(relay.RelayControl{
		Type:    "relay.msg2",
		Payload: base64.StdEncoding.EncodeToString(append(sPubRaw, exSealed...)),
	})
	if err := strangerConn.WriteText(exCtrl); err != nil {
		t.Fatal(err)
	}
	_, sRespRaw, err := strangerConn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var sRespCtrl relay.RelayControl
	_ = json.Unmarshal(sRespRaw, &sRespCtrl)
	sRespPkt, _ := base64.StdEncoding.DecodeString(sRespCtrl.Payload)
	var sWin crypto.ReplayWindow
	sPlain, err := crypto.OpenCounterFrame(sS2C[:], crypto.DirServerToClient, &sWin, sRespPkt)
	if err != nil {
		t.Fatal(err)
	}
	var sEnv proto.RpcEnvelope
	_ = json.Unmarshal(sPlain, &sEnv)
	var sRes struct {
		PendingApproval bool   `json:"pendingApproval"`
		DeviceID        string `json:"deviceId"`
		DeviceToken     string `json:"deviceToken"`
	}
	_ = json.Unmarshal(sEnv.Result, &sRes)
	if !sRes.PendingApproval || sRes.DeviceToken != "" || sRes.DeviceID == legitDev.DeviceID {
		t.Fatalf("expected isolated PENDING relay device without token, got %+v", sRes)
	}
	if !srv.Store.VerifyDeviceToken(legitTok) {
		t.Fatalf("legit device token must remain valid")
	}
}

func TestE2EEInBandRekeyBlocksDowngradeAndMissingNonce(t *testing.T) {
	srv, hs := setupTestServer(t)
	_, tok, _ := srv.Store.RegisterOrRequestDeviceAutoApproved("dev_rekey_sec", "Mac", "macOS", "MACOS", "pub_rk", "111-222", "DIRECT", "")
	wsAddr := strings.TrimPrefix(hs.URL, "http://")
	conn, err := ws.Dial(wsAddr, "/ws?e2ee=1", map[string]string{
		"Authorization":   "Bearer " + tok,
		"X-Forwarded-For": "203.0.113.77",
	}, 2*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()

	priv1, pub1, _ := crypto.GenerateX25519KeyPair()
	cNonce1, _ := crypto.GenerateRandomNonceB64(32)
	upg1, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "u1",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]any{
			"clientPubKey": pub1,
			"protocol":     "nk-v2",
			"clientNonce":  cNonce1,
		}),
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
	var res1 struct {
		HostPubKey  string `json:"hostPubKey"`
		ServerID    string `json:"serverId"`
		ServerNonce string `json:"serverNonce"`
	}
	_ = json.Unmarshal(env1.Result, &res1)
	c2s, s2c, _, err := crypto.DeriveDirectionalSessionWithNonces(priv1, res1.HostPubKey, res1.ServerID, cNonce1, res1.ServerNonce)
	if err != nil {
		t.Fatal(err)
	}
	var recvWin crypto.ReplayWindow
	var seq uint64

	callEncrypted := func(id, method string, params any) proto.RpcEnvelope {
		seq++
		plain, _ := json.Marshal(proto.RpcEnvelope{ID: id, Method: method, Params: mustJSON(params)})
		sealed, _ := crypto.SealCounterFrameAppend(nil, c2s[:], crypto.DirClientToServer, seq, plain)
		box, _ := json.Marshal(map[string]string{"e2ee2": base64.StdEncoding.EncodeToString(sealed)})
		if err := conn.WriteText(box); err != nil {
			t.Fatal(err)
		}
		for {
			_, raw, err := conn.ReadMessage()
			if err != nil {
				t.Fatal(err)
			}
			var w struct {
				E2EE2 string `json:"e2ee2"`
			}
			if json.Unmarshal(raw, &w) != nil || w.E2EE2 == "" {
				continue
			}
			pkt, _ := base64.StdEncoding.DecodeString(w.E2EE2)
			p, err := crypto.OpenCounterFrame(s2c[:], crypto.DirServerToClient, &recvWin, pkt)
			if err != nil {
				t.Fatal(err)
			}
			var out proto.RpcEnvelope
			if json.Unmarshal(p, &out) == nil && out.ID == id {
				return out
			}
		}
	}

	// Attempt 1: protocol downgrade to legacy v1 must be rejected.
	_, pub2, _ := crypto.GenerateX25519KeyPair()
	downRes := callEncrypted("u_down", "e2ee.upgrade", map[string]any{
		"clientPubKey": pub2,
		"protocol":     "v1",
	})
	if downRes.OK == nil || *downRes.OK {
		t.Fatalf("expected v1 downgrade from nk-v2 to fail, got %+v", downRes)
	}

	// Existing nk-v2 keys must remain active and usable after rejected downgrade!
	pingRes := callEncrypted("p_after", "ping", map[string]any{})
	if pingRes.Type != proto.EventPong {
		t.Fatalf("expected session keys to stay intact after rejected downgrade, got %+v", pingRes)
	}

	// Verify static nonceless nk-v2 upgrade seeds outbound counter monotonically (> 1) so static keys never reuse s2c nonces.
	sPriv, sPub, _ := crypto.GenerateX25519KeyPair()
	sC2S, sS2C, _, err := crypto.DeriveDirectionalSession(sPriv, res1.HostPubKey, res1.ServerID)
	if err != nil {
		t.Fatal(err)
	}
	rekeyRes := callEncrypted("u_static_rekey", "e2ee.upgrade", map[string]any{
		"clientPubKey": sPub,
		"protocol":     "nk-v2",
	})
	if rekeyRes.OK == nil || !*rekeyRes.OK {
		t.Fatalf("expected nk-v2 rekey to succeed, got %+v", rekeyRes)
	}
	c2s = sC2S
	s2c = sS2C
	seq = 0
	recvWin = crypto.ReplayWindow{}
	postRekeyPing := callEncrypted("p_static_seq", "ping", map[string]any{})
	if postRekeyPing.Type != proto.EventPong {
		t.Fatalf("expected post-rekey ping to succeed, got %+v", postRekeyPing)
	}
	if recvWin.MaxSeq <= 1 {
		t.Fatalf("expected static nonceless nk-v2 outbound sequence to start at monotonic epoch > 1, got %d", recvWin.MaxSeq)
	}
}

func TestSessionUpsertPreservesLockAndProjectMoveWhenStoppingApprovalTurn(t *testing.T) {
	srv, _ := setupTestServer(t)
	sid := "sess_stop_lock"
	srv.Store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{
			ID:         sid,
			Title:      "Running With Pending Approval",
			IsRunning:  true,
			MessageSeq: 4,
			Messages: []proto.ChatMessage{
				{ID: "u1", IsUser: true, Text: "deploy"},
				{
					ID:     "a1",
					IsUser: false,
					Text:   "waiting",
					ApprovalCard: &proto.BotApprovalCard{
						ID:       "cappr_1",
						Title:    "Run deploy",
						Decision: "PENDING",
					},
				},
			},
		}
		d.Sessions = append(d.Sessions, sess)
		return proto.DeltaPatch{Session: &sess}
	})

	projID := "proj_target"
	upSess := proto.ChatSession{
		ID:         sid,
		Title:      "Running With Pending Approval",
		IsLocked:   true,
		ProjectID:  &projID,
		MessageSeq: 4,
	}
	res := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "up_lock_1",
		Method: "session.upsert",
		Params: mustJSON(upSess),
	})
	if res.Error != "" {
		t.Fatalf("session.upsert failed: %s", res.Error)
	}

	var got proto.ChatSession
	srv.Store.Read(func(d *store.DiskState) {
		for _, s := range d.Sessions {
			if s.ID == sid {
				got = s
			}
		}
	})
	if got.IsRunning {
		t.Fatalf("expected session stopped")
	}
	if !got.IsLocked || got.ProjectID == nil || *got.ProjectID != projID {
		t.Fatalf("expected IsLocked=true and ProjectID=%q preserved across StopChat, got locked=%v proj=%v", projID, got.IsLocked, got.ProjectID)
	}
	if len(got.Messages) != 2 || got.Messages[1].ApprovalCard == nil || got.Messages[1].ApprovalCard.Decision != "REJECTED" {
		t.Fatalf("expected messages preserved and pending ApprovalCard settled to REJECTED, got %+v", got.Messages)
	}
}

func TestPairOfferCapsTTLAndReadOnlySessionCannotMutateProfiles(t *testing.T) {
	srv, hs := setupTestServer(t)

	// 1. pair.offer must clamp excessive ttlSec to store.OfferTTL (10 minutes).
	nowSec := time.Now().Unix()
	offerEnv := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "po_cap",
		Method: "pair.offer",
		Params: mustJSON(map[string]any{"ttlSec": 86400}),
	})
	if offerEnv.Error != "" {
		t.Fatalf("pair.offer failed: %s", offerEnv.Error)
	}
	var offerOut struct {
		ExpiresAtUnix int64 `json:"expiresAtUnix"`
	}
	_ = json.Unmarshal(offerEnv.Result, &offerOut)
	maxAllowed := nowSec + int64(store.OfferTTL.Seconds()) + 5
	if offerOut.ExpiresAtUnix > maxAllowed {
		t.Fatalf("pair.offer TTL exceeded OfferTTL cap: got expires=%d, max=%d", offerOut.ExpiresAtUnix, maxAllowed)
	}

	// 2. git.push RPC must be wired (not "unknown method").
	pushEnv := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "gp_1",
		Method: "git.push",
		Params: mustJSON(map[string]string{"workdir": t.TempDir()}),
	})
	if strings.Contains(pushEnv.Error, "unknown method") {
		t.Fatalf("git.push RPC must be registered, got error: %s", pushEnv.Error)
	}

	// 2b. tailscale.start must reject non-HTTPS or private/metadata controlUrl.
	tsBadEnv := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "ts_bad_ctrl",
		Method: "tailscale.start",
		Params: mustJSON(map[string]any{"controlUrl": "http://169.254.169.254/latest/meta-data"}),
	})
	if tsBadEnv.Error == "" {
		t.Fatalf("expected tailscale.start to reject non-HTTPS / metadata controlUrl")
	}

	// 3. READ_ONLY session must receive 403 Forbidden on POST /v1/orchestrator/profiles.
	roSID := "sess_ro_prof"
	srv.Store.MutateAndEmit("sessionUpsert", func(d *store.DiskState) proto.DeltaPatch {
		sess := proto.ChatSession{
			ID:         roSID,
			Title:      "ReadOnly Session",
			Permission: "READ_ONLY",
		}
		d.Sessions = append(d.Sessions, sess)
		return proto.DeltaPatch{Session: &sess}
	})
	localTok := srv.Store.LocalAuthToken()
	body, _ := json.Marshal(map[string]any{
		"name":            "sneaky-profile",
		"model":           "GPT-5.4",
		"parentSessionId": roSID,
	})
	req, _ := http.NewRequest(http.MethodPost, hs.URL+"/v1/orchestrator/profiles", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+localTok)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 Forbidden for READ_ONLY session mutating profiles, got %d", resp.StatusCode)
	}
}

func TestCleanRestartAdvancesDiskStateRevAndBlocksUnprovenSlotTokenReadback(t *testing.T) {
	dir := t.TempDir()
	st1, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatal(err)
	}
	st1.SetRequireDeviceApproval(false)
	victim, victimTok, ok := st1.RegisterOrRequestDevice("mob_v1", "Victim", "Android", "ANDROID", "PUB_V1", "111-222", "DIRECT", "10.0.0.2")
	if !ok || victimTok == "" {
		t.Fatalf("expected victim approved")
	}
	// Unauthenticated caller replaying victim's deviceId + public key without proving key/offer ownership
	// must NOT receive victim's DeviceToken or overwrite victim's record.
	replayDev, replayTok, replayOK := st1.RegisterOrRequestDeviceAuthenticated(
		victim.DeviceID, "ReplayAttacker", "Android", "ANDROID", "PUB_V1", "111-222", "DIRECT", "10.0.0.99",
		false, false,
	)
	if !replayOK {
		t.Fatalf("expected new isolated device to auto-approve when policy off")
	}
	if replayDev.DeviceID == victim.DeviceID || replayTok == victimTok {
		t.Fatalf("SECURITY VIOLATION: unproven caller hijacked victim slot (%s) or read back victim token", replayDev.DeviceID)
	}
	if !st1.VerifyDeviceToken(victimTok) {
		t.Fatalf("victim token must remain intact")
	}
	revBefore := st1.Snapshot().Rev
	st1.FlushNow()

	st2, err := store.New(dir, 0, "")
	if err != nil {
		t.Fatal(err)
	}
	if revAfter := st2.Snapshot().Rev; revAfter <= revBefore {
		t.Fatalf("expected clean daemon restart to advance Rev (%d -> %d) so clients resync transient state", revBefore, revAfter)
	}
}
