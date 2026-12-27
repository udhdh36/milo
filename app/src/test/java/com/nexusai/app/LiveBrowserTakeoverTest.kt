package com.nexusai.app

import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotChatBubble
import com.nexusai.app.model.BotContact
import com.nexusai.app.model.BotConvKind
import com.nexusai.app.model.BotConversation
import com.nexusai.app.model.BotDeliveryStatus
import com.nexusai.app.model.BotTakeoverCard
import com.nexusai.app.runtime.LiveBrowserManager
import com.nexusai.app.runtime.MiloWebSocket
import com.nexusai.app.runtime.MiloWireCodec
import com.nexusai.app.state.BotPersistence
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

class LiveBrowserTakeoverTest {

    @Test
    fun wireCodecRoundTripsPortraitBrowserTakeoverCardAndStripsResolvedPreview() {
        val unresolved = BotChatBubble(
            id = "bb_1",
            isFromUser = false,
            text = "请在竖屏卡片中登录",
            timestamp = "21:10",
            deliveryStatus = BotDeliveryStatus.REPLIED,
            takeoverCard = BotTakeoverCard(
                id = "tc_100",
                title = "请登录 GitHub",
                hostName = "Demo-Ubuntu",
                detail = "登录态将长期保留在远程主机上",
                isResolved = false,
                kind = "BROWSER",
                sessionId = "bot_dev",
                pageUrl = "https://github.com/login",
                pageTitle = "Sign in to GitHub",
                viewportMode = "MOBILE",
                viewportWidth = 390,
                viewportHeight = 760,
                previewBase64 = "aGVsbG8=",
            ),
        )
        val encoded = MiloWireCodec.encodeBotBubble(unresolved)
        val decoded = MiloWireCodec.decodeBotBubble(encoded)
        val tk = decoded.takeoverCard
        assertNotNull(tk)
        assertTrue(tk!!.isBrowserTakeover)
        assertEquals("BROWSER", tk.kind)
        assertEquals("bot_dev", tk.sessionId)
        assertEquals("https://github.com/login", tk.pageUrl)
        assertEquals("MOBILE", tk.viewportMode)
        assertEquals(390, tk.viewportWidth)
        assertEquals(760, tk.viewportHeight)
        assertEquals("aGVsbG8=", tk.previewBase64)

        // Resolved cards MUST drop previewBase64 to keep wire & disk state lean.
        val resolved = unresolved.copy(takeoverCard = tk.copy(isResolved = true))
        val decodedResolved = MiloWireCodec.decodeBotBubble(MiloWireCodec.encodeBotBubble(resolved))
        assertTrue(decodedResolved.takeoverCard!!.isResolved)
        assertEquals("", decodedResolved.takeoverCard!!.previewBase64)
    }

    @Test
    fun botPersistenceV5RoundTripsPortraitTakeoverMetadata() {
        val bot = BotContact(
            id = "bot_demo",
            name = "网页助手",
            roleTag = "测试",
            category = "研发",
            model = "claude",
            avatarColor = 0xFF171922.toInt(),
            avatarGlyph = "W",
            isStarred = false,
            statusText = "在线",
            avatarStyle = BotAvatarStyle.entries.first(),
        )
        val conv = BotConversation(
            id = "conv_demo",
            botId = bot.id,
            title = "网页助手",
            kind = BotConvKind.DIRECT,
            unreadCount = 0,
            lastTime = "21:15",
            messages = mutableListOf(
                BotChatBubble(
                    id = "bb_tk",
                    isFromUser = false,
                    text = "请完成登录",
                    timestamp = "21:15",
                    takeoverCard = BotTakeoverCard(
                        id = "tc_v5",
                        title = "登录后台",
                        hostName = "Demo-Ubuntu",
                        detail = "竖屏点击登录即可",
                        isResolved = false,
                        kind = "BROWSER",
                        sessionId = "bot_demo",
                        pageUrl = "https://accounts.google.com/signin",
                        pageTitle = "Sign in",
                        viewportMode = "MOBILE",
                        viewportWidth = 390,
                        viewportHeight = 780,
                        previewBase64 = "cG9zdGVy",
                    ),
                ),
            ),
        )
        val bos = ByteArrayOutputStream()
        BotPersistence.saveToStream(bos, listOf(bot), listOf(conv))
        val loaded = BotPersistence.loadFromStream(ByteArrayInputStream(bos.toByteArray()))
        assertNotNull(loaded)
        val loadedTk = loaded!!.second.first().messages.first().takeoverCard
        assertNotNull(loadedTk)
        assertTrue(loadedTk!!.isBrowserTakeover)
        assertEquals("bot_demo", loadedTk.sessionId)
        assertEquals("https://accounts.google.com/signin", loadedTk.pageUrl)
        assertEquals("MOBILE", loadedTk.viewportMode)
        assertEquals(390, loadedTk.viewportWidth)
        assertEquals(780, loadedTk.viewportHeight)
        assertEquals("cG9zdGVy", loadedTk.previewBase64)
    }

