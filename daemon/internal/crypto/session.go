package crypto

import (
	"crypto/ecdh"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"strconv"
	"strings"
)

const (
	DirClientToServer byte = 1
	DirServerToClient byte = 2
)

var (
	ErrReplayOrSeq  = errors.New("e2ee: invalid or replayed sequence number")
	ErrInvalidOffer = errors.New("pair: invalid pairing offer")
)

// ReplayWindow implements a zero-allocation 64-packet sliding-window replay filter.
// Callers MUST invoke Check before AEAD authentication and Commit ONLY after tag verification succeeds.
type ReplayWindow struct {
	MaxSeq uint64
	Bitmap uint64
}

func (w *ReplayWindow) Check(seq uint64) bool {
	if seq == 0 {
		return false
	}
	if w == nil || seq > w.MaxSeq {
		return true
	}
	diff := w.MaxSeq - seq
	if diff >= 64 {
		return false
	}
	return ((w.Bitmap >> diff) & 1) == 0
}

func (w *ReplayWindow) Commit(seq uint64) {
	if w == nil || seq == 0 {
		return
	}
	if seq > w.MaxSeq {
		shift := seq - w.MaxSeq
		if shift >= 64 {
			w.Bitmap = 1
		} else {
			w.Bitmap = (w.Bitmap << shift) | 1
		}
		w.MaxSeq = seq
		return
	}
	diff := w.MaxSeq - seq
	if diff < 64 {
		w.Bitmap |= uint64(1) << diff
	}
}

// SessionContext binds optional per-connection client & server nonces into the nk-v2 transcript
// while remaining bit-exact with C++20 milo_derive_directional_session (server_id parameter).
func SessionContext(serverID, clientNonce, serverNonce string) string {
	cn := strings.TrimSpace(clientNonce)
	sn := strings.TrimSpace(serverNonce)
	if cn != "" && sn != "" {
		return serverID + "|" + cn + "|" + sn
	}
	return serverID
}

// DeriveDirectionalSession implements Paseo Noise_NK-inspired directional key schedule
// matching C++20 milo_derive_directional_session bit-for-bit.
func DeriveDirectionalSession(priv *ecdh.PrivateKey, peerPubB64, serverID string) (c2s, s2c [32]byte, safetyCode uint32, err error) {
	return DeriveDirectionalSessionWithNonces(priv, peerPubB64, serverID, "", "")
}

// DeriveDirectionalSessionWithNonces binds per-connection client/server nonces into the key schedule
// to guarantee unique traffic keys across reconnects.
func DeriveDirectionalSessionWithNonces(priv *ecdh.PrivateKey, peerPubB64, serverID, clientNonce, serverNonce string) (c2s, s2c [32]byte, safetyCode uint32, err error) {
	if priv == nil {
		return c2s, s2c, 0, errors.New("e2ee: nil private key")
	}
	rawPeer, dErr := base64.StdEncoding.DecodeString(strings.TrimSpace(peerPubB64))
	if dErr != nil {
		return c2s, s2c, 0, dErr
	}
	peerPub, pErr := ecdh.X25519().NewPublicKey(rawPeer)
	if pErr != nil {
		return c2s, s2c, 0, pErr
	}
	rawShared, eErr := priv.ECDH(peerPub)
	if eErr != nil {
		return c2s, s2c, 0, eErr
	}
	ctxID := SessionContext(serverID, clientNonce, serverNonce)
	c2s, s2c, safetyCode = DeriveDirectionalKeysFromShared(rawShared, priv.PublicKey().Bytes(), rawPeer, ctxID)
	zeroBytes(rawShared)
	return c2s, s2c, safetyCode, nil
}

// DeriveDirectionalKeysFromShared computes (c2sKey, s2cKey, safetyCode) from raw 32-byte ECDH secret.
// Note clientPub32 is always the initiator (client) X25519 public key and hostPub32 is the responder (host) static public key.
func DeriveDirectionalKeysFromShared(rawShared, clientPub32, hostPub32 []byte, serverID string) (c2s, s2c [32]byte, safetyCode uint32) {
	h := sha256.New()
	h.Write([]byte("milo-nk-v2|"))
	h.Write([]byte(serverID))
	h.Write([]byte("|"))
	h.Write(clientPub32)
	h.Write(hostPub32)
	th := h.Sum(nil)
	defer zeroBytes(th)

	prkMac := hmac.New(sha256.New, th)
	prkMac.Write(rawShared)
	prk := prkMac.Sum(nil)
	defer zeroBytes(prk)

	derive := func(label []byte) [32]byte {
		m := hmac.New(sha256.New, prk)
		m.Write(label)
		sum := m.Sum(nil)
		var out [32]byte
		copy(out[:], sum)
		zeroBytes(sum)
		return out
	}

	c2s = derive([]byte{'c', '2', 's', 0x01})
	s2c = derive([]byte{'s', '2', 'c', 0x01})
	fp := derive([]byte{'f', 'p', 0x01})
	safetyCode = binary.LittleEndian.Uint32(fp[:4]) % 1000000
	zeroBytes(fp[:])
	return c2s, s2c, safetyCode
}

