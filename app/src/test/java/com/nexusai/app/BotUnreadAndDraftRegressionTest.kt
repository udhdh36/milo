package com.nexusai.app

import com.nexusai.app.model.ApprovalDecision
import com.nexusai.app.model.BotApprovalCard
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotGroupTopic
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.BotSideChat
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ConnectedDevice
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.core.AppIcon
import com.nexusai.app.model.MiniProgramItem
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.runtime.WireDeltaPayload
import com.nexusai.app.runtime.WireSnapshotPayload
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.BotPersistence
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class BotUnreadAndDraftRegressionTest {

    private fun makeDelta(
        rev: Long = 10L,
        kind: String = "botConvUpsert",
        session: ChatSession? = null,
        botConv: BotConversation? = null,
    ) = WireDeltaPayload(
        rev = rev,
        kind = kind,
        session = session,
        sessions = emptyList(),
        deletedSessionId = null,
        sessionId = null,
        messageId = null,
        textAppend = null,
        project = null,
        deletedProjectId = null,
        bot = null,
        deletedBotId = null,
        botConv = botConv,
        deletedBotConvId = null,
        botConvId = null,
        topicId = null,
        sideChatId = null,
        bubbleId = null,
        processStep = null,
        scheduledTask = null,
        deletedTaskId = null,
        providerSubscriptions = null,
        connectedHosts = null,
        hostEndpoints = emptyMap(),
        quota = null,
    )

    private fun makeSnapshot(
        rev: Long = 10L,
        serverId: String = "srv_test_1",
        sessions: List<ChatSession> = emptyList(),
        bots: List<BotContact> = emptyList(),
        botConversations: List<BotConversation> = emptyList(),
        connectedHosts: List<ConnectedDevice> = listOf(
            ConnectedDevice(
                id = serverId,
                name = "Test Mac",
                platform = "macOS",
                statusLabel = "在线",
                isCurrent = true,
                osKind = HostOsKind.MACOS,
            ),
        ),
    ) = WireSnapshotPayload(
        rev = rev,
        stateHash = "h_$rev",
        serverId = serverId,
        hostName = "Test Mac",
        endpoints = listOf("ws://127.0.0.1:8787/ws"),
        projects = emptyList(),
        sessions = sessions,
        bots = bots,
        botConversations = botConversations,
        scheduledTasks = emptyList(),
        providerSubscriptions = emptyList(),
        quota = null,
        connectedHosts = connectedHosts,
        hostEndpoints = mapOf(serverId to "ws://127.0.0.1:8787/ws"),
        settings = null,
    )

    private fun makeBot(id: String = "bot_colab", hostId: String = "srv_test_1") = BotContact(
        id = id,
        name = "colab抢机专员",
        roleTag = "算力抢机",
        category = "运维",
        model = "Gemini 4 Neon",
        avatarColor = 0xFFEA580C.toInt(),
        avatarGlyph = "C",
        isStarred = false,
        statusText = "空闲",
        hostId = hostId,
        avatarStyle = BotAvatarStyle.KITSUNE_FOX,
    )

    private inline fun withIsolatedAppStore(block: (MutableList<Pair<String, JSONObject>>) -> Unit) {
        val origBots = AppStore.bots.toList()
        val origConvs = AppStore.botConversations.toList()
        val origSessions = AppStore.sessions.toList()
        val origDevices = AppStore.connectedDevices.toList()
        val origDock = AppStore.activeDockId
        val origShowOther = AppStore.showOtherDevices
        val origConnected = AppStore.isRemoteConnected
        val origObserver = AppStore.remoteRpcObserverForTest
        val rpcs = mutableListOf<Pair<String, JSONObject>>()
        try {
            AppStore.clearBotReadWatermarksForTests()
            AppStore.remoteRpcObserverForTest = { m, p -> rpcs.add(m to p) }
            AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
            block(rpcs)
        } finally {
            AppStore.remoteRpcObserverForTest = origObserver
            AppStore.clearHostWorkspaceCacheForTests()
            AppStore.isRemoteConnected = origConnected
            AppStore.clearBotReadWatermarksForTests()
            AppStore.bots.clear()
            AppStore.bots.addAll(origBots)
            AppStore.botConversations.clear()
            AppStore.botConversations.addAll(origConvs)
            AppStore.sessions.clear()
            AppStore.sessions.addAll(origSessions)
            AppStore.connectedDevices.clear()
            AppStore.connectedDevices.addAll(origDevices)
            AppStore.setShowOtherDevices(origShowOther)
            AppStore.selectDockItem(origDock)
        }
    }

    @Test
    fun createBotStartsWithZeroUnread() = withIsolatedAppStore { _ ->
        val created = AppStore.createBot(
            name = "新建助手",
            roleTag = "研发",
            model = "Gemini 4 Neon",
        )
        val conv = AppStore.botConversations.first { it.botId == created.id }
        assertEquals("Newly created bot must start with unreadCount=0", 0, conv.unreadCount)
    }

    @Test
    fun openBotConversationSendsMarkReadAndReconnectSnapshotNeverResurrectsUnread() = withIsolatedAppStore { rpcs ->
        val bot = makeBot()
        val convId = "bconv_reconnect_test"
        val initialConv = BotConversation(
            id = convId,
            botId = bot.id,
            title = bot.name,
            kind = BotConvKind.DIRECT,
            hostId = bot.hostId,
            unreadCount = 1,
            lastTime = "10:01",
            readSeq = 2L,
            messages = mutableListOf(
                BotChatBubble(id = "u1", isFromUser = true, text = "开始", timestamp = "10:00", deliveryStatus = BotDeliveryStatus.READ, createdAtMs = 1000L),
                BotChatBubble(id = "a1", isFromUser = false, text = "抢机完成，拿到 A100。", timestamp = "10:01", deliveryStatus = BotDeliveryStatus.REPLIED, createdAtMs = 2000L),
            ),
            sideChats = mutableListOf(
                BotSideChat(id = "sc_1", title = "旁聊", messages = mutableListOf(), hasUnread = true),
            ),
            activeSideChatId = "sc_1",
        )
        AppStore.applyRemoteSnapshot(makeSnapshot(rev = 1, bots = listOf(bot), botConversations = listOf(initialConv)))
        assertEquals(1, AppStore.botConversations.first { it.id == convId }.unreadCount)

        // Open conversation -> clears unread locally AND emits botConv.markRead RPC.
        rpcs.clear()
        AppStore.openBotConversation(convId)
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)
        assertFalse(AppStore.botConversations.first { it.id == convId }.sideChats[0].hasUnread)
        assertTrue(
            "Opening bot conversation must send botConv.markRead RPC",
            rpcs.any { it.first == "botConv.markRead" && it.second.optString("conversationId") == convId },
        )

        // Navigate away from bot chat, then simulate disconnect + reconnect snapshot carrying stale unreadCount=1 & hasUnread=true.
        AppStore.selectDockItem(AppStore.CORE_CHAT_ID)
        rpcs.clear()
        val staleReconnectConv = initialConv.copy(
            unreadCount = 1,
            readSeq = 2L,
            lastReadBubbleId = "",
            messages = initialConv.messages.toMutableList(),
            sideChats = mutableListOf(BotSideChat(id = "sc_1", title = "旁聊", messages = mutableListOf(), hasUnread = true)),
        )
        AppStore.applyRemoteSnapshot(makeSnapshot(rev = 2, bots = listOf(bot), botConversations = listOf(staleReconnectConv)))

        val afterReconnect = AppStore.botConversations.first { it.id == convId }
        assertEquals("Stale reconnect snapshot must NEVER resurrect unreadCount", 0, afterReconnect.unreadCount)
        assertFalse("Stale reconnect snapshot must NEVER resurrect sideChat hasUnread", afterReconnect.sideChats[0].hasUnread)
        assertTrue(
            "Suppressing stale reconnect unread should re-sync botConv.markRead to daemon",
            rpcs.any { it.first == "botConv.markRead" && it.second.optString("conversationId") == convId },
        )

        // When a genuinely NEW completed reply arrives while NOT viewing the bot, unreadCount=1 MUST show!
        val newReplyConv = staleReconnectConv.copy(
            unreadCount = 1,
            readSeq = 5L,
            lastReadBubbleId = "a1",
            messages = (initialConv.messages + BotChatBubble(
                id = "a2_new_conclusion",
                isFromUser = false,
                text = "第二轮任务也得出结论了。",
                timestamp = "10:05",
                deliveryStatus = BotDeliveryStatus.REPLIED,
                createdAtMs = 5000L,
            )).toMutableList(),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 3, botConv = newReplyConv))
        assertEquals(
            "Genuine new conclusion bubble when backgrounded must show unreadCount=1",
            1,
            AppStore.botConversations.first { it.id == convId }.unreadCount,
        )

        // When actively viewing the bot in foreground, incoming unreadCount=1 is immediately suppressed & sends markRead.
        AppStore.openBotConversation(convId)
        rpcs.clear()
        val fgReplyConv = newReplyConv.copy(
            unreadCount = 1,
            readSeq = 6L,
            messages = (newReplyConv.messages + BotChatBubble(
                id = "a3_fg",
                isFromUser = false,
                text = "前台收到的新回复。",
                timestamp = "10:06",
                deliveryStatus = BotDeliveryStatus.REPLIED,
                createdAtMs = 6000L,
            )).toMutableList(),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 4, botConv = fgReplyConv))
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)
        assertTrue(rpcs.any { it.first == "botConv.markRead" && it.second.optString("conversationId") == convId })
    }

    @Test
    fun replyingPlaceholderDoesNotSwallowFutureCompletionUnread() = withIsolatedAppStore { _ ->
        val bot = makeBot()
        val convId = "bconv_replying_watermark"
        val streamingConv = BotConversation(
            id = convId,
            botId = bot.id,
            title = bot.name,
            kind = BotConvKind.DIRECT,
            hostId = bot.hostId,
            unreadCount = 0,
            lastTime = "11:00",
            readSeq = 1L,
            runState = BotRunState.RUNNING,
            messages = mutableListOf(
                BotChatBubble(id = "u1", isFromUser = true, text = "帮我跑实验", timestamp = "11:00", deliveryStatus = BotDeliveryStatus.READ, createdAtMs = 1000L),
                BotChatBubble(id = "a_streaming", isFromUser = false, text = "", timestamp = "11:00", deliveryStatus = BotDeliveryStatus.REPLYING, createdAtMs = 2000L),
            ),
        )
        AppStore.applyRemoteSnapshot(makeSnapshot(rev = 1, bots = listOf(bot), botConversations = listOf(streamingConv)))
        // User views chat while bot is still REPLYING, then switches away to Chat tab.
        AppStore.openBotConversation(convId)
        AppStore.selectDockItem(AppStore.CORE_CHAT_ID)

        // 1. Bot pauses with pending approval card on the SAME bubble ID -> must trigger unread=1!
        val approvalPausedConv = streamingConv.copy(
            unreadCount = 1,
            readSeq = 2L,
            runState = BotRunState.APPROVAL_PAUSED,
            messages = mutableListOf(
                streamingConv.messages[0],
                streamingConv.messages[1].copy(
                    approvalCard = BotApprovalCard(
                        id = "appr_1",
                        title = "执行脚本",
                        hostName = "Test Mac",
                        commandPreview = "python run.py",
                        riskLabel = "命令执行",
                        decision = ApprovalDecision.PENDING,
                    ),
                ),
            ),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 2, botConv = approvalPausedConv))
        assertEquals(1, AppStore.botConversations.first { it.id == convId }.unreadCount)

        // 2. Later, bubble finalizes to REPLIED with conclusion while user is away -> must show unread=1!
        val finishedConv = streamingConv.copy(
            unreadCount = 1,
            readSeq = 3L,
            runState = BotRunState.IDLE,
            messages = mutableListOf(
                streamingConv.messages[0],
                streamingConv.messages[1].copy(
                    text = "实验跑完了，准确率提升 4.2%。",
                    deliveryStatus = BotDeliveryStatus.REPLIED,
                ),
            ),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 3, botConv = finishedConv))
        assertEquals(1, AppStore.botConversations.first { it.id == convId }.unreadCount)
    }

    @Test
    fun zombieDraftNeverResurrectsAfterDeletionWhileUnsentLocalDraftIsPreserved() = withIsolatedAppStore { _ ->
        val bot = makeBot()
        val convId = "bconv_zombie_draft"
        val sessId = "sess_zombie_draft"

        // Start with empty local drafts (simulating user cleared or sent "怎么又显示中断").
        val localConv = BotConversation(
            id = convId,
            botId = bot.id,
            title = bot.name,
            kind = BotConvKind.DIRECT,
            hostId = bot.hostId,
            unreadCount = 0,
            lastTime = "12:00",
            messages = mutableListOf(),
            draftText = "",
            topics = mutableListOf(BotGroupTopic(id = "tp_1", title = "主频道", messages = mutableListOf(), draftText = "")),
            sideChats = mutableListOf(BotSideChat(id = "sc_1", title = "旁聊", messages = mutableListOf(), draftText = "")),
        )
        val localSess = ChatSession(
            id = sessId,
            title = "主对话",
            projectId = null,
            groupLabel = "今天",
            modelName = "Gemini 4 Neon",
            updatedAt = "刚刚",
            messages = mutableListOf(),
            draftText = "",
        )
        AppStore.applyRemoteSnapshot(
            makeSnapshot(
                rev = 1,
                sessions = listOf(localSess),
                bots = listOf(bot),
                botConversations = listOf(localConv),
            ),
        )

        // Remote snapshot & delta arrive carrying stale zombie draftText "怎么又显示中断".
        val staleRemoteConv = localConv.copy(
            draftText = "怎么又显示中断",
            topics = mutableListOf(BotGroupTopic(id = "tp_1", title = "主频道", messages = mutableListOf(), draftText = "僵尸话题草稿")),
            sideChats = mutableListOf(BotSideChat(id = "sc_1", title = "旁聊", messages = mutableListOf(), draftText = "僵尸旁聊草稿")),
        )
        val staleRemoteSess = localSess.copy(draftText = "僵尸会话草稿")

        AppStore.applyRemoteSnapshot(
            makeSnapshot(
                rev = 2,
                sessions = listOf(staleRemoteSess),
                bots = listOf(bot),
                botConversations = listOf(staleRemoteConv),
            ),
        )
        val convAfterSnap = AppStore.botConversations.first { it.id == convId }
        assertEquals("", convAfterSnap.draftText)
        assertEquals("", convAfterSnap.topics[0].draftText)
        assertEquals("", convAfterSnap.sideChats[0].draftText)
        assertEquals("", AppStore.sessions.first { it.id == sessId }.draftText)

        AppStore.applyRemoteDelta(makeDelta(rev = 3, session = staleRemoteSess, botConv = staleRemoteConv))
        val convAfterDelta = AppStore.botConversations.first { it.id == convId }
        assertEquals("", convAfterDelta.draftText)
        assertEquals("", convAfterDelta.topics[0].draftText)
        assertEquals("", convAfterDelta.sideChats[0].draftText)
        assertEquals("", AppStore.sessions.first { it.id == sessId }.draftText)

        // Meanwhile, an active unsent local draft IS preserved across remote snapshots & deltas.
        AppStore.updateBotConversationDraft(convId, "正在输入的新消息")
        val sIdx = AppStore.sessions.indexOfFirst { it.id == sessId }
        AppStore.sessions[sIdx] = AppStore.sessions[sIdx].copy(draftText = "正在输入的会话草稿")
        AppStore.applyRemoteDelta(makeDelta(rev = 4, session = staleRemoteSess, botConv = staleRemoteConv))
        assertEquals("正在输入的新消息", AppStore.botConversations.first { it.id == convId }.draftText)
        assertEquals("正在输入的会话草稿", AppStore.sessions.first { it.id == sessId }.draftText)

        // Wire codec MUST strip all draftText fields on encode so local drafts never leak to daemon.
        val encodedConv = MiloWireCodec.encodeBotConversation(AppStore.botConversations.first { it.id == convId })
        assertEquals("", encodedConv.optString("draftText"))
        val encodedSess = MiloWireCodec.encodeSession(AppStore.sessions.first { it.id == sessId })
        assertEquals("", encodedSess.optString("draftText"))
    }

    @Test
    fun toggleBotUnreadEmitsSetUnreadAndMarkReadAndPersistenceRoundTripsWatermarkFields() = withIsolatedAppStore { rpcs ->
        val bot = makeBot()
        val convId = "bconv_toggle_persist"
        val conv = BotConversation(
            id = convId,
            botId = bot.id,
            title = bot.name,
            kind = BotConvKind.DIRECT,
            hostId = bot.hostId,
            unreadCount = 0,
            lastTime = "12:00",
            readSeq = 7L,
            lastReadBubbleId = "b_last",
            messages = mutableListOf(
                BotChatBubble(id = "b_last", isFromUser = false, text = "结论", timestamp = "12:00", deliveryStatus = BotDeliveryStatus.REPLIED, createdAtMs = 3000L),
            ),
        )
        AppStore.applyRemoteSnapshot(makeSnapshot(rev = 1, bots = listOf(bot), botConversations = listOf(conv)))

        // Persistence round-trip preserves readSeq and lastReadBubbleId.
        val bos = ByteArrayOutputStream()
        BotPersistence.saveToStream(bos, listOf(bot), listOf(conv))
        val (_, restoredConvs) = BotPersistence.loadFromStream(ByteArrayInputStream(bos.toByteArray()))!!
        assertEquals(7L, restoredConvs[0].readSeq)
        assertEquals("b_last", restoredConvs[0].lastReadBubbleId)

        // Manual mark-unread -> sends botConv.setUnread(1).
        rpcs.clear()
        assertTrue(AppStore.toggleBotConversationUnread(convId))
        assertEquals(1, AppStore.botConversations.first { it.id == convId }.unreadCount)
        assertTrue(
            rpcs.any {
                it.first == "botConv.setUnread" &&
                    it.second.optString("conversationId") == convId &&
                    it.second.optInt("unreadCount") == 1
            },
        )

        // Manual mark-read -> sends botConv.markRead(clearAllScopes=true).
        rpcs.clear()
        assertFalse(AppStore.toggleBotConversationUnread(convId))
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)
        assertTrue(
            rpcs.any {
                it.first == "botConv.markRead" &&
                    it.second.optString("conversationId") == convId &&
                    it.second.optBoolean("clearAllScopes")
            },
        )
    }

    @Test
    fun returningFromBackgroundProfileOrMiniProgramAndNavigatingBackNeverLeavesUnread() = withIsolatedAppStore { rpcs ->
        val bot = makeBot()
        val convId = "bconv_fg_return_back"
        val baseConv = BotConversation(
            id = convId,
            botId = bot.id,
            title = bot.name,
            kind = BotConvKind.DIRECT,
            hostId = bot.hostId,
            unreadCount = 0,
            lastTime = "14:00",
            readSeq = 1L,
            messages = mutableListOf(
                BotChatBubble(id = "u1", isFromUser = true, text = "帮我查日志", timestamp = "14:00", deliveryStatus = BotDeliveryStatus.READ, createdAtMs = 1000L),
            ),
        )
        AppStore.applyRemoteSnapshot(makeSnapshot(rev = 1, bots = listOf(bot), botConversations = listOf(baseConv)))

        // 1. User opens bot chat, backgrounds app while waiting, bot replies -> unread=1 while away.
        AppStore.openBotConversation(convId)
        AppStore.setAppForeground(false)
        val bgReply = baseConv.copy(
            unreadCount = 1,
            readSeq = 2L,
            lastReadBubbleId = "u1",
            messages = (baseConv.messages + BotChatBubble(
                id = "a1_bg",
                isFromUser = false,
                text = "日志查完了，一切正常。",
                timestamp = "14:01",
                deliveryStatus = BotDeliveryStatus.REPLIED,
                createdAtMs = 2000L,
            )).toMutableList(),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 2, botConv = bgReply))
        assertEquals(1, AppStore.botConversations.first { it.id == convId }.unreadCount)

        // Returning to foreground inside the open bot chat clears unread immediately & sends markRead.
        rpcs.clear()
        AppStore.setAppForeground(true)
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)
        assertTrue(rpcs.any { it.first == "botConv.markRead" && it.second.optString("conversationId") == convId })

        // Navigating back to the Bot list keeps unread=0 and dock badge=0.
        assertTrue(AppStore.navigateBackInBotStack())
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)
        assertEquals(0, AppStore.dockItems.first { it.id == AppStore.CORE_BOT_ID }.badgeCount)

        // 2. Open bot chat -> open BotProfile -> reply arrives while on profile -> back to chat clears unread -> back to list stays 0.
        AppStore.openBotConversation(convId)
        AppStore.openBotProfile(bot.id, fromChat = true)
        val profReply = bgReply.copy(
            unreadCount = 1,
            readSeq = 3L,
            lastReadBubbleId = "a1_bg",
            messages = (bgReply.messages + BotChatBubble(
                id = "a2_prof",
                isFromUser = false,
                text = "第二条回复。",
                timestamp = "14:02",
                deliveryStatus = BotDeliveryStatus.REPLIED,
                createdAtMs = 3000L,
            )).toMutableList(),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 3, botConv = profReply))
        assertEquals(1, AppStore.botConversations.first { it.id == convId }.unreadCount)

        rpcs.clear()
        assertTrue(AppStore.navigateBackInBotStack()) // pop profile -> reveal chat
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)
        assertTrue(rpcs.any { it.first == "botConv.markRead" && it.second.optString("conversationId") == convId })
        assertTrue(AppStore.navigateBackInBotStack()) // pop chat -> back to list
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)

        // 3. Open bot chat -> open MiniProgram -> reply arrives -> closeMiniProgram clears unread -> back stays 0.
        AppStore.openBotConversation(convId)
        AppStore.openMiniProgram(
            MiniProgramItem(
                id = "mp_test",
                name = "测试小程序",
                category = "工具",
                summary = "调试",
                icon = AppIcon.BOT,
                accentColor = 0xFF3B82F6.toInt(),
            ),
        )
        val mpReply = profReply.copy(
            unreadCount = 1,
            readSeq = 4L,
            lastReadBubbleId = "a2_prof",
            messages = (profReply.messages + BotChatBubble(
                id = "a3_mp",
                isFromUser = false,
                text = "小程序期间的回复。",
                timestamp = "14:03",
                deliveryStatus = BotDeliveryStatus.REPLIED,
                createdAtMs = 4000L,
            )).toMutableList(),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 4, botConv = mpReply))
        assertEquals(1, AppStore.botConversations.first { it.id == convId }.unreadCount)

        rpcs.clear()
        AppStore.closeMiniProgram()
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)
        assertTrue(rpcs.any { it.first == "botConv.markRead" && it.second.optString("conversationId") == convId })
        assertTrue(AppStore.navigateBackInBotStack())
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)
    }

    @Test
    fun foregroundReadKeepsPendingMarkReadUntilServerConfirmsZeroSoBackNavNeverResurrectsUnread() = withIsolatedAppStore { rpcs ->
        val bot = makeBot()
        val convId = "bconv_pending_mark_read_race"
        val initial = BotConversation(
            id = convId,
            botId = bot.id,
            title = bot.name,
            kind = BotConvKind.DIRECT,
            hostId = bot.hostId,
            unreadCount = 0,
            lastTime = "15:00",
            readSeq = 10L,
            messages = mutableListOf(
                BotChatBubble(id = "u1", isFromUser = true, text = "你好", timestamp = "15:00", deliveryStatus = BotDeliveryStatus.READ, createdAtMs = 1000L),
            ),
        )
        AppStore.applyRemoteSnapshot(makeSnapshot(rev = 1, bots = listOf(bot), botConversations = listOf(initial)))
        AppStore.openBotConversation(convId)

        // 1. Reply finishes while user is actively viewing the bot in foreground -> cleared locally & markRead sent.
        rpcs.clear()
        val fgReply = initial.copy(
            unreadCount = 1,
            readSeq = 11L,
            lastReadBubbleId = "u1",
            messages = (initial.messages + BotChatBubble(
                id = "a1_done",
                isFromUser = false,
                text = "你好！已经处理好了。",
                timestamp = "15:01",
                deliveryStatus = BotDeliveryStatus.REPLIED,
                createdAtMs = 2000L,
            )).toMutableList(),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 2, botConv = fgReply))
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)
        assertTrue(rpcs.any { it.first == "botConv.markRead" && it.second.optString("conversationId") == convId })

        // 2. User immediately navigates back to the Bot list BEFORE daemon processes markRead.
        assertTrue(AppStore.navigateBackInBotStack())
        assertEquals(0, AppStore.botConversations.first { it.id == convId }.unreadCount)

        // 3. Before daemon ACK lands, a reconnect snapshot / in-flight delta arrives with unreadCount=1 for the SAME bubble
        //    even with bumped readSeq & empty lastReadBubbleId -> pendingMarkRead MUST still suppress it!
        rpcs.clear()
        val inFlightRace = fgReply.copy(
            unreadCount = 1,
            readSeq = 12L,
            lastReadBubbleId = "",
            messages = fgReply.messages.toMutableList(),
        )
        AppStore.applyRemoteSnapshot(makeSnapshot(rev = 3, bots = listOf(bot), botConversations = listOf(inFlightRace)))
        assertEquals(
            "In-flight snapshot before daemon confirms markRead must NOT resurrect unread badge on Bot list",
            0,
            AppStore.botConversations.first { it.id == convId }.unreadCount,
        )
        assertTrue(rpcs.any { it.first == "botConv.markRead" && it.second.optString("conversationId") == convId })

        // 4. Daemon confirms unreadCount=0 -> clears pendingMarkRead; later explicit remote mark-unread works normally!
        val serverAck = fgReply.copy(
            unreadCount = 0,
            readSeq = 13L,
            lastReadBubbleId = "a1_done",
            messages = fgReply.messages.toMutableList(),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 4, botConv = serverAck))
        val explicitManualUnread = serverAck.copy(
            unreadCount = 1,
            readSeq = 14L,
            lastReadBubbleId = "",
            messages = fgReply.messages.toMutableList(),
        )
        AppStore.applyRemoteDelta(makeDelta(rev = 5, botConv = explicitManualUnread))
        assertEquals(1, AppStore.botConversations.first { it.id == convId }.unreadCount)
    }
}