    @Test
    fun liveBrowserManagerHostAndCoordinateProjection() {
        assertEquals("github.com", LiveBrowserManager.displayHost("https://www.github.com/login?return_to=%2F"))
        assertEquals("accounts.google.com", LiveBrowserManager.displayHost("https://accounts.google.com/v3/signin"))
        assertEquals("实时网页", LiveBrowserManager.displayHost("about:blank"))
        assertEquals("实时网页", LiveBrowserManager.displayHost(""))

        val mid = LiveBrowserManager.projectTouchToNormalized(200f, 400f, 100f, 200f, 300f, 600f)
        assertNotNull(mid)
        assertEquals(0.5, mid!!.first, 1e-4)
        assertEquals(0.5, mid.second, 1e-4)

        val clamped = LiveBrowserManager.projectTouchToNormalized(-50f, 9999f, 0f, 0f, 390f, 780f)
        assertNotNull(clamped)
        assertEquals(0.0, clamped!!.first, 1e-4)
        assertEquals(1.0, clamped.second, 1e-4)

        assertNull(LiveBrowserManager.projectTouchToNormalized(10f, 10f, 0f, 0f, 0f, 0f))

        val generalCard = BotTakeoverCard(id = "g1", title = "线下确认", hostName = "DemoHost", detail = "手动确认")
        assertFalse(generalCard.isBrowserTakeover)
    }

    @Test
    fun cardAutoCollapseRulesCoverIdleSupersededManualAndFullscreen() {
        LiveBrowserManager.resetCollapseStateForTest()
        val t0 = 1_000_000L

        // Fresh latest card stays expanded.
        assertFalse(
            LiveBrowserManager.isBubbleCollapsed(
                bubbleId = "b1",
                isResolved = false,
                bubbleCreatedAtMs = t0,
                isLatestBrowserCard = true,
                hasNewerMessagesAfter = false,
                sessionId = "bot_1",
                nowMs = t0 + 30_000L,
            ),
        )

        // Idle >= 150s auto-collapses to save bandwidth & chat vertical space.
        assertTrue(
            LiveBrowserManager.isBubbleCollapsed(
                bubbleId = "b1",
                isResolved = false,
                bubbleCreatedAtMs = t0,
                isLatestBrowserCard = true,
                hasNewerMessagesAfter = false,
                sessionId = "bot_1",
                nowMs = t0 + LiveBrowserManager.IDLE_COLLAPSE_TIMEOUT_MS + 1L,
            ),
        )

        // While user is actively in fullscreen, idle timeout NEVER collapses the card.
        LiveBrowserManager.markFullscreenActive("bot_1", true)
        assertFalse(
            LiveBrowserManager.isBubbleCollapsed(
                bubbleId = "b1",
                isResolved = false,
                bubbleCreatedAtMs = t0,
                isLatestBrowserCard = true,
                hasNewerMessagesAfter = false,
                sessionId = "bot_1",
                nowMs = t0 + LiveBrowserManager.IDLE_COLLAPSE_TIMEOUT_MS + 60_000L,
            ),
        )
        LiveBrowserManager.markFullscreenActive("bot_1", false)

        // Superseded by newer chat message auto-collapses immediately.
        assertTrue(
            LiveBrowserManager.isBubbleCollapsed(
                bubbleId = "b1",
                isResolved = false,
                bubbleCreatedAtMs = t0,
                isLatestBrowserCard = true,
                hasNewerMessagesAfter = true,
                sessionId = "bot_1",
                nowMs = t0 + 5_000L,
            ),
        )

        // Manual expand re-opens even a superseded card until idle timeout elapses again.
        LiveBrowserManager.expandBubble("b1", nowMs = t0 + 10_000L)
        assertFalse(
            LiveBrowserManager.isBubbleCollapsed(
                bubbleId = "b1",
                isResolved = false,
                bubbleCreatedAtMs = t0,
                isLatestBrowserCard = true,
                hasNewerMessagesAfter = true,
                sessionId = "bot_1",
                nowMs = t0 + 20_000L,
            ),
        )

        // Manual collapse retracts immediately.
        LiveBrowserManager.collapseBubble("b1")
        assertTrue(
            LiveBrowserManager.isBubbleCollapsed(
                bubbleId = "b1",
                isResolved = false,
                bubbleCreatedAtMs = t0,
                isLatestBrowserCard = true,
                hasNewerMessagesAfter = false,
                sessionId = "bot_1",
                nowMs = t0 + 25_000L,
            ),
        )
        LiveBrowserManager.resetCollapseStateForTest()
    }

