package com.nexusai.app.core

import android.graphics.Bitmap
import android.view.Choreographer
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class SpringState(
    val position: Float,
    val velocity: Float,
)

data class PullDotState(
    val dampedOffsetPx: Float,
    val dotSpread: Float,
    val centerScale: Float,
)

data class SegmentedPillState(
    val leftPx: Float,
    val widthPx: Float,
)

data class ParallaxStackState(
    val underTxPx: Float,
    val overTxPx: Float,
    val scrimAlpha: Float,
    val shadowAlpha: Float,
)

data class DirectionalSessionKeys(
    val c2sKey: ByteArray,
    val s2cKey: ByteArray,
    val safetyCode: Int,
) {
    val safetyLabel: String
        get() = String.format(java.util.Locale.US, "%03d-%03d", (safetyCode / 1000) % 1000, safetyCode % 1000)
}

class CounterReplayWindow {
    internal val state = LongArray(2)
}

data class QRMatrix(
    val size: Int,
    val modules: ByteArray,
)

/**
 * Zero-allocation C++20 NDK physics & search bridge with pure-Kotlin fallback for JVM unit tests.
 */
object NativePhysicsEngine {

    const val DIR_CLIENT_TO_SERVER = 1
    const val DIR_SERVER_TO_CLIENT = 2

    val isNativeLoaded: Boolean = try {
        System.loadLibrary("uiphysics")
        true
    } catch (_: Throwable) {
        false
    }

    private external fun nativeStepSpring(
        currentPos: Float,
        targetPos: Float,
        currentVel: Float,
        stiffness: Float,
        dampingRatio: Float,
        dtSec: Float,
    ): Long

    private external fun nativeComputePullDots(
        pullPx: Float,
        thresholdPx: Float,
    ): Long

    private external fun nativeResolveDockSlot(
        fingerX: Float,
        fingerY: Float,
        dockLeft: Float,
        dockTop: Float,
        dockRight: Float,
        dockBottom: Float,
        currentCount: Int,
        maxCount: Int,
    ): Int

    private external fun nativeFuzzyScore(
        query: String,
        candidate: String,
    ): Int

    private external fun nativeComputeSegmentedPill(
        progress: Float,
        trackWidthPx: Float,
        padPx: Float,
        tabCount: Int,
    ): Long

    private external fun nativeComputeParallaxStack(
        progress: Float,
        widthPx: Float,
        isDark: Boolean,
    ): Long

    private external fun nativePackVoiceWave8(
        phaseRad: Float,
        energy: Float,
    ): Long

    private external fun nativeRankBotConversation(
        isPinned: Boolean,
        stateCode: Int,
        unreadCount: Int,
        queuedCount: Int,
        orderSeq: Int,
    ): Int

    private external fun nativeProgressiveBlurScrim(
        bitmap: Bitmap,
        visibleHeight: Int,
        baseColor: Int,
        maxRadiusPx: Float,
        isDark: Boolean,
    ): Boolean

    private external fun nativeEstimateTokens(utf8: ByteArray): Int

    private external fun nativeFnv1a64(data: ByteArray): Long

    private external fun nativeHkdfSha256(ikm: ByteArray, salt: ByteArray?, info: ByteArray): ByteArray?

    private external fun nativeChaCha20Poly1305Seal(
        key32: ByteArray,
        nonce12: ByteArray,
        aad: ByteArray?,
        plaintext: ByteArray,
    ): ByteArray?

    private external fun nativeChaCha20Poly1305Open(
        key32: ByteArray,
        aad: ByteArray?,
        packet: ByteArray,
    ): ByteArray?

    private external fun nativeX25519PublicKey(priv32: ByteArray): ByteArray?

    private external fun nativeX25519SharedSecret(
        priv32: ByteArray,
        peerPub32: ByteArray,
    ): ByteArray?

    private external fun nativeDeriveDirectionalSession(
        rawShared32: ByteArray,
        clientPub32: ByteArray,
        hostPub32: ByteArray,
        serverId: ByteArray?,
    ): ByteArray?

    private external fun nativeSessionSealCounter(
        key32: ByteArray,
        direction: Int,
        seq: Long,
        plaintext: ByteArray,
    ): ByteArray?

    private external fun nativeSessionOpenCounter(
        key32: ByteArray,
        direction: Int,
        replayState2: LongArray?,
        packet: ByteArray,
    ): ByteArray?

    private external fun nativeQrEncode(data: ByteArray): ByteArray?

    /** Zero-allocation packed spring step for 120Hz Choreographer animation loops (upper 32b = pos, lower 32b = vel). */
    fun stepSpringPacked(
        currentPos: Float,
        targetPos: Float,
        currentVel: Float,
        stiffness: Float = 380f,
        dampingRatio: Float = 0.88f,
        dtSec: Float,
    ): Long {
        if (isNativeLoaded) {
            return nativeStepSpring(
                currentPos,
                targetPos,
                currentVel,
                stiffness,
                dampingRatio,
                dtSec,
            )
        }
        val fb = stepSpringFallback(currentPos, targetPos, currentVel, stiffness, dampingRatio, dtSec)
        return (fb.position.toRawBits().toLong() shl 32) or (fb.velocity.toRawBits().toLong() and 0xFFFFFFFFL)
    }

    fun stepSpring(
        currentPos: Float,
        targetPos: Float,
        currentVel: Float,
        stiffness: Float = 380f,
        dampingRatio: Float = 0.88f,
        dtSec: Float,
    ): SpringState {
        if (isNativeLoaded) {
            val packed = nativeStepSpring(
                currentPos,
                targetPos,
                currentVel,
                stiffness,
                dampingRatio,
                dtSec,
            )
            val pos = Float.fromBits((packed ushr 32).toInt())
            val vel = Float.fromBits((packed and 0xFFFFFFFFL).toInt())
            return SpringState(pos, vel)
        }
        return stepSpringFallback(currentPos, targetPos, currentVel, stiffness, dampingRatio, dtSec)
    }

    fun computePullDots(pullPx: Float, thresholdPx: Float): PullDotState {
        if (isNativeLoaded) {
            val packed = nativeComputePullDots(pullPx, thresholdPx)
            val offset = Float.fromBits((packed ushr 32).toInt())
            val spread = ((packed ushr 16) and 0xFFFFL).toFloat() / 10000f
            val scale = (packed and 0xFFFFL).toFloat() / 10000f
            return PullDotState(offset, spread, scale)
        }
        return computePullDotsFallback(pullPx, thresholdPx)
    }

    fun resolveDockSlot(
        fingerX: Float,
        fingerY: Float,
        dockLeft: Float,
        dockTop: Float,
        dockRight: Float,
        dockBottom: Float,
        currentCount: Int,
        maxCount: Int,
    ): Int {
        if (isNativeLoaded) {
            return nativeResolveDockSlot(
                fingerX,
                fingerY,
                dockLeft,
                dockTop,
                dockRight,
                dockBottom,
                currentCount,
                maxCount,
            )
        }
        return resolveDockSlotFallback(
            fingerX,
            fingerY,
            dockLeft,
            dockTop,
            dockRight,
            dockBottom,
            currentCount,
            maxCount,
        )
    }

    fun fuzzyScore(query: String, candidate: String): Int {
        if (isNativeLoaded) {
            return nativeFuzzyScore(query, candidate)
        }
        return fuzzyScoreFallback(query, candidate)
    }

    fun computeSegmentedPill(
        progress: Float,
        trackWidthPx: Float,
        padPx: Float,
        tabCount: Int = 2,
    ): SegmentedPillState {
        val packed = computeSegmentedPillPacked(progress, trackWidthPx, padPx, tabCount)
        return SegmentedPillState(unpackPillLeft(packed), unpackPillWidth(packed))
    }

    /** Zero-allocation packed variant for 120Hz Canvas draw loops: high 32 = leftPx bits, low 32 = widthPx bits. */
    fun computeSegmentedPillPacked(
        progress: Float,
        trackWidthPx: Float,
        padPx: Float,
        tabCount: Int = 2,
    ): Long {
        if (isNativeLoaded) {
            return nativeComputeSegmentedPill(progress, trackWidthPx, padPx, tabCount)
        }
        val safeTabs = max(tabCount, 1)
        val safePad = max(padPx, 0f)
        val innerW = max(trackWidthPx - 2f * safePad, safeTabs.toFloat())
        val cellW = innerW / safeTabs.toFloat()
        val clamped = progress.coerceIn(0f, (safeTabs - 1).toFloat())
        val baseIdx = floor(clamped)
        val frac = clamped - baseIdx
        val stretch = sin(PI.toFloat() * frac)
        val extraW = cellW * 0.24f * stretch
        val pillW = cellW + extraW
        val rawLeft = safePad + clamped * cellW - extraW * 0.5f
        val maxLeft = safePad + max(0f, innerW - pillW)
        val pillLeft = rawLeft.coerceIn(safePad, maxLeft)
        return (pillLeft.toRawBits().toLong() shl 32) or (pillW.toRawBits().toLong() and 0xFFFFFFFFL)
    }

