#include "milo_native.h"

#include <algorithm>
#include <array>
#include <cstdlib>
#include <cstring>
#include <vector>

#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>
#define MILO_HAS_NEON 1
#else
#define MILO_HAS_NEON 0
#endif

namespace {

inline void secure_zero(void *ptr, size_t len) noexcept {
    if (!ptr || len == 0) return;
    volatile uint8_t *p = static_cast<volatile uint8_t *>(ptr);
    while (len--) {
        *p++ = 0;
    }
#if defined(__GNUC__) || defined(__clang__)
    __asm__ __volatile__("" : : "r"(ptr) : "memory");
#endif
}

constexpr uint32_t rotl32(uint32_t v, int n) noexcept {
    return (v << n) | (v >> (32 - n));
}

constexpr uint32_t rotr32(uint32_t v, int n) noexcept {
    return (v >> n) | (v << (32 - n));
}

inline uint32_t load_le32(const uint8_t *p) noexcept {
    return uint32_t(p[0]) | (uint32_t(p[1]) << 8) | (uint32_t(p[2]) << 16) | (uint32_t(p[3]) << 24);
}

inline void store_le32(uint8_t *p, uint32_t v) noexcept {
    p[0] = static_cast<uint8_t>(v & 0xffU);
    p[1] = static_cast<uint8_t>((v >> 8) & 0xffU);
    p[2] = static_cast<uint8_t>((v >> 16) & 0xffU);
    p[3] = static_cast<uint8_t>((v >> 24) & 0xffU);
}

inline uint32_t load_be32(const uint8_t *p) noexcept {
    return (uint32_t(p[0]) << 24) | (uint32_t(p[1]) << 16) | (uint32_t(p[2]) << 8) | uint32_t(p[3]);
}

inline void store_be32(uint8_t *p, uint32_t v) noexcept {
    p[0] = static_cast<uint8_t>((v >> 24) & 0xffU);
    p[1] = static_cast<uint8_t>((v >> 16) & 0xffU);
    p[2] = static_cast<uint8_t>((v >> 8) & 0xffU);
    p[3] = static_cast<uint8_t>(v & 0xffU);
}

inline void store_le64(uint8_t *p, uint64_t v) noexcept {
    store_le32(p, static_cast<uint32_t>(v & 0xffffffffULL));
    store_le32(p + 4, static_cast<uint32_t>((v >> 32) & 0xffffffffULL));
}

inline uint64_t load_le64(const uint8_t *p) noexcept {
    return static_cast<uint64_t>(load_le32(p)) | (static_cast<uint64_t>(load_le32(p + 4)) << 32);
}

inline uint8_t ct_memcmp16(const uint8_t *a, const uint8_t *b) noexcept {
    uint32_t diff = 0;
    for (int i = 0; i < 16; ++i) {
        diff |= static_cast<uint32_t>(a[i] ^ b[i]);
    }
    return diff == 0 ? 1 : 0;
}

inline void quarter_round(uint32_t s[16], int a, int b, int c, int d) noexcept {
    s[a] += s[b];
    s[d] = rotl32(s[d] ^ s[a], 16);
    s[c] += s[d];
    s[b] = rotl32(s[b] ^ s[c], 12);
    s[a] += s[b];
    s[d] = rotl32(s[d] ^ s[a], 8);
    s[c] += s[d];
    s[b] = rotl32(s[b] ^ s[c], 7);
}

void chacha20_block(const uint8_t key32[32], uint32_t counter, const uint8_t nonce12[12], uint8_t out64[64]) noexcept {
    uint32_t state[16];
    state[0] = 0x61707865U;
    state[1] = 0x3320646eU;
    state[2] = 0x79622d32U;
    state[3] = 0x6b206574U;
    for (int i = 0; i < 8; ++i) {
        state[4 + i] = load_le32(key32 + i * 4);
    }
    state[12] = counter;
    state[13] = load_le32(nonce12 + 0);
    state[14] = load_le32(nonce12 + 4);
    state[15] = load_le32(nonce12 + 8);

    uint32_t working[16];
    std::memcpy(working, state, sizeof(state));
    for (int i = 0; i < 10; ++i) {
        quarter_round(working, 0, 4, 8, 12);
        quarter_round(working, 1, 5, 9, 13);
        quarter_round(working, 2, 6, 10, 14);
        quarter_round(working, 3, 7, 11, 15);
        quarter_round(working, 0, 5, 10, 15);
        quarter_round(working, 1, 6, 11, 12);
        quarter_round(working, 2, 7, 8, 13);
        quarter_round(working, 3, 4, 9, 14);
    }
    for (int i = 0; i < 16; ++i) {
        store_le32(out64 + i * 4, working[i] + state[i]);
    }
}

void chacha20_xor(uint8_t *dst, const uint8_t *src, size_t len, const uint8_t key32[32], const uint8_t nonce12[12], uint32_t initial_counter) noexcept {
    uint8_t block[64];
    uint32_t counter = initial_counter;
    size_t off = 0;
    while (off < len) {
        chacha20_block(key32, counter++, nonce12, block);
        const size_t n = std::min<size_t>(64, len - off);
        size_t i = 0;
#if MILO_HAS_NEON
        for (; i + 16 <= n; i += 16) {
            uint8x16_t sv = vld1q_u8(src + off + i);
            uint8x16_t kv = vld1q_u8(block + i);
            vst1q_u8(dst + off + i, veorq_u8(sv, kv));
        }
#endif
        for (; i < n; ++i) {
            dst[off + i] = src[off + i] ^ block[i];
        }
        off += n;
    }
    std::memset(block, 0, sizeof(block));
}

void poly1305_tag(const uint8_t otk[32], const uint8_t *aad, size_t aad_len, const uint8_t *ct, size_t ct_len, uint8_t tag16[16]) noexcept {
    const uint32_t r0 = load_le32(otk + 0) & 0x0fffffffU;
    const uint32_t r1 = load_le32(otk + 4) & 0x0ffffffcU;
    const uint32_t r2 = load_le32(otk + 8) & 0x0ffffffcU;
    const uint32_t r3 = load_le32(otk + 12) & 0x0ffffffcU;

    const uint32_t t0 = r0 & 0x03ffffffU;
    const uint32_t t1 = static_cast<uint32_t>(((uint64_t(r0) >> 26) | (uint64_t(r1) << 6)) & 0x03ffffffULL);
    const uint32_t t2 = static_cast<uint32_t>(((uint64_t(r1) >> 20) | (uint64_t(r2) << 12)) & 0x03ffffffULL);
    const uint32_t t3 = static_cast<uint32_t>(((uint64_t(r2) >> 14) | (uint64_t(r3) << 18)) & 0x03ffffffULL);
    const uint32_t t4 = (r3 >> 8) & 0x000fffffU;

    const uint32_t s1 = t1 * 5U;
    const uint32_t s2 = t2 * 5U;
    const uint32_t s3 = t3 * 5U;
    const uint32_t s4 = t4 * 5U;

    uint32_t h0 = 0, h1 = 0, h2 = 0, h3 = 0, h4 = 0;

    auto consume = [&](const uint8_t blk[16]) {
        const uint32_t m0 = load_le32(blk + 0);
        const uint32_t m1 = load_le32(blk + 4);
        const uint32_t m2 = load_le32(blk + 8);
        const uint32_t m3 = load_le32(blk + 12);

        h0 += m0 & 0x03ffffffU;
        h1 += static_cast<uint32_t>(((uint64_t(m0) >> 26) | (uint64_t(m1) << 6)) & 0x03ffffffULL);
        h2 += static_cast<uint32_t>(((uint64_t(m1) >> 20) | (uint64_t(m2) << 12)) & 0x03ffffffULL);
        h3 += static_cast<uint32_t>(((uint64_t(m2) >> 14) | (uint64_t(m3) << 18)) & 0x03ffffffULL);
        h4 += (m3 >> 8) | (1U << 24);

        uint64_t d0 = uint64_t(h0) * t0 + uint64_t(h1) * s4 + uint64_t(h2) * s3 + uint64_t(h3) * s2 + uint64_t(h4) * s1;
        uint64_t d1 = uint64_t(h0) * t1 + uint64_t(h1) * t0 + uint64_t(h2) * s4 + uint64_t(h3) * s3 + uint64_t(h4) * s2;
        uint64_t d2 = uint64_t(h0) * t2 + uint64_t(h1) * t1 + uint64_t(h2) * t0 + uint64_t(h3) * s4 + uint64_t(h4) * s3;
        uint64_t d3 = uint64_t(h0) * t3 + uint64_t(h1) * t2 + uint64_t(h2) * t1 + uint64_t(h3) * t0 + uint64_t(h4) * s4;
        uint64_t d4 = uint64_t(h0) * t4 + uint64_t(h1) * t3 + uint64_t(h2) * t2 + uint64_t(h3) * t1 + uint64_t(h4) * t0;

        uint64_t c = d0 >> 26;
        h0 = static_cast<uint32_t>(d0) & 0x03ffffffU;
        d1 += c;
        c = d1 >> 26;
        h1 = static_cast<uint32_t>(d1) & 0x03ffffffU;
        d2 += c;
        c = d2 >> 26;
        h2 = static_cast<uint32_t>(d2) & 0x03ffffffU;
        d3 += c;
        c = d3 >> 26;
        h3 = static_cast<uint32_t>(d3) & 0x03ffffffU;
        d4 += c;
        c = d4 >> 26;
        h4 = static_cast<uint32_t>(d4) & 0x03ffffffU;
        h0 += static_cast<uint32_t>(c) * 5U;
        c = h0 >> 26;
        h0 &= 0x03ffffffU;
        h1 += static_cast<uint32_t>(c);
    };

    auto process_padded = [&](const uint8_t *data, size_t n) {
        for (size_t off = 0; off < n; off += 16) {
            if (off + 16 <= n) {
                consume(data + off);
            } else {
                uint8_t padded[16] = {0};
                std::memcpy(padded, data + off, n - off);
                consume(padded);
            }
        }
    };

    if (aad_len > 0) process_padded(aad, aad_len);
    if (ct_len > 0) process_padded(ct, ct_len);

    uint8_t lens[16];
    store_le64(lens, static_cast<uint64_t>(aad_len));
    store_le64(lens + 8, static_cast<uint64_t>(ct_len));
    consume(lens);

    uint32_t c = h1 >> 26; h1 &= 0x03ffffffU; h2 += c;
    c = h2 >> 26; h2 &= 0x03ffffffU; h3 += c;
    c = h3 >> 26; h3 &= 0x03ffffffU; h4 += c;
    c = h4 >> 26; h4 &= 0x03ffffffU; h0 += c * 5U;
    c = h0 >> 26; h0 &= 0x03ffffffU; h1 += c;

    uint32_t g0 = h0 + 5U;
    c = g0 >> 26; g0 &= 0x03ffffffU;
    uint32_t g1 = h1 + c;
    c = g1 >> 26; g1 &= 0x03ffffffU;
    uint32_t g2 = h2 + c;
    c = g2 >> 26; g2 &= 0x03ffffffU;
    uint32_t g3 = h3 + c;
    c = g3 >> 26; g3 &= 0x03ffffffU;
    uint32_t g4 = h4 + c - (1U << 26);

    uint32_t mask = (g4 >> 31) - 1U;
    g0 &= mask; g1 &= mask; g2 &= mask; g3 &= mask; g4 &= mask;
    mask = ~mask;
    h0 = (h0 & mask) | g0;
    h1 = (h1 & mask) | g1;
    h2 = (h2 & mask) | g2;
    h3 = (h3 & mask) | g3;
    h4 = (h4 & mask) | g4;

    const uint64_t f0 = uint64_t(h0 | (h1 << 26)) + uint64_t(load_le32(otk + 16));
    const uint64_t f1 = uint64_t((h1 >> 6) | (h2 << 20)) + uint64_t(load_le32(otk + 20)) + (f0 >> 32);
    const uint64_t f2 = uint64_t((h2 >> 12) | (h3 << 14)) + uint64_t(load_le32(otk + 24)) + (f1 >> 32);
    const uint64_t f3 = uint64_t((h3 >> 18) | (h4 << 8)) + uint64_t(load_le32(otk + 28)) + (f2 >> 32);

    store_le32(tag16 + 0, static_cast<uint32_t>(f0));
    store_le32(tag16 + 4, static_cast<uint32_t>(f1));
    store_le32(tag16 + 8, static_cast<uint32_t>(f2));
    store_le32(tag16 + 12, static_cast<uint32_t>(f3));
}

constexpr uint32_t K_SHA256[64] = {
    0x428a2f98U, 0x71374491U, 0xb5c0fbcfU, 0xe9b5dba5U, 0x3956c25bU, 0x59f111f1U, 0x923f82a4U, 0xab1c5ed5U,
    0xd807aa98U, 0x12835b01U, 0x243185beU, 0x550c7dc3U, 0x72be5d74U, 0x80deb1feU, 0x9bdc06a7U, 0xc19bf174U,
    0xe49b69c1U, 0xefbe4786U, 0x0fc19dc6U, 0x240ca1ccU, 0x2de92c6fU, 0x4a7484aaU, 0x5cb0a9dcU, 0x76f988daU,
    0x983e5152U, 0xa831c66dU, 0xb00327c8U, 0xbf597fc7U, 0xc6e00bf3U, 0xd5a79147U, 0x06ca6351U, 0x14292967U,
    0x27b70a85U, 0x2e1b2138U, 0x4d2c6dfcU, 0x53380d13U, 0x650a7354U, 0x766a0abbU, 0x81c2c92eU, 0x92722c85U,
    0xa2bfe8a1U, 0xa81a664bU, 0xc24b8b70U, 0xc76c51a3U, 0xd192e819U, 0xd6990624U, 0xf40e3585U, 0x106aa070U,
    0x19a4c116U, 0x1e376c08U, 0x2748774cU, 0x34b0bcb5U, 0x391c0cb3U, 0x4ed8aa4aU, 0x5b9cca4fU, 0x682e6ff3U,
    0x748f82eeU, 0x78a5636fU, 0x84c87814U, 0x8cc70208U, 0x90befffaU, 0xa4506cebU, 0xbef9a3f7U, 0xc67178f2U
};

struct Sha256Ctx {
    uint32_t state[8] = {
        0x6a09e667U, 0xbb67ae85U, 0x3c6ef372U, 0xa54ff53aU,
        0x510e527fU, 0x9b05688cU, 0x1f83d9abU, 0x5be0cd19U
    };
    uint8_t buf[64] = {0};
    uint64_t total = 0;