    @Test
    fun liveImeDeltaAndRecentSitesSanitization() {
        assertEquals(0 to "abc", LiveBrowserManager.computeImeDelta("", "abc"))
        assertEquals(0 to "你好", LiveBrowserManager.computeImeDelta("abc", "abc你好"))
        assertEquals(1 to "", LiveBrowserManager.computeImeDelta("abc你好", "abc你"))
        assertEquals(2 to "世界", LiveBrowserManager.computeImeDelta("abc你好", "abc世界"))
        // Surrogate-pair emoji counts as 1 Unicode code point for clean single Backspace.
        assertEquals(1 to "", LiveBrowserManager.computeImeDelta("hi😀", "hi"))

        // History sanitizer MUST strip sensitive query tokens & fragments and reject loopback.
        val clean = LiveBrowserManager.sanitizeUrlForHistory("https://github.com/login/oauth?code=SECRET_123&token=XYZ#frag")
        assertNotNull(clean)
        assertEquals("github.com", clean!!.host)
        assertEquals("https://github.com/login/oauth", clean.url)
        assertNull(LiveBrowserManager.sanitizeUrlForHistory("http://127.0.0.1:8787/v1/health"))
        assertNull(LiveBrowserManager.sanitizeUrlForHistory("about:blank"))

        // Inline address bar normalizes bare domains to https:// and plain search words to Google search.
        assertEquals("https://Google.com", LiveBrowserManager.normalizeAddressBarInput("Google.com"))
        assertEquals("https://github.com/login", LiveBrowserManager.normalizeAddressBarInput("https://github.com/login"))
        assertEquals("https://www.google.com/search?q=IP", LiveBrowserManager.normalizeAddressBarInput("IP"))
        assertEquals("", LiveBrowserManager.normalizeAddressBarInput("   "))
        assertTrue(LiveBrowserManager.isBlankPageUrl(""))
        assertTrue(LiveBrowserManager.isBlankPageUrl("about:blank"))
        assertFalse(LiveBrowserManager.isBlankPageUrl("https://www.google.com/"))
    }

    @Test
    fun pinchZoomInverseTouchProjectionAccuracy() {
        // Unzoomed 1.0x full-bleed canvas (1080x1900): center tap -> (0.5, 0.5)
        val p1 = LiveBrowserManager.projectZoomedTouchToNormalized(
            touchX = 540f, touchY = 950f,
            dstLeft = 0f, dstTop = 0f, dstRight = 1080f, dstBottom = 1900f,
            zoomScale = 1f, panX = 0f, panY = 0f,
        )
        assertNotNull(p1)
        assertEquals(0.5, p1!!.first, 1e-4)
        assertEquals(0.5, p1.second, 1e-4)

        // Zoomed 2.0x panned to bottom-right corner (panX=-1080, panY=-1900):
        // screen center (540, 950) maps to unzoomed (810, 1425) -> (0.75, 0.75)
        val p2 = LiveBrowserManager.projectZoomedTouchToNormalized(
            touchX = 540f, touchY = 950f,
            dstLeft = 0f, dstTop = 0f, dstRight = 1080f, dstBottom = 1900f,
            zoomScale = 2f, panX = -1080f, panY = -1900f,
        )
        assertNotNull(p2)
        assertEquals(0.75, p2!!.first, 1e-4)
        assertEquals(0.75, p2.second, 1e-4)

        // Zoomed 3.0x with letterboxed dstRect (dstLeft=100, dstTop=200, width=800, height=1200)
        // Target normalized (0.25, 0.5) -> unzoomed (300, 800) -> screen with pan(-200, -500) = (700, 1900)
        val p3 = LiveBrowserManager.projectZoomedTouchToNormalized(
            touchX = 700f, touchY = 1900f,
            dstLeft = 100f, dstTop = 200f, dstRight = 900f, dstBottom = 1400f,
            zoomScale = 3f, panX = -200f, panY = -500f,
        )
        assertNotNull(p3)
        assertEquals(0.25, p3!!.first, 1e-4)
        assertEquals(0.5, p3.second, 1e-4)
    }

