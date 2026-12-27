package com.nexusai.app.runtime

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/**
 * Zero-dependency RFC 6455 WebSocket client built on raw java.net.Socket + TCP_NODELAY
 * for minimal GC overhead on both Android and host JVM unit tests.
 */
class MiloWebSocket(
    private val wsUrl: String,
    private val headers: Map<String, String> = emptyMap(),
    private val onOpen: (MiloWebSocket) -> Unit,
    private val onText: (String) -> Unit,
    private val onClosed: (Throwable?) -> Unit,
    private val onBinary: ((ByteArray) -> Unit)? = null,
) {
    private val closed = AtomicBoolean(false)
    private val writeLock = Any()
    private val rng = SecureRandom()

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var outStream: OutputStream? = null

    val isOpen: Boolean
        get() = !closed.get() && socket?.isClosed == false

    fun connect(connectTimeoutMs: Int = 6000) {
        thread(name = "milo-ws-io", isDaemon = true) {
            var err: Throwable? = null
            try {
                val uri = URI(wsUrl)
                val useTls = uri.scheme.equals("wss", ignoreCase = true)
                val host = uri.host ?: throw IllegalArgumentException("Missing WS host in $wsUrl")
                val port = when {
                    uri.port > 0 -> uri.port
                    useTls -> 443
                    else -> 80
                }
                val pathAndQuery = buildString {
                    append(if (uri.rawPath.isNullOrEmpty()) "/" else uri.rawPath)
                    if (!uri.rawQuery.isNullOrEmpty()) {
                        append('?')
                        append(uri.rawQuery)
                    }
                }

                val sock: Socket = if (useTls) {
                    val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                    val rawTsSock = if (MiloTailscaleManager.shouldRouteThroughBuiltIn(host)) {
                        MiloTailscaleManager.openSocket(host, port, connectTimeoutMs)
                    } else {
                        null
                    }
                    val ssl = if (rawTsSock != null) {
                        factory.createSocket(rawTsSock, host, port, true) as SSLSocket
                    } else {
                        factory.createSocket() as SSLSocket
                    }
                    ssl.soTimeout = connectTimeoutMs
                    val params = ssl.sslParameters
                    if (!isIpLiteral(host)) {
                        runCatching { params.serverNames = listOf(SNIHostName(host)) }
                    }
                    params.endpointIdentificationAlgorithm = "HTTPS"
                    ssl.sslParameters = params
                    if (rawTsSock == null) {
                        ssl.connect(InetSocketAddress(host, port), connectTimeoutMs)
                    }
                    ssl.startHandshake()
                    ssl
                } else {
                    MiloHostDiscovery.openSmartTcpSocket(
                        host = host,
                        port = port,
                        timeoutMs = connectTimeoutMs,
                        fallbackToUnbound = true,
                        useNoProxyForLocal = isLocalOrPrivateHost(host),
                    ) ?: throw IOException("WebSocket TCP connect failed: $host:$port")
                }
                sock.tcpNoDelay = true
                sock.keepAlive = true
                socket = sock

                val inStream = BufferedInputStream(sock.getInputStream(), 65536)
                val os = sock.getOutputStream()
                outStream = os

                val keyBytes = ByteArray(16).also { rng.nextBytes(it) }
                val wsKey = Base64.getEncoder().encodeToString(keyBytes)

                val hostHeader = if ((useTls && port == 443) || (!useTls && port == 80)) host else "$host:$port"
                val req = buildString {
                    append("GET ").append(pathAndQuery).append(" HTTP/1.1\r\n")
                    append("Host: ").append(hostHeader).append("\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Version: 13\r\n")
                    append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
                    headers.forEach { (k, v) ->
                        append(k).append(": ").append(v).append("\r\n")
                    }
                    append("\r\n")
                }
                os.write(req.toByteArray(Charsets.UTF_8))
                os.flush()

                val statusLine = readHTTPLine(inStream)
                if (!statusLine.startsWith("HTTP/1.1 101 ") &&
                    statusLine != "HTTP/1.1 101" &&
                    !statusLine.startsWith("HTTP/1.0 101 ")
                ) {
                    throw IOException("WebSocket upgrade failed: $statusLine")
                }
                val expectedAccept = Base64.getEncoder().encodeToString(
                     java.security.MessageDigest.getInstance("SHA-1")
                        .digest((wsKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
                )
                var gotAccept: String? = null
                var headerCount = 0
                while (true) {
                    val hLine = readHTTPLine(inStream)
                    if (hLine.isEmpty()) break
                    headerCount++
                    if (headerCount > 128) {
                        throw IOException("Too many HTTP upgrade headers")
                    }
                    val colon = hLine.indexOf(':')
                    if (colon > 0) {
                        val hName = hLine.substring(0, colon).trim()
                        if (hName.equals("Sec-WebSocket-Accept", ignoreCase = true)) {
                            gotAccept = hLine.substring(colon + 1).trim()
                        }
                    }
                }
                if (gotAccept != expectedAccept) {
                    throw IOException("Invalid Sec-WebSocket-Accept header")
                }

                sock.soTimeout = 35_000 // Bounded read timeout (> 2x 12s host ping) to detect silent mobile NAT drops
                onOpen(this)
                readLoop(inStream)
            } catch (t: Throwable) {
                err = if (closed.get()) null else t
            } finally {
                closeInternal()
                onClosed(err)
            }
        }
    }

    fun sendText(text: String): Boolean {
        if (closed.get()) return false
        return sendFrame(0x1, text.toByteArray(Charsets.UTF_8))
    }

    fun sendBinary(payload: ByteArray): Boolean {
        if (closed.get()) return false
        return sendFrame(0x2, payload)
    }

    fun sendPing(): Boolean {
        if (closed.get()) return false
        return sendFrame(0x9, byteArrayOf('m'.code.toByte(), 'p'.code.toByte()))
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            val onMain = runCatching {
                android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
            }.getOrDefault(false)
            if (onMain) {
                thread(name = "milo-ws-close", isDaemon = true) {
                    runCatching { sendFrame(0x8, ByteArray(0)) }
                    closeInternal()
                }
            } else {
                runCatching { sendFrame(0x8, ByteArray(0)) }
                closeInternal()
            }
        }
    }

    private fun closeInternal() {
        closed.set(true)
        runCatching { outStream?.close() }
        runCatching { socket?.close() }
        outStream = null
        socket = null
    }

    private fun sendFrame(opcode: Int, payload: ByteArray): Boolean {
        val os = outStream ?: return false
        val len = payload.size
        val headerSize = when {
            len < 126 -> 2 + 4
            len <= 65535 -> 4 + 4
            else -> 10 + 4
        }
        val frame = ByteArray(headerSize + len)
        frame[0] = (0x80 or (opcode and 0x0F)).toByte()
        var pos: Int
        when {
            len < 126 -> {
                frame[1] = (0x80 or len).toByte()
                pos = 2
            }
            len <= 65535 -> {
                frame[1] = (0x80 or 126).toByte()
                frame[2] = ((len ushr 8) and 0xFF).toByte()
                frame[3] = (len and 0xFF).toByte()
                pos = 4
            }
            else -> {
                frame[1] = (0x80 or 127).toByte()
                val l64 = len.toLong()
                for (i in 0 until 8) {
                    frame[2 + i] = ((l64 ushr (56 - i * 8)) and 0xFF).toByte()
                }
                pos = 10
            }
        }

        val mask = ByteArray(4).also { rng.nextBytes(it) }
        System.arraycopy(mask, 0, frame, pos, 4)
        pos += 4
        val m0 = mask[0].toInt()
        val m1 = mask[1].toInt()
        val m2 = mask[2].toInt()
        val m3 = mask[3].toInt()
        var i = 0
        while (i + 4 <= len) {
            frame[pos + i] = (payload[i].toInt() xor m0).toByte()
            frame[pos + i + 1] = (payload[i + 1].toInt() xor m1).toByte()
            frame[pos + i + 2] = (payload[i + 2].toInt() xor m2).toByte()
            frame[pos + i + 3] = (payload[i + 3].toInt() xor m3).toByte()
            i += 4
        }
        while (i < len) {
            frame[pos + i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            i++
        }

        return synchronized(writeLock) {
            try {
                os.write(frame)
                os.flush()
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    private fun readLoop(inStream: BufferedInputStream) {
        var assembled: ByteArrayOutputStream? = null
        var assembledOp = 0

        while (!closed.get()) {
            val b0 = inStream.read()
            if (b0 < 0) throw EOFException("WS EOF")
            val b1 = inStream.read()
            if (b1 < 0) throw EOFException("WS EOF")

            val fin = (b0 and 0x80) != 0
            val rsv = b0 and 0x70
            val op = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var len = (b1 and 0x7F).toLong()
            if (rsv != 0) {
                throw IOException("Unsupported non-zero WebSocket RSV bits: $rsv")
            }
            if (op >= 0x8 && (!fin || len > 125L)) {
                throw IOException("Invalid WebSocket control frame (fin=$fin, len=$len)")
            }

            if (len == 126L) {
                val e0 = readByte(inStream)
                val e1 = readByte(inStream)
                len = ((e0 shl 8) or e1).toLong()
            } else if (len == 127L) {
                len = 0L
                for (i in 0 until 8) {
                    len = (len shl 8) or readByte(inStream).toLong()
                }
            }
            if (len < 0 || len > 32L * 1024L * 1024L) {
                throw IOException("Frame too large: $len")
            }

            val maskKey = if (masked) {
                byteArrayOf(
                    readByte(inStream).toByte(),
                    readByte(inStream).toByte(),
                    readByte(inStream).toByte(),
                    readByte(inStream).toByte(),
                )
            } else {
                null
            }

            val payload = ByteArray(len.toInt())
            readFully(inStream, payload)
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                }
            }

            when (op) {
                0x8 -> return // Close
                0x9 -> sendFrame(0xA, payload) // Ping -> Pong
                0xA -> {} // Pong
                0x1, 0x2 -> {
                    if (assembled != null) {
                        assembled = null
                        throw IOException("Interleaved WebSocket data frame before continuation FIN")
                    }
                    if (fin) {
                        if (op == 0x2 && onBinary != null) {
                            onBinary.invoke(payload)
                        } else {
                            onText(String(payload, Charsets.UTF_8))
                        }
                    } else {
                        assembledOp = op
                        assembled = ByteArrayOutputStream(payload.size * 2).apply { write(payload) }
                    }
                }
                0x0 -> {
                    val acc = assembled ?: throw IOException("Unexpected continuation frame")
                    if (acc.size().toLong() + payload.size.toLong() > 32L * 1024L * 1024L) {
                        assembled = null
                        throw IOException("Assembled continuation frame exceeded 32 MiB")
                    }
                    acc.write(payload)
                    if (fin) {
                        val full = acc.toByteArray()
                        assembled = null
                        if (assembledOp == 0x2 && onBinary != null) {
                            onBinary.invoke(full)
                        } else if (assembledOp == 0x1 || assembledOp == 0x2) {
                            onText(String(full, Charsets.UTF_8))
                        }
                    }
                }
            }
        }
    }

    internal companion object {
        fun isLocalOrPrivateHost(host: String): Boolean {
            val h = host.trim().lowercase().removePrefix("[").removeSuffix("]")
            if (h == "127.0.0.1" || h == "localhost" || h == "::1" || h == "10.0.2.2" ||
                h.endsWith(".local") || h.endsWith(".ts.net") || MiloTailscaleManager.isTailscaleAddressOrPeer(h)
            ) {
                return true
            }
            val parts = h.split('.')
            if (parts.size != 4) return false
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            if (parts[2].toIntOrNull() !in 0..255 || parts[3].toIntOrNull() !in 0..255) return false
            return a == 10 ||
                a == 127 ||
                (a == 192 && b == 168) ||
                (a == 172 && b in 16..31) ||
                (a == 100 && b in 64..127) // Tailscale CGNAT 100.64.0.0/10
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        val clean = host.trim().removePrefix("[").removeSuffix("]")
        if (clean.contains(':')) return true // IPv6
        val parts = clean.split('.')
        if (parts.size != 4) return false
        return parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } && (p.toIntOrNull() ?: -1) in 0..255 }
    }

    private fun readHTTPLine(inStream: BufferedInputStream): String {
        val baos = ByteArrayOutputStream(128)
        while (true) {
            val c = inStream.read()
            if (c < 0) throw EOFException("Unexpected EOF reading HTTP headers")
            if (c == '\n'.code) break
            if (c != '\r'.code) {
                if (baos.size() >= 8192) {
                    throw IOException("HTTP header line exceeded 8192 bytes")
                }
                baos.write(c)
            }
        }
        return String(baos.toByteArray(), Charsets.UTF_8)
    }

    private fun readByte(inStream: BufferedInputStream): Int {
        val b = inStream.read()
        if (b < 0) throw EOFException("Unexpected EOF reading WS frame")
        return b
    }

    private fun readFully(inStream: BufferedInputStream, dst: ByteArray) {
        var off = 0
        while (off < dst.size) {
            val n = inStream.read(dst, off, dst.size - off)
            if (n < 0) throw EOFException("Unexpected EOF reading payload")
            off += n
        }
    }
}
