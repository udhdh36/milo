#include <jni.h>
#if defined(__ANDROID__)
#include <android/bitmap.h>
#endif
#include <algorithm>
#include <bit>
#include <cmath>
#include <cstdint>
#include <vector>

#include "milo_native.h"

#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>
#endif

namespace {

inline float finite_or(float v, float fallback) noexcept {
    return std::isfinite(v) ? v : fallback;
}

inline float clamp_finite(float v, float lo, float hi) noexcept {
    if (!(v >= lo)) return lo;
    if (!(v <= hi)) return hi;
    return v;
}

inline uint32_t float_to_bits(float v) noexcept {
    return std::bit_cast<uint32_t>(v);
}

inline jlong pack_two_floats(float hi, float lo) noexcept {
    const uint64_t hi_bits = static_cast<uint64_t>(float_to_bits(hi));
    const uint64_t lo_bits = static_cast<uint64_t>(float_to_bits(lo));
    return static_cast<jlong>((hi_bits << 32) | lo_bits);
}

inline jchar ascii_lower(jchar c) noexcept {
    return (c >= u'A' && c <= u'Z') ? static_cast<jchar>(c + 32) : c;
}

inline bool is_separator(jchar c) noexcept {
    return c == u' ' || c == u'-' || c == u'_' || c == u'/' || c == u'.' || c == u':' ||
        c == u'·' || c == u'、' || c == u'，' || c == u'：' || c == u'#' || c == u'@';
}

inline bool is_non_ascii(jchar c) noexcept {
    return c > 127;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeStepSpring(
    JNIEnv*,
    jobject,
    jfloat current_pos,
    jfloat target_pos,
    jfloat current_vel,
    jfloat stiffness,
    jfloat damping_ratio,
    jfloat dt_sec
) {
    const float safe_target = finite_or(target_pos, 0.0f);
    const float clamped_dt = clamp_finite(dt_sec, 0.0001f, 0.033f);
    const float safe_stiffness = std::max(finite_or(stiffness, 380.0f), 1.0f);
    const float safe_damping = std::max(finite_or(damping_ratio, 0.88f), 0.05f);
    const float damping_coeff = 2.0f * safe_damping * std::sqrt(safe_stiffness);

    constexpr int kSubSteps = 4;
    const float h = clamped_dt / static_cast<float>(kSubSteps);

    float pos = finite_or(current_pos, safe_target);
    float vel = finite_or(current_vel, 0.0f);

    for (int i = 0; i < kSubSteps; ++i) {
        const float displacement = pos - safe_target;
        const float accel = -safe_stiffness * displacement - damping_coeff * vel;
        vel += accel * h;
        pos += vel * h;
    }

    if (!std::isfinite(pos) || !std::isfinite(vel) ||
        (std::fabs(pos - safe_target) < 0.05f && std::fabs(vel) < 0.5f)) {
        pos = safe_target;
        vel = 0.0f;
    }

    return pack_two_floats(pos, vel);
}

JNIEXPORT jlong JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeComputePullDots(
    JNIEnv*,
    jobject,
    jfloat pull_px,
    jfloat threshold_px
) {
    const float safe_threshold = std::max(finite_or(threshold_px, 1.0f), 1.0f);
    const float clamped_pull = std::max(finite_or(pull_px, 0.0f), 0.0f);
    const float ratio = clamped_pull / safe_threshold;

    // Asymptotic rubber-band curve with smooth saturation
    const float damped_offset = safe_threshold * (1.35f * ratio) / (1.0f + 0.52f * ratio);

    // Side dot separation progress [0, 1] starts after initial 22% pull
    const float spread = clamp_finite((ratio - 0.22f) / 0.78f, 0.0f, 1.0f);

    // Center dot scale grows smoothly and slightly overshoots at trigger threshold
    float scale = 0.35f + 0.80f * clamp_finite(ratio, 0.0f, 1.0f);
    if (ratio > 1.0f) {
        scale = std::max(0.95f, 1.15f - 0.20f * clamp_finite(ratio - 1.0f, 0.0f, 1.0f));
    }

    const uint64_t offset_bits = static_cast<uint64_t>(float_to_bits(finite_or(damped_offset, 0.0f)));
    const uint64_t spread_q = static_cast<uint64_t>(std::lround(spread * 10000.0f)) & 0xFFFFULL;
    const uint64_t scale_q = static_cast<uint64_t>(std::lround(scale * 10000.0f)) & 0xFFFFULL;

    return static_cast<jlong>((offset_bits << 32) | (spread_q << 16) | scale_q);
}

JNIEXPORT jint JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeResolveDockSlot(
    JNIEnv*,
    jobject,
    jfloat finger_x,
    jfloat finger_y,
    jfloat dock_left,
    jfloat dock_top,
    jfloat dock_right,
    jfloat dock_bottom,
    jint current_count,
    jint max_count
) {
    if (!std::isfinite(finger_x) || !std::isfinite(finger_y) ||
        !std::isfinite(dock_left) || !std::isfinite(dock_top) ||
        !std::isfinite(dock_right) || !std::isfinite(dock_bottom)) {
        return -1;
    }
    const float dock_width = std::max(dock_right - dock_left, 1.0f);
    const float dock_height = std::max(dock_bottom - dock_top, 1.0f);
    const float vertical_magnet = dock_height * 0.95f;
    const float horizontal_magnet = 28.0f;

    if (finger_y < dock_top - vertical_magnet || finger_y > dock_bottom + vertical_magnet) {
        return -1;
    }
    if (finger_x < dock_left - horizontal_magnet || finger_x > dock_right + horizontal_magnet) {
        return -1;
    }
    const int safe_count = std::max(0, static_cast<int>(current_count));
    if (max_count <= 0 || safe_count >= max_count) {
        return -2;
    }

    const float normalized_x = clamp_finite((finger_x - dock_left) / dock_width, 0.0f, 1.0f);
    const double scaled = static_cast<double>(normalized_x) * static_cast<double>(static_cast<int64_t>(safe_count) + 1LL);
    const int slot = static_cast<int>(std::floor(scaled));
    return std::clamp(slot, 0, safe_count);
}

JNIEXPORT jint JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeFuzzyScore(
    JNIEnv* env,
    jobject,
    jstring query,
    jstring candidate
) {
    if (query == nullptr || candidate == nullptr) {
        return -1;
    }

    const jsize q_len = env->GetStringLength(query);
    if (q_len == 0) {
        return 100;
    }
    const jsize c_len = env->GetStringLength(candidate);
    if (c_len < q_len) {
        return -1;
    }

    const jchar* q_chars = env->GetStringChars(query, nullptr);
    const jchar* c_chars = env->GetStringChars(candidate, nullptr);
    if (!q_chars || !c_chars) {
        if (q_chars) env->ReleaseStringChars(query, q_chars);
        if (c_chars) env->ReleaseStringChars(candidate, c_chars);
        return -1;
    }

    int score = 0;
    jsize q_idx = 0;
    int consecutive = 0;
    jsize last_match = -2;

    for (jsize c_idx = 0; c_idx < c_len && q_idx < q_len; ++c_idx) {
        const jchar qc = ascii_lower(q_chars[q_idx]);
        const jchar cc = ascii_lower(c_chars[c_idx]);
        if (qc == cc) {
            score += is_non_ascii(cc) ? 16 : 12;
            if (c_idx == 0) {
                score += 24;
            } else if (is_separator(c_chars[c_idx - 1]) ||
                       (is_non_ascii(cc) && !is_non_ascii(c_chars[c_idx - 1]))) {
                score += 16;
            }
            if (last_match == c_idx - 1) {
                ++consecutive;
                score += (is_non_ascii(cc) ? 14 : 10) * consecutive;
            } else {
                consecutive = 0;
            }
            last_match = c_idx;
            ++q_idx;
        }
    }

    env->ReleaseStringChars(query, q_chars);
    env->ReleaseStringChars(candidate, c_chars);

    if (q_idx != q_len) {
        return -1;
    }
    // Slight preference for tighter, shorter candidate matches
    return std::max(1, score - static_cast<int>(c_len - q_len));
}

JNIEXPORT jlong JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeComputeSegmentedPill(
    JNIEnv*,
    jobject,
    jfloat progress,
    jfloat track_width_px,
    jfloat pad_px,
    jint tab_count
) {
    const int safe_tabs = std::max(static_cast<int>(tab_count), 1);
    const float safe_pad = std::max(finite_or(pad_px, 0.0f), 0.0f);
    const float safe_track = finite_or(track_width_px, static_cast<float>(safe_tabs));
    const float inner_w = std::max(safe_track - 2.0f * safe_pad, static_cast<float>(safe_tabs));
    const float cell_w = inner_w / static_cast<float>(safe_tabs);
    const float clamped = clamp_finite(progress, 0.0f, static_cast<float>(safe_tabs - 1));
    const float base_idx = std::floor(clamped);
    const float frac = clamped - base_idx;

    constexpr float kPi = 3.14159265f;
    const float stretch = std::sin(kPi * frac);
    const float extra_w = cell_w * 0.24f * stretch;
    const float pill_w = cell_w + extra_w;
    const float raw_left = safe_pad + clamped * cell_w - extra_w * 0.5f;
    const float max_left = safe_pad + std::max(0.0f, inner_w - pill_w);
    const float pill_left = clamp_finite(raw_left, safe_pad, max_left);

    return pack_two_floats(pill_left, pill_w);
}

JNIEXPORT jlong JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeComputeParallaxStack(
    JNIEnv*,
    jobject,
    jfloat progress,
    jfloat width_px,
    jboolean is_dark
) {
    const float p = clamp_finite(progress, 0.0f, 1.0f);
    const float w = std::max(finite_or(width_px, 1.0f), 1.0f);
    const float over_tx = w * (1.0f - p);
    const float scrim = (is_dark ? 0.30f : 0.09f) * p;
    const float shadow = clamp_finite((1.0f - p) * 1.4f, 0.0f, 1.0f) * clamp_finite(p * 6.0f, 0.0f, 1.0f);

    const uint64_t over_bits = static_cast<uint64_t>(float_to_bits(over_tx));
    const uint64_t scrim_q = static_cast<uint64_t>(std::lround(scrim * 10000.0f)) & 0xFFFFULL;
    const uint64_t shadow_q = static_cast<uint64_t>(std::lround(shadow * 10000.0f)) & 0xFFFFULL;

    return static_cast<jlong>((over_bits << 32) | (scrim_q << 16) | shadow_q);
}

JNIEXPORT jlong JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativePackVoiceWave8(
    JNIEnv*,
    jobject,
    jfloat phase_rad,
    jfloat energy
) {
    const float safe_phase = finite_or(phase_rad, 0.0f);
    const float clamped_energy = clamp_finite(energy, 0.08f, 1.0f);
    static constexpr float kWindow[8] = {0.48f, 0.68f, 0.88f, 1.00f, 1.00f, 0.88f, 0.68f, 0.48f};

    uint64_t packed = 0ULL;
    for (int i = 0; i < 8; ++i) {
        const float fi = static_cast<float>(i);
        const float h1 = std::sin(safe_phase * 1.00f + fi * 0.72f);
        const float h2 = std::cos(safe_phase * 1.63f - fi * 1.05f);
        const float h3 = std::sin(safe_phase * 2.41f + fi * 1.48f);
        const float wave = 0.50f + 0.24f * h1 + 0.16f * h2 + 0.10f * h3;
        const float norm = clamp_finite(
            kWindow[i] * (0.20f + 0.80f * wave) * (0.35f + 0.65f * clamped_energy),
            0.09f,
            1.0f
        );
        const int quantized = std::clamp(static_cast<int>(std::lround(norm * 255.0f)), 24, 255);
        packed |= (static_cast<uint64_t>(quantized) & 0xFFULL) << (i * 8);
    }
    return static_cast<jlong>(packed);
}

JNIEXPORT jint JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeRankBotConversation(
    JNIEnv*,
    jobject,
    jboolean is_pinned,
    jint state_code,
    jint unread_count,
    jint queued_count,
    jint order_seq
) {
    int score = is_pinned ? 1000000 : 0;
    int state_weight = 0;
    switch (state_code) {
        case 4:
            state_weight = 80000;
            break;
        case 5:
            state_weight = 75000;
            break;
        case 3:
            state_weight = 65000;
            break;
        case 2:
            state_weight = 45000;
            break;
        case 1:
            state_weight = 5000;
            break;
        default:
            state_weight = 0;
            break;
    }
    score += state_weight;
    score += std::clamp(static_cast<int>(unread_count), 0, 99) * 320;
    score += std::clamp(static_cast<int>(queued_count), 0, 20) * 180;
    score += std::clamp(static_cast<int>(order_seq), 0, 9999);
    return static_cast<jint>(score);
}

namespace {

inline void jni_secure_zero(void* ptr, size_t len) noexcept {
    if (!ptr || len == 0) return;
    volatile uint8_t* p = static_cast<volatile uint8_t*>(ptr);
    while (len--) {
        *p++ = 0;
    }
#if defined(__GNUC__) || defined(__clang__)
    __asm__ __volatile__("" : : "r"(ptr) : "memory");
#endif
}

#if defined(__ANDROID__)
inline float smoothstep_01(float x) noexcept {
    const float c = clamp_finite(x, 0.0f, 1.0f);
    return c * c * (3.0f - 2.0f * c);
}

inline void box_blur_1d_fraction(
    const float* src,
    const float* pref,
    float* dst,
    int len,
    int stride,
    float rad
) noexcept {
    if (rad <= 0.02f || len <= 1) {
        if (stride == 1) {
            std::copy_n(src, len, dst);
        } else {
            for (int i = 0; i < len; ++i) {
                dst[i * stride] = src[i * stride];
            }
        }
        return;
    }
    const int ir = static_cast<int>(std::floor(rad));
    const float frac = rad - static_cast<float>(ir);
    const float denom = static_cast<float>(2 * ir + 1) + 2.0f * frac;
    const float first_v = src[0];
    const float last_v = src[(len - 1) * stride];

    for (int i = 0; i < len; ++i) {
        const int left = i - ir;
        const int right = i + ir;
        const int c_left = std::max(0, left);
        const int c_right = std::min(len - 1, right);
        const int left_pad = (left < 0) ? (-left) : 0;
        const int right_pad = (right >= len) ? (right - (len - 1)) : 0;
        const float core_sum = (pref[c_right + 1] - pref[c_left])
            + static_cast<float>(left_pad) * first_v
            + static_cast<float>(right_pad) * last_v;
        const int el = std::clamp(left - 1, 0, len - 1);
        const int er = std::clamp(right + 1, 0, len - 1);
        const float total = core_sum + frac * (src[el * stride] + src[er * stride]);
        dst[i * stride] = total / denom;
    }
}

inline void blur_channel_horiz_row(
    const float* row_src,
    float* row_dst,
    float* pref,
    int w,
    float rad
) noexcept {
    if (rad <= 0.02f || w <= 1) {
        std::copy_n(row_src, w, row_dst);
        return;
    }
    pref[0] = 0.0f;
    for (int x = 0; x < w; ++x) {
        pref[x + 1] = pref[x] + row_src[x];
    }
    box_blur_1d_fraction(row_src, pref, row_dst, w, 1, rad);
}

inline void blur_channel_vert_col(
    const float* col_src,
    float* col_dst,
    float* pref,
    const float* rad_y,
    int total_h,
    int w
) noexcept {
    if (total_h <= 1) {
        if (total_h == 1) col_dst[0] = col_src[0];
        return;
    }
    pref[0] = 0.0f;
    for (int y = 0; y < total_h; ++y) {
        pref[y + 1] = pref[y] + col_src[static_cast<size_t>(y) * static_cast<size_t>(w)];
    }
    const float first_v = col_src[0];
    const float last_v = col_src[static_cast<size_t>(total_h - 1) * static_cast<size_t>(w)];
    for (int y = 0; y < total_h; ++y) {
        const float rad = rad_y[y];
        if (rad <= 0.02f) {
            col_dst[static_cast<size_t>(y) * static_cast<size_t>(w)] = col_src[static_cast<size_t>(y) * static_cast<size_t>(w)];
            continue;
        }
        const int ir = static_cast<int>(std::floor(rad));
        const float frac = rad - static_cast<float>(ir);
        const float denom = static_cast<float>(2 * ir + 1) + 2.0f * frac;
        const int top = y - ir;
        const int bottom = y + ir;
        const int c_top = std::max(0, top);
        const int c_bot = std::min(total_h - 1, bottom);
        const int top_pad = (top < 0) ? (-top) : 0;
        const int bot_pad = (bottom >= total_h) ? (bottom - (total_h - 1)) : 0;
        const float core_sum = (pref[c_bot + 1] - pref[c_top])
            + static_cast<float>(top_pad) * first_v
            + static_cast<float>(bot_pad) * last_v;
        const int et = std::clamp(top - 1, 0, total_h - 1);
        const int eb = std::clamp(bottom + 1, 0, total_h - 1);
        col_dst[static_cast<size_t>(y) * static_cast<size_t>(w)] =
            (core_sum + frac * (col_src[static_cast<size_t>(et) * static_cast<size_t>(w)] + col_src[static_cast<size_t>(eb) * static_cast<size_t>(w)])) / denom;
    }
}

struct BitmapUnlockGuard {
    JNIEnv* env;
    jobject bitmap;
    bool locked;
    ~BitmapUnlockGuard() {
        if (locked && env && bitmap) {
            AndroidBitmap_unlockPixels(env, bitmap);
        }
    }
};
#endif

} // namespace

JNIEXPORT jboolean JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeProgressiveBlurScrim(
    JNIEnv* env,
    jobject,
    jobject bitmap,
    jint visible_height,
    jint base_color,
    jfloat max_radius_px,
    jboolean is_dark
) {
#if !defined(__ANDROID__)
    (void)env;
    (void)bitmap;
    (void)visible_height;
    (void)base_color;
    (void)max_radius_px;
    (void)is_dark;
    return JNI_FALSE;
#else
    if (bitmap == nullptr) {
        return JNI_FALSE;
    }
    AndroidBitmapInfo info{};
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width == 0 || info.height == 0 ||
        info.width > 16384 || info.height > 16384 ||
        static_cast<uint64_t>(info.width) * static_cast<uint64_t>(info.height) > 16777216ULL ||
        info.stride < info.width * 4U) {
        return JNI_FALSE;
    }

    const int w = static_cast<int>(info.width);
    const int total_h = static_cast<int>(info.height);
    const int vis_h = std::clamp(static_cast<int>(visible_height), 1, total_h);
    const int stride = static_cast<int>(info.stride);
    const float max_rad = clamp_finite(static_cast<float>(max_radius_px), 0.0f, 32.0f);

    void* raw_pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &raw_pixels) != ANDROID_BITMAP_RESULT_SUCCESS || raw_pixels == nullptr) {
        return JNI_FALSE;
    }
    BitmapUnlockGuard unlock_guard{env, bitmap, true};

    const uint32_t bc = static_cast<uint32_t>(base_color);
    const float base_r = static_cast<float>((bc >> 16) & 0xFFU);
    const float base_g = static_cast<float>((bc >> 8) & 0xFFU);
    const float base_b = static_cast<float>(bc & 0xFFU);

    thread_local std::vector<float> buf_r, buf_g, buf_b, tmp_r, tmp_g, tmp_b;
    thread_local std::vector<float> pref_r, pref_g, pref_b, rad_y, weight_y;

    constexpr size_t kLargeScratchFloatCap = 4U * 1024U * 1024U;
    const auto fit_buffer = [](std::vector<float>& vec, size_t target_len) {
        if ((vec.capacity() > kLargeScratchFloatCap && target_len <= kLargeScratchFloatCap) ||
            (vec.capacity() > 65536U && vec.capacity() > target_len * 4U)) {
            std::vector<float>().swap(vec);
        }
        vec.resize(target_len);
    };

    try {
        const size_t n_pix = static_cast<size_t>(w) * static_cast<size_t>(total_h);
        fit_buffer(buf_r, n_pix);
        fit_buffer(buf_g, n_pix);
        fit_buffer(buf_b, n_pix);
        fit_buffer(tmp_r, n_pix);
        fit_buffer(tmp_g, n_pix);
        fit_buffer(tmp_b, n_pix);
        const size_t max_dim = static_cast<size_t>(std::max(w, total_h)) + 1;
        fit_buffer(pref_r, max_dim);
        fit_buffer(pref_g, max_dim);
        fit_buffer(pref_b, max_dim);
        fit_buffer(rad_y, static_cast<size_t>(total_h));
        fit_buffer(weight_y, static_cast<size_t>(total_h));
    } catch (...) {
        return JNI_FALSE;
    }

    auto* base_ptr = static_cast<uint8_t*>(raw_pixels);
    const float vis_denom = std::max(1.0f, static_cast<float>(vis_h - 1));
    for (int y = 0; y < total_h; ++y) {
        const float t = std::clamp(static_cast<float>(y) / vis_denom, 0.0f, 1.0f);
        const float u = std::clamp((t - 0.30f) / 0.70f, 0.0f, 1.0f);
        const float wt = (y < vis_h) ? (1.0f - smoothstep_01(u)) : 0.0f;
        weight_y[y] = wt;
        rad_y[y] = max_rad * wt;

        const uint8_t* src_row = base_ptr + static_cast<size_t>(y) * static_cast<size_t>(stride);
        const size_t row_off = static_cast<size_t>(y) * static_cast<size_t>(w);
        for (int x = 0; x < w; ++x) {
            const size_t idx = row_off + static_cast<size_t>(x);
            buf_r[idx] = static_cast<float>(src_row[x * 4 + 0]);
            buf_g[idx] = static_cast<float>(src_row[x * 4 + 1]);
            buf_b[idx] = static_cast<float>(src_row[x * 4 + 2]);
        }
    }

    // Two horizontal passes -> smooth tent kernel along X without heap allocations
    for (int pass = 0; pass < 2; ++pass) {
        for (int y = 0; y < total_h; ++y) {
            const float rad = rad_y[y];
            const size_t off = static_cast<size_t>(y) * static_cast<size_t>(w);
            blur_channel_horiz_row(buf_r.data() + off, tmp_r.data() + off, pref_r.data(), w, rad);
            blur_channel_horiz_row(buf_g.data() + off, tmp_g.data() + off, pref_g.data(), w, rad);
            blur_channel_horiz_row(buf_b.data() + off, tmp_b.data() + off, pref_b.data(), w, rad);
        }
        buf_r.swap(tmp_r);
        buf_g.swap(tmp_g);
        buf_b.swap(tmp_b);
    }

    // Two vertical passes -> progressive radius along Y sampling lookahead rows
    for (int pass = 0; pass < 2; ++pass) {
        for (int x = 0; x < w; ++x) {
            blur_channel_vert_col(buf_r.data() + x, tmp_r.data() + x, pref_r.data(), rad_y.data(), total_h, w);
            blur_channel_vert_col(buf_g.data() + x, tmp_g.data() + x, pref_g.data(), rad_y.data(), total_h, w);
            blur_channel_vert_col(buf_b.data() + x, tmp_b.data() + x, pref_b.data(), rad_y.data(), total_h, w);
        }
        buf_r.swap(tmp_r);
        buf_g.swap(tmp_g);
        buf_b.swap(tmp_b);
    }

    const float max_tint = (is_dark == JNI_TRUE) ? 0.46f : 0.40f;
    for (int y = 0; y < total_h; ++y) {
        uint8_t* dst_row = base_ptr + static_cast<size_t>(y) * static_cast<size_t>(stride);
        if (y >= vis_h || y == vis_h - 1) {
            std::fill_n(dst_row, static_cast<size_t>(w) * 4, static_cast<uint8_t>(0));
            continue;
        }
        const float t = std::clamp(static_cast<float>(y) / vis_denom, 0.0f, 1.0f);
        const float wt = weight_y[y];
        const float tint_alpha = max_tint * std::pow(wt, 1.65f);
        const float out_a_f = (t <= 0.68f) ? 1.0f : (1.0f - smoothstep_01((t - 0.68f) / 0.32f));
        const int out_a = std::clamp(static_cast<int>(std::lround(out_a_f * 255.0f)), 0, 255);
        const float inv_tint = 1.0f - tint_alpha;
        const float base_r_t = base_r * tint_alpha;
        const float base_g_t = base_g * tint_alpha;
        const float base_b_t = base_b * tint_alpha;

        const size_t row_off = static_cast<size_t>(y) * static_cast<size_t>(w);
        int x = 0;
#if defined(__aarch64__) || defined(_M_ARM64)
        const float32x4_t v_inv_tint = vdupq_n_f32(inv_tint);
        const float32x4_t v_base_r = vdupq_n_f32(base_r_t);
        const float32x4_t v_base_g = vdupq_n_f32(base_g_t);
        const float32x4_t v_base_b = vdupq_n_f32(base_b_t);
        const float32x4_t v_zero = vdupq_n_f32(0.0f);
        const float32x4_t v_255 = vdupq_n_f32(255.0f);
        const float32x4_t v_alpha_scale = vdupq_n_f32(static_cast<float>(out_a) / 255.0f);
        const float32x4_t v_half = vdupq_n_f32(0.5f);
        for (; x + 4 <= w; x += 4) {
            const size_t idx = row_off + static_cast<size_t>(x);
            float32x4_t vr = vmlaq_f32(v_base_r, vld1q_f32(buf_r.data() + idx), v_inv_tint);
            float32x4_t vg = vmlaq_f32(v_base_g, vld1q_f32(buf_g.data() + idx), v_inv_tint);
            float32x4_t vb = vmlaq_f32(v_base_b, vld1q_f32(buf_b.data() + idx), v_inv_tint);

            vr = vminq_f32(vmaxq_f32(vr, v_zero), v_255);
            vg = vminq_f32(vmaxq_f32(vg, v_zero), v_255);
            vb = vminq_f32(vmaxq_f32(vb, v_zero), v_255);

            vr = vmlaq_f32(v_half, vr, v_alpha_scale);
            vg = vmlaq_f32(v_half, vg, v_alpha_scale);
            vb = vmlaq_f32(v_half, vb, v_alpha_scale);

            uint32_t ar[4], ag[4], ab[4];
            vst1q_u32(ar, vcvtq_u32_f32(vr));
            vst1q_u32(ag, vcvtq_u32_f32(vg));
            vst1q_u32(ab, vcvtq_u32_f32(vb));
            for (int k = 0; k < 4; ++k) {
                const int px = (x + k) * 4;
                dst_row[px + 0] = static_cast<uint8_t>(std::min<uint32_t>(ar[k], 255U));
                dst_row[px + 1] = static_cast<uint8_t>(std::min<uint32_t>(ag[k], 255U));
                dst_row[px + 2] = static_cast<uint8_t>(std::min<uint32_t>(ab[k], 255U));
                dst_row[px + 3] = static_cast<uint8_t>(out_a);
            }
        }
#endif
        const float alpha_scale = static_cast<float>(out_a) / 255.0f;
        for (; x < w; ++x) {
            const size_t idx = row_off + static_cast<size_t>(x);
            const float r = std::clamp(buf_r[idx] * inv_tint + base_r_t, 0.0f, 255.0f);
            const float g = std::clamp(buf_g[idx] * inv_tint + base_g_t, 0.0f, 255.0f);
            const float b = std::clamp(buf_b[idx] * inv_tint + base_b_t, 0.0f, 255.0f);
            dst_row[x * 4 + 0] = static_cast<uint8_t>(std::min<int>(255, static_cast<int>(r * alpha_scale + 0.5f)));
            dst_row[x * 4 + 1] = static_cast<uint8_t>(std::min<int>(255, static_cast<int>(g * alpha_scale + 0.5f)));
            dst_row[x * 4 + 2] = static_cast<uint8_t>(std::min<int>(255, static_cast<int>(b * alpha_scale + 0.5f)));
            dst_row[x * 4 + 3] = static_cast<uint8_t>(out_a);
        }
    }

    return JNI_TRUE;