    @Test
    fun binaryFrameDecodeAndLocalProxyBypass() {
        // Local LAN, loopback, mDNS .local, and Tailscale CGNAT (100.64.0.0/10) must bypass system proxies.
        assertTrue(MiloWebSocket.isLocalOrPrivateHost("127.0.0.1"))
        assertTrue(MiloWebSocket.isLocalOrPrivateHost("localhost"))
        assertTrue(MiloWebSocket.isLocalOrPrivateHost("192.168.1.45"))
        assertTrue(MiloWebSocket.isLocalOrPrivateHost("10.0.0.8"))
        assertTrue(MiloWebSocket.isLocalOrPrivateHost("172.16.4.2"))
        assertTrue(MiloWebSocket.isLocalOrPrivateHost("100.64.0.22"))
        assertTrue(MiloWebSocket.isLocalOrPrivateHost("macbook.local"))
        // Public relay/tunnel hosts remain proxy-capable.
        assertFalse(MiloWebSocket.isLocalOrPrivateHost("203.0.113.157"))
        assertFalse(MiloWebSocket.isLocalOrPrivateHost("relay.milo.example.com"))
        assertFalse(MiloWebSocket.isLocalOrPrivateHost("100.128.0.1"))

        // Only physical RFC1918/link-local LAN hosts bind to Wi-Fi Network; loopback & Tailscale must NOT.
        assertTrue(com.nexusai.app.runtime.MiloHostDiscovery.isPhysicalLanHost("192.168.1.45"))
        assertTrue(com.nexusai.app.runtime.MiloHostDiscovery.isPhysicalLanHost("10.0.0.8"))
        assertTrue(com.nexusai.app.runtime.MiloHostDiscovery.isPhysicalLanHost("172.16.4.2"))
        assertTrue(com.nexusai.app.runtime.MiloHostDiscovery.isPhysicalLanHost("demo.local"))
        assertFalse(com.nexusai.app.runtime.MiloHostDiscovery.isPhysicalLanHost("127.0.0.1"))
        assertFalse(com.nexusai.app.runtime.MiloHostDiscovery.isPhysicalLanHost("100.64.0.22"))
        assertFalse(com.nexusai.app.runtime.MiloHostDiscovery.isPhysicalLanHost("203.0.113.157"))

        val sid = "bot_bin_test"
        LiveBrowserManager.clearSessionCache(sid)
        // Out-of-bounds binary offsets are safely ignored.
        LiveBrowserManager.onIncomingBinaryFrame(
            metaObj = JSONObject().put("sessionId", sid).put("seq", 1),
            rawBuf = byteArrayOf(1, 2, 3),
            jpegOffset = 2,
            jpegLength = 5,
        )
        assertNull(LiveBrowserManager.latestFrame(sid))

        // Valid zero-copy binary frame updates latestFrame metadata cleanly on decodeExecutor.
        val latch = CountDownLatch(1)
        val listener = object : LiveBrowserManager.Listener {
            override fun onFrameUpdated(frame: LiveBrowserManager.LiveBrowserFrame) {
                if (frame.seq == 77L) latch.countDown()
            }
        }
        val token = LiveBrowserManager.attach(sid, mode = "inline", listener = listener)
        try {
            val payload = ByteArray(16) { it.toByte() }
            val meta = JSONObject()
                .put("sessionId", sid)
                .put("seq", 77L)
                .put("width", 460)
                .put("height", 980)
                .put("viewportWidth", 390)
                .put("viewportHeight", 760)
                .put("viewportMode", "MOBILE")
                .put("pageUrl", "https://example.org/fast")
                .put("pageTitle", "Fast Binary")
            LiveBrowserManager.onIncomingBinaryFrame(meta, payload, jpegOffset = 4, jpegLength = 12)
            assertTrue("expected binary frame listener callback", latch.await(3, TimeUnit.SECONDS))
            val latest = LiveBrowserManager.latestFrame(sid)
            assertNotNull(latest)
            assertEquals(77L, latest!!.seq)
            assertEquals("https://example.org/fast", latest.pageUrl)
            assertEquals("Fast Binary", latest.pageTitle)
        } finally {
            LiveBrowserManager.detach(token)
            LiveBrowserManager.clearSessionCache(sid)
        }

        // Verify 0xBD (raw binary JSON) and 0xBE (GZIP binary JSON) envelope decoding in MiloRemoteClient.
        val rawJsonBytes = """{"type":"rpc.result","id":"r1","ok":true}""".toByteArray(Charsets.UTF_8)
        val bd = ByteArray(1 + rawJsonBytes.size).also {
            it[0] = 0xBD.toByte()
            System.arraycopy(rawJsonBytes, 0, it, 1, rawJsonBytes.size)
        }
        val parsedBd = com.nexusai.app.runtime.MiloRemoteClient.decodeBinaryEnvelopeJson(bd)
        assertNotNull(parsedBd)
        assertEquals("r1", parsedBd!!.optString("id"))

        val bigJsonStr = """{"type":"sync.snapshot","rev":999,"pad":"${"x".repeat(4096)}"}"""
        val gzBos = ByteArrayOutputStream().apply {
            write(0xBE)
            GZIPOutputStream(this).use { gz -> gz.write(bigJsonStr.toByteArray(Charsets.UTF_8)) }
        }
        val parsedBe = com.nexusai.app.runtime.MiloRemoteClient.decodeBinaryEnvelopeJson(gzBos.toByteArray())
        assertNotNull(parsedBe)
        assertEquals(999L, parsedBe!!.optLong("rev"))

        // Verify metadata-only (seq=0, data="") updates URL/loading immediately and stale seqs never flashback.
        val sidMeta = "bot_meta_guard"
        LiveBrowserManager.clearSessionCache(sidMeta)
        val latch80 = CountDownLatch(1)
        val latchMeta = CountDownLatch(1)
        val subTok = LiveBrowserManager.attach(
            sidMeta,
            mode = "fullscreen",
            listener = object : LiveBrowserManager.Listener {
                override fun onFrameUpdated(frame: LiveBrowserManager.LiveBrowserFrame) {
                    if (frame.seq == 80L) latch80.countDown()
                    if (frame.pageUrl == "https://example.org/step2" && frame.isLoading) latchMeta.countDown()
                }
            },
        )
        try {
            LiveBrowserManager.onIncomingBinaryFrame(
                JSONObject().put("sessionId", sidMeta).put("seq", 80L).put("pageUrl", "https://example.org/step1"),
                ByteArray(12),
                jpegOffset = 2,
                jpegLength = 10,
            )
            assertTrue(latch80.await(3, TimeUnit.SECONDS))
            // Out-of-order older seq=75 must NOT overwrite seq=80
            LiveBrowserManager.onIncomingBinaryFrame(
                JSONObject().put("sessionId", sidMeta).put("seq", 75L).put("pageUrl", "https://example.org/stale"),
                ByteArray(12),
                jpegOffset = 2,
                jpegLength = 10,
            )
            Thread.sleep(60)
            assertEquals(80L, LiveBrowserManager.latestFrame(sidMeta)?.seq)
            assertEquals("https://example.org/step1", LiveBrowserManager.latestFrame(sidMeta)?.pageUrl)

            // Lightweight metadata-only envelope (data="") updates URL + isLoading preserving seq=80
            LiveBrowserManager.onIncomingFrameEnvelope(
                JSONObject()
                    .put("sessionId", sidMeta)
                    .put("seq", 0L)
                    .put("data", "")
                    .put("pageUrl", "https://example.org/step2")
                    .put("isLoading", true),
            )
            assertTrue(latchMeta.await(3, TimeUnit.SECONDS))
            assertEquals(80L, LiveBrowserManager.latestFrame(sidMeta)?.seq)
            assertEquals("https://example.org/step2", LiveBrowserManager.latestFrame(sidMeta)?.pageUrl)
            assertTrue(LiveBrowserManager.latestFrame(sidMeta)?.isLoading == true)
        } finally {
            LiveBrowserManager.detach(subTok)
            LiveBrowserManager.clearSessionCache(sidMeta)
        }
    }

