package com.nexusai.app.runtime

import com.nexusai.app.model.HostOsKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class MiloTailscaleManagerTest {

    @After
    fun tearDown() {
        MiloTailscaleBridge.testDriverOverride = null
        MiloTailscaleManager.setTestBridgeEndpoint(
            status = BuiltInTailscaleStatus(),
            socksPort = 0,
            socksPass = "",
        )
    }

    @Test
    fun `native libmilotsnet JNI bridge loads and reports status JSON`() {
        assertTrue(
            "Expected host JNI libmilotsnet to be built and loaded in test JVM",
            MiloTailscaleBridge.isNativeLoaded,
        )
        val reply = MiloTailscaleManager.parseBridgeReply(MiloTailscaleBridge.status())
        assertTrue(reply.ok)
        assertFalse(reply.status.running)
    }

    @Test
    fun `tailscale address classification covers 100_64 CGNAT, Tailscale IPv6, ts_net, Headscale suffix and peer short names`() {
        val status = BuiltInTailscaleStatus(
            enabled = true,
            running = true,
            backendState = "Running",
            selfIp = "100.64.1.2",
            dnsName = "milo-phone.hs.corp.internal.",
            peers = listOf(
                TailscalePeerNode(
                    id = "peer-1",
                    hostName = "studio-mac",
                    dnsName = "studio-mac.hs.corp.internal.",
                    os = "macOS",
                    online = true,
                    ips = listOf("100.64.8.9"),
                ),
            ),
        )
        MiloTailscaleManager.setTestBridgeEndpoint(
            status = status,
            socksPort = 45678,
            socksPass = "secret123",
        )

        // Tailscale CGNAT 100.64.0.0/10 & ULA IPv6
        assertTrue(MiloTailscaleManager.shouldRouteThroughBuiltIn("100.64.0.1"))
        assertTrue(MiloTailscaleManager.shouldRouteThroughBuiltIn("100.127.255.254"))
        assertFalse(MiloTailscaleManager.shouldRouteThroughBuiltIn("100.63.255.255"))
        assertFalse(MiloTailscaleManager.shouldRouteThroughBuiltIn("100.128.0.1"))
        assertTrue(MiloTailscaleManager.shouldRouteThroughBuiltIn("fd7a:115c:a1e0::1234"))

        // Official MagicDNS & custom Headscale MagicDNS & short peer hostname
        assertTrue(MiloTailscaleManager.shouldRouteThroughBuiltIn("my-mac.tail1234.ts.net"))
        assertTrue(MiloTailscaleManager.shouldRouteThroughBuiltIn("workstation.hs.corp.internal"))
        assertTrue(MiloTailscaleManager.shouldRouteThroughBuiltIn("studio-mac"))

        // Bare short peer hostname normalizes and classifies as TAILSCALE
        assertEquals("ws://studio-mac:8787/ws", MiloHostDiscovery.normalizeWSUrl("studio-mac"))
        assertEquals(TransportKind.TAILSCALE, MiloHostDiscovery.classifyTransport("ws://studio-mac:8787/ws"))

        // Regular LAN and public internet addresses are NOT routed into tsnet
        assertFalse(MiloTailscaleManager.shouldRouteThroughBuiltIn("192.168.1.20"))
        assertFalse(MiloTailscaleManager.shouldRouteThroughBuiltIn("127.0.0.1"))
        assertFalse(MiloTailscaleManager.shouldRouteThroughBuiltIn("api.openai.com"))
    }

    @Test
    fun `built-in tsnet SOCKS5 bridge routes HTTP health discovery and WebSocket without touching OS DNS or VPN`() {
        val dialedTargets = CopyOnWriteArrayList<String>()
        val expectedUser = "tsnet"
        val expectedPass = "9f8e7d6c5b4a3210fedcba9876543210"

        ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).use { socksServer ->
            val socksPort = socksServer.localPort
            val acceptThread = thread(isDaemon = true, name = "mock-tsnet-socks5") {
                while (!socksServer.isClosed) {
                    val client = try {
                        socksServer.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    thread(isDaemon = true) {
                        handleMockSocks5Client(client, expectedUser, expectedPass, dialedTargets)
                    }
                }
            }

            MiloTailscaleManager.setTestBridgeEndpoint(
                status = BuiltInTailscaleStatus(
                    enabled = true,
                    running = true,
                    backendState = "Running",
                    selfIp = "100.64.0.2",
                    dnsName = "milo-phone.tail99.ts.net",
                    peers = listOf(
                        TailscalePeerNode(
                            id = "n1",
                            hostName = "shanzhi-mac",
                            dnsName = "shanzhi-mac.tail99.ts.net",
                            os = "macOS",
                            online = true,
                            ips = listOf("100.99.88.77"),
                        ),
                    ),
                ),
                socksHost = "127.0.0.1",
                socksPort = socksPort,
                socksUser = expectedUser,
                socksPass = expectedPass,
            )

            // 1. MagicDNS domain HTTP health probe (unresolvable on OS DNS -> must pass ATYP=0x03 through tsnet SOCKS5!)
            val healthResp = MiloHostDiscovery.lanAwareHttpRequest(
                method = "GET",
                urlStr = "http://shanzhi-mac.tail99.ts.net:8787/v1/health",
                timeoutMs = 3000,
            )
            assertNotNull("Expected HTTP probe over built-in tsnet to succeed", healthResp)
            assertEquals(200, healthResp!!.first)
            assertTrue(healthResp.second.contains("srv_tsnet_mac"))
            assertTrue(dialedTargets.contains("DOMAIN:shanzhi-mac.tail99.ts.net:8787"))

            // 2. Auto-discover Tailnet Milo hosts via online peer list (100.99.88.77)
            val discovered = MiloTailscaleManager.discoverTailnetMiloHosts(defaultPort = 8787, timeoutMs = 2500)
            assertEquals(1, discovered.size)
            assertEquals("srv_tsnet_mac", discovered[0].serverId)
            assertEquals("Shanzhi Mac", discovered[0].name)
            assertEquals(HostOsKind.MACOS, discovered[0].osKind)
            assertEquals("ws://100.99.88.77:8787/ws", discovered[0].wsUrl)
            assertTrue(dialedTargets.contains("IPV4:100.99.88.77:8787"))

            // 3. Full WebSocket upgrade & bidirectional message over built-in tsnet
            val openLatch = CountDownLatch(1)
            val msgLatch = CountDownLatch(1)
            val receivedMsg = AtomicReference<String>("")
            val ws = MiloWebSocket(
                wsUrl = "ws://100.99.88.77:8787/ws",
                onOpen = { sock ->
                    openLatch.countDown()
                    sock.sendText("ping-over-tsnet")
                },
                onText = { txt ->
                    receivedMsg.set(txt)
                    msgLatch.countDown()
                },
                onClosed = {},
            )
            ws.connect(connectTimeoutMs = 3000)
            assertTrue("WebSocket should open over built-in tsnet", openLatch.await(3, TimeUnit.SECONDS))
            assertTrue("WebSocket should receive echo over built-in tsnet", msgLatch.await(3, TimeUnit.SECONDS))
            assertEquals("ack:ping-over-tsnet", receivedMsg.get())
            ws.close()

            // 4. Wrong SOCKS5 password must fail closed
            MiloTailscaleManager.setTestBridgeEndpoint(
                status = MiloTailscaleManager.currentStatus,
                socksHost = "127.0.0.1",
                socksPort = socksPort,
                socksUser = expectedUser,
                socksPass = "wrong-password",
            )
            assertNull(MiloTailscaleManager.openSocket("100.99.88.77", 8787, 1500))

            socksServer.close()
            acceptThread.join(500)
        }
    }

    private fun handleMockSocks5Client(
        sock: Socket,
        expectedUser: String,
        expectedPass: String,
        dialedTargets: MutableList<String>,
    ) {
        sock.use { s ->
            s.soTimeout = 3000
            val inp = DataInputStream(s.getInputStream())
            val out = s.getOutputStream()

            val ver = inp.readUnsignedByte()
            val nMethods = inp.readUnsignedByte()
            val methods = ByteArray(nMethods)
            inp.readFully(methods)
            if (ver != 0x05 || !methods.contains(0x02.toByte())) {
                out.write(byteArrayOf(0x05, 0xFF.toByte()))
                out.flush()
                return
            }
            out.write(byteArrayOf(0x05, 0x02))
            out.flush()

            val authVer = inp.readUnsignedByte()
            val uLen = inp.readUnsignedByte()
            val uBytes = ByteArray(uLen).also { inp.readFully(it) }
            val pLen = inp.readUnsignedByte()
            val pBytes = ByteArray(pLen).also { inp.readFully(it) }
            if (authVer != 0x01 ||
                String(uBytes, Charsets.UTF_8) != expectedUser ||
                String(pBytes, Charsets.UTF_8) != expectedPass
            ) {
                out.write(byteArrayOf(0x01, 0x01))
                out.flush()
                return
            }
            out.write(byteArrayOf(0x01, 0x00))
            out.flush()

            val cVer = inp.readUnsignedByte()
            val cmd = inp.readUnsignedByte()
            inp.readUnsignedByte() // rsv
            val atyp = inp.readUnsignedByte()
            if (cVer != 0x05 || cmd != 0x01) return
            val targetHost = when (atyp) {
                0x01 -> {
                    val ip = ByteArray(4).also { inp.readFully(it) }
                    "IPV4:${ip.joinToString(".") { (it.toInt() and 0xFF).toString() }}"
                }
                0x03 -> {
                    val len = inp.readUnsignedByte()
                    val d = ByteArray(len).also { inp.readFully(it) }
                    "DOMAIN:${String(d, Charsets.UTF_8)}"
                }
                else -> return
            }
            val port = inp.readUnsignedShort()
            dialedTargets.add("$targetHost:$port")

            // SOCKS5 success reply
            out.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 100, 64, 0, 2, 0x22, 0x53))
            out.flush()

            // Read HTTP request headers from the tunneled stream
            val lines = mutableListOf<String>()
            while (true) {
                val sb = StringBuilder()
                while (true) {
                    val b = inp.read()
                    if (b < 0 || b == '\n'.code) break
                    if (b != '\r'.code) sb.append(b.toChar())
                }
                val line = sb.toString()
                if (line.isEmpty()) break
                lines.add(line)
            }
            val reqLine = lines.firstOrNull().orEmpty()
            val wsKey = lines.firstOrNull { it.startsWith("Sec-WebSocket-Key:", ignoreCase = true) }
                ?.substringAfter(':')?.trim()

            if (wsKey != null) {
                val accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1")
                        .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII)),
                )
                val upgradeResp = "HTTP/1.1 101 Switching Protocols\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Accept: $accept\r\n\r\n"
                out.write(upgradeResp.toByteArray(Charsets.US_ASCII))
                out.flush()

                // Read one masked client text frame and reply with an unmasked server text frame
                val b0 = inp.readUnsignedByte()
                val b1 = inp.readUnsignedByte()
                val len = b1 and 0x7F
                val mask = ByteArray(4).also { inp.readFully(it) }
                val payload = ByteArray(len).also { inp.readFully(it) }
                for (i in 0 until len) {
                    payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
                }
                if ((b0 and 0x0F) == 0x01) {
                    val replyBytes = ("ack:" + String(payload, Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
                    out.write(byteArrayOf(0x81.toByte(), replyBytes.size.toByte()))
                    out.write(replyBytes)
                    out.flush()
                }
            } else if (reqLine.contains("/v1/health")) {
                val body = """{"ok":true,"serverId":"srv_tsnet_mac","name":"Shanzhi Mac"}"""
                val bodyBytes = body.toByteArray(Charsets.UTF_8)
                val resp = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/json\r\n" +
                    "Content-Length: ${bodyBytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(resp.toByteArray(Charsets.US_ASCII))
                out.write(bodyBytes)
                out.flush()
            }
        }
    }
}
