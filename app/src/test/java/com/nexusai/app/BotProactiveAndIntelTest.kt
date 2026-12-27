package com.nexusai.app

import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotProactiveMode
import com.nexusai.app.model.BotRoleKind
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.model.localizedProactiveKindBadge
import com.nexusai.app.model.proactiveEffectiveTodaySent
import com.nexusai.app.model.proactiveEstimatedGapLabel
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.BotPersistence
import com.nexusai.app.ui.bot.formatCronLabelForDisplay
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotProactiveAndIntelTest {
    @Test
    fun proactiveConfigWirePersistenceAndStoreClampingRoundTrip() {
        val chief = BotContact(
            id = "bot_chief",
            name = "幕僚长",
            roleTag = "CEO 总控",
            category = "星标助手",
            model = "Claude Sonnet 4.6",
            avatarColor = 0xFF171922.toInt(),
            avatarGlyph = "幕",
            isStarred = true,
            statusText = "就绪",
            handle = "@chief",
            roleKind = BotRoleKind.DISPATCHER,
            proactiveMode = BotProactiveMode.SMART,
            proactiveDailyLimit = 5,
            proactiveScoutProvider = "Gemini",
            proactiveScoutModel = "Gemini 3.1 Flash",
            proactiveScoutEffort = ReasoningEffort.HIGH,
            proactiveScoutPermission = ModelPermission.AUTO_EDIT,
            proactiveScoutFastMode = true,
            proactiveQuietHours = "23:00-08:00",
            proactiveFocus = "关注仓库进展与开源动态",
            proactiveTodaySent = 3,
            proactiveLastSentAtMs = System.currentTimeMillis(),
            proactiveLastStatus = "已发送 · 灵感火花",
        )
        val encodedBot = MiloWireCodec.encodeBot(chief)
        val decodedBot = MiloWireCodec.decodeBot(encodedBot)
        assertEquals(BotProactiveMode.SMART, decodedBot.proactiveMode)
        assertEquals(5, decodedBot.proactiveDailyLimit)
        assertEquals("Gemini", decodedBot.proactiveScoutProvider)
        assertEquals("Gemini 3.1 Flash", decodedBot.proactiveScoutModel)
        assertEquals(ReasoningEffort.HIGH, decodedBot.proactiveScoutEffort)
        assertEquals(ModelPermission.AUTO_EDIT, decodedBot.proactiveScoutPermission)
        assertTrue(decodedBot.proactiveScoutFastMode)
        assertEquals("23:00-08:00", decodedBot.proactiveQuietHours)
        assertEquals("关注仓库进展与开源动态", decodedBot.proactiveFocus)
        assertEquals(3, decodedBot.proactiveTodaySent)
        assertEquals("已发送 · 灵感火花", decodedBot.proactiveLastStatus)
        assertEquals(3, proactiveEffectiveTodaySent(decodedBot.proactiveTodaySent, decodedBot.proactiveLastSentAtMs))
        assertEquals(0, proactiveEffectiveTodaySent(3, 1_000L))
        assertTrue(proactiveEstimatedGapLabel(8, "22:30-08:30").isNotEmpty())

        val bubble = BotChatBubble(
            id = "ba_pr_1",
            isFromUser = false,
            text = "跨 Bot 全局发现",
            timestamp = "刚刚",
            proactiveKind = "serendipity",
        )
        val decodedBubble = MiloWireCodec.decodeBotBubble(MiloWireCodec.encodeBotBubble(bubble))
        assertEquals("serendipity", decodedBubble.proactiveKind)
        assertNotNull(localizedProactiveKindBadge(decodedBubble.proactiveKind))

        // Binary persistence v8 round-trip preserves all proactive fields & proactiveKind.
        val conv = BotConversation(
            id = "bconv_chief_main",
            botId = "bot_chief",
            unreadCount = 0,
            lastTime = "刚刚",
            title = "幕僚长",
            kind = BotConvKind.DISPATCHER,
            messages = mutableListOf(bubble),
        )
        val baos = ByteArrayOutputStream()
        BotPersistence.saveToStream(baos, listOf(chief), listOf(conv))
        val loaded = BotPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))
        assertNotNull(loaded)
        val loadedBot = loaded!!.first.first()
        assertEquals(BotProactiveMode.SMART, loadedBot.proactiveMode)
        assertEquals(5, loadedBot.proactiveDailyLimit)
        assertEquals("Gemini 3.1 Flash", loadedBot.proactiveScoutModel)
        assertEquals(ReasoningEffort.HIGH, loadedBot.proactiveScoutEffort)
        assertEquals(ModelPermission.AUTO_EDIT, loadedBot.proactiveScoutPermission)
        assertTrue(loadedBot.proactiveScoutFastMode)
        assertEquals("23:00-08:00", loadedBot.proactiveQuietHours)
        assertEquals("关注仓库进展与开源动态", loadedBot.proactiveFocus)
        assertEquals(3, loadedBot.proactiveTodaySent)
        assertEquals("已发送 · 灵感火花", loadedBot.proactiveLastStatus)
        assertEquals("serendipity", loaded.second.first().messages.first().proactiveKind)

        // Store updateBotProactiveConfig clamps 1..12 and persists scout effort/permission/fastMode/focus.
        val targetId = AppStore.resolveChiefBot()?.id ?: AppStore.bots.first().id
        assertTrue(
            AppStore.updateBotProactiveConfig(
                botId = targetId,
                mode = BotProactiveMode.IMPORTANT_ONLY,
                dailyLimit = 20,
                scoutProvider = "Claude",
                scoutModel = "Claude Haiku 4.5",
                scoutEffort = ReasoningEffort.MEDIUM,
                scoutPermission = ModelPermission.FULL_ACCESS,
                scoutFastMode = true,
                quietHours = "OFF",
                focus = "跟进 PR 风险",
            ),
        )
        val afterUpdate = AppStore.botById(targetId)!!
        assertEquals(BotProactiveMode.IMPORTANT_ONLY, afterUpdate.proactiveMode)
        assertEquals(12, afterUpdate.proactiveDailyLimit)
        assertEquals("Claude Haiku 4.5", afterUpdate.proactiveScoutModel)
        assertEquals(ReasoningEffort.MEDIUM, afterUpdate.proactiveScoutEffort)
        assertEquals(ModelPermission.FULL_ACCESS, afterUpdate.proactiveScoutPermission)
        assertTrue(afterUpdate.proactiveScoutFastMode)
        assertEquals("OFF", afterUpdate.proactiveQuietHours)
        assertEquals("跟进 PR 风险", afterUpdate.proactiveFocus)

        assertTrue(AppStore.updateBotProactiveConfig(botId = targetId, dailyLimit = 0, scoutModel = ""))
        val afterReset = AppStore.botById(targetId)!!
        assertEquals(1, afterReset.proactiveDailyLimit)
        assertEquals("", afterReset.proactiveScoutProvider)
        assertEquals("", afterReset.proactiveScoutModel)

        // Positive proactive update clears stale legacy muted-skip & silent parse-failure statuses.
        val botIdx = AppStore.bots.indexOfFirst { it.id == targetId }
        AppStore.bots[botIdx] = AppStore.bots[botIdx].copy(proactiveLastStatus = "跳过：会话已静音")
        assertTrue(AppStore.updateBotProactiveConfig(botId = targetId, focus = "美股与开源项目动态"))
        assertEquals("已就绪 · 等待下次检查", AppStore.botById(targetId)?.proactiveLastStatus)

        AppStore.bots[botIdx] = AppStore.bots[botIdx].copy(proactiveLastStatus = "静默：侦察结果格式无法解析")
        assertTrue(AppStore.updateBotProactiveConfig(botId = targetId, dailyLimit = 5))
        assertEquals("已就绪 · 等待下次检查", AppStore.botById(targetId)?.proactiveLastStatus)
    }

    @Test
    fun mutedBotConversationSuppressesProactiveSparkBannerButAllowsProactiveStatusAlert() {
        val chiefConv = AppStore.botConversations.firstOrNull { it.kind != BotConvKind.GROUP }
            ?: AppStore.botConversations.first()
        val prevMuted = chiefConv.isMuted
        val prevFg = AppStore.isAppInForeground
        val prevNotifyComplete = AppStore.notifyOnTaskComplete
        try {
            chiefConv.isMuted = true
            AppStore.setAppForeground(true)
            AppStore.setNotifyOnTaskComplete(true)
            AppStore.consumePendingNotificationBanner()

            // Muted conversation suppresses proactive_spark notification banner (quiet in-chat delivery).
            AppStore.handleIncomingNotify(
                com.nexusai.app.runtime.WireNotifyEvent(
                    kind = "proactive_spark",
                    title = "幕僚长 · 全局雷达",
                    body = "发现待处理改动",
                    targetId = chiefConv.id,
                    targetType = "bot",
                    senderId = chiefConv.botId,
                ),
            )
            assertEquals(null, AppStore.consumePendingNotificationBanner())

            // Manual preview status feedback (proactive_status) MUST NOT be swallowed by mute.
            AppStore.handleIncomingNotify(
                com.nexusai.app.runtime.WireNotifyEvent(
                    kind = "proactive_status",
                    title = "幕僚长 · 主动消息",
                    body = "静默：暂无高价值话题",
                    targetId = chiefConv.id,
                    targetType = "bot",
                    senderId = chiefConv.botId,
                ),
            )
            assertNotNull(AppStore.consumePendingNotificationBanner())
        } finally {
            chiefConv.isMuted = prevMuted
            AppStore.setAppForeground(prevFg)
            AppStore.setNotifyOnTaskComplete(prevNotifyComplete)
            AppStore.consumePendingNotificationBanner()
        }
    }

    @Test
    fun formatCronLabelForDisplayHumanizesRawFiveFieldCronWithoutAsterisks() {
        val zhCompound = formatCronLabelForDisplay("0 5 * * * · 每日下属工作总结 (台北时间 05:00)", isEnglish = false)
        assertEquals("每天 05:00 · 每日下属工作总结 (台北时间 05:00)", zhCompound)
        assertFalse(zhCompound.contains("*"))

        val enCompound = formatCronLabelForDisplay("0 5 * * * · Daily Team Summary", isEnglish = true)
        assertEquals("Daily 05:00 · Daily Team Summary", enCompound)
        assertFalse(enCompound.contains("*"))

        assertEquals("工作日 09:30", formatCronLabelForDisplay("30 9 * * 1-5", isEnglish = false))
        assertEquals("Weekdays 09:30", formatCronLabelForDisplay("30 9 * * 1-5", isEnglish = true))
        assertEquals("每 4 小时", formatCronLabelForDisplay("0 */4 * * *", isEnglish = false))
        assertEquals("每天 09:30 晨间简报", formatCronLabelForDisplay("每天 09:30 晨间简报", isEnglish = false))
    }

    @Test
    fun replyQuoteAndProactiveModelContextResolvesFullOriginalText() {
        val proactiveBubble = BotChatBubble(
            id = "ba_pr_radar_1",
            isFromUser = false,
            speakerBotId = "bot_chief",
            text = "我刚扫描仓库发现 `internal/ws/ws.go` 的心跳超时在高丢包网络下可能提前断开，建议放宽到 45 秒并补重连退避。",
            timestamp = "刚刚",
            proactiveKind = "ceo_radar",
            questionCard = com.nexusai.app.model.BotQuestionCard(
                id = "qc_pr_1",
                question = "要怎么处理这条隐患？",
                options = listOf("展开聊聊", "帮我推进", "以后少推这类"),
            ),
        )
        val forwardBubble = BotChatBubble(
            id = "bu_fw_9",
            isFromUser = true,
            text = "[聊天记录] 移动端评审",
            timestamp = "刚刚",
            forwardRecord = com.nexusai.app.model.BotForwardRecord(
                title = "移动端评审",
                lines = listOf("设计师：保持 18dp 气泡圆角", "客户端：已对齐"),
            ),
        )
        val quotedReply = BotChatBubble(
            id = "bu_reply_1",
            isFromUser = true,
            text = "按 45 秒方案帮我推进",
            timestamp = "刚刚",
            replyQuote = com.nexusai.app.model.BotReplyQuote(
                bubbleId = "ba_pr_radar_1",
                senderName = "幕僚长",
                excerpt = "我刚扫描仓库发现…",
            ),
        )
        val conv = BotConversation(
            id = "bconv_test_quote_ctx",
            botId = "bot_chief",
            unreadCount = 0,
            lastTime = "刚刚",
            title = "幕僚长",
            kind = BotConvKind.DISPATCHER,
            messages = mutableListOf(proactiveBubble, forwardBubble, quotedReply),
        )

        val formattedQuoteTurn = AppStore.formatBotBubbleForModelContext(quotedReply, conv.messages, conv)
        assertTrue(formattedQuoteTurn.contains("（主动消息 ·"))
        assertTrue(formattedQuoteTurn.contains("放宽到 45 秒并补重连退避"))
        assertTrue(formattedQuoteTurn.contains("要怎么处理这条隐患？"))
        assertTrue(formattedQuoteTurn.endsWith("按 45 秒方案帮我推进"))

        val formattedForwardTurn = AppStore.formatBotBubbleForModelContext(forwardBubble, conv.messages, conv)
        assertTrue(formattedForwardTurn.contains("设计师：保持 18dp 气泡圆角"))

        // Legacy (< 2.35.14) remote milod compatibility envelope & clean UI stripping (510.jpg scenario)
        assertFalse(com.nexusai.app.model.isMiloVersionAtLeast("2.35.12", 2, 35, 14))
        assertTrue(com.nexusai.app.model.isMiloVersionAtLeast("2.35.14", 2, 35, 14))

        val hungConv = BotConversation(
            id = "bconv_mail_legacy",
            botId = "bot_chief",
            unreadCount = 0,
            lastTime = "刚刚",
            title = "邮箱管理员",
            kind = BotConvKind.DIRECT,
            messages = mutableListOf(
                BotChatBubble(id = "ba_done_1", isFromUser = false, text = "ZA Bank 旧记录", timestamp = "01:11"),
                proactiveBubble,
                BotChatBubble(
                    id = "bu_choice",
                    isFromUser = true,
                    text = "我确认选择：「直接全部改好」，请按此方案继续推进。",
                    timestamp = "刚刚",
                ),
                BotChatBubble(
                    id = "ba_hung_1",
                    isFromUser = false,
                    text = "",
                    timestamp = "刚刚",
                    deliveryStatus = com.nexusai.app.model.BotDeliveryStatus.REPLYING,
                ),
            ),
        )
        val wireEnvelope = AppStore.buildLegacyRemoteRefContextEnvelope(
            userText = "?",
            conv = hungConv,
            scopeMsgs = hungConv.messages,
            replyQuote = com.nexusai.app.model.BotReplyQuote("ba_pr_radar_1", "邮箱管理员", "我刚扫描…"),
        )
        assertTrue(wireEnvelope.startsWith("<milo_ref_context>"))
        assertTrue(wireEnvelope.contains("放宽到 45 秒并补重连退避"))
        assertTrue(wireEnvelope.contains("直接全部改好"))
        assertFalse(wireEnvelope.contains("ZA Bank 旧记录"))
        assertEquals("?", com.nexusai.app.model.stripMiloRefContext(wireEnvelope))
        assertEquals(
            "[引导当前任务] ?",
            com.nexusai.app.model.stripMiloRefContext("[引导当前任务] $wireEnvelope"),
        )
    }
}
