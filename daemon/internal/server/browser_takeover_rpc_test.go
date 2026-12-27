package server

import (
	"bytes"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/orchestrator"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/store"
	"milo.nexusai/daemon/internal/ws"
)

func TestBrowserTakeoverRPCValidationAndProactiveCard(t *testing.T) {
	srv, _ := setupTestServer(t)

	// 1. Reject forbidden non-http scheme via browser.takeover.input navigate.
	resBad := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "req_bad_nav",
		Method: "browser.takeover.input",
		Params: mustJSON(map[string]any{
			"sessionId": "bot_1",
			"action":    "navigate",
			"url":       "file:///etc/passwd",
		}),
	})
	if resBad.OK != nil && *resBad.OK {
		t.Fatalf("expected file:// navigation to be rejected")
	}

	// 2. Reject invalid conversationId on bot.openBrowserTakeover cleanly.
	resNoConv := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "req_no_conv",
		Method: "bot.openBrowserTakeover",
		Params: mustJSON(map[string]any{
			"conversationId": "conv_does_not_exist",
			"url":            "https://example.com",
		}),
	})
	if resNoConv.OK != nil && *resNoConv.OK {
		t.Fatalf("expected unknown conversationId to fail cleanly")
	}

	// 3. Ack & Detach RPCs always succeed cleanly even on idle sessions.
	resAck := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "req_ack",
		Method: "browser.takeover.ack",
		Params: mustJSON(map[string]any{
			"sessionId": "bot_1",
			"seq":       42,
		}),
	})
	if resAck.OK == nil || !*resAck.OK {
		t.Fatalf("expected browser.takeover.ack to succeed, err=%s", resAck.Error)
	}
	resDetach := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "req_detach",
		Method: "browser.takeover.detach",
		Params: mustJSON(map[string]any{
			"sessionId": "bot_1",
		}),
	})
	if resDetach.OK == nil || !*resDetach.OK {
		t.Fatalf("expected browser.takeover.detach to succeed, err=%s", resDetach.Error)
	}

	// 4. Verify BotTakeoverCard extended portrait JSON wire contract round-trips cleanly.
	card := proto.BotTakeoverCard{
		ID:             "tc_1",
		Title:          "请登录账号",
		HostName:       "Demo-Ubuntu",
		Detail:         "竖屏实时网页登录",
		Kind:           "BROWSER",
		SessionID:      "bot_1",
		PageURL:        "https://github.com/login",
		PageTitle:      "Sign in to GitHub",
		ViewportMode:   "MOBILE",
		ViewportWidth:  390,
		ViewportHeight: 760,
		PreviewBase64:  "dGVzdA==",
	}
	raw, err := json.Marshal(card)
	if err != nil {
		t.Fatalf("marshal BotTakeoverCard: %v", err)
	}
	var decoded proto.BotTakeoverCard
	if err := json.Unmarshal(raw, &decoded); err != nil {
		t.Fatalf("unmarshal BotTakeoverCard: %v", err)
	}
	if decoded != card {
		t.Fatalf("BotTakeoverCard round-trip mismatch:\ngot:  %+v\nwant: %+v", decoded, card)
	}

	// 5. Verify bot.dismissTakeover cleanly handles missing conv/bubble without panicking or injecting a fake user message.
	resDismiss := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "req_dismiss",
		Method: "bot.dismissTakeover",
		Params: mustJSON(map[string]any{
			"conversationId": "conv_missing",
			"bubbleId":       "bb_missing",
		}),
	})
	if resDismiss.OK == nil || !*resDismiss.OK {
		t.Fatalf("expected bot.dismissTakeover envelope to succeed, err=%s", resDismiss.Error)
	}

	// 6. Verify browser.takeover.stop cleanly succeeds even when no tab is active.
	resStop := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "req_stop",
		Method: "browser.takeover.stop",
		Params: mustJSON(map[string]any{
			"sessionId":      "bot_1",
			"conversationId": "conv_missing",
		}),
	})
	if resStop.OK == nil || !*resStop.OK {
		t.Fatalf("expected browser.takeover.stop to succeed cleanly, err=%s", resStop.Error)
	}

	// 7. Verify bot.resolveTakeover accepts encrypted handoffValue without leaking secret plaintext into persisted chat messages.
	sp := "bot_1"
	srv.Store.MutateAndEmit("seedTakeoverHandoffRPC", func(d *store.DiskState) proto.DeltaPatch {
		d.Bots = append(d.Bots, proto.BotContact{
			ID:           "bot_1",
			Name:         "X探长",
			ProviderName: "Antigravity",
			Model:        "Gemini 4 Hydrogen",
			Permission:   "FULL_ACCESS",
		})
		d.BotConversations = append(d.BotConversations, proto.BotConversation{
			ID:    "bconv_handoff_rpc",
			BotID: "bot_1",
			Kind:  "DIRECT",
			Title: "Handoff Test",
			Messages: []proto.BotChatBubble{
				{
					ID:             "bb_takeover_rpc",
					IsFromUser:     false,
					SpeakerBotID:   &sp,
					Text:           "请完成人机验证",
					DeliveryStatus: "REPLIED",
					CreatedAtMs:    time.Now().UnixMilli(),
					TakeoverCard: &proto.BotTakeoverCard{
						ID:        "tc_rpc_1",
						Title:     "完成验证",
						Kind:      "BROWSER",
						SessionID: "bot_1",
						PageURL:   "https://app.monid.ai/access/api-keys",
					},
				},
			},
		})
		return proto.DeltaPatch{}
	})

	secretVal := "monid_live_sk_super_secret_rpc_test_9988"
	resResolve := srv.executeSyncRPC(proto.RpcEnvelope{
		ID:     "req_resolve_handoff",
		Method: "bot.resolveTakeover",
		Params: mustJSON(map[string]any{
			"conversationId": "bconv_handoff_rpc",
			"bubbleId":       "bb_takeover_rpc",
			"handoffValue":   secretVal,
		}),
	})
	if resResolve.OK == nil || !*resResolve.OK {
		t.Fatalf("expected bot.resolveTakeover with handoffValue to succeed, err=%s", resResolve.Error)
	}
	snap := srv.Store.Snapshot()
	var foundConv bool
	for _, c := range snap.BotConversations {
		if c.ID != "bconv_handoff_rpc" {
			continue
		}
		foundConv = true
		for _, msg := range c.Messages {
			if strings.Contains(msg.Text, secretVal) {
				t.Fatalf("secret handoffValue leaked into chat message text: %q", msg.Text)
			}
			if msg.ID == "bb_takeover_rpc" && (msg.TakeoverCard == nil || !msg.TakeoverCard.IsResolved) {
				t.Fatalf("expected TakeoverCard.IsResolved=true after bot.resolveTakeover")
			}
		}
	}
	if !foundConv {
		t.Fatalf("expected seeded conversation bconv_handoff_rpc to exist")
	}
}

