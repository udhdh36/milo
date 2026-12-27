package com.nexusai.app.ui.chat

import android.animation.ValueAnimator
import android.graphics.Color
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.view.Choreographer
import android.widget.TextView
import com.nexusai.app.core.DisplayRefreshRateHelper
import kotlin.math.roundToInt

/**
 * Stabilizes incomplete trailing Markdown syntax ONLY while a message is actively streaming,
 * preventing raw `**`, `` ` ``, `~~`, half-typed `[label](https://...`, dangling `` `` `` code fences,
 * or bare `###` markers from flashing on screen and causing jarring horizontal reflow jumps.
 * Persisted / finalized message text is NEVER modified.
 *
 * 1:1 parity with macOS/iOS `MiloStreamingMarkdownStabilizer` and Linux `stabilize_streaming_markdown`.
 */
object StreamingMarkdownStabilizer {

    fun stabilize(raw: String): String {
        if (raw.isEmpty()) return raw

        if (isInsideOpenCodeFence(raw)) {
            return raw
        }

        val stripped = stripDanglingLastLineOpener(raw)
        if (stripped.isEmpty()) return ""

        val paraBreak = stripped.lastIndexOf("\n\n")
        val splitIdx = when {
            paraBreak >= 0 -> paraBreak + 2
            else -> {
                val nl = stripped.lastIndexOf('\n')
                if (nl >= 0) nl + 1 else 0
            }
        }

        val tail = stripped.substring(splitIdx)
        val stableTail = stabilizeTrailingInlineSegment(tail)
        if (stableTail == tail) return stripped
        return stripped.substring(0, splitIdx) + stableTail
    }

    private fun isInsideOpenCodeFence(text: String): Boolean {
        var openChar = '\u0000'
        var openLen = 0
        var idx = 0
        val len = text.length
        while (idx < len) {
            val nextNl = text.indexOf('\n', idx)
            val lineEnd = if (nextNl < 0) len else nextNl
            val trimmed = text.substring(idx, lineEnd).trim()
            if (openChar != '\u0000') {
                if (trimmed.isNotEmpty() && trimmed[0] == openChar) {
                    var run = 0
                    while (run < trimmed.length && trimmed[run] == openChar) run++
                    if (run >= openLen && trimmed.substring(run).isBlank()) {
                        openChar = '\u0000'
                        openLen = 0
                    }
                }
            } else if (trimmed.length >= 3 && (trimmed[0] == '`' || trimmed[0] == '~')) {
                val first = trimmed[0]
                var run = 0
                while (run < trimmed.length && trimmed[run] == first) run++
                if (run >= 3) {
                    val rest = trimmed.substring(run).trim()
                    if (!(first == '`' && rest.contains('`'))) {
                        openChar = first
                        openLen = run
                    }
                }
            }
            if (nextNl < 0) break
            idx = nextNl + 1
        }
        return openChar != '\u0000'
    }

    private fun stripDanglingLastLineOpener(text: String): String {
        val lastNl = text.lastIndexOf('\n')
        val lineStart = if (lastNl >= 0) lastNl + 1 else 0
        val trimmed = text.substring(lineStart).trim()
        if (trimmed.isEmpty()) return text

        if (trimmed == "`" || trimmed == "``" || trimmed == "~" || trimmed == "~~") {
            return if (lastNl >= 0) text.substring(0, lastNl) else ""
        }
        if (trimmed.length <= 6 && trimmed.all { it == '#' }) {
            return if (lastNl >= 0) text.substring(0, lastNl) else ""
        }
        return text
    }

