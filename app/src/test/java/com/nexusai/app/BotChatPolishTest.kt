package com.nexusai.app

import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.model.AttachmentKind
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotHistoryFilter
import com.nexusai.app.model.BotQuestionCard
import com.nexusai.app.model.BotReplyQuote
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.BotTimeFormat
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.GroupDiscussionMode
import com.nexusai.app.model.ModelPermission
import com.nexusai.app.model.ReasoningEffort
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.BotPersistence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Calendar

class BotChatPolishTest {
    private fun at(h: Int, m: Int, dayOffset: Int = 0): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, h)
        set(Calendar.MINUTE, m)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_MONTH, dayOffset)
    }.timeInMillis

    @Test
    fun timeSeparatorRules() {
        val now = at(12, 0)
        assertEquals("09:30", BotTimeFormat.separatorLabel(at(9, 30), now))
        assertEquals("昨天 21:05", BotTimeFormat.separatorLabel(at(21, 5, -1), now))
        // Clock labels later than now roll back to yesterday.
        assertEquals(at(14, 8, -1), BotTimeFormat.parseLabelToMillis("14:08", now))
        assertEquals(at(10, 15), BotTimeFormat.parseLabelToMillis("10:15", now))

        assertTrue(BotTimeFormat.needsSeparator(null, now))
        assertFalse(BotTimeFormat.needsSeparator(now, now + 4 * 60_000L))
        assertTrue(BotTimeFormat.needsSeparator(now, now + 5 * 60_000L))
        assertTrue(BotTimeFormat.needsSeparator(at(23, 58, -1), at(0, 1)))
    }

    @Test
    fun failedUserBubbleResendsAndInterruptedReplyRetries() {
        val conv = AppStore.botConversations.first { it.id == "bconv_arch_perf" }
        // Idle conversation: a resend is delivered immediately rather than queued behind a running task.
        conv.runState = BotRunState.IDLE
        val msgs = conv.activeMessages()
        val failed = msgs.first { it.deliveryStatus == BotDeliveryStatus.FAILED }

        assertTrue(AppStore.resendFailedBotBubble(conv.id, failed.id))
        assertTrue(msgs.none { it.id == failed.id })
        val resent = msgs.last { it.isFromUser }
        assertEquals(failed.text, resent.text)
        assertEquals(BotDeliveryStatus.REPLIED, resent.deliveryStatus)
        assertFalse(msgs.last().isFromUser)

        // Simulate an interrupted assistant reply and regenerate it.
        val lastIdx = msgs.lastIndex
        msgs[lastIdx] = msgs[lastIdx].copy(deliveryStatus = BotDeliveryStatus.INTERRUPTED)
        val interruptedId = msgs[lastIdx].id
        val sizeBefore = msgs.size
        assertTrue(AppStore.retryBotReply(conv.id, interruptedId))
        assertTrue(msgs.none { it.id == interruptedId })
        assertEquals(sizeBefore, msgs.size)
        assertEquals(BotDeliveryStatus.REPLIED, msgs.last().deliveryStatus)
        assertFalse(AppStore.retryBotReply(conv.id, msgs.last().id))
    }

    @Test
    fun newBubblesCarryRealClock() {
        val before = System.currentTimeMillis()
        val b = BotChatBubble(id = "t", isFromUser = true, text = "hi", timestamp = "刚刚")
        assertTrue(b.createdAtMs >= before)
    }

    @Test
    fun botAndGroupChatHistoryQueryAndJump() {
        // 1. Bot history aggregates direct chats + relevant group messages, supports keyword & category filter.
        val allArch = AppStore.queryBotChatHistory("bot_arch")
        assertTrue(allArch.any { it.conversationId == "bconv_arch_perf" })
        assertTrue(allArch.any { it.isGroupConversation && it.bubble.id == "bg_a1" })
        assertTrue(allArch.none { it.bubble.isContextResetMarker })

        val keywordArch = AppStore.queryBotChatHistory("bot_arch", query = "ui_physics_engine")
        assertTrue(keywordArch.any { it.bubble.id == "bg_a1" })

        val codeArch = AppStore.queryBotChatHistory("bot_arch", filter = BotHistoryFilter.CODE)
        assertTrue(codeArch.isNotEmpty())
        assertTrue(
            codeArch.all {
                it.bubble.runDiffCard != null ||
                    it.bubble.text.contains("```") ||
                    it.bubble.processSteps.isNotEmpty()
            },
        )

        // 2. Group history spans topics and supports per-topic filtering.
        val allGroup = AppStore.queryGroupChatHistory("bconv_group_arch")
        assertTrue(allGroup.any { it.topicId == "topic_all" && it.bubble.id == "bg_u2" })
        assertTrue(allGroup.any { it.topicId == "topic_fps" && it.bubble.id == "bgt_1" })

        val fpsOnly = AppStore.queryGroupChatHistory("bconv_group_arch", topicId = "topic_fps")
        assertTrue(fpsOnly.isNotEmpty())
        assertTrue(fpsOnly.all { it.topicId == "topic_fps" })

        // 3. Tapping a history item switches topic, records one-shot jump target, and Back returns to profile.
        val groupConv = AppStore.botConversations.first { it.id == "bconv_group_arch" }
        val prevTopicId = groupConv.activeTopicId
        try {
            AppStore.openBotGroupProfile("bconv_group_arch", fromChat = false)
            AppStore.openBotConversation(
                conversationId = "bconv_group_arch",
                fromProfile = true,
                targetTopicId = "topic_fps",
                highlightBubbleId = "bgt_1",
            )
            assertEquals("topic_fps", groupConv.activeTopicId)
            assertEquals("bgt_1", AppStore.consumePendingBotJumpBubbleId("bconv_group_arch"))
            assertNull(AppStore.consumePendingBotJumpBubbleId("bconv_group_arch"))

            assertTrue(AppStore.navigateBackInBotStack())
            assertTrue(AppStore.isBotProfileForeground)
            assertEquals("bconv_group_arch", AppStore.viewingGroupProfileConvId)
            assertTrue(AppStore.lastBotExitWasBack)

            AppStore.navigateBackInBotStack()
        } finally {
            groupConv.activeTopicId = prevTopicId
            AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
        }
    }

    @Test
    fun sideChatIsolationReorderDeleteAndNoMemoryLeak() {
        val conv = AppStore.botConversations.first { it.id == "bconv_ui_design" }
        val botBefore = AppStore.botById("bot_ui")!!
        val origMemoryMd = botBefore.memoryMarkdown
        val origMemories = botBefore.memories.toList()
        val origMsgCount = conv.messages.size
        val origDraft = conv.draftText
        try {
            val sideA = AppStore.createBotSideChat(conv.id, "旁聊 A")!!
            val sideB = AppStore.createBotSideChat(conv.id, "旁聊 B")!!
            assertTrue(conv.isInSideChat)
            assertEquals(sideB.id, conv.activeSideChatId)

            AppStore.updateBotConversationDraft(conv.id, "旁聊B草稿")
            assertEquals("旁聊B草稿", conv.currentDraft())

            AppStore.selectBotSideChat(conv.id, sideA.id)
            assertEquals("", conv.currentDraft())
            AppStore.sendBotConversationMessage(conv.id, "在旁聊里临时测试高饱和霓虹配色")

            // 旁聊不计入主聊的记忆，也不污染主聊消息列表
            val botAfterSide = AppStore.botById("bot_ui")!!
            assertEquals(origMemoryMd, botAfterSide.memoryMarkdown)
            assertEquals(origMemories, botAfterSide.memories)
            assertEquals(origMsgCount, conv.messages.size)
            assertTrue(sideA.messages.any { it.text.contains("高饱和霓虹配色") })

            // 清空当前旁聊只清理旁聊本身，不影响主聊
            assertTrue(AppStore.clearBotConversationMessages(conv.id))
            assertEquals(0, sideA.messages.size)
            assertEquals(origMsgCount, conv.messages.size)

            // 长按拖动排序旁聊顺序
            assertTrue(AppStore.moveBotSideChat(conv.id, 0, 1))
            assertEquals(listOf(sideB.id, sideA.id), conv.sideChats.map { it.id })

            // 删除旁聊并切回主聊
            assertTrue(AppStore.deleteBotSideChat(conv.id, sideA.id))
            assertTrue(AppStore.deleteBotSideChat(conv.id, sideB.id))
            assertNull(conv.activeSideChatId)
            assertFalse(conv.isInSideChat)

            // 主聊发消息仍正常自动沉淀到 MEMORY.md
            AppStore.sendBotConversationMessage(conv.id, "主聊确认保留极简低饱和留白规范")
            val botAfterMain = AppStore.botById("bot_ui")!!
            assertTrue(botAfterMain.memoryMarkdown.contains("主聊确认保留极简低饱和留白规范"))
        } finally {
            conv.sideChats.clear()
            conv.activeSideChatId = null
            conv.draftText = origDraft
            while (conv.messages.size > origMsgCount) conv.messages.removeAt(conv.messages.lastIndex)
            AppStore.updateBotMemoryMarkdown("bot_ui", origMemoryMd)
            AppStore.setBotAutoUpdateMemory("bot_ui", botBefore.autoUpdateMemory)
        }
    }

    @Test
    fun botAndGroupComposerModelOverride() {
        // 1. Direct 1:1 bot conversation still supports per-conversation composer model overrides.
        val directConv = AppStore.botConversations.first { it.kind != BotConvKind.GROUP }
        val prevDirectProv = directConv.sessionProviderOverride
        val prevDirectModel = directConv.sessionModelOverride
        val prevDirectEffort = directConv.sessionEffortOverride
        val prevDirectPerm = directConv.sessionPermissionOverride
        val prevDirectFast = directConv.sessionFastModeOverride
        val prevDirectMsgsSize = directConv.activeMessages().size

        // 2. Group chat must ignore/clear conversation-level overrides so every member speaks with its own default model.
        val groupConv = AppStore.botConversations.first { it.id == "bconv_group_arch" }
        val prevGroupProv = groupConv.sessionProviderOverride
        val prevGroupModel = groupConv.sessionModelOverride
        val prevGroupEffort = groupConv.sessionEffortOverride
        val prevGroupPerm = groupConv.sessionPermissionOverride
        val prevGroupFast = groupConv.sessionFastModeOverride
        val prevTopicMsgsSize = groupConv.activeMessages().size
        try {
            val updatedDirect = AppStore.setBotConversationModelConfig(
                conversationId = directConv.id,
                providerName = "ChatGPT",
                modelName = "GPT-5.4 Pro",
                effort = ReasoningEffort.HIGH,
                permission = ModelPermission.FULL_ACCESS,
                fastMode = true,
            )
            assertEquals("ChatGPT", updatedDirect.providerName)
            assertEquals("GPT-5.4 Pro", updatedDirect.modelName)
            assertEquals(ModelPermission.FULL_ACCESS, updatedDirect.permission)
            assertTrue(updatedDirect.fastMode)

            AppStore.sendBotConversationMessage(directConv.id, "用新模型评估输入框性能")
            val latestDirectBubble = directConv.activeMessages().last { !it.isFromUser }
            assertEquals("GPT-5.4 Pro", latestDirectBubble.engineBadge)

            // Seed a stale override on the group conversation and attempt to set another override;
            // both must be stripped and every group member must reply with its own default model.
            groupConv.sessionProviderOverride = "ChatGPT"
            groupConv.sessionModelOverride = "GPT-5.4 Pro"
            AppStore.setBotConversationModelConfig(
                conversationId = groupConv.id,
                providerName = "ChatGPT",
                modelName = "GPT-5.4 Pro",
                effort = ReasoningEffort.HIGH,
                permission = ModelPermission.FULL_ACCESS,
                fastMode = true,
            )
            assertNull(groupConv.sessionProviderOverride)
            assertNull(groupConv.sessionModelOverride)
            assertNull(groupConv.sessionEffortOverride)
            assertNull(groupConv.sessionPermissionOverride)
            assertNull(groupConv.sessionFastModeOverride)

            AppStore.sendBotConversationMessage(groupConv.id, "请各位按各自默认模型评审群聊方案")
            val newReplies = groupConv.activeMessages().drop(prevTopicMsgsSize).filter { !it.isFromUser }
            assertTrue("expected group member replies", newReplies.isNotEmpty())
            for (reply in newReplies) {
                val speaker = AppStore.botById(reply.speakerBotId ?: "")
                assertNotNull("group reply should attribute speakerBotId", speaker)
                assertEquals(
                    "group reply for ${speaker!!.name} must use its own default model",
                    speaker.model,
                    reply.engineBadge,
                )
            }
        } finally {
            while (directConv.activeMessages().size > prevDirectMsgsSize) {
                directConv.activeMessages().removeAt(directConv.activeMessages().lastIndex)
            }
            directConv.sessionProviderOverride = prevDirectProv
            directConv.sessionModelOverride = prevDirectModel
            directConv.sessionEffortOverride = prevDirectEffort
            directConv.sessionPermissionOverride = prevDirectPerm
            directConv.sessionFastModeOverride = prevDirectFast

            while (groupConv.activeMessages().size > prevTopicMsgsSize) {
                groupConv.activeMessages().removeAt(groupConv.activeMessages().lastIndex)
            }
            groupConv.sessionProviderOverride = prevGroupProv
            groupConv.sessionModelOverride = prevGroupModel
            groupConv.sessionEffortOverride = prevGroupEffort
            groupConv.sessionPermissionOverride = prevGroupPerm
            groupConv.sessionFastModeOverride = prevGroupFast
        }
    }

    @Test
    fun clearBotChatHistoryKeepsLongTermMemoryIntact() {
        val conv = AppStore.botConversations.first { it.id == "bconv_daily_watch" }
        val botBefore = AppStore.botById("bot_daily")!!
        val origMessages = conv.messages.toList()
        val origRunState = conv.runState
        val origSideChats = conv.sideChats.toList()
        val origActiveSide = conv.activeSideChatId
        val origMemoryMd = botBefore.memoryMarkdown
        val origMemories = botBefore.memories.toList()
        try {
            conv.activeSideChatId = null
            AppStore.sendBotConversationMessage(conv.id, "记住每天重点同步发布说明与版本号")
            val botWithMem = AppStore.botById("bot_daily")!!
            val expectedMd = botWithMem.memoryMarkdown
            val expectedMemories = botWithMem.memories.toList()
            assertTrue(expectedMd.contains("记住每天重点同步发布说明与版本号"))

            val side = AppStore.createBotSideChat(conv.id, "临时核对")!!
            AppStore.sendBotConversationMessage(conv.id, "旁聊里的临时问答")
            assertTrue(side.messages.isNotEmpty())

            assertTrue(AppStore.clearBotChatHistory("bot_daily"))
            assertTrue(conv.messages.isEmpty())
            assertTrue(side.messages.isEmpty())

            val botAfterClear = AppStore.botById("bot_daily")!!
            assertEquals(expectedMd, botAfterClear.memoryMarkdown)
            assertEquals(expectedMemories, botAfterClear.memories)
        } finally {
            conv.messages.clear()
            conv.messages.addAll(origMessages)
            conv.runState = origRunState
            conv.sideChats.clear()
            conv.sideChats.addAll(origSideChats)
            conv.activeSideChatId = origActiveSide
            AppStore.updateBotMemoryMarkdown("bot_daily", origMemoryMd)
            AppStore.botById("bot_daily")?.memories?.apply {
                clear()
                addAll(origMemories)
            }
        }
    }

    @Test
    fun progressiveBlurFallbackProducesZeroAlphaBottomRow() {
        val w = 12
        val totalH = 20
        val visH = 14
        val baseColor = 0xFFFAFAFC.toInt()
        val darkBubble = 0xFF1A1B20.toInt()
        val pixels = IntArray(w * totalH) { idx ->
            val y = idx / w
            if (y >= 6) darkBubble else baseColor
        }

        assertTrue(
            NativePhysicsEngine.progressiveBlurPixelsFallback(
                pixels = pixels,
                width = w,
                totalHeight = totalH,
                visibleHeight = visH,
                baseColor = baseColor,
                maxRadiusPx = 4.5f,
                isDark = false,
            ),
        )

        val topPixel = pixels[w / 2]
        assertEquals(255, (topPixel ushr 24) and 0xFF)
        val midRowR = (pixels[6 * w + w / 2] ushr 16) and 0xFF
        assertTrue(midRowR < 0xFA)

        val a10 = (pixels[10 * w] ushr 24) and 0xFF
        val a11 = (pixels[11 * w] ushr 24) and 0xFF
        val a12 = (pixels[12 * w] ushr 24) and 0xFF
        val a13 = (pixels[13 * w] ushr 24) and 0xFF
        assertTrue(a10 > a11 && a11 > a12 && a12 > a13)
        assertEquals(0, a13)
        assertEquals(0, pixels[visH * w])
    }

    @Test
    fun botProfileSessionListAndScopedHistoryQueryAndJump() {
        val conv = AppStore.botConversations.first { it.id == "bconv_arch_perf" }
        val origSideChats = conv.sideChats.toList()
        val origActiveSide = conv.activeSideChatId
        val origMsgCount = conv.messages.size
        try {
            val side = AppStore.createBotSideChatInProfile("bot_arch", "重构沙盒")!!
            assertEquals(side.id, conv.activeSideChatId)
            AppStore.sendBotConversationMessage(conv.id, "在重构沙盒旁聊中验证隔离历史")

            val allArch = AppStore.queryBotChatHistory("bot_arch")
            assertTrue(allArch.any { it.conversationId == conv.id && it.topicId == null && it.topicTitle == "主聊" })
            assertTrue(allArch.any { it.conversationId == conv.id && it.topicId == side.id && it.topicTitle == "重构沙盒" })
            assertTrue(allArch.any { it.isGroupConversation && it.conversationId == "bconv_group_arch" })

            val mainOnly = AppStore.queryBotChatHistory(
                botId = "bot_arch",
                scopeConversationId = conv.id,
                onlyMainBucket = true,
            )
            assertTrue(mainOnly.isNotEmpty())
            assertTrue(mainOnly.all { it.conversationId == conv.id && it.topicId == null && it.topicTitle == "主聊" })

            val sideOnly = AppStore.queryBotChatHistory(
                botId = "bot_arch",
                scopeConversationId = conv.id,
                scopeBucketId = side.id,
            )
            assertTrue(sideOnly.isNotEmpty())
            assertTrue(sideOnly.all { it.conversationId == conv.id && it.topicId == side.id })
            assertTrue(sideOnly.any { it.previewText.contains("在重构沙盒旁聊中验证隔离历史") })

            val groupOnly = AppStore.queryBotChatHistory(
                botId = "bot_arch",
                scopeConversationId = "bconv_group_arch",
            )
            assertTrue(groupOnly.isNotEmpty())
            assertTrue(groupOnly.all { it.isGroupConversation && it.conversationId == "bconv_group_arch" })

            assertTrue(AppStore.renameBotSideChat(conv.id, side.id, "沙盒 V2"))
            val renamedOnly = AppStore.queryBotChatHistory(
                botId = "bot_arch",
                scopeConversationId = conv.id,
                scopeBucketId = side.id,
            )
            assertTrue(renamedOnly.all { it.topicTitle == "沙盒 V2" })

            val mainBubbleId = mainOnly.first().bubble.id
            val sideBubbleId = renamedOnly.first().bubble.id
            AppStore.openBotProfile("bot_arch", fromChat = false)
            AppStore.openBotConversation(
                conversationId = conv.id,
                fromProfile = true,
                targetTopicId = null,
                highlightBubbleId = mainBubbleId,
            )
            assertNull(conv.activeSideChatId)
            assertEquals(mainBubbleId, AppStore.consumePendingBotJumpBubbleId(conv.id))

            AppStore.openBotConversation(
                conversationId = conv.id,
                fromProfile = true,
                targetTopicId = side.id,
                highlightBubbleId = sideBubbleId,
            )
            assertEquals(side.id, conv.activeSideChatId)
            assertEquals(sideBubbleId, AppStore.consumePendingBotJumpBubbleId(conv.id))

            assertTrue(AppStore.navigateBackInBotStack())
            assertTrue(AppStore.isBotProfileForeground)
        } finally {
            conv.sideChats.clear()
            conv.sideChats.addAll(origSideChats)
            conv.activeSideChatId = origActiveSide
            while (conv.messages.size > origMsgCount) conv.messages.removeAt(conv.messages.lastIndex)
            AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
        }
    }

    @Test
    fun forwardSingleMergedAndDeleteBubbles() {
        val source = AppStore.botConversations.first { it.id == "bconv_arch_perf" }
        val target = AppStore.botConversations.first { it.id == "bconv_ui_design" }
        val srcOrigCount = source.messages.size
        val tgtOrigCount = target.messages.size
        val origSourceRun = source.runState
        val origTargetRun = target.runState
        try {
            val picked = source.messages.filter { !it.isContextResetMarker }.take(2)
            assertEquals(2, picked.size)

            // 逐条转发: each bubble re-sent as the user's own message, no Bot reply appended.
            assertEquals(
                1,
                AppStore.forwardBotBubbles(source.id, picked.map { it.id }, listOf(target.id), merged = false),
            )
            assertEquals(tgtOrigCount + 2, target.messages.size)
            val copies = target.messages.takeLast(2)
            assertTrue(copies.all { it.isFromUser && it.forwardRecord == null })
            assertEquals(picked.map { it.text }, copies.map { it.text })

            // 合并转发 + 留言: one 聊天记录 card followed by the note.
            assertEquals(
                1,
                AppStore.forwardBotBubbles(
                    source.id,
                    picked.map { it.id },
                    listOf(target.id),
                    merged = true,
                    leaveMessage = "看看这段",
                ),
            )
            assertEquals(tgtOrigCount + 4, target.messages.size)
            val recordBubble = target.messages[target.messages.size - 2]
            val record = recordBubble.forwardRecord
            assertTrue(record != null)
            assertEquals(2, record!!.lines.size)
            assertEquals(AppStore.botForwardRecordTitle(source), record.title)
            assertTrue(record.lines.first().startsWith(AppStore.botBubbleSenderName(source, picked.first()) + "："))
            assertEquals("看看这段", target.messages.last().text)

            // Unknown targets / empty selections are ignored.
            assertEquals(0, AppStore.forwardBotBubbles(source.id, emptyList(), listOf(target.id), merged = false))
            assertEquals(0, AppStore.forwardBotBubbles(source.id, picked.map { it.id }, listOf("nope"), merged = false))

            // 多选删除 removes exactly the selected bubbles.
            val removeIds = target.messages.takeLast(4).map { it.id }
            assertEquals(4, AppStore.deleteBotBubbles(target.id, removeIds))
            assertEquals(tgtOrigCount, target.messages.size)
            assertEquals(srcOrigCount, source.messages.size)
        } finally {
            while (target.messages.size > tgtOrigCount) target.messages.removeAt(target.messages.lastIndex)
            source.runState = origSourceRun
            target.runState = origTargetRun
        }
    }

    @Test
    fun deepMultiLevelBotNavigationStackPreservesEveryLevel() {
        try {
            // Level 1: Group Chat
            AppStore.openBotConversation("bconv_group_arch", fromProfile = false)
            assertEquals(1, AppStore.botNavStackDepth())
            assertEquals("bconv_group_arch", AppStore.activeBotConversationId)

            // Level 2: Group Profile
            AppStore.openBotGroupProfile("bconv_group_arch", fromChat = true)
            assertEquals(2, AppStore.botNavStackDepth())
            assertEquals("bconv_group_arch", AppStore.viewingGroupProfileConvId)
            assertEquals("bconv_group_arch", AppStore.botReturnToChatIdOnProfileBack)

            // Level 3: Member Bot Profile (bot_arch)
            AppStore.openBotProfile("bot_arch", fromChat = false)
            assertEquals(3, AppStore.botNavStackDepth())
            assertEquals("bot_arch", AppStore.viewingBotProfileId)
            assertEquals("bconv_group_arch", AppStore.botReturnToGroupProfileConvIdOnBack)

            // Level 4: Tap "发消息" on Member Profile -> MUST open direct main chat, NOT group chat!
            val directConv = AppStore.openBotMainOrSideChat("bot_arch", sideChatId = null, fromProfile = true)
            assertNotNull(directConv)
            assertEquals("bconv_arch_perf", directConv!!.id)
            assertEquals(4, AppStore.botNavStackDepth())
            assertEquals("bconv_arch_perf", AppStore.activeBotConversationId)
            assertTrue(AppStore.botReturnToProfileOnBack)

            // Back #1 -> Member Bot Profile
            assertTrue(AppStore.navigateBackInBotStack())
            assertEquals(3, AppStore.botNavStackDepth())
            assertEquals("bot_arch", AppStore.viewingBotProfileId)
            assertTrue(AppStore.isBotProfileForeground)

            // Back #2 -> Group Profile (still remembers original Group Chat underneath!)
            assertTrue(AppStore.navigateBackInBotStack())
            assertEquals(2, AppStore.botNavStackDepth())
            assertEquals("bconv_group_arch", AppStore.viewingGroupProfileConvId)
            assertEquals("bconv_group_arch", AppStore.botReturnToChatIdOnProfileBack)

            // Back #3 -> Original Group Chat
            assertTrue(AppStore.navigateBackInBotStack())
            assertEquals(1, AppStore.botNavStackDepth())
            assertEquals("bconv_group_arch", AppStore.activeBotConversationId)
            assertTrue(AppStore.willBotPopExitPushedStack())

            // Back #4 -> Exits pushed stack to BotTabView
            assertTrue(AppStore.navigateBackInBotStack())
            assertEquals(0, AppStore.botNavStackDepth())
            assertFalse(AppStore.isBotPushedActive)
        } finally {
            AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
        }
    }

    @Test
    fun clearGroupChatHistoryClearsAllTopicsAndResetsPreview() {
        val group = AppStore.botConversations.first { it.id == "bconv_group_arch" }
        val savedTopicMsgs = group.topics.associate { it.id to it.messages.toList() }
        val savedFallbackMsgs = group.messages.toList()
        val archMemBefore = AppStore.botById("bot_arch")!!.memoryMarkdown
        try {
            assertTrue(AppStore.queryGroupChatHistory("bconv_group_arch").isNotEmpty())
            assertTrue(AppStore.clearGroupChatHistory("bconv_group_arch"))
            assertTrue(group.messages.isEmpty())
            assertTrue(group.topics.all { it.messages.isEmpty() && !it.hasUnread })
            assertEquals("轻触开始对话", group.cleanPreviewBody())
            assertEquals("轻触开始对话", group.lastPreview)
            assertTrue(AppStore.queryGroupChatHistory("bconv_group_arch").isEmpty())
            assertEquals(archMemBefore, AppStore.botById("bot_arch")!!.memoryMarkdown)
        } finally {
            group.messages.clear()
            group.messages.addAll(savedFallbackMsgs)
            group.topics.forEach { t ->
                t.messages.clear()
                t.messages.addAll(savedTopicMsgs[t.id].orEmpty())
            }
        }
    }

    @Test
    fun queuedPromptSyncsBubbleSideChatIsolationAndManualMemoryDistill() {
        val conv = AppStore.botConversations.first { it.id == "bconv_ui_design" }
        val origMsgs = conv.messages.toList()
        val origQueue = conv.queuedPrompts.toList()
        val origRun = conv.runState
        val origMem = AppStore.botById("bot_ui")!!.memoryMarkdown
        val origAuto = AppStore.botById("bot_ui")!!.autoUpdateMemory
        try {
            val mainPreviewBefore = conv.cleanPreviewBody()
            val side = AppStore.createBotSideChat(conv.id, "队列沙盒")!!
            // Outer preview must keep showing # 主聊 even while activeSideChatId points to a side chat
            assertEquals(mainPreviewBefore, conv.cleanPreviewBody())

            conv.runState = BotRunState.RUNNING
            val att = ComposerAttachment("att_q1", AttachmentKind.FILE, "spec.md")
            val quote = BotReplyQuote("bui_1", "设计总监", "圆角规范")
            AppStore.sendBotConversationMessage(
                conversationId = conv.id,
                text = "排队核对圆角细节",
                attachments = listOf(att),
                replyQuote = quote,
            )
            val qp1 = conv.queuedPrompts.last()
            assertEquals(side.id, qp1.sideChatId)
            assertNotNull(qp1.bubbleId)
            val queuedBubble = side.messages.last()
            assertEquals(qp1.bubbleId, queuedBubble.id)
            assertEquals(BotDeliveryStatus.QUEUED, queuedBubble.deliveryStatus)

            // Editing queued prompt updates the corresponding QUEUED bubble text
            assertTrue(AppStore.editQueuedPrompt(conv.id, qp1.id, "排队核对 18dp 圆角细节"))
            assertEquals("排队核对 18dp 圆角细节", side.messages.last().text)

            // Canceling a second queued prompt removes its QUEUED bubble cleanly
            AppStore.sendBotConversationMessage(conv.id, "临时取消的排队项")
            val qp2 = conv.queuedPrompts.last()
            assertTrue(side.messages.any { it.id == qp2.bubbleId })
            assertTrue(AppStore.cancelQueuedPrompt(conv.id, qp2.id))
            assertTrue(side.messages.none { it.id == qp2.bubbleId })

            // Switch back to # 主聊 and dispatch the side-chat queued prompt in background
            AppStore.selectBotSideChat(conv.id, null)
            val mainSizeBeforeDispatch = conv.messages.size
            assertTrue(AppStore.dispatchNextQueuedPrompt(conv.id))
            assertEquals(mainSizeBeforeDispatch, conv.messages.size)
            assertTrue(side.hasUnread)
            val deliveredUser = side.messages.first { it.isFromUser && it.text == "排队核对 18dp 圆角细节" }
            assertEquals(BotDeliveryStatus.REPLIED, deliveredUser.deliveryStatus)
            assertEquals(1, deliveredUser.attachments.size)
            assertEquals("spec.md", deliveredUser.attachments.first().name)
            assertEquals("圆角规范", deliveredUser.replyQuote?.excerpt)
            // Side-chat dispatch must NOT leak into MEMORY.md
            assertEquals(origMem, AppStore.botById("bot_ui")!!.memoryMarkdown)

            // Selecting the side chat clears its unread dot; explicit "记入记忆" writes to MEMORY.md
            AppStore.selectBotSideChat(conv.id, side.id)
            assertFalse(side.hasUnread)
            assertTrue(AppStore.distillSideChatBubbleToMemory("bot_ui", "旁聊提炼结论：所有弹窗统一 18dp 圆角"))
            assertTrue(AppStore.botById("bot_ui")!!.memoryMarkdown.contains("旁聊提炼结论：所有弹窗统一 18dp 圆角"))
        } finally {
            conv.sideChats.clear()
            conv.activeSideChatId = null
            conv.messages.clear()
            conv.messages.addAll(origMsgs)
            conv.queuedPrompts.clear()
            conv.queuedPrompts.addAll(origQueue)
            conv.runState = origRun
            AppStore.updateBotMemoryMarkdown("bot_ui", origMem)
            AppStore.setBotAutoUpdateMemory("bot_ui", origAuto)
        }
    }

    @Test
    fun scheduleSyncDeleteReconcileCardForwardAndGroupConsensus() {
        val conv = AppStore.botConversations.first { it.id == "bconv_ui_design" }
        val group = AppStore.botConversations.first { it.id == "bconv_group_arch" }
        val origMsgs = conv.messages.toList()
        val origRun = conv.runState
        val origBot = AppStore.botById("bot_ui")!!
        val origGroupMode = group.discussionMode
        val origGroupTopicMsgs = group.activeMessages().toList()
        try {
            // 1. Schedule toggle syncs SCHEDULED_WATCH <-> IDLE and normalizes "" -> null
            assertTrue(AppStore.updateBotProfileConfig("bot_ui", cronLabel = "每天 18:00 日终总结"))
            assertEquals(BotRunState.SCHEDULED_WATCH, AppStore.botById("bot_ui")!!.runState)
            assertEquals(BotRunState.SCHEDULED_WATCH, conv.runState)
            assertTrue(AppStore.updateBotProfileConfig("bot_ui", cronLabel = ""))
            assertNull(AppStore.botById("bot_ui")!!.cronLabel)
            assertEquals(BotRunState.IDLE, AppStore.botById("bot_ui")!!.runState)
            assertEquals(BotRunState.IDLE, conv.runState)

            // 2. Deleting a pending approval bubble reconciles stuck APPROVAL_PAUSED state
            val apprBubble = BotChatBubble(
                id = "b_appr_test",
                isFromUser = false,
                text = "",
                timestamp = "刚刚",
                approvalCard = BotApprovalCard("ap_1", "执行清理脚本", "My-Mac", "rm -rf build", "高风险"),
            )
            conv.messages.add(apprBubble)
            conv.runState = BotRunState.APPROVAL_PAUSED
            assertEquals(1, AppStore.deleteBotBubbles(conv.id, listOf("b_appr_test")))
            assertEquals(BotRunState.IDLE, conv.runState)

            // 3. Single card-only bubble forward produces readable text, and merged forward lines are searchable
            val cardOnly = BotChatBubble(
                id = "b_qcard_only",
                isFromUser = false,
                text = "",
                timestamp = "刚刚",
                speakerBotId = "bot_ui",
                questionCard = BotQuestionCard("qc_only", "是否启用极简阴影方案？", listOf("启用", "跳过")),
            )
            conv.messages.add(cardOnly)
            assertEquals(1, AppStore.forwardBotBubbles(conv.id, listOf("b_qcard_only"), listOf(conv.id), merged = false))
            assertTrue(conv.messages.last().text.contains("是否启用极简阴影方案"))

            assertEquals(
                1,
                AppStore.forwardBotBubbles(
                    conv.id,
                    listOf(conv.messages.first().id, "b_qcard_only"),
                    listOf(conv.id),
                    merged = true,
                ),
            )
            val hits = AppStore.queryBotChatHistory("bot_ui", query = "极简阴影方案")
            assertTrue(hits.any { it.bubble.forwardRecord != null })

            // 4. Starred toggle & workspace binding
            val starAfter = AppStore.toggleBotStarred("bot_ui")
            assertEquals(!origBot.isStarred, starAfter)
            assertTrue(AppStore.updateBotWorkspacePath("bot_ui", "~/Workspace/milo-design"))
            assertEquals("~/Workspace/milo-design", AppStore.botById("bot_ui")!!.workspacePath)

            // 5. Group @全体成员 in MENTION_ONLY wakes all members; ROUNDTABLE appends consensus summary
            group.discussionMode = GroupDiscussionMode.MENTION_ONLY
            val beforeMentionAll = group.activeMessages().size
            AppStore.sendBotConversationMessage(group.id, "@全体成员 请同步各自模块状态")
            assertEquals(beforeMentionAll + 1 + group.memberBotIds.size, group.activeMessages().size)

            group.discussionMode = GroupDiscussionMode.ROUNDTABLE
            AppStore.sendBotConversationMessage(group.id, "评估 120Hz 列表局部刷新方案")
            assertTrue(group.activeMessages().last().text.contains("圆桌共识收口"))
        } finally {
            conv.messages.clear()
            conv.messages.addAll(origMsgs)
            conv.runState = origRun
            val bIdx = AppStore.bots.indexOfFirst { it.id == "bot_ui" }
            if (bIdx >= 0) AppStore.bots[bIdx] = origBot
            group.discussionMode = origGroupMode
            group.activeMessages().clear()
            group.activeMessages().addAll(origGroupTopicMsgs)
        }
    }

    @Test
    fun botPersistenceBinaryRoundTripPreservesAllFields() {
        val baos = ByteArrayOutputStream()
        BotPersistence.saveToStream(baos, AppStore.bots, AppStore.botConversations)
        val bytes = baos.toByteArray()
        assertTrue(bytes.isNotEmpty())

        val loaded = BotPersistence.loadFromStream(ByteArrayInputStream(bytes))
        assertNotNull(loaded)
        val (loadedBots, loadedConvs) = loaded!!
        assertEquals(AppStore.bots.size, loadedBots.size)
        assertEquals(AppStore.botConversations.size, loadedConvs.size)

        for (i in AppStore.bots.indices) {
            assertEquals(AppStore.bots[i].id, loadedBots[i].id)
            assertEquals(AppStore.bots[i].name, loadedBots[i].name)
            assertEquals(AppStore.bots[i].memoryMarkdown, loadedBots[i].memoryMarkdown)
            assertEquals(AppStore.bots[i].workspacePath, loadedBots[i].workspacePath)
            assertEquals(AppStore.bots[i].avatarStyle, loadedBots[i].avatarStyle)
        }
        val origGroup = AppStore.botConversations.first { it.id == "bconv_group_arch" }
        val loadedGroup = loadedConvs.first { it.id == "bconv_group_arch" }
        assertEquals(origGroup.topics.size, loadedGroup.topics.size)
        assertEquals(origGroup.topics.first().messages.size, loadedGroup.topics.first().messages.size)
        assertEquals(origGroup.orderSeq, loadedGroup.orderSeq)
    }
}
