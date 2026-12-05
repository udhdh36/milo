package crypto

import (
	"bytes"
	"encoding/hex"
	"testing"
)

// TestRFC8439ChaCha20BlockVector verifies the register-unrolled chacha20BlockWords
// against the official RFC 8439 Section 2.3.2 block test vector and multi-length XOR roundtrips.
func TestRFC8439ChaCha20BlockVector(t *testing.T) {
	key, _ := hex.DecodeString("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
	nonce, _ := hex.DecodeString("000000090000004a00000000")
	want, _ := hex.DecodeString(
		"10f1e7e4d13b5915500fdd1fa32071c4" +
			"c7d1f4c733c068030422aa9ac3d46c4e" +
			"d2826446079faa0914c2d705d98b02a2" +
			"b5129cd1de164eb9cbd083e8a2503c4e",
	)
	var got [64]byte
	chacha20Block(key, 1, nonce, &got)
	if !bytes.Equal(got[:], want) {
		t.Fatalf("RFC 8439 block vector mismatch:\ngot:  %x\nwant: %x", got[:], want)
	}

	// Verify chacha20XOR + AEAD across boundary sizes (0, partial, exact block, multi-block + tail).
	for _, sz := range []int{0, 1, 7, 8, 15, 63, 64, 65, 127, 128, 129, 1024, 65537} {
		plain := make([]byte, sz)
		for i := range plain {
			plain[i] = byte((i*31 + 7) & 0xff)
		}
		sealed, err := SealChaCha20Poly1305(key, nonce, []byte("aad"), plain)
		if err != nil {
			t.Fatalf("seal size=%d failed: %v", sz, err)
		}
		opened, err := OpenChaCha20Poly1305(key, []byte("aad"), sealed)
		if err != nil {
			t.Fatalf("open size=%d failed: %v", sz, err)
		}
		if !bytes.Equal(opened, plain) {
			t.Fatalf("roundtrip mismatch at size=%d", sz)
		}
	}
}

func BenchmarkChaCha20XOR64KB(b *testing.B) {
	key := make([]byte, 32)
	nonce := make([]byte, 12)
	src := make([]byte, 64*1024)
	dst := make([]byte, 64*1024)
	b.SetBytes(int64(len(src)))
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		chacha20XOR(dst, src, key, nonce, 1)
	}
}