    private fun stabilizeTrailingInlineSegment(segment: String): String {
        if (segment.isEmpty()) return segment
        var s = stabilizeIncompleteLinkOrImage(segment)

        var inCode = false
        var lastBacktickIdx = -1
        var escaped = false
        for (i in s.indices) {
            val ch = s[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (ch == '\\' && !inCode) {
                escaped = true
                continue
            }
            if (ch == '`') {
                inCode = !inCode
                lastBacktickIdx = i
            }
        }
        if (inCode && lastBacktickIdx >= 0) {
            return if (lastBacktickIdx == s.lastIndex) {
                s.substring(0, lastBacktickIdx)
            } else {
                "$s`"
            }
        }

        s = stabilizePairedMarker(s, "**")
        s = stabilizePairedMarker(s, "~~")

        if (s.endsWith("*") && !s.endsWith("\\*")) {
            val starIdx = s.lastIndex
            if (starIdx == 0 || s[starIdx - 1].isWhitespace()) {
                s = s.substring(0, starIdx)
            }
        }
        return s
    }

    private fun stabilizeIncompleteLinkOrImage(s: String): String {
        val openIdx = s.lastIndexOf("](")
        if (openIdx < 0) {
            val imgOpen = s.lastIndexOf("![")
            if (imgOpen >= 0) {
                val after = s.substring(imgOpen + 2)
                if (!after.contains(']') && !after.contains('\n') && !isInsideInlineCode(s, imgOpen)) {
                    return s.substring(0, imgOpen)
                }
            }
            return s
        }
        if (s.indexOf(')', openIdx + 2) >= 0 || isInsideInlineCode(s, openIdx)) {
            return s
        }
        val openBracket = s.lastIndexOf('[', openIdx - 1)
        if (openBracket < 0) return s
        if (openBracket > 0 && s[openBracket - 1] == '!') {
            return s.substring(0, openBracket - 1)
        }
        val label = s.substring(openBracket + 1, openIdx)
        return s.substring(0, openBracket) + label
    }

    private fun isInsideInlineCode(s: String, target: Int): Boolean {
        var inCode = false
        var escaped = false
        val limit = target.coerceAtMost(s.length)
        for (i in 0 until limit) {
            val ch = s[i]
            if (escaped) {
                escaped = false
            } else if (ch == '\\' && !inCode) {
                escaped = true
            } else if (ch == '`') {
                inCode = !inCode
            }
        }
        return inCode
    }

    private fun stabilizePairedMarker(s: String, marker: String): String {
        if (marker.length != 2) return s
        val mCh = marker[0]
        var inCode = false
        var escaped = false
        var openCount = 0
        var lastOpenIdx = -1
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (escaped) {
                escaped = false
                i++
                continue
            }
            if (ch == '\\' && !inCode) {
                escaped = true
                i++
                continue
            }
            if (ch == '`') {
                inCode = !inCode
                i++
                continue
            }
            if (!inCode && ch == mCh && i + 1 < s.length && s[i + 1] == mCh) {
                openCount++
                lastOpenIdx = i
                i += 2
                continue
            }
            i++
        }
        if (openCount % 2 == 0 || lastOpenIdx < 0) return s
        val contentStart = lastOpenIdx + 2
        val contentAfter = s.substring(contentStart)
        if (contentAfter.isBlank()) {
            return s.substring(0, lastOpenIdx)
        }
        if (contentAfter.last().isWhitespace()) {
            var trimEnd = s.length
            while (trimEnd > contentStart && s[trimEnd - 1].isWhitespace()) {
                trimEnd--
            }
            if (trimEnd > contentStart) {
                return s.substring(0, trimEnd) + marker + s.substring(trimEnd)
            }
            return s
        }
        return s + marker
    }
}

data class StreamingInkWave(
    val startOffset: Int,
    var endOffset: Int,
    val bornAtMs: Long,
)

/**
 * Snapshot of active trailing ink waves relative to the end of the text, allowing smooth completion
 * of the final ~200ms dissolve across block-merge transitions when a stream finishes.
 */
data class StreamingTailWaveSnapshot(
    val tailText: String,
    val wavesFromTailStart: List<StreamingInkWave>,
)

/**
 * Pure JVM-testable wave tracker driving Claude-grade 0% -> 100% liquid ink-wash smoothstep
 * over ~560ms with generous multi-band stagger across lines. 1:1 parity with macOS/iOS/Linux.
 */