// DeriveDirectionalSessionAsHost derives directional keys from the host perspective
// (host's priv corresponds to hostPub32, peerPubB64 is clientPub32).
func DeriveDirectionalSessionAsHost(hostPriv *ecdh.PrivateKey, clientPubB64, serverID string) (c2s, s2c [32]byte, safetyCode uint32, clientPubRaw []byte, err error) {
	return DeriveDirectionalSessionAsHostWithNonces(hostPriv, clientPubB64, serverID, "", "")
}

// DeriveDirectionalSessionAsHostWithNonces derives host-side directional keys bound to fresh connection nonces.
func DeriveDirectionalSessionAsHostWithNonces(hostPriv *ecdh.PrivateKey, clientPubB64, serverID, clientNonce, serverNonce string) (c2s, s2c [32]byte, safetyCode uint32, clientPubRaw []byte, err error) {
	if hostPriv == nil {
		return c2s, s2c, 0, nil, errors.New("e2ee: nil host private key")
	}
	rawCli, dErr := base64.StdEncoding.DecodeString(strings.TrimSpace(clientPubB64))
	if dErr != nil {
		return c2s, s2c, 0, nil, dErr
	}
	cliPub, pErr := ecdh.X25519().NewPublicKey(rawCli)
	if pErr != nil {
		return c2s, s2c, 0, nil, pErr
	}
	rawShared, eErr := hostPriv.ECDH(cliPub)
	if eErr != nil {
		return c2s, s2c, 0, nil, eErr
	}
	ctxID := SessionContext(serverID, clientNonce, serverNonce)
	c2s, s2c, safetyCode = DeriveDirectionalKeysFromShared(rawShared, rawCli, hostPriv.PublicKey().Bytes(), ctxID)
	zeroBytes(rawShared)
	return c2s, s2c, safetyCode, rawCli, nil
}

func FormatSafetyCode(code uint32) string {
	c := code % 1000000
	return fmt.Sprintf("%03d-%03d", c/1000, c%1000)
}

// SealCounterFrameAppend encrypts plaintext using deterministic counter nonce & 9-byte AAD,
// appending seq_le(8) || ciphertext || tag(16) to dst.
func SealCounterFrameAppend(dst, key []byte, direction byte, seq uint64, plaintext []byte) ([]byte, error) {
	if len(key) != 32 || seq == 0 {
		return nil, ErrBadKeyLength
	}
	var seqLE [8]byte
	binary.LittleEndian.PutUint64(seqLE[:], seq)

	var nonce [12]byte
	nonce[0] = direction
	copy(nonce[4:12], seqLE[:])

	var aad [9]byte
	aad[0] = direction
	copy(aad[1:9], seqLE[:])

	var otk [64]byte
	chacha20Block(key, 0, nonce[:], &otk)
	defer zeroBytes(otk[:])

	need := 8 + len(plaintext) + 16
	base := len(dst)
	if cap(dst)-base < need {
		grown := make([]byte, base+need)
		copy(grown, dst)
		dst = grown
	} else {
		dst = dst[:base+need]
	}

	out := dst[base:]
	copy(out[:8], seqLE[:])
	ct := out[8 : 8+len(plaintext)]
	chacha20XOR(ct, plaintext, key, nonce[:], 1)

	var tag [16]byte
	poly1305Tag(otk[:32], aad[:], ct, &tag)
	copy(out[8+len(plaintext):], tag[:])
	return dst, nil
}