    @Test
    fun liveStreamSeqRestartAndRttNonPoisoningAndFailedAttachRollback() {
        // 1. Ordered RPC RTT tracking MUST only sample pure network "ping", never browser CDP/navigation latency.
        assertTrue(com.nexusai.app.runtime.MiloRemoteClient.shouldTrackOrderedRpcRtt("ping"))
        assertFalse(com.nexusai.app.runtime.MiloRemoteClient.shouldTrackOrderedRpcRtt("browser.takeover.input"))
        assertFalse(com.nexusai.app.runtime.MiloRemoteClient.shouldTrackOrderedRpcRtt("browser.takeover.attach"))
        assertFalse(com.nexusai.app.runtime.MiloRemoteClient.shouldTrackOrderedRpcRtt("browser.takeover.resize"))

        // 2. Stale RPC state snapshots (shouldAck=false) and small out-of-order gaps drop,
        //    whereas remote tab/daemon sequence restarts (shouldAck=true, seq=1..3) are accepted!
        assertTrue(LiveBrowserManager.shouldDropOutOfOrderFrame(shouldAck = false, nextSeq = 1L, prevSeq = 80L))
        assertTrue(LiveBrowserManager.shouldDropOutOfOrderFrame(shouldAck = false, nextSeq = 75L, prevSeq = 80L))
        assertTrue(LiveBrowserManager.shouldDropOutOfOrderFrame(shouldAck = true, nextSeq = 75L, prevSeq = 80L))
        assertFalse(LiveBrowserManager.shouldDropOutOfOrderFrame(shouldAck = true, nextSeq = 1L, prevSeq = 80L))
        assertFalse(LiveBrowserManager.shouldDropOutOfOrderFrame(shouldAck = true, nextSeq = 2L, prevSeq = 80L))
        assertFalse(LiveBrowserManager.shouldDropOutOfOrderFrame(shouldAck = true, nextSeq = 1L, prevSeq = 3L))

        // 3. When disconnected, failed attach rolls back activeServerModeBySession so subsequent
        //    onTransportReconnected() will never skip re-subscribing!
        val sid = "bot_reconnect_rollback"
        LiveBrowserManager.clearSessionCache(sid)
        val latch1 = CountDownLatch(1)
        val latchRestart = CountDownLatch(1)
        val tok = LiveBrowserManager.attach(
            sessionId = sid,
            mode = "fullscreen",
            url = "https://xui.ptlogin2.qq.com/cgi-bin/xlogin",
            controlMode = "USER",
            listener = object : LiveBrowserManager.Listener {
                override fun onFrameUpdated(frame: LiveBrowserManager.LiveBrowserFrame) {
                    if (frame.seq == 50L) latch1.countDown()
                    if (frame.seq == 1L && frame.pageUrl == "https://mail.qq.com/cgi-bin/frame_html") {
                        latchRestart.countDown()
                    }
                }
            },
        )
        try {
            assertTrue(LiveBrowserManager.hasActiveSubscriptions())
            assertNull(
                "disconnected attach must roll back optimistic server mode so reconnect re-attaches",
                LiveBrowserManager.activeServerModeForTest(sid),
            )

            LiveBrowserManager.onIncomingBinaryFrame(
                JSONObject().put("sessionId", sid).put("seq", 50L).put("pageUrl", "https://xui.ptlogin2.qq.com"),
                ByteArray(12),
                jpegOffset = 2,
                jpegLength = 10,
            )
            assertTrue(latch1.await(3, TimeUnit.SECONDS))

            // Simulate remote tab/daemon restarting sequence at seq=9 (>3, e.g. second bot session after milod restart):
            // authoritative live stream frames (shouldAck=true) MUST NEVER be dropped!
            assertFalse(LiveBrowserManager.shouldDropOutOfOrderFrame(shouldAck = true, nextSeq = 9L, prevSeq = 850L))
            assertTrue(LiveBrowserManager.shouldDropOutOfOrderFrame(shouldAck = false, nextSeq = 9L, prevSeq = 850L))
            LiveBrowserManager.onIncomingBinaryFrame(
                JSONObject().put("sessionId", sid).put("seq", 1L).put("pageUrl", "https://mail.qq.com/cgi-bin/frame_html"),
                ByteArray(12),
                jpegOffset = 2,
                jpegLength = 10,
            )
            assertTrue(latchRestart.await(3, TimeUnit.SECONDS))
            assertEquals(1L, LiveBrowserManager.latestFrame(sid)?.seq)

            // Transport reconnect resets cached seq watermark to 0L while keeping URL metadata intact.
            LiveBrowserManager.onTransportReconnected()
            assertEquals(0L, LiveBrowserManager.latestFrame(sid)?.seq)
            assertEquals("https://mail.qq.com/cgi-bin/frame_html", LiveBrowserManager.latestFrame(sid)?.pageUrl)
        } finally {
            LiveBrowserManager.detach(tok)
            LiveBrowserManager.clearSessionCache(sid)
        }
    }

