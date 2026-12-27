package com.nexusai.app

import android.view.Choreographer
import com.jcraft.jsch.JSchException
import com.nexusai.app.core.ChoreographerSpringAnimator
import com.nexusai.app.core.CounterReplayWindow
import com.nexusai.app.core.DirectionalSessionKeys
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.core.isAllowedExternalHttpUrl
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotGroupTopic
import com.nexusai.app.model.BotQueuedPrompt
import com.nexusai.app.model.BotReplyQuote
import com.nexusai.app.model.ChatSession
import com.nexusai.app.model.ConnectedDevice
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.runtime.MiloSshTunnelManager
import com.nexusai.app.runtime.MiloTailscaleManager
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.runtime.WireDeltaPayload
import com.nexusai.app.runtime.WireSnapshotPayload
import com.nexusai.app.state.AppStore
import com.nexusai.app.state.BotPersistence
import com.nexusai.app.state.ChatPersistence
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AndroidCodeReviewFixesTest {

    private fun makeBot(id: String = "bot_chief", hostId: String = "srv_host_a") = BotContact(
        id = id,
        name = "大总管",
        roleTag = "全局统筹",
        category = "统筹",
        model = "Claude 4.6 Opus",
        avatarColor = 0xFF171717.toInt(),
        avatarGlyph = "总",
        isStarred = true,
        statusText = "空闲",
        hostId = hostId,
        avatarStyle = BotAvatarStyle.KITSUNE_FOX,
    )

    private fun makeSnapshot(
        rev: Long = 1L,
        serverId: String = "srv_host_a",
        hostName: String = "Host A",
        sessions: List<ChatSession> = emptyList(),
        bots: List<BotContact> = emptyList(),
        botConversations: List<BotConversation> = emptyList(),
        connectedHosts: List<ConnectedDevice> = listOf(
            ConnectedDevice(
                id = serverId,
                name = hostName,
                platform = "macOS",
                statusLabel = "在线",
                isCurrent = true,
                osKind = HostOsKind.MACOS,
            ),
        ),
    ) = WireSnapshotPayload(
        rev = rev,
        stateHash = "hash_${serverId}_$rev",
        serverId = serverId,
        hostName = hostName,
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

    private fun makeDelta(
        rev: Long = 2L,
        kind: String = "hostsUpdated",
        connectedHosts: List<ConnectedDevice>? = null,
        botConv: BotConversation? = null,
    ) = WireDeltaPayload(
        rev = rev,
        kind = kind,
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
        connectedHosts = connectedHosts,
        hostEndpoints = emptyMap(),
        quota = null,
    )

    private inline fun withIsolatedAppStore(block: () -> Unit) {
        val origProjects = AppStore.projects.toList()
        val origTiles = AppStore.pinnableTiles.toList()
        val origDockItems = AppStore.dockItems.toList()
        val origTasks = AppStore.scheduledTasks.toList()
        val origPlugins = AppStore.plugins.toList()
        val origArtworks = AppStore.studioArtworks.toList()
        val origSubs = AppStore.providerSubscriptions.toList()
        val origBots = AppStore.bots.toList()
        val origConvs = AppStore.botConversations.toList()
        val origSessions = AppStore.sessions.toList()
        val origActiveSessionId = AppStore.activeSessionId
        val origDevices = AppStore.connectedDevices.toList()
        val origDock = AppStore.activeDockId
        val origConnected = AppStore.isRemoteConnected
        val origObserver = AppStore.remoteRpcObserverForTest
        val origFg = AppStore.isAppInForeground
        try {
            AppStore.clearBotReadWatermarksForTests()
            AppStore.clearHostWorkspaceCacheForTests()
            AppStore.resetConnectionFailureNoticeStateForTests()
            block()
        } finally {
            AppStore.remoteRpcObserverForTest = origObserver
            AppStore.setAppForeground(origFg)
            AppStore.clearBotReadWatermarksForTests()
            AppStore.clearHostWorkspaceCacheForTests()
            AppStore.resetConnectionFailureNoticeStateForTests()
            AppStore.isRemoteConnected = origConnected
            AppStore.projects.clear()
            AppStore.projects.addAll(origProjects)
            AppStore.pinnableTiles.clear()
            AppStore.pinnableTiles.addAll(origTiles)
            AppStore.dockItems.clear()
            AppStore.dockItems.addAll(origDockItems)
            AppStore.scheduledTasks.clear()
            AppStore.scheduledTasks.addAll(origTasks)
            AppStore.plugins.clear()
            AppStore.plugins.addAll(origPlugins)
            AppStore.studioArtworks.clear()
            AppStore.studioArtworks.addAll(origArtworks)
            AppStore.providerSubscriptions.clear()
            AppStore.providerSubscriptions.addAll(origSubs)
            AppStore.bots.clear()
            AppStore.bots.addAll(origBots)
            AppStore.botConversations.clear()
            AppStore.botConversations.addAll(origConvs)
            AppStore.sessions.clear()
            AppStore.sessions.addAll(origSessions)
            if (origSessions.any { it.id == origActiveSessionId }) {
                AppStore.selectSession(origActiveSessionId)
            }
            AppStore.connectedDevices.clear()
            AppStore.connectedDevices.addAll(origDevices)
            AppStore.selectDockItem(origDock)
        }
    }

    @Test
    fun p0_5_resetConnectionFailureNoticeStateClearsHostSwitchProgress() = withIsolatedAppStore {
        AppStore.connectedDevices.clear()
        AppStore.connectedDevices.add(
            ConnectedDevice(
                id = "dev_mac_1",
                name = "MacBook Pro",
                platform = "macOS",
                statusLabel = "在线",
                isCurrent = true,
                osKind = HostOsKind.MACOS,
            ),
        )
        AppStore.connectedDevices.add(
            ConnectedDevice(
                id = "dev_linux_2",
                name = "Ubuntu Workstation",
                platform = "Linux",
                statusLabel = "待机",
                isCurrent = false,
                osKind = HostOsKind.LINUX,
            ),
        )
        assertTrue(AppStore.selectHostDevice("dev_linux_2"))
        assertTrue("Host switch progress should be active right after switching", AppStore.hostSwitchProgress.active)

        AppStore.resetConnectionFailureNoticeStateForTests()
        assertFalse(
            "resetConnectionFailureNoticeStateForTests must clear lingering hostSwitchProgress",
            AppStore.hostSwitchProgress.active,
        )
    }

    @Test
    fun p0_4_botConversationMessageSeqSupports64BitLongAndOnlyIncrementsOffline() = withIsolatedAppStore {
        val largeSeq = 5_000_000_123L
        val bot = makeBot()
        val conv = BotConversation(
            id = "bconv_seq_64",
            botId = bot.id,
            title = "64位序列测试",
            kind = BotConvKind.DIRECT,
            hostId = bot.hostId,
            unreadCount = 0,
            lastTime = "刚刚",
            messageSeq = largeSeq,
            messages = mutableListOf(
                BotChatBubble(id = "b1", isFromUser = true, text = "第一条", timestamp = "刚刚"),
                BotChatBubble(id = "b2", isFromUser = false, text = "第二条", timestamp = "刚刚"),
            ),
        )

        // 1. Wire codec 64-bit round-trip (> Int.MAX_VALUE)
        val wireJson = MiloWireCodec.encodeBotConversation(conv)
        assertEquals(largeSeq, wireJson.getLong("messageSeq"))
        val wireDecoded = MiloWireCodec.decodeBotConversation(wireJson)
        assertEquals(largeSeq, wireDecoded.messageSeq)

        // 2. BotPersistence v13 binary round-trip (> Int.MAX_VALUE)
        val baos = ByteArrayOutputStream()
        BotPersistence.saveToStream(baos, listOf(bot), listOf(conv))
        val (_, loadedConvs) = BotPersistence.loadFromStream(ByteArrayInputStream(baos.toByteArray()))!!
        assertEquals(largeSeq, loadedConvs.single().messageSeq)

        // 3. Offline mutations increment messageSeq locally
        MiloRemoteClient.disconnect()
        assertFalse(MiloRemoteClient.isConnected)
        val groupConv = BotConversation(
            id = "bconv_grp_seq",
            botId = bot.id,
            title = "群聊",
            kind = BotConvKind.GROUP,
            hostId = bot.hostId,
            unreadCount = 0,
            lastTime = "刚刚",
            messages = mutableListOf(),
            memberBotIds = listOf(bot.id),
            messageSeq = 10L,
            topics = mutableListOf(
                BotGroupTopic(
                    id = "tp_1",
                    title = "默认",
                    messages = mutableListOf(
                        BotChatBubble(id = "gb1", isFromUser = true, text = "群消息", timestamp = "刚刚"),
                    ),
                ),
            ),
            activeTopicId = "tp_1",
        )
        val targetConv = BotConversation(
            id = "bconv_target_seq",
            botId = bot.id,
            title = "转发目标",
            kind = BotConvKind.DIRECT,
            hostId = bot.hostId,
            unreadCount = 0,
            lastTime = "刚刚",
            messageSeq = 20L,
            messages = mutableListOf(),
        )
        AppStore.bots.clear()
        AppStore.bots.add(bot)
        AppStore.botConversations.clear()
        AppStore.botConversations.addAll(listOf(conv.copy(messages = conv.messages.toMutableList()), groupConv, targetConv))

        assertEquals(1, AppStore.forwardBotBubbles("bconv_seq_64", listOf("b1"), listOf("bconv_target_seq"), merged = false))
        assertEquals(21L, AppStore.botConversations.first { it.id == "bconv_target_seq" }.messageSeq)

        assertEquals(1, AppStore.deleteBotBubbles("bconv_seq_64", listOf("b1")))
        assertEquals(largeSeq + 1L, AppStore.botConversations.first { it.id == "bconv_seq_64" }.messageSeq)

        assertTrue(AppStore.clearBotConversationMessages("bconv_seq_64"))
        assertEquals(largeSeq + 2L, AppStore.botConversations.first { it.id == "bconv_seq_64" }.messageSeq)

        assertTrue(AppStore.clearBotChatHistory(bot.id))
        assertEquals(largeSeq + 3L, AppStore.botConversations.first { it.id == "bconv_seq_64" }.messageSeq)

        assertTrue(AppStore.clearGroupChatHistory("bconv_grp_seq"))
        assertEquals(11L, AppStore.botConversations.first { it.id == "bconv_grp_seq" }.messageSeq)

        // 4. When connected to milod over NK-v2 E2EE WS, mutations MUST preserve messageSeq so milod accepts history changes!
        val receivedUpsertSeqs = CopyOnWriteArrayList<Pair<String, Long>>()
        val upsertLatch = CountDownLatch(6)
        val stopServer = AtomicBoolean(false)
        val serverSocket = ServerSocket(0)
        val port = serverSocket.localPort
        val serverThread = Thread {
            try {
                val sock = serverSocket.accept()
                handleMockNkV2WsConnection(
                    sock = sock,
                    stopFlag = stopServer,
                    onDecryptedRpc = { method, params ->
                        if (method == "botConv.upsert" && params != null) {
                            receivedUpsertSeqs.add(params.optString("id") to params.optLong("messageSeq", -1L))
                            upsertLatch.countDown()
                        }
                    },
                )
            } catch (_: Throwable) {
            }
        }.apply { isDaemon = true; start() }

        try {
            MiloRemoteClient.withTestSecretStoreForTests {
                MiloRemoteClient.runOnInlineMainForTests {
                    assertTrue(MiloRemoteClient.connectDirect("ws://127.0.0.1:$port/ws"))
                    val waitDeadline = System.currentTimeMillis() + 4_000L
                    while (!MiloRemoteClient.isConnected && System.currentTimeMillis() < waitDeadline) {
                        Thread.sleep(20L)
                    }
                    assertTrue("MiloRemoteClient must report connected after NK-v2 + hello", MiloRemoteClient.isConnected)

                    val liveDirect = BotConversation(
                        id = "bconv_live_direct",
                        botId = bot.id,
                        title = "在线单聊",
                        kind = BotConvKind.DIRECT,
                        hostId = bot.hostId,
                        unreadCount = 0,
                        lastTime = "刚刚",
                        messageSeq = 42L,
                        messages = mutableListOf(
                            BotChatBubble(id = "m1", isFromUser = true, text = "保留测试1", timestamp = "刚刚"),
                            BotChatBubble(id = "m2", isFromUser = false, text = "保留测试2", timestamp = "刚刚"),
                        ),
                    )
                    val liveTarget = BotConversation(
                        id = "bconv_live_target",
                        botId = bot.id,
                        title = "在线目标",
                        kind = BotConvKind.DIRECT,
                        hostId = bot.hostId,
                        unreadCount = 0,
                        lastTime = "刚刚",
                        messageSeq = 77L,
                        messages = mutableListOf(),
                    )
                    val liveGroup = BotConversation(
                        id = "bconv_live_group",
                        botId = bot.id,
                        title = "在线群聊",
                        kind = BotConvKind.GROUP,
                        hostId = bot.hostId,
                        unreadCount = 0,
                        lastTime = "刚刚",
                        messages = mutableListOf(),
                        memberBotIds = listOf(bot.id),
                        messageSeq = 99L,
                        topics = mutableListOf(
                            BotGroupTopic(
                                id = "tp_g",
                                title = "主频道",
                                messages = mutableListOf(
                                    BotChatBubble(id = "gm1", isFromUser = true, text = "群聊消息", timestamp = "刚刚"),
                                ),
                            ),
                        ),
                        activeTopicId = "tp_g",
                    )
                    AppStore.bots.clear()
                    AppStore.bots.add(bot)
                    AppStore.botConversations.clear()
                    AppStore.botConversations.addAll(listOf(liveDirect, liveTarget, liveGroup))

                    assertEquals(1, AppStore.forwardBotBubbles("bconv_live_direct", listOf("m1"), listOf("bconv_live_target"), merged = false))
                    assertEquals("Connected forwardBotBubbles must NOT bump messageSeq locally", 77L, liveTarget.messageSeq)

                    assertEquals(1, AppStore.deleteBotBubbles("bconv_live_direct", listOf("m1")))
                    assertEquals("Connected deleteBotBubbles must NOT bump messageSeq locally", 42L, liveDirect.messageSeq)

                    assertTrue(AppStore.clearBotConversationMessages("bconv_live_direct"))
                    assertEquals("Connected clearBotConversationMessages must NOT bump messageSeq locally", 42L, liveDirect.messageSeq)

                    assertTrue(AppStore.clearBotChatHistory(bot.id))
                    assertEquals("Connected clearBotChatHistory must NOT bump messageSeq locally", 42L, liveDirect.messageSeq)
                    assertEquals("Connected clearBotChatHistory must NOT bump target messageSeq locally", 77L, liveTarget.messageSeq)

                    assertTrue(AppStore.clearGroupChatHistory("bconv_live_group"))
                    assertEquals("Connected clearGroupChatHistory must NOT bump messageSeq locally", 99L, liveGroup.messageSeq)

                    assertTrue("Expected all 6 botConv.upsert RPCs over NK-v2 WS", upsertLatch.await(3, TimeUnit.SECONDS))
                    for ((cid, seq) in receivedUpsertSeqs) {
                        when (cid) {
                            "bconv_live_direct" -> assertEquals(42L, seq)
                            "bconv_live_target" -> assertEquals(77L, seq)
                            "bconv_live_group" -> assertEquals(99L, seq)
                        }
                    }
                }
            }
        } finally {
            stopServer.set(true)
            MiloRemoteClient.disconnect()
            MiloRemoteClient.clearInMemorySessionForTests()
            runCatching { serverSocket.close() }
            serverThread.join(1_000L)
        }
    }

    @Test
    fun p1_2c_directHttpTransportAndPairingFailClosedOnCleartextLanAndRelay() {
        assertTrue(MiloRemoteClient.canUseDirectHttpTransport("ws://127.0.0.1:8787/ws"))
        assertTrue(MiloRemoteClient.canUseDirectHttpTransport("ws://localhost:8787/ws"))
        assertTrue(MiloRemoteClient.canUseDirectHttpTransport("wss://host.tailnet.ts.net/ws"))

        assertFalse(MiloRemoteClient.canUseDirectHttpTransport("ws://192.168.1.50:8787/ws"))
        assertFalse(MiloRemoteClient.canUseDirectHttpTransport("ws://100.90.10.2:8787/ws"))
        assertFalse(MiloRemoteClient.canUseDirectHttpTransport("wss://relay.milo.dev/v1/relay/client?serverId=srv_1"))
        assertFalse(MiloRemoteClient.canUseDirectHttpTransport("ws://127.0.0.1:8787/v1/relay/client?serverId=srv_1"))

        // Non-loopback ws:// MUST fail closed immediately on pollPairApprovalBlocking and pairViaSshAutoAuth
        val startMs = System.currentTimeMillis()
        val pollRes = MiloRemoteClient.pollPairApprovalBlocking(
            httpBase = "http://192.0.2.123:8787",
            deviceId = "dev_test_1",
            approvalCode = "appr_cleartext_lan",
            normalizedWs = "ws://192.0.2.123:8787/ws",
            timeoutMs = 5_000L,
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        assertFalse("Cleartext LAN ws:// must fail closed without polling HTTP /v1/pair/status", pollRes.ok)
        assertTrue("Fail-closed check must return immediately (took ${elapsedMs}ms)", elapsedMs < 1_000L)

        val sshAutoRes = MiloRemoteClient.pairViaSshAutoAuth(
            localWsUrl = "ws://192.168.1.50:8787/ws",
            remoteLocalAuthToken = "a".repeat(64),
        )
        assertFalse("pairViaSshAutoAuth must reject non-loopback ws:// URLs", sshAutoRes.ok)
    }

    @Test
    fun p1_3a_secretReadOutcomeDistinguishesMissingFromDecryptionFailedWithoutClobberingDisk() {
        val samplePriv = ByteArray(32) { (it + 7).toByte() }
        val expectedDerivedPub = NativePhysicsEngine.x25519PublicKey(samplePriv)!!
        val samplePrivB64 = Base64.getEncoder().encodeToString(samplePriv)
        val expectedPubB64 = Base64.getEncoder().encodeToString(expectedDerivedPub)
        val forgedPubB64 = Base64.getEncoder().encodeToString(ByteArray(32) { 0x42 })

        // 1. Forged plaintext KEY_CLIENT_PUB_B64 is ignored & repaired from priv32
        MiloRemoteClient.withTestSecretStoreForTests { store ->
            assertEquals(MiloRemoteClient.SecretReadOutcome.Missing, MiloRemoteClient.readEncryptedSecretOutcome("nonexistent"))
            assertTrue(MiloRemoteClient.writeEncryptedSecret("client_x25519_priv_b64", samplePrivB64))
            store["client_x25519_pub_b64"] = forgedPubB64

            val actualPubB64 = MiloRemoteClient.getOrCreateClientIdentityPublicKeyB64ForTests()
            assertEquals("Public key must be derived from private key, never trusted from plaintext pref", expectedPubB64, actualPubB64)
            assertEquals("Tampered plaintext client_x25519_pub_b64 must be repaired", expectedPubB64, store["client_x25519_pub_b64"])
        }

        // 2. When Keystore encryption fails on initial creation, KEY_CLIENT_PUB_B64 must NOT be persisted alone
        MiloRemoteClient.withTestSecretStoreForTests(forceEncryptFail = true) { store ->
            val pub = MiloRemoteClient.getOrCreateClientIdentityPublicKeyB64ForTests()
            assertNotNull(pub)
            assertFalse("Private key could not be persisted", store.containsKey("client_x25519_priv_b64"))
            assertFalse("KEY_CLIENT_PUB_B64 must NOT be persisted when KEY_CLIENT_PRIV_B64 encryption failed", store.containsKey("client_x25519_pub_b64"))
        }

        // 3. DecryptionFailed across Identity Keypair, SSH Host Keys, Saved Paired Hosts, and Tailscale Config
        val existingCipherPriv = "enc:v1:不可解密但绝不能被覆盖的私钥密文"
        val existingCipherSsh = "enc:v1:不可解密但绝不能被覆盖的SSH主机指纹库"
        val existingCipherPaired = "enc:v1:不可解密但绝不能被覆盖的已配对电脑列表"
        val existingCipherTailscale = "enc:v1:不可解密但绝不能被覆盖的Tailscale配置"
        MiloRemoteClient.withTestSecretStoreForTests(
            initial = mapOf(
                "client_x25519_priv_b64" to existingCipherPriv,
                "client_x25519_pub_b64" to expectedPubB64,
                "ssh_host_keys_v1" to existingCipherSsh,
                "milo_paired_hosts::hosts_json" to existingCipherPaired,
                "builtin_tailscale_config_v1" to existingCipherTailscale,
            ),
            forceDecryptFail = true,
        ) { store ->
            assertEquals(
                MiloRemoteClient.SecretReadOutcome.DecryptionFailed,
                MiloRemoteClient.readEncryptedSecretOutcome("ssh_host_keys_v1"),
            )

            // 3a. Identity keypair uses ephemeral fallback without overwriting disk
            val ephemPub = MiloRemoteClient.getOrCreateClientIdentityPublicKeyB64ForTests()
            assertNotNull(ephemPub)
            assertEquals("Existing encrypted private key must NOT be overwritten", existingCipherPriv, store["client_x25519_priv_b64"])
            assertEquals("Existing client_x25519_pub_b64 must NOT be overwritten", expectedPubB64, store["client_x25519_pub_b64"])

            // 3b. SSH TOFU store MUST fail closed (throw JSchException) when DecryptionFailed and memHostKeys empty
            MiloSshTunnelManager.resetInMemoryHostKeysForTests()
            try {
                MiloSshTunnelManager.verifyOrPinHostKey("10.0.0.8:22", "ssh-ed25519", byteArrayOf(1, 2, 3, 4))
                fail("verifyOrPinHostKey MUST throw JSchException on DecryptionFailed instead of TOFU-pinning!")
            } catch (_: JSchException) {
                // Expected fail-closed behavior!
            }
            assertEquals("SSH host key DB on disk must remain untouched", existingCipherSsh, store["ssh_host_keys_v1"])

            // 3c. Saved paired hosts MUST NOT overwrite disk when DecryptionFailed
            assertTrue(MiloRemoteClient.getSavedPairedHosts().isEmpty())
            MiloRemoteClient.savePairedHost(
                MiloRemoteClient.PairedHostRecord(
                    id = "srv_new",
                    name = "New Host",
                    wsUrl = "ws://127.0.0.1:8787/ws",
                    deviceToken = "tok_123",
                    serverId = "srv_new",
                    hostPubKey = expectedPubB64,
                    osKind = HostOsKind.MACOS,
                ),
            )
            assertEquals(
                "Persisted hosts_json must NOT be clobbered after DecryptionFailed",
                existingCipherPaired,
                store["milo_paired_hosts::hosts_json"],
            )

            // 3d. Tailscale config MUST NOT overwrite disk on loadSavedConfig() + stopAsync() after DecryptionFailed
            MiloTailscaleManager.resetCachedConfigForTests()
            val cfg = MiloTailscaleManager.loadSavedConfig()
            assertFalse(cfg.enabled)
            MiloTailscaleManager.stopAsync()
            assertEquals(
                "Persisted builtin_tailscale_config_v1 must NOT be clobbered by stopAsync() after DecryptionFailed",
                existingCipherTailscale,
                store["builtin_tailscale_config_v1"],
            )
            MiloTailscaleManager.resetCachedConfigForTests()
        }

        // 4. SSH remote local_auth_token shell wrapper + fast-close stream drain
        assertEquals(
            "/bin/sh -c 'cat \"\$HOME/.milo/local_auth_token\" 2>/dev/null'",
            MiloSshTunnelManager.REMOTE_LOCAL_TOKEN_EXEC_CMD,
        )
        val fast64Hex = "0123456789abcdef".repeat(4) + "\n"
        val drained = MiloSshTunnelManager.drainExecTokenStream(
            inp = ByteArrayInputStream(fast64Hex.toByteArray(StandardCharsets.UTF_8)),
            isChannelClosed = { true }, // Simulates SSH_MSG_CHANNEL_CLOSE arriving with the 64-byte payload
            timeoutMs = 250L,
        )
        assertEquals("0123456789abcdef".repeat(4), drained)
    }

    @Test
    fun p1_6c_streamingFlushChatPersistenceV15DeltaHostsAndMultiHostWatermarkScoping() = withIsolatedAppStore {
        // 1. 900ms streaming persistence flush on setAppForeground(false)
        val tempDir = kotlin.io.path.createTempDirectory("milo_stream_flush_test").toFile()
        try {
            ChatPersistence.withTempTargetFileForTests(File(tempDir, "chat.bin")) {
                BotPersistence.withTempTargetFileForTests(File(tempDir, "bot.bin")) {
                    AppStore.setAppForeground(true)
                    AppStore.markStreamingPersistenceDirtyForTests(chatDirty = true, botDirty = true)
                    assertEquals(true to true, AppStore.isStreamingPersistenceDirtyForTests())
                    assertFalse(ChatPersistence.isDirtyForTests())
                    assertFalse(BotPersistence.isDirtyForTests())

                    AppStore.setAppForeground(false)

                    assertEquals(false to false, AppStore.isStreamingPersistenceDirtyForTests())
                    assertTrue("setAppForeground(false) must flush pending streamingChatDirty into ChatPersistence", ChatPersistence.isDirtyForTests())
                    assertTrue("setAppForeground(false) must flush pending streamingBotDirty into BotPersistence", BotPersistence.isDirtyForTests())
                    AppStore.setAppForeground(true)
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }

        // 2. ChatPersistence v15 round-trip preserves sideChatId and replyQuote on ChatSession.queuedPrompts
        val quote = BotReplyQuote(
            bubbleId = "msg_origin_9",
            senderName = "Claude 4.6 Opus",
            excerpt = "建议先完成协议层鉴权校验",
        )
        val sessionWithQueued = ChatSession(
            id = "sess_persist_v15",
            title = "排队引用持久化",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = "刚刚",
            messages = mutableListOf(),
            queuedPrompts = listOf(
                BotQueuedPrompt(
                    id = "qp_v15_1",
                    text = "按这个方案继续",
                    createdAt = "10:30",
                    isLockedDispatched = false,
                    bubbleId = "msg_queued_1",
                    topicId = "tp_arch",
                    sideChatId = "sc_deep_dive",
                    replyQuote = quote,
                ),
            ),
        )
        val snapToSave = ChatPersistence.captureCurrentSnapshot().copy(sessions = listOf(sessionWithQueued))
        val chatBaos = ByteArrayOutputStream()
        ChatPersistence.saveToStream(chatBaos, snapToSave)
        val restoredSnap = ChatPersistence.loadFromStream(ByteArrayInputStream(chatBaos.toByteArray()))!!
        val restoredQp = restoredSnap.sessions.single().queuedPrompts.single()
        assertEquals("tp_arch", restoredQp.topicId)
        assertEquals("sc_deep_dive", restoredQp.sideChatId)
        assertNotNull(restoredQp.replyQuote)
        assertEquals("msg_origin_9", restoredQp.replyQuote?.bubbleId)
        assertEquals("Claude 4.6 Opus", restoredQp.replyQuote?.senderName)
        assertEquals("建议先完成协议层鉴权校验", restoredQp.replyQuote?.excerpt)

        // 3. applyRemoteDelta(delta.connectedHosts) merges with saved paired hosts instead of wiping them
        MiloRemoteClient.withTestSecretStoreForTests {
            MiloRemoteClient.savePairedHost(
                MiloRemoteClient.PairedHostRecord(
                    id = "srv_host_a",
                    name = "Mac Studio A",
                    wsUrl = "ws://127.0.0.1:8787/ws",
                    deviceToken = "tok_a",
                    serverId = "srv_host_a",
                    hostPubKey = "pub_a",
                    osKind = HostOsKind.MACOS,
                ),
            )
            MiloRemoteClient.savePairedHost(
                MiloRemoteClient.PairedHostRecord(
                    id = "srv_host_b",
                    name = "Linux Rig B",
                    wsUrl = "ws://127.0.0.1:8788/ws",
                    deviceToken = "tok_b",
                    serverId = "srv_host_b",
                    hostPubKey = "pub_b",
                    osKind = HostOsKind.LINUX,
                ),
            )
            assertEquals(2, MiloRemoteClient.getSavedPairedHosts().size)

            val hostADevice = ConnectedDevice(
                id = "srv_host_a",
                name = "Mac Studio A",
                platform = "macOS",
                statusLabel = "在线",
                isCurrent = true,
                osKind = HostOsKind.MACOS,
            )
            AppStore.applyRemoteSnapshot(makeSnapshot(rev = 1L, serverId = "srv_host_a", hostName = "Mac Studio A", connectedHosts = listOf(hostADevice)))
            assertEquals(2, AppStore.connectedDevices.size)

            // Delta arrives carrying ONLY Host A in connectedHosts -> Host B MUST still be preserved!
            AppStore.applyRemoteDelta(makeDelta(rev = 2L, connectedHosts = listOf(hostADevice)))
            val hostIdsAfterDelta = AppStore.connectedDevices.map { it.id }.toSet()
            assertTrue("Host A must be present after delta", "srv_host_a" in hostIdsAfterDelta)
            assertTrue("Saved Host B must NOT be wiped by delta.connectedHosts", "srv_host_b" in hostIdsAfterDelta)

            // 4. Multi-host botReadWatermarks & pendingBotMarkReads scoping ("serverId::conversationId")
            val rpcs = mutableListOf<Pair<String, JSONObject>>()
            AppStore.clearBotReadWatermarksForTests()
            val botA = makeBot(id = "bot_chief", hostId = "srv_host_a")
            val sharedConvId = "bconv_chief_main"
            val sharedBubble = BotChatBubble(
                id = "b_shared_1",
                isFromUser = false,
                text = "汇报完毕",
                timestamp = "12:00",
                deliveryStatus = BotDeliveryStatus.REPLIED,
                createdAtMs = 5_000L,
            )
            val convHostA = BotConversation(
                id = sharedConvId,
                botId = botA.id,
                title = "大总管",
                kind = BotConvKind.DIRECT,
                hostId = "srv_host_a",
                unreadCount = 1,
                lastTime = "12:00",
                readSeq = 3L,
                messages = mutableListOf(sharedBubble),
            )
            AppStore.applyRemoteSnapshot(
                makeSnapshot(
                    rev = 3L,
                    serverId = "srv_host_a",
                    bots = listOf(botA),
                    botConversations = listOf(convHostA),
                ),
            )
            // Simulate reading on Host A while momentarily offline (so both watermark and pendingBotMarkReads are recorded for Host A)
            MiloRemoteClient.disconnect()
            AppStore.remoteRpcObserverForTest = null
            AppStore.openBotConversation(sharedConvId)
            assertTrue("srv_host_a::$sharedConvId" in AppStore.botReadWatermarkKeysForTests())
            assertTrue("srv_host_a::$sharedConvId" in AppStore.pendingBotMarkReadKeysForTests())
            AppStore.selectDockItem(AppStore.CORE_CHAT_ID)

            // Now attach RPC observer and apply snapshot from Host B carrying the SAME conversationId & bubbleId with unreadCount = 1
            AppStore.remoteRpcObserverForTest = { method, params -> rpcs.add(method to params) }
            val botB = makeBot(id = "bot_chief", hostId = "srv_host_b")
            val convHostB = convHostA.copy(
                hostId = "srv_host_b",
                unreadCount = 1,
                readSeq = 1L,
                messages = mutableListOf(sharedBubble.copy()),
            )
            AppStore.applyRemoteSnapshot(
                makeSnapshot(
                    rev = 1L,
                    serverId = "srv_host_b",
                    hostName = "Linux Rig B",
                    bots = listOf(botB),
                    botConversations = listOf(convHostB),
                ),
            )
            assertEquals(
                "Host A's read watermark must NOT suppress unread badge on Host B's bconv_chief_main",
                1,
                AppStore.botConversations.first { it.id == sharedConvId }.unreadCount,
            )
            assertFalse(
                "Host A's queued botConv.markRead must NOT fire against Host B",
                rpcs.any { it.first == "botConv.markRead" },
            )
            assertTrue(
                "Host A's queued botConv.markRead must stay queued for Host A",
                "srv_host_a::$sharedConvId" in AppStore.pendingBotMarkReadKeysForTests(),
            )

            // Switching back to Host A flushes Host A's queued botConv.markRead and suppresses stale unread on Host A!
            rpcs.clear()
            AppStore.applyRemoteSnapshot(
                makeSnapshot(
                    rev = 4L,
                    serverId = "srv_host_a",
                    bots = listOf(botA),
                    botConversations = listOf(convHostA.copy(unreadCount = 1, messages = mutableListOf(sharedBubble.copy()))),
                ),
            )
            assertEquals(0, AppStore.botConversations.first { it.id == sharedConvId }.unreadCount)
            assertTrue(
                "Reconnecting to Host A must flush Host A's queued botConv.markRead",
                rpcs.any { it.first == "botConv.markRead" && it.second.optString("conversationId") == sharedConvId },
            )
            assertFalse("srv_host_a::$sharedConvId" in AppStore.pendingBotMarkReadKeysForTests())
        }

        // 5. Legacy unscoped watermark fallback when serverId is blank/local
        AppStore.clearHostWorkspaceCacheForTests()
        AppStore.clearBotReadWatermarksForTests()
        AppStore.putLegacyUnscopedBotReadWatermarkForTests(
            conversationId = "bconv_legacy_local",
            lastReadBubbleId = "b_leg_1",
            seenReadSeq = 2L,
            pendingMarkRead = true,
        )
        val localBot = makeBot(id = "bot_local", hostId = "")
        val legacyConv = BotConversation(
            id = "bconv_legacy_local",
            botId = localBot.id,
            title = "本地助手",
            kind = BotConvKind.DIRECT,
            hostId = "",
            unreadCount = 1,
            lastTime = "刚刚",
            readSeq = 2L,
            messages = mutableListOf(
                BotChatBubble(id = "b_leg_1", isFromUser = false, text = "已读旧消息", timestamp = "刚刚", createdAtMs = 1_000L),
            ),
        )
        AppStore.applyRemoteSnapshot(
            makeSnapshot(
                rev = 1L,
                serverId = "",
                bots = listOf(localBot),
                botConversations = listOf(legacyConv),
                connectedHosts = emptyList(),
            ),
        )
        assertEquals(0, AppStore.botConversations.first { it.id == "bconv_legacy_local" }.unreadCount)
    }

    @Test
    fun p2_choreographerSpringAnimatorSafetyNonFiniteFallbackAndExternalUriSchemes() {
        // 1. Non-finite inputs in stepSpringPacked fallback
        val packedNan = NativePhysicsEngine.stepSpringPacked(
            currentPos = Float.NaN,
            targetPos = Float.POSITIVE_INFINITY,
            currentVel = Float.NEGATIVE_INFINITY,
            stiffness = Float.NaN,
            dampingRatio = Float.NaN,
            dtSec = Float.NaN,
        )
        val outPos = Float.fromBits((packedNan ushr 32).toInt())
        val outVel = Float.fromBits((packedNan and 0xFFFFFFFFL).toInt())
        assertTrue("stepSpringPacked position must be finite even on NaN/Inf inputs", outPos.isFinite())
        assertTrue("stepSpringPacked velocity must be finite even on NaN/Inf inputs", outVel.isFinite())

        // 2. ChoreographerSpringAnimator ignores non-finite snapTo / animateTo, clears running before callbacks,
        //    and never double-schedules when animateTo() or stop() is called inside onUpdate!
        val scheduledCallbacks = mutableListOf<Choreographer.FrameCallback>()
        var runningDuringSettleUpdate: Boolean? = null
        var runningDuringSettleCallback: Boolean? = null
        var retriggerOnce = false
        lateinit var spring: ChoreographerSpringAnimator
        spring = ChoreographerSpringAnimator(
            stiffness = 400f,
            dampingRatio = 1f,
            onUpdate = { pos ->
                assertTrue("Spring position must always be finite", pos.isFinite())
                if (retriggerOnce && pos > 0f && pos < 100f) {
                    retriggerOnce = false
                    // Re-entering animateTo inside onUpdate must NOT double-post to Choreographer
                    spring.animateTo(pos, 100f)
                }
                if (pos == 100f) {
                    runningDuringSettleUpdate = spring.isRunning
                }
            },
            onSettle = {
                runningDuringSettleCallback = spring.isRunning
            },
        ).also { anim ->
            anim.frameSchedulerOverrideForTest = { cb -> scheduledCallbacks.add(cb) }
            anim.frameCancellerOverrideForTest = { cb -> scheduledCallbacks.remove(cb) }
        }

        spring.snapTo(25f)
        assertEquals(25f, spring.currentPosition, 0.0001f)
        spring.snapTo(Float.NaN)
        assertEquals("snapTo(NaN) must be ignored", 25f, spring.currentPosition, 0.0001f)
        spring.animateTo(25f, Float.POSITIVE_INFINITY)
        assertFalse("animateTo(Inf) must not start animator", spring.isRunning)

        retriggerOnce = true
        spring.animateTo(0f, 100f)
        assertEquals("Exactly 1 frame callback must be scheduled initially", 1, scheduledCallbacks.size)
        var tNanos = 1_000_000_000L
        var guardSteps = 0
        while (scheduledCallbacks.isNotEmpty() && guardSteps < 240) {
            assertEquals("Must NEVER double-post FrameCallback to Choreographer", 1, scheduledCallbacks.size)
            val cb = scheduledCallbacks.removeAt(0)
            cb.doFrame(tNanos)
            tNanos += 16_000_000L
            guardSteps++
        }
        assertFalse("Spring must settle within bounded steps", spring.isRunning)
        assertEquals(100f, spring.currentPosition, 0.001f)
        assertEquals("running must be false BEFORE final onUpdate", false, runningDuringSettleUpdate)
        assertEquals("running must be false BEFORE onSettle", false, runningDuringSettleCallback)

        // Calling stop() inside onUpdate must prevent reposting next frame
        val stopCallbacks = mutableListOf<Choreographer.FrameCallback>()
        lateinit var stopSpring: ChoreographerSpringAnimator
        stopSpring = ChoreographerSpringAnimator(
            stiffness = 300f,
            dampingRatio = 1f,
            onUpdate = { pos ->
                if (pos > 0f) stopSpring.stop()
            },
        ).also { anim ->
            anim.frameSchedulerOverrideForTest = { cb -> stopCallbacks.add(cb) }
            anim.frameCancellerOverrideForTest = { cb -> stopCallbacks.remove(cb) }
        }
        stopSpring.animateTo(0f, 100f)
        assertEquals(1, stopCallbacks.size)
        stopCallbacks.removeAt(0).doFrame(1_000_000_000L)
        assertFalse(stopSpring.isRunning)
        assertTrue("stop() inside onUpdate must NOT schedule another frame", stopCallbacks.isEmpty())

        // 3. External authUrl scheme validation allows only http/https
        assertTrue(isAllowedExternalHttpUrl("https://login.tailscale.com/a/123456789"))
        assertTrue(isAllowedExternalHttpUrl("HTTPS://console.anthropic.com/oauth"))
        assertTrue(isAllowedExternalHttpUrl("http://127.0.0.1:8787/oauth/callback"))

        assertFalse(isAllowedExternalHttpUrl(null))
        assertFalse(isAllowedExternalHttpUrl(""))
        assertFalse(isAllowedExternalHttpUrl("   "))
        assertFalse(isAllowedExternalHttpUrl("https://"))
        assertFalse(isAllowedExternalHttpUrl("javascript:alert(document.cookie)"))
        assertFalse(isAllowedExternalHttpUrl("intent://host/#Intent;scheme=milo;end"))
        assertFalse(isAllowedExternalHttpUrl("file:///data/data/com.nexusai.app/shared_prefs/milo_remote_prefs.xml"))
        assertFalse(isAllowedExternalHttpUrl("content://com.android.providers.downloads/all_downloads"))
    }

    private fun writeWsTextFrame(out: DataOutputStream, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        out.writeByte(0x81) // FIN + text frame
        when {
            bytes.size < 126 -> out.writeByte(bytes.size)
            bytes.size <= 65535 -> {
                out.writeByte(126)
                out.writeShort(bytes.size)
            }
            else -> {
                out.writeByte(127)
                out.writeLong(bytes.size.toLong())
            }
        }
        out.write(bytes)
        out.flush()
    }

    private fun handleMockNkV2WsConnection(
        sock: Socket,
        stopFlag: AtomicBoolean,
        onDecryptedRpc: (method: String, params: JSONObject?) -> Unit,
    ) {
        sock.use { s ->
            s.soTimeout = 3_000
            val inp = s.getInputStream()
            val out = DataOutputStream(s.getOutputStream())
            val reqBuf = ByteArrayOutputStream()
            val window = IntArray(4)
            var idx = 0
            while (true) {
                val b = inp.read()
                if (b < 0) return
                reqBuf.write(b)
                window[idx % 4] = b
                idx++
                if (idx >= 4 &&
                    window[(idx - 4) % 4] == '\r'.code &&
                    window[(idx - 3) % 4] == '\n'.code &&
                    window[(idx - 2) % 4] == '\r'.code &&
                    window[(idx - 1) % 4] == '\n'.code
                ) {
                    break
                }
            }
            val headers = reqBuf.toString(StandardCharsets.UTF_8.name())
            val wsKey = headers.lineSequence()
                .firstOrNull { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?: return
            val accept = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-1")
                    .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII)),
            )
            val resp = "HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n"
            out.write(resp.toByteArray(StandardCharsets.US_ASCII))
            out.flush()

            val hostPriv = ByteArray(32) { (it + 33).toByte() }
            val hostPub = NativePhysicsEngine.x25519PublicKey(hostPriv) ?: return
            val hostPubB64 = Base64.getEncoder().encodeToString(hostPub)
            val serverId = "srv_mock_nkv2"
            val serverNonce = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 91).toByte() })
            var sessionKeys: DirectionalSessionKeys? = null
            val recvWin = CounterReplayWindow()
            var serverSendSeq = 1L

            fun sendEncryptedEnvelope(env: JSONObject) {
                val keys = sessionKeys ?: return
                val pkt = NativePhysicsEngine.sessionSealCounter(
                    keys.s2cKey,
                    NativePhysicsEngine.DIR_SERVER_TO_CLIENT,
                    serverSendSeq++,
                    env.toString().toByteArray(StandardCharsets.UTF_8),
                ) ?: return
                val wrapped = "{\"e2ee2\":\"${Base64.getEncoder().encodeToString(pkt)}\"}"
                writeWsTextFrame(out, wrapped)
            }

            s.soTimeout = 200
            while (!stopFlag.get() && !s.isClosed) {
                val b0 = try {
                    inp.read()
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                }
                if (b0 < 0) break
                val opcode = b0 and 0x0F
                val b1 = inp.read()
                if (b1 < 0) break
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) {
                    val hi = inp.read()
                    val lo = inp.read()
                    len = ((hi and 0xFF) shl 8 or (lo and 0xFF)).toLong()
                } else if (len == 127L) {
                    len = 0L
                    repeat(8) {
                        len = (len shl 8) or (inp.read().toLong() and 0xFFL)
                    }
                }
                val mask = ByteArray(4)
                if (masked) {
                    var readM = 0
                    while (readM < 4) {
                        val r = inp.read(mask, readM, 4 - readM)
                        if (r < 0) return
                        readM += r
                    }
                }
                val payload = ByteArray(len.toInt())
                var readP = 0
                while (readP < payload.size) {
                    val r = inp.read(payload, readP, payload.size - readP)
                    if (r < 0) return
                    readP += r
                }
                if (masked) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                    }
                }
                if (opcode == 0x8) break
                if (opcode != 0x1 && opcode != 0x2) continue

                if (sessionKeys == null) {
                    val obj = JSONObject(String(payload, StandardCharsets.UTF_8))
                    if (obj.optString("method") == "e2ee.upgrade") {
                        val reqId = obj.optString("id")
                        val params = obj.getJSONObject("params")
                        val cliPub = Base64.getDecoder().decode(params.getString("clientPubKey"))
                        val cliNonce = params.getString("clientNonce")
                        val shared = NativePhysicsEngine.x25519SharedSecret(hostPriv, cliPub) ?: return
                        val derived = NativePhysicsEngine.deriveDirectionalSession(
                            shared,
                            cliPub,
                            hostPub,
                            "$serverId|$cliNonce|$serverNonce",
                        ) ?: return
                        // Keep binaryFrames/binaryEnvelopes = false so client sends & receives JSON {"e2ee2":"..."} text frames!
                        val upgReply = JSONObject().apply {
                            put("id", reqId)
                            put("ok", true)
                            put(
                                "result",
                                JSONObject().apply {
                                    put("hostPubKey", hostPubB64)
                                    put("serverId", serverId)
                                    put("protocol", "nk-v2")
                                    put("serverNonce", serverNonce)
                                    put("binaryFrames", false)
                                    put("binaryEnvelopes", false)
                                },
                            )
                        }
                        writeWsTextFrame(out, upgReply.toString())
                        sessionKeys = derived
                    }
                    continue
                }

                val keys = sessionKeys ?: continue
                val pkt: ByteArray? = if (opcode == 0x2) {
                    if (payload.isNotEmpty() && payload[0] == 0x02.toByte()) payload.copyOfRange(1, payload.size) else payload
                } else {
                    val outer = JSONObject(String(payload, StandardCharsets.UTF_8))
                    val b64 = outer.optString("e2ee2", "")
                    if (b64.isNotEmpty()) Base64.getDecoder().decode(b64) else null
                }
                val plainBytes = if (pkt != null) {
                    NativePhysicsEngine.sessionOpenCounter(
                        keys.c2sKey,
                        NativePhysicsEngine.DIR_CLIENT_TO_SERVER,
                        recvWin,
                        pkt,
                    )
                } else {
                    null
                } ?: continue
                val inner = JSONObject(String(plainBytes, StandardCharsets.UTF_8))
                val method = inner.optString("method")
                val reqId = inner.optString("id")
                if (method == "hello") {
                    sendEncryptedEnvelope(
                        JSONObject().apply {
                            put("id", reqId)
                            put("ok", true)
                            put("type", "sync.noop")
                            put("rev", 1L)
                        },
                    )
                } else if (method.isNotEmpty()) {
                    onDecryptedRpc(method, inner.optJSONObject("params"))
                    if (reqId.isNotEmpty()) {
                        sendEncryptedEnvelope(
                            JSONObject().apply {
                                put("id", reqId)
                                put("ok", true)
                            },
                        )
                    }
                }
            }
        }
    }
}