#endif
}

JNIEXPORT jint JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeEstimateTokens(
    JNIEnv* env,
    jobject,
    jbyteArray utf8
) {
    if (!utf8) return 0;
    const jsize n = env->GetArrayLength(utf8);
    if (n <= 0) return 0;
    if (n <= 16384) {
        jbyte* ptr = static_cast<jbyte*>(env->GetPrimitiveArrayCritical(utf8, nullptr));
        if (!ptr) return 0;
        const uint32_t res = milo_estimate_tokens_utf8(reinterpret_cast<const uint8_t*>(ptr), static_cast<size_t>(n));
        env->ReleasePrimitiveArrayCritical(utf8, ptr, JNI_ABORT);
        return static_cast<jint>(res);
    }
    try {
        std::vector<uint8_t> copy_buf(static_cast<size_t>(n));
        env->GetByteArrayRegion(utf8, 0, n, reinterpret_cast<jbyte*>(copy_buf.data()));
        return static_cast<jint>(milo_estimate_tokens_utf8(copy_buf.data(), copy_buf.size()));
    } catch (...) {
        return 0;
    }
}

JNIEXPORT jlong JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeFnv1a64(
    JNIEnv* env,
    jobject,
    jbyteArray data
) {
    if (!data) return static_cast<jlong>(milo_fnv1a64(nullptr, 0));
    const jsize n = env->GetArrayLength(data);
    if (n <= 0) return static_cast<jlong>(milo_fnv1a64(nullptr, 0));
    if (n <= 16384) {
        jbyte* ptr = static_cast<jbyte*>(env->GetPrimitiveArrayCritical(data, nullptr));
        if (!ptr) return static_cast<jlong>(milo_fnv1a64(nullptr, 0));
        const uint64_t h = milo_fnv1a64(reinterpret_cast<const uint8_t*>(ptr), static_cast<size_t>(n));
        env->ReleasePrimitiveArrayCritical(data, ptr, JNI_ABORT);
        return static_cast<jlong>(h);
    }
    uint64_t h = 14695981039346656037ULL;
    uint8_t chunk[16384];
    jsize off = 0;
    while (off < n) {
        const jsize take = std::min<jsize>(static_cast<jsize>(sizeof(chunk)), n - off);
        env->GetByteArrayRegion(data, off, take, reinterpret_cast<jbyte*>(chunk));
        for (jsize i = 0; i < take; ++i) {
            h ^= static_cast<uint64_t>(chunk[i]);
            h *= 1099511628211ULL;
        }
        off += take;
    }
    return static_cast<jlong>(h);
}