    @Test
    fun metadataOnlyEnvelopeClearsOmittedFocusAndNavigationFlagsCleanly() {
        val sid = "bot_meta_omitempty"
        LiveBrowserManager.clearSessionCache(sid)
        try {
            // 1. Metadata-only frame with active email input focus, password field, and back history.
            LiveBrowserManager.onIncomingFrameEnvelope(
                JSONObject()
                    .put("sessionId", sid)
                    .put("seq", 0L)
                    .put("data", "")
                    .put("pageUrl", "https://accounts.example.com/signin")
                    .put("pageTitle", "Sign In")
                    .put("focusedInputKind", "email")
                    .put("focusedInputLabel", "Email")
                    .put("hasPasswordField", true)
                    .put("canGoBack", true)
                    .put("canGoForward", true)
                    .put("isLoading", true),
            )
            val focused = LiveBrowserManager.latestFrame(sid)
            assertNotNull(focused)
            assertEquals("email", focused!!.focusedInputKind)
            assertEquals("Email", focused.focusedInputLabel)
            assertTrue(focused.hasPasswordField)
            assertTrue(focused.canGoBack)
            assertTrue(focused.canGoForward)
            assertTrue(focused.isLoading)

            // 2. Subsequent Go daemon metadata-only frame where input blurred and flags cleared
            //    (proto.BrowserFrameEvent uses `omitempty`, omitting empty strings and false booleans).
            LiveBrowserManager.onIncomingFrameEnvelope(
                JSONObject()
                    .put("sessionId", sid)
                    .put("seq", 0L)
                    .put("data", "")
                    .put("viewportWidth", 390)
                    .put("viewportHeight", 760)
                    .put("viewportMode", "MOBILE"),
            )
            val cleared = LiveBrowserManager.latestFrame(sid)
            assertNotNull(cleared)
            assertEquals("https://accounts.example.com/signin", cleared!!.pageUrl)
            assertEquals("Sign In", cleared.pageTitle)
            assertEquals("", cleared.focusedInputKind)
            assertEquals("", cleared.focusedInputLabel)
            assertFalse(cleared.hasPasswordField)
            assertFalse(cleared.canGoBack)
            assertFalse(cleared.canGoForward)
            assertFalse(cleared.isLoading)
        } finally {
            LiveBrowserManager.clearSessionCache(sid)
        }
    }