func TestCoalesceQueuedScrollRPCAndBinaryE2EEUpgrade(t *testing.T) {
	// 1. Server-side scroll coalescing merges consecutive fire-and-forget scrolls for the same session
	//    while preserving strict FIFO order for subsequent non-scroll inputs (e.g. tap).
	ch := make(chan proto.RpcEnvelope, 8)
	s1 := proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "scroll", X: 0.4, Y: 0.5, DeltaX: 0, DeltaY: 40}),
	}
	ch <- proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "scroll", X: 0.45, Y: 0.55, DeltaX: 5, DeltaY: 60}),
	}
	ch <- proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "scroll", X: 0.5, Y: 0.6, DeltaX: -2, DeltaY: 100}),
	}
	tapEnv := proto.RpcEnvelope{
		ID:     "tap_after_scroll",
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "tap", X: 0.5, Y: 0.7}),
	}
	ch <- tapEnv

	merged, next := coalesceQueuedScrollRPC(ch, s1)
	if next == nil || next.ID != "tap_after_scroll" {
		t.Fatalf("expected carried next envelope tap_after_scroll, got %+v", next)
	}
	var mp orchestrator.BrowserTakeoverInputParams
	if err := json.Unmarshal(merged.Params, &mp); err != nil {
		t.Fatalf("unmarshal merged scroll: %v", err)
	}
	if mp.DeltaY != 200 || mp.DeltaX != 3 || mp.X != 0.5 || mp.Y != 0.6 {
		t.Fatalf("unexpected merged scroll params: %+v", mp)
	}

	// Scrolls for a different session MUST NOT be collapsed together.
	ch2 := make(chan proto.RpcEnvelope, 4)
	ch2 <- proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_2", Action: "scroll", DeltaY: 50}),
	}
	m2, n2 := coalesceQueuedScrollRPC(ch2, s1)
	if n2 == nil {
		t.Fatalf("expected different-session scroll to be returned as next")
	}
	var mp2 orchestrator.BrowserTakeoverInputParams
	_ = json.Unmarshal(m2.Params, &mp2)
	if mp2.DeltaY != 40 {
		t.Fatalf("expected first scroll delta 40 unchanged, got %v", mp2.DeltaY)
	}

	// Consecutive fire-and-forget touchMove events coalesce to the latest coordinate before touchEnd.
	chMove := make(chan proto.RpcEnvelope, 6)
	mv1 := proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "touchMove", X: 0.1, Y: 0.2}),
	}
	chMove <- proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "touchMove", X: 0.35, Y: 0.45}),
	}
	chMove <- proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "touchMove", X: 0.72, Y: 0.88}),
	}
	chMove <- proto.RpcEnvelope{
		ID:     "te_1",
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "touchEnd", X: 0.72, Y: 0.88}),
	}
	mvMerged, mvNext := coalesceQueuedScrollRPC(chMove, mv1)
	if mvNext == nil || mvNext.ID != "te_1" {
		t.Fatalf("expected carried touchEnd envelope te_1, got %+v", mvNext)
	}
	var mvParams orchestrator.BrowserTakeoverInputParams
	_ = json.Unmarshal(mvMerged.Params, &mvParams)
	if mvParams.X != 0.72 || mvParams.Y != 0.88 {
		t.Fatalf("expected coalesced latest touchMove (0.72, 0.88), got %+v", mvParams)
	}

	// Consecutive fire-and-forget text inputs coalesce cleanly before Enter key, and browser RPCs route to dedicated FIFO lane.
	for _, m := range []string{
		"browser.takeover.attach",
		"browser.takeover.detach",
		"browser.takeover.resize",
		"browser.takeover.setControl",
		"browser.takeover.input",
		"browser.takeover.fillCredentials",
		"browser.takeover.stop",
	} {
		if !isBrowserOrderedRPC(m) {
			t.Fatalf("expected %s to route through dedicated browser FIFO lane", m)
		}
	}
	if isBrowserOrderedRPC("bot.openBrowserTakeover") || isBrowserOrderedRPC("session.upsert") {
		t.Fatalf("unexpected non-stream RPC matched isBrowserOrderedRPC")
	}

	chTxt := make(chan proto.RpcEnvelope, 6)
	t1 := proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "text", Text: "你"}),
	}
	chTxt <- proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "text", Text: "好"}),
	}
	chTxt <- proto.RpcEnvelope{
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "text", Text: "世界"}),
	}
	chTxt <- proto.RpcEnvelope{
		ID:     "enter_1",
		Method: "browser.takeover.input",
		Params: mustJSON(orchestrator.BrowserTakeoverInputParams{SessionID: "bot_1", Action: "key", Key: "Enter"}),
	}
	txtMerged, txtNext := coalesceQueuedScrollRPC(chTxt, t1)
	if txtNext == nil || txtNext.ID != "enter_1" {
		t.Fatalf("expected carried Enter envelope enter_1 after text coalescing, got %+v", txtNext)
	}
	var txtParams orchestrator.BrowserTakeoverInputParams
	_ = json.Unmarshal(txtMerged.Params, &txtParams)
	if txtParams.Text != "你好世界" {
		t.Fatalf("expected coalesced Chinese text %q, got %q", "你好世界", txtParams.Text)
	}

	// 2. Live WebSocket Noise_NK-v2 e2ee.upgrade with binaryFrames=true delivers OpBinary encrypted frames.
	srv, hs := setupTestServer(t)
	wsAddr := strings.TrimPrefix(hs.URL, "http://")

	var pairInfo struct {
		ServerID string `json:"serverId"`
		PubKey   string `json:"pubKey"`
	}
	r := doAuthGet(t, hs.URL+"/v1/pair/offer", srv.Store.LocalAuthToken())
	_ = json.NewDecoder(r.Body).Decode(&pairInfo)
	r.Body.Close()

	priv, cliPub, err := crypto.GenerateX25519KeyPair()
	if err != nil {
		t.Fatal(err)
	}
	cliNonce, err := crypto.GenerateRandomNonceB64(32)
	if err != nil {
		t.Fatal(err)
	}

	conn, err := ws.Dial(wsAddr, "/ws?e2ee=1", localAuthHeaders(srv), 3*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()

	upgReq, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "upg_bin",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]any{
			"clientPubKey": cliPub,
			"protocol":     "nk-v2",
			"clientNonce":  cliNonce,
			"binaryFrames": true,
		}),
	})
	if err := conn.WriteText(upgReq); err != nil {
		t.Fatal(err)
	}
	_, rawUpg, err := conn.ReadMessage()
	if err != nil {
		t.Fatal(err)
	}
	var upgEnv proto.RpcEnvelope
	if err := json.Unmarshal(rawUpg, &upgEnv); err != nil || upgEnv.OK == nil || !*upgEnv.OK {
		t.Fatalf("e2ee.upgrade failed: %s", string(rawUpg))
	}
	var upgRes struct {
		ServerNonce  string `json:"serverNonce"`
		BinaryFrames bool   `json:"binaryFrames"`
	}
	if err := json.Unmarshal(upgEnv.Result, &upgRes); err != nil || !upgRes.BinaryFrames || upgRes.ServerNonce == "" {
		t.Fatalf("expected binaryFrames=true and serverNonce in upgrade result, got %s", string(upgEnv.Result))
	}

	_, s2c, _, err := crypto.DeriveDirectionalSessionWithNonces(priv, pairInfo.PubKey, pairInfo.ServerID, cliNonce, upgRes.ServerNonce)
	if err != nil {
		t.Fatal(err)
	}

	// Grab registered wsClient and push a raw 0xBF binary frame via TrySendBestEffortBinary.
	var activeCl *wsClient
	srv.clientsMu.Lock()
	for cl := range srv.wsClients {
		activeCl = cl
		break
	}
	srv.clientsMu.Unlock()
	if activeCl == nil || activeCl.binarySendFunc() == nil {
		t.Fatalf("expected active wsClient with binarySendFunc enabled")
	}
	rawBinaryFrame := []byte{0xBF, 0x00, 0x00, 0x00, 0x0A, '{', '"', 's', 'e', 'q', '"', ':', '7', '}', '\n', 0xFF, 0xD8, 0xFF, 0xD9}
	if !activeCl.TrySendBestEffortBinary(rawBinaryFrame) {
		t.Fatalf("expected TrySendBestEffortBinary to enqueue frame")
	}

	op, wirePayload, err := conn.ReadMessage()
	if err != nil {
		t.Fatalf("read binary frame: %v", err)
	}
	if op != ws.OpBinary {
		t.Fatalf("expected WebSocket OpBinary (0x2), got opcode 0x%x", op)
	}
	var recvWin crypto.ReplayWindow
	plain, err := crypto.OpenCounterFrame(s2c[:], crypto.DirServerToClient, &recvWin, wirePayload)
	if err != nil {
		t.Fatalf("OpenCounterFrame failed: %v", err)
	}
	if !bytes.Equal(plain, rawBinaryFrame) {
		t.Fatalf("decrypted binary browser frame mismatch:\ngot:  %x\nwant: %x", plain, rawBinaryFrame)
	}

	// 3. packBinaryJSONEnvelope emits 0xBD for small JSON and 0xBE GZIP (>75% smaller) for large snapshots.
	smallJSON := []byte(`{"id":"1","type":"rpc.result","ok":true}`)
	smallPacked := packBinaryJSONEnvelope(smallJSON)
	if len(smallPacked) != 1+len(smallJSON) || smallPacked[0] != binaryJSONRawMagic {
		t.Fatalf("expected 0xBD raw binary envelope for small JSON, got 0x%x len=%d", smallPacked[0], len(smallPacked))
	}
	bigJSON := []byte(`{"type":"sync.snapshot","items":[` + strings.Repeat(`{"title":" повторяющийся чат тест 1234567890","body":"hello world repeated snapshot text"},`, 80) + `{}` + `]}`)
	bigPacked := packBinaryJSONEnvelope(bigJSON)
	if bigPacked[0] != binaryJSONGzipMagic || len(bigPacked) >= len(bigJSON)/4 {
		t.Fatalf("expected 0xBE gzip binary envelope <25%% size, got magic=0x%x packed=%d raw=%d", bigPacked[0], len(bigPacked), len(bigJSON))
	}
}