class StreamingInkTracker(
    val fadeDurationMs: Long = DEFAULT_FADE_DURATION_MS,
) {
    companion object {
        const val DEFAULT_FADE_DURATION_MS: Long = 560L
        const val MAX_INTRA_CHUNK_STAGGER_MS: Long = 155L
        const val MAX_SUB_BANDS_PER_CHUNK: Int = 8
        const val MAX_ACTIVE_BANDS: Int = 96
        const val INITIAL_FADE_CHAR_THRESHOLD: Int = 180

        /**
         * Claude-grade liquid ink-wash smoothstep S-curve (`0.0 -> 1.0`, whisper-soft mist onset,
         * velvety mid-tone, critically damped zero-overshoot settle).
         */
        fun inkAlpha(elapsedMs: Float, durationMs: Float = DEFAULT_FADE_DURATION_MS.toFloat()): Float {
            if (elapsedMs <= 0f) return 0f
            val safeDur = durationMs.coerceAtLeast(10f)
            if (elapsedMs >= safeDur) return 1f
            val p = (elapsedMs / safeDur).coerceIn(0f, 1f)
            return (p * p * (3f - 2f * p)).coerceIn(0f, 1f)
        }
    }

    var settledLen: Int = 0
        private set
    val waves: MutableList<StreamingInkWave> = ArrayList(12)

    private var hasSeeded: Boolean = false
    private var lastPlainText: String = ""

    fun hasActiveWaves(nowMs: Long): Boolean {
        pruneSettled(nowMs)
        return waves.isNotEmpty()
    }

    fun reset() {
        hasSeeded = false
        lastPlainText = ""
        settledLen = 0
        waves.clear()
    }

    fun ingest(plainText: String, nowMs: Long, reduceMotion: Boolean) {
        val len = plainText.length
        if (reduceMotion) {
            hasSeeded = true
            lastPlainText = plainText
            settledLen = len
            waves.clear()
            return
        }

        if (hasSeeded && plainText == lastPlainText) {
            pruneSettled(nowMs)
            return
        }

        if (!hasSeeded) {
            hasSeeded = true
            lastPlainText = plainText
            if (len == 0 || len > INITIAL_FADE_CHAR_THRESHOLD) {
                settledLen = len
                waves.clear()
            } else {
                settledLen = 0
                waves.clear()
                appendStaggeredWaves(plainText, 0, len, nowMs)
            }
            return
        }

        val common = if (plainText.startsWith(lastPlainText)) {
            lastPlainText.length
        } else {
            commonPrefixSafe(lastPlainText, plainText)
        }

        if (common < settledLen) {
            settledLen = common
        }
        if (common < lastPlainText.length) {
            val iter = waves.iterator()
            while (iter.hasNext()) {
                val w = iter.next()
                if (w.startOffset >= common) {
                    iter.remove()
                } else if (w.endOffset > common) {
                    w.endOffset = common
                    if (w.endOffset <= w.startOffset) iter.remove()
                }
            }
        }

        if (len > common) {
            appendStaggeredWaves(plainText, common, len, nowMs)
        }

        lastPlainText = plainText
        pruneSettled(nowMs)
    }

    fun pruneSettled(nowMs: Long) {
        if (waves.isEmpty()) return
        var drop = 0
        while (drop < waves.size) {
            val w = waves[drop]
            if (nowMs - w.bornAtMs >= fadeDurationMs) {
                if (w.endOffset > settledLen) settledLen = w.endOffset
                drop++
            } else {
                break
            }
        }
        if (drop > 0) {
            waves.subList(0, drop).clear()
        }
    }

    fun snapshotTailWaves(nowMs: Long): StreamingTailWaveSnapshot? {
        pruneSettled(nowMs)
        if (waves.isEmpty() || lastPlainText.isEmpty()) return null
        val tailStart = settledLen.coerceIn(0, lastPlainText.length)
        if (tailStart >= lastPlainText.length) return null
        val tailText = lastPlainText.substring(tailStart)
        val relWaves = waves.mapNotNull { w ->
            val rs = (w.startOffset - tailStart).coerceAtLeast(0)
            val re = (w.endOffset - tailStart).coerceAtMost(tailText.length)
            if (re > rs) StreamingInkWave(rs, re, w.bornAtMs) else null
        }
        if (relWaves.isEmpty()) return null
        return StreamingTailWaveSnapshot(tailText = tailText, wavesFromTailStart = relWaves)
    }

    fun adoptTailWaves(snapshot: StreamingTailWaveSnapshot, fullPlainText: String, nowMs: Long): Boolean {
        if (snapshot.tailText.isEmpty() || !fullPlainText.endsWith(snapshot.tailText)) return false
        val baseOffset = fullPlainText.length - snapshot.tailText.length
        hasSeeded = true
        lastPlainText = fullPlainText
        settledLen = baseOffset
        waves.clear()
        for (w in snapshot.wavesFromTailStart) {
            val s = (baseOffset + w.startOffset).coerceIn(0, fullPlainText.length)
            val e = (baseOffset + w.endOffset).coerceIn(s, fullPlainText.length)
            if (e > s && nowMs - w.bornAtMs < fadeDurationMs) {
                waves.add(StreamingInkWave(s, e, w.bornAtMs))
            }
        }
        pruneSettled(nowMs)
        return waves.isNotEmpty()
    }

    private fun appendStaggeredWaves(text: String, start: Int, end: Int, nowMs: Long) {
        val safeStart = alignSurrogateBoundary(text, start, end)
        val delta = end - safeStart
        if (delta <= 0) return

        val baseBirth = if (waves.isNotEmpty()) {
            val lastBirth = waves.last().bornAtMs
            (lastBirth + 16L).coerceIn(nowMs, nowMs + 90L)
        } else {
            nowMs
        }

        val bandCount = minOf(delta, MAX_SUB_BANDS_PER_CHUNK)
        val totalStagger = if (bandCount > 1) {
            minOf(MAX_INTRA_CHUNK_STAGGER_MS, delta * 11L)
        } else {
            0L
        }

        var cursor = safeStart
        for (b in 0 until bandCount) {
            val remChars = end - cursor
            val remBands = bandCount - b
            val rawLen = maxOf(1, (remChars + remBands - 1) / remBands)
            var bandEnd = (cursor + rawLen).coerceAtMost(end)
            if (bandEnd in 1 until end && Character.isHighSurrogate(text[bandEnd - 1])) {
                bandEnd = (bandEnd + 1).coerceAtMost(end)
            }
            if (bandEnd > cursor) {
                val frac = if (bandCount > 1) b.toFloat() / (bandCount - 1).toFloat() else 0f
                val birth = baseBirth + (totalStagger * frac).roundToInt().toLong()
                waves.add(StreamingInkWave(cursor, bandEnd, birth))
                cursor = bandEnd
            }
            if (cursor >= end) break
        }

        if (waves.size > MAX_ACTIVE_BANDS) {
            val excess = waves.size - MAX_ACTIVE_BANDS
            settledLen = maxOf(settledLen, waves[excess - 1].endOffset)
            waves.subList(0, excess).clear()
        }
    }

    private fun alignSurrogateBoundary(text: String, index: Int, limit: Int): Int {
        val clamped = index.coerceIn(0, limit)
        if (clamped > 0 && clamped < text.length && Character.isLowSurrogate(text[clamped])) {
            return (clamped - 1).coerceAtLeast(0)
        }
        return clamped
    }

    private fun commonPrefixSafe(a: String, b: String): Int {
        val minLen = minOf(a.length, b.length)
        var i = 0
        while (i < minLen && a[i] == b[i]) i++
        if (i > 0 && i < minLen && Character.isHighSurrogate(a[i - 1])) {
            i--
        }
        return i
    }
}