    fun unpackPillLeft(packed: Long): Float = Float.fromBits((packed ushr 32).toInt())

    fun unpackPillWidth(packed: Long): Float = Float.fromBits((packed and 0xFFFFFFFFL).toInt())

    fun computeParallaxStack(
        progress: Float,
        widthPx: Float,
        isDark: Boolean,
    ): ParallaxStackState {
        val safeW = max(widthPx, 1f)
        val packed = computeParallaxStackPacked(progress, safeW, isDark)
        return ParallaxStackState(
            underTxPx = unpackParallaxUnderTx(packed, safeW),
            overTxPx = unpackParallaxOverTx(packed),
            scrimAlpha = unpackParallaxScrimAlpha(packed),
            shadowAlpha = unpackParallaxShadowAlpha(packed),
        )
    }

    /** Zero-allocation packed variant for 120Hz push/pop & predictive back frames. */
    fun computeParallaxStackPacked(
        progress: Float,
        widthPx: Float,
        isDark: Boolean,
    ): Long {
        val safeW = max(widthPx, 1f)
        if (isNativeLoaded) {
            return nativeComputeParallaxStack(progress, safeW, isDark)
        }
        val p = progress.coerceIn(0f, 1f)
        val overTx = safeW * (1f - p)
        val scrim = (if (isDark) 0.30f else 0.09f) * p
        val shadow = ((1f - p) * 1.4f).coerceIn(0f, 1f) * (p * 6f).coerceIn(0f, 1f)
        val overBits = overTx.toRawBits().toLong() and 0xFFFFFFFFL
        val scrimQ = (scrim * 10000f).roundToInt().toLong() and 0xFFFFL
        val shadowQ = (shadow * 10000f).roundToInt().toLong() and 0xFFFFL
        return (overBits shl 32) or (scrimQ shl 16) or shadowQ
    }

    fun unpackParallaxOverTx(packed: Long): Float = Float.fromBits((packed ushr 32).toInt())

    fun unpackParallaxUnderTx(packed: Long, widthPx: Float): Float =
        -0.28f * (max(widthPx, 1f) - unpackParallaxOverTx(packed))

    fun unpackParallaxScrimAlpha(packed: Long): Float =
        ((packed ushr 16) and 0xFFFFL).toFloat() / 10000f

    fun unpackParallaxShadowAlpha(packed: Long): Float =
        (packed and 0xFFFFL).toFloat() / 10000f

    fun packVoiceWave8(phaseRad: Float, energy: Float): Long {
        if (isNativeLoaded) {
            return nativePackVoiceWave8(phaseRad, energy)
        }
        return packVoiceWave8Fallback(phaseRad, energy)
    }

    fun unpackVoiceBarFraction(packed: Long, index: Int): Float {
        val clampedIdx = index.coerceIn(0, 7)
        val byteVal = ((packed ushr (clampedIdx * 8)) and 0xFFL).toInt()
        return (byteVal / 255f).coerceIn(0f, 1f)
    }

    fun rankBotConversation(
        isPinned: Boolean,
        stateCode: Int,
        unreadCount: Int,
        queuedCount: Int,
        orderSeq: Int,
    ): Int {
        if (isNativeLoaded) {
            return nativeRankBotConversation(isPinned, stateCode, unreadCount, queuedCount, orderSeq)
        }
        return rankBotConversationFallback(isPinned, stateCode, unreadCount, queuedCount, orderSeq)
    }

