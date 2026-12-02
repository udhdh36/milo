package com.nexusai.app

import com.nexusai.app.core.BotAvatarAction
import com.nexusai.app.core.BotAvatarEyeStyle
import com.nexusai.app.core.BotAvatarMood
import com.nexusai.app.core.BotAvatarMotionController
import com.nexusai.app.core.BotAvatarMotionEngine
import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotBubbleReaction
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotReplyRhythm
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.BotSideChat
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.BotPersistence
import com.nexusai.app.ui.bot.BotBubbleChangeMode
import com.nexusai.app.ui.bot.BotBubbleDiffHelper
import com.nexusai.app.ui.bot.BotBubbleRenderSig
import com.nexusai.app.ui.bot.resolveBotPresenceEmoji
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class BotPresenceAndReactionsTest {

    @Test
    fun wireCodecRoundTripsBotPresenceReactionsThinkingAndRhythm() {
        val bubble = BotChatBubble(
            id = "ba_live",
            isFromUser = false,
            text = "",
            timestamp = "刚刚",
            speakerBotId = "bot_arch",
            deliveryStatus = BotDeliveryStatus.REPLYING,
            thinkingText = "先排查一下状态机",
            activityLabel = "正在翻看 engine.go…",
            reactions = listOf(
                BotBubbleReaction(emoji = "👀", actorId = "bot_arch", isFromUser = false, createdAtMs = 1234L),
                BotBubbleReaction(emoji = "👍", actorId = "user", isFromUser = true, createdAtMs = 5678L),
            ),
        )
        val decodedBubble = MiloWireCodec.decodeBotBubble(MiloWireCodec.encodeBotBubble(bubble))
        assertEquals("先排查一下状态机", decodedBubble.thinkingText)
        assertEquals("正在翻看 engine.go…", decodedBubble.activityLabel)
        assertEquals(2, decodedBubble.reactions.size)
        assertEquals("👀", decodedBubble.reactions[0].emoji)
        assertEquals("👍", decodedBubble.reactions[1].emoji)
        assertTrue(decodedBubble.reactions[1].isFromUser)

        val userBubble = BotChatBubble(
            id = "bu_read",
            isFromUser = true,
            text = "看看状态",
            timestamp = "刚刚",
            deliveryStatus = BotDeliveryStatus.READ,
        )
        assertEquals(BotDeliveryStatus.READ, MiloWireCodec.decodeBotBubble(MiloWireCodec.encodeBotBubble(userBubble)).deliveryStatus)

        val bot = BotContact(
            id = "bot_r",
            name = "搭档",
            roleTag = "协作",
            category = "研发",
            model = "Claude 4.6 Opus",
            avatarColor = 0xFF171922.toInt(),
            avatarGlyph = "M",
            isStarred = false,
            statusText = "在线",
            replyRhythm = BotReplyRhythm.NATURAL,
        )
        assertEquals(BotReplyRhythm.NATURAL, MiloWireCodec.decodeBot(MiloWireCodec.encodeBot(bot)).replyRhythm)

        val conv = BotConversation(
            botId = "bot_r",
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(bubble),
            id = "bconv_live",
            title = "搭档",
            kind = BotConvKind.DIRECT,
            runState = BotRunState.RUNNING,
            liveStatusText = "正在翻看 engine.go…",
            liveEmoji = "📖",
            liveAction = "book_scan",
            liveEye = "skeptic_slant",
        )
        val decodedConv = MiloWireCodec.decodeBotConversation(MiloWireCodec.encodeBotConversation(conv))
        assertEquals("正在翻看 engine.go…", decodedConv.liveStatusText)
        assertEquals("📖", decodedConv.liveEmoji)
        assertEquals("book_scan", decodedConv.liveAction)
        assertEquals("skeptic_slant", decodedConv.liveEye)
        assertEquals("正在翻看 engine.go…", decodedConv.cleanPreviewBody())

        val deltaObj = JSONObject().apply {
            put("rev", 42L)
            put("kind", "botActivity")
            put("botConvId", "bconv_live")
            put("bubbleId", "ba_live")
            put("activityLabel", "正在运行测试验证…")
            put("liveStatusText", "正在运行测试验证…")
            put("liveEmoji", "🧪")
            put("liveAction", "test_lab_check")
            put("liveEye", "skeptic_slant")
        }
        val delta = MiloWireCodec.decodeDelta(deltaObj)
        assertEquals("botActivity", delta.kind)
        assertEquals("正在运行测试验证…", delta.activityLabel)
        assertEquals("正在运行测试验证…", delta.liveStatusText)
        assertEquals("🧪", delta.liveEmoji)
        assertEquals("test_lab_check", delta.liveAction)
        assertEquals("skeptic_slant", delta.liveEye)
    }

    @Test
    fun botPersistenceV4RoundTripsReactionsThinkingAndRhythmSafely() {
        val bot = BotContact(
            id = "bot_p4",
            name = "架构师",
            roleTag = "研发",
            category = "研发",
            model = "Claude 4.6 Opus",
            avatarColor = 0xFF222222.toInt(),
            avatarGlyph = "A",
            isStarred = false,
            statusText = "在线",
            replyRhythm = BotReplyRhythm.NATURAL,
        )
        val conv = BotConversation(
            botId = "bot_p4",
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bu_sending",
                    isFromUser = true,
                    text = "你好",
                    timestamp = "刚刚",
                    deliveryStatus = BotDeliveryStatus.SENDING,
                    reactions = listOf(BotBubbleReaction("👀", "bot_p4", isFromUser = false, createdAtMs = 99L)),
                ),
                BotChatBubble(
                    id = "ba_think",
                    isFromUser = false,
                    text = "你好，收到！",
                    timestamp = "刚刚",
                    deliveryStatus = BotDeliveryStatus.REPLIED,
                    thinkingText = "这是一段持久化思考",
                    activityLabel = "瞬态活动不应残留",
                    reactions = listOf(BotBubbleReaction("👍", "user", isFromUser = true, createdAtMs = 100L)),
                ),
            ),
            id = "bconv_p4",
            title = "架构师",
        )

        val baos = ByteArrayOutputStream()
        BotPersistence.saveToStream(baos, listOf(bot), listOf(conv))
        val loaded = BotPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))!!

        assertEquals(BotReplyRhythm.NATURAL, loaded.first.single().replyRhythm)
        val loadedMsgs = loaded.second.single().messages
        assertEquals(BotDeliveryStatus.SENT, loadedMsgs[0].deliveryStatus)
        assertTrue(loadedMsgs[0].reactions.isEmpty())
        assertEquals("这是一段持久化思考", loadedMsgs[1].thinkingText)
        assertNull(loadedMsgs[1].activityLabel)
        assertEquals("👍", loadedMsgs[1].reactions.single().emoji)

        // Running status emoji mapping: rich icons while active, daemon liveEmoji takes priority, disappears once IDLE
        assertNull(resolveBotPresenceEmoji(BotRunState.IDLE, "正在输入…", null, false, false, false, liveEmoji = "💡"))
        assertEquals("👀", resolveBotPresenceEmoji(BotRunState.RUNNING, "已读", null, false, false, false))
        assertEquals("⌨️", resolveBotPresenceEmoji(BotRunState.RUNNING, "正在输入…", null, false, true, false))
        assertEquals("📖", resolveBotPresenceEmoji(BotRunState.RUNNING, "正在翻看 engine.go…", "正在翻看 engine.go…", false, false, true))
        assertEquals("⚡", resolveBotPresenceEmoji(BotRunState.RUNNING, "正在执行命令…", "正在执行命令…", false, false, true))
        assertEquals("🤔", resolveBotPresenceEmoji(BotRunState.RUNNING, "正在思考…", null, true, false, false))
        assertEquals("✋", resolveBotPresenceEmoji(BotRunState.APPROVAL_PAUSED, null, null, false, false, false))
        assertEquals("☕", resolveBotPresenceEmoji(BotRunState.RUNNING, "正在输入…", null, false, true, false, liveEmoji = "☕"))

        // Verify all 54 kinetic mascot actions and 10 vector eye styles produce finite, bounded, silky poses
        assertEquals(54, BotAvatarAction.entries.size)
        assertEquals(10, BotAvatarEyeStyle.entries.size)
        for (action in BotAvatarAction.entries) {
            assertTrue(action.labelZh.isNotBlank())
            assertEquals(action, BotAvatarAction.fromWireKey(action.wireKey))
            for (frac in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
                val pose = BotAvatarMotionEngine.evaluate(action, action.naturalCycleSec * frac)
                assertTrue(pose.bodyDx.isFinite() && pose.bodyDy.isFinite())
                assertTrue(pose.bodyScaleX in 0.7f..1.35f)
                assertTrue(pose.bodyScaleY in 0.7f..1.35f)
                assertTrue(kotlin.math.abs(pose.bodyRotDeg) <= 22f)
            }
        }
        for (eye in BotAvatarEyeStyle.entries) {
            assertEquals(eye, BotAvatarEyeStyle.fromWireKey(eye.wireKey))
        }
        // Composable Action × Eye override produces target eye style
        val composedPose = BotAvatarMotionEngine.evaluate(
            BotAvatarAction.HAPPY_NOD,
            0.3,
            eyeOverride = BotAvatarEyeStyle.GENTLE_COMFORT,
        )
        assertEquals(BotAvatarEyeStyle.GENTLE_COMFORT, composedPose.eyeStyle)

        // Tone-matched afterglow never blindly cheers on errors, apologies, or comfort
        assertEquals(
            BotAvatarAction.FACEPALM_SIGH to BotAvatarEyeStyle.CHEVRON_SQUEEZE,
            BotAvatarMotionEngine.resolveCompletionAfterglow(BotAvatarAction.TYPING_GROOVE, null, failedOrInterrupted = true),
        )
        assertEquals(
            BotAvatarAction.COMFORT_SWAY to BotAvatarEyeStyle.GENTLE_COMFORT,
            BotAvatarMotionEngine.resolveCompletionAfterglow(BotAvatarAction.COMFORT_SWAY, BotAvatarEyeStyle.GENTLE_COMFORT, failedOrInterrupted = false),
        )
        assertEquals(
            BotAvatarAction.CELEBRATE_CHEER to BotAvatarEyeStyle.HAPPY_ARC,
            BotAvatarMotionEngine.resolveCompletionAfterglow(BotAvatarAction.CELEBRATE_CHEER, null, failedOrInterrupted = false),
        )

        assertEquals(BotAvatarMood.READING, BotAvatarMotionEngine.resolveMoodForActivity(true, false, "正在翻看 engine.go…", null, false, false, true))
        assertEquals(BotAvatarMood.COMMAND, BotAvatarMotionEngine.resolveMoodForActivity(true, false, "正在执行命令…", null, false, false, true))
        assertEquals(BotAvatarMood.BROWSING, BotAvatarMotionEngine.resolveMoodForActivity(true, false, "正在查资料…", null, false, false, true))
        assertEquals(BotAvatarMood.TESTING, BotAvatarMotionEngine.resolveMoodForActivity(true, false, "正在运行测试验证…", null, false, false, true))

        val ctrl = BotAvatarMotionController()
        ctrl.applyPhaseSeed("bot_alpha")
        ctrl.setLiveExpression(BotAvatarAction.HEAD_SHAKE_NO, BotAvatarEyeStyle.WIDE_SURPRISE)
        ctrl.pulseSpeechPunctuation('？')
        repeat(20) { ctrl.step(1.0 / 60.0) }
        assertTrue(ctrl.isActivelyAnimating)
        assertEquals(BotAvatarAction.HEAD_SHAKE_NO, ctrl.currentAction)
        ctrl.setLiveExpression(null, null)
        ctrl.setMood(BotAvatarMood.IDLE)
        repeat(90) { ctrl.step(1.0 / 60.0) }
        assertFalse(ctrl.isActivelyAnimating)
    }

    @Test
    fun userReactionToggleLearnsMainChatPreferenceAndIsolatesSideChat() {
        val conv = AppStore.botConversations.first { it.kind == BotConvKind.DIRECT }
        val bot = AppStore.botById(conv.botId)!!
        val origMem = bot.memoryMarkdown
        val origMems = bot.memories.toList()
        val origAuto = bot.autoUpdateMemory
        val origMsgs = conv.messages.toList()
        val origSides = conv.sideChats.toList()
        val origSideId = conv.activeSideChatId
        val origRhythm = bot.replyRhythm

        try {
            AppStore.setBotAutoUpdateMemory(bot.id, true)
            assertTrue(AppStore.setBotReplyRhythm(bot.id, BotReplyRhythm.NATURAL))
            assertEquals(BotReplyRhythm.NATURAL, AppStore.botById(bot.id)!!.replyRhythm)

            val mainBotBubble = BotChatBubble(
                id = "ba_react_main",
                isFromUser = false,
                text = "已定位到渲染抖动根因并给出修复方案",
                timestamp = "刚刚",
                speakerBotId = bot.id,
            )
            conv.activeSideChatId = null
            conv.messages.add(mainBotBubble)

            assertTrue(AppStore.toggleBotBubbleReaction(conv.id, mainBotBubble.id, "👍"))
            assertTrue(conv.messages.last().reactions.any { it.isFromUser && it.emoji == "👍" })
            assertTrue(AppStore.botById(bot.id)!!.memoryMarkdown.contains("正向反馈（👍）"))

            // Second toggle removes user reaction
            assertTrue(AppStore.toggleBotBubbleReaction(conv.id, mainBotBubble.id, "👍"))
            assertFalse(conv.messages.last().reactions.any { it.isFromUser && it.emoji == "👍" })

            // Side chat reaction MUST NOT pollute MEMORY.md
            val sideBubble = BotChatBubble(
                id = "ba_react_side",
                isFromUser = false,
                text = "旁聊实验独特内容XYZ",
                timestamp = "刚刚",
                speakerBotId = bot.id,
            )
            val side = BotSideChat(id = "sc_react_test", title = "实验", messages = mutableListOf(sideBubble))
            conv.sideChats.add(side)
            conv.activeSideChatId = side.id
            assertTrue(AppStore.toggleBotBubbleReaction(conv.id, sideBubble.id, "🔥"))
            assertFalse(AppStore.botById(bot.id)!!.memoryMarkdown.contains("旁聊实验独特内容XYZ"))
        } finally {
            conv.activeSideChatId = origSideId
            conv.messages.clear()
            conv.messages.addAll(origMsgs)
            conv.sideChats.clear()
            conv.sideChats.addAll(origSides)
            AppStore.setBotReplyRhythm(bot.id, origRhythm)
            AppStore.setBotAutoUpdateMemory(bot.id, origAuto)
            AppStore.updateBotMemoryMarkdown(bot.id, origMem)
            val idx = AppStore.bots.indexOfFirst { it.id == bot.id }
            if (idx >= 0) {
                AppStore.bots[idx] = AppStore.bots[idx].copy(memories = origMems.toMutableList())
            }
        }
    }

    @Test
    fun botStreamingTraceExpandAndCollapseRebindReliably() {
        val conv = AppStore.botConversations.first { it.kind == BotConvKind.DIRECT }
        val origMsgs = conv.messages.toList()
        val origSideId = conv.activeSideChatId
        try {
            conv.activeSideChatId = null
            val stepRunning = BotProcessStep(
                uid = "step_1",
                title = "查看 herman_tweets.js",
                command = "cat /tmp/herman_tweets.json",
                durationLabel = "运行中",
                outputLog = "",
            )
            val initial = BotChatBubble(
                id = "ba_stream_toggle_test",
                isFromUser = false,
                text = "",
                timestamp = "刚刚",
                speakerBotId = conv.botId,
                deliveryStatus = BotDeliveryStatus.REPLYING,
                thinkingText = "Failure tied to third-party quota exhaustion.",
                activityLabel = "正在查看 herman_tweets.js…",
                processSteps = listOf(stepRunning),
                isProcessExpanded = false,
            )
            conv.messages.add(initial)

            val sigCollapsed = BotBubbleRenderSig.fromBubble(conv.messages.last())
            assertTrue(sigCollapsed.isPresenceOnly)
            assertFalse(sigCollapsed.isProcessExpanded)

            // 1. Expand while streaming presence-only bubble: creates a new copy & forces FULL_REBIND
            AppStore.toggleProcessExpanded(conv.id, initial.id)
            val expandedBubble = conv.messages.last()
            assertNotSame(initial, expandedBubble)
            assertTrue(expandedBubble.isProcessExpanded)
            val sigExpanded = BotBubbleRenderSig.fromBubble(expandedBubble)
            assertEquals(
                BotBubbleChangeMode.FULL_REBIND,
                BotBubbleDiffHelper.classifyChange(
                    oldSig = sigCollapsed,
                    newSig = sigExpanded,
                    oldDisplayedText = "",
                    newDisplayedText = "",
                    metaUnchanged = true,
                    isFlashing = false,
                ),
            )

            // 2. Active thinking/step streaming while expanded stays STREAM_IN_PLACE so views aren't detached mid-tap
            val stepDone = stepRunning.copy(durationLabel = "已完成")
            val expandedUpdated = expandedBubble.copy(
                thinkingText = expandedBubble.thinkingText + "\nChecking output.",
                processSteps = listOf(stepDone),
            )
            val sigExpandedUpdated = BotBubbleRenderSig.fromBubble(expandedUpdated)
            assertEquals(
                BotBubbleChangeMode.STREAM_IN_PLACE,
                BotBubbleDiffHelper.classifyChange(
                    oldSig = sigExpanded,
                    newSig = sigExpandedUpdated,
                    oldDisplayedText = "",
                    newDisplayedText = "",
                    metaUnchanged = true,
                    isFlashing = false,
                ),
            )

            // 3. Collapse while streaming presence-only bubble MUST trigger FULL_REBIND (not SAME or STREAM_IN_PLACE)
            AppStore.toggleProcessExpanded(conv.id, initial.id)
            val collapsedAgain = conv.messages.last()
            assertNotSame(expandedBubble, collapsedAgain)
            assertFalse(collapsedAgain.isProcessExpanded)
            val sigCollapsedAgain = BotBubbleRenderSig.fromBubble(collapsedAgain)
            assertEquals(
                BotBubbleChangeMode.FULL_REBIND,
                BotBubbleDiffHelper.classifyChange(
                    oldSig = sigExpanded,
                    newSig = sigCollapsedAgain,
                    oldDisplayedText = "",
                    newDisplayedText = "",
                    metaUnchanged = true,
                    isFlashing = false,
                ),
            )

            // 4. Even if a caller ever mutates isProcessExpanded in-place, immutable sig diffing still forces FULL_REBIND
            val aliased = initial.copy(isProcessExpanded = true)
            val beforeMutSig = BotBubbleRenderSig.fromBubble(aliased)
            aliased.isProcessExpanded = false
            val afterMutSig = BotBubbleRenderSig.fromBubble(aliased)
            assertEquals(
                BotBubbleChangeMode.FULL_REBIND,
                BotBubbleDiffHelper.classifyChange(
                    oldSig = beforeMutSig,
                    newSig = afterMutSig,
                    oldDisplayedText = "",
                    newDisplayedText = "",
                    metaUnchanged = true,
                    isFlashing = false,
                ),
            )

            // 5. While streaming partial text, toggling trace expand/collapse or mutating approval card forces FULL_REBIND
            val streamingWithText = initial.copy(
                text = "正在分析中",
                isProcessExpanded = true,
                approvalCard = BotApprovalCard(
                    id = "appr_stream_test",
                    title = "执行脚本",
                    riskLabel = "高危",
                    hostName = "Mac",
                    commandPreview = "rm -rf /tmp/x",
                    decision = ApprovalDecision.PENDING,
                ),
            )
            val textExpandedSig = BotBubbleRenderSig.fromBubble(streamingWithText)
            val textCollapsedSig = BotBubbleRenderSig.fromBubble(streamingWithText.copy(isProcessExpanded = false))
            assertEquals(
                BotBubbleChangeMode.FULL_REBIND,
                BotBubbleDiffHelper.classifyChange(
                    oldSig = textExpandedSig,
                    newSig = textCollapsedSig,
                    oldDisplayedText = "正在分析中",
                    newDisplayedText = "正在分析中",
                    metaUnchanged = true,
                    isFlashing = false,
                ),
            )
            val textNextChunkSig = BotBubbleRenderSig.fromBubble(streamingWithText.copy(text = "正在分析中，请稍候"))
            assertEquals(
                BotBubbleChangeMode.STREAM_IN_PLACE,
                BotBubbleDiffHelper.classifyChange(
                    oldSig = textExpandedSig,
                    newSig = textNextChunkSig,
                    oldDisplayedText = "正在分析中",
                    newDisplayedText = "正在分析中，请稍候",
                    metaUnchanged = true,
                    isFlashing = false,
                ),
            )
            streamingWithText.approvalCard!!.decision = ApprovalDecision.APPROVED
            val textApprovedSig = BotBubbleRenderSig.fromBubble(streamingWithText)
            assertEquals(
                BotBubbleChangeMode.FULL_REBIND,
                BotBubbleDiffHelper.classifyChange(
                    oldSig = textExpandedSig,
                    newSig = textApprovedSig,
                    oldDisplayedText = "正在分析中",
                    newDisplayedText = "正在分析中",
                    metaUnchanged = true,
                    isFlashing = false,
                ),
            )

            // 6. Remote botConv delta preserves local isProcessExpanded state instead of snapping it shut
            AppStore.toggleProcessExpanded(conv.id, initial.id)
            assertTrue(conv.messages.last().isProcessExpanded)
            val remoteConv = conv.copy(
                messages = conv.messages.map { b ->
                    if (b.id == initial.id) b.copy(isProcessExpanded = false, text = "已完成排查") else b
                }.toMutableList(),
            )
            val remoteDeltaJson = JSONObject().apply {
                put("rev", 999L)
                put("kind", "botConv")
                put("botConv", MiloWireCodec.encodeBotConversation(remoteConv))
            }
            AppStore.applyRemoteDelta(MiloWireCodec.decodeDelta(remoteDeltaJson))
            val mergedConv = AppStore.botConversations.first { it.id == conv.id }
            val mergedBubble = mergedConv.messages.first { it.id == initial.id }
            assertTrue(mergedBubble.isProcessExpanded)
            assertEquals("已完成排查", mergedBubble.text)
        } finally {
            val cur = AppStore.botConversations.first { it.id == conv.id }
            cur.activeSideChatId = origSideId
            cur.messages.clear()
            cur.messages.addAll(origMsgs)
        }
    }
}
