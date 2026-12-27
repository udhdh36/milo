package com.nexusai.app

import com.nexusai.app.core.AttachmentMediaPreview
import com.nexusai.app.core.BotAvatarMotionController
import com.nexusai.app.core.CounterReplayWindow
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.model.BotBubbleReaction
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotProcessStep
import com.nexusai.app.model.BotTicketStatus
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.BotPersistence
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class DeepAuditAndroidFixesTest {

    @Test
    fun nativeHostJniLoadedAndEdgeCasesSafe() {
        assertTrue("Host C++20 JNI libuiphysics must be loaded in JVM unit tests", NativePhysicsEngine.isNativeLoaded)

        // Negative currentCount and NaN floats must never trigger SIGABRT or C++ UB
        assertEquals(0, NativePhysicsEngine.resolveDockSlot(50f, 50f, 0f, 0f, 200f, 100f, -3, 5))
        assertEquals(-1, NativePhysicsEngine.resolveDockSlot(Float.NaN, 50f, 0f, 0f, 200f, 100f, 2, 5))
        val spring = NativePhysicsEngine.stepSpring(Float.NaN, 100f, Float.POSITIVE_INFINITY, 380f, 0.88f, Float.NaN)
        assertTrue(spring.position.isFinite() && spring.velocity.isFinite())

        // Unsigned 64-bit seq with sign bit set (-1L == 0xFFFFFFFFFFFFFFFFULL) must seal & open identically
        val key = ByteArray(32) { (it + 7).toByte() }
        val pt = "milo-unsigned-counter-check".toByteArray(Charsets.UTF_8)
        val sealed = NativePhysicsEngine.sessionSealCounter(key, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, -1L, pt)
        assertNotNull("Unsigned high-bit counter must seal in C++20 JNI", sealed)
        val win = CounterReplayWindow()
        val opened = NativePhysicsEngine.sessionOpenCounter(key, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, win, sealed!!)
        assertEquals("milo-unsigned-counter-check", String(opened!!, Charsets.UTF_8))

        // Int.MIN_VALUE hashCode seed ("polygenelubricants".hashCode() == Int.MIN_VALUE) must never throw AIOOBE
        val motion = BotAvatarMotionController()
        assertEquals(Int.MIN_VALUE, "polygenelubricants".hashCode())
        motion.applyPhaseSeed("polygenelubricants")
        assertNotNull(motion.triggerRandomFunAction())
    }

    @Test
    fun unrecognizedServerIdPinningFailsClosedAndSampleSizeCaps50Mp() {
        val prevHosts = MiloRemoteClient.getSavedPairedHosts()
        try {
            MiloRemoteClient.savePairedHost(
                MiloRemoteClient.PairedHostRecord(
                    id = "srv_known_mac",
                    name = "Studio-Mac",
                    wsUrl = "ws://192.168.1.20:8787/ws",
                    deviceToken = "tok_test_1",
                    serverId = "srv_known_mac",
                    hostPubKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                    osKind = HostOsKind.MACOS,
                ),
            )
            try {
                MiloRemoteClient.effectivePinnedPubKey("ws://192.168.1.99:8787/ws", "srv_evil_mitm")
                fail("Unrecognized serverId on non-loopback ws:// must fail closed when saved hosts exist")
            } catch (expected: SecurityException) {
                assertTrue(expected.message.orEmpty().contains("unrecognized_server_id"))
            }
        } finally {
            MiloRemoteClient.removePairedHost("srv_known_mac")
            prevHosts.forEach { MiloRemoteClient.savePairedHost(it) }
        }

        // 50MP photo (6000x8000) and tall stitched screenshot (1080x25000) must stay <= 4096px and <= 16MP
        val s50 = AttachmentMediaPreview.calculateInSampleSize(6000, 8000, 1080, 2400)
        assertTrue((6000 / s50) <= 4096 && (8000 / s50) <= 4096)
        assertTrue((6000L / s50) * (8000L / s50) <= 16_777_216L)

        val sTall = AttachmentMediaPreview.calculateInSampleSize(1080, 25000, 1080, 2400)
        assertTrue((25000 / sTall) <= 4096)
    }

    @Test
    fun wireCodecFailedTicketSectionNameTextReplaceAndBotReactionsPersist() {
        val convJson = JSONObject(
            """
            {
              "id": "bconv_failed_tk",
              "botId": "bot_chief",
              "title": "总控",
              "messageSeq": 17,
              "tickets": [
                {"id": "tk_f", "title": "子任务", "engineName": "Codex", "status": "FAILED", "summary": "超时"}
              ],
              "queuedPrompts": [
                {"id": "qp_t", "text": "继续", "createdAt": "刚刚", "topicId": "topic_alpha"}
              ]
            }
            """.trimIndent(),
        )
        val decodedConv = MiloWireCodec.decodeBotConversation(convJson)
        assertEquals(BotTicketStatus.FAILED, decodedConv.tickets.single().status)
        assertEquals("topic_alpha", decodedConv.queuedPrompts.single().topicId)
        assertEquals(17L, decodedConv.messageSeq)

        val proj = MiloWireCodec.decodeProject(
            JSONObject("""{"id":"p1","name":"Core","branch":"main","sectionName":"后端服务"}"""),
        )
        assertEquals("后端服务", proj.sectionName)
        assertEquals("后端服务", MiloWireCodec.encodeProject(proj).optString("sectionName"))

        val delta = MiloWireCodec.decodeDelta(
            JSONObject("""{"rev":5,"kind":"messageChunk","sessionId":"s1","messageId":"m1","textReplace":"clean body"}"""),
        )
        assertEquals("clean body", delta.textReplace)

        // Bot reactions on settled REPLIED bubbles survive BotPersistence cold start
        val bot = AppStore.bots.first()
        val conv = BotConversation(
            botId = bot.id,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(
                BotChatBubble(
                    id = "b_settled",
                    isFromUser = true,
                    text = "已归档队列",
                    timestamp = "刚刚",
                    deliveryStatus = BotDeliveryStatus.REPLIED,
                    reactions = listOf(
                        BotBubbleReaction("🔥", bot.id, isFromUser = false, createdAtMs = 10L),
                        BotBubbleReaction("📌", "queue", isFromUser = false, createdAtMs = 11L),
                    ),
                ),
            ),
            id = "bconv_rx_persist",
            title = bot.name,
            messageSeq = 9L,
        )
        val bos = ByteArrayOutputStream()
        BotPersistence.saveToStream(bos, listOf(bot), listOf(conv))
        val (_, loadedConvs) = BotPersistence.loadFromStream(ByteArrayInputStream(bos.toByteArray()))!!
        assertEquals(listOf("🔥", "📌"), loadedConvs.single().messages.single().reactions.map { it.emoji })
        assertEquals(9L, loadedConvs.single().messageSeq)

        // Replay sanitizer preserves run-local agy_plan / call_0 steps
        val t1Think = "这是一段超过四十个字符的第一轮深度思考推理链内容，用于验证重放清洗结构性证据判断逻辑正确无误。"
        val s = ChatSession(
            id = "s_replay_local",
            title = "Replay",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = "刚刚",
            messages = mutableListOf(
                ChatMessage(id = "u1", isUser = true, text = "1", timestamp = "刚刚"),
                ChatMessage(
                    id = "a1",
                    isUser = false,
                    text = "第一轮完整回复内容超过四十个字符，验证不会误伤第二轮独立步骤列表与正文输出。",
                    timestamp = "刚刚",
                    thinkingText = t1Think,
                    processSteps = listOf(BotProcessStep("规划一", "plan1", "1s", "", false, "agy_plan")),
                ),
                ChatMessage(id = "u2", isUser = true, text = "2", timestamp = "刚刚"),
                ChatMessage(
                    id = "a2",
                    isUser = false,
                    text = "第二轮独立回复。",
                    timestamp = "刚刚",
                    thinkingText = "$t1Think\n第二轮新增思考",
                    processSteps = listOf(BotProcessStep("规划二", "plan2", "1s", "", false, "agy_plan")),
                ),
            ),
        )
        val sanitized = AppStore.sanitizeSessionReplayDuplicates(s)
        assertEquals("第二轮新增思考", sanitized.messages[3].thinkingText)
        assertEquals(1, sanitized.messages[3].processSteps.size)
        assertEquals("规划二", sanitized.messages[3].processSteps.single().title)
        assertNull(sanitized.messages[3].approvalCard)
    }

    @Test
    fun thinkingChunkAndBotThinkingChunkSupportTextReplace() {
        val sess = AppStore.sessions.first()
        val si = AppStore.sessions.indexOfFirst { it.id == sess.id }
        val msgId = "msg_think_replace_1"
        AppStore.sessions[si].messages.add(
            ChatMessage(id = msgId, isUser = false, text = "", timestamp = "刚刚"),
        )
        AppStore.applyRemoteDelta(
            MiloWireCodec.decodeDelta(
                JSONObject("""{"rev":901,"kind":"thinkingChunk","sessionId":"${sess.id}","messageId":"$msgId","textAppend":"旧思考片段"}"""),
            ),
        )
        AppStore.applyRemoteDelta(
            MiloWireCodec.decodeDelta(
                JSONObject("""{"rev":902,"kind":"thinkingChunk","sessionId":"${sess.id}","messageId":"$msgId","textReplace":"清洗后完整思考"}"""),
            ),
        )
        AppStore.applyRemoteDelta(
            MiloWireCodec.decodeDelta(
                JSONObject("""{"rev":903,"kind":"thinkingChunk","sessionId":"${sess.id}","messageId":"$msgId","textAppend":"·追加"}"""),
            ),
        )
        val updatedMsg = AppStore.sessions.first { it.id == sess.id }.messages.first { it.id == msgId }
        assertEquals("清洗后完整思考·追加", updatedMsg.thinkingText)

        val botConv = AppStore.botConversations.first()
        val bubId = "bub_think_replace_1"
        botConv.messages.add(
            BotChatBubble(id = bubId, isFromUser = false, text = "", timestamp = "刚刚", deliveryStatus = BotDeliveryStatus.REPLYING),
        )
        AppStore.applyRemoteDelta(
            MiloWireCodec.decodeDelta(
                JSONObject("""{"rev":904,"kind":"botThinkingChunk","botConvId":"${botConv.id}","bubbleId":"$bubId","textAppend":"Bot旧思考"}"""),
            ),
        )
        AppStore.applyRemoteDelta(
            MiloWireCodec.decodeDelta(
                JSONObject("""{"rev":905,"kind":"botThinkingChunk","botConvId":"${botConv.id}","bubbleId":"$bubId","textReplace":"Bot新思考"}"""),
            ),
        )
        AppStore.applyRemoteDelta(
            MiloWireCodec.decodeDelta(
                JSONObject("""{"rev":906,"kind":"botThinkingChunk","botConvId":"${botConv.id}","bubbleId":"$bubId","textAppend":"+后续"}"""),
            ),
        )
        val updatedBub = AppStore.botConversations.first { it.id == botConv.id }.messages.first { it.id == bubId }
        assertEquals("Bot新思考+后续", updatedBub.thinkingText)
    }

    @Test
    fun cjkFallbackLineSpacingAndProseSpanTerminationContracts() {
        val repoRoot = java.io.File(System.getProperty("user.dir") ?: ".").let { cwd ->
            if (java.io.File(cwd, "app/src/main").exists()) cwd else cwd.parentFile ?: cwd
        }
        val uiKitSrc = java.io.File(repoRoot, "app/src/main/java/com/nexusai/app/core/UiKit.kt").readText()
        val mdSrc = java.io.File(repoRoot, "app/src/main/java/com/nexusai/app/ui/chat/ChatMarkdownRenderer.kt").readText()

        val includeFalseCount = Regex("""includeFontPadding\s*=\s*false""").findAll(uiKitSrc).count()
        val fallbackSpacingCount = Regex("""isFallbackLineSpacing\s*=\s*true""").findAll(uiKitSrc).count()
        assertTrue(
            "Every includeFontPadding = false in UiKit.kt ($includeFalseCount) must pair with API 28+ isFallbackLineSpacing = true ($fallbackSpacingCount) so CJK glyphs never clip",
            includeFalseCount > 0 && fallbackSpacingCount >= includeFalseCount,
        )
        assertTrue(
            "ProseRun heading/quote AbsoluteSizeSpan must extend through paraSpanEnd so trailing newlines never collapse line metrics",
            mdSrc.contains("AbsoluteSizeSpan(headingPx, false),\n                            blockStart,\n                            paraSpanEnd,") &&
                mdSrc.contains("AbsoluteSizeSpan(quotePx, false),\n                            blockStart,\n                            paraSpanEnd,"),
        )
    }
}