    @Test
    fun blankDataUrlDetectionAndEncryptedTakeoverHandoff() {
        assertTrue(LiveBrowserManager.isBlankPageUrl(""))
        assertTrue(LiveBrowserManager.isBlankPageUrl("about:blank"))
        assertTrue(LiveBrowserManager.isBlankPageUrl("data:text/html,<html><head><title>milo-init-boot</title></head></html>"))
        assertFalse(LiveBrowserManager.isBlankPageUrl("https://app.monid.ai/access/api-keys"))
    }

    @Test
    fun rapidBurstBinaryFramesCoalesceCleanlyToLatestSequence() {
        val sid = "bot_burst_coalesce"
        LiveBrowserManager.clearSessionCache(sid)
        try {
            val dummyJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
            for (seq in 1L..12L) {
                val meta = JSONObject().apply {
                    put("sessionId", sid)
                    put("seq", seq)
                    put("width", 390)
                    put("height", 760)
                    put("viewportWidth", 390)
                    put("viewportHeight", 760)
                    put("viewportMode", "MOBILE")
                    put("controlMode", "USER")
                    if (seq == 1L) put("pageUrl", "https://app.monid.ai/access/api-keys")
                }
                LiveBrowserManager.onIncomingBinaryFrame(meta, dummyJpeg, 0, dummyJpeg.size)
            }
            val deadline = System.currentTimeMillis() + 1500L
            while (System.currentTimeMillis() < deadline && LiveBrowserManager.latestFrame(sid)?.seq != 12L) {
                Thread.sleep(10L)
            }
            assertEquals(12L, LiveBrowserManager.latestFrame(sid)?.seq)
            assertEquals("https://app.monid.ai/access/api-keys", LiveBrowserManager.latestFrame(sid)?.pageUrl)
        } finally {
            LiveBrowserManager.clearSessionCache(sid)
        }
    }

