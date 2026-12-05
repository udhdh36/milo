package server

import (
	"bytes"
	"compress/gzip"
	"context"
	"encoding/json"
	"fmt"
	"image"
	"image/color"
	"io"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	"milo.nexusai/daemon/internal/crypto"
	"milo.nexusai/daemon/internal/proto"
	"milo.nexusai/daemon/internal/ws"
)

func strPtrTest(s string) *string { return &s }
func intPtrTest(v int) *int       { return &v }

func TestTypedEqualityParityWithReflectDeepEqual(t *testing.T) {
	makeMsgs := func() []proto.ChatMessage {
		return []proto.ChatMessage{
			{
				ID:           "m1",
				IsUser:       true,
				Text:         "hello",
				Timestamp:    "10:00",
				Attachments:  []proto.Attachment{{ID: "a1", Kind: "IMAGE", Name: "p.png", RemotePath: strPtrTest("/v1/attachments/p.png"), SizeBytes: 42}},
				ProviderName: strPtrTest("Claude"),
				ModelName:    strPtrTest("Claude 4.6"),
				EffortLabel:  strPtrTest("High"),
			},
			{
				ID:           "m2",
				IsUser:       false,
				Text:         "world",
				ThinkingText: "thinking...",
				ModelTag:     strPtrTest("Claude"),
				ProcessSteps: []proto.BotProcessStep{{
					UID:             "st1",
					Title:           "Read",
					Command:         "read_file a.go",
					Status:          "completed",
					ArgsSummary:     []proto.ProcessStepArg{{Key: "path", Value: "a.go"}},
					AfterTextOffset: intPtrTest(3),
				}},
				ApprovalCard: &proto.BotApprovalCard{ID: "ap1", Title: "Run", Decision: "APPROVED"},
				RunDiffCard:  &proto.BotRunDiffCard{Summary: "+1 -0", Files: []proto.BotDiffFile{{Path: "a.go", Additions: 1}}},
			},
		}
	}

	a := makeMsgs()
	b := makeMsgs()
	if !chatMessagesEqual(a, b) || !reflect.DeepEqual(a, b) {
		t.Fatalf("expected identical ChatMessage slices to be equal")
	}

	// Single-field mutations must be detected identically to reflect.DeepEqual.
	mutations := []func([]proto.ChatMessage){
		func(m []proto.ChatMessage) { m[1].Text = "changed" },
		func(m []proto.ChatMessage) { m[1].ThinkingText = "changed" },
		func(m []proto.ChatMessage) { m[0].Attachments[0].SizeBytes = 99 },
		func(m []proto.ChatMessage) { m[1].ProcessSteps[0].ArgsSummary[0].Value = "b.go" },
		func(m []proto.ChatMessage) { m[1].ProcessSteps[0].AfterTextOffset = intPtrTest(9) },
		func(m []proto.ChatMessage) { m[1].ApprovalCard.Decision = "REJECTED" },
		func(m []proto.ChatMessage) { m[1].RunDiffCard.Files[0].Additions = 2 },
		func(m []proto.ChatMessage) { m[0].ModelName = strPtrTest("GPT-5.4") },
	}
	for idx, mut := range mutations {
		c := makeMsgs()
		mut(c)
		if chatMessagesEqual(a, c) != reflect.DeepEqual(a, c) {
			t.Fatalf("mutation %d diverged from reflect.DeepEqual", idx)
		}
	}

	makeBubbles := func() []proto.BotChatBubble {
		return []proto.BotChatBubble{{
			ID:             "b1",
			Text:           "reply",
			DeliveryStatus: "REPLIED",
			SpeakerBotID:   strPtrTest("bot_1"),
			Reactions:      []proto.BotBubbleReaction{{Emoji: "👍", ActorID: "user", IsFromUser: true}},
			QuestionCard:   &proto.BotQuestionCard{ID: "q1", Question: "pick?", Options: []string{"A", "B"}, SelectedOption: strPtrTest("A")},
			TakeoverCard:   &proto.BotTakeoverCard{ID: "t1", Title: "Login", IsResolved: false},
			ReplyQuote:     &proto.BotReplyQuote{BubbleID: "u1", Excerpt: "hi"},
			ForwardRecord:  &proto.BotForwardRecord{Title: "Fwd", Lines: []string{"line1"}},
		}}
	}
	ba, bb := makeBubbles(), makeBubbles()
	if !botBubblesEqual(ba, bb) {
		t.Fatalf("expected identical BotChatBubble slices to be equal")
	}
	bb[0].QuestionCard.Options[1] = "C"
	if botBubblesEqual(ba, bb) {
		t.Fatalf("expected QuestionCard option mutation to be detected")
	}

	qa := []proto.BotQueuedPrompt{{ID: "q1", Text: "next", TopicID: strPtrTest("t1")}}
	qb := []proto.BotQueuedPrompt{{ID: "q1", Text: "next", TopicID: strPtrTest("t2")}}
	if !botQueuedPromptsEqual(qa, qa) || botQueuedPromptsEqual(qa, qb) {
		t.Fatalf("botQueuedPromptsEqual mismatch")
	}
	ta := []proto.BotGroupTopic{{ID: "tp1", Title: "General", Messages: makeBubbles()}}
	tb := []proto.BotGroupTopic{{ID: "tp1", Title: "General", Messages: makeBubbles()}}
	if !botTopicsEqual(ta, tb) {
		t.Fatalf("expected identical BotGroupTopic slices to be equal")
	}
	tb[0].HasUnread = true
	if botTopicsEqual(ta, tb) {
		t.Fatalf("expected topic HasUnread change to be detected")
	}
	sa := []proto.BotSideChat{{ID: "sc1", Title: "Side", Messages: makeBubbles()}}
	sb := []proto.BotSideChat{{ID: "sc1", Title: "Side", Messages: makeBubbles()}}
	if !botSideChatsEqual(sa, sb) {
		t.Fatalf("expected identical BotSideChat slices to be equal")
	}
	sb[0].ProviderSessionID = "ps_2"
	if botSideChatsEqual(sa, sb) {
		t.Fatalf("expected side chat ProviderSessionID change to be detected")
	}
}

