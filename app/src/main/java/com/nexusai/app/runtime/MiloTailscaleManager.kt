package com.nexusai.app.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import com.nexusai.app.model.HostOsKind
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class BuiltInTailscaleConfig(
    val enabled: Boolean = false,
    val controlUrl: String = "",
    val authKey: String = "",
    val hostname: String = "",
)

data class TailscalePeerNode(
    val id: String,
    val hostName: String,
    val dnsName: String = "",
    val os: String = "",
    val online: Boolean = false,
    val active: Boolean = false,
    val ips: List<String> = emptyList(),
    val curAddr: String = "",
    val relay: String = "",
) {
    val primaryIp: String
        get() = ips.firstOrNull { !it.contains(':') } ?: ips.firstOrNull().orEmpty()

    val inferredOsKind: HostOsKind
        get() {
            val low = os.lowercase()
            return when {
                low.contains("mac") || low.contains("darwin") || low.contains("ios") -> HostOsKind.MACOS
                low.contains("win") -> HostOsKind.WINDOWS
                else -> HostOsKind.LINUX
            }
        }
}

data class BuiltInTailscaleStatus(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val backendState: String = "Stopped",
    val selfIp: String = "",
    val tailscaleIps: List<String> = emptyList(),
    val dnsName: String = "",
    val tailnetName: String = "",
    val loginName: String = "",
    val hostname: String = "",
    val controlUrl: String = "",
    val authUrl: String = "",
    val peers: List<TailscalePeerNode> = emptyList(),
    val error: String = "",
) {
    val magicDnsSuffix: String
        get() {
            val clean = dnsName.trim().trimEnd('.').lowercase()
            val dot = clean.indexOf('.')
            return if (dot > 0 && dot < clean.length - 1) clean.substring(dot) else ""
        }
}

internal data class TailscaleBridgeReply(
    val ok: Boolean,
    val status: BuiltInTailscaleStatus,
    val socksAddr: String = "",
    val socksUser: String = "",
    val socksPass: String = "",
    val error: String = "",
)

/**
 * Low-level JNI bridge into Go `tailscale.com/tsnet` (`libmilotsnet.so`).
 * Runs Tailscale completely in userspace (gVisor netstack) with ZERO Android VpnService,
 * ZERO TUN interface, and ZERO conflict or configuration changes in active VPN proxies (Clash / Sing-box / v2ray).
 */
object MiloTailscaleBridge {

    interface Driver {
        fun start(configJson: String): String
        fun startLogin(configJson: String): String
        fun status(): String
        fun stop(): String
        fun logout(stateDir: String): String
        fun updateInterfaces(ifJson: String): Boolean
    }

    @Volatile
    internal var testDriverOverride: Driver? = null

    val isNativeLoaded: Boolean by lazy {
        try {
            System.loadLibrary("milotsnet")
            true
        } catch (_: Throwable) {
            false
        }
    }

    val isAvailable: Boolean
        get() = testDriverOverride != null || isNativeLoaded

    private external fun nativeStart(configJson: String): String
    private external fun nativeStartLogin(configJson: String): String
    private external fun nativeStatus(): String
    private external fun nativeStop(): String
    private external fun nativeLogout(stateDir: String): String
    private external fun nativeUpdateInterfaces(ifJson: String): Boolean

    fun start(configJson: String): String =
        testDriverOverride?.start(configJson)
            ?: if (isNativeLoaded) nativeStart(configJson) else """{"ok":false,"error":"内置 Tailscale 原生组件未加载"}"""

    fun startLogin(configJson: String): String =
        testDriverOverride?.startLogin(configJson)
            ?: if (isNativeLoaded) nativeStartLogin(configJson) else """{"ok":false,"error":"内置 Tailscale 原生组件未加载"}"""

    fun status(): String =
        testDriverOverride?.status()
            ?: if (isNativeLoaded) nativeStatus() else """{"ok":false,"status":{"enabled":false,"running":false,"backendState":"Stopped"}}"""

    fun stop(): String =
        testDriverOverride?.stop()
            ?: if (isNativeLoaded) nativeStop() else """{"ok":true,"status":{"enabled":false,"running":false,"backendState":"Stopped"}}"""

