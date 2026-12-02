package server

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/relay"
	"milo.nexusai/daemon/internal/store"
	"milo.nexusai/daemon/internal/ws"
)

func TestStartRelayClientE2EERoundtrip(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	srv.StartRelayClient(ctx, wsAddr, "/v1/relay/host")

	serverID := srv.Store.HostInfo().ServerID
	var clientConn *ws.Conn
	var err error
	for i := 0; i < 40; i++ {
		clientConn, err = ws.Dial(wsAddr, "/v1/relay/client?serverId="+serverID, nil, 2*time.Second)
		if err == nil {
			_, readyRaw, rErr := clientConn.ReadMessage()
			if rErr == nil {
				var ctrl relay.RelayControl
				if json.Unmarshal(readyRaw, &ctrl) == nil && ctrl.Type == "relay.ready" {
					// Proceed to E2EE RPC over relay!
					priv, cliPub, _ := crypto.GenerateX25519KeyPair()
					cliPubRaw, _ := base64.StdEncoding.DecodeString(cliPub)
					shared, kErr := crypto.DeriveSharedKey(priv, ctrl.PubKey, ctrl.ServerID)
					if kErr != nil {
						t.Fatalf("DeriveSharedKey: %v", kErr)
					}
					// Relay peers are authorized only by an approved device key (never by the relay's
					// codeVerified assertion), so register this client as a previously paired device.
					if _, _, ok := srv.Store.RegisterOrRequestDevice("dev_relay_rt", "Relay RT", "Android", "ANDROID", cliPub, "fp", "RELAY", ""); !ok {
						t.Fatalf("pre-pairing relay test device failed")
					}

					for round := 0; round < 2; round++ {
						rpcBytes, _ := json.Marshal(proto.RpcEnvelope{
							ID:     "relay_sb",
							Method: "sandbox.eval",
							Params: mustJSON(map[string]string{"language": "zsh", "code": "echo $((7 * 8))"}),
						})
						sealed, _ := crypto.SealWithRandomNonce(shared[:], nil, rpcBytes)
						packet := append(append([]byte(nil), cliPubRaw...), sealed...)
						outCtrl, _ := json.Marshal(relay.RelayControl{
							Type:    "relay.msg",
							Payload: base64.StdEncoding.EncodeToString(packet),
						})
						if err := clientConn.WriteText(outCtrl); err != nil {
							t.Fatalf("relay write: %v", err)
						}
						_, respRaw, err := clientConn.ReadMessage()
						if err != nil {
							t.Fatalf("relay read: %v", err)
						}
						var respCtrl relay.RelayControl
						_ = json.Unmarshal(respRaw, &respCtrl)
						respPkt, _ := base64.StdEncoding.DecodeString(respCtrl.Payload)
						plain, oErr := crypto.OpenChaCha20Poly1305(shared[:], nil, respPkt)
						if oErr != nil {
							t.Fatalf("relay open E2EE: %v", oErr)
						}
						var env proto.RpcEnvelope
						_ = json.Unmarshal(plain, &env)
						var sbOut struct {
							Output string `json:"output"`
						}
						_ = json.Unmarshal(env.Result, &sbOut)
						if sbOut.Output != "56" {
							t.Fatalf("expected 56, got %q", sbOut.Output)
						}
					}
					_ = clientConn.Close()
					return
				}
			}
			_ = clientConn.Close()
		}
		time.Sleep(50 * time.Millisecond)
	}
	t.Fatalf("StartRelayClient never became ready in Hub: lastErr=%v", err)
}

