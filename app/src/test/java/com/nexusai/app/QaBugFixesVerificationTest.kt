package com.nexusai.app

import com.nexusai.app.core.AppIcon
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotGroupTopic
import com.nexusai.app.model.BotRunState
import com.nexusai.app.model.BotSideChat
import com.nexusai.app.model.ChatMessage
import com.nexusai.app.model.ConnectedDevice
import com.nexusai.app.model.DockBarItem
import com.nexusai.app.model.DockItemKind
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.model.MiniProgramScheme
import com.nexusai.app.model.PinnableKind
import com.nexusai.app.model.ProjectItem
import com.nexusai.app.model.WorktreeLocationMode
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.runtime.MobileDirectApiClient
import com.nexusai.app.runtime.WireDeltaPayload
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.BotPersistence
import com.nexusai.app.state.ChatPersistence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class QaBugFixesVerificationTest {

    private fun makeBot(
        id: String,
        name: String,
        hostId: String = "dev_macbook_host",
        runState: BotRunState = BotRunState.IDLE,
        cronLabel: String? = null,
    ) = BotContact(
        id = id,
        name = name,
        roleTag = "测试",
        category = "研发",
        model = "Claude 4.6 Sonnet",
        avatarColor = 0xFF6366F1.toInt(),
        avatarGlyph = name.take(1),
        isStarred = false,
        statusText = "空闲",
        hostId = hostId,
        runState = runState,
        cronLabel = cronLabel,
        avatarStyle = BotAvatarStyle.KITSUNE_FOX,
    )

    @Test
    fun botHostFilterMatchesDefaultHostAliasAndEmptyHostOnSingleConnectedServer() {
        val origDevices = AppStore.connectedDevices.toList()
        val origShowOther = AppStore.showOtherDevices
        val origBots = AppStore.bots.toList()
        val origConvs = AppStore.botConversations.toList()
        try {
            AppStore.setShowOtherDevices(false)
            AppStore.connectedDevices.clear()
            AppStore.connectedDevices.add(
                ConnectedDevice(
                    id = "srv_real_mac_99",
                    name = "MacBook Pro",
                    platform = "macOS",
                    statusLabel = "在线",
                    isCurrent = true,
                    osKind = HostOsKind.MACOS,
                ),
            )
            AppStore.bots.clear()
            AppStore.bots.addAll(
                listOf(
                    makeBot(id = "bot_alias_test", name = "幕僚长", hostId = "dev_macbook_host"),
                    makeBot(id = "bot_blank_host_test", name = "架构师", hostId = ""),
                ),
            )
            AppStore.botConversations.clear()
            AppStore.botConversations.add(
                BotConversation(
                    botId = "bot_alias_test",
                    unreadCount = 0,
                    lastTime = "12:00",
                    messages = mutableListOf(
                        BotChatBubble(
                            id = "bb_1",
                            isFromUser = false,
                            text = "随时待命",
                            timestamp = "12:00",
                            deliveryStatus = BotDeliveryStatus.REPLIED,
                        ),
                    ),
                    id = "bconv_alias_test",
                    title = "幕僚长",
                    kind = BotConvKind.DIRECT,
                    hostId = "dev_macbook_host",
                ),
            )

            // Single server paired with srv_* id must still display dev_macbook_host & blank-host bots
            val visibleContacts = AppStore.filteredBotContacts("")
            val visibleConvs = AppStore.sortedBotConversations(query = "")
            assertEquals(2, visibleContacts.size)
            assertEquals(1, visibleConvs.size)
            assertEquals("bconv_alias_test", visibleConvs.first().id)

            // When 2 distinct servers exist and showOtherDevices=false, strict host isolation still applies
            AppStore.connectedDevices.add(
                ConnectedDevice(
                    id = "srv_other_linux_2",
                    name = "Linux Worker",
                    platform = "Linux",
                    statusLabel = "离线",
                    isCurrent = false,
                    osKind = HostOsKind.LINUX,
                ),
            )
            AppStore.bots.add(
                makeBot(id = "bot_remote_linux", name = "运维助手", hostId = "srv_other_linux_2"),
            )
            val filteredTwoHosts = AppStore.filteredBotContacts("")
            assertFalse(filteredTwoHosts.any { it.id == "bot_remote_linux" })
            assertTrue(filteredTwoHosts.any { it.id == "bot_alias_test" })
            assertTrue(filteredTwoHosts.any { it.id == "bot_blank_host_test" })

            // Enabling showOtherDevices reveals all hosts
            AppStore.setShowOtherDevices(true)
            assertTrue(AppStore.filteredBotContacts("").any { it.id == "bot_remote_linux" })
        } finally {
            AppStore.connectedDevices.clear()
            AppStore.connectedDevices.addAll(origDevices)
            AppStore.bots.clear()
            AppStore.bots.addAll(origBots)
            AppStore.botConversations.clear()
            AppStore.botConversations.addAll(origConvs)
            AppStore.setShowOtherDevices(origShowOther)
        }
    }

    @Test
    fun drawerSearchDoesNotSubsequenceFalseMatchBodyAndRanksTitleFirst() {
        val noiseSess = AppStore.createSession(title = "重构方案讨论", projectId = null)
        val pinnedBodySess = AppStore.createSession(title = "年度宏观经济备忘", projectId = null)
        val titleMatchSess = AppStore.createSession(title = "美国今年的GDP增长率是多少", projectId = null)
        try {
            // Noise session contains scattered letters g..d..p in body, but NOT the word "GDP"
            val noiseIdx = AppStore.sessions.indexOfFirst { it.id == noiseSess.id }
            AppStore.sessions[noiseIdx].messages.add(
                ChatMessage(
                    id = "m_noise",
                    isUser = false,
                    text = "Good design pattern for asynchronous Gradle build pipelines.",
                    timestamp = "12:00",
                ),
            )
            // Pinned session mentions GDP only in body
            val bodyIdx = AppStore.sessions.indexOfFirst { it.id == pinnedBodySess.id }
            AppStore.sessions[bodyIdx] = AppStore.sessions[bodyIdx].copy(isPinned = true)
            AppStore.sessions[bodyIdx].messages.add(
                ChatMessage(
                    id = "m_body_gdp",
                    isUser = false,
                    text = "季度报告指出今年实际 GDP 增速保持稳健。",
                    timestamp = "12:01",
                ),
            )

            val hits = AppStore.searchWorkspace("GDP").sessions
            assertFalse(
                "Unrelated body with scattered g/d/p must NOT match GDP",
                hits.any { it.id == noiseSess.id },
            )
            val titleRank = hits.indexOfFirst { it.id == titleMatchSess.id }
            val bodyRank = hits.indexOfFirst { it.id == pinnedBodySess.id }
            assertTrue("Title match must be present", titleRank >= 0)
            assertTrue("Body substring match must be present", bodyRank >= 0)
            assertTrue("Title match must rank ahead of body-only match even if body match is pinned", titleRank < bodyRank)
        } finally {
            AppStore.deleteSession(noiseSess.id)
            AppStore.deleteSession(pinnedBodySess.id)
            AppStore.deleteSession(titleMatchSess.id)
        }
    }

    @Test
    fun botConvDeltaPreservesMainSideChatAndTopicDrafts() {
        val origConvs = AppStore.botConversations.toList()
        val convId = "bconv_draft_preserve_qa"
        try {
            val localConv = BotConversation(
                botId = "bot_chief",
                unreadCount = 0,
                lastTime = "12:00",
                messages = mutableListOf(),
                id = convId,
                kind = BotConvKind.GROUP,
                title = "草稿保护群",
                draftText = "主输入框草稿未发送",
                sideChats = mutableListOf(
                    BotSideChat(id = "sc_1", title = "支线A", messages = mutableListOf(), draftText = "支线正在打字中"),
                ),
                topics = mutableListOf(
                    BotGroupTopic(id = "tp_1", title = "话题A", messages = mutableListOf(), draftText = "话题正在打字中"),
                ),
            )
            AppStore.botConversations.add(localConv)

            // Remote delta arrives with updated message and empty draft fields
            val remoteConv = localConv.copy(
                messages = mutableListOf(
                    BotChatBubble(
                        id = "bb_remote_new",
                        isFromUser = false,
                        text = "远端新回复",
                        timestamp = "12:05",
                        deliveryStatus = BotDeliveryStatus.REPLIED,
                    ),
                ),
                draftText = "",
                sideChats = mutableListOf(
                    BotSideChat(id = "sc_1", title = "支线A", messages = mutableListOf(), draftText = ""),
                ),
                topics = mutableListOf(
                    BotGroupTopic(id = "tp_1", title = "话题A", messages = mutableListOf(), draftText = ""),
                ),
            )
            AppStore.applyRemoteDelta(
                WireDeltaPayload(
                    rev = 999_001L,
                    kind = "botConv.upsert",
                    session = null,
                    sessions = emptyList(),
                    deletedSessionId = null,
                    sessionId = null,
                    messageId = null,
                    textAppend = null,
                    project = null,
                    deletedProjectId = null,
                    bot = null,
                    deletedBotId = null,
                    botConv = remoteConv,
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
                ),
            )

            val merged = AppStore.botConversations.first { it.id == convId }
            assertEquals("主输入框草稿未发送", merged.draftText)
            assertEquals("支线正在打字中", merged.sideChats.first { it.id == "sc_1" }.draftText)
            assertEquals("话题正在打字中", merged.topics.first { it.id == "tp_1" }.draftText)
            assertEquals("远端新回复", merged.messages.last().text)
        } finally {
            AppStore.botConversations.clear()
            AppStore.botConversations.addAll(origConvs)
        }
    }

    @Test
    fun remoteProjectDeltaUpdatesPinnableTilesAndPinnedDockTitle() {
        val origProjects = AppStore.projects.toList()
        val origTiles = AppStore.pinnableTiles.toList()
        val origDock = AppStore.dockItems.toList()
        val projId = "proj_remote_sync_qa"
        try {
            val remoteProj = ProjectItem(
                id = projId,
                name = "远端同步项目",
                branch = "main",
                subtitle = "初始描述",
                accentColor = 0xFF3B82F6.toInt(),
            )
            fun makeProjectDelta(p: ProjectItem, rev: Long) = WireDeltaPayload(
                rev = rev,
                kind = "project.upsert",
                session = null,
                sessions = emptyList(),
                deletedSessionId = null,
                sessionId = null,
                messageId = null,
                textAppend = null,
                project = p,
                deletedProjectId = null,
                bot = null,
                deletedBotId = null,
                botConv = null,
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

            AppStore.applyRemoteDelta(makeProjectDelta(remoteProj, 999_010L))
            val addedTile = AppStore.pinnableTiles.firstOrNull { it.kind == PinnableKind.PROJECT && it.targetId == projId }
            assertNotNull("Remote project delta must add tile to pinnableTiles", addedTile)
            assertEquals("远端同步项目", addedTile!!.title)

            // Pin project to dock, then rename via remote delta
            assertTrue(AppStore.pinTileToDock(addedTile, AppStore.dockItems.size))
            AppStore.applyRemoteDelta(makeProjectDelta(remoteProj.copy(name = "改名后的远端项目"), 999_011L))

            val updatedTile = AppStore.pinnableTiles.first { it.targetId == projId }
            val updatedDock = AppStore.dockItems.first { it.targetId == projId }
            assertEquals("改名后的远端项目", updatedTile.title)
            assertEquals("改名后的远端项目", updatedDock.title)
        } finally {
            AppStore.projects.clear()
            AppStore.projects.addAll(origProjects)
            AppStore.pinnableTiles.clear()
            AppStore.pinnableTiles.addAll(origTiles)
            AppStore.dockItems.clear()
            AppStore.dockItems.addAll(origDock)
        }
    }

    @Test
    fun httpProxyHandlesMalformedOrUnsupportedUrlsWithoutThrowing() {
        val missingScheme = MiloRemoteClient.executeHTTPProxyBlocking("GET", "api.github.com", "")
        assertEquals(0, missingScheme.first)
        assertTrue(missingScheme.second.isNotBlank())

        val unsupportedScheme = MiloRemoteClient.executeHTTPProxyBlocking("GET", "ftp://example.com/file", "")
        assertEquals(0, unsupportedScheme.first)
        assertTrue(unsupportedScheme.second.contains("http"))

        val blankUrl = MiloRemoteClient.executeHTTPProxyBlocking("GET", "   ", "")
        assertEquals(0, blankUrl.first)
        assertTrue(blankUrl.second.isNotBlank())
    }

    @Test
    fun botPersistenceResetsStaleRunningStateAndReplyingBubbleOnColdBoot() {
        val normalRunningBot = makeBot(
            id = "bot_cold_normal",
            name = "常规助手",
            runState = BotRunState.RUNNING,
            cronLabel = null,
        )
        val cronRunningBot = makeBot(
            id = "bot_cold_cron",
            name = "巡检助手",
            runState = BotRunState.RUNNING,
            cronLabel = "每 30 分钟",
        )
        val conv = BotConversation(
            botId = "bot_cold_normal",
            unreadCount = 0,
            lastTime = "10:00",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bb_replying",
                    isFromUser = false,
                    text = "半截回复",
                    timestamp = "10:00",
                    deliveryStatus = BotDeliveryStatus.REPLYING,
                ),
            ),
            id = "bconv_cold_1",
            kind = BotConvKind.DIRECT,
            title = "常规助手",
            runState = BotRunState.RUNNING,
        )

        val baos = ByteArrayOutputStream()
        BotPersistence.saveToStream(baos, listOf(normalRunningBot, cronRunningBot), listOf(conv))
        val loaded = BotPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))
        assertNotNull(loaded)
        val (loadedBots, loadedConvs) = loaded!!
        assertEquals(BotRunState.IDLE, loadedBots.first { it.id == "bot_cold_normal" }.runState)
        assertEquals(BotRunState.SCHEDULED_WATCH, loadedBots.first { it.id == "bot_cold_cron" }.runState)
        assertEquals(BotRunState.IDLE, loadedConvs.first { it.id == "bconv_cold_1" }.runState)
        assertEquals(
            BotDeliveryStatus.REPLIED,
            loadedConvs.first { it.id == "bconv_cold_1" }.messages.first().deliveryStatus,
        )
    }

    @Test
    fun chatPersistenceV7PreservesDockSchemePluginsAndShowOtherDevices() {
        val snap = ChatPersistence.captureCurrentSnapshot().copy(
            dockItems = listOf(
                DockBarItem(AppStore.CORE_CHAT_ID, "会话", AppIcon.CHAT, DockItemKind.CORE_CHAT, 0xFF18181B.toInt(), "chat"),
                DockBarItem(AppStore.CORE_BOT_ID, "Bot", AppIcon.BOT, DockItemKind.CORE_BOT, 0xFF18181B.toInt(), "bot"),
                DockBarItem(AppStore.CORE_PANEL_ID, "面板", AppIcon.PANEL, DockItemKind.CORE_PANEL, 0xFF18181B.toInt(), "panel"),
                DockBarItem("dock_feat_drawing", "绘画", AppIcon.SPARKLE, DockItemKind.PINNED_FEATURE, 0xFFEC4899.toInt(), "feat_drawing"),
            ),
            miniProgramScheme = MiniProgramScheme.SCHEME_2_PANEL_FIXED,
            pluginEnabledStates = mapOf("plg_git" to false, "plg_mcp" to true),
            showOtherDevices = true,
        )
        val baos = ByteArrayOutputStream()
        ChatPersistence.saveToStream(baos, snap)
        val restored = ChatPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))
        assertNotNull(restored)
        assertEquals(4, restored!!.dockItems.size)
        assertEquals("dock_feat_drawing", restored.dockItems.last().id)
        assertEquals(MiniProgramScheme.SCHEME_2_PANEL_FIXED, restored.miniProgramScheme)
        assertEquals(false, restored.pluginEnabledStates["plg_git"])
        assertEquals(true, restored.pluginEnabledStates["plg_mcp"])
        assertTrue(restored.showOtherDevices)
    }

    @Test
    fun mobileDirectApiClientPreservesCustomModelIdsAndMapsBuiltIns() {
        assertEquals("claude-3-7-sonnet-20250219", MobileDirectApiClient.mapClaudeModel("claude-3-7-sonnet-20250219"))
        assertEquals("claude-opus-4-6", MobileDirectApiClient.mapClaudeModel("Claude 4.6 Opus"))
        assertEquals("gemini-2.0-flash-exp", MobileDirectApiClient.mapGeminiModel("gemini-2.0-flash-exp"))
        assertEquals("gemini-2.5-pro", MobileDirectApiClient.mapGeminiModel("Gemini 2.5 Pro"))
        assertEquals("deepseek-v3-0324", MobileDirectApiClient.mapOpenAIModel("DeepSeek", "deepseek-v3-0324"))
        assertEquals("deepseek-reasoner", MobileDirectApiClient.mapOpenAIModel("DeepSeek", "DeepSeek Reasoner"))
    }

    @Test
    fun worktreeLocationHintUsesMiloDirectoryInsteadOfLegacyNexusAi() {
        assertTrue(WorktreeLocationMode.CENTRAL_CACHE.pathHint.contains(".milo/worktrees"))
        assertFalse(WorktreeLocationMode.CENTRAL_CACHE.pathHint.contains("nexusai"))
    }
}