// OpenCounterFrame verifies and decrypts seq_le(8) || ciphertext || tag(16) with 64-packet replay window.
func OpenCounterFrame(key []byte, direction byte, win *ReplayWindow, packet []byte) ([]byte, error) {
	if len(key) != 32 || len(packet) < 24 {
		return nil, ErrDecryptFailed
	}
	seq := binary.LittleEndian.Uint64(packet[:8])
	if seq == 0 {
		return nil, ErrReplayOrSeq
	}
	if win != nil && !win.Check(seq) {
		return nil, ErrReplayOrSeq
	}

	var nonce [12]byte
	nonce[0] = direction
	copy(nonce[4:12], packet[:8])

	var aad [9]byte
	aad[0] = direction
	copy(aad[1:9], packet[:8])

	ct := packet[8 : len(packet)-16]
	recvTag := packet[len(packet)-16:]

	var otk [64]byte
	chacha20Block(key, 0, nonce[:], &otk)
	defer zeroBytes(otk[:])

	var expectedTag [16]byte
	poly1305Tag(otk[:32], aad[:], ct, &expectedTag)
	if !hmac.Equal(expectedTag[:], recvTag) {
		return nil, ErrDecryptFailed
	}

	plain := make([]byte, len(ct))
	if len(ct) > 0 {
		chacha20XOR(plain, ct, key, nonce[:], 1)
	}
	if win != nil {
		win.Commit(seq)
	}
	return plain, nil
}

// PairingOffer is the self-contained Paseo-style fragment payload embedded inside
// milo://pair#offer=<base64url> or http://<host>:<port>/pair#offer=<base64url>.
type PairingOffer struct {
	Version            int      `json:"v"`
	ServerID           string   `json:"sid"`
	Name               string   `json:"n,omitempty"`
	OSKind             string   `json:"os,omitempty"`
	HostPubKey         string   `json:"pk"`
	OfferToken         string   `json:"ot,omitempty"`
	ExpiresAtUnix      int64    `json:"exp,omitempty"`
	Endpoints          []string `json:"ep,omitempty"`
	TailscaleEndpoints []string `json:"ts,omitempty"`
	TunnelURL          string   `json:"tu,omitempty"`
	RelayURL           string   `json:"ru,omitempty"`
}

func SignOfferToken(secret, serverID string, expUnix int64) string {
	msg := fmt.Sprintf("offer:%s:%d", serverID, expUnix)
	return fmt.Sprintf("%d.%s", expUnix, SignHMACToken(secret, msg))
}

func VerifyOfferToken(secret, serverID, token string, nowUnix int64) bool {
	parts := strings.SplitN(strings.TrimSpace(token), ".", 2)
	if len(parts) != 2 {
		return false
	}
	expUnix, err := strconv.ParseInt(parts[0], 10, 64)
	if err != nil || expUnix <= nowUnix {
		return false
	}
	msg := fmt.Sprintf("offer:%s:%d", serverID, expUnix)
	return VerifyHMACToken(secret, msg, parts[1])
}

func EncodePairingOfferURI(offer PairingOffer) string {
	if offer.Version == 0 {
		offer.Version = 2
	}
	raw, _ := json.Marshal(offer)
	return "milo://pair#offer=" + base64.RawURLEncoding.EncodeToString(raw)
}

func DecodePairingOfferURI(input string) (PairingOffer, error) {
	var out PairingOffer
	trimmed := strings.TrimSpace(input)
	if trimmed == "" {
		return out, ErrInvalidOffer
	}
	if u, err := url.Parse(trimmed); err == nil && strings.EqualFold(u.Scheme, "milo") && !strings.EqualFold(u.Host, "pair") {
		return out, ErrInvalidOffer
	}
	encoded := trimmed
	if idx := strings.Index(trimmed, "#offer="); idx >= 0 {
		encoded = trimmed[idx+len("#offer="):]
	} else if idx := strings.Index(trimmed, "offer="); idx >= 0 {
		encoded = trimmed[idx+len("offer="):]
	} else if u, err := url.Parse(trimmed); err == nil {
		if frag := u.Fragment; strings.HasPrefix(frag, "offer=") {
			encoded = strings.TrimPrefix(frag, "offer=")
		} else if q := u.Query().Get("offer"); q != "" {
			encoded = q
		}
	}
	if amp := strings.IndexByte(encoded, '&'); amp >= 0 {
		encoded = encoded[:amp]
	}
	encoded = strings.TrimSpace(encoded)
	if encoded == "" {
		return out, ErrInvalidOffer
	}

	var raw []byte
	var err error
	for _, enc := range []*base64.Encoding{
		base64.RawURLEncoding,
		base64.URLEncoding,
		base64.RawStdEncoding,
		base64.StdEncoding,
	} {
		if raw, err = enc.DecodeString(encoded); err == nil {
			break
		}
	}
	if err != nil || len(raw) == 0 {
		return out, ErrInvalidOffer
	}
	if err := json.Unmarshal(raw, &out); err != nil {
		return out, ErrInvalidOffer
	}
	if out.ServerID == "" || out.HostPubKey == "" {
		return out, ErrInvalidOffer
	}
	return out, nil
}