func TestRelayV2PairingReconnectAfterOfferRotationAndAuthGate(t *testing.T) {
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	srv.StartRelayClient(ctx, wsAddr, "/v1/relay/host")

	info := srv.Store.HostInfo()

	// Wait until host registers in relay hub
	var pairConn *ws.Conn
	var readyCtrl relay.RelayControl
	var err error
	for i := 0; i < 40; i++ {
		pairConn, err = ws.Dial(wsAddr, "/v1/relay/client?serverId="+info.ServerID, nil, 2*time.Second)
		if err == nil {
			_, readyRaw, rErr := pairConn.ReadMessage()
			if rErr == nil && json.Unmarshal(readyRaw, &readyCtrl) == nil && readyCtrl.Type == "relay.ready" {
				break
			}
			_ = pairConn.Close()
			pairConn = nil
		}
		time.Sleep(50 * time.Millisecond)
	}
	if pairConn == nil {
		t.Fatalf("relay host never became ready: %v", err)
	}

	// Persistent mobile X25519 identity keypair
	cliPriv, cliPub, _ := crypto.GenerateX25519KeyPair()
	cliPubRaw, _ := base64.StdEncoding.DecodeString(cliPub)
	c2s, s2c, _, err := crypto.DeriveDirectionalSession(cliPriv, readyCtrl.PubKey, readyCtrl.ServerID)
	if err != nil {
		t.Fatal(err)
	}

	var sendSeq uint64
	var recvWin crypto.ReplayWindow
	relayRPCv2 := func(conn *ws.Conn, id, method string, params any) proto.RpcEnvelope {
		sendSeq++
		rpcBytes, _ := json.Marshal(proto.RpcEnvelope{
			ID:     id,
			Method: method,
			Params: mustJSON(params),
		})
		sealed, sErr := crypto.SealCounterFrameAppend(nil, c2s[:], crypto.DirClientToServer, sendSeq, rpcBytes)
		if sErr != nil {
			t.Fatal(sErr)
		}
		pkt := append(append([]byte(nil), cliPubRaw...), sealed...)
		outCtrl, _ := json.Marshal(relay.RelayControl{
			Type:    "relay.msg2",
			Payload: base64.StdEncoding.EncodeToString(pkt),
		})
		if wErr := conn.WriteText(outCtrl); wErr != nil {
			t.Fatal(wErr)
		}
		for {
			_, respRaw, rErr := conn.ReadMessage()
			if rErr != nil {
				t.Fatal(rErr)
			}
			var ctrl relay.RelayControl
			if json.Unmarshal(respRaw, &ctrl) != nil || ctrl.Type != "relay.msg2" {
				continue
			}
			rPkt, _ := base64.StdEncoding.DecodeString(ctrl.Payload)
			plain, oErr := crypto.OpenCounterFrame(s2c[:], crypto.DirServerToClient, &recvWin, rPkt)
			if oErr != nil {
				t.Fatalf("relay v2 decrypt: %v", oErr)
			}
			var env proto.RpcEnvelope
			_ = json.Unmarshal(plain, &env)
			if env.ID == id {
				return env
			}
		}
	}

	// 1a. When RequireDeviceApproval is off (default), a fresh tokenless Relay v2 client auto-approves immediately.
	srv.Store.SetRequireDeviceApproval(false)
	{
		dPriv, dPub, _ := crypto.GenerateX25519KeyPair()
		dPubRaw, _ := base64.StdEncoding.DecodeString(dPub)
		dC2S, dS2C, _, err := crypto.DeriveDirectionalSession(dPriv, readyCtrl.PubKey, info.ServerID)
		if err != nil {
			t.Fatal(err)
		}
		dConn, err := ws.Dial(wsAddr, "/v1/relay/client?serverId="+info.ServerID, nil, 2*time.Second)
		if err != nil {
			t.Fatalf("direct relay client dial failed: %v", err)
		}
		_, _, _ = dConn.ReadMessage() // relay.ready
		rpcBytes, _ := json.Marshal(proto.RpcEnvelope{
			ID:     "r_ex_direct",
			Method: "pair.exchange",
			Params: mustJSON(map[string]string{
				"deviceName": "Pixel-Direct",
				"deviceId":   "mob_relay_direct",
			}),
		})
		sealed, err := crypto.SealCounterFrameAppend(nil, dC2S[:], crypto.DirClientToServer, 1, rpcBytes)
		if err != nil {
			t.Fatal(err)
		}
		pkt := append(append([]byte(nil), dPubRaw...), sealed...)
		outCtrl, _ := json.Marshal(relay.RelayControl{Type: "relay.msg2", Payload: base64.StdEncoding.EncodeToString(pkt)})
		if err := dConn.WriteText(outCtrl); err != nil {
			t.Fatal(err)
		}
		var dWin crypto.ReplayWindow
		var dEnv proto.RpcEnvelope
		for {
			_, respRaw, rErr := dConn.ReadMessage()
			if rErr != nil {
				t.Fatal(rErr)
			}
			var ctrl relay.RelayControl
			if json.Unmarshal(respRaw, &ctrl) != nil || ctrl.Type != "relay.msg2" {
				continue
			}
			rPkt, _ := base64.StdEncoding.DecodeString(ctrl.Payload)
			plain, oErr := crypto.OpenCounterFrame(dS2C[:], crypto.DirServerToClient, &dWin, rPkt)
			if oErr != nil {
				t.Fatalf("direct relay decrypt: %v", oErr)
			}
			_ = json.Unmarshal(plain, &dEnv)
			if dEnv.ID == "r_ex_direct" {
				break
			}
		}
		_ = dConn.Close()
		if dEnv.OK == nil || !*dEnv.OK || strings.Contains(string(dEnv.Result), "pendingApproval") {
			t.Fatalf("expected immediate auto-approval for relay pairing when RequireDeviceApproval=false, got %+v", dEnv)
		}
	}

	// 1b. When RequireDeviceApproval is enabled, tokenless Relay v2 pair.exchange requires host approval.
	srv.Store.SetRequireDeviceApproval(true)
	pendRes := relayRPCv2(pairConn, "r_ex0", "pair.exchange", map[string]string{
		"deviceName": "Pixel-9",
		"deviceId":   "mob_relay_1",
	})
	if pendRes.OK == nil || *pendRes.OK || !strings.Contains(string(pendRes.Result), "pendingApproval") {
		t.Fatalf("expected pending approval for tokenless relay pairing when RequireDeviceApproval=true, got %+v", pendRes)
	}
	if denied := relayRPCv2(pairConn, "r_deny", "hello", map[string]any{"lastRev": 0}); denied.OK == nil || *denied.OK {
		t.Fatalf("pending relay peer must not be authorized, got %+v", denied)
	}
	if _, _, ok := srv.Store.ApprovePairedDevice("mob_relay_1"); !ok {
		t.Fatalf("host approval failed")
	}
	// After host approval, the same cryptographically-verified peer completes pairing.
	exRes := relayRPCv2(pairConn, "r_ex", "pair.exchange", map[string]string{
		"deviceName": "Pixel-9",
		"deviceId":   "mob_relay_1",
	})
	if exRes.OK == nil || !*exRes.OK {
		t.Fatalf("relay pair.exchange failed: %+v", exRes)
	}
	var exBody struct {
		DeviceToken string `json:"deviceToken"`
		ServerID    string `json:"serverId"`
	}
	_ = json.Unmarshal(exRes.Result, &exBody)
	if exBody.DeviceToken == "" || exBody.ServerID != info.ServerID {
		t.Fatalf("unexpected relay pair.exchange body: %s", string(exRes.Result))
	}
	_ = pairConn.Close()

	// 2. Rotate offer secret on host; prior offerTokens are immediately invalidated!
	oldOffer, _ := srv.Store.BuildPairingOffer(store.OfferTTL)
	srv.Store.RotateOffer()
	if srv.Store.VerifyOfferToken(oldOffer.OfferToken) {
		t.Fatalf("old offerToken must be rejected after RotateOffer")
	}
	time.Sleep(50 * time.Millisecond)

	// 3. Reconnect permanently using ?serverId=<sid> and registered client key / pair.auth
	reconn, err := ws.Dial(wsAddr, "/v1/relay/client?serverId="+info.ServerID, nil, 2*time.Second)
	if err != nil {
		t.Fatalf("reconnect by serverId failed: %v", err)
	}
	defer reconn.Close()
	_, _, _ = reconn.ReadMessage() // relay.ready
	sendSeq = 0
	recvWin = crypto.ReplayWindow{}
	authEnv := relayRPCv2(reconn, "r_auth", "pair.auth", map[string]string{
		"deviceToken": exBody.DeviceToken,
	})
	if authEnv.OK == nil || !*authEnv.OK {
		t.Fatalf("relay pair.auth failed: %+v", authEnv)
	}
	sbEnv := relayRPCv2(reconn, "r_sb", "sandbox.eval", map[string]string{
		"language": "zsh",
		"code":     "echo $((9 * 9))",
	})
	var sbOut struct {
		Output string `json:"output"`
	}
	_ = json.Unmarshal(sbEnv.Result, &sbOut)
	if sbOut.Output != "81" {
		t.Fatalf("expected 81 after relay reconnect, got %q", sbOut.Output)
	}

	// 4. Unauthenticated attacker connecting with ?serverId=<sid> and random key MUST be rejected!
	atkPriv, atkPub, _ := crypto.GenerateX25519KeyPair()
	atkPubRaw, _ := base64.StdEncoding.DecodeString(atkPub)
	atkC2S, atkS2C, _, _ := crypto.DeriveDirectionalSession(atkPriv, readyCtrl.PubKey, info.ServerID)
	atkConn, err := ws.Dial(wsAddr, "/v1/relay/client?serverId="+info.ServerID, nil, 2*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer atkConn.Close()
	_, _, _ = atkConn.ReadMessage()

	atkReq, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "atk_1",
		Method: "terminal.exec",
		Params: mustJSON(map[string]string{"command": "whoami"}),
	})
	atkSealed, _ := crypto.SealCounterFrameAppend(nil, atkC2S[:], crypto.DirClientToServer, 1, atkReq)
	atkCtrl, _ := json.Marshal(relay.RelayControl{
		Type:    "relay.msg2",
		Payload: base64.StdEncoding.EncodeToString(append(append([]byte(nil), atkPubRaw...), atkSealed...)),
	})
	_ = atkConn.WriteText(atkCtrl)
	_, atkRespRaw, err := atkConn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var atkRespCtrl relay.RelayControl
	_ = json.Unmarshal(atkRespRaw, &atkRespCtrl)
	atkPlainPkt, _ := base64.StdEncoding.DecodeString(atkRespCtrl.Payload)
	var atkWin crypto.ReplayWindow
	atkPlain, err := crypto.OpenCounterFrame(atkS2C[:], crypto.DirServerToClient, &atkWin, atkPlainPkt)
	if err != nil {
		t.Fatal(err)
	}
	var atkEnv proto.RpcEnvelope
	_ = json.Unmarshal(atkPlain, &atkEnv)
	if atkEnv.OK == nil || *atkEnv.OK || !strings.Contains(atkEnv.Error, "unauthorized") {
		t.Fatalf("expected unauthorized rejection for unauthenticated serverId peer, got %+v", atkEnv)
	}
}
