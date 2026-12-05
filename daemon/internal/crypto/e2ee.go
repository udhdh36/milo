package crypto

import (
	"crypto/ecdh"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"math/bits"
	"os"
	"path/filepath"
	"time"
)

var (
	ErrDecryptFailed = errors.New("e2ee: chacha20-poly1305 authentication failed")
	ErrBadKeyLength  = errors.New("e2ee: key must be 32 bytes")
)

func zeroBytes(b []byte) {
	for i := range b {
		b[i] = 0
	}
}

// ConstantTimeEqual compares two strings in constant time when lengths match.
func ConstantTimeEqual(a, b string) bool {
	if len(a) == 0 || len(a) != len(b) {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1
}

// GenerateRandomNonceB64 generates n cryptographic random bytes encoded as base64url (no padding).
func GenerateRandomNonceB64(n int) (string, error) {
	if n <= 0 {
		n = 32
	}
	b := make([]byte, n)
	if _, err := io.ReadFull(rand.Reader, b); err != nil {
		return "", fmt.Errorf("crypto/rand failed: %w", err)
	}
	return base64.RawURLEncoding.EncodeToString(b), nil
}

// GenerateApprovalCode creates a 6-digit random verification code for pending device approval cards.
// Panics rather than falling back to a predictable constant if OS CSPRNG fails.
func GenerateApprovalCode() string {
	var b [4]byte
	if _, err := io.ReadFull(rand.Reader, b[:]); err != nil {
		panic("crypto/rand unavailable for approval code generation: " + err.Error())
	}
	v := binary.LittleEndian.Uint32(b[:]) % 1000000
	return fmt.Sprintf("%06d", v)
}

func GenerateToken() string {
	var b [32]byte
	if _, err := io.ReadFull(rand.Reader, b[:]); err != nil {
		panic("crypto/rand unavailable for token generation: " + err.Error())
	}
	return hex.EncodeToString(b[:])
}

func GenerateX25519KeyPair() (*ecdh.PrivateKey, string, error) {
	priv, err := ecdh.X25519().GenerateKey(rand.Reader)
	if err != nil {
		return nil, "", err
	}
	return priv, base64.StdEncoding.EncodeToString(priv.PublicKey().Bytes()), nil
}

func DeriveSharedKey(priv *ecdh.PrivateKey, peerPubB64 string, salt string) ([32]byte, error) {
	var out [32]byte
	if priv == nil {
		return out, errors.New("e2ee: nil private key")
	}
	rawPub, err := base64.StdEncoding.DecodeString(peerPubB64)
	if err != nil {
		return out, err
	}
	pub, err := ecdh.X25519().NewPublicKey(rawPub)
	if err != nil {
		return out, err
	}
	shared, err := priv.ECDH(pub)
	if err != nil {
		return out, err
	}
	defer zeroBytes(shared)
	return HKDFSHA256(shared, []byte(salt), []byte("milo-e2ee-v1")), nil
}

func HKDFSHA256(ikm, salt, info []byte) [32]byte {
	if len(salt) == 0 {
		salt = make([]byte, 32)
	}
	mac := hmac.New(sha256.New, salt)
	mac.Write(ikm)
	prk := mac.Sum(nil)
	defer zeroBytes(prk)

	tmac := hmac.New(sha256.New, prk)
	tmac.Write(info)
	tmac.Write([]byte{1})
	okm := tmac.Sum(nil)
	defer zeroBytes(okm)
	var out [32]byte
	copy(out[:], okm[:32])
	return out
}

func VerifyHMACToken(secret, message, macHex string) bool {
	expected, err := hex.DecodeString(macHex)
	if err != nil {
		return false
	}
	m := hmac.New(sha256.New, []byte(secret))
	m.Write([]byte(message))
	return hmac.Equal(m.Sum(nil), expected)
}

func SignHMACToken(secret, message string) string {
	m := hmac.New(sha256.New, []byte(secret))
	m.Write([]byte(message))
	return hex.EncodeToString(m.Sum(nil))
}

// ---------- RFC 8439 ChaCha20-Poly1305 AEAD (zero external deps, bit-exact with C++20 kernel) ----------

const (
	chachaConst0 uint32 = 0x61707865
	chachaConst1 uint32 = 0x3320646e
	chachaConst2 uint32 = 0x79622d32
	chachaConst3 uint32 = 0x6b206574
)

func chacha20BlockWords(k0, k1, k2, k3, k4, k5, k6, k7, counter, n0, n1, n2 uint32) (
	o0, o1, o2, o3, o4, o5, o6, o7, o8, o9, o10, o11, o12, o13, o14, o15 uint32,
) {
	x0, x1, x2, x3 := chachaConst0, chachaConst1, chachaConst2, chachaConst3
	x4, x5, x6, x7 := k0, k1, k2, k3
	x8, x9, x10, x11 := k4, k5, k6, k7
	x12, x13, x14, x15 := counter, n0, n1, n2

	for i := 0; i < 10; i++ {
		// Column rounds
		x0 += x4
		x12 = bits.RotateLeft32(x12^x0, 16)
		x8 += x12
		x4 = bits.RotateLeft32(x4^x8, 12)
		x0 += x4
		x12 = bits.RotateLeft32(x12^x0, 8)
		x8 += x12
		x4 = bits.RotateLeft32(x4^x8, 7)

		x1 += x5
		x13 = bits.RotateLeft32(x13^x1, 16)
		x9 += x13
		x5 = bits.RotateLeft32(x5^x9, 12)
		x1 += x5
		x13 = bits.RotateLeft32(x13^x1, 8)
		x9 += x13
		x5 = bits.RotateLeft32(x5^x9, 7)

		x2 += x6
		x14 = bits.RotateLeft32(x14^x2, 16)
		x10 += x14
		x6 = bits.RotateLeft32(x6^x10, 12)
		x2 += x6
		x14 = bits.RotateLeft32(x14^x2, 8)
		x10 += x14
		x6 = bits.RotateLeft32(x6^x10, 7)

		x3 += x7
		x15 = bits.RotateLeft32(x15^x3, 16)
		x11 += x15
		x7 = bits.RotateLeft32(x7^x11, 12)
		x3 += x7
		x15 = bits.RotateLeft32(x15^x3, 8)
		x11 += x15
		x7 = bits.RotateLeft32(x7^x11, 7)

		// Diagonal rounds
		x0 += x5
		x15 = bits.RotateLeft32(x15^x0, 16)
		x10 += x15
		x5 = bits.RotateLeft32(x5^x10, 12)
		x0 += x5
		x15 = bits.RotateLeft32(x15^x0, 8)
		x10 += x15
		x5 = bits.RotateLeft32(x5^x10, 7)

		x1 += x6
		x12 = bits.RotateLeft32(x12^x1, 16)
		x11 += x12
		x6 = bits.RotateLeft32(x6^x11, 12)
		x1 += x6
		x12 = bits.RotateLeft32(x12^x1, 8)
		x11 += x12
		x6 = bits.RotateLeft32(x6^x11, 7)

		x2 += x7
		x13 = bits.RotateLeft32(x13^x2, 16)
		x8 += x13
		x7 = bits.RotateLeft32(x7^x8, 12)
		x2 += x7
		x13 = bits.RotateLeft32(x13^x2, 8)
		x8 += x13
		x7 = bits.RotateLeft32(x7^x8, 7)

		x3 += x4
		x14 = bits.RotateLeft32(x14^x3, 16)
		x9 += x14
		x4 = bits.RotateLeft32(x4^x9, 12)
		x3 += x4
		x14 = bits.RotateLeft32(x14^x3, 8)
		x9 += x14
		x4 = bits.RotateLeft32(x4^x9, 7)
	}

	return x0 + chachaConst0, x1 + chachaConst1, x2 + chachaConst2, x3 + chachaConst3,
		x4 + k0, x5 + k1, x6 + k2, x7 + k3,
		x8 + k4, x9 + k5, x10 + k6, x11 + k7,
		x12 + counter, x13 + n0, x14 + n1, x15 + n2
}

func chacha20Block(key []byte, counter uint32, nonce []byte, out *[64]byte) {
	_ = key[31]
	_ = nonce[11]
	k0 := binary.LittleEndian.Uint32(key[0:4])
	k1 := binary.LittleEndian.Uint32(key[4:8])
	k2 := binary.LittleEndian.Uint32(key[8:12])
	k3 := binary.LittleEndian.Uint32(key[12:16])
	k4 := binary.LittleEndian.Uint32(key[16:20])
	k5 := binary.LittleEndian.Uint32(key[20:24])
	k6 := binary.LittleEndian.Uint32(key[24:28])
	k7 := binary.LittleEndian.Uint32(key[28:32])
	n0 := binary.LittleEndian.Uint32(nonce[0:4])
	n1 := binary.LittleEndian.Uint32(nonce[4:8])
	n2 := binary.LittleEndian.Uint32(nonce[8:12])

	o0, o1, o2, o3, o4, o5, o6, o7, o8, o9, o10, o11, o12, o13, o14, o15 := chacha20BlockWords(
		k0, k1, k2, k3, k4, k5, k6, k7, counter, n0, n1, n2,
	)
	binary.LittleEndian.PutUint32(out[0:4], o0)
	binary.LittleEndian.PutUint32(out[4:8], o1)
	binary.LittleEndian.PutUint32(out[8:12], o2)
	binary.LittleEndian.PutUint32(out[12:16], o3)
	binary.LittleEndian.PutUint32(out[16:20], o4)
	binary.LittleEndian.PutUint32(out[20:24], o5)
	binary.LittleEndian.PutUint32(out[24:28], o6)
	binary.LittleEndian.PutUint32(out[28:32], o7)
	binary.LittleEndian.PutUint32(out[32:36], o8)
	binary.LittleEndian.PutUint32(out[36:40], o9)
	binary.LittleEndian.PutUint32(out[40:44], o10)
	binary.LittleEndian.PutUint32(out[44:48], o11)
	binary.LittleEndian.PutUint32(out[48:52], o12)
	binary.LittleEndian.PutUint32(out[52:56], o13)
	binary.LittleEndian.PutUint32(out[56:60], o14)
	binary.LittleEndian.PutUint32(out[60:64], o15)
}

func chacha20XOR(dst, src, key, nonce []byte, initialCounter uint32) {
	if len(src) == 0 {
		return
	}
	_ = key[31]
	_ = nonce[11]
	_ = dst[len(src)-1]
	k0 := binary.LittleEndian.Uint32(key[0:4])
	k1 := binary.LittleEndian.Uint32(key[4:8])
	k2 := binary.LittleEndian.Uint32(key[8:12])
	k3 := binary.LittleEndian.Uint32(key[12:16])
	k4 := binary.LittleEndian.Uint32(key[16:20])
	k5 := binary.LittleEndian.Uint32(key[20:24])
	k6 := binary.LittleEndian.Uint32(key[24:28])
	k7 := binary.LittleEndian.Uint32(key[28:32])
	n0 := binary.LittleEndian.Uint32(nonce[0:4])
	n1 := binary.LittleEndian.Uint32(nonce[4:8])
	n2 := binary.LittleEndian.Uint32(nonce[8:12])

	counter := initialCounter
	offset := 0
	for ; offset+64 <= len(src); offset += 64 {
		o0, o1, o2, o3, o4, o5, o6, o7, o8, o9, o10, o11, o12, o13, o14, o15 := chacha20BlockWords(
			k0, k1, k2, k3, k4, k5, k6, k7, counter, n0, n1, n2,
		)
		counter++
		s := src[offset : offset+64]
		d := dst[offset : offset+64]
		binary.LittleEndian.PutUint64(d[0:8], binary.LittleEndian.Uint64(s[0:8])^(uint64(o0)|uint64(o1)<<32))
		binary.LittleEndian.PutUint64(d[8:16], binary.LittleEndian.Uint64(s[8:16])^(uint64(o2)|uint64(o3)<<32))
		binary.LittleEndian.PutUint64(d[16:24], binary.LittleEndian.Uint64(s[16:24])^(uint64(o4)|uint64(o5)<<32))
		binary.LittleEndian.PutUint64(d[24:32], binary.LittleEndian.Uint64(s[24:32])^(uint64(o6)|uint64(o7)<<32))
		binary.LittleEndian.PutUint64(d[32:40], binary.LittleEndian.Uint64(s[32:40])^(uint64(o8)|uint64(o9)<<32))
		binary.LittleEndian.PutUint64(d[40:48], binary.LittleEndian.Uint64(s[40:48])^(uint64(o10)|uint64(o11)<<32))
		binary.LittleEndian.PutUint64(d[48:56], binary.LittleEndian.Uint64(s[48:56])^(uint64(o12)|uint64(o13)<<32))
		binary.LittleEndian.PutUint64(d[56:64], binary.LittleEndian.Uint64(s[56:64])^(uint64(o14)|uint64(o15)<<32))
	}
	if offset < len(src) {
		var block [64]byte
		o0, o1, o2, o3, o4, o5, o6, o7, o8, o9, o10, o11, o12, o13, o14, o15 := chacha20BlockWords(
			k0, k1, k2, k3, k4, k5, k6, k7, counter, n0, n1, n2,
		)
		binary.LittleEndian.PutUint32(block[0:4], o0)
		binary.LittleEndian.PutUint32(block[4:8], o1)
		binary.LittleEndian.PutUint32(block[8:12], o2)
		binary.LittleEndian.PutUint32(block[12:16], o3)
		binary.LittleEndian.PutUint32(block[16:20], o4)
		binary.LittleEndian.PutUint32(block[20:24], o5)
		binary.LittleEndian.PutUint32(block[24:28], o6)
		binary.LittleEndian.PutUint32(block[28:32], o7)
		binary.LittleEndian.PutUint32(block[32:36], o8)
		binary.LittleEndian.PutUint32(block[36:40], o9)
		binary.LittleEndian.PutUint32(block[40:44], o10)
		binary.LittleEndian.PutUint32(block[44:48], o11)
		binary.LittleEndian.PutUint32(block[48:52], o12)
		binary.LittleEndian.PutUint32(block[52:56], o13)
		binary.LittleEndian.PutUint32(block[56:60], o14)
		binary.LittleEndian.PutUint32(block[60:64], o15)

		n := len(src) - offset
		d := dst[offset : offset+n]
		s := src[offset : offset+n]
		i := 0
		for ; i+8 <= n; i += 8 {
			dv := binary.LittleEndian.Uint64(s[i:]) ^ binary.LittleEndian.Uint64(block[i:])
			binary.LittleEndian.PutUint64(d[i:], dv)
		}
		for ; i < n; i++ {
			d[i] = s[i] ^ block[i]
		}
	}
}

type poly1305State struct {
	t0, t1, t2, t3, t4 uint32
	s1, s2, s3, s4     uint32
	h0, h1, h2, h3, h4 uint32
}

func (p *poly1305State) consume16(buf []byte) {
	m0 := binary.LittleEndian.Uint32(buf[0:4])
	m1 := binary.LittleEndian.Uint32(buf[4:8])
	m2 := binary.LittleEndian.Uint32(buf[8:12])
	m3 := binary.LittleEndian.Uint32(buf[12:16])

	h0 := p.h0 + (m0 & 0x03ffffff)
	h1 := p.h1 + uint32(((uint64(m0)>>26)|(uint64(m1)<<6))&0x03ffffff)
	h2 := p.h2 + uint32(((uint64(m1)>>20)|(uint64(m2)<<12))&0x03ffffff)
	h3 := p.h3 + uint32(((uint64(m2)>>14)|(uint64(m3)<<18))&0x03ffffff)
	h4 := p.h4 + ((m3 >> 8) | (1 << 24))

	d0 := uint64(h0)*uint64(p.t0) + uint64(h1)*uint64(p.s4) + uint64(h2)*uint64(p.s3) + uint64(h3)*uint64(p.s2) + uint64(h4)*uint64(p.s1)
	d1 := uint64(h0)*uint64(p.t1) + uint64(h1)*uint64(p.t0) + uint64(h2)*uint64(p.s4) + uint64(h3)*uint64(p.s3) + uint64(h4)*uint64(p.s2)
	d2 := uint64(h0)*uint64(p.t2) + uint64(h1)*uint64(p.t1) + uint64(h2)*uint64(p.t0) + uint64(h3)*uint64(p.s4) + uint64(h4)*uint64(p.s3)
	d3 := uint64(h0)*uint64(p.t3) + uint64(h1)*uint64(p.t2) + uint64(h2)*uint64(p.t1) + uint64(h3)*uint64(p.t0) + uint64(h4)*uint64(p.s4)
	d4 := uint64(h0)*uint64(p.t4) + uint64(h1)*uint64(p.t3) + uint64(h2)*uint64(p.t2) + uint64(h3)*uint64(p.t1) + uint64(h4)*uint64(p.t0)

	c := d0 >> 26
	h0 = uint32(d0) & 0x03ffffff
	d1 += c
	c = d1 >> 26
	h1 = uint32(d1) & 0x03ffffff
	d2 += c
	c = d2 >> 26
	h2 = uint32(d2) & 0x03ffffff
	d3 += c
	c = d3 >> 26
	h3 = uint32(d3) & 0x03ffffff
	d4 += c
	c = d4 >> 26
	h4 = uint32(d4) & 0x03ffffff
	h0 += uint32(c) * 5
	c = uint64(h0 >> 26)
	h0 &= 0x03ffffff
	h1 += uint32(c)

	p.h0, p.h1, p.h2, p.h3, p.h4 = h0, h1, h2, h3, h4
}

func (p *poly1305State) processPadded(data []byte) {
	off := 0
	for ; off+16 <= len(data); off += 16 {
		p.consume16(data[off : off+16])
	}
	if off < len(data) {
		var padded [16]byte
		copy(padded[:], data[off:])
		p.consume16(padded[:])
	}
}

// poly1305Tag implements RFC 8439 Section 2.5 in zero-alloc limb arithmetic.
func poly1305Tag(oneTimeKey []byte, aad, ciphertext []byte, tagOut *[16]byte) {
	r0 := binary.LittleEndian.Uint32(oneTimeKey[0:4]) & 0x0fffffff
	r1 := binary.LittleEndian.Uint32(oneTimeKey[4:8]) & 0x0ffffffc
	r2 := binary.LittleEndian.Uint32(oneTimeKey[8:12]) & 0x0ffffffc
	r3 := binary.LittleEndian.Uint32(oneTimeKey[12:16]) & 0x0ffffffc

	t0 := uint32(r0 & 0x03ffffff)
	t1 := uint32(((uint64(r0) >> 26) | (uint64(r1) << 6)) & 0x03ffffff)
	t2 := uint32(((uint64(r1) >> 20) | (uint64(r2) << 12)) & 0x03ffffff)
	t3 := uint32(((uint64(r2) >> 14) | (uint64(r3) << 18)) & 0x03ffffff)
	t4 := uint32((r3 >> 8) & 0x000fffff)

	st := poly1305State{
		t0: t0, t1: t1, t2: t2, t3: t3, t4: t4,
		s1: t1 * 5, s2: t2 * 5, s3: t3 * 5, s4: t4 * 5,
	}
	st.processPadded(aad)
	st.processPadded(ciphertext)

	var lens [16]byte
	binary.LittleEndian.PutUint64(lens[0:8], uint64(len(aad)))
	binary.LittleEndian.PutUint64(lens[8:16], uint64(len(ciphertext)))
	st.consume16(lens[:])

	h0, h1, h2, h3, h4 := st.h0, st.h1, st.h2, st.h3, st.h4

	// Final freeze mod 2^130 - 5
	c := h1 >> 26
	h1 &= 0x03ffffff
	h2 += c
	c = h2 >> 26
	h2 &= 0x03ffffff
	h3 += c
	c = h3 >> 26
	h3 &= 0x03ffffff
	h4 += c
	c = h4 >> 26
	h4 &= 0x03ffffff
	h0 += c * 5
	c = h0 >> 26
	h0 &= 0x03ffffff
	h1 += c

	g0 := h0 + 5
	c = g0 >> 26
	g0 &= 0x03ffffff
	g1 := h1 + c
	c = g1 >> 26
	g1 &= 0x03ffffff
	g2 := h2 + c
	c = g2 >> 26
	g2 &= 0x03ffffff
	g3 := h3 + c
	c = g3 >> 26
	g3 &= 0x03ffffff
	g4 := h4 + c - (1 << 26)

	mask := (g4 >> 31) - 1
	g0 &= mask
	g1 &= mask
	g2 &= mask
	g3 &= mask
	g4 &= mask
	mask = ^mask
	h0 = (h0 & mask) | g0
	h1 = (h1 & mask) | g1
	h2 = (h2 & mask) | g2
	h3 = (h3 & mask) | g3
	h4 = (h4 & mask) | g4

	f0 := uint64((h0 | (h1 << 26))) + uint64(binary.LittleEndian.Uint32(oneTimeKey[16:20]))
	f1 := uint64(((h1 >> 6) | (h2 << 20))) + uint64(binary.LittleEndian.Uint32(oneTimeKey[20:24])) + (f0 >> 32)
	f2 := uint64(((h2 >> 12) | (h3 << 14))) + uint64(binary.LittleEndian.Uint32(oneTimeKey[24:28])) + (f1 >> 32)
	f3 := uint64(((h3 >> 18) | (h4 << 8))) + uint64(binary.LittleEndian.Uint32(oneTimeKey[28:32])) + (f2 >> 32)

	binary.LittleEndian.PutUint32(tagOut[0:4], uint32(f0))
	binary.LittleEndian.PutUint32(tagOut[4:8], uint32(f1))
	binary.LittleEndian.PutUint32(tagOut[8:12], uint32(f2))
	binary.LittleEndian.PutUint32(tagOut[12:16], uint32(f3))
}

// SealChaCha20Poly1305Append appends nonce(12) || ciphertext || tag(16) to dst,
// allowing callers with a preallocated buffer to encrypt with zero heap allocations.
func SealChaCha20Poly1305Append(dst, key, nonce, aad, plaintext []byte) ([]byte, error) {
	if len(key) != 32 || len(nonce) != 12 {
		return nil, ErrBadKeyLength
	}
	var otk [64]byte
	chacha20Block(key, 0, nonce, &otk)

	need := 12 + len(plaintext) + 16
	base := len(dst)
	if cap(dst)-base < need {
		grown := make([]byte, base+need)
		copy(grown, dst)
		dst = grown
	} else {
		dst = dst[:base+need]
	}

	out := dst[base:]
	copy(out[:12], nonce)
	ct := out[12 : 12+len(plaintext)]
	chacha20XOR(ct, plaintext, key, nonce, 1)

	var tag [16]byte
	poly1305Tag(otk[:32], aad, ct, &tag)
	copy(out[12+len(plaintext):], tag[:])
	return dst, nil
}

// SealChaCha20Poly1305 encrypts plaintext and returns nonce(12) || ciphertext || tag(16).
func SealChaCha20Poly1305(key, nonce, aad, plaintext []byte) ([]byte, error) {
	return SealChaCha20Poly1305Append(nil, key, nonce, aad, plaintext)
}

func SealWithRandomNonceAppend(dst, key, aad, plaintext []byte) ([]byte, error) {
	var nonce [12]byte
	if _, err := io.ReadFull(rand.Reader, nonce[:]); err != nil {
		return nil, err
	}
	return SealChaCha20Poly1305Append(dst, key, nonce[:], aad, plaintext)
}

func SealWithRandomNonce(key, aad, plaintext []byte) ([]byte, error) {
	return SealWithRandomNonceAppend(nil, key, aad, plaintext)
}

// OpenChaCha20Poly1305 decrypts nonce(12) || ciphertext || tag(16).
func OpenChaCha20Poly1305(key, aad, packet []byte) ([]byte, error) {
	if len(key) != 32 || len(packet) < 28 {
		return nil, ErrDecryptFailed
	}
	nonce := packet[:12]
	ct := packet[12 : len(packet)-16]
	recvTag := packet[len(packet)-16:]

	var otk [64]byte
	chacha20Block(key, 0, nonce, &otk)

	var expectedTag [16]byte
	poly1305Tag(otk[:32], aad, ct, &expectedTag)
	if !hmac.Equal(expectedTag[:], recvTag) {
		return nil, ErrDecryptFailed
	}

	plain := make([]byte, len(ct))
	chacha20XOR(plain, ct, key, nonce, 1)
	return plain, nil
}

// LoadOrCreateX25519KeyPair loads a persisted host X25519 keypair from disk or generates & saves one.
func LoadOrCreateX25519KeyPair(path string) (*ecdh.PrivateKey, string, error) {
	if path != "" {
		raw, err := os.ReadFile(path)
		if err == nil && len(raw) > 0 {
			var doc struct {
				PrivKeyB64 string `json:"privKeyB64"`
			}
			if json.Unmarshal(raw, &doc) == nil && doc.PrivKeyB64 != "" {
				if kb, dErr := base64.StdEncoding.DecodeString(doc.PrivKeyB64); dErr == nil {
					if priv, kErr := ecdh.X25519().NewPrivateKey(kb); kErr == nil {
						return priv, base64.StdEncoding.EncodeToString(priv.PublicKey().Bytes()), nil
					}
				}
			}
			// Corrupt identity file: preserve a timestamped backup before regenerating.
			bakPath := fmt.Sprintf("%s.corrupt.%d.bak", path, time.Now().Unix())
			if bErr := os.WriteFile(bakPath, raw, 0o600); bErr != nil {
				log.Printf("[crypto] warning: corrupt %s and failed to write backup %s: %v", path, bakPath, bErr)
			} else {
				log.Printf("[crypto] warning: corrupt %s backed up to %s before regenerating host identity", path, bakPath)
			}
		} else if err != nil && !os.IsNotExist(err) {
			return nil, "", fmt.Errorf("read host identity %s: %w", path, err)
		}
	}
	priv, pubB64, err := GenerateX25519KeyPair()
	if err != nil {
		return nil, "", err
	}
	if path != "" {
		doc := map[string]string{
			"privKeyB64": base64.StdEncoding.EncodeToString(priv.Bytes()),
			"pubKeyB64":  pubB64,
		}
		if b, mErr := json.MarshalIndent(doc, "", "  "); mErr == nil {
			dir := filepath.Dir(path)
			_ = os.MkdirAll(dir, 0o700)
			if tmp, tErr := os.CreateTemp(dir, ".host_identity.*.tmp"); tErr == nil {
				tmpName := tmp.Name()
				_ = tmp.Chmod(0o600)
				_, wErr := tmp.Write(b)
				sErr := tmp.Sync()
				cErr := tmp.Close()
				if wErr == nil && sErr == nil && cErr == nil {
					if rErr := os.Rename(tmpName, path); rErr != nil {
						_ = os.Remove(tmpName)
					}
				} else {
					_ = os.Remove(tmpName)
				}
			}
		}
	}
	return priv, pubB64, nil
}

// FNV1a64 computes fast 64-bit state hash matching C++20 milo_fnv1a64.
func FNV1a64(data []byte) uint64 {
	var h uint64 = 14695981039346656037
	for _, b := range data {
		h ^= uint64(b)
		h *= 1099511628211
	}
	return h
}
