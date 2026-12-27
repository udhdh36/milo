package com.nexusai.app

import com.nexusai.app.core.AppIcon
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotGroupTopic
import com.nexusai.app.model.BotRoleKind
import com.nexusai.app.model.BotSideChat
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ChatSubPage
import com.nexusai.app.model.ConnectedDevice
import com.nexusai.app.model.DockBarItem
import com.nexusai.app.model.DockItemKind
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.model.SettingsRoute
import com.nexusai.app.runtime.MiloStreamService
import com.nexusai.app.runtime.WireNotifyEvent
import com.nexusai.app.runtime.WireSnapshotPayload
import com.nexusai.app.state.AppStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRoutingTest {

    private fun makeBot(
        id: String,
        name: String,
        style: BotAvatarStyle = BotAvatarStyle.KITSUNE_FOX,
        color: Int = 0xFFEA580C.toInt(),
        roleKind: BotRoleKind = BotRoleKind.SPECIALIST,
    ) = BotContact(
        id = id,
        name = name,
        roleTag = "测试助手",
        category = "研发",
        model = "Gemini 4 Neon",
        avatarColor = color,
        avatarGlyph = name.take(1),
        isStarred = false,
        statusText = "空闲",
        hostId = "srv_notify",
        roleKind = roleKind,
        avatarStyle = style,
    )

    private fun makeSession(id: String, title: String) = ChatSession(
        id = id,
        title = title,
        projectId = null,
        groupLabel = "今天",
        modelName = "Gemini 4 Neon",
        updatedAt = "刚刚",
        messages = mutableListOf(),
    )

    private inline fun withIsolatedStore(block: () -> Unit) {
        val origBots = AppStore.bots.toList()
        val origConvs = AppStore.botConversations.toList()
        val origSessions = AppStore.sessions.toList()
        val origDockItems = AppStore.dockItems.toList()
        val origDock = AppStore.activeDockId
        val origNotifyComplete = AppStore.notifyOnTaskComplete
        val origNotifyApproval = AppStore.notifyOnApprovalRequired
        val origInFg = AppStore.isAppInForeground
        val origConnected = AppStore.isRemoteConnected
        val origDevices = AppStore.connectedDevices.toList()
        try {
            AppStore.consumePendingNotificationBanner()
            block()
        } finally {
            AppStore.clearHostWorkspaceCacheForTests()
            AppStore.isRemoteConnected = origConnected
            AppStore.bots.clear()
            AppStore.bots.addAll(origBots)
            AppStore.botConversations.clear()
            AppStore.botConversations.addAll(origConvs)
            AppStore.sessions.clear()
            AppStore.sessions.addAll(origSessions)
            AppStore.dockItems.clear()
            AppStore.dockItems.addAll(origDockItems)
            AppStore.connectedDevices.clear()
            AppStore.connectedDevices.addAll(origDevices)
            AppStore.setNotifyOnTaskComplete(origNotifyComplete)
            AppStore.setNotifyOnApprovalRequired(origNotifyApproval)
            AppStore.setAppForeground(origInFg)
            AppStore.selectDockItem(origDock)
            AppStore.consumePendingNotificationBanner()
        }
    }

    @Test
    fun resolvePresentationAttributesSenderForBotDMGroupSessionAndDevice() {
        val dm = MiloStreamService.resolvePresentation(
            MiloStreamService.AlertSpec(
                kind = "task_complete",
                title = "小狐狸 已回复",
                body = "GPU 已抢占成功",
                targetType = "bot",
                targetId = "bconv_fox",
                senderId = "bot_fox",
                senderName = "小狐狸",
                senderAvatarStyle = BotAvatarStyle.KITSUNE_FOX,
                senderAvatarColor = 0xFFEA580C.toInt(),
                conversationName = "小狐狸",
            ),
        )
        assertTrue(dm.useMessagingStyle)
        assertFalse(dm.isGroupConversation)
        assertEquals("小狐狸", dm.senderName)
        assertEquals("小狐狸", dm.contentTitle)
        assertEquals("GPU 已抢占成功", dm.messageBody)
        assertEquals("bot:bconv_fox", dm.notifKey)

        val group = MiloStreamService.resolvePresentation(
            MiloStreamService.AlertSpec(
                kind = "task_complete",
                title = "研发作战室 · 架构师",
                body = "架构师: 已完成压测报告",
                targetType = "bot",
                targetId = "bconv_grp",
                senderId = "bot_arch",
                senderName = "架构师",
                senderAvatarStyle = BotAvatarStyle.WISE_OWL,
                conversationName = "研发作战室",
                topicId = "topic_perf",
                isGroup = true,
            ),
        )
        assertTrue(group.useMessagingStyle)
        assertTrue(group.isGroupConversation)
        assertEquals("研发作战室", group.conversationTitle)
        assertEquals("架构师", group.senderName)
        assertEquals("已完成压测报告", group.messageBody)
        assertEquals("bot:bconv_grp:topic:topic_perf", group.notifKey)

        val session = MiloStreamService.resolvePresentation(
            MiloStreamService.AlertSpec(
                kind = "approval_required",
                title = "需要审批：线上发布",
                body = "执行迁移脚本",
                targetType = "session",
                targetId = "sess_rel",
                senderName = "线上发布",
                conversationName = "线上发布",
            ),
        )
        assertFalse(session.useMessagingStyle)
        assertEquals("线上发布", session.senderName)
        assertEquals("session:sess_rel", session.notifKey)

        val device = MiloStreamService.resolvePresentation(
            MiloStreamService.AlertSpec(
                kind = "deviceApprovalRequired",
                title = "新设备请求连接",
                body = "Pixel 9 请求接入",
                targetType = "device",
                targetId = "dev_pixel9",
                senderName = "Pixel 9",
            ),
        )
        assertFalse(device.useMessagingStyle)
        assertEquals("device:dev_pixel9", device.notifKey)
    }

    @Test
    fun distinctSendersScopesAndSessionsProduceDistinctNotificationIdsAndUris() {
        val keys = listOf(
            MiloStreamService.buildNotificationKey("bot", "bconv_a", "", ""),
            MiloStreamService.buildNotificationKey("bot", "bconv_b", "", ""),
            MiloStreamService.buildNotificationKey("bot", "bconv_a", "", "side_1"),
            MiloStreamService.buildNotificationKey("bot", "bconv_grp", "topic_1", ""),
            MiloStreamService.buildNotificationKey("bot", "bconv_grp", "topic_2", ""),
            MiloStreamService.buildNotificationKey("session", "sess_1", "", ""),
            MiloStreamService.buildNotificationKey("session", "sess_2", "", ""),
            MiloStreamService.buildNotificationKey("device", "dev_1", "", ""),
        )
        assertEquals("All notification keys must be distinct", keys.size, keys.toSet().size)

        val ids = keys.map { MiloStreamService.stableNotificationId(it) }
        assertEquals("All stable notification IDs must be distinct", ids.size, ids.toSet().size)

        val uriA = MiloStreamService.buildNotificationUriString(
            MiloStreamService.AlertSpec(
                kind = "task_complete",
                title = "A",
                body = "B",
                targetType = "bot",
                targetId = "bconv_a",
                sideChatId = "side_1",
                bubbleId = "b1",
                senderId = "bot_fox",
            ),
            resolvedType = "bot",
        )
        val uriB = MiloStreamService.buildNotificationUriString(
            MiloStreamService.AlertSpec(
                kind = "task_complete",
                title = "A",
                body = "B",
                targetType = "bot",
                targetId = "bconv_a",
                sideChatId = "",
                bubbleId = "b2",
            ),
            resolvedType = "bot",
        )
        assertTrue(uriA.contains("senderId=bot_fox"))
        assertNotEquals("Main chat and side chat URIs must never collide", uriA, uriB)
    }

    @Test
    fun foregroundNotifyRespectsScopeMuteAndProducesSenderBanner() = withIsolatedStore {
        val fox = makeBot("bot_fox", "小狐狸", BotAvatarStyle.KITSUNE_FOX, 0xFFEA580C.toInt())
        val owl = makeBot("bot_owl", "猫头鹰", BotAvatarStyle.WISE_OWL, 0xFF3B82F6.toInt())
        val dmFox = BotConversation(
            id = "bconv_fox",
            botId = fox.id,
            title = fox.name,
            kind = BotConvKind.DIRECT,
            hostId = fox.hostId,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(),
            sideChats = mutableListOf(BotSideChat(id = "side_gpu", title = "GPU 抢卡", messages = mutableListOf())),
        )
        val mutedOwl = BotConversation(
            id = "bconv_owl",
            botId = owl.id,
            title = owl.name,
            kind = BotConvKind.DIRECT,
            hostId = owl.hostId,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(),
            isMuted = true,
        )
        val sess1 = makeSession("sess_1", "代码审查")
        val sess2 = makeSession("sess_2", "日志分析")

        AppStore.bots.clear()
        AppStore.bots.addAll(listOf(fox, owl))
        AppStore.botConversations.clear()
        AppStore.botConversations.addAll(listOf(dmFox, mutedOwl))
        AppStore.sessions.clear()
        AppStore.sessions.addAll(listOf(sess1, sess2))
        AppStore.setNotifyOnTaskComplete(true)
        AppStore.setNotifyOnApprovalRequired(true)
        AppStore.setAppForeground(true)

        assertNull(AppStore.resolveChiefBotId())
        assertFalse(AppStore.openChiefConversation())
        AppStore.handleIncomingNotify(
            WireNotifyEvent(
                kind = "routine_alert", title = "Report", body = "Other bot",
                targetType = "bot", targetId = dmFox.id, senderId = owl.id,
            ),
        )
        assertNull(AppStore.consumePendingNotificationBanner())

        // Actively viewing Fox main chat -> Fox main chat notification is suppressed
        AppStore.openBotConversation("bconv_fox", forceScope = true)
        AppStore.handleIncomingNotify(
            WireNotifyEvent(
                kind = "task_complete",
                title = "小狐狸 已回复",
                body = "主对话消息",
                targetType = "bot",
                targetId = "bconv_fox",
                senderId = fox.id,
                senderName = fox.name,
            ),
        )
        assertNull("Active main chat should suppress main-chat alert", AppStore.consumePendingNotificationBanner())

        // Same Fox bot, but message is in side_gpu -> MUST NOT be suppressed!
        AppStore.handleIncomingNotify(
            WireNotifyEvent(
                kind = "task_complete",
                title = "小狐狸 已回复",
                body = "旁聊 GPU 结果已出",
                targetType = "bot",
                targetId = "bconv_fox",
                senderId = fox.id,
                senderName = fox.name,
                sideChatId = "side_gpu",
                bubbleId = "bb_side_1",
            ),
        )
        val sideBanner = AppStore.consumePendingNotificationBanner()
        assertNotNull("Different side-chat scope must emit foreground banner", sideBanner)
        assertEquals("小狐狸", sideBanner!!.title)
        assertEquals(BotAvatarStyle.KITSUNE_FOX, sideBanner.avatarStyle)
        assertEquals("side_gpu", sideBanner.target.sideChatId)

        // Muted Owl bot -> suppressed
        AppStore.handleIncomingNotify(
            WireNotifyEvent(
                kind = "task_complete",
                title = "猫头鹰 已回复",
                body = "静音消息",
                targetType = "bot",
                targetId = "bconv_owl",
                senderId = owl.id,
                senderName = owl.name,
            ),
        )
        assertNull("Muted bot must suppress alert", AppStore.consumePendingNotificationBanner())

        // Chat session 2 arrives while viewing Fox -> banner targets sess_2
        AppStore.handleIncomingNotify(
            WireNotifyEvent(
                kind = "approval_required",
                title = "需要审批：日志分析",
                body = "执行 curl",
                targetType = "session",
                targetId = "sess_2",
                senderName = "日志分析",
            ),
        )
        val sessBanner = AppStore.consumePendingNotificationBanner()
        assertNotNull("Chat session alert while in Bot must emit banner", sessBanner)
        assertEquals("session", sessBanner!!.target.targetType)
        assertEquals("sess_2", sessBanner.target.targetId)
    }

    @Test
    fun openNotificationTargetRoutesToExactBotScopeGroupTopicChiefSessionDeviceAndDeferredSnapshot() = withIsolatedStore {
        val chief = makeBot("bot_chief", "幕僚长", BotAvatarStyle.SHIBA_INU, 0xFF10B981.toInt(), roleKind = BotRoleKind.DISPATCHER)
        val fox = makeBot("bot_fox", "小狐狸", BotAvatarStyle.KITSUNE_FOX, 0xFFEA580C.toInt())
        val chiefConv = BotConversation(
            id = "bconv_chief",
            botId = chief.id,
            title = chief.name,
            kind = BotConvKind.DISPATCHER,
            hostId = chief.hostId,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(),
        )
        val foxConv = BotConversation(
            id = "bconv_fox",
            botId = fox.id,
            title = fox.name,
            kind = BotConvKind.DIRECT,
            hostId = fox.hostId,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(),
            sideChats = mutableListOf(BotSideChat(id = "side_gpu", title = "GPU 抢卡", messages = mutableListOf())),
            activeSideChatId = "side_gpu",
        )
        val grpConv = BotConversation(
            id = "bconv_grp",
            botId = "",
            title = "研发作战室",
            kind = BotConvKind.GROUP,
            memberBotIds = mutableListOf(chief.id, fox.id),
            hostId = chief.hostId,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(),
            topics = mutableListOf(
                BotGroupTopic(id = "topic_a", title = "日常", messages = mutableListOf()),
                BotGroupTopic(id = "topic_b", title = "性能", messages = mutableListOf()),
            ),
            activeTopicId = "topic_a",
        )
        val sess = makeSession("sess_target", "重构通知路由")

        AppStore.bots.clear()
        AppStore.bots.addAll(listOf(chief, fox))
        AppStore.botConversations.clear()
        AppStore.botConversations.addAll(listOf(chiefConv, foxConv, grpConv))
        AppStore.sessions.clear()
        AppStore.sessions.add(sess)
        if (AppStore.dockItems.none { it.id == AppStore.DOCK_CHIEF_ID }) {
            AppStore.dockItems.add(
                DockBarItem(
                    id = AppStore.DOCK_CHIEF_ID,
                    title = "幕僚长",
                    icon = AppIcon.BOT,
                    kind = DockItemKind.PINNED_FEATURE,
                    accentColor = 0xFF10B981.toInt(),
                    targetId = "feat_chief",
                ),
            )
        }

        // 1. Bot DM main-chat notification resets activeSideChatId back to null!
        assertTrue(
            AppStore.openNotificationTarget(
                MiloStreamService.NotificationTarget("bot", "bconv_fox", bubbleId = "bb_main_9"),
            ),
        )
        assertEquals(AppStore.CORE_BOT_ID, AppStore.activeDockId)
        assertEquals("bconv_fox", AppStore.activeBotConversationId)
        assertNull(
            "Opening main-chat alert must exit side-chat back to main chat",
            AppStore.botConversations.first { it.id == "bconv_fox" }.activeSideChatId,
        )
        assertEquals("bb_main_9", AppStore.consumePendingBotJumpBubbleId("bconv_fox"))

        // 2. Bot SideChat notification switches into that exact side-chat
        assertTrue(
            AppStore.openNotificationTarget(
                MiloStreamService.NotificationTarget("bot", "bconv_fox", sideChatId = "side_gpu", bubbleId = "bb_side_2"),
            ),
        )
        assertEquals("side_gpu", AppStore.botConversations.first { it.id == "bconv_fox" }.activeSideChatId)

        // 3. Group Topic notification switches into that exact topic
        assertTrue(
            AppStore.openNotificationTarget(
                MiloStreamService.NotificationTarget("bot", "bconv_grp", topicId = "topic_b", bubbleId = "bb_grp_3"),
            ),
        )
        assertEquals("bconv_grp", AppStore.activeBotConversationId)
        assertEquals("topic_b", AppStore.botConversations.first { it.id == "bconv_grp" }.activeTopicId)
        assertEquals("bb_grp_3", AppStore.consumePendingBotJumpBubbleId("bconv_grp"))

        // Never open another Bot's DM, or guess a DM when the target is still loading.
        for (target in listOf(
            MiloStreamService.NotificationTarget("bot", foxConv.id, senderId = chief.id, kind = "proactive_spark"),
            MiloStreamService.NotificationTarget("bot", grpConv.id, senderId = fox.id, kind = "routine_alert"),
            MiloStreamService.NotificationTarget("bot", "bconv_missing", senderId = fox.id, kind = "routine_alert"),
        )) {
            assertFalse(AppStore.openNotificationTarget(target))
            assertEquals(grpConv.id, AppStore.activeBotConversationId)
        }

        // 4. Docked Chief routes to DOCK_CHIEF_ID when pinned on Dock
        assertTrue(
            AppStore.openNotificationTarget(
                MiloStreamService.NotificationTarget("bot", "bconv_chief"),
            ),
        )
        assertEquals(AppStore.DOCK_CHIEF_ID, AppStore.activeDockId)
        assertEquals("bconv_chief", AppStore.activeBotConversationId)

        // 5. Chat session routes directly to CORE_CHAT_ID + activeSessionId
        assertTrue(
            AppStore.openNotificationTarget(
                MiloStreamService.NotificationTarget("session", "sess_target"),
            ),
        )
        assertEquals(AppStore.CORE_CHAT_ID, AppStore.activeDockId)
        assertEquals("sess_target", AppStore.activeSessionId)

        // 6. Device approval opens Settings -> HOSTS
        assertTrue(
            AppStore.openNotificationTarget(
                MiloStreamService.NotificationTarget("device", "dev_1", kind = "deviceApprovalRequired"),
            ),
        )
        assertEquals(ChatSubPage.SETTINGS, AppStore.chatSubPage)
        assertEquals(SettingsRoute.HOSTS, AppStore.settingsRoute)

        // 7. Cold-start deferred routing: target missing initially -> fulfilled once snapshot arrives
        assertFalse(
            AppStore.openNotificationTarget(
                MiloStreamService.NotificationTarget("bot", "bconv_late", bubbleId = "bb_late_1"),
            ),
        )
        val lateBot = makeBot("bot_late", "新助手")
        val lateConv = BotConversation(
            id = "bconv_late",
            botId = lateBot.id,
            title = lateBot.name,
            kind = BotConvKind.DIRECT,
            hostId = lateBot.hostId,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(BotChatBubble(id = "bb_late_1", isFromUser = false, text = "你好", timestamp = "刚刚")),
        )
        // The conversation can arrive before its contact. Do not open it
        // with a recycled avatar or a different bot's detail view.
        AppStore.botConversations.add(lateConv)
        assertFalse(AppStore.openNotificationTarget(
            MiloStreamService.NotificationTarget("bot", lateConv.id, senderId = lateBot.id, kind = "routine_alert"),
        ))
        assertNotEquals(lateConv.id, AppStore.activeBotConversationId)
        AppStore.applyRemoteSnapshot(
            WireSnapshotPayload(
                rev = 99L,
                stateHash = "h99",
                serverId = "srv_notify",
                hostName = "Host",
                endpoints = listOf("ws://127.0.0.1:8787/ws"),
                projects = emptyList(),
                sessions = listOf(sess),
                bots = listOf(chief, fox, lateBot),
                botConversations = listOf(chiefConv, foxConv, grpConv, lateConv),
                scheduledTasks = emptyList(),
                providerSubscriptions = emptyList(),
                quota = null,
                connectedHosts = listOf(
                    ConnectedDevice(
                        id = "srv_notify",
                        name = "Host",
                        platform = "macOS",
                        statusLabel = "在线",
                        isCurrent = true,
                        osKind = HostOsKind.MACOS,
                    ),
                ),
                hostEndpoints = mapOf("srv_notify" to "ws://127.0.0.1:8787/ws"),
                settings = null,
            ),
        )
        assertEquals("bconv_late", AppStore.activeBotConversationId)
        assertEquals(AppStore.CORE_BOT_ID, AppStore.activeDockId)
        assertNotEquals("Fulfilling deferred bot target must leave settings overlay", ChatSubPage.SETTINGS, AppStore.chatSubPage)
    }
}
