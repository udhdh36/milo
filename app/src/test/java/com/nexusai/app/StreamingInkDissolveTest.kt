package com.nexusai.app

import com.nexusai.app.ui.chat.ChatScrollMath
import com.nexusai.app.ui.chat.StreamingInkTracker
import com.nexusai.app.ui.chat.StreamingMarkdownStabilizer
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingInkDissolveTest {

    @Test
    fun streamingMarkdownStabilizerSuppressesMidStreamSyntaxFlash() {
        assertEquals("核心结论是 **流畅渲染**", StreamingMarkdownStabilizer.stabilize("核心结论是 **流畅渲染"))
        assertEquals("调用 `StreamingInk`", StreamingMarkdownStabilizer.stabilize("调用 `StreamingInk"))
        assertEquals("旧方案 ~~打字机~~", StreamingMarkdownStabilizer.stabilize("旧方案 ~~打字机"))

        assertEquals("前文 ", StreamingMarkdownStabilizer.stabilize("前文 **"))
        assertEquals("前文 ", StreamingMarkdownStabilizer.stabilize("前文 *"))
        assertEquals("前文 ", StreamingMarkdownStabilizer.stabilize("前文 `"))
        assertEquals("第一段", StreamingMarkdownStabilizer.stabilize("第一段\n``"))
        assertEquals("第一段", StreamingMarkdownStabilizer.stabilize("第一段\n###"))

        assertEquals(
            "详见 设计规范",
            StreamingMarkdownStabilizer.stabilize("详见 [设计规范](https://example.com/docs/v2"),
        )
        assertEquals(
            "附图 ",
            StreamingMarkdownStabilizer.stabilize("附图 ![预览图](/v1/attachments/img_12"),
        )

        val openCode = "示例：\n```kotlin\nval x = **notBold\nval url = \"[a](http://x\""
        assertEquals(openCode, StreamingMarkdownStabilizer.stabilize(openCode))

        val complete = "已完成 **渲染升级** 与 `inkAlpha` 和 [文档](https://example.com)。"
        assertEquals(complete, StreamingMarkdownStabilizer.stabilize(complete))
    }

    @Test
    fun inkAlphaCurveIsSmoothMonotonicAndZeroOvershoot() {
        val dur = StreamingInkTracker.DEFAULT_FADE_DURATION_MS.toFloat()
        assertEquals(560f, dur, 1e-4f)
        assertEquals(0f, StreamingInkTracker.inkAlpha(-20f, dur), 1e-5f)
        assertEquals(0f, StreamingInkTracker.inkAlpha(0f, dur), 1e-5f)
        assertTrue(StreamingInkTracker.inkAlpha(dur * 0.10f, dur) < 0.05f)
        assertEquals(0.50f, StreamingInkTracker.inkAlpha(dur * 0.50f, dur), 1e-4f)

        var prev = 0f
        for (step in 1..12) {
            val t = dur * step / 12f
            val a = StreamingInkTracker.inkAlpha(t, dur)
            assertTrue("Expected monotonic alpha at t=$t ($a > $prev)", a > prev)
            assertTrue("Expected no overshoot ($a <= 1f)", a <= 1f)
            prev = a
        }
        assertEquals(1f, StreamingInkTracker.inkAlpha(dur, dur), 1e-5f)
        assertEquals(1f, StreamingInkTracker.inkAlpha(dur + 500f, dur), 1e-5f)
    }

    @Test
    fun inkTrackerHandlesSurrogatesMidStreamSeedTailHandoffAndReduceMotion() {
        val tracker = StreamingInkTracker(fadeDurationMs = 300L)
        val chunk1 = "优雅晕染 \uD83D\uDE80\uD83D\uDD25"
        tracker.ingest(chunk1, nowMs = 1_000L, reduceMotion = false)
        assertEquals(0, tracker.settledLen)
        assertTrue(tracker.hasActiveWaves(1_000L))
        for (w in tracker.waves) {
            if (w.endOffset < chunk1.length) {
                assertFalse(
                    "Wave must never split UTF-16 high surrogate at ${w.endOffset}",
                    Character.isHighSurrogate(chunk1[w.endOffset - 1]),
                )
            }
        }

        // Tail wave snapshot hands off cleanly into a merged multi-paragraph final text
        val snap = tracker.snapshotTailWaves(1_120L)
        assertNotNull(snap)
        val mergedFinal = "前一段完整内容。\n\n$chunk1"
        val handoffTracker = StreamingInkTracker(fadeDurationMs = 300L)
        assertTrue(handoffTracker.adoptTailWaves(snap!!, mergedFinal, nowMs = 1_120L))
        assertTrue(handoffTracker.hasActiveWaves(1_120L))
        assertFalse(handoffTracker.hasActiveWaves(1_600L))
        assertEquals(mergedFinal.length, handoffTracker.settledLen)

        // Mid-stream switch (>180 chars) settles prefix immediately and fades only new suffix
        val midTracker = StreamingInkTracker(fadeDurationMs = 300L)
        val existing = "已有完整内容。".repeat(32)
        midTracker.ingest(existing, nowMs = 2_000L, reduceMotion = false)
        assertFalse(midTracker.hasActiveWaves(2_000L))
        assertEquals(existing.length, midTracker.settledLen)
        midTracker.ingest(existing + "新到达句子", nowMs = 2_050L, reduceMotion = false)
        assertTrue(midTracker.hasActiveWaves(2_050L))
        assertEquals(existing.length, midTracker.waves.first().startOffset)

        // Reduce motion disables fade animations
        val rmTracker = StreamingInkTracker(fadeDurationMs = 300L)
        rmTracker.ingest("立刻显示", nowMs = 3_000L, reduceMotion = true)
        assertFalse(rmTracker.hasActiveWaves(3_000L))
        assertEquals(4, rmTracker.settledLen)

        // Semantic word-snapping stream cursor advances cleanly without mid-word typewriter chop
        val english = "Streaming words gracefully across the porcelain canvas."
        val firstCut = ChatScrollMath.computeNextStreamCursor(0, english, dtMs = 32f)
        assertTrue("Expected natural phrase advance ($firstCut)", firstCut >= 9)
        assertTrue(
            "Expected cut on word boundary or full string: '${english.substring(0, firstCut)}'",
            firstCut == english.length || english[firstCut - 1].isWhitespace() || !english[firstCut].isLetterOrDigit(),
        )
    }

    @Test
    fun chatSendToTopStageMathAndZeroJitter120HzContracts() {
        // 1. Send-to-top stage spacer & decorated top target math
        val usableH = 1800
        val userH = 160
        val peek = 240
        assertEquals(
            1640,
            ChatScrollMath.computeSendStageSpacerPx(usableH, activeTurnHeightPx = userH, userBubbleHeightPx = userH, longPromptContextPeekPx = peek),
        )
        assertEquals(
            820,
            ChatScrollMath.computeSendStageSpacerPx(usableH, activeTurnHeightPx = 980, userBubbleHeightPx = userH, longPromptContextPeekPx = peek),
        )
        assertEquals(
            0,
            ChatScrollMath.computeSendStageSpacerPx(usableH, activeTurnHeightPx = 2200, userBubbleHeightPx = userH, longPromptContextPeekPx = peek),
        )
        assertEquals(
            120,
            ChatScrollMath.computeSendStageTargetDecoratedTopPx(userBubbleHeightPx = userH, topAnchorLimitPx = 120, usableViewportHeightPx = usableH, longPromptContextPeekPx = peek),
        )
        // Ultra-long prompt (> 72% viewport) keeps bottom peek visible
        val tallUserH = 1600
        assertEquals(
            120 - (1600 - peek),
            ChatScrollMath.computeSendStageTargetDecoratedTopPx(userBubbleHeightPx = tallUserH, topAnchorLimitPx = 120, usableViewportHeightPx = usableH, longPromptContextPeekPx = peek),
        )
        assertEquals(
            usableH - peek - 300,
            ChatScrollMath.computeSendStageSpacerPx(usableH, activeTurnHeightPx = tallUserH + 300, userBubbleHeightPx = tallUserH, longPromptContextPeekPx = peek),
        )

        // 2. Source contracts for zero-jitter prose layout, 120Hz refresh rate, and Bot exception
        val root = File(System.getProperty("user.dir") ?: ".").let { cwd ->
            if (File(cwd, "src/main/java").exists()) cwd else File(cwd, "app")
        }
        val inkSrc = File(root, "src/main/java/com/nexusai/app/ui/chat/StreamingInkEngine.kt").readText()
        val mdSrc = File(root, "src/main/java/com/nexusai/app/ui/chat/ChatMarkdownRenderer.kt").readText()
        val sessionSrc = File(root, "src/main/java/com/nexusai/app/ui/chat/SessionTabView.kt").readText()
        val botSrc = File(root, "src/main/java/com/nexusai/app/ui/bot/BotChatDetailView.kt").readText()
        val traceSrc = File(root, "src/main/java/com/nexusai/app/ui/chat/ReasoningTraceCardView.kt").readText()

        assertTrue("StreamingInkEngine must request 120Hz frame rate", inkSrc.contains("DisplayRefreshRateHelper.applyHighFrameRate"))
        assertTrue("SessionTabView must request 120Hz frame rate", sessionSrc.contains("DisplayRefreshRateHelper.applyHighFrameRate"))
        assertTrue("BotChatDetailView must request 120Hz frame rate", botSrc.contains("DisplayRefreshRateHelper.applyHighFrameRate"))
        assertTrue("ReasoningTraceCardView must request 120Hz frame rate", traceSrc.contains("DisplayRefreshRateHelper.applyHighFrameRate"))
        assertTrue("ChatMarkdownRenderer must keep unified ProseRun during streaming", mdSrc.contains("blocks.size > 48"))
        assertTrue("Leading margin bullets/quotes must dissolve with ink alpha", mdSrc.contains("resolveLeadingMarginInkAlpha"))
        assertTrue("SessionTabView must arm send-to-top stage", sessionSrc.contains("armChatSendStage"))
        assertFalse("BotChatDetailView must NEVER arm Chat send-to-top stage", botSrc.contains("armChatSendStage"))
        assertTrue("Bot expanded thinking must use SelectableProseTextView + ink dissolve", botSrc.contains("thinkTv.streamingInkAnimator.prepareContent("))
    }
}
