package crypto

import "testing"

func FuzzChaCha20Poly1305Open(f *testing.F) {
	f.Add(make([]byte, 32), make([]byte, 12), []byte("aad"), []byte("hello milo"))
	f.Fuzz(func(t *testing.T, key, nonce, aad, pt []byte) {
		if len(key) != 32 || len(nonce) != 12 {
			_, _ = OpenChaCha20Poly1305(key, aad, pt)
			return
		}
		pkt, err := SealChaCha20Poly1305(key, nonce, aad, pt)
		if err != nil {
			t.Fatalf("seal failed: %v", err)
		}
		dec, err := OpenChaCha20Poly1305(key, aad, pkt)
		if err != nil {
			t.Fatalf("open valid packet failed: %v", err)
		}
		if len(dec) != len(pt) {
			t.Fatalf("length mismatch %d vs %d", len(dec), len(pt))
		}
		// Any bit flip must invalidate authentication tag
		tampered := append([]byte(nil), pkt...)
		tampered[len(tampered)-1] ^= 0x80
		if _, err := OpenChaCha20Poly1305(key, aad, tampered); err == nil {
			t.Fatalf("tampered tag accepted")
		}
	})
}