    fun progressiveBlurScrim(
        bitmap: Bitmap,
        visibleHeight: Int,
        baseColor: Int,
        maxRadiusPx: Float,
        isDark: Boolean,
    ): Boolean {
        if (isNativeLoaded && bitmap.config == Bitmap.Config.ARGB_8888) {
            if (nativeProgressiveBlurScrim(bitmap, visibleHeight, baseColor, maxRadiusPx, isDark)) {
                return true
            }
        }
        val w = bitmap.width
        val totalH = bitmap.height
        if (w <= 0 || totalH <= 0 || w > 16384 || totalH > 16384 || w.toLong() * totalH.toLong() > 16_777_216L) return false
        val pixels = IntArray(w * totalH)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, totalH)
        if (!progressiveBlurPixelsFallback(pixels, w, totalH, visibleHeight, baseColor, maxRadiusPx, isDark)) {
            return false
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, totalH)
        return true
    }

    internal fun stepSpringFallback(
        currentPos: Float,
        targetPos: Float,
        currentVel: Float,
        stiffness: Float,
        dampingRatio: Float,
        dtSec: Float,
    ): SpringState {
        val safeTarget = if (targetPos.isFinite()) targetPos else 0f
        var pos = if (currentPos.isFinite()) currentPos else safeTarget
        var vel = if (currentVel.isFinite()) currentVel else 0f
        val safeDtRaw = if (dtSec.isFinite()) dtSec else 0f
        val clampedDt = safeDtRaw.coerceIn(0.0001f, 0.033f)
        val safeStiffness = max(if (stiffness.isFinite()) stiffness else 300f, 1f)
        val safeDamping = max(if (dampingRatio.isFinite()) dampingRatio else 0.85f, 0.05f)
        val dampingCoeff = 2f * safeDamping * sqrt(safeStiffness)
        val subSteps = 4
        val h = clampedDt / subSteps

        repeat(subSteps) {
            val displacement = pos - safeTarget
            val accel = -safeStiffness * displacement - dampingCoeff * vel
            vel += accel * h
            pos += vel * h
        }
        if (!pos.isFinite() || !vel.isFinite() || (abs(pos - safeTarget) < 0.05f && abs(vel) < 0.5f)) {
            pos = safeTarget
            vel = 0f
        }
        return SpringState(pos, vel)
    }

    internal fun computePullDotsFallback(pullPx: Float, thresholdPx: Float): PullDotState {
        val safeThresh = max(thresholdPx, 1f)
        val clampedPull = max(pullPx, 0f)
        val ratio = clampedPull / safeThresh
        val damped = safeThresh * (1.35f * ratio) / (1f + 0.52f * ratio)
        val spread = ((ratio - 0.22f) / 0.78f).coerceIn(0f, 1f)
        var scale = 0.35f + 0.80f * ratio.coerceIn(0f, 1f)
        if (ratio > 1f) {
            scale = max(0.95f, 1.15f - 0.20f * (ratio - 1f).coerceIn(0f, 1f))
        }
        return PullDotState(damped, spread, scale)
    }

    internal fun resolveDockSlotFallback(
        fingerX: Float,
        fingerY: Float,
        dockLeft: Float,
        dockTop: Float,
        dockRight: Float,
        dockBottom: Float,
        currentCount: Int,
        maxCount: Int,
    ): Int {
        if (!fingerX.isFinite() || !fingerY.isFinite() ||
            !dockLeft.isFinite() || !dockTop.isFinite() ||
            !dockRight.isFinite() || !dockBottom.isFinite()
        ) {
            return -1
        }
        val dockWidth = max(dockRight - dockLeft, 1f)
        val dockHeight = max(dockBottom - dockTop, 1f)
        val verticalMagnet = dockHeight * 0.95f
        val horizontalMagnet = 28f

        if (fingerY < dockTop - verticalMagnet || fingerY > dockBottom + verticalMagnet) {
            return -1
        }
        if (fingerX < dockLeft - horizontalMagnet || fingerX > dockRight + horizontalMagnet) {
            return -1
        }
        val safeCount = max(0, currentCount)
        if (maxCount <= 0 || safeCount >= maxCount) {
            return -2
        }
        val normalizedX = ((fingerX - dockLeft) / dockWidth).coerceIn(0f, 1f)
        val slot = floor(normalizedX.toDouble() * (safeCount.toLong() + 1L).toDouble()).toInt()
        return slot.coerceIn(0, safeCount)
    }

    internal fun fuzzyScoreFallback(query: String, candidate: String): Int {
        if (query.isEmpty()) return 100
        if (candidate.length < query.length) return -1

        var score = 0
        var qIdx = 0
        var consecutive = 0
        var lastMatch = -2

        for (cIdx in candidate.indices) {
            if (qIdx >= query.length) break
            val qc = query[qIdx].lowercaseChar()
            val cc = candidate[cIdx].lowercaseChar()
            if (qc == cc) {
                val nonAscii = cc.code > 127
                score += if (nonAscii) 16 else 12
                if (cIdx == 0) {
                    score += 24
                } else {
                    val prev = candidate[cIdx - 1]
                    val isSep = prev == ' ' || prev == '-' || prev == '_' || prev == '/' || prev == '.' || prev == ':' ||
                        prev == '·' || prev == '、' || prev == '，' || prev == '：' || prev == '#' || prev == '@'
                    if (isSep || (nonAscii && prev.code <= 127)) {
                        score += 16
                    }
                }
                if (lastMatch == cIdx - 1) {
                    consecutive += 1
                    score += (if (nonAscii) 14 else 10) * consecutive
                } else {
                    consecutive = 0
                }
                lastMatch = cIdx
                qIdx += 1
            }
        }

        if (qIdx != query.length) return -1
        return max(1, score - (candidate.length - query.length))
    }

    internal fun computeSegmentedPillFallback(
        progress: Float,
        trackWidthPx: Float,
        padPx: Float,
        tabCount: Int,
    ): SegmentedPillState {
        val safeTabs = max(tabCount, 1)
        val safePad = max(padPx, 0f)
        val innerW = max(trackWidthPx - 2f * safePad, safeTabs.toFloat())
        val cellW = innerW / safeTabs.toFloat()
        val clamped = progress.coerceIn(0f, (safeTabs - 1).toFloat())
        val baseIdx = floor(clamped)
        val frac = clamped - baseIdx
        val stretch = sin(PI.toFloat() * frac)
        val extraW = cellW * 0.24f * stretch
        val pillW = cellW + extraW
        val rawLeft = safePad + clamped * cellW - extraW * 0.5f
        val maxLeft = safePad + max(0f, innerW - pillW)
        val pillLeft = rawLeft.coerceIn(safePad, maxLeft)
        return SegmentedPillState(pillLeft, pillW)
    }

    internal fun computeParallaxStackFallback(
        progress: Float,
        widthPx: Float,
        isDark: Boolean,
    ): ParallaxStackState {
        val p = progress.coerceIn(0f, 1f)
        val w = max(widthPx, 1f)
        val overTx = w * (1f - p)
        val underTx = -0.28f * w * p
        val scrim = (if (isDark) 0.30f else 0.09f) * p
        val shadow = ((1f - p) * 1.4f).coerceIn(0f, 1f) * (p * 6f).coerceIn(0f, 1f)
        return ParallaxStackState(underTx, overTx, scrim, shadow)
    }

    internal fun packVoiceWave8Fallback(phaseRad: Float, energy: Float): Long {
        val clampedEnergy = energy.coerceIn(0.08f, 1f)
        val window = floatArrayOf(0.48f, 0.68f, 0.88f, 1.00f, 1.00f, 0.88f, 0.68f, 0.48f)
        var packed = 0L
        for (i in 0 until 8) {
            val fi = i.toFloat()
            val h1 = sin(phaseRad * 1.00f + fi * 0.72f)
            val h2 = cos(phaseRad * 1.63f - fi * 1.05f)
            val h3 = sin(phaseRad * 2.41f + fi * 1.48f)
            val wave = 0.50f + 0.24f * h1 + 0.16f * h2 + 0.10f * h3
            val norm = (window[i] * (0.20f + 0.80f * wave) * (0.35f + 0.65f * clampedEnergy))
                .coerceIn(0.09f, 1f)
            val quantized = (norm * 255f).roundToInt().coerceIn(24, 255)
            packed = packed or ((quantized.toLong() and 0xFFL) shl (i * 8))
        }
        return packed
    }

    internal fun rankBotConversationFallback(
        isPinned: Boolean,
        stateCode: Int,
        unreadCount: Int,
        queuedCount: Int,
        orderSeq: Int,
    ): Int {
        var score = if (isPinned) 1_000_000 else 0
        score += when (stateCode) {
            4 -> 80_000
            5 -> 75_000
            3 -> 65_000
            2 -> 45_000
            1 -> 5_000
            else -> 0
        }
        score += unreadCount.coerceIn(0, 99) * 320
        score += queuedCount.coerceIn(0, 20) * 180
        score += orderSeq.coerceIn(0, 9999)
        return score
    }

    private fun smoothstep01(x: Float): Float {
        val c = x.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }

    internal fun progressiveBlurPixelsFallback(
        pixels: IntArray,
        width: Int,
        totalHeight: Int,
        visibleHeight: Int,
        baseColor: Int,
        maxRadiusPx: Float,
        isDark: Boolean,
    ): Boolean {
        if (width <= 0 || totalHeight <= 0 || pixels.size < width * totalHeight) return false
        val visH = visibleHeight.coerceIn(1, totalHeight)
        val maxRad = maxRadiusPx.coerceIn(0f, 32f)
        val baseR = ((baseColor ushr 16) and 0xFF).toFloat()
        val baseG = ((baseColor ushr 8) and 0xFF).toFloat()
        val baseB = (baseColor and 0xFF).toFloat()

        val nPix = width * totalHeight
        var bufR = FloatArray(nPix)
        var bufG = FloatArray(nPix)
        var bufB = FloatArray(nPix)
        var tmpR = FloatArray(nPix)
        var tmpG = FloatArray(nPix)
        var tmpB = FloatArray(nPix)
        val maxDim = max(width, totalHeight) + 1
        val prefR = FloatArray(maxDim)
        val prefG = FloatArray(maxDim)
        val prefB = FloatArray(maxDim)
        val radY = FloatArray(totalHeight)
        val weightY = FloatArray(totalHeight)

        val visDenom = max(1f, (visH - 1).toFloat())
        for (y in 0 until totalHeight) {
            val t = (y.toFloat() / visDenom).coerceIn(0f, 1f)
            val u = ((t - 0.30f) / 0.70f).coerceIn(0f, 1f)
            val wt = if (y < visH) (1f - smoothstep01(u)) else 0f
            weightY[y] = wt
            radY[y] = maxRad * wt
            val rowOff = y * width
            for (x in 0 until width) {
                val c = pixels[rowOff + x]
                bufR[rowOff + x] = ((c ushr 16) and 0xFF).toFloat()
                bufG[rowOff + x] = ((c ushr 8) and 0xFF).toFloat()
                bufB[rowOff + x] = (c and 0xFF).toFloat()
            }
        }

        // Two horizontal passes
        repeat(2) {
            for (y in 0 until totalHeight) {
                val rad = radY[y]
                val off = y * width
                if (rad <= 0.02f || width <= 1) {
                    System.arraycopy(bufR, off, tmpR, off, width)
                    System.arraycopy(bufG, off, tmpG, off, width)
                    System.arraycopy(bufB, off, tmpB, off, width)
                } else {
                    prefR[0] = 0f
                    prefG[0] = 0f
                    prefB[0] = 0f
                    for (x in 0 until width) {
                        prefR[x + 1] = prefR[x] + bufR[off + x]
                        prefG[x + 1] = prefG[x] + bufG[off + x]
                        prefB[x + 1] = prefB[x] + bufB[off + x]
                    }
                    val ir = floor(rad).toInt()
                    val frac = rad - ir.toFloat()
                    val denom = (2 * ir + 1).toFloat() + 2f * frac
                    val firstR = bufR[off]; val lastR = bufR[off + width - 1]
                    val firstG = bufG[off]; val lastG = bufG[off + width - 1]
                    val firstB = bufB[off]; val lastB = bufB[off + width - 1]
                    for (x in 0 until width) {
                        val left = x - ir
                        val right = x + ir
                        val cLeft = max(0, left)
                        val cRight = kotlin.math.min(width - 1, right)
                        val leftPad = if (left < 0) -left else 0
                        val rightPad = if (right >= width) right - (width - 1) else 0
                        val el = off + (left - 1).coerceIn(0, width - 1)
                        val er = off + (right + 1).coerceIn(0, width - 1)
                        val sumR = (prefR[cRight + 1] - prefR[cLeft]) + leftPad * firstR + rightPad * lastR + frac * (bufR[el] + bufR[er])
                        val sumG = (prefG[cRight + 1] - prefG[cLeft]) + leftPad * firstG + rightPad * lastG + frac * (bufG[el] + bufG[er])
                        val sumB = (prefB[cRight + 1] - prefB[cLeft]) + leftPad * firstB + rightPad * lastB + frac * (bufB[el] + bufB[er])
                        tmpR[off + x] = sumR / denom
                        tmpG[off + x] = sumG / denom
                        tmpB[off + x] = sumB / denom
                    }
                }
            }
            val sr = bufR; bufR = tmpR; tmpR = sr
            val sg = bufG; bufG = tmpG; tmpG = sg
            val sb = bufB; bufB = tmpB; tmpB = sb
        }

        // Two vertical passes
        repeat(2) {
            for (x in 0 until width) {
                if (totalHeight <= 1) {
                    if (totalHeight == 1) {
                        tmpR[x] = bufR[x]; tmpG[x] = bufG[x]; tmpB[x] = bufB[x]
                    }
                } else {
                    prefR[0] = 0f; prefG[0] = 0f; prefB[0] = 0f
                    for (y in 0 until totalHeight) {
                        val idx = y * width + x
                        prefR[y + 1] = prefR[y] + bufR[idx]
                        prefG[y + 1] = prefG[y] + bufG[idx]
                        prefB[y + 1] = prefB[y] + bufB[idx]
                    }
                    val firstR = bufR[x]; val lastR = bufR[(totalHeight - 1) * width + x]
                    val firstG = bufG[x]; val lastG = bufG[(totalHeight - 1) * width + x]
                    val firstB = bufB[x]; val lastB = bufB[(totalHeight - 1) * width + x]
                    for (y in 0 until totalHeight) {
                        val rad = radY[y]
                        val dstIdx = y * width + x
                        if (rad <= 0.02f) {
                            tmpR[dstIdx] = bufR[dstIdx]
                            tmpG[dstIdx] = bufG[dstIdx]
                            tmpB[dstIdx] = bufB[dstIdx]
                        } else {
                            val ir = floor(rad).toInt()
                            val frac = rad - ir.toFloat()
                            val denom = (2 * ir + 1).toFloat() + 2f * frac
                            val top = y - ir
                            val bottom = y + ir
                            val cTop = max(0, top)
                            val cBot = kotlin.math.min(totalHeight - 1, bottom)
                            val topPad = if (top < 0) -top else 0
                            val botPad = if (bottom >= totalHeight) bottom - (totalHeight - 1) else 0
                            val et = (top - 1).coerceIn(0, totalHeight - 1) * width + x
                            val eb = (bottom + 1).coerceIn(0, totalHeight - 1) * width + x
                            val sumR = (prefR[cBot + 1] - prefR[cTop]) + topPad * firstR + botPad * lastR + frac * (bufR[et] + bufR[eb])
                            val sumG = (prefG[cBot + 1] - prefG[cTop]) + topPad * firstG + botPad * lastG + frac * (bufG[et] + bufG[eb])
                            val sumB = (prefB[cBot + 1] - prefB[cTop]) + topPad * firstB + botPad * lastB + frac * (bufB[et] + bufB[eb])
                            tmpR[dstIdx] = sumR / denom
                            tmpG[dstIdx] = sumG / denom
                            tmpB[dstIdx] = sumB / denom
                        }
                    }
                }
            }
            val sr = bufR; bufR = tmpR; tmpR = sr
            val sg = bufG; bufG = tmpG; tmpG = sg
            val sb = bufB; bufB = tmpB; tmpB = sb
        }

        val maxTint = if (isDark) 0.46f else 0.40f
        for (y in 0 until totalHeight) {
            val rowOff = y * width
            if (y >= visH || y == visH - 1) {
                for (x in 0 until width) pixels[rowOff + x] = 0
                continue
            }
            val t = (y.toFloat() / visDenom).coerceIn(0f, 1f)
            val wt = weightY[y]
            val tintAlpha = maxTint * wt.toDouble().pow(1.65).toFloat()
            val outAFloat = if (t <= 0.68f) 1f else (1f - smoothstep01((t - 0.68f) / 0.32f))
            val outA = (outAFloat * 255f).roundToInt().coerceIn(0, 255)
            val invTint = 1f - tintAlpha
            val baseRT = baseR * tintAlpha
            val baseGT = baseG * tintAlpha
            val baseBT = baseB * tintAlpha
            for (x in 0 until width) {
                val idx = rowOff + x
                val r = (bufR[idx] * invTint + baseRT).coerceIn(0f, 255f).roundToInt()
                val g = (bufG[idx] * invTint + baseGT).coerceIn(0f, 255f).roundToInt()
                val b = (bufB[idx] * invTint + baseBT).coerceIn(0f, 255f).roundToInt()
                pixels[idx] = (outA shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return true
    }

    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (isNativeLoaded) {
            return nativeEstimateTokens(bytes)
        }
        var ascii = 0L
        var lead = 0L
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            if (u < 0x80) ascii++ else if (u >= 0xC0) lead++
        }
        val est = (ascii + 3L) / 4L + (lead * 145L + 99L) / 100L
        return est.coerceAtLeast(1L).toInt()
    }

    fun fnv1a64(data: ByteArray): Long {
        if (isNativeLoaded) {
            return nativeFnv1a64(data)
        }
        var h = -3750763034362895579L // 14695981039346656037ULL
        val prime = 1099511628211L
        for (b in data) {
            h = (h xor (b.toLong() and 0xFFL)) * prime
        }
        return h
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray): ByteArray {
        if (isNativeLoaded) {
            nativeHkdfSha256(ikm, salt, info)?.let { return it }
        }
        val useSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256Kotlin(useSalt, ikm)
        val t1 = ByteArray(info.size + 1)
        System.arraycopy(info, 0, t1, 0, info.size)
        t1[info.size] = 1
        return hmacSha256Kotlin(prk, t1)
    }

    internal const val MAX_AEAD_PLAINTEXT_BYTES = 64 * 1024 * 1024

    fun chacha20Poly1305Seal(key32: ByteArray, nonce12: ByteArray, aad: ByteArray?, plaintext: ByteArray): ByteArray? {
        if (key32.size != 32 || nonce12.size != 12) return null
        if (plaintext.size > MAX_AEAD_PLAINTEXT_BYTES || (aad != null && aad.size > MAX_AEAD_PLAINTEXT_BYTES)) return null
        if (isNativeLoaded) {
            return nativeChaCha20Poly1305Seal(key32, nonce12, aad, plaintext)
        }
        return chacha20Poly1305SealKotlin(key32, nonce12, aad ?: ByteArray(0), plaintext)
    }

    fun chacha20Poly1305Open(key32: ByteArray, aad: ByteArray?, packet: ByteArray): ByteArray? {
        if (key32.size != 32 || packet.size < 28) return null
        if (isNativeLoaded) {
            return nativeChaCha20Poly1305Open(key32, aad, packet)
        }
        return chacha20Poly1305OpenKotlin(key32, aad ?: ByteArray(0), packet)
    }

    private fun hmacSha256Kotlin(key: ByteArray, msg: ByteArray): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(msg)
    }

    private fun loadLe32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun storeLe32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
        b[off + 2] = ((v ushr 16) and 0xFF).toByte()
        b[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private fun rotl(v: Int, n: Int): Int = (v shl n) or (v ushr (32 - n))

    private fun qr(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = rotl(s[d] xor s[a], 16)
        s[c] += s[d]; s[b] = rotl(s[b] xor s[c], 12)
        s[a] += s[b]; s[d] = rotl(s[d] xor s[a], 8)
        s[c] += s[d]; s[b] = rotl(s[b] xor s[c], 7)
    }

    private fun chachaBlockKotlin(key: ByteArray, counter: Int, nonce: ByteArray): ByteArray {
        val state = IntArray(16)
        state[0] = 0x61707865
        state[1] = 0x3320646e
        state[2] = 0x79622d32
        state[3] = 0x6b206574
        for (i in 0 until 8) state[4 + i] = loadLe32(key, i * 4)
        state[12] = counter
        state[13] = loadLe32(nonce, 0)
        state[14] = loadLe32(nonce, 4)
        state[15] = loadLe32(nonce, 8)
        val w = state.copyOf()
        repeat(10) {
            qr(w, 0, 4, 8, 12); qr(w, 1, 5, 9, 13); qr(w, 2, 6, 10, 14); qr(w, 3, 7, 11, 15)
            qr(w, 0, 5, 10, 15); qr(w, 1, 6, 11, 12); qr(w, 2, 7, 8, 13); qr(w, 3, 4, 9, 14)
        }
        val out = ByteArray(64)
        for (i in 0 until 16) storeLe32(out, i * 4, w[i] + state[i])
        return out
    }

    private fun chachaXorKotlin(src: ByteArray, key: ByteArray, nonce: ByteArray, initialCounter: Int): ByteArray {
        val dst = ByteArray(src.size)
        var counter = initialCounter
        var off = 0
        while (off < src.size) {
            val blk = chachaBlockKotlin(key, counter++, nonce)
            val n = kotlin.math.min(64, src.size - off)
            for (i in 0 until n) {
                dst[off + i] = (src[off + i].toInt() xor blk[i].toInt()).toByte()
            }
            off += n
        }
        return dst
    }

    private fun poly1305TagKotlin(otk: ByteArray, aad: ByteArray, ct: ByteArray): ByteArray {
        val r0 = loadLe32(otk, 0).toLong() and 0x0fffffffL
        val r1 = loadLe32(otk, 4).toLong() and 0x0ffffffcL
        val r2 = loadLe32(otk, 8).toLong() and 0x0ffffffcL
        val r3 = loadLe32(otk, 12).toLong() and 0x0ffffffcL

        val t0 = r0 and 0x03ffffffL
        val t1 = ((r0 ushr 26) or (r1 shl 6)) and 0x03ffffffL
        val t2 = ((r1 ushr 20) or (r2 shl 12)) and 0x03ffffffL
        val t3 = ((r2 ushr 14) or (r3 shl 18)) and 0x03ffffffL
        val t4 = (r3 ushr 8) and 0x000fffffL

        val s1 = t1 * 5L; val s2 = t2 * 5L; val s3 = t3 * 5L; val s4 = t4 * 5L
        var h0 = 0L; var h1 = 0L; var h2 = 0L; var h3 = 0L; var h4 = 0L

        fun consume(blk: ByteArray) {
            val m0 = loadLe32(blk, 0).toLong() and 0xffffffffL
            val m1 = loadLe32(blk, 4).toLong() and 0xffffffffL
            val m2 = loadLe32(blk, 8).toLong() and 0xffffffffL
            val m3 = loadLe32(blk, 12).toLong() and 0xffffffffL

            h0 += m0 and 0x03ffffffL
            h1 += ((m0 ushr 26) or (m1 shl 6)) and 0x03ffffffL
            h2 += ((m1 ushr 20) or (m2 shl 12)) and 0x03ffffffL
            h3 += ((m2 ushr 14) or (m3 shl 18)) and 0x03ffffffL
            h4 += (m3 ushr 8) or (1L shl 24)

            val d0 = h0 * t0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1
            var d1 = h0 * t1 + h1 * t0 + h2 * s4 + h3 * s3 + h4 * s2
            var d2 = h0 * t2 + h1 * t1 + h2 * t0 + h3 * s4 + h4 * s3
            var d3 = h0 * t3 + h1 * t2 + h2 * t1 + h3 * t0 + h4 * s4
            var d4 = h0 * t4 + h1 * t3 + h2 * t2 + h3 * t1 + h4 * t0

            var c = d0 ushr 26; h0 = d0 and 0x03ffffffL; d1 += c
            c = d1 ushr 26; h1 = d1 and 0x03ffffffL; d2 += c
            c = d2 ushr 26; h2 = d2 and 0x03ffffffL; d3 += c
            c = d3 ushr 26; h3 = d3 and 0x03ffffffL; d4 += c
            c = d4 ushr 26; h4 = d4 and 0x03ffffffL; h0 += c * 5L
            c = h0 ushr 26; h0 = h0 and 0x03ffffffL; h1 += c
        }

        fun processPadded(data: ByteArray) {
            var off = 0
            while (off < data.size) {
                val blk = ByteArray(16)
                val take = kotlin.math.min(16, data.size - off)
                System.arraycopy(data, off, blk, 0, take)
                consume(blk)
                off += 16
            }
        }

        processPadded(aad)
        processPadded(ct)

        val lens = ByteArray(16)
        storeLe32(lens, 0, aad.size); storeLe32(lens, 4, 0)
        storeLe32(lens, 8, ct.size); storeLe32(lens, 12, 0)
        consume(lens)

        var c = h1 ushr 26; h1 = h1 and 0x03ffffffL; h2 += c
        c = h2 ushr 26; h2 = h2 and 0x03ffffffL; h3 += c
        c = h3 ushr 26; h3 = h3 and 0x03ffffffL; h4 += c
        c = h4 ushr 26; h4 = h4 and 0x03ffffffL; h0 += c * 5L
        c = h0 ushr 26; h0 = h0 and 0x03ffffffL; h1 += c

        var g0 = h0 + 5L
        c = g0 ushr 26; g0 = g0 and 0x03ffffffL
        var g1 = h1 + c
        c = g1 ushr 26; g1 = g1 and 0x03ffffffL
        var g2 = h2 + c
        c = g2 ushr 26; g2 = g2 and 0x03ffffffL
        var g3 = h3 + c
        c = g3 ushr 26; g3 = g3 and 0x03ffffffL
        var g4 = h4 + c - (1L shl 26)

        val mask = ((g4 ushr 31) and 1L) - 1L
        val invMask = mask.inv()
        h0 = (h0 and invMask) or (g0 and mask)
        h1 = (h1 and invMask) or (g1 and mask)
        h2 = (h2 and invMask) or (g2 and mask)
        h3 = (h3 and invMask) or (g3 and mask)
        h4 = (h4 and invMask) or (g4 and mask)

        val f0 = ((h0 or (h1 shl 26)) and 0xffffffffL) + (loadLe32(otk, 16).toLong() and 0xffffffffL)
        val f1 = (((h1 ushr 6) or (h2 shl 20)) and 0xffffffffL) + (loadLe32(otk, 20).toLong() and 0xffffffffL) + (f0 ushr 32)
        val f2 = (((h2 ushr 12) or (h3 shl 14)) and 0xffffffffL) + (loadLe32(otk, 24).toLong() and 0xffffffffL) + (f1 ushr 32)
        val f3 = (((h3 ushr 18) or (h4 shl 8)) and 0xffffffffL) + (loadLe32(otk, 28).toLong() and 0xffffffffL) + (f2 ushr 32)

        val tag = ByteArray(16)
        storeLe32(tag, 0, f0.toInt())
        storeLe32(tag, 4, f1.toInt())
        storeLe32(tag, 8, f2.toInt())
        storeLe32(tag, 12, f3.toInt())
        return tag
    }

    private fun chacha20Poly1305SealKotlin(key: ByteArray, nonce: ByteArray, aad: ByteArray, pt: ByteArray): ByteArray {
        val otk = chachaBlockKotlin(key, 0, nonce)
        val ct = chachaXorKotlin(pt, key, nonce, 1)
        val tag = poly1305TagKotlin(otk, aad, ct)
        val out = ByteArray(12 + ct.size + 16)
        System.arraycopy(nonce, 0, out, 0, 12)
        System.arraycopy(ct, 0, out, 12, ct.size)
        System.arraycopy(tag, 0, out, 12 + ct.size, 16)
        return out
    }

    private fun chacha20Poly1305OpenKotlin(key: ByteArray, aad: ByteArray, pkt: ByteArray): ByteArray? {
        if (pkt.size < 28) return null
        val nonce = pkt.copyOfRange(0, 12)
        val ct = pkt.copyOfRange(12, pkt.size - 16)
        val recvTag = pkt.copyOfRange(pkt.size - 16, pkt.size)
        val otk = chachaBlockKotlin(key, 0, nonce)
        val expTag = poly1305TagKotlin(otk, aad, ct)
        val diff = run {
            var d = 0
            for (i in 0 until 16) {
                d = d or (expTag[i].toInt() xor recvTag[i].toInt())
            }
            d
        }
        if (diff != 0) return null
        return chachaXorKotlin(ct, key, nonce, 1)
    }

    fun x25519PublicKey(priv32: ByteArray): ByteArray? {
        if (priv32.size != 32) return null
        if (isNativeLoaded) {
            nativeX25519PublicKey(priv32)?.let { return it }
        }
        val base = ByteArray(32).apply { this[0] = 9 }
        return scalarMult25519Kotlin(priv32, base)
    }

    fun x25519SharedSecret(priv32: ByteArray, peerPub32: ByteArray): ByteArray? {
        if (priv32.size != 32 || peerPub32.size != 32) return null
        val sec = if (isNativeLoaded) {
            nativeX25519SharedSecret(priv32, peerPub32)
        } else {
            scalarMult25519Kotlin(priv32, peerPub32)
        } ?: return null
        var acc = 0
        for (b in sec) acc = acc or (b.toInt() and 0xFF)
        return if (acc == 0) null else sec
    }

    private fun feCarryKotlin(o: LongArray) {
        for (i in 0 until 16) {
            o[i] += 1L shl 16
            val c = o[i] shr 16
            if (i < 15) {
                o[i + 1] += c - 1L
            } else {
                o[0] += (c - 1L) * 38L
            }
            o[i] -= c shl 16
        }
    }

    private fun feSelKotlin(p: LongArray, q: LongArray, b: Long) {
        val c = (b - 1L).inv()
        for (i in 0 until 16) {
            val t = c and (p[i] xor q[i])
            p[i] = p[i] xor t
            q[i] = q[i] xor t
        }
    }

    private fun feMulKotlin(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (i in 0 until 16) {
            val ai = a[i]
            for (j in 0 until 16) {
                t[i + j] += ai * b[j]
            }
        }
        for (i in 0 until 15) t[i] += 38L * t[i + 16]
        for (i in 0 until 16) o[i] = t[i]
        feCarryKotlin(o)
        feCarryKotlin(o)
    }

    private fun feInvKotlin(o: LongArray, a: LongArray) {
        val c = a.copyOf()
        for (i in 253 downTo 0) {
            feMulKotlin(c, c, c)
            if (i != 2 && i != 4) feMulKotlin(c, c, a)
        }
        c.copyInto(o)
    }

    private fun scalarMult25519Kotlin(scalar: ByteArray, uBytes: ByteArray): ByteArray {
        val z = scalar.copyOf()
        z[0] = (z[0].toInt() and 248).toByte()
        z[31] = (z[31].toInt() and 127).toByte()
        z[31] = (z[31].toInt() or 64).toByte()

        val x1 = LongArray(16) { i ->
            (uBytes[2 * i].toLong() and 0xFFL) + ((uBytes[2 * i + 1].toLong() and 0xFFL) shl 8)
        }
        x1[15] = x1[15] and 0x7FFFL

        val x2 = LongArray(16).apply { this[0] = 1L }
        val z2 = LongArray(16)
        val x3 = x1.copyOf()
        val z3 = LongArray(16).apply { this[0] = 1L }

        val a24 = LongArray(16).apply {
            this[0] = 0xDB41L
            this[1] = 1L
        }
        val a = LongArray(16); val b = LongArray(16)
        val aa = LongArray(16); val bb = LongArray(16); val e = LongArray(16)
        val c = LongArray(16); val d = LongArray(16)
        val da = LongArray(16); val cb = LongArray(16)
        val t0 = LongArray(16); val t1 = LongArray(16)

        var swap = 0L
        for (pos in 254 downTo 0) {
            val kt = ((z[pos ushr 3].toInt() ushr (pos and 7)) and 1).toLong()
            swap = swap xor kt
            feSelKotlin(x2, x3, swap)
            feSelKotlin(z2, z3, swap)
            swap = kt

            for (i in 0 until 16) {
                a[i] = x2[i] + z2[i]
                b[i] = x2[i] - z2[i]
                c[i] = x3[i] + z3[i]
                d[i] = x3[i] - z3[i]
            }
            feMulKotlin(aa, a, a)
            feMulKotlin(bb, b, b)
            for (i in 0 until 16) e[i] = aa[i] - bb[i]
            feMulKotlin(da, d, a)
            feMulKotlin(cb, c, b)

            for (i in 0 until 16) t0[i] = da[i] + cb[i]
            feMulKotlin(x3, t0, t0)
            for (i in 0 until 16) t0[i] = da[i] - cb[i]
            feMulKotlin(t1, t0, t0)
            feMulKotlin(z3, x1, t1)

            feMulKotlin(x2, aa, bb)
            feMulKotlin(t0, a24, e)
            for (i in 0 until 16) t0[i] = aa[i] + t0[i]
            feMulKotlin(z2, e, t0)
        }
        feSelKotlin(x2, x3, swap)
        feSelKotlin(z2, z3, swap)

        feInvKotlin(t0, z2)
        feMulKotlin(t1, x2, t0)

        val t = t1.copyOf()
        feCarryKotlin(t); feCarryKotlin(t); feCarryKotlin(t)
        val m = LongArray(16)
        repeat(2) {
            m[0] = t[0] - 0xFFEDL
            for (i in 1 until 15) {
                m[i] = t[i] - 0xFFFFL - ((m[i - 1] ushr 16) and 1L)
                m[i - 1] = m[i - 1] and 0xFFFFL
            }
            m[15] = t[15] - 0x7FFFL - ((m[14] ushr 16) and 1L)
            val borrow = (m[15] ushr 16) and 1L
            m[14] = m[14] and 0xFFFFL
            feSelKotlin(t, m, 1L - borrow)
        }
        val out = ByteArray(32)
        for (i in 0 until 16) {
            out[2 * i] = (t[i] and 0xFFL).toByte()
            out[2 * i + 1] = ((t[i] ushr 8) and 0xFFL).toByte()
        }
        return out
    }

    fun deriveDirectionalSession(
        rawShared32: ByteArray,
        clientPub32: ByteArray,
        hostPub32: ByteArray,
        serverId: String,
    ): DirectionalSessionKeys? {
        if (rawShared32.size != 32 || clientPub32.size != 32 || hostPub32.size != 32) return null
        val sidBytes = serverId.toByteArray(Charsets.UTF_8)
        if (isNativeLoaded) {
            val packed = nativeDeriveDirectionalSession(rawShared32, clientPub32, hostPub32, sidBytes)
            if (packed != null && packed.size == 68) {
                val c2s = packed.copyOfRange(0, 32)
                val s2c = packed.copyOfRange(32, 64)
                val safety = (loadLe32(packed, 64).toLong() and 0xFFFFFFFFL).toInt()
                return DirectionalSessionKeys(c2s, s2c, safety)
            }
        }
        val md = MessageDigest.getInstance("SHA-256")
        md.update("milo-nk-v2|".toByteArray(Charsets.US_ASCII))
        md.update(sidBytes)
        md.update(byteArrayOf('|'.code.toByte()))
        md.update(clientPub32)
        md.update(hostPub32)
        val th = md.digest()
        val prk = hmacSha256Kotlin(th, rawShared32)
        val c2s = hmacSha256Kotlin(prk, byteArrayOf('c'.code.toByte(), '2'.code.toByte(), 's'.code.toByte(), 1))
        val s2c = hmacSha256Kotlin(prk, byteArrayOf('s'.code.toByte(), '2'.code.toByte(), 'c'.code.toByte(), 1))
        val fp = hmacSha256Kotlin(prk, byteArrayOf('f'.code.toByte(), 'p'.code.toByte(), 1))
        val safetyU32 = loadLe32(fp, 0).toLong() and 0xFFFFFFFFL
        return DirectionalSessionKeys(c2s, s2c, (safetyU32 % 1_000_000L).toInt())
    }

    fun sessionSealCounter(
        key32: ByteArray,
        direction: Int,
        seq: Long,
        plaintext: ByteArray,
    ): ByteArray? {
        if (key32.size != 32 || seq == 0L || plaintext.size > MAX_AEAD_PLAINTEXT_BYTES) return null
        if (isNativeLoaded) {
            nativeSessionSealCounter(key32, direction, seq, plaintext)?.let { return it }
        }
        val seqLe = ByteArray(8)
        storeLe32(seqLe, 0, (seq and 0xFFFFFFFFL).toInt())
        storeLe32(seqLe, 4, ((seq ushr 32) and 0xFFFFFFFFL).toInt())
        val nonce12 = ByteArray(12).apply {
            this[0] = (direction and 0xFF).toByte()
            System.arraycopy(seqLe, 0, this, 4, 8)
        }
        val aad9 = ByteArray(9).apply {
            this[0] = (direction and 0xFF).toByte()
            System.arraycopy(seqLe, 0, this, 1, 8)
        }
        val otk = chachaBlockKotlin(key32, 0, nonce12)
        val ct = chachaXorKotlin(plaintext, key32, nonce12, 1)
        val tag = poly1305TagKotlin(otk, aad9, ct)
        val out = ByteArray(8 + ct.size + 16)
        System.arraycopy(seqLe, 0, out, 0, 8)
        if (ct.isNotEmpty()) System.arraycopy(ct, 0, out, 8, ct.size)
        System.arraycopy(tag, 0, out, 8 + ct.size, 16)
        return out
    }

    fun sessionOpenCounter(
        key32: ByteArray,
        direction: Int,
        replayWindow: CounterReplayWindow?,
        packet: ByteArray,
    ): ByteArray? {
        if (key32.size != 32 || packet.size < 24) return null
        if (isNativeLoaded) {
            return nativeSessionOpenCounter(key32, direction, replayWindow?.state, packet)
        }
        val lo = loadLe32(packet, 0).toLong() and 0xFFFFFFFFL
        val hi = loadLe32(packet, 4).toLong() and 0xFFFFFFFFL
        val seq = lo or (hi shl 32)
        if (seq == 0L) return null
        if (replayWindow != null) {
            val maxSeq = replayWindow.state[0]
            val bitmap = replayWindow.state[1]
            if (java.lang.Long.compareUnsigned(seq, maxSeq) <= 0) {
                val diff = maxSeq - seq
                if (java.lang.Long.compareUnsigned(diff, 64L) >= 0 || ((bitmap ushr diff.toInt()) and 1L) != 0L) {
                    return null
                }
            }
        }
        val nonce12 = ByteArray(12).apply {
            this[0] = (direction and 0xFF).toByte()
            System.arraycopy(packet, 0, this, 4, 8)
        }
        val aad9 = ByteArray(9).apply {
            this[0] = (direction and 0xFF).toByte()
            System.arraycopy(packet, 0, this, 1, 8)
        }
        val ctLen = packet.size - 24
        val ct = packet.copyOfRange(8, 8 + ctLen)
        val recvTag = packet.copyOfRange(8 + ctLen, packet.size)
        val otk = chachaBlockKotlin(key32, 0, nonce12)
        val expTag = poly1305TagKotlin(otk, aad9, ct)
        var diff = 0
        for (i in 0 until 16) diff = diff or (expTag[i].toInt() xor recvTag[i].toInt())
        if (diff != 0) return null
        val pt = if (ctLen > 0) chachaXorKotlin(ct, key32, nonce12, 1) else ByteArray(0)
        if (replayWindow != null) {
            val maxSeq = replayWindow.state[0]
            val bitmap = replayWindow.state[1]
            if (java.lang.Long.compareUnsigned(seq, maxSeq) > 0) {
                val shift = seq - maxSeq
                replayWindow.state[1] = if (java.lang.Long.compareUnsigned(shift, 64L) >= 0) 1L else ((bitmap shl shift.toInt()) or 1L)
                replayWindow.state[0] = seq
            } else {
                val d = (maxSeq - seq).toInt()
                replayWindow.state[1] = bitmap or (1L shl d)
            }
        }
        return pt
    }

    private data class QrSpecL(
        val totalCw: Int,
        val ecPerBlk: Int,
        val g1Blocks: Int,
        val g1DataCw: Int,
        val g2Blocks: Int,
        val g2DataCw: Int,
    )

    private val qrSpecsL = arrayOf(
        QrSpecL(26, 7, 1, 19, 0, 0),
        QrSpecL(44, 10, 1, 34, 0, 0),
        QrSpecL(70, 15, 1, 55, 0, 0),
        QrSpecL(100, 20, 1, 80, 0, 0),
        QrSpecL(134, 26, 1, 108, 0, 0),
        QrSpecL(172, 18, 2, 68, 0, 0),
        QrSpecL(196, 20, 2, 78, 0, 0),
        QrSpecL(242, 24, 2, 97, 0, 0),
        QrSpecL(292, 30, 2, 116, 0, 0),
        QrSpecL(346, 18, 2, 68, 2, 69),
        QrSpecL(404, 20, 4, 81, 0, 0),
        QrSpecL(466, 24, 2, 92, 2, 93),
        QrSpecL(532, 26, 4, 107, 0, 0),
        QrSpecL(581, 30, 3, 115, 1, 116),
        QrSpecL(655, 22, 5, 87, 1, 88),
        QrSpecL(733, 24, 5, 98, 1, 99),
        QrSpecL(815, 28, 1, 107, 5, 108),
        QrSpecL(901, 30, 5, 120, 1, 121),
        QrSpecL(991, 28, 3, 113, 4, 114),
        QrSpecL(1085, 28, 3, 107, 5, 108),
    )

    private val qrAlignCenters = arrayOf(
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26),
        intArrayOf(6, 30),
        intArrayOf(6, 34),
        intArrayOf(6, 22, 38),
        intArrayOf(6, 24, 42),
        intArrayOf(6, 26, 46),
        intArrayOf(6, 28, 50),
        intArrayOf(6, 30, 54),
        intArrayOf(6, 32, 58),
        intArrayOf(6, 34, 62),
        intArrayOf(6, 26, 46, 66),
        intArrayOf(6, 26, 48, 70),
        intArrayOf(6, 26, 50, 74),
        intArrayOf(6, 30, 54, 78),
        intArrayOf(6, 30, 56, 82),
        intArrayOf(6, 30, 58, 86),
        intArrayOf(6, 34, 62, 90),
    )

    private fun qrGfMul(xIn: Int, yIn: Int): Int {
        var x = xIn and 0xFF
        var y = yIn and 0xFF
        var r = 0
        for (i in 0 until 8) {
            if ((y and 1) != 0) r = r xor x
            val hi = (x and 0x80) != 0
            x = (x shl 1) and 0xFF
            if (hi) x = x xor 0x1D
            y = y ushr 1
        }
        return r
    }

    private fun qrRsRemainder(data: ByteArray, off: Int, len: Int, ecLen: Int): ByteArray {
        val gen = IntArray(ecLen + 1)
        gen[0] = 1
        var root = 1
        for (i in 0 until ecLen) {
            for (j in i + 1 downTo 1) {
                gen[j] = gen[j] xor qrGfMul(gen[j - 1], root)
            }
            root = qrGfMul(root, 2)
        }
        val ec = ByteArray(ecLen)
        for (i in 0 until len) {
            val factor = (data[off + i].toInt() and 0xFF) xor (ec[0].toInt() and 0xFF)
            for (k in 0 until ecLen - 1) {
                ec[k] = ((ec[k + 1].toInt() and 0xFF) xor qrGfMul(gen[k + 1], factor)).toByte()
            }
            ec[ecLen - 1] = qrGfMul(gen[ecLen], factor).toByte()
        }
        return ec
    }

    private fun qrMaskBit(mask: Int, y: Int, x: Int): Boolean = when (mask) {
        0 -> ((y + x) % 2) == 0
        1 -> (y % 2) == 0
        2 -> (x % 3) == 0
        3 -> ((y + x) % 3) == 0
        4 -> ((y / 2 + x / 3) % 2) == 0
        5 -> ((y * x) % 2 + (y * x) % 3) == 0
        6 -> (((y * x) % 2 + (y * x) % 3) % 2) == 0
        else -> (((y + x) % 2 + (y * x) % 3) % 2) == 0
    }

    private fun qrWriteFormat(mod: ByteArray, isFunc: ByteArray?, size: Int, mask: Int) {
        val data = (1 shl 3) or (mask and 7)
        var rem = data shl 10
        for (bit in 14 downTo 10) {
            if (((rem ushr bit) and 1) != 0) rem = rem xor (0x537 shl (bit - 10))
        }
        val fmt = ((data shl 10) or (rem and 0x3FF)) xor 0x5412
        for (i in 0 until 15) {
            val b = ((fmt ushr i) and 1).toByte()
            val r1 = when {
                i < 6 -> i
                i == 6 -> 7
                else -> 8
            }
            val c1 = when {
                i < 8 -> 8
                i == 8 -> 7
                else -> 14 - i
            }
            mod[r1 * size + c1] = b
            isFunc?.set(r1 * size + c1, 1)
            val r2 = if (i < 8) 8 else size - 15 + i
            val c2 = if (i < 8) size - 1 - i else 8
            mod[r2 * size + c2] = b
            isFunc?.set(r2 * size + c2, 1)
        }
    }

    private fun qrPenaltyScore(mod: ByteArray, size: Int): Int {
        var score = 0
        for (pass in 0..1) {
            for (a in 0 until size) {
                var runLen = 0
                var prev = 2
                var hist = 0
                for (b in 0 until size) {
                    val cur = (if (pass == 0) mod[a * size + b] else mod[b * size + a]).toInt()
                    if (cur == prev) {
                        runLen++
                        if (runLen == 5) score += 3 else if (runLen > 5) score += 1
                    } else {
                        prev = cur
                        runLen = 1
                    }
                    hist = ((hist shl 1) or cur) and 0x7FF
                    if (b >= 10 && (hist == 0x5D0 || hist == 0x05D)) score += 40
                }
            }
        }
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = mod[y * size + x]
                if (c == mod[y * size + x + 1] && c == mod[(y + 1) * size + x] && c == mod[(y + 1) * size + x + 1]) {
                    score += 3
                }
            }
        }
        var dark = 0
        val total = size * size
        for (i in 0 until total) dark += mod[i].toInt()
        val k = kotlin.math.abs(dark * 200 - total * 100) / (10 * total)
        return score + k * 10
    }

    fun encodeQRMatrix(text: String): QRMatrix? {
        val data = text.toByteArray(Charsets.UTF_8)
        if (data.isEmpty() || data.size > 858) return null
        if (isNativeLoaded) {
            val packed = nativeQrEncode(data)
            if (packed != null && packed.size > 1) {
                val sz = packed[0].toInt() and 0xFF
                if (sz > 0 && packed.size >= 1 + sz * sz) {
                    return QRMatrix(sz, packed.copyOfRange(1, 1 + sz * sz))
                }
            }
        }
        var version = -1
        for (v in 1..20) {
            val sp = qrSpecsL[v - 1]
            val dataCw = sp.g1Blocks * sp.g1DataCw + sp.g2Blocks * sp.g2DataCw
            val headerBits = if (v <= 9) 12 else 20
            val capBytes = (dataCw * 8 - headerBits) / 8
            if (data.size <= capBytes) {
                version = v
                break
            }
        }
        if (version < 1) return null
        val sp = qrSpecsL[version - 1]
        val size = 17 + 4 * version
        val totalDataCw = sp.g1Blocks * sp.g1DataCw + sp.g2Blocks * sp.g2DataCw
        val dataCw = ByteArray(totalDataCw)
        var bitPos = 0
        fun pushBits(value: Int, nbits: Int) {
            for (b in nbits - 1 downTo 0) {
                if (((value ushr b) and 1) != 0) {
                    val idx = bitPos ushr 3
                    dataCw[idx] = (dataCw[idx].toInt() or (1 shl (7 - (bitPos and 7)))).toByte()
                }
                bitPos++
            }
        }
        pushBits(0x4, 4)
        pushBits(data.size, if (version <= 9) 8 else 16)
        for (b in data) pushBits(b.toInt() and 0xFF, 8)
        bitPos += kotlin.math.min(4, totalDataCw * 8 - bitPos)
        if ((bitPos and 7) != 0) bitPos = (bitPos + 7) and 7.inv()
        var cwIdx = bitPos ushr 3
        var p = 0
        while (cwIdx < totalDataCw) {
            dataCw[cwIdx++] = (if ((p and 1) == 0) 0xEC else 0x11).toByte()
            p++
        }
        val numBlocks = sp.g1Blocks + sp.g2Blocks
        val blkOffsets = IntArray(numBlocks)
        val blkLens = IntArray(numBlocks)
        val blkEcs = Array(numBlocks) { ByteArray(0) }
        var off = 0
        for (b in 0 until numBlocks) {
            val bl = if (b < sp.g1Blocks) sp.g1DataCw else sp.g2DataCw
            blkOffsets[b] = off
            blkLens[b] = bl
            blkEcs[b] = qrRsRemainder(dataCw, off, bl, sp.ecPerBlk)
            off += bl
        }
        val allCw = ByteArray(sp.totalCw)
        var outCw = 0
        val maxDataBlk = maxOf(sp.g1DataCw, sp.g2DataCw)
        for (col in 0 until maxDataBlk) {
            for (b in 0 until numBlocks) {
                if (col < blkLens[b]) allCw[outCw++] = dataCw[blkOffsets[b] + col]
            }
        }
        for (col in 0 until sp.ecPerBlk) {
            for (b in 0 until numBlocks) {
                allCw[outCw++] = blkEcs[b][col]
            }
        }
        val baseMod = ByteArray(size * size)
        val isFunc = ByteArray(size * size)
        fun setFunc(y: Int, x: Int, dark: Int) {
            if (y in 0 until size && x in 0 until size) {
                baseMod[y * size + x] = dark.toByte()
                isFunc[y * size + x] = 1
            }
        }
        fun drawFinder(fy: Int, fx: Int) {
            for (dy in -1..7) {
                for (dx in -1..7) {
                    val outer = dy in 0..6 && dx in 0..6 && (dy == 0 || dy == 6 || dx == 0 || dx == 6)
                    val inner = dy in 2..4 && dx in 2..4
                    setFunc(fy + dy, fx + dx, if (outer || inner) 1 else 0)
                }
            }
        }
        drawFinder(0, 0)
        drawFinder(0, size - 7)
        drawFinder(size - 7, 0)
        val centers = qrAlignCenters[version - 1]
        for (cy in centers) {
            for (cx in centers) {
                if ((cy <= 8 && cx <= 8) || (cy <= 8 && cx >= size - 8) || (cy >= size - 8 && cx <= 8)) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        val dist = maxOf(abs(dy), abs(dx))
                        setFunc(cy + dy, cx + dx, if (dist == 2 || dist == 0) 1 else 0)
                    }
                }
            }
        }
        for (i in 8 until size - 8) {
            val bit = if ((i and 1) == 0) 1 else 0
            setFunc(6, i, bit)
            setFunc(i, 6, bit)
        }
        setFunc(size - 8, 8, 1)
        qrWriteFormat(baseMod, isFunc, size, 0)
        if (version >= 7) {
            var rem = version shl 12
            for (bit in 17 downTo 12) {
                if (((rem ushr bit) and 1) != 0) rem = rem xor (0x1F25 shl (bit - 12))
            }
            val verBits = (version shl 12) or (rem and 0xFFF)
            for (i in 0 until 18) {
                val b = (verBits ushr i) and 1
                val r = i / 3
                val c = size - 11 + (i % 3)
                setFunc(r, c, b)
                setFunc(c, r, b)
            }
        }
        val totalBits = sp.totalCw * 8
        var placedBit = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0..1) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (isFunc[y * size + x].toInt() == 0) {
                        val bit = if (placedBit < totalBits) {
                            (((allCw[placedBit ushr 3].toInt() and 0xFF) ushr (7 - (placedBit and 7))) and 1).also { placedBit++ }
                        } else 0
                        baseMod[y * size + x] = bit.toByte()
                    }
                }
            }
            right -= 2
        }
        var bestMask = 0
        var bestScore = Int.MAX_VALUE
        for (mask in 0 until 8) {
            val trial = baseMod.copyOf()
            for (y in 0 until size) {
                for (x in 0 until size) {
                    val idx = y * size + x
                    if (isFunc[idx].toInt() == 0 && qrMaskBit(mask, y, x)) {
                        trial[idx] = (trial[idx].toInt() xor 1).toByte()
                    }
                }
            }
            qrWriteFormat(trial, null, size, mask)
            val sc = qrPenaltyScore(trial, size)
            if (sc < bestScore) {
                bestScore = sc
                bestMask = mask
            }
        }
        val finalMod = baseMod.copyOf()
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (isFunc[idx].toInt() == 0 && qrMaskBit(bestMask, y, x)) {
                    finalMod[idx] = (finalMod[idx].toInt() xor 1).toByte()
                }
            }
        }
        qrWriteFormat(finalMod, null, size, bestMask)
        return QRMatrix(size, finalMod)
    }
}

