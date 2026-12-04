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
            title = "幕僚长总控",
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
        assertEquals("serendipity", loaded.second.first().messages.first().proactiveKind)

        // Store updateBotProactiveConfig clamps 1..12 and persists scout effort/permission/fastMode.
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

        assertTrue(AppStore.updateBotProactiveConfig(botId = targetId, dailyLimit = 0, scoutModel = ""))
        val afterReset = AppStore.botById(targetId)!!
        assertEquals(1, afterReset.proactiveDailyLimit)
        assertEquals("", afterReset.proactiveScoutProvider)
        assertEquals("", afterReset.proactiveScoutModel)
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
}
