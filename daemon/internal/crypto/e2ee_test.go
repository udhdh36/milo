package crypto

import (
	"bytes"
	"encoding/hex"
	"strings"
	"testing"
	"time"
)

// TestRFC8439AEADVector checks our ChaCha20-Poly1305 implementation against
// the exact official RFC 8439 Section 2.8.2 test vector.
func TestRFC8439AEADVector(t *testing.T) {
	key, _ := hex.DecodeString("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
	nonce, _ := hex.DecodeString("070000004041424344454647")
	aad, _ := hex.DecodeString("50515253c0c1c2c3c4c5c6c7")
	plaintext := []byte("Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.")
	expectedCT, _ := hex.DecodeString(
		"d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d6" +
			"3dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b36" +
			"92ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc" +
			"3ff4def08e4b7a9de576d26586cec64b6116",
	)
	expectedTag, _ := hex.DecodeString("1ae10b594f09e26a7e902ecbd0600691")

	pkt, err := SealChaCha20Poly1305(key, nonce, aad, plaintext)
	if err != nil {
		t.Fatalf("seal failed: %v", err)
	}
	if len(pkt) != 12+len(plaintext)+16 {
		t.Fatalf("unexpected packet len %d", len(pkt))
	}
	if !bytes.Equal(pkt[:12], nonce) {
		t.Fatalf("nonce mismatch")
	}
	if !bytes.Equal(pkt[12:12+len(plaintext)], expectedCT) {
		t.Fatalf("ciphertext mismatch:\ngot:  %x\nwant: %x", pkt[12:12+len(plaintext)], expectedCT)
	}
	if !bytes.Equal(pkt[len(pkt)-16:], expectedTag) {
		t.Fatalf("tag mismatch:\ngot:  %x\nwant: %x", pkt[len(pkt)-16:], expectedTag)
	}

	opened, err := OpenChaCha20Poly1305(key, aad, pkt)
	if err != nil {
		t.Fatalf("open failed: %v", err)
	}
	if !bytes.Equal(opened, plaintext) {
		t.Fatalf("plaintext mismatch")
	}

	// Tampering checks
	badCT := append([]byte(nil), pkt...)
	badCT[20] ^= 0x01
	if _, err := OpenChaCha20Poly1305(key, aad, badCT); err == nil {
		t.Fatalf("expected error on tampered ciphertext")
	}
	if _, err := OpenChaCha20Poly1305(key, []byte("wrong-aad"), pkt); err == nil {
		t.Fatalf("expected error on wrong AAD")
	}
	badKey := append([]byte(nil), key...)
	badKey[0] ^= 0xff
	if _, err := OpenChaCha20Poly1305(badKey, aad, pkt); err == nil {
		t.Fatalf("expected error on wrong key")
	}
}

func TestX25519SharedDerivation(t *testing.T) {
	privA, pubA, err := GenerateX25519KeyPair()
	if err != nil {
		t.Fatalf("keygen A: %v", err)
	}
	privB, pubB, err := GenerateX25519KeyPair()
	if err != nil {
		t.Fatalf("keygen B: %v", err)
	}
	kA, err := DeriveSharedKey(privA, pubB, "srv_test_1")
	if err != nil {
		t.Fatalf("derive A: %v", err)
	}
	kB, err := DeriveSharedKey(privB, pubA, "srv_test_1")
	if err != nil {
		t.Fatalf("derive B: %v", err)
	}
	if kA != kB {
		t.Fatalf("shared keys diverge: %x vs %x", kA, kB)
	}

	msg := []byte(`{"id":"1","method":"chat.send","params":{"text":"你好 Milo"}}`)
	pkt, err := SealWithRandomNonce(kA[:], nil, msg)
	if err != nil {
		t.Fatalf("seal: %v", err)
	}
	dec, err := OpenChaCha20Poly1305(kB[:], nil, pkt)
	if err != nil {
		t.Fatalf("open: %v", err)
	}
	if !bytes.Equal(dec, msg) {
		t.Fatalf("decrypted mismatch")
	}
}

func TestFNV1a64AndApprovalCode(t *testing.T) {
	// Standard FNV-1a 64-bit vector for "foobar" is 0x85944171f73967e8
	got := FNV1a64([]byte("foobar"))
	if got != 0x85944171f73967e8 {
		t.Fatalf("fnv1a64 mismatch: got 0x%x", got)
	}
	code := GenerateApprovalCode()
	if len(code) != 6 {
		t.Fatalf("unexpected approval code format: %q", code)
	}
	for _, ch := range code {
		if ch < '0' || ch > '9' {
			t.Fatalf("approval code must be numeric: %q", code)
		}
	}
}

func TestDirectionalNKv2CounterReplayAndOfferQR(t *testing.T) {
	hostPriv, hostPub, err := GenerateX25519KeyPair()
	if err != nil {
		t.Fatal(err)
	}
	cliPriv, cliPub, err := GenerateX25519KeyPair()
	if err != nil {
		t.Fatal(err)
	}

	c2sCli, s2cCli, fpCli, err := DeriveDirectionalSession(cliPriv, hostPub, "srv_nk_test")
	if err != nil {
		t.Fatal(err)
	}
	c2sHost, s2cHost, fpHost, _, err := DeriveDirectionalSessionAsHost(hostPriv, cliPub, "srv_nk_test")
	if err != nil {
		t.Fatal(err)
	}
	if c2sCli != c2sHost || s2cCli != s2cHost || fpCli != fpHost {
		t.Fatalf("directional session mismatch")
	}
	if c2sCli == s2cCli {
		t.Fatalf("c2s and s2c keys must be distinct")
	}
	if fp := FormatSafetyCode(fpCli); len(fp) != 7 || fp[3] != '-' {
		t.Fatalf("unexpected safety code format: %q", fp)
	}

	var hostWin ReplayWindow
	pkt1, err := SealCounterFrameAppend(nil, c2sCli[:], DirClientToServer, 1, []byte("hello-1"))
	if err != nil {
		t.Fatal(err)
	}
	// Forged packet with huge seq must NOT advance replay window
	forged, _ := SealCounterFrameAppend(nil, c2sCli[:], DirClientToServer, 999999, []byte("evil"))
	forged[len(forged)-1] ^= 0xFF
	if _, err := OpenCounterFrame(c2sHost[:], DirClientToServer, &hostWin, forged); err == nil {
		t.Fatalf("expected forged packet failure")
	}
	if hostWin.MaxSeq != 0 {
		t.Fatalf("forged packet mutated replay window maxSeq=%d", hostWin.MaxSeq)
	}

	// Valid packet 1 decrypts and advances window
	dec1, err := OpenCounterFrame(c2sHost[:], DirClientToServer, &hostWin, pkt1)
	if err != nil || string(dec1) != "hello-1" {
		t.Fatalf("open pkt1 failed: %v %q", err, string(dec1))
	}
	// Replay of seq=1 must fail
	if _, err := OpenCounterFrame(c2sHost[:], DirClientToServer, &hostWin, pkt1); err == nil {
		t.Fatalf("expected replay rejection for seq=1")
	}
	// Out-of-order seq=5 then seq=3 succeeds; seq=3 replay fails; seq=0 fails
	pkt5, _ := SealCounterFrameAppend(nil, c2sCli[:], DirClientToServer, 5, []byte("five"))
	pkt3, _ := SealCounterFrameAppend(nil, c2sCli[:], DirClientToServer, 3, []byte("three"))
	if dec5, err := OpenCounterFrame(c2sHost[:], DirClientToServer, &hostWin, pkt5); err != nil || string(dec5) != "five" {
		t.Fatalf("seq=5 failed: %v", err)
	}
	if dec3, err := OpenCounterFrame(c2sHost[:], DirClientToServer, &hostWin, pkt3); err != nil || string(dec3) != "three" {
		t.Fatalf("out-of-order seq=3 failed: %v", err)
	}
	if _, err := OpenCounterFrame(c2sHost[:], DirClientToServer, &hostWin, pkt3); err == nil {
		t.Fatalf("expected replay rejection for seq=3")
	}
	if _, err := SealCounterFrameAppend(nil, c2sCli[:], DirClientToServer, 0, []byte("zero")); err == nil {
		t.Fatalf("seq=0 must be rejected")
	}

	// Offer URI encode/decode + HMAC token verification
	secret := GenerateToken()
	exp := time.Now().Add(5 * time.Minute).Unix()
	tok := SignOfferToken(secret, "srv_nk_test", exp)
	if !VerifyOfferToken(secret, "srv_nk_test", tok, time.Now().Unix()) {
		t.Fatalf("valid offer token rejected")
	}
	if VerifyOfferToken(secret, "srv_nk_test", tok, exp+10) {
		t.Fatalf("expired offer token accepted")
	}
	offer := PairingOffer{
		Version:            2,
		ServerID:           "srv_nk_test",
		Name:               "MacBook-Pro",
		OSKind:             "MACOS",
		HostPubKey:         hostPub,
		OfferToken:         tok,
		ExpiresAtUnix:      exp,
		Endpoints:          []string{"ws://192.168.1.10:8787/ws"},
		TailscaleEndpoints: []string{"ws://100.64.0.9:8787/ws"},
		TunnelURL:          "wss://demo.trycloudflare.com/ws",
		RelayURL:           "wss://relay.example.com/v1/relay/client",
	}
	uri := EncodePairingOfferURI(offer)
	if !strings.HasPrefix(uri, "milo://pair#offer=") {
		t.Fatalf("unexpected offer uri: %s", uri)
	}
	parsed, err := DecodePairingOfferURI("https://host.local/pair" + strings.TrimPrefix(uri, "milo://pair"))
	if err != nil {
		t.Fatalf("decode offer failed: %v", err)
	}
	if parsed.ServerID != offer.ServerID || parsed.HostPubKey != offer.HostPubKey || parsed.TunnelURL != offer.TunnelURL {
		t.Fatalf("parsed offer mismatch: %+v", parsed)
	}
	if _, err := DecodePairingOfferURI("milo://notify/bot/x_agent?kind=bot_reply"); err == nil {
		t.Fatalf("non-pair milo://notify URI must be rejected by DecodePairingOfferURI")
	}

	// QR matrix + terminal rendering
	sz, grid, err := EncodeQRMatrix(uri)
	if err != nil || sz < 21 || len(grid) != sz*sz {
		t.Fatalf("QR encode failed: size=%d err=%v", sz, err)
	}
	// Top-left 7x7 finder outer ring must be dark (1) at (0,0) and (6,6), separator (7,7) light (0)
	if grid[0] != 1 || grid[6*sz+6] != 1 || grid[7*sz+7] != 0 {
		t.Fatalf("unexpected finder/separator pattern in QR grid")
	}
	termQR, err := RenderTerminalQR(uri)
	if err != nil || !strings.Contains(termQR, "█") {
		t.Fatalf("terminal QR render failed: %v", err)
	}
}

func BenchmarkChaCha20Poly1305Seal4KB(b *testing.B) {
	key := make([]byte, 32)
	nonce := make([]byte, 12)
	plain := make([]byte, 4096)
	b.SetBytes(int64(len(plain)))
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if _, err := SealChaCha20Poly1305(key, nonce, nil, plain); err != nil {
			b.Fatal(err)
		}
	}
}

func BenchmarkChaCha20Poly1305SealAppend4KB(b *testing.B) {
	key := make([]byte, 32)
	nonce := make([]byte, 12)
	plain := make([]byte, 4096)
	dst := make([]byte, 0, len(plain)+32)
	b.SetBytes(int64(len(plain)))
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		var err error
		dst, err = SealChaCha20Poly1305Append(dst[:0], key, nonce, nil, plain)
		if err != nil {
			b.Fatal(err)
		}
	}
}

func BenchmarkChaCha20Poly1305Open4KB(b *testing.B) {
	key := make([]byte, 32)
	nonce := make([]byte, 12)
	plain := make([]byte, 4096)
	pkt, _ := SealChaCha20Poly1305(key, nonce, nil, plain)
	b.SetBytes(int64(len(plain)))
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		if _, err := OpenChaCha20Poly1305(key, nil, pkt); err != nil {
			b.Fatal(err)
		}
	}
}