/**
 * 120Hz Choreographer-synchronized spring runner driven by C++20 physics.
 */
class ChoreographerSpringAnimator(
    private val stiffness: Float = 420f,
    private val dampingRatio: Float = 0.88f,
    private val onUpdate: (position: Float) -> Unit,
    private val onSettle: (() -> Unit)? = null,
) : Choreographer.FrameCallback {

    private var position = 0f
    private var velocity = 0f
    private var target = 0f
    private var lastFrameNanos = 0L
    private var running = false
    private var frameScheduled = false

    internal var frameSchedulerOverrideForTest: ((Choreographer.FrameCallback) -> Unit)? = null
    internal var frameCancellerOverrideForTest: ((Choreographer.FrameCallback) -> Unit)? = null

    val currentPosition: Float get() = position
    val currentVelocity: Float get() = velocity
    val isRunning: Boolean get() = running
    internal val isFrameScheduledForTest: Boolean get() = frameScheduled

    private fun postNextFrame() {
        if (frameScheduled) return
        frameScheduled = true
        val scheduler = frameSchedulerOverrideForTest
        if (scheduler != null) {
            scheduler(this)
        } else {
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun cancelScheduledFrame() {
        if (!frameScheduled) return
        frameScheduled = false
        val canceller = frameCancellerOverrideForTest
        if (canceller != null) {
            canceller(this)
        } else {
            Choreographer.getInstance().removeFrameCallback(this)
        }
    }

    fun snapTo(value: Float) {
        if (!value.isFinite()) return
        stop()
        position = value
        target = value
        velocity = 0f
        onUpdate(value)
    }

    fun animateTo(startPos: Float, targetPos: Float, initialVelocity: Float = 0f) {
        if (!startPos.isFinite() || !targetPos.isFinite()) return
        val safeVel = if (initialVelocity.isFinite()) initialVelocity else 0f
        stop()
        position = startPos
        target = targetPos
        velocity = safeVel
        if (abs(position - target) < 0.05f && abs(velocity) < 0.5f) {
            position = target
            velocity = 0f
            onUpdate(position)
            onSettle?.invoke()
            return
        }
        running = true
        lastFrameNanos = 0L
        postNextFrame()
    }

    fun stop() {
        running = false
        cancelScheduledFrame()
    }

    override fun doFrame(frameTimeNanos: Long) {
        frameScheduled = false
        if (!running) return
        val dtSec = if (lastFrameNanos == 0L) {
            0.0083f
        } else {
            ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.033f)
        }
        lastFrameNanos = frameTimeNanos

        val packed = NativePhysicsEngine.stepSpringPacked(
            currentPos = position,
            targetPos = target,
            currentVel = velocity,
            stiffness = stiffness,
            dampingRatio = dampingRatio,
            dtSec = dtSec,
        )
        val nextPos = Float.fromBits((packed ushr 32).toInt())
        val nextVel = Float.fromBits((packed and 0xFFFFFFFFL).toInt())
        val settled = !nextPos.isFinite() || !nextVel.isFinite() || (nextPos == target && nextVel == 0f)
        if (settled) {
            position = target
            velocity = 0f
            running = false
            onUpdate(position)
            onSettle?.invoke()
        } else {
            position = nextPos
            velocity = nextVel
            onUpdate(position)
            if (running && !frameScheduled) {
                postNextFrame()
            }
        }
    }
}