    fun logout(stateDir: String): String =
        testDriverOverride?.logout(stateDir)
            ?: if (isNativeLoaded) nativeLogout(stateDir) else """{"ok":true,"status":{"enabled":false,"running":false,"backendState":"Stopped"}}"""

    fun updateInterfaces(ifJson: String): Boolean =
        testDriverOverride?.updateInterfaces(ifJson)
            ?: if (isNativeLoaded) runCatching { nativeUpdateInterfaces(ifJson) }.getOrDefault(false) else false
}

/**
 * Manages Milo's embedded userspace Tailscale node (`tsnet`) on Android:
 * - Zero `VpnService`: coexists seamlessly with Clash / Mihomo / Sing-box / Shadowrocket / v2rayNG.
 * - Zero proxy edits: routes `100.64.0.0/10`, `fd7a:115c:a1e0::/48`, `*.ts.net`, and Tailnet peer names
 *   through an authenticated in-process loopback SOCKS5 bridge directly into userspace WireGuard.
 * - Encrypted persistence via Android Keystore AES/GCM (`MiloRemoteClient.writeEncryptedSecret`).
 */
object MiloTailscaleManager {

    private const val PREF_TAILSCALE_CONFIG = "builtin_tailscale_config_v1"

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "milo-tsnet-mgr").apply { isDaemon = true }
    }
    private val discoveryPool = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "milo-tsnet-probe").apply { isDaemon = true }
    }

    private val listeners = CopyOnWriteArrayList<(BuiltInTailscaleStatus) -> Unit>()
    private val netCallbackRegistered = AtomicBoolean(false)
    private val autoRestoredOnce = AtomicBoolean(false)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    var currentStatus: BuiltInTailscaleStatus = BuiltInTailscaleStatus()
        private set

    @Volatile
    private var localSocksHost: String = ""

    @Volatile
    private var localSocksPort: Int = 0

    @Volatile
    private var localSocksUser: String = ""

    @Volatile
    private var localSocksPass: String = ""

    @Volatile
    private var cachedStateDirOverride: String? = null

    @Volatile
    private var cachedSavedConfig: BuiltInTailscaleConfig? = null

    val isRunning: Boolean
        get() = currentStatus.running && localSocksPort > 0

    val isEnabled: Boolean
        get() = currentStatus.enabled || (cachedSavedConfig?.enabled ?: loadSavedConfig().enabled)

    fun addListener(listener: (BuiltInTailscaleStatus) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (BuiltInTailscaleStatus) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners(status: BuiltInTailscaleStatus) {
        for (l in listeners) {
            runCatching { l(status) }
        }
    }

    internal fun setTestBridgeEndpoint(
        status: BuiltInTailscaleStatus,
        socksHost: String = "127.0.0.1",
        socksPort: Int = 0,
        socksUser: String = "tsnet",
        socksPass: String = "",
        stateDir: String? = null,
    ) {
        currentStatus = status
        localSocksHost = socksHost
        localSocksPort = socksPort
        localSocksUser = socksUser
        localSocksPass = socksPass
        if (stateDir != null) cachedStateDirOverride = stateDir
    }

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (autoRestoredOnce.compareAndSet(false, true)) {
            // Offload Keystore AES/GCM decryption and 35 MB CGO libmilotsnet.so loading to background worker
            // so MainActivity.onCreate never stalls the Android UI thread.
            worker.execute {
                registerAndroidNetworkSync(ctx)
                val saved = loadSavedConfig()
                if (saved.enabled && MiloTailscaleBridge.isAvailable) {
                    syncPlatformInterfacesSnapshot(ctx)
                    val reply = invokeStartInternal(ctx, saved, interactive = false)
                    if (reply.status.running) {
                        runCatching { MiloRemoteClient.triggerFasterRouteCheck() }
                    }
                }
            }
        }
    }

    private fun resolveStateDir(context: Context? = appContext): String {
        cachedStateDirOverride?.takeIf { it.isNotBlank() }?.let { return it }
        val base = context?.filesDir ?: File(System.getProperty("java.io.tmpdir", "/tmp"), "milo-tsnet-test")
        return File(base, "tsnet").absolutePath
    }

    fun defaultHostname(): String {
        val model = runCatching { Build.MODEL?.trim().orEmpty() }.getOrDefault("")
        return if (model.isNotBlank()) "milo-$model" else "milo-android"
    }

    @Volatile
    private var configDecryptionFailed: Boolean = false

    internal fun resetCachedConfigForTests() {
        cachedSavedConfig = null
        configDecryptionFailed = false
    }

    fun loadSavedConfig(): BuiltInTailscaleConfig {
        cachedSavedConfig?.let { return it }
        return when (val outcome = MiloRemoteClient.readEncryptedSecretOutcome(PREF_TAILSCALE_CONFIG)) {
            is MiloRemoteClient.SecretReadOutcome.DecryptionFailed -> {
                configDecryptionFailed = true
                // Do NOT cache an empty config that could clobber the persisted enc:v1: secret on stopAsync()!
                BuiltInTailscaleConfig()
            }
            is MiloRemoteClient.SecretReadOutcome.Missing -> {
                configDecryptionFailed = false
                BuiltInTailscaleConfig().also { cachedSavedConfig = it }
            }
            is MiloRemoteClient.SecretReadOutcome.Plain -> {
                configDecryptionFailed = false
                val raw = outcome.value
                val parsed = runCatching {
                    val obj = JSONObject(raw)
                    BuiltInTailscaleConfig(
                        enabled = obj.optBoolean("enabled", false),
                        controlUrl = obj.optString("controlUrl", "").trim(),
                        authKey = obj.optString("authKey", "").trim(),
                        hostname = obj.optString("hostname", "").trim(),
                    )
                }.getOrDefault(BuiltInTailscaleConfig())
                cachedSavedConfig = parsed
                parsed
            }
        }
    }

    fun saveConfig(config: BuiltInTailscaleConfig) {
        val normalized = BuiltInTailscaleConfig(
            enabled = config.enabled,
            controlUrl = config.controlUrl.trim(),
            authKey = config.authKey.trim(),
            hostname = config.hostname.trim(),
        )
        configDecryptionFailed = false
        cachedSavedConfig = normalized
        val serialized = JSONObject().apply {
            put("enabled", normalized.enabled)
            put("controlUrl", normalized.controlUrl)
            put("authKey", normalized.authKey)
            put("hostname", normalized.hostname)
        }.toString()
        val isMainThread = runCatching {
            android.os.Looper.getMainLooper()?.thread === Thread.currentThread()
        }.getOrDefault(false)
        if (isMainThread) {
            worker.execute {
                MiloRemoteClient.writeEncryptedSecret(PREF_TAILSCALE_CONFIG, serialized)
            }
        } else {
            MiloRemoteClient.writeEncryptedSecret(PREF_TAILSCALE_CONFIG, serialized)
        }
    }

    /**
     * Starts built-in userspace Tailscale (and optionally requests an interactive web AuthURL).
     */
    fun startAsync(
        context: Context? = appContext,
        config: BuiltInTailscaleConfig = loadSavedConfig().copy(enabled = true),
        interactiveLogin: Boolean = true,
        onResult: (ok: Boolean, status: BuiltInTailscaleStatus, error: String) -> Unit = { _, _, _ -> },
    ) {
        val nextCfg = config.copy(enabled = true)
        saveConfig(nextCfg)
        worker.execute {
            context?.applicationContext?.let { ctx ->
                appContext = ctx
                registerAndroidNetworkSync(ctx)
                syncPlatformInterfacesSnapshot(ctx)
            }
            val reply = invokeStartInternal(context, nextCfg, interactive = interactiveLogin)
            if (reply.status.running) {
                runCatching { MiloRemoteClient.triggerFasterRouteCheck() }
            }
            onResult(reply.ok, reply.status, reply.error)
        }
    }

    fun refreshStatusAsync(
        onResult: (BuiltInTailscaleStatus) -> Unit = {},
    ) {
        worker.execute {
            val wasRunning = currentStatus.running
            val reply = parseBridgeReply(MiloTailscaleBridge.status())
            applyBridgeReply(reply)
            if (!wasRunning && reply.status.running) {
                runCatching { MiloRemoteClient.triggerFasterRouteCheck() }
            }
            onResult(reply.status)
        }
    }

    fun refreshStatusBlocking(): BuiltInTailscaleStatus {
        val wasRunning = currentStatus.running
        val reply = parseBridgeReply(MiloTailscaleBridge.status())
        applyBridgeReply(reply)
        if (!wasRunning && reply.status.running) {
            runCatching { MiloRemoteClient.triggerFasterRouteCheck() }
        }
        return reply.status
    }

    fun stopAsync(
        onResult: (BuiltInTailscaleStatus) -> Unit = {},
    ) {
        val saved = loadSavedConfig()
        if (!configDecryptionFailed) {
            saveConfig(saved.copy(enabled = false))
        } else {
            cachedSavedConfig = cachedSavedConfig?.copy(enabled = false)
        }
        worker.execute {
            val reply = parseBridgeReply(MiloTailscaleBridge.stop())
            localSocksHost = ""
            localSocksPort = 0
            localSocksPass = ""
            currentStatus = reply.status
            notifyListeners(reply.status)
            onResult(reply.status)
        }
    }

    fun logoutAsync(
        context: Context? = appContext,
        onResult: (BuiltInTailscaleStatus) -> Unit = {},
    ) {
        val saved = loadSavedConfig()
        saveConfig(saved.copy(enabled = false, authKey = ""))
        worker.execute {
            val dir = resolveStateDir(context)
            val reply = parseBridgeReply(MiloTailscaleBridge.logout(dir))
            localSocksHost = ""
            localSocksPort = 0
            localSocksPass = ""
            currentStatus = reply.status
            notifyListeners(reply.status)
            onResult(reply.status)
        }
    }

    internal fun invokeStartInternal(
        context: Context?,
        config: BuiltInTailscaleConfig,
        interactive: Boolean,
    ): TailscaleBridgeReply {
        val stateDir = resolveStateDir(context)
        val reqJson = JSONObject().apply {
            put("stateDir", stateDir)
            put("hostname", config.hostname.ifBlank { defaultHostname() })
            if (config.controlUrl.isNotBlank()) put("controlUrl", config.controlUrl.trim())
            if (config.authKey.isNotBlank()) put("authKey", config.authKey.trim())
        }.toString()
        val raw = if (interactive) {
            MiloTailscaleBridge.startLogin(reqJson)
        } else {
            MiloTailscaleBridge.start(reqJson)
        }
        val reply = parseBridgeReply(raw)
        applyBridgeReply(reply)
        return reply
    }

    private fun applyBridgeReply(reply: TailscaleBridgeReply) {
        if (reply.socksAddr.isNotBlank()) {
            val colon = reply.socksAddr.lastIndexOf(':')
            if (colon > 0) {
                val h = reply.socksAddr.substring(0, colon).trim().removeSurrounding("[", "]")
                val p = reply.socksAddr.substring(colon + 1).trim().toIntOrNull() ?: 0
                if (h.isNotEmpty() && p in 1..65535) {
                    localSocksHost = h
                    localSocksPort = p
                }
            }
        }
        if (reply.socksUser.isNotBlank()) localSocksUser = reply.socksUser
        if (reply.socksPass.isNotBlank()) localSocksPass = reply.socksPass
        if (!reply.status.enabled && reply.status.backendState == "Stopped") {
            localSocksPort = 0
            localSocksPass = ""
        }
        val prevStatus = currentStatus
        currentStatus = reply.status
        if (reply.status != prevStatus) {
            notifyListeners(reply.status)
        }
    }

    internal fun parseBridgeReply(rawJson: String): TailscaleBridgeReply {
        return runCatching {
            val obj = JSONObject(rawJson)
            val ok = obj.optBoolean("ok", false)
            val err = obj.optString("error", "").trim()
            val stObj = obj.optJSONObject("status")
            val status = if (stObj != null) parseStatusJson(stObj, err) else BuiltInTailscaleStatus(error = err)
            TailscaleBridgeReply(
                ok = ok,
                status = status,
                socksAddr = obj.optString("socksAddr", "").trim(),
                socksUser = obj.optString("socksUser", "tsnet").trim(),
                socksPass = obj.optString("socksPass", "").trim(),
                error = err.ifBlank { status.error },
            )
        }.getOrElse { t ->
            val msg = t.message ?: "解析 Tailscale 状态失败"
            TailscaleBridgeReply(
                ok = false,
                status = BuiltInTailscaleStatus(backendState = "Error", error = msg),
                error = msg,
            )
        }
    }

    internal fun parseStatusJson(stObj: JSONObject, fallbackErr: String = ""): BuiltInTailscaleStatus {
        val ipsArr = stObj.optJSONArray("tailscaleIps")
        val ips = buildList {
            if (ipsArr != null) {
                for (i in 0 until ipsArr.length()) {
                    val v = ipsArr.optString(i).trim()
                    if (v.isNotEmpty()) add(v)
                }
            }
        }
        val peersArr = stObj.optJSONArray("peers")
        val peers = buildList {
            if (peersArr != null) {
                for (i in 0 until peersArr.length()) {
                    val p = peersArr.optJSONObject(i) ?: continue
                    val pIpsArr = p.optJSONArray("ips")
                    val pIps = buildList {
                        if (pIpsArr != null) {
                            for (j in 0 until pIpsArr.length()) {
                                val ip = pIpsArr.optString(j).trim()
                                if (ip.isNotEmpty()) add(ip)
                            }
                        }
                    }
                    add(
                        TailscalePeerNode(
                            id = p.optString("id", ""),
                            hostName = p.optString("hostName", "").trim(),
                            dnsName = p.optString("dnsName", "").trim(),
                            os = p.optString("os", "").trim(),
                            online = p.optBoolean("online", false),
                            active = p.optBoolean("active", false),
                            ips = pIps,
                            curAddr = p.optString("curAddr", "").trim(),
                            relay = p.optString("relay", "").trim(),
                        ),
                    )
                }
            }
        }
        val errText = stObj.optString("error", "").trim().ifBlank { fallbackErr }
        return BuiltInTailscaleStatus(
            enabled = stObj.optBoolean("enabled", false),
            running = stObj.optBoolean("running", false),
            backendState = stObj.optString("backendState", "Stopped").ifBlank { "Stopped" },
            selfIp = stObj.optString("selfIp", "").trim(),
            tailscaleIps = ips,
            dnsName = stObj.optString("dnsName", "").trim(),
            tailnetName = stObj.optString("tailnetName", "").trim(),
            loginName = stObj.optString("loginName", "").trim(),
            hostname = stObj.optString("hostname", "").trim(),
            controlUrl = stObj.optString("controlUrl", "").trim(),
            authUrl = stObj.optString("authUrl", "").trim(),
            peers = peers,
            error = errText,
        )
    }

    /**
     * Returns true if [rawHost] is a Tailscale CGNAT IPv4 (`100.64.0.0/10`) or Tailscale ULA IPv6 (`fd7a:115c:a1e0::/48`).
     */
    fun isTailscaleIpLiteral(rawHost: String): Boolean {
        val h = rawHost.trim().removeSurrounding("[", "]").lowercase()
        if (h.isEmpty()) return false
        if (h.startsWith("fd7a:115c:a1e0:")) return true
        val parts = h.split('.')
        if (parts.size == 4) {
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            val c = parts[2].toIntOrNull() ?: return false
            val d = parts[3].toIntOrNull() ?: return false
            if (a in 0..255 && b in 0..255 && c in 0..255 && d in 0..255) {
                return a == 100 && b in 64..127
            }
        }
        return false
    }

    /**
     * Returns true if [rawHost] belongs to Tailscale / Headscale (100.64/10, fd7a:115c:a1e0::/48,
     * `*.ts.net`, custom Headscale MagicDNS suffix, or a known Tailnet peer hostname/IP).
     */
    fun isTailscaleAddressOrPeer(rawHost: String): Boolean {
        val h = rawHost.trim().removeSurrounding("[", "]").trimEnd('.').lowercase()
        if (h.isEmpty()) return false
        if (isTailscaleIpLiteral(h)) return true
        if (h.endsWith(".ts.net")) return true
        val st = currentStatus
        val customSuffix = st.magicDnsSuffix
        if (customSuffix.isNotEmpty() && h.endsWith(customSuffix)) return true
        if (st.peers.isNotEmpty()) {
            for (peer in st.peers) {
                if (peer.hostName.equals(h, ignoreCase = true)) return true
                val cleanPeerDns = peer.dnsName.trimEnd('.')
                if (cleanPeerDns.isNotEmpty()) {
                    if (cleanPeerDns.equals(h, ignoreCase = true)) return true
                    val shortDns = cleanPeerDns.substringBefore('.')
                    if (shortDns.isNotEmpty() && shortDns.equals(h, ignoreCase = true)) return true
                }
                if (peer.ips.any { it.equals(h, ignoreCase = true) }) return true
            }
        }
        return false
    }

    /**
     * Returns true when built-in userspace Tailscale is active and [rawHost] should be dialed
     * directly through Milo's in-process `tsnet` stack (bypassing OS VPN / Clash completely).
     */
    fun shouldRouteThroughBuiltIn(rawHost: String): Boolean {
        if (!isRunning) return false
        return isTailscaleAddressOrPeer(rawHost)
    }

    /**
     * Opens a connected TCP [Socket] to `[targetHost]:[targetPort]` over Milo's built-in userspace
     * Tailscale (`tsnet`) via the authenticated loopback SOCKS5 bridge (`127.0.0.1:<port>`).
     *
     * Passes domain names directly via SOCKS5 `ATYP = 0x03` so MagicDNS names resolve inside `tsnet`
     * without ever querying Android DNS or triggering Clash Fake-IP hijacking.
     */
    fun openSocket(targetHost: String, targetPort: Int, timeoutMs: Int): Socket? {
        val socksPort = localSocksPort
        val socksHost = localSocksHost.ifBlank { "127.0.0.1" }
        val user = localSocksUser.ifBlank { "tsnet" }
        val pass = localSocksPass
        if (!currentStatus.running || socksPort <= 0 || pass.isEmpty()) return null

        val cleanHost = targetHost.trim().removeSurrounding("[", "]").trimEnd('.')
        if (cleanHost.isEmpty() || targetPort !in 1..65535) return null

        val safeTimeout = timeoutMs.coerceAtLeast(500)
        val deadlineNs = System.nanoTime() + safeTimeout.toLong() * 1_000_000L
        var sock: Socket? = null
        return try {
            sock = Socket(Proxy.NO_PROXY)
            sock.tcpNoDelay = true
            sock.keepAlive = true
            sock.soTimeout = safeTimeout
            sock.connect(InetSocketAddress(socksHost, socksPort), minOf(safeTimeout, 2500))

            val out = sock.getOutputStream()
            val inp = DataInputStream(sock.getInputStream())

            // 1. RFC 1928 Greeting: version 5, 1 auth method = 0x02 (Username/Password)
            out.write(byteArrayOf(0x05, 0x01, 0x02))
            out.flush()
            val greetVer = inp.readUnsignedByte()
            val greetMethod = inp.readUnsignedByte()
            if (greetVer != 0x05 || greetMethod != 0x02) {
                throw IOException("tsnet SOCKS5 auth negotiation rejected ($greetVer/$greetMethod)")
            }

            // 2. RFC 1929 Username/Password Authentication
            val uBytes = user.toByteArray(Charsets.UTF_8)
            val pBytes = pass.toByteArray(Charsets.UTF_8)
            if (uBytes.size > 255 || pBytes.size > 255) {
                throw IOException("tsnet SOCKS5 credentials exceed 255 bytes")
            }
            val authPkt = ByteArray(3 + uBytes.size + pBytes.size)
            authPkt[0] = 0x01
            authPkt[1] = uBytes.size.toByte()
            System.arraycopy(uBytes, 0, authPkt, 2, uBytes.size)
            authPkt[2 + uBytes.size] = pBytes.size.toByte()
            System.arraycopy(pBytes, 0, authPkt, 3 + uBytes.size, pBytes.size)
            out.write(authPkt)
            out.flush()
            val authVer = inp.readUnsignedByte()
            val authStatus = inp.readUnsignedByte()
            if (authVer != 0x01 || authStatus != 0x00) {
                throw IOException("tsnet SOCKS5 credentials rejected (status=$authStatus)")
            }

            // 3. RFC 1928 CONNECT Request
            val remainingMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt().coerceAtLeast(300)
            sock.soTimeout = remainingMs
            val reqPkt = encodeSocks5ConnectRequest(cleanHost, targetPort)
            out.write(reqPkt)
            out.flush()

            val repVer = inp.readUnsignedByte()
            val repCode = inp.readUnsignedByte()
            inp.readUnsignedByte() // RSV
            val atyp = inp.readUnsignedByte()
            when (atyp) {
                0x01 -> inp.readFully(ByteArray(4))
                0x03 -> {
                    val dLen = inp.readUnsignedByte()
                    inp.readFully(ByteArray(dLen))
                }
                0x04 -> inp.readFully(ByteArray(16))
                else -> throw IOException("tsnet SOCKS5 unknown reply ATYP=$atyp")
            }
            inp.readFully(ByteArray(2)) // BND.PORT
            if (repVer != 0x05 || repCode != 0x00) {
                throw IOException("tsnet SOCKS5 dial $cleanHost:$targetPort failed (rep=$repCode)")
            }
            sock
        } catch (_: Throwable) {
            runCatching { sock?.close() }
            null
        }
    }

    internal fun encodeSocks5ConnectRequest(cleanHost: String, port: Int): ByteArray {
        val ipv4Bytes = parseIpv4LiteralBytes(cleanHost)
        val portHi = ((port ushr 8) and 0xFF).toByte()
        val portLo = (port and 0xFF).toByte()
        if (ipv4Bytes != null) {
            return byteArrayOf(
                0x05, 0x01, 0x00, 0x01,
                ipv4Bytes[0], ipv4Bytes[1], ipv4Bytes[2], ipv4Bytes[3],
                portHi, portLo,
            )
        }
        if (cleanHost.contains(':')) {
            val v6 = runCatching { InetAddress.getByName(cleanHost).address }.getOrNull()
            if (v6 != null && v6.size == 16) {
                val pkt = ByteArray(4 + 16 + 2)
                pkt[0] = 0x05
                pkt[1] = 0x01
                pkt[2] = 0x00
                pkt[3] = 0x04
                System.arraycopy(v6, 0, pkt, 4, 16)
                pkt[20] = portHi
                pkt[21] = portLo
                return pkt
            }
        }
        val hostBytes = cleanHost.toByteArray(Charsets.UTF_8)
        require(hostBytes.size in 1..255) { "Invalid SOCKS5 domain length: ${hostBytes.size}" }
        val pkt = ByteArray(4 + 1 + hostBytes.size + 2)
        pkt[0] = 0x05
        pkt[1] = 0x01
        pkt[2] = 0x00
        pkt[3] = 0x03
        pkt[4] = hostBytes.size.toByte()
        System.arraycopy(hostBytes, 0, pkt, 5, hostBytes.size)
        pkt[5 + hostBytes.size] = portHi
        pkt[6 + hostBytes.size] = portLo
        return pkt
    }

    private fun parseIpv4LiteralBytes(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = ByteArray(4)
        for (i in 0..3) {
            val v = parts[i].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v.toByte()
        }
        return out
    }

    /**
     * Probes online peers in the authenticated Tailnet to auto-discover computers running `milod`
     * so users can connect in 1 tap without typing any 100.x IP address.
     */
    fun discoverTailnetMiloHosts(
        defaultPort: Int = 8787,
        timeoutMs: Int = 1800,
    ): List<NearbyHostCandidate> {
        if (!isRunning) return emptyList()
        val peers = currentStatus.peers.filter { it.online && it.primaryIp.isNotBlank() }.take(16)
        if (peers.isEmpty()) return emptyList()

        val found = java.util.concurrent.ConcurrentHashMap<String, NearbyHostCandidate>()
        val latch = CountDownLatch(peers.size)
        for (peer in peers) {
            discoveryPool.execute {
                try {
                    val ip = peer.primaryIp
                    val fmtHost = if (ip.contains(':') && !ip.startsWith("[")) "[$ip]" else ip
                    val resp = MiloHostDiscovery.lanAwareHttpRequest(
                        method = "GET",
                        urlStr = "http://$fmtHost:$defaultPort/v1/health",
                        jsonBody = null,
                        timeoutMs = timeoutMs,
                    )
                    if (resp != null && resp.first in 200..299) {
                        val json = JSONObject(resp.second)
                        if (json.optBoolean("ok", false)) {
                            val srvId = json.optString("serverId", "").trim()
                            val name = json.optString("name", "").trim().ifBlank { peer.hostName.ifBlank { ip } }
                            val wsUrl = "ws://$fmtHost:$defaultPort/ws"
                            val key = srvId.ifBlank { wsUrl }
                            found[key] = NearbyHostCandidate(
                                serverId = srvId,
                                name = name,
                                osKind = peer.inferredOsKind,
                                wsUrl = wsUrl,
                            )
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    latch.countDown()
                }
            }
        }
        runCatching { latch.await(timeoutMs.toLong() + 250L, TimeUnit.MILLISECONDS) }
        return found.values.sortedBy { it.name.lowercase() }
    }

    private fun registerAndroidNetworkSync(context: Context) {
        if (!netCallbackRegistered.compareAndSet(false, true)) return
        val cm = runCatching { context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull()
            ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        worker.execute { syncPlatformInterfacesSnapshot(context) }
                    }

                    override fun onLost(network: Network) {
                        worker.execute { syncPlatformInterfacesSnapshot(context) }
                    }
                },
            )
        }
    }

    @Suppress("DEPRECATION")
    internal fun syncPlatformInterfacesSnapshot(context: Context) {
        if (!MiloTailscaleBridge.isAvailable) return
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val activeNet = cm.activeNetwork
            val activeLp = activeNet?.let { cm.getLinkProperties(it) }
            var defaultIfName = activeLp?.interfaceName.orEmpty()
            var defaultGw = ""
            if (activeLp != null) {
                for (r in activeLp.routes) {
                    val gw = r.gateway
                    if (r.isDefaultRoute && gw is Inet4Address && !gw.isLoopbackAddress) {
                        defaultGw = gw.hostAddress.orEmpty()
                        break
                    }
                }
            }

            val ifArr = JSONArray()
            var idxCounter = 1
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                val lp = cm.getLinkProperties(net) ?: continue
                val ifName = lp.interfaceName?.trim().orEmpty()
                if (ifName.isEmpty()) continue
                val isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                // Prefer physical Wi-Fi / Cellular as default route hint for magicsock local LAN discovery.
                if (!isVpn && (defaultIfName.isEmpty() || defaultIfName.startsWith("tun"))) {
                    defaultIfName = ifName
                    if (defaultGw.isEmpty()) {
                        for (r in lp.routes) {
                            val gw = r.gateway
                            if (r.isDefaultRoute && gw is Inet4Address && !gw.isLoopbackAddress) {
                                defaultGw = gw.hostAddress.orEmpty()
                                break
                            }
                        }
                    }
                }
                val cidrs = JSONArray()
                for (la in lp.linkAddresses) {
                    val addr = la.address ?: continue
                    if (addr.isLoopbackAddress) continue
                    val hostAddr = addr.hostAddress?.substringBefore('%')?.trim().orEmpty()
                    if (hostAddr.isNotEmpty()) {
                        cidrs.put("$hostAddr/${la.prefixLength}")
                    }
                }
                if (cidrs.length() == 0) continue
                val mtu = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && lp.mtu > 0) lp.mtu else 1500
                ifArr.put(
                    JSONObject().apply {
                        put("name", ifName)
                        put("index", idxCounter++)
                        put("mtu", mtu)
                        put("up", true)
                        put("loopback", false)
                        put("cidrs", cidrs)
                    },
                )
            }
            val payload = JSONObject().apply {
                put("defaultRouteInterface", defaultIfName)
                put("defaultGateway", defaultGw)
                put("interfaces", ifArr)
            }.toString()
            MiloTailscaleBridge.updateInterfaces(payload)
        }
    }
}
