package com.nexusai.app

import com.nexusai.app.core.CounterReplayWindow
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.model.ConnectedDevice
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.runtime.DiscoveredHostEndpoint
import com.nexusai.app.runtime.MiloHostDiscovery
import com.nexusai.app.runtime.MiloOfferCodec
import com.nexusai.app.runtime.MiloRemoteClient
import com.nexusai.app.runtime.MiloStreamService
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.runtime.QrCodeDecoder
import com.nexusai.app.runtime.TransportKind
import com.nexusai.app.state.AppStore
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class MiloRuntimeSyncTest {

    private val originalConnection = AppStore.isRemoteConnected

    @org.junit.After
    fun clearRemoteWorkspace() {
        AppStore.clearHostWorkspaceCacheForTests()
        AppStore.isRemoteConnected = originalConnection
    }

    private fun stopTempDaemonAndDeleteDir(proc: Process, dataDir: File) {
        runCatching { proc.destroy() }
        if (!runCatching { proc.waitFor(3, TimeUnit.SECONDS) }.getOrDefault(false)) {
            runCatching { proc.destroyForcibly() }
            runCatching { proc.waitFor(2, TimeUnit.SECONDS) }
        }
        runCatching { dataDir.deleteRecursively() }
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    @Test
    fun rfc8439VectorAndTamperRejectionMatchGoAndCpp() {
        val key = hexToBytes("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
        val nonce = hexToBytes("070000004041424344454647")
        val aad = hexToBytes("50515253c0c1c2c3c4c5c6c7")
        val pt = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
            .toByteArray(Charsets.UTF_8)
        val expCt = hexToBytes(
            "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d6" +
                "3dbea45e8ca9671282fafb69da92728b1a71de0a9e060b2905d6a5b67ecd3b36" +
                "92ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc" +
                "3ff4def08e4b7a9de576d26586cec64b6116",
        )
        val expTag = hexToBytes("1ae10b594f09e26a7e902ecbd0600691")

        val pkt = NativePhysicsEngine.chacha20Poly1305Seal(key, nonce, aad, pt)!!
        assertEquals(nonce.size + pt.size + 16, pkt.size)
        assertArrayEquals(nonce, pkt.copyOfRange(0, 12))
        assertArrayEquals(expCt, pkt.copyOfRange(12, 12 + pt.size))
        assertArrayEquals(expTag, pkt.copyOfRange(pkt.size - 16, pkt.size))

        val opened = NativePhysicsEngine.chacha20Poly1305Open(key, aad, pkt)!!
        assertArrayEquals(pt, opened)

        val tampered = pkt.copyOf()
        tampered[22] = (tampered[22].toInt() xor 0x04).toByte()
        assertNull(NativePhysicsEngine.chacha20Poly1305Open(key, aad, tampered))

        assertTrue(NativePhysicsEngine.estimateTokens("Hello 世界 🚀") >= 3)
        assertEquals(-0x7a6bbe8e08c69818L, NativePhysicsEngine.fnv1a64("foobar".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun rfc7748X25519VectorAndZeroPointRejectionMatchSpec() {
        val alicePriv = hexToBytes("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val alicePubExp = hexToBytes("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a")
        val bobPriv = hexToBytes("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        val bobPubExp = hexToBytes("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f")
        val sharedExp = hexToBytes("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742")

        val alicePub = NativePhysicsEngine.x25519PublicKey(alicePriv)!!
        val bobPub = NativePhysicsEngine.x25519PublicKey(bobPriv)!!
        assertArrayEquals(alicePubExp, alicePub)
        assertArrayEquals(bobPubExp, bobPub)

        val ab = NativePhysicsEngine.x25519SharedSecret(alicePriv, bobPub)!!
        val ba = NativePhysicsEngine.x25519SharedSecret(bobPriv, alicePub)!!
        assertArrayEquals(sharedExp, ab)
        assertArrayEquals(sharedExp, ba)
        assertNull(NativePhysicsEngine.x25519SharedSecret(alicePriv, ByteArray(32)))
    }

    @Test
    fun nkV2DirectionalSessionCounterReplayOfferCodecAndQrMatrixMatchSpec() {
        val alicePriv = hexToBytes("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a")
        val bobPriv = hexToBytes("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb")
        val alicePub = NativePhysicsEngine.x25519PublicKey(alicePriv)!!
        val bobPub = NativePhysicsEngine.x25519PublicKey(bobPriv)!!
        val shared = NativePhysicsEngine.x25519SharedSecret(alicePriv, bobPub)!!

        val keys = NativePhysicsEngine.deriveDirectionalSession(shared, alicePub, bobPub, "srv_test_nk2")!!
        assertEquals(32, keys.c2sKey.size)
        assertEquals(32, keys.s2cKey.size)
        assertTrue("c2sKey and s2cKey must be distinct", !keys.c2sKey.contentEquals(keys.s2cKey))
        assertTrue("safetyLabel must match NNN-NNN", keys.safetyLabel.matches(Regex("""\d{3}-\d{3}""")))

        val win = CounterReplayWindow()
        val msg1 = "hello-seq-1".toByteArray(Charsets.UTF_8)
        val msg2 = "hello-seq-2".toByteArray(Charsets.UTF_8)
        val pkt1 = NativePhysicsEngine.sessionSealCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, 1L, msg1)!!
        val pkt2 = NativePhysicsEngine.sessionSealCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, 2L, msg2)!!

        // Wrong direction must fail authentication
        assertNull(NativePhysicsEngine.sessionOpenCounter(keys.c2sKey, NativePhysicsEngine.DIR_SERVER_TO_CLIENT, win, pkt1))
        // Out-of-order seq 2 then seq 1 accepted inside 64-packet anti-replay window
        assertArrayEquals(msg2, NativePhysicsEngine.sessionOpenCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, win, pkt2)!!)
        assertArrayEquals(msg1, NativePhysicsEngine.sessionOpenCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, win, pkt1)!!)
        // Replays must be rejected
        assertNull(NativePhysicsEngine.sessionOpenCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, win, pkt1))
        assertNull(NativePhysicsEngine.sessionOpenCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, win, pkt2))

        // Advance past seq 80, then verify seq 10 (>64 behind) is rejected
        val pkt80 = NativePhysicsEngine.sessionSealCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, 80L, "seq-80".toByteArray(Charsets.UTF_8))!!
        val pkt10 = NativePhysicsEngine.sessionSealCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, 10L, "seq-10".toByteArray(Charsets.UTF_8))!!
        assertArrayEquals("seq-80".toByteArray(Charsets.UTF_8), NativePhysicsEngine.sessionOpenCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, win, pkt80)!!)
        assertNull(NativePhysicsEngine.sessionOpenCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, win, pkt10))

        // Tampered seq 81 must NOT consume seq 81 in the replay window
        val pt81 = "seq-81".toByteArray(Charsets.UTF_8)
        val pkt81 = NativePhysicsEngine.sessionSealCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, 81L, pt81)!!
        val tampered81 = pkt81.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0xFF).toByte() }
        assertNull(NativePhysicsEngine.sessionOpenCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, win, tampered81))
        assertArrayEquals(pt81, NativePhysicsEngine.sessionOpenCounter(keys.c2sKey, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, win, pkt81)!!)

        // QR encoder
        val qr = NativePhysicsEngine.encodeQRMatrix("milo://pair#offer=eyJ2IjoyfQ")!!
        assertTrue("QR size >= 21", qr.size >= 21)
        assertEquals(qr.size * qr.size, qr.modules.size)
        assertEquals(1.toByte(), qr.modules[0])
        assertEquals(0.toByte(), qr.modules[7])

        // Offer codec + in-app QR decoder roundtrip against native QR encoder
        val rawOfferJson = """{"v":2,"sid":"srv_demo","n":"Studio-Mac","os":"MACOS","pk":"abcPub","ot":"1700000000.sig","ep":["ws://192.168.1.5:8787/ws"],"ts":["ws://100.64.0.2:8787/ws"],"tu":"wss://milo.trycloudflare.com/ws","ru":"wss://relay.example.com/v1/relay/client"}"""
        val b64 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(rawOfferJson.toByteArray(Charsets.UTF_8))
        val offerUri = "milo://pair#offer=$b64"
        val parsed = MiloOfferCodec.parsePairingOffer(offerUri)!!
        assertEquals("srv_demo", parsed.serverId)
        assertEquals("Studio-Mac", parsed.name)
        assertEquals("abcPub", parsed.hostPubKey)
        assertEquals("1700000000.sig", parsed.offerToken)
        assertEquals("wss://milo.trycloudflare.com/ws", parsed.tunnelUrl)
        assertEquals("wss://relay.example.com/v1/relay/client", parsed.relayUrl)
        assertEquals(3, parsed.allDirectEndpoints().size)

        val encodedOfferQr = NativePhysicsEngine.encodeQRMatrix(offerUri)!!
        val scale = 4
        val quiet = 4
        val dim = (encodedOfferQr.size + quiet * 2) * scale
        val rgb = IntArray(dim * dim) { 0xFFFFFFFF.toInt() }
        val yuv = ByteArray(dim * dim) { 0xFF.toByte() }
        for (my in 0 until encodedOfferQr.size) {
            for (mx in 0 until encodedOfferQr.size) {
                if (encodedOfferQr.modules[my * encodedOfferQr.size + mx].toInt() != 0) {
                    val baseY = (my + quiet) * scale
                    val baseX = (mx + quiet) * scale
                    for (dy in 0 until scale) {
                        for (dx in 0 until scale) {
                            val idx = (baseY + dy) * dim + (baseX + dx)
                            rgb[idx] = 0xFF000000.toInt()
                            yuv[idx] = 0x00.toByte()
                        }
                    }
                }
            }
        }
        assertEquals(offerUri, com.nexusai.app.runtime.QrCodeDecoder.decodeRgbPixels(rgb, dim, dim))
        assertEquals(offerUri, com.nexusai.app.runtime.QrCodeDecoder.decodeYuvLuma(yuv, dim, dim, useGlobalHistogram = false))
        assertEquals(offerUri, com.nexusai.app.runtime.QrCodeDecoder.decodeYuvLuma(yuv, dim, dim, useGlobalHistogram = true))
        assertTrue(com.nexusai.app.ui.components.QrScannerActivity.isAcceptedConnectionQr(offerUri))
        assertFalse(com.nexusai.app.ui.components.QrScannerActivity.isAcceptedConnectionQr("hello world"))
    }

    @Test
    fun sshTargetParserAndTofuHostKeyPinning() {
        val mgr = com.nexusai.app.runtime.MiloSshTunnelManager
        mgr.clearAllPinnedHostKeys()

        val p1 = mgr.parseSshTarget("root@100.64.0.9")!!
        assertEquals("root", p1.user)
        assertEquals("100.64.0.9", p1.host)
        assertEquals(22, p1.port)

        val p2 = mgr.parseSshTarget("ubuntu@vps.example.com:2222")!!
        assertEquals("ubuntu", p2.user)
        assertEquals("vps.example.com", p2.host)
        assertEquals(2222, p2.port)

        val p3 = mgr.parseSshTarget("ssh -p 2202 demo@my-mac.tailnet.ts.net")!!
        assertEquals("demo", p3.user)
        assertEquals("my-mac.tailnet.ts.net", p3.host)
        assertEquals(2202, p3.port)

        val p4 = mgr.parseSshTarget("ssh demo@1.2.3.4 -p 2222")!!
        assertEquals("demo", p4.user)
        assertEquals("1.2.3.4", p4.host)
        assertEquals(2222, p4.port)

        val p5 = mgr.parseSshTarget("ssh://admin@[2001:db8::1]:2222")!!
        assertEquals("admin", p5.user)
        assertEquals("2001:db8::1", p5.host)
        assertEquals(2222, p5.port)

        assertNull(mgr.parseSshTarget("invalid-no-user"))
        assertNull(mgr.parseSshTarget("user@host:99999"))

        // TOFU: first sight pins, identical key passes, changed key is rejected (MITM defense)
        val keyA = "ssh-ed25519-pub-A".toByteArray(Charsets.UTF_8)
        val keyB = "ssh-ed25519-pub-B".toByteArray(Charsets.UTF_8)
        val (firstOk, fpA) = mgr.verifyOrPinHostKey("1.2.3.4:22", "ssh-ed25519", keyA)
        assertTrue(firstOk)
        assertTrue(fpA.startsWith("SHA256:"))

        val (sameOk, fpA2) = mgr.verifyOrPinHostKey("1.2.3.4:22", "ssh-ed25519", keyA)
        assertTrue(sameOk)
        assertEquals(fpA, fpA2)

        val (changedOk, _) = mgr.verifyOrPinHostKey("1.2.3.4:22", "ssh-ed25519", keyB)
        assertFalse("Changed host key must be rejected", changedOk)

        // Clearing pinned key allows re-pinning after intentional server reinstall
        mgr.clearPinnedHostKey("root@1.2.3.4")
        val (repinOk, _) = mgr.verifyOrPinHostKey("1.2.3.4:22", "ssh-ed25519", keyB)
        assertTrue(repinOk)
        mgr.clearAllPinnedHostKeys()
    }

    @Test
    fun wireCodecRoundTripAndLiveDaemonWebSocketE2EESync() {
        val sampleSnap = JSONObject(
            """
            {
              "rev": 7,
              "stateHash": "abc123",
              "hostInfo": {
                "serverId": "srv_demo",
                "name": "Mac-Test",
                "platform": "macOS",
                "osKind": "MACOS",
                "endpoints": ["ws://127.0.0.1:8787/ws"]
              },
              "projects": [
                {"id": "proj_1", "name": "Demo", "branch": "main", "subtitle": "sub", "accentColor": "#1F6F58", "isPinned": true, "workspacePath": "/tmp/demo"}
              ],
              "sessions": [
                {"id": "s_1", "title": "Hello", "groupLabel": "今天", "modelName": "Claude 4.6 Opus", "updatedAt": "刚刚", "messages": [], "providerName": "Claude", "reasoningEffort": "HIGH", "permission": "AUTO_EDIT"}
              ],
              "bots": [],
              "botConversations": [],
              "scheduledTasks": [],
              "providerSubscriptions": [
                {
                  "provider": "ChatGPT",
                  "cliLabel": "codex (0.118.0)",
                  "planLabel": "ChatGPT Plus",
                  "windowRemainingPercent": 99,
                  "windowResetLabel": "5h 余 100% (4 小时后重置) · 周余 99%",
                  "isEnabled": true,
                  "installed": true,
                  "authenticated": true,
                  "hasQuotaWindow": true,
                  "quotaWindows": [
                    {"id": "5h", "label": "5 小时余量", "shortLabel": "5h", "remainingPercent": 100, "resetLabel": "4 小时后重置"},
                    {"id": "weekly", "label": "周余量", "shortLabel": "周", "remainingPercent": 99, "resetLabel": "6 天后重置"}
                  ]
                }
              ],
              "connectedHosts": []
            }
            """.trimIndent(),
        )
        val decoded = MiloWireCodec.decodeSnapshot(sampleSnap)
        assertEquals(7L, decoded.rev)
        assertEquals(1, decoded.projects.size)
        assertEquals("Demo", decoded.projects[0].name)
        assertEquals(1, decoded.providerSubscriptions.size)
        assertEquals(2, decoded.providerSubscriptions[0].quotaWindows.size)
        assertEquals("5h", decoded.providerSubscriptions[0].quotaWindows[0].id)
        assertEquals(100, decoded.providerSubscriptions[0].quotaWindows[0].remainingPercent)
        assertEquals("weekly", decoded.providerSubscriptions[0].quotaWindows[1].id)
        assertEquals(99, decoded.providerSubscriptions[0].quotaWindows[1].remainingPercent)

        // Live integration test against compiled Go milod when present on host
        val binCandidates = listOf(
            File("daemon/bin/milod"),
            File("../daemon/bin/milod"),
        )
        val milodBin = binCandidates.firstOrNull { it.canExecute() } ?: return
        val port = ServerSocket(0).use { it.localPort }
        val dataDir = Files.createTempDirectory("milo-android-e2e-").toFile()
        val proc = ProcessBuilder(
            milodBin.absolutePath,
            "-addr", "127.0.0.1:$port",
            "-data", dataDir.absolutePath,
            "-relay", "127.0.0.1:$port",
        ).apply {
            environment()["MILO_DISABLE_BROWSER_WARMUP"] = "1"
            redirectErrorStream(true)
        }.start()

        val origProjects = AppStore.projects.toList()
        val origSessions = AppStore.sessions.toList()
        val origBots = AppStore.bots.toList()
        val origBotConvs = AppStore.botConversations.toList()
        val origSubs = AppStore.providerSubscriptions.toList()
        val origDevices = AppStore.connectedDevices.toList()
        val origTiles = AppStore.pinnableTiles.toList()
        val origTasks = AppStore.scheduledTasks.toList()
        try {
            var healthy = false
            for (attempt in 0 until 60) {
                val code = runCatching {
                    (URL("http://127.0.0.1:$port/v1/health").openConnection() as HttpURLConnection).run {
                        connectTimeout = 500
                        readTimeout = 500
                        responseCode
                    }
                }.getOrDefault(0)
                if (code == 200) {
                    healthy = true
                    break
                }
                Thread.sleep(50)
            }
            assertTrue("milod must become healthy on $port", healthy)
            val localToken = File(dataDir, "local_auth_token").readText().trim()
            assertTrue("milod must generate non-empty 0600 local_auth_token", localToken.isNotBlank())
            MiloRemoteClient.setLocalAuthToken(localToken)

            fun authedGetJson(urlStr: String): JSONObject {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Authorization", "Bearer $localToken")
                }
                return try {
                    assertEquals("Expected HTTP 200 for $urlStr", 200, conn.responseCode)
                    JSONObject(conn.inputStream.bufferedReader().readText())
                } finally {
                    conn.disconnect()
                }
            }

            AppStore.installRemoteSyncListener()
            MiloRemoteClient.connectDirect("ws://127.0.0.1:$port/ws")
            var connected = false
            for (attempt in 0 until 80) {
                if (MiloRemoteClient.isConnected) {
                    connected = true
                    break
                }
                Thread.sleep(50)
            }
            assertTrue("Mobile MiloRemoteClient should connect & complete E2EE+hello handshake", connected)
            assertEquals("nk-v2", MiloRemoteClient.activeE2EEProtocol)
            assertTrue("Expected 6-digit safety code on nk-v2, got ${MiloRemoteClient.activeSafetyCode}", MiloRemoteClient.activeSafetyCode.matches(Regex("""\d{3}-\d{3}""")))
            val firstClientNonce = MiloRemoteClient.lastHandshakeClientNonce
            val firstEphemPub = MiloRemoteClient.lastHandshakeEphemeralPubB64
            assertTrue("Direct NK-v2 handshake must generate random clientNonce", firstClientNonce.length >= 32)
            assertTrue("Direct NK-v2 handshake must generate ephemeral X25519 pubkey", firstEphemPub.isNotBlank())

            val res = AppStore.evalLiveSandboxBlocking("python", "print(6 * 7)")
            assertNotNull("Encrypted sandbox.eval RPC should succeed", res)
            assertEquals("42", res?.optString("output"))

            // Verify legacy /v1/pair/code endpoint is completely removed (404)
            val legacyCodeStatus = (URL("http://127.0.0.1:$port/v1/pair/code").openConnection() as HttpURLConnection).run {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $localToken")
                try { responseCode } finally { disconnect() }
            }
            assertEquals("Legacy /v1/pair/code must return 404", 404, legacyCodeStatus)

            // Fresh daemon defaults to RequireDeviceApproval == false: direct pairing connects immediately without desktop click.
            MiloRemoteClient.disconnect()
            val directAutoRes = MiloRemoteClient.requestDirectPairingApproval(
                hostOrUrl = "http://127.0.0.1:$port",
                deviceName = "Direct-Remote-Phone",
                pollApprovalMs = 0L,
            )
            assertTrue("Direct pairing should auto-approve by default: $directAutoRes", directAutoRes.ok && !directAutoRes.pendingApproval)
            assertTrue("Direct pairing must return non-empty deviceToken", directAutoRes.token.isNotBlank())
            var directConnected = false
            for (attempt in 0 until 60) {
                if (MiloRemoteClient.isConnected) {
                    directConnected = true
                    break
                }
                Thread.sleep(50)
            }
            assertTrue("Direct auto-approved pairing must connect over NK-v2", directConnected)

            // Opt-in approval gate: turn on RequireDeviceApproval == true and verify both SSH auto-auth and pending approval.
            val polOn = MiloRemoteClient.callRPCBlocking("device.setApprovalPolicy", JSONObject().put("require", true))
            assertTrue("device.setApprovalPolicy(true) must succeed: $polOn", polOn?.optBoolean("ok", false) == true)

            // Verify SSH loopback auto-auth exchanges local_auth_token for a revocable deviceToken immediately
            // even when RequireDeviceApproval == true.
            MiloRemoteClient.disconnect()
            val sshRes = MiloRemoteClient.pairViaSshAutoAuth(
                localWsUrl = "ws://127.0.0.1:$port/ws",
                remoteLocalAuthToken = localToken,
                deviceName = "Pixel-SSH-AutoAuth",
            )
            assertTrue("pairViaSshAutoAuth should succeed: ${sshRes.error}", sshRes.ok)
            assertTrue("SSH auto-auth must issue non-empty deviceToken", sshRes.token.isNotBlank())
            assertTrue("SSH auto-auth must return wsUrl", sshRes.wsUrl.isNotBlank())

            // When RequireDeviceApproval == true, unauthenticated direct pairing (no offerToken, no localToken)
            // returns pendingApproval=true without issuing a token and never wipes the approved device!
            val unauthRes = MiloRemoteClient.requestDirectPairingApproval(
                hostOrUrl = "http://127.0.0.1:$port",
                deviceName = "Unpaired-Phone",
                pollApprovalMs = 0L,
            )
            assertTrue("Unauthenticated direct pairing must stay pending when RequireDeviceApproval=true: $unauthRes", !unauthRes.ok && unauthRes.pendingApproval)
            assertTrue("Pending approval must never return a deviceToken", unauthRes.token.isBlank())

            // Verify #offer= URI pairing flow against live /v1/pair/offer
            val offerJson = authedGetJson("http://127.0.0.1:$port/v1/pair/offer")
            val offerUri = offerJson.getString("offerUri")
            assertTrue("Offer URI must start with milo://pair#offer=", offerUri.startsWith("milo://pair#offer="))
            MiloRemoteClient.disconnect()
            val offerRes = MiloRemoteClient.pairWithOfferUriResult(offerUri, "Pixel-9-Pro")
            assertTrue("pairWithOfferUriResult should succeed: ${offerRes.error}", offerRes.ok)
            assertTrue("offer exchange must return deviceToken", offerRes.token.isNotBlank())
            var offerWsConnected = false
            for (attempt in 0 until 60) {
                if (MiloRemoteClient.isConnected) {
                    offerWsConnected = true
                    break
                }
                Thread.sleep(50)
            }
            assertTrue("Connected over NK-v2 after #offer= pairing", offerWsConnected)
            assertEquals("nk-v2", MiloRemoteClient.activeE2EEProtocol)
            assertTrue("Reconnect must use a fresh clientNonce", MiloRemoteClient.lastHandshakeClientNonce != firstClientNonce)
            assertTrue("Reconnect must use a fresh ephemeral X25519 pubkey", MiloRemoteClient.lastHandshakeEphemeralPubB64 != firstEphemPub)

            val udpEndpoints = com.nexusai.app.runtime.MiloHostDiscovery.scanUDP(timeoutMs = 500, ports = intArrayOf(port))
            assertTrue("UDP discovery must find ws://127.0.0.1:$port/ws, got $udpEndpoints", udpEndpoints.contains("ws://127.0.0.1:$port/ws"))

            // Switch to Zero-Knowledge NAT Relay mode (/v1/relay/client?serverId=...) against milod Hub
            var relayConnected = false
            for (relayTry in 0 until 10) {
                MiloRemoteClient.disconnect()
                assertTrue("reconnectSavedHost(forceRelay=true) must initiate Relay v2", MiloRemoteClient.reconnectSavedHost(forceRelay = true))
                for (attempt in 0 until 20) {
                    if (MiloRemoteClient.isConnected) {
                        relayConnected = true
                        break
                    }
                    Thread.sleep(50)
                }
                if (relayConnected) break
                Thread.sleep(100)
            }
            assertTrue("Mobile MiloRemoteClient must connect & complete E2EE handshake over NAT Relay", relayConnected)
            val relayEphemPub1 = MiloRemoteClient.lastHandshakeEphemeralPubB64

            val relayRes = AppStore.evalLiveSandboxBlocking("python", "print(8 * 9)")
            assertNotNull("Encrypted sandbox.eval over NAT Relay must succeed", relayRes)
            assertEquals("72", relayRes?.optString("output"))
            assertEquals("nk-v2", MiloRemoteClient.activeE2EEProtocol)

            // Rotate offer secret on host (POST /v1/pair/offer), then verify Relay v2 still reconnects permanently by ?serverId= + pair.auth
            val rotConn = (URL("http://127.0.0.1:$port/v1/pair/offer").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $localToken")
            }
            rotConn.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
            val rotatedJson = JSONObject(rotConn.inputStream.bufferedReader().readText())
            rotConn.disconnect()
            assertTrue("offerUri must rotate", rotatedJson.getString("offerUri") != offerUri)

            MiloRemoteClient.disconnect()
            assertTrue("reconnectSavedHost(forceRelay=true) must initiate Relay v2 reconnect", MiloRemoteClient.reconnectSavedHost(forceRelay = true))
            var relayReconnectOk = false
            for (attempt in 0 until 80) {
                if (MiloRemoteClient.isConnected) {
                    relayReconnectOk = true
                    break
                }
                Thread.sleep(50)
            }
            assertTrue("Relay v2 must reconnect after offer rotation via ?serverId= + pair.auth", relayReconnectOk)
            assertTrue("Relay reconnect must use a fresh ephemeral X25519 pubkey", MiloRemoteClient.lastHandshakeEphemeralPubB64 != relayEphemPub1)
            val afterRotRes = AppStore.evalLiveSandboxBlocking("python", "print(11 * 11)")
            assertEquals("121", afterRotRes?.optString("output"))

            // Clean state + Host Terminal RPC verification against live milod
            assertEquals("Fresh daemon snapshot should contain 0 demo projects", 0, AppStore.projects.size)
            val termRes = MiloRemoteClient.execTerminalBlocking(null, null, "echo milo-v235-ready")
            assertNotNull("terminal.exec RPC over E2EE must succeed", termRes)
            assertTrue("terminal output should contain marker, got ${termRes?.first}", termRes?.first?.contains("milo-v235-ready") == true)

            // Verify topicId / sideChatId delta routing targets exact bucket inside BotConversation
            val testConv = com.nexusai.app.model.BotConversation(
                id = "conv_delta_route",
                botId = "bot_chief",
                unreadCount = 0,
                lastTime = "刚刚",
                messages = mutableListOf(),
                title = "Delta Route",
                topics = mutableListOf(
                    com.nexusai.app.model.BotGroupTopic(
                        id = "topic_42",
                        title = "Topic 42",
                        messages = mutableListOf(
                            com.nexusai.app.model.BotChatBubble(
                                id = "bub_t42",
                                isFromUser = false,
                                text = "Init ",
                                timestamp = "刚刚",
                            ),
                        ),
                    ),
                ),
            )
            AppStore.botConversations.add(0, testConv)
            val topicDelta = MiloWireCodec.decodeDelta(
                JSONObject(
                    """
                    {
                      "rev": 99,
                      "kind": "botBubbleChunk",
                      "botConvId": "conv_delta_route",
                      "bubbleId": "bub_t42",
                      "topicId": "topic_42",
                      "textAppend": "RoutedOK"
                    }
                    """.trimIndent(),
                ),
            )
            AppStore.applyRemoteDelta(topicDelta)
            val routedText = AppStore.botConversations.first { it.id == "conv_delta_route" }
                .topics.first { it.id == "topic_42" }
                .messages.first { it.id == "bub_t42" }.text
            assertEquals("Init RoutedOK", routedText)
        } finally {
            MiloRemoteClient.disconnect()
            MiloRemoteClient.setLocalAuthToken(null)
            MiloRemoteClient.getSavedPairedHosts().forEach { rec ->
                if (rec.wsUrl.contains(":$port/") || rec.endpoints.any { it.contains(":$port/") } || rec.tailscaleEndpoints.any { it.contains(":$port/") } || rec.relayUrl.contains(":$port/")) {
                    MiloRemoteClient.removePairedHost(rec.id)
                }
            }
            AppStore.projects.apply { clear(); addAll(origProjects) }
            AppStore.sessions.apply { clear(); addAll(origSessions) }
            AppStore.bots.apply { clear(); addAll(origBots) }
            AppStore.botConversations.apply { clear(); addAll(origBotConvs) }
            AppStore.providerSubscriptions.apply { clear(); addAll(origSubs) }
            AppStore.connectedDevices.apply { clear(); addAll(origDevices) }
            AppStore.pinnableTiles.apply { clear(); addAll(origTiles) }
            AppStore.scheduledTasks.apply { clear(); addAll(origTasks) }
            AppStore.resetModelCatalogForTests()
            stopTempDaemonAndDeleteDir(proc, dataDir)
        }
    }

    @Test
    fun fourModelAuditAndroidSecurityPersistenceAndWireHardening() {
        // 1. Expired #offer= URI must be rejected by default and flagged when rejectExpired=false
        val expiredJson = """{"v":2,"sid":"srv_exp","n":"Expired-Mac","os":"MACOS","pk":"abcPub","exp":1700000000,"ep":["ws://192.168.1.5:8787/ws"]}"""
        val expiredB64 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(expiredJson.toByteArray(Charsets.UTF_8))
        val expiredUri = "milo://pair#offer=$expiredB64"
        assertNull("Expired offer must be rejected by default", MiloOfferCodec.parsePairingOffer(expiredUri))
        val parsedExpired = MiloOfferCodec.parsePairingOffer(expiredUri, rejectExpired = false)
        assertNotNull(parsedExpired)
        assertTrue("Expired offer must report isExpired=true", parsedExpired!!.isExpired)
        assertTrue("Valid milo://pair URI must be recognized as offer input", MiloOfferCodec.isOfferInput(expiredUri))
        assertFalse(
            "Internal notification deep link must NOT trigger pairing offer parsing",
            MiloOfferCodec.isOfferInput("milo://notify/bot/bot_x?kind=bot_reply&bubbleId=b1"),
        )
        assertNull(
            "Internal notification deep link must return null from parsePairingOffer",
            MiloOfferCodec.parsePairingOffer("milo://notify/bot/bot_x?kind=bot_reply", rejectExpired = false),
        )
        assertFalse(
            "Unknown milo:// host must NOT be treated as pairing offer",
            MiloOfferCodec.isOfferInput("milo://pairing-fake#offer=$expiredB64"),
        )

        // 2. Wire decoding supports Go daemon field aliases for WorkspaceScript and PullRequestSummary
        val script = MiloWireCodec.decodeWorkspaceScript(
            JSONObject("""{"id":"sc1","name":"Dev","command":"npm run dev","icon":"play","status":"running","pid":123,"recentLogs":["line1","line2"]}"""),
        )
        assertEquals("play", script.category)
        assertTrue(script.isRunning)
        assertEquals("line1\nline2", script.lastOutput)

        val pr = MiloWireCodec.decodePullRequest(
            JSONObject("""{"number":42,"title":"Hardening","state":"OPEN","branch":"feat/hardening","url":"https://github.com/org/repo/pull/42","author":"dev"}"""),
        )
        assertEquals("feat/hardening", pr.headRefName)

        // 3. sanitizeSessionReplayDuplicates preserves legitimate follow-ups while peeling structural replays
        val intro = "这是一段超过四十个字符的规范性总结前言，用于描述本次系统安全架构检查的核心结论。"
        val legitSession = com.nexusai.app.model.ChatSession(
            id = "s_legit",
            title = "Legit",
            projectId = null,
            groupLabel = "今天",
            modelName = "Claude 4.6 Opus",
            updatedAt = "刚刚",
            messages = mutableListOf(
                com.nexusai.app.model.ChatMessage(id = "a1", isUser = false, text = intro, timestamp = "刚刚"),
                com.nexusai.app.model.ChatMessage(id = "u2", isUser = true, text = "请在此基础上补充细节", timestamp = "刚刚"),
                com.nexusai.app.model.ChatMessage(id = "a2", isUser = false, text = "$intro\n补充细节如下。", timestamp = "刚刚"),
            ),
        )
        val preserved = AppStore.sanitizeSessionReplayDuplicates(legitSession)
        assertEquals(
            "Legitimate follow-up without replay evidence must NOT be truncated",
            "$intro\n补充细节如下。",
            preserved.messages[2].text,
        )

        val replayedStep = com.nexusai.app.model.BotProcessStep(title = "Read", command = "cat a.go", durationLabel = "1s", outputLog = "ok", uid = "step_uid_99")
        val replaySession = legitSession.copy(
            messages = mutableListOf(
                com.nexusai.app.model.ChatMessage(id = "a1", isUser = false, text = intro, timestamp = "刚刚", processSteps = listOf(replayedStep)),
                com.nexusai.app.model.ChatMessage(id = "u2", isUser = true, text = "继续", timestamp = "刚刚"),
                com.nexusai.app.model.ChatMessage(id = "a2", isUser = false, text = "$intro\n第二轮真正回复", timestamp = "刚刚", processSteps = listOf(replayedStep)),
            ),
        )
        val peeled = AppStore.sanitizeSessionReplayDuplicates(replaySession)
        assertEquals("Genuine replay with duplicated step UID must peel prior prefix", "第二轮真正回复", peeled.messages[2].text)
        assertTrue("Duplicated processStep UID must be stripped", peeled.messages[2].processSteps.isEmpty())

        // 4. ChatPersistence v8 round-trips approvalCard and runDiffCard cleanly
        val cardMsg = com.nexusai.app.model.ChatMessage(
            id = "m_cards",
            isUser = false,
            text = "等待确认",
            timestamp = "刚刚",
            approvalCard = com.nexusai.app.model.BotApprovalCard(
                id = "ap_1",
                title = "执行部署脚本",
                hostName = "Mac-Studio",
                commandPreview = "./deploy.sh --prod",
                riskLabel = "高风险",
                decision = com.nexusai.app.model.ApprovalDecision.APPROVED,
            ),
            runDiffCard = com.nexusai.app.model.BotRunDiffCard(
                summary = "更新安全策略",
                files = listOf(com.nexusai.app.model.BotDiffFile(path = "http.go", additions = 12, deletions = 3, diffSnippet = "@@ -1 +1 @@")),
            ),
        )
        val snap = com.nexusai.app.state.ChatPersistence.Snapshot(
            projects = emptyList(),
            sessions = listOf(
                com.nexusai.app.model.ChatSession(
                    id = "s_persist_cards",
                    title = "Cards",
                    projectId = null,
                    groupLabel = "今天",
                    modelName = "Claude 4.6 Opus",
                    updatedAt = "刚刚",
                    messages = mutableListOf(cardMsg),
                ),
            ),
            scheduledTasks = emptyList(),
            activeSessionId = "s_persist_cards",
            lastStandaloneSessionId = "s_persist_cards",
            themeMode = com.nexusai.app.model.ThemeMode.LIGHT,
            chatFontScale = com.nexusai.app.model.ChatFontScale.STANDARD,
            codeWordWrap = true,
            defaultWorkspaceIsolation = com.nexusai.app.model.WorkspaceIsolationMode.WORKTREE,
            defaultProjectsRootPath = "~/Workspace",
            worktreeLocationMode = com.nexusai.app.model.WorktreeLocationMode.CENTRAL_CACHE,
            defaultBranchPrefix = "feat/",
            autoInitGitOnCreate = true,
            autoPullBeforeWorktree = true,
            hapticsEnabled = true,
            notifyOnApprovalRequired = true,
            notifyOnTaskComplete = true,
            keepBackgroundStreamAlive = false,
            defaultProviderName = "Claude",
            defaultModelName = "Claude 4.6 Opus",
            defaultReasoningEffort = com.nexusai.app.model.ReasoningEffort.HIGH,
            defaultModelPermission = com.nexusai.app.model.ModelPermission.AUTO_EDIT,
            defaultFastMode = false,
        )
        val baos = java.io.ByteArrayOutputStream()
        com.nexusai.app.state.ChatPersistence.saveToStream(baos, snap)
        val reloaded = com.nexusai.app.state.ChatPersistence.loadFromStream(java.io.ByteArrayInputStream(baos.toByteArray()))
        assertNotNull("ChatPersistence v8 must load back cleanly", reloaded)
        val reloadedMsg = reloaded!!.sessions.first().messages.first()
        assertEquals("执行部署脚本", reloadedMsg.approvalCard?.title)
        assertEquals(com.nexusai.app.model.ApprovalDecision.APPROVED, reloadedMsg.approvalCard?.decision)
        assertEquals("更新安全策略", reloadedMsg.runDiffCard?.summary)
        assertEquals(1, reloadedMsg.runDiffCard?.files?.size)
        assertEquals("http.go", reloadedMsg.runDiffCard?.files?.first()?.path)
    }

    @Test
    fun connectionAuditUrlNormalizationQrStrideAndPairedRoaming() {
        // 1. Tailscale / MagicDNS / IPv6 / trailing-slash URL normalization
        assertEquals("ws://100.64.0.68:8787/ws", MiloHostDiscovery.normalizeWSUrl("100.64.0.68"))
        assertEquals("ws://100.64.0.68:8787/ws", MiloHostDiscovery.normalizeWSUrl("100.64.0.68/"))
        assertEquals("ws://100.64.0.68:8787/ws", MiloHostDiscovery.normalizeWSUrl("100.64.0.68:8787/"))
        assertEquals("ws://mac.tail123.ts.net:8787/ws", MiloHostDiscovery.normalizeWSUrl("mac.tail123.ts.net"))
        assertEquals("ws://[fd7a:115c:a1e0::1]:8787/ws", MiloHostDiscovery.normalizeWSUrl("fd7a:115c:a1e0::1"))
        assertEquals(TransportKind.TAILSCALE, MiloHostDiscovery.classifyTransport("ws://100.64.0.68:8787/ws"))

        // 3. Auto-roaming prioritizes paired Tailscale host over faster unpaired stranger on LAN
        val savedHosts = listOf(
            MiloRemoteClient.PairedHostRecord(
                id = "srv_my_mac",
                name = "My Mac",
                wsUrl = "ws://192.168.1.41:8787/ws",
                deviceToken = "tok_valid_123",
                serverId = "srv_my_mac",
                hostPubKey = "pub_my_mac",
                osKind = com.nexusai.app.model.HostOsKind.MACOS,
                tailscaleEndpoints = listOf("ws://100.64.0.68:8787/ws"),
            ),
        )
        val discovered = listOf(
            DiscoveredHostEndpoint(
                wsUrl = "ws://192.168.1.99:8787/ws",
                httpBase = "http://192.168.1.99:8787",
                serverId = "srv_stranger",
                hostName = "Stranger Laptop",
                rttMs = 3L,
                transport = TransportKind.LAN,
            ),
            DiscoveredHostEndpoint(
                wsUrl = "ws://100.64.0.68:8787/ws",
                httpBase = "http://100.64.0.68:8787",
                serverId = "srv_my_mac",
                hostName = "My Mac",
                rttMs = 68L,
                transport = TransportKind.TAILSCALE,
            ),
        )
        val picked = MiloRemoteClient.pickBestPairedEndpoint(discovered, savedHosts = savedHosts, preferredId = null)
        assertNotNull("Paired Tailscale host must be selected", picked)
        assertEquals("srv_my_mac", picked!!.first.serverId)
        assertEquals("tok_valid_123", picked.second?.deviceToken)

        // 4. YUV rowStride padding extraction + center ROI + inverted QR decoding roundtrip
        val qrPayload = "milo://pair#offer=eyJ2IjoyLCJzaWQiOiJzcnZfZGVtbzAwMDAxMjM0IiwibiI6Ik1hYyIsIm9zIjoiTUFDT1MiLCJwayI6InRlc3RQdWJLZXkiLCJwYyI6IjEyMzQ1Njc4IiwiZXhwIjoxODk5OTk5OTk5LCJlcCI6WyJ3czovLzE5Mi4xNjguMS40MTo4Nzg3L3dzIl0sInRzIjpbIndzOi8vMTAwLjY0LjAuNjg6ODc4Ny93cyJdfQ"
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
            qrPayload,
            com.google.zxing.BarcodeFormat.QR_CODE,
            260,
            260,
            mapOf(com.google.zxing.EncodeHintType.MARGIN to 4),
        )
        val frameW = 640
        val frameH = 480
        val paddedStride = 704 // 64-byte aligned stride with 64 bytes trailing padding per row
        val paddedBuf = java.nio.ByteBuffer.allocate(paddedStride * frameH)
        val offX = (frameW - matrix.width) / 2
        val offY = (frameH - matrix.height) / 2
        for (y in 0 until frameH) {
            for (x in 0 until paddedStride) {
                val v = if (x < frameW) {
                    val mx = x - offX
                    val my = y - offY
                    if (mx in 0 until matrix.width && my in 0 until matrix.height && matrix.get(mx, my)) {
                        16.toByte()
                    } else if (mx in 0 until matrix.width && my in 0 until matrix.height) {
                        240.toByte()
                    } else {
                        30.toByte() // Dark laptop screen surround around the white QR card
                    }
                } else {
                    0x7F.toByte() // Stride padding junk bytes
                }
                paddedBuf.put(y * paddedStride + x, v)
            }
        }
        val packed = com.nexusai.app.ui.components.QrScannerActivity.extractPackedLuma(
            paddedBuf,
            frameW,
            frameH,
            paddedStride,
            1,
        )
        assertEquals(frameW * frameH, packed.size)
        val decodedNormal = QrCodeDecoder.decodeYuvLuma(packed, frameW, frameH, useGlobalHistogram = false, tryInverted = false)
        assertEquals("Dense Milo offer QR in center ROI with dark surround must decode", qrPayload, decodedNormal)
        val inverted = ByteArray(packed.size) { i -> (255 - (packed[i].toInt() and 0xFF)).toByte() }
        val decodedInv = QrCodeDecoder.decodeYuvLuma(inverted, frameW, frameH, useGlobalHistogram = false, tryInverted = true)
        assertEquals("Inverted-luminance QR must also decode cleanly", qrPayload, decodedInv)
    }

    private fun startMiniHttpServer(
        handler: (path: String, headers: Map<String, String>) -> Pair<Int, String>,
    ): Pair<java.net.ServerSocket, Thread> {
        val srv = java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val t = Thread {
            while (!srv.isClosed) {
                val sock = try {
                    srv.accept()
                } catch (_: Throwable) {
                    break
                }
                Thread {
                    sock.use { s ->
                        val inp = java.io.BufferedReader(java.io.InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                        val reqLine = inp.readLine() ?: return@Thread
                        val path = reqLine.split(' ').getOrNull(1).orEmpty().substringBefore('?')
                        val headers = LinkedHashMap<String, String>()
                        var contentLen = 0
                        while (true) {
                            val line = inp.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                val k = line.substring(0, idx).trim().lowercase()
                                val v = line.substring(idx + 1).trim()
                                headers[k] = v
                                if (k == "content-length") contentLen = v.toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val skip = CharArray(contentLen)
                            var rem = contentLen
                            while (rem > 0) {
                                val n = inp.read(skip, 0, minOf(rem, skip.size))
                                if (n <= 0) break
                                rem -= n
                            }
                        }
                        val (code, bodyStr) = handler(path, headers)
                        val bodyBytes = bodyStr.toByteArray(Charsets.UTF_8)
                        val reason = if (code == 200) "OK" else "Unauthorized"
                        val resp = "HTTP/1.1 $code $reason\r\nContent-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().apply {
                            write(resp.toByteArray(Charsets.UTF_8))
                            write(bodyBytes)
                            flush()
                        }
                    }
                }.start()
            }
        }.apply { isDaemon = true; start() }
        return srv to t
    }

    @Test
    fun multiHostSecondComputerPairingAndSnapshotPreservation() {
        val origDevices = AppStore.connectedDevices.toList()
        val origProjects = AppStore.projects.toList()
        val origSessions = AppStore.sessions.toList()
        val origBots = AppStore.bots.toList()
        val origBotConvs = AppStore.botConversations.toList()
        val origTasks = AppStore.scheduledTasks.toList()
        val origSaved = MiloRemoteClient.getSavedPairedHosts()
        val seenAuthOnWs = java.util.concurrent.atomic.AtomicInteger(0)
        val seenPairAuthHeader = java.util.concurrent.atomic.AtomicReference<String>("")
        val (linuxSrv, _) = startMiniHttpServer { path, headers ->
            when (path) {
                "/v1/health" -> 200 to """{"ok":true,"name":"DemoUbuntu","serverId":"srv_ubuntu_demo","version":"2.35.1"}"""
                "/ws" -> {
                    seenAuthOnWs.incrementAndGet()
                    401 to "unauthorized"
                }
                "/v1/pair/exchange" -> {
                    seenPairAuthHeader.set(headers["authorization"].orEmpty())
                    200 to """
                        {
                          "ok": true,
                          "deviceId": "mob_test",
                          "deviceToken": "tok_demo_new_secret",
                          "serverId": "srv_ubuntu_demo",
                          "hostName": "DemoUbuntu",
                          "osKind": "LINUX",
                          "hostPubKey": "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                          "safetyFingerprint": "123-456",
                          "endpoints": ["ws://192.168.1.45:8787/ws", "ws://127.0.0.1:8787/ws"],
                          "tailscaleEndpoints": ["ws://100.64.0.22:8787/ws"]
                        }
                    """.trimIndent()
                }
                else -> 404 to "{}"
            }
        }
        val (macSrv, _) = startMiniHttpServer { path, _ ->
            if (path == "/v1/pair/exchange") {
                200 to """
                    {
                      "ok": true,
                      "deviceId": "mob_test",
                      "deviceToken": "tok_mac_existing",
                      "serverId": "srv_mac_existing",
                      "hostName": "MacBook-Pro",
                      "osKind": "MACOS",
                      "hostPubKey": "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=",
                      "safetyFingerprint": "999-888",
                      "endpoints": ["ws://192.168.1.41:8787/ws"],
                      "tailscaleEndpoints": ["ws://100.64.0.68:8787/ws"]
                    }
                """.trimIndent()
            } else {
                404 to "{}"
            }
        }
        try {
            val macPair = MiloRemoteClient.pairViaSshAutoAuth(
                localWsUrl = "ws://127.0.0.1:${macSrv.localPort}/ws",
                remoteLocalAuthToken = "local_tok_mac_0123456789abcdef0123456789",
                deviceName = "TestPhone",
            )
            assertTrue("Pre-seeding MacBook-Pro must succeed: ${macPair.error}", macPair.ok)

            // 1. Connecting to brand-new Host B ("DemoUbuntu") must NOT steal MacBook-Pro's deviceToken or hit /ws!
            val directRes = MiloRemoteClient.connectDirectWithResult("ws://127.0.0.1:${linuxSrv.localPort}/ws")
            assertFalse("Unpaired second host must not report ok", directRes.ok)
            assertTrue("Unpaired second host must immediately request pairing", directRes.needsPairing)
            assertEquals("DemoUbuntu", directRes.hostName)
            assertEquals("srv_ubuntu_demo", directRes.serverId)
            assertEquals("Must not send MacBook-Pro's token to DemoUbuntu /ws", 0, seenAuthOnWs.get())

            // 2. Pairing Host B via SSH auto-auth must send local_auth_token, persist BOTH hosts,
            //    and NOT store the ephemeral 127.0.0.1 SSH port as DemoUbuntu's permanent wsUrl!
            val sshPair = MiloRemoteClient.pairViaSshAutoAuth(
                localWsUrl = "ws://127.0.0.1:${linuxSrv.localPort}/ws",
                remoteLocalAuthToken = "local_tok_demo_0123456789abcdef0123456789",
                deviceName = "TestPhone",
            )
            assertTrue("SSH auto-auth to DemoUbuntu must succeed: ${sshPair.error}", sshPair.ok)
            assertEquals("Bearer local_tok_demo_0123456789abcdef0123456789", seenPairAuthHeader.get())
            assertEquals("ws://100.64.0.22:8787/ws", sshPair.wsUrl)

            val savedNow = MiloRemoteClient.getSavedPairedHosts()
            assertTrue("MacBook-Pro must remain in saved hosts", savedNow.any { it.serverId == "srv_mac_existing" })
            val linuxRec = savedNow.firstOrNull { it.serverId == "srv_ubuntu_demo" }
            assertNotNull("DemoUbuntu must be persisted in saved hosts", linuxRec)
            assertEquals(com.nexusai.app.model.HostOsKind.LINUX, linuxRec!!.osKind)
            assertEquals("DemoUbuntu permanent wsUrl must use Tailscale endpoint, not ephemeral SSH port", "ws://100.64.0.22:8787/ws", linuxRec.wsUrl)

            // 3. Receiving a snapshot from MacBook-Pro whose connectedHosts uses legacy id "dev_macbook_host"
            //    must deduplicate against saved srv_mac_existing (zero duplicate Mac rows!) AND still preserve DemoUbuntu!
            val macSnapJson = JSONObject(
                """
                {
                  "rev": 99,
                  "hostInfo": {
                    "serverId": "srv_mac_existing",
                    "name": "MacBook-Pro",
                    "platform": "macOS",
                    "osKind": "MACOS"
                  },
                  "connectedHosts": [
                    {
                      "id": "dev_macbook_host",
                      "name": "MacBook-Pro",
                      "platform": "macOS",
                      "statusLabel": "12ms",
                      "isCurrent": true,
                      "osKind": "MACOS"
                    }
                  ],
                  "projects": [],
                  "sessions": [],
                  "bots": [],
                  "botConversations": [],
                  "scheduledTasks": []
                }
                """.trimIndent(),
            )
            AppStore.applyRemoteSnapshot(MiloWireCodec.decodeSnapshot(macSnapJson))
            assertEquals("Must not duplicate MacBook-Pro when host.id differs from serverId", 1, AppStore.connectedDevices.count { it.name == "MacBook-Pro" })
            assertTrue("MacBook-Pro must be canonicalized to serverId and marked current", AppStore.connectedDevices.any { it.id == "srv_mac_existing" && it.isCurrent })
            assertTrue("DemoUbuntu must NOT be wiped from connectedDevices on Mac snapshot", AppStore.connectedDevices.any { it.id == "srv_ubuntu_demo" && !it.isCurrent && it.osKind == com.nexusai.app.model.HostOsKind.LINUX })
        } finally {
            runCatching { linuxSrv.close() }
            runCatching { macSrv.close() }
            MiloRemoteClient.disconnect()
            MiloRemoteClient.removePairedHost("srv_ubuntu_demo")
            MiloRemoteClient.removePairedHost("srv_mac_existing")
            AppStore.connectedDevices.apply {
                clear()
                addAll(origDevices)
            }
            AppStore.projects.apply { clear(); addAll(origProjects) }
            AppStore.sessions.apply { clear(); addAll(origSessions) }
            AppStore.bots.apply { clear(); addAll(origBots) }
            AppStore.botConversations.apply { clear(); addAll(origBotConvs) }
            AppStore.scheduledTasks.apply { clear(); addAll(origTasks) }
            val _keep = origSaved
            assertNotNull(_keep)
        }
    }

    @Test
    fun hotStandbyInstantSwitchBetweenTwoLiveDaemons() {
        val daemonDir = File("../daemon").canonicalFile
        val milodBin = File(daemonDir, "bin/milod")
        if (!milodBin.exists()) return

        val origProjects = AppStore.projects.toList()
        val origSessions = AppStore.sessions.toList()
        val origBots = AppStore.bots.toList()
        val origBotConvs = AppStore.botConversations.toList()
        val origSubs = AppStore.providerSubscriptions.toList()
        val origDevices = AppStore.connectedDevices.toList()
        val origTiles = AppStore.pinnableTiles.toList()
        val origTasks = AppStore.scheduledTasks.toList()

        fun startTempDaemon(name: String): Triple<Process, Int, File> {
            val port = ServerSocket(0).use { it.localPort }
            val dir = java.nio.file.Files.createTempDirectory("milo-hot-$name").toFile()
            val proc = ProcessBuilder(
                milodBin.absolutePath,
                "-addr", "127.0.0.1:$port",
                "-data", dir.absolutePath,
                "-relay", "127.0.0.1:$port",
            ).apply {
                environment()["MILO_DISABLE_BROWSER_WARMUP"] = "1"
                redirectErrorStream(true)
            }.start()
            var healthy = false
            for (i in 0 until 80) {
                val code = runCatching {
                    (URL("http://127.0.0.1:$port/v1/health").openConnection() as HttpURLConnection).run {
                        connectTimeout = 250; readTimeout = 250; responseCode
                    }
                }.getOrDefault(0)
                if (code == 200) { healthy = true; break }
                Thread.sleep(50)
            }
            assertTrue("Temp daemon $name must become healthy", healthy)
            return Triple(proc, port, dir)
        }

        val (procA, portA, dirA) = startTempDaemon("HostA-Mac")
        val (procB, portB, dirB) = startTempDaemon("HostB-Ubuntu")
        var pairAId = ""
        var pairBId = ""
        try {
            val tokA = File(dirA, "local_auth_token").readText().trim()
            val tokB = File(dirB, "local_auth_token").readText().trim()
            AppStore.installRemoteSyncListener()

            // Pair Host A via loopback SSH auto-auth and wait for live NK-v2 connection
            val pairA = MiloRemoteClient.pairViaSshAutoAuth("ws://127.0.0.1:$portA/ws", tokA, "HotSwitchPhone")
            assertTrue("Pair Host A must succeed: ${pairA.error}", pairA.ok)
            pairAId = pairA.serverId.ifBlank { pairA.hostId }
            for (i in 0 until 60) {
                if (MiloRemoteClient.isConnected && MiloRemoteClient.currentServerId == pairA.serverId) break
                Thread.sleep(50)
            }
            assertEquals("Connected to Host A", pairA.serverId, MiloRemoteClient.currentServerId)

            // Pair Host B via loopback SSH auto-auth (which parks Host A into hot standby!)
            val pairB = MiloRemoteClient.pairViaSshAutoAuth("ws://127.0.0.1:$portB/ws", tokB, "HotSwitchPhone")
            assertTrue("Pair Host B must succeed: ${pairB.error}", pairB.ok)
            pairBId = pairB.serverId.ifBlank { pairB.hostId }
            for (i in 0 until 60) {
                if (MiloRemoteClient.isConnected && MiloRemoteClient.currentServerId == pairB.serverId) break
                Thread.sleep(50)
            }
            assertEquals("Connected to Host B", pairB.serverId, MiloRemoteClient.currentServerId)
            assertTrue("Host A must be parked in hot standby after switching to Host B", MiloRemoteClient.isHostHotStandby(pairA.serverId))

            // Instant hot-swap B -> A must complete in < 100ms (zero TCP/X25519 handshake!)
            val t0 = System.nanoTime()
            assertTrue("Instant switch B -> A must return true", MiloRemoteClient.tryInstantSelectPairedHost(pairA.serverId))
            val elapsedAms = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("Hot-swap B -> A should be < 100ms, was ${elapsedAms}ms", elapsedAms < 100L)
            assertEquals(pairA.serverId, MiloRemoteClient.currentServerId)
            assertTrue("Host B must now be parked in hot standby", MiloRemoteClient.isHostHotStandby(pairB.serverId))

            // Verify encrypted RPC works IMMEDIATELY on promoted Host A
            val evalA = AppStore.evalLiveSandboxBlocking("python", "print(10 + 1)")
            assertEquals("11", evalA?.optString("output"))

            // Instant hot-swap A -> B must ALSO complete in < 100ms and run encrypted RPC immediately!
            val t1 = System.nanoTime()
            assertTrue("Instant switch A -> B must return true", MiloRemoteClient.tryInstantSelectPairedHost(pairB.serverId))
            val elapsedBms = (System.nanoTime() - t1) / 1_000_000L
            assertTrue("Hot-swap A -> B should be < 100ms, was ${elapsedBms}ms", elapsedBms < 100L)
            assertEquals(pairB.serverId, MiloRemoteClient.currentServerId)
            assertTrue("Host A must still be parked in hot standby", MiloRemoteClient.isHostHotStandby(pairA.serverId))

            val evalB = AppStore.evalLiveSandboxBlocking("python", "print(20 + 2)")
            assertEquals("22", evalB?.optString("output"))

            // Verify AppStore.selectHostDevice emits HostSwitchProgress transitions cleanly
            AppStore.clearHostSwitchProgressForTests()
            AppStore.connectedDevices.clear()
            AppStore.connectedDevices.add(
                com.nexusai.app.model.ConnectedDevice(
                    id = pairB.serverId,
                    name = "HostB",
                    platform = "macOS",
                    statusLabel = "已连接",
                    isCurrent = true,
                    osKind = com.nexusai.app.model.HostOsKind.MACOS,
                ),
            )
            AppStore.connectedDevices.add(
                com.nexusai.app.model.ConnectedDevice(
                    id = pairA.serverId,
                    name = "HostA",
                    platform = "Linux",
                    statusLabel = "秒切就绪",
                    isCurrent = false,
                    osKind = com.nexusai.app.model.HostOsKind.LINUX,
                ),
            )
            // Like a UI tap, capture the initial frame before the live daemon's reply is delivered.
            val swHot = MiloRemoteClient.runOnInlineMainForTests {
                assertTrue(AppStore.selectHostDevice(pairA.serverId))
                AppStore.hostSwitchProgress
            }
            assertTrue("Hot-swap must activate switch progress bar", swHot.active)
            assertTrue("Hot-swap flag must be true", swHot.isInstantHotSwap)
            assertEquals(com.nexusai.app.state.HostSwitchPhase.SYNCING, swHot.phase)
            assertTrue("Hot-swap initial progress should be >= 40", swHot.progress >= 40)
            AppStore.completeHostSwitchOnSnapshot(pairA.serverId)
            assertEquals(com.nexusai.app.state.HostSwitchPhase.DONE, AppStore.hostSwitchProgress.phase)
            assertEquals(100, AppStore.hostSwitchProgress.progress)

            // Cold switch (without standby) must reset lastRev to 0 so the target host always delivers a full snapshot
            AppStore.clearHostSwitchProgressForTests()
            MiloRemoteClient.disconnect()
            assertTrue("Cold reconnect to Host B must succeed", MiloRemoteClient.reconnectSavedHost(pairB.serverId))
            val coldDeadline = System.currentTimeMillis() + 6000L
            while ((!MiloRemoteClient.isConnected || MiloRemoteClient.currentServerId != pairB.serverId) &&
                System.currentTimeMillis() < coldDeadline
            ) {
                Thread.sleep(25)
            }
            assertTrue("Host B must reconnect cleanly", MiloRemoteClient.isConnected)
            assertEquals(pairB.serverId, MiloRemoteClient.currentServerId)
        } finally {
            AppStore.clearHostSwitchProgressForTests()
            MiloRemoteClient.disconnect()
            if (pairAId.isNotBlank()) MiloRemoteClient.removePairedHost(pairAId)
            if (pairBId.isNotBlank()) MiloRemoteClient.removePairedHost(pairBId)
            MiloRemoteClient.clearInMemorySessionForTests()
            AppStore.projects.apply { clear(); addAll(origProjects) }
            AppStore.sessions.apply { clear(); addAll(origSessions) }
            AppStore.bots.apply { clear(); addAll(origBots) }
            AppStore.botConversations.apply { clear(); addAll(origBotConvs) }
            AppStore.providerSubscriptions.apply { clear(); addAll(origSubs) }
            AppStore.connectedDevices.apply { clear(); addAll(origDevices) }
            AppStore.pinnableTiles.apply { clear(); addAll(origTiles) }
            AppStore.scheduledTasks.apply { clear(); addAll(origTasks) }
            AppStore.resetModelCatalogForTests()
            stopTempDaemonAndDeleteDir(procA, dirA)
            stopTempDaemonAndDeleteDir(procB, dirB)
        }
    }

    @Test
    fun hostSwitchOverlayLifecyclePreventsPreVsyncOrphanAndStreamingExitLoop() {
        val lifecycle = com.nexusai.app.ui.components.HostSwitchOverlayLifecycle<String, String>()
        val act1 = "MainActivity#1"
        val act2 = "MainActivity#2"

        val sw1 = com.nexusai.app.state.HostSwitchProgress(
            active = true,
            targetHostId = "srv_b",
            targetHostName = "Mac Studio",
            phase = com.nexusai.app.state.HostSwitchPhase.SYNCING,
            progress = 48,
            detail = "正在切换至 Mac Studio…",
            isInstantHotSwap = true,
            seq = 1L,
        )

        // 1. First update attaches view_1 to WindowManager
        val d1 = lifecycle.evaluateUpdate(act1, ownerAlive = true, state = sw1, isDark = false, isEnglish = false)
        assertEquals(com.nexusai.app.ui.components.HostSwitchOverlayLifecycle.UpdateAction.RECREATE_AND_ATTACH, d1.action)
        lifecycle.onAttachedToWindowManager(act1, "view_1", sw1, isDark = false, isEnglish = false)
        assertEquals(1, lifecycle.liveViewCount)

        // 2. Back-to-back identical updates BEFORE VSYNC (e.g., onConnectionChanged + onStandbyStateChanged)
        // must be NO_OP — NEVER tear down and leak view_1!
        val d2 = lifecycle.evaluateUpdate(act1, ownerAlive = true, state = sw1, isDark = false, isEnglish = false)
        assertEquals(com.nexusai.app.ui.components.HostSwitchOverlayLifecycle.UpdateAction.NO_OP, d2.action)
        assertEquals(1, lifecycle.liveViewCount)
        assertEquals("view_1", lifecycle.activeView)

        // 3. Phase advance (SYNCING -> DONE) BEFORE VSYNC reuses view_1 in place
        val sw1Done = sw1.copy(phase = com.nexusai.app.state.HostSwitchPhase.DONE, progress = 100, detail = "已秒切至 Mac Studio")
        val d3 = lifecycle.evaluateUpdate(act1, ownerAlive = true, state = sw1Done, isDark = false, isEnglish = false)
        assertEquals(com.nexusai.app.ui.components.HostSwitchOverlayLifecycle.UpdateAction.REUSE_EXISTING, d3.action)
        assertFalse(d3.isNewSwitch)
        assertEquals(1800L, d3.watchdogDelayMs)

        // 4. Theme change BEFORE VSYNC forces recreate, and drainAllForImmediateDismiss returns view_1 unconditionally
        val d4 = lifecycle.evaluateUpdate(act1, ownerAlive = true, state = sw1Done, isDark = true, isEnglish = false)
        assertEquals(com.nexusai.app.ui.components.HostSwitchOverlayLifecycle.UpdateAction.RECREATE_AND_ATTACH, d4.action)
        val drained = lifecycle.drainAllForImmediateDismiss()
        assertEquals(listOf("view_1"), drained)
        assertEquals(0, lifecycle.liveViewCount)
        lifecycle.onAttachedToWindowManager(act1, "view_2", sw1Done, isDark = true, isEnglish = false)
        assertEquals(1, lifecycle.liveViewCount)

        // 5. IDLE transitions to animate-out ONCE; repeated 60Hz streaming ticks must NOT restart animateOut()
        val idle = com.nexusai.app.state.HostSwitchProgress(seq = 1L)
        val d5 = lifecycle.evaluateUpdate(act1, ownerAlive = true, state = idle, isDark = true, isEnglish = false)
        assertEquals(com.nexusai.app.ui.components.HostSwitchOverlayLifecycle.UpdateAction.START_ANIMATE_OUT, d5.action)
        lifecycle.beginAnimateOut()
        assertTrue(lifecycle.isAnimatingOut)

        val d6 = lifecycle.evaluateUpdate(act1, ownerAlive = true, state = idle, isDark = true, isEnglish = false)
        assertEquals(com.nexusai.app.ui.components.HostSwitchOverlayLifecycle.UpdateAction.NO_OP, d6.action)

        // 6. A brand-new host switch arriving mid-animate-out cancels exit and reuses view_2 cleanly
        val sw2 = sw1.copy(targetHostId = "srv_c", targetHostName = "Ubuntu", seq = 2L)
        val d7 = lifecycle.evaluateUpdate(act1, ownerAlive = true, state = sw2, isDark = true, isEnglish = false)
        assertEquals(com.nexusai.app.ui.components.HostSwitchOverlayLifecycle.UpdateAction.REUSE_AND_CANCEL_EXIT, d7.action)
        assertTrue(d7.isNewSwitch)
        assertFalse(lifecycle.isAnimatingOut)
        assertEquals("view_2", lifecycle.activeView)

        // 7. Activity change or destroyed owner cleanly drains all tracked windows
        val d8 = lifecycle.evaluateUpdate(act2, ownerAlive = false, state = sw2, isDark = true, isEnglish = false)
        assertEquals(com.nexusai.app.ui.components.HostSwitchOverlayLifecycle.UpdateAction.DISMISS_IMMEDIATELY, d8.action)
        assertEquals(listOf("view_2"), lifecycle.drainAllForImmediateDismiss())
        assertEquals(0, lifecycle.liveViewCount)

        // 8. External detach callback cleans state cleanly
        lifecycle.onAttachedToWindowManager(act2, "view_3", sw2, isDark = true, isEnglish = false)
        assertTrue(lifecycle.onViewDetachedExternally("view_3"))
        assertNull(lifecycle.activeView)
        assertEquals(0, lifecycle.liveViewCount)
    }

    @Test
    fun hostSwitchSyncDeltaBatchAndWatchdogCompleteCleanly() {
        val origDevices = AppStore.connectedDevices.toList()
        try {
            MiloRemoteClient.clearInMemorySessionForTests()
            AppStore.installRemoteSyncListener()
            AppStore.clearHostSwitchProgressForTests()

            // Invalid direct URL must immediately return false instead of hanging
            assertFalse(MiloRemoteClient.connectDirect(""))
            assertFalse(MiloRemoteClient.connectDirect("   "))

            // 1. Omitted "deltas" field on sync.delta_batch must complete host switch cleanly
            AppStore.hostSwitchProgress = com.nexusai.app.state.HostSwitchProgress(
                active = true,
                targetHostId = "srv_batch_test",
                targetHostName = "TestHost",
                phase = com.nexusai.app.state.HostSwitchPhase.SYNCING,
                progress = 64,
                detail = "正在同步 TestHost 工作区…",
                isInstantHotSwap = true,
                seq = 77L,
            )
            MiloRemoteClient.applySyncEnvelope(
                JSONObject().apply {
                    put("type", "sync.delta_batch")
                    put("ok", true)
                },
            )
            assertEquals(com.nexusai.app.state.HostSwitchPhase.DONE, AppStore.hostSwitchProgress.phase)
            assertEquals(100, AppStore.hostSwitchProgress.progress)

            // 2. Explicit empty "deltas":[] on sync.delta_batch must also complete host switch cleanly
            AppStore.hostSwitchProgress = com.nexusai.app.state.HostSwitchProgress(
                active = true,
                targetHostId = "srv_batch_test",
                targetHostName = "TestHost",
                phase = com.nexusai.app.state.HostSwitchPhase.CONNECTING,
                progress = 20,
                detail = "正在连接 TestHost…",
                isInstantHotSwap = false,
                seq = 78L,
            )
            MiloRemoteClient.applySyncEnvelope(
                JSONObject().apply {
                    put("type", "sync.delta_batch")
                    put("ok", true)
                    put("deltas", org.json.JSONArray())
                },
            )
            assertEquals(com.nexusai.app.state.HostSwitchPhase.DONE, AppStore.hostSwitchProgress.phase)
            assertEquals(100, AppStore.hostSwitchProgress.progress)

            // 3. Stale watchdog helper only dismisses matching seq
            AppStore.dismissStaleHostSwitchIfNeeded(999L)
            assertTrue("Mismatched seq must not dismiss active progress", AppStore.hostSwitchProgress.active)
            AppStore.dismissStaleHostSwitchIfNeeded(78L)
            assertFalse("Matching seq must clear stale progress to IDLE", AppStore.hostSwitchProgress.active)
            assertEquals(com.nexusai.app.state.HostSwitchPhase.IDLE, AppStore.hostSwitchProgress.phase)
        } finally {
            AppStore.clearHostSwitchProgressForTests()
            MiloRemoteClient.clearInMemorySessionForTests()
            AppStore.connectedDevices.apply { clear(); addAll(origDevices) }
        }
    }

    @Test
    fun applyRemoteSnapshotHostSwitchClearsStaleProviderConfigsAndArtworks() {
        val origConfigs = AppStore.providerConfigs
        val origArtworks = AppStore.studioArtworks.toList()
        val origProjects = AppStore.projects.toList()
        val origTasks = AppStore.scheduledTasks.toList()
        val origConnected = AppStore.isRemoteConnected
        try {
            AppStore.resetLoadedWorkspaceServerIdForTests()
            val snapA = com.nexusai.app.runtime.WireSnapshotPayload(
                rev = 0L,
                stateHash = "hash_a_1",
                serverId = "srv_android_host_a",
                hostName = "Host-A",
                endpoints = emptyList(),
                projects = origProjects,
                sessions = emptyList(),
                bots = emptyList(),
                botConversations = emptyList(),
                scheduledTasks = origTasks,
                providerSubscriptions = emptyList(),
                modelCatalog = emptyList(),
                quota = null,
                connectedHosts = emptyList(),
                hostEndpoints = emptyMap(),
                settings = null,
                plugins = null,
                studioArtworks = listOf(
                    com.nexusai.app.model.StudioArtwork(
                        id = "art_host_a",
                        prompt = "host a art",
                        style = "editorial",
                        ratio = "1:1",
                        fileName = "a.png",
                        downloadPath = "/v1/attachments/a.png",
                        localPath = "/tmp/a.png",
                    ),
                ),
                providerConfigs = mapOf(
                    "OpenAI" to com.nexusai.app.model.ProviderUserConfig(
                        provider = "OpenAI",
                        baseUrl = "https://host-a.example/v1",
                        defaultModel = "gpt-5",
                        customModels = listOf("gpt-5"),
                        hasApiKey = true,
                    ),
                ),
            )
            AppStore.applyRemoteSnapshot(snapA)
            assertEquals("https://host-a.example/v1", AppStore.providerConfigs["OpenAI"]?.baseUrl)
            assertEquals(1, AppStore.studioArtworks.size)

            // Switch to a different host with no provider configs and null artworks
            val snapB = snapA.copy(
                serverId = "srv_android_host_b",
                providerConfigs = emptyMap(),
                studioArtworks = null,
            )
            AppStore.applyRemoteSnapshot(snapB)
            assertTrue("Switching hosts must not retain previous host providerConfigs", AppStore.providerConfigs.isEmpty())
            assertTrue("Switching hosts must clear previous host studioArtworks when null", AppStore.studioArtworks.isEmpty())
        } finally {
            AppStore.resetLoadedWorkspaceServerIdForTests()
            AppStore.isRemoteConnected = origConnected
            AppStore.projects.apply { clear(); addAll(origProjects) }
            AppStore.scheduledTasks.apply { clear(); addAll(origTasks) }
            AppStore.providerConfigs = origConfigs
            AppStore.studioArtworks.apply { clear(); addAll(origArtworks) }
        }
    }

    @Test
    fun connectionToastsSilentOnConnectSingleFailureNoticeAndStreamNotifDedup() {
        val origConnected = AppStore.isRemoteConnected
        val origDevices = AppStore.connectedDevices.toList()
        val origForeground = AppStore.isAppInForeground
        try {
            AppStore.resetConnectionFailureNoticeStateForTests()
            AppStore.disconnectToastGraceMs = 0L
            AppStore.setAppForeground(true)
            AppStore.connectedDevices.apply {
                clear()
                add(
                    ConnectedDevice(
                        id = "srv_mac_test",
                        name = "Studio Mac",
                        platform = "macOS",
                        statusLabel = "离线",
                        isCurrent = true,
                        osKind = HostOsKind.MACOS,
                    ),
                )
            }

            // 1. Connecting & repeated route upgrades must emit ZERO "已连接" toasts
            AppStore.handleRemoteConnectionStateChange(true, "ws://relay/ws", "srv_mac_test", 120L, hasPairedHostsOverride = true)
            AppStore.handleRemoteConnectionStateChange(true, "ws://192.168.1.9:8787/ws", "srv_mac_test", 3L, hasPairedHostsOverride = true)
            assertNull("Connected transitions must stay silent without '已连接' toast", AppStore.consumeLastToastMessage())

            // 2. Auto-connect failure with paired host emits ONE concise failure toast, no retry spam
            AppStore.isRemoteConnected = false
            AppStore.handleAutoConnectFailure("Studio Mac", hasPairedHostsOverride = true)
            val firstFail = AppStore.consumeLastToastMessage()
            assertNotNull("Failed auto-connect with paired host must show a warning toast", firstFail)
            assertTrue(
                "Unexpected failure toast: $firstFail",
                firstFail!!.contains("未连接到「Studio Mac」") || firstFail.contains("Not connected to \"Studio Mac\""),
            )

            AppStore.handleAutoConnectFailure("Studio Mac", hasPairedHostsOverride = true)
            assertNull("Repeated retry failures in the same disconnect episode must not spam", AppStore.consumeLastToastMessage())

            // 3. Reopening from background resets latch so one new failure notice can appear if still offline
            AppStore.setAppForeground(false)
            AppStore.setAppForeground(true)
            AppStore.handleAutoConnectFailure("Studio Mac", hasPairedHostsOverride = true)
            assertNotNull("Returning to foreground while still offline should notify once", AppStore.consumeLastToastMessage())

            // 4. Reconnecting resets latch silently
            AppStore.handleRemoteConnectionStateChange(true, "ws://192.168.1.9:8787/ws", "srv_mac_test", 2L, hasPairedHostsOverride = true)
            assertNull("Reconnecting must stay silent", AppStore.consumeLastToastMessage())

            // 5. Unpaired clients stay silent on failure
            AppStore.isRemoteConnected = false
            AppStore.handleAutoConnectFailure("Studio Mac", hasPairedHostsOverride = false)
            assertNull("Unpaired clients must never show disconnect failure toast", AppStore.consumeLastToastMessage())

            // 6. MiloStreamService notification dedup suppresses redundant updates with identical state/host
            assertTrue(
                MiloStreamService.shouldDispatchStreamNotificationUpdate(
                    isActive = false,
                    lastConnected = null,
                    lastHostLabel = null,
                    nextConnected = true,
                    nextHostLabel = "Studio Mac",
                ),
            )
            assertFalse(
                "Unchanged active stream notification state must be deduplicated",
                MiloStreamService.shouldDispatchStreamNotificationUpdate(
                    isActive = true,
                    lastConnected = true,
                    lastHostLabel = "Studio Mac",
                    nextConnected = true,
                    nextHostLabel = " Studio Mac ",
                ),
            )
            assertTrue(
                "Host rename or disconnect change must still update stream notification",
                MiloStreamService.shouldDispatchStreamNotificationUpdate(
                    isActive = true,
                    lastConnected = true,
                    lastHostLabel = "Studio Mac",
                    nextConnected = true,
                    nextHostLabel = "Linux Box",
                ),
            )
        } finally {
            AppStore.resetConnectionFailureNoticeStateForTests()
            AppStore.setAppForeground(origForeground)
            AppStore.isRemoteConnected = origConnected
            AppStore.connectedDevices.apply {
                clear()
                addAll(origDevices)
            }
        }
    }

    @Test
    fun tailscaleIpv6MagicDnsShortNameAndFullWidthAddressNormalization() {
        assertEquals("ws://100.88.1.2:8787/ws", MiloHostDiscovery.normalizeWSUrl("100.88.1.2：8787"))
        assertEquals("ws://macbook.tail99.ts.net:8787/ws", MiloHostDiscovery.normalizeWSUrl("macbook。tail99。ts。net"))
        assertEquals("ws://[fd7a:115c:a1e0::1234]:8787/ws", MiloHostDiscovery.normalizeWSUrl("fd7a:115c:a1e0::1234"))
        assertEquals("ws://[fd7a:115c:a1e0::1234]:8787/ws", MiloHostDiscovery.normalizeWSUrl("［fd7a:115c:a1e0::1234］：8787"))
        assertEquals("ws://macbook-pro:8787/ws", MiloHostDiscovery.normalizeWSUrl("macbook-pro"))
        assertEquals("ws://100.88.1.2:8787/ws", MiloHostDiscovery.normalizeWSUrl("http://100.88.1.2"))
        assertEquals("wss://demo.trycloudflare.com/ws", MiloHostDiscovery.normalizeWSUrl("https://demo.trycloudflare.com"))
        assertNull(MiloHostDiscovery.normalizeWSUrl("9787111213826"))

        assertTrue(MiloHostDiscovery.isTailscaleHost("100.64.1.1"))
        assertTrue(MiloHostDiscovery.isTailscaleHost("[fd7a:115c:a1e0::55]"))
        assertFalse(MiloHostDiscovery.isTailscaleHost("100.63.255.1"))
        assertFalse(MiloHostDiscovery.isTailscaleHost("100.128.0.1"))

        assertTrue(MiloHostDiscovery.isPrivateOrLocalHost("macbook-pro"))
        assertTrue(MiloHostDiscovery.isPrivateOrLocalHost("fd7a:115c:a1e0::55"))
        assertFalse("DNS hostnames starting with fd/fc must NOT match IPv6 ULA prefix", MiloHostDiscovery.isPrivateOrLocalHost("fdroid.org"))
        assertFalse("DNS hostnames starting with fd/fc must NOT match IPv6 ULA prefix", MiloHostDiscovery.isPrivateOrLocalHost("fc2.com"))

        assertEquals(TransportKind.TAILSCALE, MiloHostDiscovery.classifyTransport("ws://[fd7a:115c:a1e0::55]:8787/ws"))
        assertEquals(TransportKind.TAILSCALE, MiloHostDiscovery.classifyTransport("ws://100.100.2.3:8787/ws"))
        assertEquals(TransportKind.TAILSCALE, MiloHostDiscovery.classifyTransport("100.124.216.68:8787"))
        assertEquals(TransportKind.TAILSCALE, MiloHostDiscovery.classifyTransport("ws://macbook-pro:8787/ws"))
    }
}
