package com.nexusai.app

import com.nexusai.app.core.GestureHapticGate
import com.nexusai.app.core.HapticsEngine
import com.nexusai.app.ui.bot.voiceSlideToEdit
import com.nexusai.app.ui.components.pullReady
import com.nexusai.app.core.TurnHapticCue
import com.nexusai.app.core.TurnHapticOrchestrator
import com.nexusai.app.core.TurnHapticSnapshot
import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotQuestionCard
import com.nexusai.app.model.BotTakeoverCard
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.HapticConnectStyle
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.ChatPersistence
import com.nexusai.app.ui.bot.buildBotTurnHapticSnapshot
import com.nexusai.app.ui.chat.buildSessionTurnHapticSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class TurnHapticOrchestratorTest {

    private class FakeScheduler {
        var nowMs: Long = 1000L
        private data class Pending(val dueMs: Long, val block: () -> Unit, var cancelled: Boolean = false)
        private val tasks = mutableListOf<Pending>()

        fun schedule(delayMs: Long, block: () -> Unit): () -> Unit {
            val p = Pending(nowMs + delayMs, block)
            tasks.add(p)
            return { p.cancelled = true }
        }

        fun advanceBy(deltaMs: Long) {
            val target = nowMs + deltaMs
            while (true) {
                val next = tasks
                    .filter { !it.cancelled && it.dueMs <= target }
                    .minByOrNull { it.dueMs }
                    ?: break
                tasks.remove(next)
                nowMs = next.dueMs
                next.block()
            }
            nowMs = target
        }
    }

    @Test
    fun pullAndVoiceKeepTheirModeThroughFingerJitter() {
        for (density in listOf(1f, 2.625f, 4f)) {
            var ready = false
            var ticks = 0
            for (distance in listOf(87, 88, 86, 89, 87, 76)) {
                val next = pullReady(distance * density, 88f * density, ready)
                if (next && !ready) ticks++
                ready = next
            }
            assertTrue(ready)
            assertEquals(1, ticks)
            assertFalse(pullReady(75f * density, 88f * density, ready))
        }
        assertFalse(voiceSlideToEdit(41f, false))
        assertTrue(voiceSlideToEdit(43f, false))
        assertTrue(voiceSlideToEdit(36f, true))
        assertFalse(voiceSlideToEdit(31f, true))
    }

    @Test
    fun fastScrubsAreBoundedWithoutDelayingTheFirstDetent() {
        val gate = GestureHapticGate()
        assertTrue(gate.acceptTick(0))
        assertFalse(gate.acceptTick(47))
        assertTrue(gate.acceptTick(48))
        assertTrue(gate.acceptLongPress(100))
        assertFalse(gate.acceptLongPress(109))
        assertFalse(gate.acceptTick(156))
        assertTrue(gate.acceptTick(180))
        assertTrue(gate.acceptLongPress(420))
    }

    @Test
    fun pendingCardWinsOverProgressAndCancelsDelayedTicks() {
        val sched = FakeScheduler()
        val cues = mutableListOf<TurnHapticCue>()
        val orch = TurnHapticOrchestrator({ sched.nowMs }, sched::schedule, { true }, cues::add)
        orch.trackTurn("card")
        val waiting = TurnHapticSnapshot("card", true, "working", listOf("read"),
            pendingInterventionKeys = listOf("ap:1"))
        orch.onTurnSnapshot(waiting)
        sched.advanceBy(500)
        orch.onTurnSnapshot(waiting)
        assertEquals(listOf(TurnHapticCue.INTERVENTION_ALERT), cues)

        orch.trackTurn("delayed", preConnected = true)
        orch.onTurnSnapshot(TurnHapticSnapshot("delayed", true, "working"))
        sched.advanceBy(70)
        orch.onTurnSnapshot(waiting.copy(turnId = "delayed"))
        sched.advanceBy(1000)
        assertEquals(listOf(TurnHapticCue.MODEL_CONNECTED, TurnHapticCue.INTERVENTION_ALERT), cues.takeLast(2))
        orch.onTurnSnapshot(waiting.copy(turnId = "delayed", pendingInterventionKeys = emptyList(),
            answerText = "answer", nonWarningStepKeys = listOf("read", "finish")))
        assertEquals(TurnHapticCue.REASONING_TO_ANSWER, cues.last())
    }

    @Test
    fun stopCancelsTimersAndIgnoresPartialResultsAndLateConnectionUntilRestart() {
        val sched = FakeScheduler()
        val cues = mutableListOf<TurnHapticCue>()
        val orch = TurnHapticOrchestrator({ sched.nowMs }, sched::schedule, { true }, cues::add)
        orch.receiveConnected("a")
        assertTrue(orch.needsSnapshot("a"))
        orch.onTurnSnapshot(TurnHapticSnapshot("a", true, "working"))
        orch.cancelActiveTurns()
        assertFalse(orch.needsSnapshot("a"))
        orch.onTurnSnapshot(TurnHapticSnapshot("a", false, "working", answerText = "partial"))
        orch.receiveConnected("a")
        sched.advanceBy(1000)
        assertEquals(listOf(TurnHapticCue.MODEL_CONNECTED), cues)
        orch.trackTurn("a")
        assertTrue(orch.needsSnapshot("a"))
        assertEquals(1, cues.size)
        orch.receiveConnected("a")
        assertEquals(2, cues.size)
        orch.onTurnSnapshot(TurnHapticSnapshot("a", false, isErrorText = true, isInterruptedText = true))
        orch.onTurnSnapshot(TurnHapticSnapshot("a", false, answerText = "late"))
        assertEquals(2, cues.size)
    }

    @Test
    fun connectedThenFastReasoningEnforcesHeartbeatGapAndNeverSpamsThinkingText() {
        val sched = FakeScheduler()
        val emitted = mutableListOf<Pair<Long, TurnHapticCue>>()
        val orch = TurnHapticOrchestrator(
            clockMs = { sched.nowMs },
            scheduleDelayed = sched::schedule,
            canEmit = { true },
            onEmit = { emitted.add(sched.nowMs to it) },
        )

        orch.trackTurn("m1")
        // 1. Model connected at t=1200ms
        sched.advanceBy(200L)
        orch.onModelConnected("m1")
        assertEquals(listOf(1200L to TurnHapticCue.MODEL_CONNECTED), emitted)

        // 2. First thinking chunk arrives only 60ms later -> must defer to t=1480ms (280ms gap)
        sched.advanceBy(60L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "m1", isRunning = true, thinkingText = "先分析问题"))
        assertEquals(1, emitted.size)

        sched.advanceBy(219L)
        assertEquals(1, emitted.size)
        sched.advanceBy(1L)
        assertEquals(
            listOf(
                1200L to TurnHapticCue.MODEL_CONNECTED,
                1480L to TurnHapticCue.REASONING_ENTER,
            ),
            emitted,
        )

        // 3. Policy 1B: subsequent pure thinking-text streaming produces ZERO additional haptics
        for (i in 1..6) {
            sched.advanceBy(900L)
            orch.onTurnSnapshot(
                TurnHapticSnapshot(
                    turnId = "m1",
                    isRunning = true,
                    thinkingText = "持续深度思考段落 $i ".repeat(40),
                ),
            )
        }
        assertEquals(2, emitted.size)
    }

    @Test
    fun toolStepsEmitUltraFineMicroPulseWithDedupeAndCooldown() {
        val sched = FakeScheduler()
        val emitted = mutableListOf<TurnHapticCue>()
        val orch = TurnHapticOrchestrator(
            clockMs = { sched.nowMs },
            scheduleDelayed = sched::schedule,
            canEmit = { true },
            onEmit = { emitted.add(it) },
        )

        orch.trackTurn("b1", preConnected = true)
        assertEquals(listOf(TurnHapticCue.MODEL_CONNECTED), emitted)

        // Entering reasoning via first tool step -> emits REASONING_ENTER, NOT duplicate micro-pulse
        sched.advanceBy(300L)
        orch.onTurnSnapshot(
            TurnHapticSnapshot(
                turnId = "b1",
                isRunning = true,
                nonWarningStepKeys = listOf("step_read_1"),
            ),
        )
        assertEquals(listOf(TurnHapticCue.MODEL_CONNECTED, TurnHapticCue.REASONING_ENTER), emitted)

        // Updating same step key does NOT re-fire
        sched.advanceBy(1000L)
        orch.onTurnSnapshot(
            TurnHapticSnapshot(
                turnId = "b1",
                isRunning = true,
                nonWarningStepKeys = listOf("step_read_1"),
            ),
        )
        assertEquals(2, emitted.size)

        // New tool step after cooldown fires REASONING_STEP_MICRO
        sched.advanceBy(500L)
        orch.onTurnSnapshot(
            TurnHapticSnapshot(
                turnId = "b1",
                isRunning = true,
                nonWarningStepKeys = listOf("step_read_1", "step_grep_2"),
            ),
        )
        assertEquals(
            listOf(
                TurnHapticCue.MODEL_CONNECTED,
                TurnHapticCue.REASONING_ENTER,
                TurnHapticCue.REASONING_STEP_MICRO,
            ),
            emitted,
        )

        // Rapid burst within 800ms cooldown is coalesced
        sched.advanceBy(300L)
        orch.onTurnSnapshot(
            TurnHapticSnapshot(
                turnId = "b1",
                isRunning = true,
                nonWarningStepKeys = listOf("step_read_1", "step_grep_2", "step_test_3"),
            ),
        )
        assertEquals(3, emitted.size)

        // Next step after cooldown fires cleanly
        sched.advanceBy(600L)
        orch.onTurnSnapshot(
            TurnHapticSnapshot(
                turnId = "b1",
                isRunning = true,
                nonWarningStepKeys = listOf("step_read_1", "step_grep_2", "step_test_3", "step_build_4"),
            ),
        )
        assertEquals(
            listOf(
                TurnHapticCue.MODEL_CONNECTED,
                TurnHapticCue.REASONING_ENTER,
                TurnHapticCue.REASONING_STEP_MICRO,
                TurnHapticCue.REASONING_STEP_MICRO,
            ),
            emitted,
        )
    }

    @Test
    fun sustainedReasoningExhalesIntoAnswerAndLongTaskCompletesWhileFastReplyStaysMinimal() {
        val sched = FakeScheduler()
        val emitted = mutableListOf<TurnHapticCue>()
        val orch = TurnHapticOrchestrator(
            clockMs = { sched.nowMs },
            scheduleDelayed = sched::schedule,
            canEmit = { true },
            onEmit = { emitted.add(it) },
        )

        // A. Fast non-thinking reply (< 4s) -> ONLY MODEL_CONNECTED
        orch.trackTurn("fast")
        sched.advanceBy(180L)
        orch.onModelConnected("fast")
        sched.advanceBy(200L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "fast", isRunning = true, answerText = "你好！"))
        sched.advanceBy(700L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "fast", isRunning = false, answerText = "你好！有什么需要帮忙？"))
        assertEquals(listOf(TurnHapticCue.MODEL_CONNECTED), emitted)

        // B. Long reasoning (>=1.5s) -> answer exhale -> long completion (>=4s)
        emitted.clear()
        orch.trackTurn("deep")
        sched.advanceBy(200L)
        orch.onModelConnected("deep")
        sched.advanceBy(250L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "deep", isRunning = true, thinkingText = "开始推理"))
        sched.advanceBy(1800L)
        orch.onTurnSnapshot(
            TurnHapticSnapshot(
                turnId = "deep",
                isRunning = true,
                thinkingText = "开始推理并完成",
                answerText = "结论如下：",
            ),
        )
        sched.advanceBy(2200L)
        orch.onTurnSnapshot(
            TurnHapticSnapshot(
                turnId = "deep",
                isRunning = false,
                thinkingText = "开始推理并完成",
                answerText = "结论如下：完整方案",
            ),
        )
        assertEquals(
            listOf(
                TurnHapticCue.MODEL_CONNECTED,
                TurnHapticCue.REASONING_ENTER,
                TurnHapticCue.REASONING_TO_ANSWER,
                TurnHapticCue.TURN_COMPLETE,
            ),
            emitted,
        )
    }

    @Test
    fun errorsInterventionsStopsAndBotVsSessionSnapshotsBehaveIdentically() {
        val sched = FakeScheduler()
        val emitted = mutableListOf<TurnHapticCue>()
        val orch = TurnHapticOrchestrator(
            clockMs = { sched.nowMs },
            scheduleDelayed = sched::schedule,
            canEmit = { true },
            onEmit = { emitted.add(it) },
        )

        // 1. Immediate connection error emits TURN_ERROR without MODEL_CONNECTED
        orch.trackTurn("err_1")
        sched.advanceBy(300L)
        val errMsg = ChatMessage(id = "err_1", isUser = false, text = "执行失败：API Key 无效", timestamp = "刚刚")
        orch.onTurnSnapshot(buildSessionTurnHapticSnapshot(errMsg, isRunning = false))
        assertEquals(listOf(TurnHapticCue.TURN_ERROR), emitted)

        // 2. User-interrupted Bot bubble stays silent (no error, no complete)
        emitted.clear()
        orch.trackTurn("stop_1", preConnected = true)
        sched.advanceBy(5000L)
        val stoppedBubble = BotChatBubble(
            id = "stop_1",
            isFromUser = false,
            text = "_（已中断生成）_",
            timestamp = "刚刚",
            deliveryStatus = BotDeliveryStatus.INTERRUPTED,
        )
        orch.onTurnSnapshot(buildBotTurnHapticSnapshot(stoppedBubble))
        assertEquals(listOf(TurnHapticCue.MODEL_CONNECTED), emitted)

        // 3. Bot & Session approval / question / takeover cards emit INTERVENTION_ALERT once each
        emitted.clear()
        orch.trackTurn("bot_card", preConnected = true)
        val cardBubble = BotChatBubble(
            id = "bot_card",
            isFromUser = false,
            text = "",
            timestamp = "刚刚",
            deliveryStatus = BotDeliveryStatus.REPLYING,
            approvalCard = BotApprovalCard("ap_1", "执行命令", "Mac", "rm -rf build", "高风险", ApprovalDecision.PENDING),
            questionCard = BotQuestionCard("q_1", "选哪个方案？", listOf("A", "B"), selectedOption = null),
            takeoverCard = BotTakeoverCard("tk_1", "需要登录", "Mac", "请接管浏览器", isResolved = false),
        )
        orch.onTurnSnapshot(buildBotTurnHapticSnapshot(cardBubble))
        // Repeated re-bind with same unresolved cards must NOT re-fire alert
        orch.onTurnSnapshot(buildBotTurnHapticSnapshot(cardBubble))
        assertEquals(listOf(TurnHapticCue.MODEL_CONNECTED, TurnHapticCue.INTERVENTION_ALERT), emitted)

        // 4. Seeded existing turns and context reset suppress stale haptics
        emitted.clear()
        val oldBubble = BotChatBubble(
            id = "old_1",
            isFromUser = false,
            text = "历史回复",
            thinkingText = "历史思考",
            processSteps = listOf(BotProcessStep("读取文件", "read a.kt", "10ms", "", uid = "u_old")),
            timestamp = "昨天",
            deliveryStatus = BotDeliveryStatus.REPLIED,
        )
        orch.seedExistingTurn(buildBotTurnHapticSnapshot(oldBubble))
        orch.onTurnSnapshot(buildBotTurnHapticSnapshot(oldBubble))
        assertTrue(emitted.isEmpty())

        // 5. Legacy daemon fallback (no explicit turn.phase) still separates connected -> reasoning
        orch.trackTurn("legacy_1")
        val legacyMsg = ChatMessage(id = "legacy_1", isUser = false, text = "", thinkingText = "旧守护进程思考", timestamp = "刚刚")
        orch.onTurnSnapshot(buildSessionTurnHapticSnapshot(legacyMsg, isRunning = true))
        assertEquals(listOf(TurnHapticCue.MODEL_CONNECTED), emitted)
        sched.advanceBy(TurnHapticOrchestrator.MIN_CONNECT_TO_REASONING_GAP_MS)
        assertEquals(listOf(TurnHapticCue.MODEL_CONNECTED, TurnHapticCue.REASONING_ENTER), emitted)

        // 6. Haptics master switch & reset safety
        var allowed = false
        val gatedEmitted = mutableListOf<TurnHapticCue>()
        val gatedOrch = TurnHapticOrchestrator(
            clockMs = { sched.nowMs },
            scheduleDelayed = sched::schedule,
            canEmit = { allowed },
            onEmit = { gatedEmitted.add(it) },
        )
        gatedOrch.trackTurn("muted_1", preConnected = true)
        assertTrue(gatedEmitted.isEmpty())
        assertFalse(HapticsEngine.effortIntensitySpec(com.nexusai.app.model.ReasoningEffort.NONE).amplitude <= 0)
    }

    @Test
    fun connectStylesProvideDistinctSculptedWaveformsPersistAndKeepSettingsConcise() {
        assertEquals(280L, TurnHapticOrchestrator.MIN_CONNECT_TO_REASONING_GAP_MS)
        assertEquals(
            listOf(HapticConnectStyle.MAGNETIC, HapticConnectStyle.WARM_PULSE, HapticConnectStyle.CHARGE_LOCK),
            HapticConnectStyle.entries,
        )

        val specA = HapticsEngine.connectWaveformSpec(HapticConnectStyle.MAGNETIC)
        val specB = HapticsEngine.connectWaveformSpec(HapticConnectStyle.WARM_PULSE)
        val specC = HapticsEngine.connectWaveformSpec(HapticConnectStyle.CHARGE_LOCK)

        for (spec in listOf(specA, specB, specC)) {
            assertEquals(spec.timingsMs.size, spec.amplitudes.size)
            assertTrue("Connect waveform must be multi-pulse for tangible engagement", spec.amplitudes.count { it > 0 } >= 2)
            assertTrue("Connect waveform peak amplitude must be clearly felt", (spec.amplitudes.maxOrNull() ?: 0) >= 175)
        }
        assertFalse(specA.emitsSendPulse)
        assertFalse(specB.emitsSendPulse)
        assertTrue(specC.emitsSendPulse)
        assertEquals(3, specC.amplitudes.count { it > 0 })

        val prevStyle = AppStore.hapticConnectStyle
        val prevEnabled = AppStore.hapticsEnabled
        try {
            AppStore.setHapticConnectStyle(HapticConnectStyle.CHARGE_LOCK)
            assertEquals(HapticConnectStyle.CHARGE_LOCK, AppStore.hapticConnectStyle)
            assertEquals(HapticConnectStyle.CHARGE_LOCK, HapticsEngine.connectStyle)

            val snap = ChatPersistence.captureCurrentSnapshot()
            assertEquals(HapticConnectStyle.CHARGE_LOCK, snap.hapticConnectStyle)
            val baos = ByteArrayOutputStream()
            ChatPersistence.saveToStream(baos, snap)
            val restored = ChatPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))
            assertNotNull(restored)
            assertEquals(HapticConnectStyle.CHARGE_LOCK, restored!!.hapticConnectStyle)
            assertEquals(HapticConnectStyle.CHARGE_LOCK, HapticsEngine.connectStyle)

            AppStore.setHapticConnectStyle(HapticConnectStyle.WARM_PULSE)
            assertEquals(HapticConnectStyle.WARM_PULSE, HapticsEngine.connectStyle)
        } finally {
            AppStore.setHapticsEnabled(prevEnabled)
            AppStore.setHapticConnectStyle(prevStyle)
        }

        // Interaction settings page keeps concise segmented controls without verbose explanatory subtitles.
        val settingsFile = listOf(
            File("src/main/java/com/nexusai/app/ui/chat/SettingsView.kt"),
            File("app/src/main/java/com/nexusai/app/ui/chat/SettingsView.kt"),
        ).firstOrNull { it.isFile }
        assertNotNull(settingsFile)
        val settingsSrc = settingsFile!!.readText()
        val start = settingsSrc.indexOf("SettingsRoute.INTERACTION ->")
        val end = settingsSrc.indexOf("SettingsRoute.DATA_STORAGE ->", start)
        assertTrue(start > 0 && end > start)
        val interactionBlock = settingsSrc.substring(start, end)
        assertTrue(interactionBlock.contains("HapticConnectStyle.entries"))
        assertFalse("Interaction settings should stay concise without rowSubtitle clutter", interactionBlock.contains("rowSubtitle"))
        assertFalse("Interaction settings should stay concise without footer wall-of-text", interactionBlock.contains("addSectionFooter"))
    }

    @Test
    fun reasoningConclusionReliablyFiresAcrossShortReasoningToolSpacerSeededAndRegeneratedTurns() {
        val sched = FakeScheduler()
        val emitted = mutableListOf<TurnHapticCue>()
        val orch = TurnHapticOrchestrator(
            clockMs = { sched.nowMs },
            scheduleDelayed = sched::schedule,
            canEmit = { true },
            onEmit = { emitted.add(it) },
        )

        // 1. Short reasoning (< 1.5s) -> conclusion fires REASONING_TO_ANSWER, finish fires TURN_COMPLETE (< 4s)
        orch.trackTurn("quick_r", preConnected = true)
        sched.advanceBy(300L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "quick_r", isRunning = true, thinkingText = "快速分析"))
        sched.advanceBy(600L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "quick_r", isRunning = true, thinkingText = "快速分析", answerText = "结论：方案 A"))
        assertEquals(
            listOf(
                TurnHapticCue.MODEL_CONNECTED,
                TurnHapticCue.REASONING_ENTER,
                TurnHapticCue.REASONING_TO_ANSWER,
            ),
            emitted,
        )
        sched.advanceBy(800L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "quick_r", isRunning = false, thinkingText = "快速分析", answerText = "结论：方案 A。"))
        assertEquals(
            listOf(
                TurnHapticCue.MODEL_CONNECTED,
                TurnHapticCue.REASONING_ENTER,
                TurnHapticCue.REASONING_TO_ANSWER,
                TurnHapticCue.TURN_COMPLETE,
            ),
            emitted,
        )

        // 2. Tool step 100ms before conclusion defers REASONING_TO_ANSWER instead of swallowing it
        emitted.clear()
        orch.trackTurn("tool_r", preConnected = true)
        sched.advanceBy(300L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "tool_r", isRunning = true, nonWarningStepKeys = listOf("s1")))
        sched.advanceBy(500L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "tool_r", isRunning = true, nonWarningStepKeys = listOf("s1", "s2")))
        assertEquals(
            listOf(TurnHapticCue.MODEL_CONNECTED, TurnHapticCue.REASONING_ENTER, TurnHapticCue.REASONING_STEP_MICRO),
            emitted,
        )
        sched.advanceBy(100L)
        orch.onTurnSnapshot(
            TurnHapticSnapshot(
                turnId = "tool_r",
                isRunning = true,
                nonWarningStepKeys = listOf("s1", "s2"),
                answerText = "最终结论",
            ),
        )
        assertEquals(3, emitted.size)
        sched.advanceBy(TurnHapticOrchestrator.MIN_CUE_SPACER_MS)
        assertEquals(
            listOf(
                TurnHapticCue.MODEL_CONNECTED,
                TurnHapticCue.REASONING_ENTER,
                TurnHapticCue.REASONING_STEP_MICRO,
                TurnHapticCue.REASONING_TO_ANSWER,
            ),
            emitted,
        )

        // 3. Seeded in-progress reasoning turn fires REASONING_TO_ANSWER immediately on conclusion
        emitted.clear()
        orch.seedExistingTurn(TurnHapticSnapshot(turnId = "seeded_r", isRunning = true, thinkingText = "持续推理中"))
        sched.advanceBy(200L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "seeded_r", isRunning = true, thinkingText = "持续推理中", answerText = "结论已出"))
        assertEquals(listOf(TurnHapticCue.REASONING_TO_ANSWER), emitted)

        // 4. Regenerated message reusing same turnId resets finished state; brief 1-line finish avoids double-buzz
        emitted.clear()
        orch.trackTurn("quick_r", preConnected = true)
        sched.advanceBy(300L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "quick_r", isRunning = true, thinkingText = "重新推理"))
        sched.advanceBy(400L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "quick_r", isRunning = true, thinkingText = "重新推理", answerText = "新结论"))
        sched.advanceBy(120L)
        orch.onTurnSnapshot(TurnHapticSnapshot(turnId = "quick_r", isRunning = false, thinkingText = "重新推理", answerText = "新结论。"))
        assertEquals(
            listOf(TurnHapticCue.MODEL_CONNECTED, TurnHapticCue.REASONING_ENTER, TurnHapticCue.REASONING_TO_ANSWER),
            emitted,
        )
    }
}