JNIEXPORT jbyteArray JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeHkdfSha256(
    JNIEnv* env,
    jobject,
    jbyteArray ikm,
    jbyteArray salt,
    jbyteArray info
) {
    if (!ikm || !info) return nullptr;
    try {
        const jsize ikm_len = env->GetArrayLength(ikm);
        const jsize salt_len = salt ? env->GetArrayLength(salt) : 0;
        const jsize info_len = env->GetArrayLength(info);
        std::vector<uint8_t> ikm_buf(static_cast<size_t>(ikm_len));
        std::vector<uint8_t> salt_buf(static_cast<size_t>(salt_len));
        std::vector<uint8_t> info_buf(static_cast<size_t>(info_len));
        if (ikm_len > 0) env->GetByteArrayRegion(ikm, 0, ikm_len, reinterpret_cast<jbyte*>(ikm_buf.data()));
        if (salt_len > 0) env->GetByteArrayRegion(salt, 0, salt_len, reinterpret_cast<jbyte*>(salt_buf.data()));
        if (info_len > 0) env->GetByteArrayRegion(info, 0, info_len, reinterpret_cast<jbyte*>(info_buf.data()));

        uint8_t out32[32];
        milo_hkdf_sha256(
            ikm_buf.data(), ikm_buf.size(),
            salt_len > 0 ? salt_buf.data() : nullptr, salt_buf.size(),
            info_buf.data(), info_buf.size(),
            out32
        );
        jni_secure_zero(ikm_buf.data(), ikm_buf.size());
        jbyteArray res = env->NewByteArray(32);
        if (res) {
            env->SetByteArrayRegion(res, 0, 32, reinterpret_cast<const jbyte*>(out32));
        }
        jni_secure_zero(out32, sizeof(out32));
        return res;
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeChaCha20Poly1305Seal(
    JNIEnv* env,
    jobject,
    jbyteArray key32,
    jbyteArray nonce12,
    jbyteArray aad,
    jbyteArray plaintext
) {
    if (!key32 || !nonce12 || !plaintext) return nullptr;
    if (env->GetArrayLength(key32) != 32 || env->GetArrayLength(nonce12) != 12) return nullptr;
    constexpr jsize kMaxSealPlaintextBytes = 64 * 1024 * 1024;
    const jsize aad_len = aad ? env->GetArrayLength(aad) : 0;
    const jsize pt_len = env->GetArrayLength(plaintext);
    if (pt_len < 0 || pt_len > kMaxSealPlaintextBytes || aad_len < 0 || aad_len > kMaxSealPlaintextBytes) {
        return nullptr;
    }
    uint8_t key[32], nonce[12];
    env->GetByteArrayRegion(key32, 0, 32, reinterpret_cast<jbyte*>(key));
    env->GetByteArrayRegion(nonce12, 0, 12, reinterpret_cast<jbyte*>(nonce));
    try {
        std::vector<uint8_t> aad_buf(static_cast<size_t>(aad_len));
        std::vector<uint8_t> pt_buf(static_cast<size_t>(pt_len));
        if (aad_len > 0) env->GetByteArrayRegion(aad, 0, aad_len, reinterpret_cast<jbyte*>(aad_buf.data()));
        if (pt_len > 0) env->GetByteArrayRegion(plaintext, 0, pt_len, reinterpret_cast<jbyte*>(pt_buf.data()));

        std::vector<uint8_t> out(static_cast<size_t>(pt_len) + 28);
        const size_t written = milo_chacha20_poly1305_seal(
            key, nonce,
            aad_len > 0 ? aad_buf.data() : nullptr, aad_buf.size(),
            pt_buf.data(), pt_buf.size(),
            out.data()
        );
        jni_secure_zero(key, sizeof(key));
        jni_secure_zero(pt_buf.data(), pt_buf.size());
        if (written == 0) return nullptr;
        jbyteArray res = env->NewByteArray(static_cast<jsize>(written));
        if (res) {
            env->SetByteArrayRegion(res, 0, static_cast<jsize>(written), reinterpret_cast<const jbyte*>(out.data()));
        }
        return res;
    } catch (...) {
        jni_secure_zero(key, sizeof(key));
        return nullptr;
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeChaCha20Poly1305Open(
    JNIEnv* env,
    jobject,
    jbyteArray key32,
    jbyteArray aad,
    jbyteArray packet
) {
    if (!key32 || !packet) return nullptr;
    if (env->GetArrayLength(key32) != 32) return nullptr;
    const jsize pkt_len = env->GetArrayLength(packet);
    if (pkt_len < 28) return nullptr;

    uint8_t key[32];
    env->GetByteArrayRegion(key32, 0, 32, reinterpret_cast<jbyte*>(key));
    try {
        const jsize aad_len = aad ? env->GetArrayLength(aad) : 0;
        std::vector<uint8_t> aad_buf(static_cast<size_t>(aad_len));
        std::vector<uint8_t> pkt_buf(static_cast<size_t>(pkt_len));
        if (aad_len > 0) env->GetByteArrayRegion(aad, 0, aad_len, reinterpret_cast<jbyte*>(aad_buf.data()));
        env->GetByteArrayRegion(packet, 0, pkt_len, reinterpret_cast<jbyte*>(pkt_buf.data()));

        std::vector<uint8_t> plain(static_cast<size_t>(pkt_len - 28));
        const int64_t dec_len = milo_chacha20_poly1305_open(
            key,
            aad_len > 0 ? aad_buf.data() : nullptr, aad_buf.size(),
            pkt_buf.data(), pkt_buf.size(),
            plain.data()
        );
        jni_secure_zero(key, sizeof(key));
        if (dec_len < 0) return nullptr;
        jbyteArray res = env->NewByteArray(static_cast<jsize>(dec_len));
        if (res && dec_len > 0) {
            env->SetByteArrayRegion(res, 0, static_cast<jsize>(dec_len), reinterpret_cast<const jbyte*>(plain.data()));
        }
        jni_secure_zero(plain.data(), plain.size());
        return res;
    } catch (...) {
        jni_secure_zero(key, sizeof(key));
        return nullptr;
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeX25519PublicKey(
    JNIEnv* env,
    jobject,
    jbyteArray priv32
) {
    if (!priv32 || env->GetArrayLength(priv32) != 32) return nullptr;
    uint8_t priv[32], pub[32];
    env->GetByteArrayRegion(priv32, 0, 32, reinterpret_cast<jbyte*>(priv));
    milo_x25519_public_key(priv, pub);
    jni_secure_zero(priv, sizeof(priv));
    jbyteArray res = env->NewByteArray(32);
    if (res) {
        env->SetByteArrayRegion(res, 0, 32, reinterpret_cast<const jbyte*>(pub));
    }
    return res;
}

JNIEXPORT jbyteArray JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeX25519SharedSecret(
    JNIEnv* env,
    jobject,
    jbyteArray priv32,
    jbyteArray peer_pub32
) {
    if (!priv32 || !peer_pub32) return nullptr;
    if (env->GetArrayLength(priv32) != 32 || env->GetArrayLength(peer_pub32) != 32) return nullptr;
    uint8_t priv[32], peer[32], shared[32];
    env->GetByteArrayRegion(priv32, 0, 32, reinterpret_cast<jbyte*>(priv));
    env->GetByteArrayRegion(peer_pub32, 0, 32, reinterpret_cast<jbyte*>(peer));
    const bool ok = milo_x25519_shared_secret(priv, peer, shared);
    jni_secure_zero(priv, sizeof(priv));
    if (!ok) return nullptr;
    jbyteArray res = env->NewByteArray(32);
    if (res) {
        env->SetByteArrayRegion(res, 0, 32, reinterpret_cast<const jbyte*>(shared));
    }
    jni_secure_zero(shared, sizeof(shared));
    return res;
}

JNIEXPORT jbyteArray JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeDeriveDirectionalSession(
    JNIEnv* env,
    jobject,
    jbyteArray raw_shared32,
    jbyteArray client_pub32,
    jbyteArray host_pub32,
    jbyteArray server_id
) {
    if (!raw_shared32 || !client_pub32 || !host_pub32) return nullptr;
    if (env->GetArrayLength(raw_shared32) != 32 ||
        env->GetArrayLength(client_pub32) != 32 ||
        env->GetArrayLength(host_pub32) != 32) {
        return nullptr;
    }
    uint8_t shared[32], cli[32], host[32];
    env->GetByteArrayRegion(raw_shared32, 0, 32, reinterpret_cast<jbyte*>(shared));
    env->GetByteArrayRegion(client_pub32, 0, 32, reinterpret_cast<jbyte*>(cli));
    env->GetByteArrayRegion(host_pub32, 0, 32, reinterpret_cast<jbyte*>(host));
    try {
        const jsize sid_len = server_id ? env->GetArrayLength(server_id) : 0;
        std::vector<uint8_t> sid_buf(static_cast<size_t>(sid_len));
        if (sid_len > 0) {
            env->GetByteArrayRegion(server_id, 0, sid_len, reinterpret_cast<jbyte*>(sid_buf.data()));
        }

        uint8_t out[68]; // c2s(32) || s2c(32) || safety_le32(4)
        uint32_t safety_code = 0;
        milo_derive_directional_session(
            shared, cli, host,
            sid_len > 0 ? sid_buf.data() : nullptr, sid_buf.size(),
            out, out + 32, &safety_code
        );
        out[64] = static_cast<uint8_t>(safety_code & 0xFFU);
        out[65] = static_cast<uint8_t>((safety_code >> 8) & 0xFFU);
        out[66] = static_cast<uint8_t>((safety_code >> 16) & 0xFFU);
        out[67] = static_cast<uint8_t>((safety_code >> 24) & 0xFFU);
        jni_secure_zero(shared, sizeof(shared));

        jbyteArray res = env->NewByteArray(68);
        if (res) {
            env->SetByteArrayRegion(res, 0, 68, reinterpret_cast<const jbyte*>(out));
        }
        jni_secure_zero(out, 64);
        return res;
    } catch (...) {
        jni_secure_zero(shared, sizeof(shared));
        return nullptr;
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeSessionSealCounter(
    JNIEnv* env,
    jobject,
    jbyteArray key32,
    jint direction,
    jlong seq,
    jbyteArray plaintext
) {
    if (!key32 || !plaintext || seq == 0) return nullptr;
    if (env->GetArrayLength(key32) != 32) return nullptr;
    constexpr jsize kMaxSealPlaintextBytes = 64 * 1024 * 1024;
    const jsize pt_len = env->GetArrayLength(plaintext);
    if (pt_len < 0 || pt_len > kMaxSealPlaintextBytes) return nullptr;
    uint8_t key[32];
    env->GetByteArrayRegion(key32, 0, 32, reinterpret_cast<jbyte*>(key));
    try {
        std::vector<uint8_t> pt_buf(static_cast<size_t>(pt_len));
        if (pt_len > 0) {
            env->GetByteArrayRegion(plaintext, 0, pt_len, reinterpret_cast<jbyte*>(pt_buf.data()));
        }

        std::vector<uint8_t> out(static_cast<size_t>(pt_len) + 24);
        const size_t written = milo_session_seal_counter(
            key,
            static_cast<uint8_t>(direction & 0xFF),
            static_cast<uint64_t>(seq),
            pt_buf.data(), pt_buf.size(),
            out.data()
        );
        jni_secure_zero(key, sizeof(key));
        jni_secure_zero(pt_buf.data(), pt_buf.size());
        if (written == 0) return nullptr;

        jbyteArray res = env->NewByteArray(static_cast<jsize>(written));
        if (res) {
            env->SetByteArrayRegion(res, 0, static_cast<jsize>(written), reinterpret_cast<const jbyte*>(out.data()));
        }
        return res;
    } catch (...) {
        jni_secure_zero(key, sizeof(key));
        return nullptr;
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeSessionOpenCounter(
    JNIEnv* env,
    jobject,
    jbyteArray key32,
    jint direction,
    jlongArray replay_state2,
    jbyteArray packet
) {
    if (!key32 || !packet) return nullptr;
    if (env->GetArrayLength(key32) != 32) return nullptr;
    const jsize pkt_len = env->GetArrayLength(packet);
    if (pkt_len < 24) return nullptr;

    uint8_t key[32];
    env->GetByteArrayRegion(key32, 0, 32, reinterpret_cast<jbyte*>(key));
    try {
        std::vector<uint8_t> pkt_buf(static_cast<size_t>(pkt_len));
        env->GetByteArrayRegion(packet, 0, pkt_len, reinterpret_cast<jbyte*>(pkt_buf.data()));

        uint64_t max_seq = 0;
        uint64_t window_bitmap = 0;
        const bool has_state = replay_state2 && env->GetArrayLength(replay_state2) >= 2;
        if (has_state) {
            jlong state_vals[2] = {0, 0};
            env->GetLongArrayRegion(replay_state2, 0, 2, state_vals);
            max_seq = static_cast<uint64_t>(state_vals[0]);
            window_bitmap = static_cast<uint64_t>(state_vals[1]);
        }

        std::vector<uint8_t> plain(static_cast<size_t>(pkt_len - 24));
        const int64_t dec_len = milo_session_open_counter(
            key,
            static_cast<uint8_t>(direction & 0xFF),
            has_state ? &max_seq : nullptr,
            has_state ? &window_bitmap : nullptr,
            pkt_buf.data(), pkt_buf.size(),
            plain.data()
        );
        jni_secure_zero(key, sizeof(key));
        if (dec_len < 0) return nullptr;

        if (has_state) {
            jlong updated[2] = {static_cast<jlong>(max_seq), static_cast<jlong>(window_bitmap)};
            env->SetLongArrayRegion(replay_state2, 0, 2, updated);
        }
        jbyteArray res = env->NewByteArray(static_cast<jsize>(dec_len));
        if (res && dec_len > 0) {
            env->SetByteArrayRegion(res, 0, static_cast<jsize>(dec_len), reinterpret_cast<const jbyte*>(plain.data()));
        }
        jni_secure_zero(plain.data(), plain.size());
        return res;
    } catch (...) {
        jni_secure_zero(key, sizeof(key));
        return nullptr;
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_nexusai_app_core_NativePhysicsEngine_nativeQrEncode(
    JNIEnv* env,
    jobject,
    jbyteArray data
) {
    if (!data) return nullptr;
    const jsize len = env->GetArrayLength(data);
    if (len <= 0 || len > 858) return nullptr;
    uint8_t buf[858];
    env->GetByteArrayRegion(data, 0, len, reinterpret_cast<jbyte*>(buf));

    uint8_t modules[9409];
    const int32_t size = milo_qr_encode(buf, static_cast<size_t>(len), modules, sizeof(modules));
    if (size <= 0) return nullptr;

    const jsize total = static_cast<jsize>(size * size);
    jbyteArray res = env->NewByteArray(1 + total);
    if (res) {
        const jbyte size_b = static_cast<jbyte>(size);
        env->SetByteArrayRegion(res, 0, 1, &size_b);
        env->SetByteArrayRegion(res, 1, total, reinterpret_cast<const jbyte*>(modules));
    }
    return res;
}

} // extern "C"