func TestE2EEUpgradeRekeyOrderingWithConcurrentBroadcasts(t *testing.T) {
	srv, ts := setupTestServer(t)
	defer ts.Close()
	tok := srv.Store.LocalAuthToken()

	wsAddr := strings.TrimPrefix(ts.URL, "http://")
	conn, err := ws.Dial(wsAddr, "/ws?e2ee=1", map[string]string{"Authorization": "Bearer " + tok}, 5*time.Second)
	if err != nil {
		t.Fatalf("ws dial failed: %v", err)
	}
	defer conn.Close()

	cliPriv, cliPub, err := crypto.GenerateX25519KeyPair()
	if err != nil {
		t.Fatal(err)
	}
	cliNonce, err := crypto.GenerateRandomNonceB64(32)
	if err != nil {
		t.Fatal(err)
	}

	// Send e2ee.upgrade with nk-v2 + binaryEnvelopes enabled.
	upgReq, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "upg_order_1",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]any{
			"clientPubKey":    cliPub,
			"protocol":        "nk-v2",
			"clientNonce":     cliNonce,
			"binaryFrames":    true,
			"binaryEnvelopes": true,
		}),
	})
	if err := conn.WriteText(upgReq); err != nil {
		t.Fatal(err)
	}

	op, raw, err := conn.ReadMessage()
	if err != nil || op != ws.OpText {
		t.Fatalf("expected plaintext text reply for initial e2ee.upgrade, got op=%d err=%v", op, err)
	}
	var upgEnv proto.RpcEnvelope
	if err := json.Unmarshal(raw, &upgEnv); err != nil || upgEnv.ID != "upg_order_1" {
		t.Fatalf("unexpected upgrade response: %s", string(raw))
	}
	var upgRes struct {
		HostPubKey  string `json:"hostPubKey"`
		ServerID    string `json:"serverId"`
		ServerNonce string `json:"serverNonce"`
	}
	if err := json.Unmarshal(upgEnv.Result, &upgRes); err != nil || upgRes.HostPubKey == "" {
		t.Fatalf("unexpected upgrade result: %s", string(upgEnv.Result))
	}

	c2s, s2c, _, err := crypto.DeriveDirectionalSessionWithNonces(cliPriv, upgRes.HostPubKey, upgRes.ServerID, cliNonce, upgRes.ServerNonce)
	if err != nil {
		t.Fatal(err)
	}

	// Send authenticated hello under c2s seq=1 so the client subscribes to Store broadcasts.
	helloPlain, _ := json.Marshal(proto.RpcEnvelope{ID: "h1", Method: "hello", Params: mustJSON(map[string]any{"lastRev": 0})})
	helloSealed, err := crypto.SealCounterFrameAppend(nil, c2s[:], crypto.DirClientToServer, 1, helloPlain)
	if err != nil {
		t.Fatal(err)
	}
	if err := conn.WriteBinary(helloSealed); err != nil {
		t.Fatal(err)
	}

	var recvWin crypto.ReplayWindow
	readDecrypted := func() proto.RpcEnvelope {
		t.Helper()
		_ = conn.SetReadDeadline(time.Now().Add(5 * time.Second))
		op, pkt, rErr := conn.ReadMessage()
		if rErr != nil {
			t.Fatalf("ReadMessage failed: %v", rErr)
		}
		if op != ws.OpBinary {
			t.Fatalf("expected binary frame after binaryEnvelopes upgrade, got op=%d", op)
		}
		plain, oErr := crypto.OpenCounterFrame(s2c[:], crypto.DirServerToClient, &recvWin, pkt)
		if oErr != nil {
			t.Fatalf("OpenCounterFrame failed: %v", oErr)
		}
		var jsonBytes []byte
		switch plain[0] {
		case binaryJSONRawMagic:
			jsonBytes = plain[1:]
		case binaryJSONGzipMagic:
			gr, gErr := gzip.NewReader(bytes.NewReader(plain[1:]))
			if gErr != nil {
				t.Fatalf("gzip open failed: %v", gErr)
			}
			jsonBytes, _ = io.ReadAll(gr)
			_ = gr.Close()
		default:
			t.Fatalf("unknown binary envelope magic 0x%x", plain[0])
		}
		var env proto.RpcEnvelope
		if err := json.Unmarshal(jsonBytes, &env); err != nil {
			t.Fatalf("json decode failed: %v", err)
		}
		return env
	}

	snapEnv := readDecrypted()
	if snapEnv.Type != proto.EventSyncSnapshot {
		t.Fatalf("expected sync.snapshot, got %q", snapEnv.Type)
	}

	// Emit a burst of broadcasts + perform an in-band rekey; every single frame before and after
	// must decrypt cleanly with strictly ordered sequence counters!
	for i := 0; i < 8; i++ {
		srv.Store.BroadcastEnvelope(proto.RpcEnvelope{
			Type: proto.EventSyncDelta,
			Delta: &proto.DeltaPatch{
				Kind:       "messageChunk",
				SessionID:  "s_order",
				MessageID:  "m_order",
				TextAppend: fmt.Sprintf("pre_%d", i),
			},
		})
	}
	for i := 0; i < 8; i++ {
		ev := readDecrypted()
		want := fmt.Sprintf("pre_%d", i)
		if ev.Delta == nil || ev.Delta.TextAppend != want {
			t.Fatalf("out-of-order broadcast %d: got %+v, want %q", i, ev.Delta, want)
		}
	}

	// Now perform an in-band rekey (second e2ee.upgrade encrypted under old c2s key) and verify:
	// 1. The rekey reply is decrypted under the OLD s2c key.
	// 2. Subsequent broadcasts are decrypted cleanly under the NEW s2c2 key starting at seq=1!
	cliPriv2, cliPub2, err := crypto.GenerateX25519KeyPair()
	if err != nil {
		t.Fatal(err)
	}
	cliNonce2, err := crypto.GenerateRandomNonceB64(32)
	if err != nil {
		t.Fatal(err)
	}
	rekeyPlain, _ := json.Marshal(proto.RpcEnvelope{
		ID:     "upg_rekey_2",
		Method: "e2ee.upgrade",
		Params: mustJSON(map[string]any{
			"clientPubKey":    cliPub2,
			"protocol":        "nk-v2",
			"clientNonce":     cliNonce2,
			"binaryFrames":    true,
			"binaryEnvelopes": true,
		}),
	})
	rekeySealed, err := crypto.SealCounterFrameAppend(nil, c2s[:], crypto.DirClientToServer, 2, rekeyPlain)
	if err != nil {
		t.Fatal(err)
	}
	if err := conn.WriteBinary(rekeySealed); err != nil {
		t.Fatal(err)
	}

	rekeyReply := readDecrypted()
	if rekeyReply.ID != "upg_rekey_2" || rekeyReply.Error != "" {
		t.Fatalf("unexpected rekey reply: %+v", rekeyReply)
	}
	var upgRes2 struct {
		HostPubKey  string `json:"hostPubKey"`
		ServerID    string `json:"serverId"`
		ServerNonce string `json:"serverNonce"`
	}
	if err := json.Unmarshal(rekeyReply.Result, &upgRes2); err != nil || upgRes2.ServerNonce == "" {
		t.Fatalf("unexpected rekey result: %s", string(rekeyReply.Result))
	}
	_, s2c2, _, err := crypto.DeriveDirectionalSessionWithNonces(cliPriv2, upgRes2.HostPubKey, upgRes2.ServerID, cliNonce2, upgRes2.ServerNonce)
	if err != nil {
		t.Fatal(err)
	}
	// Switch client receiver to new s2c2 key & fresh replay window (expecting seq=1,2,3...).
	s2c = s2c2
	recvWin = crypto.ReplayWindow{}

	for i := 0; i < 6; i++ {
		srv.Store.BroadcastEnvelope(proto.RpcEnvelope{
			Type: proto.EventSyncDelta,
			Delta: &proto.DeltaPatch{
				Kind:       "messageChunk",
				SessionID:  "s_order",
				MessageID:  "m_order",
				TextAppend: fmt.Sprintf("post_%d", i),
			},
		})
	}
	for i := 0; i < 6; i++ {
		ev := readDecrypted()
		want := fmt.Sprintf("post_%d", i)
		if ev.Delta == nil || ev.Delta.TextAppend != want {
			t.Fatalf("post-rekey broadcast %d mismatch: got %+v, want %q", i, ev.Delta, want)
		}
	}
	if recvWin.MaxSeq != 6 {
		t.Fatalf("expected post-rekey monotonic seq=6, got %d", recvWin.MaxSeq)
	}
}