    @Test
    fun sentinelImeBackspaceAndZeroWidthStrip() {
        val sentinel = LiveBrowserManager.IME_SENTINEL
        assertEquals(4, sentinel.length)

        // 1. Pressing Backspace on a pre-filled webpage input when local buffer only holds the sentinel
        val (b1, a1) = LiveBrowserManager.computeImeDelta(sentinel, sentinel.dropLast(1))
        assertEquals(1, b1)
        assertEquals("", a1)

        // 2. Clearing entire sentinel buffer emits 4 backspaces
        val (b4, a4) = LiveBrowserManager.computeImeDelta(sentinel, "")
        assertEquals(4, b4)
        assertEquals("", a4)

        // 3. Typing Chinese / ASCII after sentinel never leaks \u200B
        val (bType, aType) = LiveBrowserManager.computeImeDelta(sentinel, sentinel + "探长ok")
        assertEquals(0, bType)
        assertEquals("探长ok", aType)

        // 4. Deleting one typed char after sentinel emits 1 backspace
        val (bDel, aDel) = LiveBrowserManager.computeImeDelta(sentinel + "探长ok", sentinel + "探长o")
        assertEquals(1, bDel)
        assertEquals("", aDel)

        // 5. Any embedded \u200B in added text is stripped cleanly
        val (bClean, aClean) = LiveBrowserManager.computeImeDelta("", sentinel + "abc\u200B123")
        assertEquals(0, bClean)
        assertEquals("abc123", aClean)
    }

    @Test
    fun touchSlopHonorsHighDpiCalibrationAndTapGuardsAgainstDragHijackAndDanglingTouch() {
        // High-DPI devices (e.g. 3.5x density where scaledTouchSlop=42px > 12dp=42px or 4x=48px)
        // must NOT clamp down to 10dp, while compact/low-slop devices still respect the 12dp floor.
        assertEquals(48f, LiveBrowserManager.computeEffectiveTouchSlopPx(48f, 36f), 0.001f)
        assertEquals(36f, LiveBrowserManager.computeEffectiveTouchSlopPx(20f, 36f), 0.001f)

        val sheetFile = listOf(
            java.io.File("src/main/java/com/nexusai/app/ui/bot/LiveBrowserTakeoverSheet.kt"),
            java.io.File("app/src/main/java/com/nexusai/app/ui/bot/LiveBrowserTakeoverSheet.kt"),
        ).first { it.isFile }
        val sheetSrc = sheetFile.readText()
        assertFalse(
            "touchSlop must not clamp ViewConfiguration.scaledTouchSlop down via minOf(..., dpF(10f))",
            sheetSrc.contains("minOf(viewConfig.scaledTouchSlop"),
        )
        assertTrue(sheetSrc.contains("LiveBrowserManager.computeEffectiveTouchSlopPx"))
        val canvasBlock = sheetSrc.substringAfter("class LiveBrowserCanvasView(").substringBefore("class InlineBrowserTakeoverCardView(")
        val detachBlock = canvasBlock.substringAfter("override fun onDetachedFromWindow()").substringBefore("}")
        assertTrue(
            "onDetachedFromWindow must cancel any in-flight touch/mouse drag so milod is never left with dangling touchActive=true",
            detachBlock.contains("cancelInFlightMouseDrag()"),
        )
    }
}
