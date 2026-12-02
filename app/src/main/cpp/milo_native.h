#ifndef MILO_NATIVE_H
#define MILO_NATIVE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Fast SIMD-accelerated UTF-8 token & CJK/whitespace estimator.
// Scans UTF-8 continuation bytes, ASCII bytes, CJK 3-byte sequences, and whitespace.
uint32_t milo_estimate_tokens_utf8(const uint8_t *utf8, size_t len);

// FNV-1a 64-bit hash (matches Go crypto.FNV1a64).
uint64_t milo_fnv1a64(const uint8_t *data, size_t len);

// Compute SHA-256 digest into out32 (32 bytes).
void milo_sha256(const uint8_t *data, size_t len, uint8_t *out32);

// Compute HMAC-SHA256 into out32 (32 bytes).
void milo_hmac_sha256(const uint8_t *key, size_t key_len, const uint8_t *msg, size_t msg_len, uint8_t *out32);

// Derive 32-byte shared AEAD key from raw X25519 shared secret + serverId salt ("milo-e2ee-v1").
void milo_hkdf_sha256(const uint8_t *ikm, size_t ikm_len, const uint8_t *salt, size_t salt_len, const uint8_t *info, size_t info_len, uint8_t *out32);

// RFC 7748 X25519 public key derivation (out_pub32 = X25519(priv32, basepoint 9)).
void milo_x25519_public_key(const uint8_t *priv32, uint8_t *out_pub32);

// RFC 7748 X25519 shared secret derivation; returns false on null inputs or all-zero low-order result.
bool milo_x25519_shared_secret(const uint8_t *priv32, const uint8_t *peer_pub32, uint8_t *out_shared32);

// RFC 8439 ChaCha20-Poly1305 AEAD seal.
// Output packet layout: nonce(12) || ciphertext(pt_len) || tag(16).
// `out` capacity must be at least `pt_len + 28`. Returns written byte count, or 0 on error.
size_t milo_chacha20_poly1305_seal(
    const uint8_t *key32,
    const uint8_t *nonce12,
    const uint8_t *aad, size_t aad_len,
    const uint8_t *pt, size_t pt_len,
    uint8_t *out
);

// RFC 8439 ChaCha20-Poly1305 AEAD open (constant-time tag verify).
// Input packet layout: nonce(12) || ciphertext(pkt_len - 28) || tag(16).
// `out_pt` capacity must be at least `pkt_len - 28`. Returns plaintext length on success, or -1 on auth/format error.
int64_t milo_chacha20_poly1305_open(
    const uint8_t *key32,
    const uint8_t *aad, size_t aad_len,
    const uint8_t *pkt, size_t pkt_len,
    uint8_t *out_pt
);

// Fast unified diff statistics extractor (zero allocations).
void milo_parse_diff_stats(const uint8_t *diff, size_t len, uint32_t *out_files, uint32_t *out_add, uint32_t *out_del);

// Hardware NEON capability probe (1 when ARM64 NEON path compiled active, 0 scalar).
int32_t milo_neon_enabled(void);

// Paseo Noise_NK-inspired directional session derivation + 6-digit safety fingerprint.
// Transcript hash = SHA256("milo-nk-v2|" || server_id || "|" || client_pub32 || host_pub32).
// Derives c2s (dir=1) and s2c (dir=2) 32-byte ChaCha20-Poly1305 keys and 6-digit safety code [0..999999].
void milo_derive_directional_session(
    const uint8_t *raw_shared32,
    const uint8_t *client_pub32,
    const uint8_t *host_pub32,
    const uint8_t *server_id, size_t server_id_len,
    uint8_t *out_c2s_key32,
    uint8_t *out_s2c_key32,
    uint32_t *out_safety_code
);

// Counter-nonced ChaCha20-Poly1305 AEAD seal (Noise_NK record layer).
// Packet layout: seq_le(8) || ciphertext(pt_len) || tag(16).
// Nonce12 = direction(1) || 0x00(3) || seq_le(8); AAD9 = direction(1) || seq_le(8).
// `seq` must be >= 1. `out` capacity must be at least `pt_len + 24`. Returns written bytes, or 0 on error.
size_t milo_session_seal_counter(
    const uint8_t *key32,
    uint8_t direction,
    uint64_t seq,
    const uint8_t *pt, size_t pt_len,
    uint8_t *out
);

// Counter-nonced ChaCha20-Poly1305 AEAD open with 64-packet anti-replay sliding window.
// Advances io_max_seq and io_window_bitmap ONLY after Poly1305 tag verification succeeds.
// Returns plaintext length on success, or -1 on auth/replay/format error.
int64_t milo_session_open_counter(
    const uint8_t *key32,
    uint8_t direction,
    uint64_t *io_max_seq,
    uint64_t *io_window_bitmap,
    const uint8_t *pkt, size_t pkt_len,
    uint8_t *out_pt
);

// ISO/IEC 18004 Byte-mode ECC Level-L QR Code encoder (Versions 1..20, max 858 bytes).
// Writes 0/1 module grid row-major into `out_modules` (`size * size` bytes, max 97*97 = 9409).
// Returns grid side length `size` (21..97) on success, or -1 if invalid/too large/buffer too small.
int32_t milo_qr_encode(
    const uint8_t *data, size_t len,
    uint8_t *out_modules, size_t out_cap
);

#ifdef __cplusplus
}
#endif

#endif // MILO_NATIVE_H