    void transform(const uint8_t block[64]) noexcept {
        uint32_t w[64];
        for (int i = 0; i < 16; ++i) {
            w[i] = load_be32(block + i * 4);
        }
        for (int i = 16; i < 64; ++i) {
            const uint32_t s0 = rotr32(w[i - 15], 7) ^ rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
            const uint32_t s1 = rotr32(w[i - 2], 17) ^ rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        uint32_t a = state[0], b = state[1], c = state[2], d = state[3];
        uint32_t e = state[4], f = state[5], g = state[6], h = state[7];
        for (int i = 0; i < 64; ++i) {
            const uint32_t S1 = rotr32(e, 6) ^ rotr32(e, 11) ^ rotr32(e, 25);
            const uint32_t ch = (e & f) ^ ((~e) & g);
            const uint32_t temp1 = h + S1 + ch + K_SHA256[i] + w[i];
            const uint32_t S0 = rotr32(a, 2) ^ rotr32(a, 13) ^ rotr32(a, 22);
            const uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
            const uint32_t temp2 = S0 + maj;
            h = g; g = f; f = e; e = d + temp1;
            d = c; c = b; b = a; a = temp1 + temp2;
        }
        state[0] += a; state[1] += b; state[2] += c; state[3] += d;
        state[4] += e; state[5] += f; state[6] += g; state[7] += h;
    }

    void update(const uint8_t *data, size_t len) noexcept {
        if (len == 0 || data == nullptr) return;
        size_t fill = static_cast<size_t>(total & 63ULL);
        total += len;
        size_t off = 0;
        if (fill > 0) {
            const size_t need = 64 - fill;
            if (len < need) {
                std::memcpy(buf + fill, data, len);
                return;
            }
            std::memcpy(buf + fill, data, need);
            transform(buf);
            off = need;
        }
        while (off + 64 <= len) {
            transform(data + off);
            off += 64;
        }
        if (off < len) {
            std::memcpy(buf, data + off, len - off);
        }
    }

    void final(uint8_t out32[32]) noexcept {
        const uint64_t bitlen = total * 8ULL;
        const uint8_t pad_one = 0x80U;
        const uint8_t zero = 0x00U;
        update(&pad_one, 1);
        while ((total & 63ULL) != 56ULL) {
            update(&zero, 1);
        }
        uint8_t len_be[8];
        store_be32(len_be, static_cast<uint32_t>(bitlen >> 32));
        store_be32(len_be + 4, static_cast<uint32_t>(bitlen & 0xffffffffULL));
        update(len_be, 8);
        for (int i = 0; i < 8; ++i) {
            store_be32(out32 + i * 4, state[i]);
        }
    }
};

// RFC 7748 Curve25519 field arithmetic in 16 signed 16-bit limbs mod 2^255 - 19
using Fe25519 = int64_t[16];

inline void fe_set(Fe25519 out, int64_t v) noexcept {
    out[0] = v;
    for (int i = 1; i < 16; ++i) out[i] = 0;
}

inline void fe_copy(Fe25519 out, const Fe25519 in) noexcept {
    for (int i = 0; i < 16; ++i) out[i] = in[i];
}

inline void fe_carry(Fe25519 o) noexcept {
    for (int i = 0; i < 16; ++i) {
        o[i] += (1LL << 16);
        const int64_t c = o[i] >> 16;
        if (i < 15) {
            o[i + 1] += c - 1;
        } else {
            o[0] += (c - 1) * 38LL;
        }
        o[i] -= c << 16;
    }
}

inline void fe_sel(Fe25519 p, Fe25519 q, int64_t b) noexcept {
    const int64_t c = ~(b - 1);
    for (int i = 0; i < 16; ++i) {
        const int64_t t = c & (p[i] ^ q[i]);
        p[i] ^= t;
        q[i] ^= t;
    }
}

inline void fe_add(Fe25519 o, const Fe25519 a, const Fe25519 b) noexcept {
    for (int i = 0; i < 16; ++i) o[i] = a[i] + b[i];
}

inline void fe_sub(Fe25519 o, const Fe25519 a, const Fe25519 b) noexcept {
    for (int i = 0; i < 16; ++i) o[i] = a[i] - b[i];
}

void fe_mul(Fe25519 o, const Fe25519 a, const Fe25519 b) noexcept {
    int64_t t[31] = {};
    for (int i = 0; i < 16; ++i) {
        const int64_t ai = a[i];
        for (int j = 0; j < 16; ++j) {
            t[i + j] += ai * b[j];
        }
    }
    for (int i = 0; i < 15; ++i) {
        t[i] += 38LL * t[i + 16];
    }
    for (int i = 0; i < 16; ++i) {
        o[i] = t[i];
    }
    fe_carry(o);
    fe_carry(o);
}

inline void fe_sq(Fe25519 o, const Fe25519 a) noexcept {
    fe_mul(o, a, a);
}

void fe_inv(Fe25519 o, const Fe25519 a) noexcept {
    Fe25519 c;
    fe_copy(c, a);
    for (int i = 253; i >= 0; --i) {
        fe_sq(c, c);
        if (i != 2 && i != 4) {
            fe_mul(c, c, a);
        }
    }
    fe_copy(o, c);
}

inline void fe_unpack(Fe25519 o, const uint8_t n[32], bool mask_msb) noexcept {
    for (int i = 0; i < 16; ++i) {
        o[i] = static_cast<int64_t>(n[2 * i]) + (static_cast<int64_t>(n[2 * i + 1]) << 8);
    }
    if (mask_msb) {
        o[15] &= 0x7fffLL;
    }
}

void fe_pack(uint8_t o[32], const Fe25519 n) noexcept {
    Fe25519 t, m;
    fe_copy(t, n);
    fe_carry(t);
    fe_carry(t);
    fe_carry(t);
    for (int pass = 0; pass < 2; ++pass) {
        m[0] = t[0] - 0xffedLL;
        for (int i = 1; i < 15; ++i) {
            m[i] = t[i] - 0xffffLL - ((m[i - 1] >> 16) & 1LL);
            m[i - 1] &= 0xffffLL;
        }
        m[15] = t[15] - 0x7fffLL - ((m[14] >> 16) & 1LL);
        const int64_t b = (m[15] >> 16) & 1LL;
        m[14] &= 0xffffLL;
        fe_sel(t, m, 1LL - b);
    }
    for (int i = 0; i < 16; ++i) {
        o[2 * i] = static_cast<uint8_t>(t[i] & 0xffLL);
        o[2 * i + 1] = static_cast<uint8_t>((t[i] >> 8) & 0xffLL);
    }
}

void scalarmult_curve25519(uint8_t q[32], const uint8_t n[32], const uint8_t p[32]) noexcept {
    uint8_t z[32];
    std::memcpy(z, n, 32);
    z[0] &= 248U;
    z[31] &= 127U;
    z[31] |= 64U;

    Fe25519 x1, x2, z2, x3, z3;
    fe_unpack(x1, p, true);
    fe_set(x2, 1);
    fe_set(z2, 0);
    fe_copy(x3, x1);
    fe_set(z3, 1);

    Fe25519 a24 = {0xDB41, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    Fe25519 a, b, aa, bb, e, c, d, da, cb, t0, t1;

    int64_t swap = 0;
    for (int pos = 254; pos >= 0; --pos) {
        const int64_t kt = (z[pos >> 3] >> (pos & 7)) & 1;
        swap ^= kt;
        fe_sel(x2, x3, swap);
        fe_sel(z2, z3, swap);
        swap = kt;

        fe_add(a, x2, z2);
        fe_sq(aa, a);
        fe_sub(b, x2, z2);
        fe_sq(bb, b);
        fe_sub(e, aa, bb);
        fe_add(c, x3, z3);
        fe_sub(d, x3, z3);
        fe_mul(da, d, a);
        fe_mul(cb, c, b);

        fe_add(t0, da, cb);
        fe_sq(x3, t0);
        fe_sub(t0, da, cb);
        fe_sq(t1, t0);
        fe_mul(z3, x1, t1);

        fe_mul(x2, aa, bb);
        fe_mul(t0, a24, e);
        fe_add(t0, aa, t0);
        fe_mul(z2, e, t0);
    }
    fe_sel(x2, x3, swap);
    fe_sel(z2, z3, swap);

    fe_inv(t0, z2);
    fe_mul(t1, x2, t0);
    fe_pack(q, t1);

    secure_zero(z, sizeof(z));
}

} // namespace

extern "C" {

int32_t milo_neon_enabled(void) {
    return MILO_HAS_NEON;
}

uint32_t milo_estimate_tokens_utf8(const uint8_t *utf8, size_t len) {
    if (!utf8 || len == 0) return 0;

    uint64_t ascii_count = 0;
    uint64_t lead_multibyte = 0;
    size_t i = 0;

#if MILO_HAS_NEON
    const uint8x16_t v_0x80 = vdupq_n_u8(0x80U);
    const uint8x16_t v_0xc0 = vdupq_n_u8(0xc0U);
    for (; i + 16 <= len; i += 16) {
        const uint8x16_t v = vld1q_u8(utf8 + i);
        // ASCII if < 0x80
        const uint8x16_t is_ascii = vcltq_u8(v, v_0x80);
        // UTF-8 leading multibyte if >= 0xC0
        const uint8x16_t is_lead = vcgeq_u8(v, v_0xc0);
        // Negate 0xff -> 1 via vshrq_n_u8(..., 7) and horizontally sum
        ascii_count += vaddlvq_u8(vshrq_n_u8(is_ascii, 7));
        lead_multibyte += vaddlvq_u8(vshrq_n_u8(is_lead, 7));
    }
#endif
    for (; i < len; ++i) {
        const uint8_t b = utf8[i];
        if (b < 0x80U) {
            ++ascii_count;
        } else if (b >= 0xc0U) {
            ++lead_multibyte;
        }
    }

    // Standard high-precision mixed English + CJK heuristic:
    // ~4 ASCII bytes per token, ~1.45 CJK/Unicode codepoints per token
    const uint64_t est = (ascii_count + 3ULL) / 4ULL + (lead_multibyte * 145ULL + 99ULL) / 100ULL;
    return static_cast<uint32_t>(std::max<uint64_t>(1ULL, est));
}

uint64_t milo_fnv1a64(const uint8_t *data, size_t len) {
    uint64_t h = 14695981039346656037ULL;
    if (!data) return h;
    for (size_t i = 0; i < len; ++i) {
        h ^= static_cast<uint64_t>(data[i]);
        h *= 1099511628211ULL;
    }
    return h;
}

void milo_sha256(const uint8_t *data, size_t len, uint8_t *out32) {
    if (!out32) return;
    Sha256Ctx ctx;
    if (data && len > 0) {
        ctx.update(data, len);
    }
    ctx.final(out32);
}

void milo_hmac_sha256(const uint8_t *key, size_t key_len, const uint8_t *msg, size_t msg_len, uint8_t *out32) {
    if (!out32) return;
    uint8_t k_pad[64] = {0};
    if (key && key_len > 64) {
        milo_sha256(key, key_len, k_pad);
    } else if (key && key_len > 0) {
        std::memcpy(k_pad, key, key_len);
    }

    uint8_t i_key_pad[64];
    uint8_t o_key_pad[64];
    for (int i = 0; i < 64; ++i) {
        i_key_pad[i] = k_pad[i] ^ 0x36U;
        o_key_pad[i] = k_pad[i] ^ 0x5cU;
    }

    uint8_t inner_hash[32];
    Sha256Ctx inner;
    inner.update(i_key_pad, 64);
    if (msg && msg_len > 0) {
        inner.update(msg, msg_len);
    }
    inner.final(inner_hash);

    Sha256Ctx outer;
    outer.update(o_key_pad, 64);
    outer.update(inner_hash, 32);
    outer.final(out32);

    secure_zero(k_pad, sizeof(k_pad));
    secure_zero(i_key_pad, sizeof(i_key_pad));
    secure_zero(o_key_pad, sizeof(o_key_pad));
    secure_zero(inner_hash, sizeof(inner_hash));
}

void milo_hkdf_sha256(const uint8_t *ikm, size_t ikm_len, const uint8_t *salt, size_t salt_len, const uint8_t *info, size_t info_len, uint8_t *out32) {
    if (!out32) return;
    const size_t safe_info_len = (info && info_len > 0) ? info_len : 0;
    if (safe_info_len >= SIZE_MAX) {
        secure_zero(out32, 32);
        return;
    }
    uint8_t zero_salt[32] = {0};
    const uint8_t *use_salt = (salt && salt_len > 0) ? salt : zero_salt;
    const size_t use_salt_len = (salt && salt_len > 0) ? salt_len : 32;

    uint8_t prk[32];
    milo_hmac_sha256(use_salt, use_salt_len, ikm, ikm_len, prk);

    const size_t t_len = safe_info_len + 1;
    if (t_len <= 256) {
        uint8_t t_buf[256];
        if (safe_info_len > 0) {
            std::memcpy(t_buf, info, safe_info_len);
        }
        t_buf[safe_info_len] = 0x01U;
        milo_hmac_sha256(prk, 32, t_buf, t_len, out32);
        secure_zero(t_buf, t_len);
    } else {
        try {
            std::vector<uint8_t> t_buf(t_len);
            if (safe_info_len > 0) {
                std::memcpy(t_buf.data(), info, safe_info_len);
            }
            t_buf[safe_info_len] = 0x01U;
            milo_hmac_sha256(prk, 32, t_buf.data(), t_len, out32);
            secure_zero(t_buf.data(), t_buf.size());
        } catch (...) {
            secure_zero(out32, 32);
        }
    }
    secure_zero(prk, sizeof(prk));
}

size_t milo_chacha20_poly1305_seal(
    const uint8_t *key32,
    const uint8_t *nonce12,
    const uint8_t *aad, size_t aad_len,
    const uint8_t *pt, size_t pt_len,
    uint8_t *out
) {
    if (!key32 || !nonce12 || !out) return 0;
    if ((aad_len > 0 && !aad) || (pt_len > 0 && !pt)) return 0;
    if (pt_len > SIZE_MAX - 28U) return 0;
    uint8_t otk[64];
    chacha20_block(key32, 0, nonce12, otk);

    std::memcpy(out, nonce12, 12);
    uint8_t *ct = out + 12;
    if (pt && pt_len > 0) {
        chacha20_xor(ct, pt, pt_len, key32, nonce12, 1);
    }
    poly1305_tag(otk, aad, aad_len, ct, pt_len, out + 12 + pt_len);
    secure_zero(otk, sizeof(otk));
    return 12 + pt_len + 16;
}

int64_t milo_chacha20_poly1305_open(
    const uint8_t *key32,
    const uint8_t *aad, size_t aad_len,
    const uint8_t *pkt, size_t pkt_len,
    uint8_t *out_pt
) {
    if (!key32 || !pkt || pkt_len < 28) return -1;
    if (aad_len > 0 && !aad) return -1;
    const uint8_t *nonce = pkt;
    const size_t ct_len = pkt_len - 28;
    if (ct_len > 0 && !out_pt) return -1;
    const uint8_t *ct = pkt + 12;
    const uint8_t *recv_tag = pkt + 12 + ct_len;

    uint8_t otk[64];
    chacha20_block(key32, 0, nonce, otk);

    uint8_t expected_tag[16];
    poly1305_tag(otk, aad, aad_len, ct, ct_len, expected_tag);
    secure_zero(otk, sizeof(otk));

    const uint8_t tag_ok = ct_memcmp16(expected_tag, recv_tag);
    secure_zero(expected_tag, sizeof(expected_tag));
    if (!tag_ok) {
        return -1;
    }
    if (ct_len > 0 && out_pt) {
        chacha20_xor(out_pt, ct, ct_len, key32, nonce, 1);
    }
    return static_cast<int64_t>(ct_len);
}

void milo_x25519_public_key(const uint8_t *priv32, uint8_t *out_pub32) {
    if (!priv32 || !out_pub32) return;
    static constexpr uint8_t basepoint[32] = {9};
    scalarmult_curve25519(out_pub32, priv32, basepoint);
}

bool milo_x25519_shared_secret(const uint8_t *priv32, const uint8_t *peer_pub32, uint8_t *out_shared32) {
    if (!priv32 || !peer_pub32 || !out_shared32) return false;
    uint8_t secret[32];
    scalarmult_curve25519(secret, priv32, peer_pub32);
    uint8_t acc = 0;
    for (int i = 0; i < 32; ++i) {
        acc |= secret[i];
    }
    if (acc == 0) {
        secure_zero(out_shared32, 32);
        secure_zero(secret, sizeof(secret));
        return false;
    }
    std::memcpy(out_shared32, secret, 32);
    secure_zero(secret, sizeof(secret));
    return true;
}

void milo_parse_diff_stats(const uint8_t *diff, size_t len, uint32_t *out_files, uint32_t *out_add, uint32_t *out_del) {
    uint32_t files = 0, add = 0, del = 0;
    if (diff && len > 0) {
        bool in_hunk = false;
        size_t start = 0;
#if MILO_HAS_NEON
        const uint8x16_t v_nl = vdupq_n_u8(static_cast<uint8_t>('\n'));
#endif
        while (start < len) {
            size_t end = start;
#if MILO_HAS_NEON
            while (end + 16 <= len) {
                const uint8x16_t chunk = vld1q_u8(diff + end);
                const uint8x16_t eq = vceqq_u8(chunk, v_nl);
                if (vmaxvq_u8(eq) != 0) {
                    break;
                }
                end += 16;
            }
#endif
            while (end < len && diff[end] != '\n') ++end;
            const size_t l = end - start;
            const uint8_t *p = diff + start;
            if (l >= 11 && std::memcmp(p, "diff --git ", 11) == 0) {
                ++files;
                in_hunk = false;
            } else if (l >= 3 && std::memcmp(p, "@@ ", 3) == 0) {
                in_hunk = true;
            } else if (in_hunk && l >= 1) {
                if (p[0] == '+' && (l < 3 || std::memcmp(p, "+++", 3) != 0)) {
                    ++add;
                } else if (p[0] == '-' && (l < 3 || std::memcmp(p, "---", 3) != 0)) {
                    ++del;
                }
            }
            start = end + 1;
        }
    }
    if (out_files) *out_files = files;
    if (out_add) *out_add = add;
    if (out_del) *out_del = del;
}

void milo_derive_directional_session(
    const uint8_t *raw_shared32,
    const uint8_t *client_pub32,
    const uint8_t *host_pub32,
    const uint8_t *server_id, size_t server_id_len,
    uint8_t *out_c2s_key32,
    uint8_t *out_s2c_key32,
    uint32_t *out_safety_code
) {
    if (!raw_shared32 || !client_pub32 || !host_pub32) return;

    static constexpr uint8_t kPrefix[11] = {'m','i','l','o','-','n','k','-','v','2','|'};
    static constexpr uint8_t kSep = '|';
    uint8_t th[32];
    Sha256Ctx sha;
    sha.update(kPrefix, sizeof(kPrefix));
    if (server_id && server_id_len > 0) {
        sha.update(server_id, server_id_len);
    }
    sha.update(&kSep, 1);
    sha.update(client_pub32, 32);
    sha.update(host_pub32, 32);
    sha.final(th);

    uint8_t prk[32];
    milo_hmac_sha256(th, 32, raw_shared32, 32, prk);

    if (out_c2s_key32) {
        static constexpr uint8_t kC2S[4] = {'c', '2', 's', 0x01};
        milo_hmac_sha256(prk, 32, kC2S, sizeof(kC2S), out_c2s_key32);
    }
    if (out_s2c_key32) {
        static constexpr uint8_t kS2C[4] = {'s', '2', 'c', 0x01};
        milo_hmac_sha256(prk, 32, kS2C, sizeof(kS2C), out_s2c_key32);
    }
    if (out_safety_code) {
        static constexpr uint8_t kFp[3] = {'f', 'p', 0x01};
        uint8_t fp[32];
        milo_hmac_sha256(prk, 32, kFp, sizeof(kFp), fp);
        *out_safety_code = load_le32(fp) % 1000000U;
        secure_zero(fp, sizeof(fp));
    }
    secure_zero(th, sizeof(th));
    secure_zero(prk, sizeof(prk));
}

size_t milo_session_seal_counter(
    const uint8_t *key32,
    uint8_t direction,
    uint64_t seq,
    const uint8_t *pt, size_t pt_len,
    uint8_t *out
) {
    if (!key32 || !out || seq == 0ULL || (pt_len > 0 && !pt) || pt_len > SIZE_MAX - 24U) return 0;

    uint8_t seq_le[8];
    store_le64(seq_le, seq);

    uint8_t nonce12[12] = {
        direction, 0, 0, 0,
        seq_le[0], seq_le[1], seq_le[2], seq_le[3],
        seq_le[4], seq_le[5], seq_le[6], seq_le[7]
    };
    uint8_t aad9[9] = {
        direction,
        seq_le[0], seq_le[1], seq_le[2], seq_le[3],
        seq_le[4], seq_le[5], seq_le[6], seq_le[7]
    };

    uint8_t otk[64];
    chacha20_block(key32, 0, nonce12, otk);

    std::memcpy(out, seq_le, 8);
    uint8_t *ct = out + 8;
    if (pt_len > 0) {
        chacha20_xor(ct, pt, pt_len, key32, nonce12, 1);
    }
    poly1305_tag(otk, aad9, sizeof(aad9), ct, pt_len, out + 8 + pt_len);
    secure_zero(otk, sizeof(otk));
    return 8 + pt_len + 16;
}

int64_t milo_session_open_counter(
    const uint8_t *key32,
    uint8_t direction,
    uint64_t *io_max_seq,
    uint64_t *io_window_bitmap,
    const uint8_t *pkt, size_t pkt_len,
    uint8_t *out_pt
) {
    if (!key32 || !pkt || pkt_len < 24) return -1;

    const uint64_t seq = load_le64(pkt);
    if (seq == 0ULL) return -1;

    // Pre-check replay window WITHOUT mutating state before tag authentication succeeds.
    if (io_max_seq && io_window_bitmap && seq <= *io_max_seq) {
        const uint64_t diff = *io_max_seq - seq;
        if (diff >= 64ULL || ((*io_window_bitmap >> diff) & 1ULL) != 0ULL) {
            return -1;
        }
    }

    uint8_t nonce12[12] = {
        direction, 0, 0, 0,
        pkt[0], pkt[1], pkt[2], pkt[3],
        pkt[4], pkt[5], pkt[6], pkt[7]
    };
    uint8_t aad9[9] = {
        direction,
        pkt[0], pkt[1], pkt[2], pkt[3],
        pkt[4], pkt[5], pkt[6], pkt[7]
    };

    const size_t ct_len = pkt_len - 24;
    if (ct_len > 0 && !out_pt) return -1;
    const uint8_t *ct = pkt + 8;
    const uint8_t *recv_tag = pkt + 8 + ct_len;

    uint8_t otk[64];
    chacha20_block(key32, 0, nonce12, otk);

    uint8_t expected_tag[16];
    poly1305_tag(otk, aad9, sizeof(aad9), ct, ct_len, expected_tag);
    secure_zero(otk, sizeof(otk));

    const uint8_t tag_ok = ct_memcmp16(expected_tag, recv_tag);
    secure_zero(expected_tag, sizeof(expected_tag));
    if (!tag_ok) {
        return -1;
    }

    if (ct_len > 0 && out_pt) {
        chacha20_xor(out_pt, ct, ct_len, key32, nonce12, 1);
    }

    if (io_max_seq && io_window_bitmap) {
        if (seq > *io_max_seq) {
            const uint64_t shift = seq - *io_max_seq;
            *io_window_bitmap = (shift >= 64ULL) ? 1ULL : ((*io_window_bitmap << shift) | 1ULL);
            *io_max_seq = seq;
        } else {
            const uint64_t diff = *io_max_seq - seq;
            *io_window_bitmap |= (1ULL << diff);
        }
    }
    return static_cast<int64_t>(ct_len);
}

namespace {

struct QrVersionSpecL {
    uint16_t total_cw;
    uint8_t ec_per_blk;
    uint8_t g1_blocks;
    uint8_t g1_data_cw;
    uint8_t g2_blocks;
    uint8_t g2_data_cw;
};

static constexpr QrVersionSpecL kQrSpecsL[20] = {
    {26, 7, 1, 19, 0, 0},     // V1
    {44, 10, 1, 34, 0, 0},    // V2
    {70, 15, 1, 55, 0, 0},    // V3
    {100, 20, 1, 80, 0, 0},   // V4
    {134, 26, 1, 108, 0, 0},  // V5
    {172, 18, 2, 68, 0, 0},   // V6
    {196, 20, 2, 78, 0, 0},   // V7
    {242, 24, 2, 97, 0, 0},   // V8
    {292, 30, 2, 116, 0, 0},  // V9
    {346, 18, 2, 68, 2, 69},  // V10
    {404, 20, 4, 81, 0, 0},   // V11
    {466, 24, 2, 92, 2, 93},  // V12
    {532, 26, 4, 107, 0, 0},  // V13
    {581, 30, 3, 115, 1, 116},// V14
    {655, 22, 5, 87, 1, 88},  // V15
    {733, 24, 5, 98, 1, 99},  // V16
    {815, 28, 1, 107, 5, 108},// V17
    {901, 30, 5, 120, 1, 121},// V18
    {991, 28, 3, 113, 4, 114},// V19
    {1085, 28, 3, 107, 5, 108}// V20
};

static constexpr uint8_t kQrAlignCenters[20][4] = {
    {0, 0, 0, 0},    // V1
    {6, 18, 0, 0},   // V2
    {6, 22, 0, 0},   // V3
    {6, 26, 0, 0},   // V4
    {6, 30, 0, 0},   // V5
    {6, 34, 0, 0},   // V6
    {6, 22, 38, 0},  // V7
    {6, 24, 42, 0},  // V8
    {6, 26, 46, 0},  // V9
    {6, 28, 50, 0},  // V10
    {6, 30, 54, 0},  // V11
    {6, 32, 58, 0},  // V12
    {6, 34, 62, 0},  // V13
    {6, 26, 46, 66}, // V14
    {6, 26, 48, 70}, // V15
    {6, 26, 50, 74}, // V16
    {6, 30, 54, 78}, // V17
    {6, 30, 56, 82}, // V18
    {6, 30, 58, 86}, // V19
    {6, 34, 62, 90}  // V20
};

inline uint8_t qr_gf_mul(uint8_t x, uint8_t y) noexcept {
    uint8_t r = 0;
    for (int i = 0; i < 8; ++i) {
        if ((y & 1U) != 0U) r ^= x;
        const bool hi = (x & 0x80U) != 0U;
        x = static_cast<uint8_t>(x << 1);
        if (hi) x ^= 0x1DU;
        y >>= 1;
    }
    return r;
}

void qr_rs_compute_remainder(const uint8_t *data, int data_len, int ec_len, uint8_t *out_ec) noexcept {
    uint8_t gen[32] = {0};
    gen[0] = 1;
    uint8_t root = 1;
    for (int i = 0; i < ec_len; ++i) {
        for (int j = i + 1; j >= 1; --j) {
            gen[j] ^= qr_gf_mul(gen[j - 1], root);
        }
        root = qr_gf_mul(root, 2);
    }
    std::memset(out_ec, 0, static_cast<size_t>(ec_len));
    for (int i = 0; i < data_len; ++i) {
        const uint8_t factor = data[i] ^ out_ec[0];
        for (int k = 0; k < ec_len - 1; ++k) {
            out_ec[k] = out_ec[k + 1] ^ qr_gf_mul(gen[k + 1], factor);
        }
        out_ec[ec_len - 1] = qr_gf_mul(gen[ec_len], factor);
    }
}

inline bool qr_mask_bit(int mask, int y, int x) noexcept {
    switch (mask) {
        case 0: return ((y + x) % 2) == 0;
        case 1: return (y % 2) == 0;
        case 2: return (x % 3) == 0;
        case 3: return ((y + x) % 3) == 0;
        case 4: return ((y / 2 + x / 3) % 2) == 0;
        case 5: return ((y * x) % 2 + (y * x) % 3) == 0;
        case 6: return (((y * x) % 2 + (y * x) % 3) % 2) == 0;
        default: return (((y + x) % 2 + (y * x) % 3) % 2) == 0;
    }
}

void qr_write_format_bits(uint8_t *mod, uint8_t *is_func, int size, int mask, bool mark_func) noexcept {
    const uint32_t data = (1U << 3) | static_cast<uint32_t>(mask & 7);
    uint32_t rem = data << 10;
    for (int bit = 14; bit >= 10; --bit) {
        if (((rem >> bit) & 1U) != 0U) {
            rem ^= (0x537U << (bit - 10));
        }
    }
    const uint32_t fmt = ((data << 10) | (rem & 0x3FFU)) ^ 0x5412U;

    for (int i = 0; i < 15; ++i) {
        const uint8_t b = static_cast<uint8_t>((fmt >> i) & 1U);
        int r1 = 8, c1 = 8;
        if (i < 6) { r1 = i; c1 = 8; }
        else if (i == 6) { r1 = 7; c1 = 8; }
        else if (i == 7) { r1 = 8; c1 = 8; }
        else if (i == 8) { r1 = 8; c1 = 7; }
        else { r1 = 8; c1 = 14 - i; }
        mod[r1 * size + c1] = b;
        if (mark_func) is_func[r1 * size + c1] = 1;

        int r2 = 8, c2 = 8;
        if (i < 8) { r2 = 8; c2 = size - 1 - i; }
        else { r2 = size - 15 + i; c2 = 8; }
        mod[r2 * size + c2] = b;
        if (mark_func) is_func[r2 * size + c2] = 1;
    }
}

int qr_penalty_score(const uint8_t *mod, int size) noexcept {
    int score = 0;

    // Rule 1 & Rule 3 across rows and columns
    for (int pass = 0; pass < 2; ++pass) {
        for (int a = 0; a < size; ++a) {
            int run_len = 0;
            uint8_t prev = 2;
            uint32_t hist = 0;
            for (int b = 0; b < size; ++b) {
                const uint8_t cur = (pass == 0) ? mod[a * size + b] : mod[b * size + a];
                if (cur == prev) {
                    ++run_len;
                    if (run_len == 5) score += 3;
                    else if (run_len > 5) score += 1;
                } else {
                    prev = cur;
                    run_len = 1;
                }
                hist = ((hist << 1) | cur) & 0x7FFU;
                if (b >= 10 && (hist == 0x5D0U || hist == 0x05DU)) {
                    // 0x5D0 = 10111010000, 0x05D = 00001011101
                    score += 40;
                }
            }
        }
    }

    // Rule 2: 2x2 same-color blocks
    for (int y = 0; y < size - 1; ++y) {
        for (int x = 0; x < size - 1; ++x) {
            const uint8_t c = mod[y * size + x];
            if (c == mod[y * size + x + 1] &&
                c == mod[(y + 1) * size + x] &&
                c == mod[(y + 1) * size + x + 1]) {
                score += 3;
            }
        }
    }

    // Rule 4: dark module balance
    int dark = 0;
    const int total = size * size;
    for (int i = 0; i < total; ++i) {
        dark += mod[i];
    }
    const int64_t diff64 = std::llabs(static_cast<int64_t>(dark) * 200LL - static_cast<int64_t>(total) * 100LL);
    const int k = static_cast<int>(diff64 / (10LL * static_cast<int64_t>(total)));
    score += k * 10;
    return score;
}

} // namespace

int32_t milo_qr_encode(
    const uint8_t *data, size_t len,
    uint8_t *out_modules, size_t out_cap
) {
    if (!data || len == 0 || !out_modules || len > 858) {
        return -1;
    }

    int version = -1;
    for (int v = 1; v <= 20; ++v) {
        const auto &sp = kQrSpecsL[v - 1];
        const int data_cw = sp.g1_blocks * sp.g1_data_cw + sp.g2_blocks * sp.g2_data_cw;
        const int header_bits = (v <= 9) ? 12 : 20;
        const int cap_bytes = (data_cw * 8 - header_bits) / 8;
        if (static_cast<int>(len) <= cap_bytes) {
            version = v;
            break;
        }
    }
    if (version < 1) return -1;

    const int size = 17 + 4 * version;
    if (out_cap < static_cast<size_t>(size * size)) return -1;

    const auto &sp = kQrSpecsL[version - 1];
    const int total_data_cw = sp.g1_blocks * sp.g1_data_cw + sp.g2_blocks * sp.g2_data_cw;

    // 1. Pack Byte-mode bit stream into data_cw[0..total_data_cw-1]
    uint8_t data_cw[880] = {0};
    int bit_pos = 0;
    auto push_bits = [&](uint32_t val, int nbits) {
        for (int b = nbits - 1; b >= 0; --b) {
            if (((val >> b) & 1U) != 0U) {
                data_cw[bit_pos >> 3] |= static_cast<uint8_t>(1U << (7 - (bit_pos & 7)));
            }
            ++bit_pos;
        }
    };
    push_bits(0x4U, 4); // Byte mode
    push_bits(static_cast<uint32_t>(len), (version <= 9) ? 8 : 16);
    for (size_t i = 0; i < len; ++i) {
        push_bits(data[i], 8);
    }
    const int rem_bits = total_data_cw * 8 - bit_pos;
    const int term = std::min(4, rem_bits);
    bit_pos += term;
    if ((bit_pos & 7) != 0) {
        bit_pos = (bit_pos + 7) & ~7;
    }
    int cw_idx = bit_pos >> 3;
    for (int p = 0; cw_idx < total_data_cw; ++p, ++cw_idx) {
        data_cw[cw_idx] = (p & 1) ? 0x11U : 0xECU;
    }

    // 2. Split into blocks, compute RS ECC, and interleave into all_cw
    const int num_blocks = sp.g1_blocks + sp.g2_blocks;
    uint8_t block_ec[8][32];
    int blk_offset[8];
    int blk_len[8];
    int off = 0;
    for (int b = 0; b < num_blocks; ++b) {
        const int bl = (b < sp.g1_blocks) ? sp.g1_data_cw : sp.g2_data_cw;
        blk_offset[b] = off;
        blk_len[b] = bl;
        qr_rs_compute_remainder(data_cw + off, bl, sp.ec_per_blk, block_ec[b]);
        off += bl;
    }

    uint8_t all_cw[1100] = {0};
    int out_cw = 0;
    const int max_data_blk = std::max(static_cast<int>(sp.g1_data_cw), static_cast<int>(sp.g2_data_cw));
    for (int col = 0; col < max_data_blk; ++col) {
        for (int b = 0; b < num_blocks; ++b) {
            if (col < blk_len[b]) {
                all_cw[out_cw++] = data_cw[blk_offset[b] + col];
            }
        }
    }
    for (int col = 0; col < sp.ec_per_blk; ++col) {
        for (int b = 0; b < num_blocks; ++b) {
            all_cw[out_cw++] = block_ec[b][col];
        }
    }

    // 3. Draw function patterns
    uint8_t base_mod[9409] = {0};
    uint8_t is_func[9409] = {0};
    auto set_func = [&](int y, int x, uint8_t dark) {
        if (y >= 0 && y < size && x >= 0 && x < size) {
            base_mod[y * size + x] = dark;
            is_func[y * size + x] = 1;
        }
    };

    auto draw_finder = [&](int fy, int fx) {
        for (int dy = -1; dy <= 7; ++dy) {
            for (int dx = -1; dx <= 7; ++dx) {
                const int yy = fy + dy;
                const int xx = fx + dx;
                if (yy < 0 || yy >= size || xx < 0 || xx >= size) continue;
                const bool in_outer = (dy >= 0 && dy <= 6 && dx >= 0 && dx <= 6) &&
                    (dy == 0 || dy == 6 || dx == 0 || dx == 6);
                const bool in_inner = (dy >= 2 && dy <= 4 && dx >= 2 && dx <= 4);
                set_func(yy, xx, (in_outer || in_inner) ? 1 : 0);
            }
        }
    };
    draw_finder(0, 0);
    draw_finder(0, size - 7);
    draw_finder(size - 7, 0);

    // Alignment patterns
    int ac_count = 0;
    for (int i = 0; i < 4; ++i) {
        if (kQrAlignCenters[version - 1][i] != 0) ++ac_count;
    }
    for (int iy = 0; iy < ac_count; ++iy) {
        for (int ix = 0; ix < ac_count; ++ix) {
            const int cy = kQrAlignCenters[version - 1][iy];
            const int cx = kQrAlignCenters[version - 1][ix];
            if ((cy <= 8 && cx <= 8) || (cy <= 8 && cx >= size - 8) || (cy >= size - 8 && cx <= 8)) {
                continue;
            }
            for (int dy = -2; dy <= 2; ++dy) {
                for (int dx = -2; dx <= 2; ++dx) {
                    const int dist = std::max(std::abs(dy), std::abs(dx));
                    set_func(cy + dy, cx + dx, (dist == 2 || dist == 0) ? 1 : 0);
                }
            }
        }
    }

    // Timing patterns & dark module
    for (int i = 8; i < size - 8; ++i) {
        const uint8_t bit = static_cast<uint8_t>((i & 1) == 0 ? 1 : 0);
        set_func(6, i, bit);
        set_func(i, 6, bit);
    }
    set_func(size - 8, 8, 1);

    // Reserve format areas
    qr_write_format_bits(base_mod, is_func, size, 0, true);

    // Version info for V7+
    if (version >= 7) {
        uint32_t rem = static_cast<uint32_t>(version) << 12;
        for (int bit = 17; bit >= 12; --bit) {
            if (((rem >> bit) & 1U) != 0U) {
                rem ^= (0x1F25U << (bit - 12));
            }
        }
        const uint32_t ver_bits = (static_cast<uint32_t>(version) << 12) | (rem & 0xFFFU);
        for (int i = 0; i < 18; ++i) {
            const uint8_t b = static_cast<uint8_t>((ver_bits >> i) & 1U);
            const int r = i / 3;
            const int c = size - 11 + (i % 3);
            set_func(r, c, b);
            set_func(c, r, b);
        }
    }

    // 4. Zigzag data placement
    const int total_bits = sp.total_cw * 8;
    int placed_bit = 0;
    for (int right = size - 1; right >= 1; right -= 2) {
        if (right == 6) right = 5;
        for (int vert = 0; vert < size; ++vert) {
            for (int j = 0; j < 2; ++j) {
                const int x = right - j;
                const bool upward = ((right + 1) & 2) == 0;
                const int y = upward ? (size - 1 - vert) : vert;
                if (is_func[y * size + x] == 0) {
                    uint8_t bit = 0;
                    if (placed_bit < total_bits) {
                        bit = static_cast<uint8_t>((all_cw[placed_bit >> 3] >> (7 - (placed_bit & 7))) & 1U);
                        ++placed_bit;
                    }
                    base_mod[y * size + x] = bit;
                }
            }
        }
    }

    // 5. Evaluate masks 0..7 and pick minimum penalty score
    int best_mask = 0;
    int best_score = 0x7FFFFFFF;
    uint8_t trial[9409];
    const int total_cells = size * size;
    for (int mask = 0; mask < 8; ++mask) {
        std::memcpy(trial, base_mod, static_cast<size_t>(total_cells));
        for (int y = 0; y < size; ++y) {
            for (int x = 0; x < size; ++x) {
                const int idx = y * size + x;
                if (is_func[idx] == 0 && qr_mask_bit(mask, y, x)) {
                    trial[idx] ^= 1U;
                }
            }
        }
        qr_write_format_bits(trial, is_func, size, mask, false);
        const int sc = qr_penalty_score(trial, size);
        if (sc < best_score) {
            best_score = sc;
            best_mask = mask;
        }
    }

    std::memcpy(out_modules, base_mod, static_cast<size_t>(total_cells));
    for (int y = 0; y < size; ++y) {
        for (int x = 0; x < size; ++x) {
            const int idx = y * size + x;
            if (is_func[idx] == 0 && qr_mask_bit(best_mask, y, x)) {
                out_modules[idx] ^= 1U;
            }
        }
    }
    qr_write_format_bits(out_modules, is_func, size, best_mask, false);
    return static_cast<int32_t>(size);
}

} // extern "C"