func TestDownscaleDirectPixelFormatsAndThumbSingleflight(t *testing.T) {
	// Test RGBA, NRGBA, and YCbCr direct pixel fast-paths.
	rgba := image.NewRGBA(image.Rect(0, 0, 400, 200))
	nrgba := image.NewNRGBA(image.Rect(0, 0, 400, 200))
	ycbcr := image.NewYCbCr(image.Rect(0, 0, 400, 200), image.YCbCrSubsampleRatio420)
	for y := 0; y < 200; y++ {
		for x := 0; x < 400; x++ {
			rgba.SetRGBA(x, y, color.RGBA{R: 100, G: 150, B: 200, A: 255})
			nrgba.SetNRGBA(x, y, color.NRGBA{R: 100, G: 150, B: 200, A: 255})
		}
	}
	for i := range ycbcr.Y {
		ycbcr.Y[i] = 128
	}
	for i := range ycbcr.Cb {
		ycbcr.Cb[i] = 128
		ycbcr.Cr[i] = 128
	}
	for name, src := range map[string]image.Image{"RGBA": rgba, "NRGBA": nrgba, "YCbCr": ycbcr} {
		scaled := downscaleImageBilinear(src, 100)
		if scaled.Bounds().Dx() != 100 || scaled.Bounds().Dy() != 50 {
			t.Fatalf("%s scaled bounds = %v, want 100x50", name, scaled.Bounds())
		}
	}

	// Concurrent thumbnail requests for same file must all succeed cleanly via singleflight.
	srv, ts := setupTestServer(t)
	defer ts.Close()
	fn, _, err := srv.saveAttachmentBytes("sf_test.png", "IMAGE", makeTestPNGBytes(t, 600, 400))
	if err != nil {
		t.Fatal(err)
	}
	fullReal, err := srv.resolveSafeUploadFile(fn)
	if err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	errs := make(chan error, 8)
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			raw, meta, tErr := srv.buildOrLoadAttachmentThumb(context.Background(), fullReal, 180)
			if tErr != nil || len(raw) == 0 || meta.Width != 180 {
				errs <- fmt.Errorf("thumb failed: len=%d meta=%+v err=%v", len(raw), meta, tErr)
			}
		}()
	}
	wg.Wait()
	close(errs)
	for e := range errs {
		t.Fatal(e)
	}
}

func BenchmarkChatMessagesEqual(b *testing.B) {
	msgsA := make([]proto.ChatMessage, 50)
	msgsB := make([]proto.ChatMessage, 50)
	for i := range msgsA {
		m := proto.ChatMessage{
			ID:           fmt.Sprintf("m_%d", i),
			IsUser:       i%2 == 0,
			Text:         strings.Repeat("message content ", 20),
			Timestamp:    "12:00",
			ProviderName: strPtrTest("Claude"),
			ModelName:    strPtrTest("Claude 4.6"),
		}
		msgsA[i] = m
		msgsB[i] = m
	}
	b.Run("TypedEqual", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if !chatMessagesEqual(msgsA, msgsB) {
				b.Fatal("expected equal")
			}
		}
	})
	b.Run("ReflectDeepEqual", func(b *testing.B) {
		b.ReportAllocs()
		for i := 0; i < b.N; i++ {
			if !reflect.DeepEqual(msgsA, msgsB) {
				b.Fatal("expected equal")
			}
		}
	})
}