/**
 * Pure paint-only `CharacterStyle` span (NEVER triggers `requestLayout()` or `onMeasure()`!)
 * that smoothly scales both foreground ink and inline background pill opacity from `0% -> 100%`,
 * preserving bold, links, inline code, quotes, and syntax-highlighting colors.
 */
internal class StreamingInkAlphaSpan(
    @Volatile var alphaFraction: Float,
) : CharacterStyle() {
    override fun updateDrawState(tp: TextPaint) {
        val f = alphaFraction.coerceIn(0f, 1f)
        val fgAlpha = (Color.alpha(tp.color) * f).roundToInt().coerceIn(0, 255)
        tp.color = (tp.color and 0x00FFFFFF) or (fgAlpha shl 24)
        if (tp.bgColor != 0) {
            val bgAlpha = (Color.alpha(tp.bgColor) * f).roundToInt().coerceIn(0, 255)
            tp.bgColor = (tp.bgColor and 0x00FFFFFF) or (bgAlpha shl 24)
        }
    }
}

/**
 * Drives 120Hz zero-layout-thrash pixel-only `tv.invalidate()` ink-dissolve on a `TextView`,
 * automatically stopping Choreographer callbacks at 0% idle CPU and on `onDetachedFromWindow()`.
 */
internal class StreamingInkTextAnimator {
    private val tracker = StreamingInkTracker()
    private val activeSpans = ArrayList<Pair<StreamingInkWave, StreamingInkAlphaSpan>>(12)
    private var attachedView: TextView? = null
    private var isFrameScheduled: Boolean = false

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            isFrameScheduled = false
            val tv = attachedView ?: return
            if (!tv.isAttachedToWindow) return
            val nowMs = SystemClock.uptimeMillis()
            val sp = tv.text as? Spannable
            var anyActive = false
            val iter = activeSpans.iterator()
            while (iter.hasNext()) {
                val (wave, span) = iter.next()
                val alpha = StreamingInkTracker.inkAlpha(
                    elapsedMs = (nowMs - wave.bornAtMs).toFloat(),
                    durationMs = tracker.fadeDurationMs.toFloat(),
                )
                if (alpha >= 0.998f) {
                    span.alphaFraction = 1f
                    sp?.removeSpan(span)
                    iter.remove()
                } else {
                    span.alphaFraction = alpha
                    anyActive = true
                }
            }
            tracker.pruneSettled(nowMs)
            tv.invalidate()
            if (anyActive && activeSpans.isNotEmpty()) {
                scheduleNextFrame()
            }
        }
    }

    fun hasActiveWaves(): Boolean =
        activeSpans.isNotEmpty() || tracker.hasActiveWaves(SystemClock.uptimeMillis())

    fun snapshotTailWaves(): StreamingTailWaveSnapshot? =
        tracker.snapshotTailWaves(SystemClock.uptimeMillis())

    /**
     * Prepares `content` with live `StreamingInkAlphaSpan` waves (0% -> 100%) on Frame 0 before
     * `tv.setText` runs, returning the `Spannable` to assign to `tv`.
     */
    fun prepareContent(
        tv: TextView,
        content: CharSequence,
        isStreaming: Boolean,
        carrySnapshot: StreamingTailWaveSnapshot? = null,
    ): CharSequence {
        attachedView = tv
        DisplayRefreshRateHelper.applyHighFrameRate(tv)
        val reduceMotion = try {
            !ValueAnimator.areAnimatorsEnabled()
        } catch (_: Throwable) {
            false
        }
        val nowMs = SystemClock.uptimeMillis()
        val plain = content.toString()

        if (reduceMotion) {
            clearInternal()
            return content
        }

        if (isStreaming) {
            tracker.ingest(plain, nowMs, reduceMotion = false)
        } else {
            // Stream ended: let any remaining ~150-280ms tail waves finish gliding smoothly to 100%!
            if (carrySnapshot != null) {
                tracker.adoptTailWaves(carrySnapshot, plain, nowMs)
            } else if (tracker.hasActiveWaves(nowMs)) {
                tracker.ingest(plain, nowMs, reduceMotion = false)
            } else {
                clearInternal()
                return content
            }
        }

        if (!tracker.hasActiveWaves(nowMs)) {
            stopFrameLoop()
            activeSpans.clear()
            return content
        }

        val ssb = if (content is SpannableStringBuilder) content else SpannableStringBuilder(content)
        // Strip any prior ink spans if reusing a builder
        val oldInkSpans = ssb.getSpans(0, ssb.length, StreamingInkAlphaSpan::class.java)
        for (old in oldInkSpans) ssb.removeSpan(old)

        activeSpans.clear()
        val totalLen = ssb.length
        for (wave in tracker.waves) {
            val s = wave.startOffset.coerceIn(0, totalLen)
            val e = wave.endOffset.coerceIn(s, totalLen)
            if (e <= s) continue
            val alpha = StreamingInkTracker.inkAlpha(
                elapsedMs = (nowMs - wave.bornAtMs).toFloat(),
                durationMs = tracker.fadeDurationMs.toFloat(),
            )
            if (alpha >= 0.998f) continue
            val span = StreamingInkAlphaSpan(alpha)
            ssb.setSpan(span, s, e, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            activeSpans.add(wave to span)
        }

        if (activeSpans.isNotEmpty() && tv.isAttachedToWindow) {
            scheduleNextFrame()
        }
        return ssb
    }

    fun onAttachedToWindow(tv: TextView) {
        attachedView = tv
        DisplayRefreshRateHelper.applyHighFrameRate(tv)
        if (activeSpans.isNotEmpty() && !isFrameScheduled) {
            scheduleNextFrame()
        }
    }

    fun detach() {
        stopFrameLoop()
    }

    fun clear() {
        clearInternal()
        attachedView = null
    }

    private fun clearInternal() {
        stopFrameLoop()
        activeSpans.clear()
        tracker.reset()
    }

    private fun scheduleNextFrame() {
        if (isFrameScheduled) return
        isFrameScheduled = true
        try {
            Choreographer.getInstance().postFrameCallback(frameCallback)
        } catch (_: Throwable) {
            isFrameScheduled = false
        }
    }

    private fun stopFrameLoop() {
        if (isFrameScheduled) {
            isFrameScheduled = false
            try {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
            } catch (_: Throwable) {
            }
        }
    }
}
