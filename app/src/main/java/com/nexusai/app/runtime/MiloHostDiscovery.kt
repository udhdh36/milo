package com.nexusai.app.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.nexusai.app.model.HostOsKind
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URL
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class TransportKind(val label: String, val shortLabel: String) {
    USB("USB 直连", "USB"),
    SSH("SSH 隧道", "SSH"),
    LAN("局域网直连", "Wi-Fi"),
    TAILSCALE("Tailscale 组网", "远程"),
    TUNNEL("Cloudflare 隧道", "远程"),
    RELAY("NAT 加密中继", "远程"),
}

data class NearbyHostCandidate(
    val serverId: String,
    val name: String,
    val osKind: HostOsKind,
    val wsUrl: String,
    val transportBadge: String = "Wi-Fi",
)

data class DiscoveredHostEndpoint(
    val wsUrl: String,
    val httpBase: String,
    val serverId: String,
    val hostName: String,
    val rttMs: Long,
    val transport: TransportKind = TransportKind.LAN,
)

/**
 * Multi-path Happy Eyeballs host discovery:
 * 1) ADB USB tunnel (127.0.0.1:8787)
 * 2) Explicitly saved LAN / Tailscale 100.x endpoints
 * 3) UDP LAN broadcast ("MILO_DISCOVER_V1" -> port 8788)
 * 4) Android NsdManager Bonjour/mDNS (_milo._tcp.)
 */
object MiloHostDiscovery {

    private val nsdDiscovered = ConcurrentHashMap<String, String>()
    private val nsdLastResolveMs = ConcurrentHashMap<String, Long>()
    private val nsdResolveQueue = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val nsdResolving = AtomicBoolean(false)
    private val probePool = Executors.newFixedThreadPool(8) { r ->
        Thread(r, "milo-probe").apply { isDaemon = true }
    }
    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.DiscoveryListener? = null
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var activeWifiNetwork: Network? = null
    private var wifiNetCallback: ConnectivityManager.NetworkCallback? = null

    fun startWifiNetworkTracking(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val cm = runCatching { ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull() ?: return
        // Synchronously snapshot any existing physical Wi-Fi network so the very first LAN probe binds to wlan0.
        if (activeWifiNetwork == null) {
            activeWifiNetwork = scanActiveWifiNetwork(cm)
        }
        if (wifiNetCallback != null) return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                if (caps == null || (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))) {
                    activeWifiNetwork = network
                }
            }

            override fun onLost(network: Network) {
                if (activeWifiNetwork == network) {
                    activeWifiNetwork = scanActiveWifiNetwork(cm)
                }
            }
        }
        wifiNetCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    @Suppress("DEPRECATION")
    private fun scanActiveWifiNetwork(cm: ConnectivityManager): Network? = runCatching {
        cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }.getOrNull()

    fun findActiveWifiNetwork(): Network? {
        activeWifiNetwork?.let { cached ->
            val ctx = appContext ?: return cached
            val cm = runCatching { ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull()
                ?: return cached
            val caps = runCatching { cm.getNetworkCapabilities(cached) }.getOrNull()
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                return cached
            }
            activeWifiNetwork = null
        }
        val ctx = appContext ?: return null
        val cm = runCatching { ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull() ?: return null
        return scanActiveWifiNetwork(cm).also { activeWifiNetwork = it }
    }

    /**
     * Returns true ONLY for physical RFC1918 / link-local LAN addresses that belong on local Wi-Fi
     * (excluding loopback 127.x, Tailscale CGNAT 100.64-127.x, and public IPs/domains).
     */
    fun isPhysicalLanHost(rawHost: String): Boolean {
        val host = rawHost.trim().removeSurrounding("[", "]").lowercase()
        if (host.isEmpty() || isLoopbackHost(host)) return false
        if (host.endsWith(".local") || host.endsWith(".lan")) return true
        val parts = host.split('.')
        if (parts.size == 4) {
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            val c = parts[2].toIntOrNull() ?: return false
            val d = parts[3].toIntOrNull() ?: return false
            if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
            return a == 10 ||
                (a == 192 && b == 168) ||
                (a == 172 && b in 16..31) ||
                (a == 169 && b == 254)
        }
        return host.startsWith("fe80:")
    }

    fun isCellularOnlyNoWifi(): Boolean {
        val ctx = appContext ?: return false
        val cm = runCatching { ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull()
            ?: return false
        val activeNet = runCatching { cm.activeNetwork }.getOrNull() ?: return false
        val activeCaps = runCatching { cm.getNetworkCapabilities(activeNet) }.getOrNull() ?: return false
        if (activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        ) {
            return false
        }
        // Double-check no physical Wi-Fi network is simultaneously up (e.g. while VPN is active over Wi-Fi).
        if (findActiveWifiNetwork() != null) return false
        return activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    fun hasActiveVpnNetwork(): Boolean {
        val ctx = appContext ?: return false
        val cm = runCatching { ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull()
            ?: return false
        val activeNet = runCatching { cm.activeNetwork }.getOrNull()
        val activeCaps = activeNet?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
        if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return true
        @Suppress("DEPRECATION")
        return runCatching {
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        }.getOrDefault(false)
    }

    /**
     * Attempts to connect a TCP socket bound directly to the physical Wi-Fi Network (`wlan0`),
     * so bypassable Android VPN apps (Clash/Mihomo/Sing-box `tun0`) do not hijack local LAN traffic
     * onto an overseas exit node. Returns null on failure so caller transparently falls back.
     */
    fun openLanBoundTcpSocket(host: String, port: Int, timeoutMs: Int): Socket? {
        return openSmartTcpSocket(host, port, timeoutMs, fallbackToUnbound = false)
    }

    /**
     * Opens a TCP socket with single-budget timeout handling so unreachable RFC1918 LAN IPs
     * never suffer double (wlan0-bound + unbound) timeouts, while still bypassing consumer VPNs
     * when physical Wi-Fi is available and honoring corporate RFC1918 VPNs within the same timeout budget.
     */
    fun openSmartTcpSocket(
        host: String,
        port: Int,
        timeoutMs: Int,
        fallbackToUnbound: Boolean = true,
        useNoProxyForLocal: Boolean = true,
    ): Socket? {
        // Route Tailscale 100.64.0.0/10, fd7a:115c:a1e0::/48, *.ts.net, and Tailnet peer names
        // directly through Milo's built-in userspace tsnet stack (zero VpnService, zero Clash conflict).
        if (MiloTailscaleManager.shouldRouteThroughBuiltIn(host)) {
            val tsSock = MiloTailscaleManager.openSocket(host, port, timeoutMs)
            if (tsSock != null) return tsSock
            if (!fallbackToUnbound) return null
        }

        val isLan = isPhysicalLanHost(host)
        val deadlineNs = System.nanoTime() + timeoutMs.toLong() * 1_000_000L
        if (isLan) {
            val wifiNet = findActiveWifiNetwork()
            if (wifiNet != null) {
                var sock: Socket? = null
                var bindSucceeded = false
                try {
                    sock = Socket(Proxy.NO_PROXY)
                    wifiNet.bindSocket(sock)
                    bindSucceeded = true
                    sock.tcpNoDelay = true
                    sock.soTimeout = timeoutMs
                    sock.connect(InetSocketAddress(host, port), timeoutMs)
                    return sock
                } catch (_: Throwable) {
                    runCatching { sock?.close() }
                }
                if (!fallbackToUnbound) return null
                // If wlan0 itself failed and no VPN is active, an unbound connect would only re-timeout on wlan0.
                if (bindSucceeded && !hasActiveVpnNetwork()) return null
            } else if (!fallbackToUnbound) {
                return null
            } else if (isCellularOnlyNoWifi() && !hasActiveVpnNetwork()) {
                // Physical RFC1918 LAN IPs cannot be reached on pure cellular without a VPN.
                return null
            }
        } else if (!fallbackToUnbound) {
            return null
        }

        val remainingMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
        if (remainingMs < 120) return null
        var sock: Socket? = null
        return try {
            sock = if (useNoProxyForLocal && isPrivateOrLocalHost(host)) Socket(Proxy.NO_PROXY) else Socket()
            sock.tcpNoDelay = true
            sock.soTimeout = remainingMs
            sock.connect(InetSocketAddress(host, port), remainingMs)
            sock
        } catch (_: Throwable) {
            runCatching { sock?.close() }
            null
        }
    }

    private fun drainNsdResolve(mgr: NsdManager) {
        if (!nsdResolving.compareAndSet(false, true)) return
        val next = nsdResolveQueue.poll()
        if (next == null) {
            nsdResolving.set(false)
            return
        }
        val started = runCatching {
            @Suppress("DEPRECATION")
            mgr.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        nsdResolving.set(false)
                        drainNsdResolve(mgr)
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        try {
                            @Suppress("DEPRECATION")
                            val host = serviceInfo.host?.hostAddress ?: return
                            val port = if (serviceInfo.port > 0) serviceInfo.port else 8787
                            val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
                            val url = "ws://$formattedHost:$port/ws"
                            nsdDiscovered[url] = serviceInfo.serviceName ?: "Milo Host"
                        } finally {
                            nsdResolving.set(false)
                            drainNsdResolve(mgr)
                        }
                    }
                },
            )
            true
        }.getOrDefault(false)
        if (!started) {
            nsdResolving.set(false)
            drainNsdResolve(mgr)
        }
    }

    fun startNsdDiscovery(context: Context) {
        startWifiNetworkTracking(context)
        if (nsdListener != null) return
        val mgr = runCatching { context.getSystemService(Context.NSD_SERVICE) as? NsdManager }.getOrNull() ?: return
        nsdManager = mgr
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("_milo")) return
                val key = "${service.serviceType}|${service.serviceName}"
                val now = System.currentTimeMillis()
                val prev = nsdLastResolveMs[key] ?: 0L
                if (now - prev < 15_000L) return
                nsdLastResolveMs[key] = now
                if (nsdResolveQueue.size < 32) {
                    nsdResolveQueue.offer(service)
                    drainNsdResolve(mgr)
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                val key = "${service.serviceType}|${service.serviceName}"
                nsdLastResolveMs.remove(key)
            }
            override fun onDiscoveryStopped(serviceType: String) {
                nsdListener = null
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                nsdListener = null
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        nsdListener = listener
        runCatching { mgr.discoverServices("_milo._tcp.", NsdManager.PROTOCOL_DNS_SD, listener) }
    }

    fun stopNsdDiscovery() {
        val mgr = nsdManager
        val listener = nsdListener
        nsdListener = null
        nsdResolveQueue.clear()
        nsdResolving.set(false)
        if (mgr != null && listener != null) {
            runCatching { mgr.stopServiceDiscovery(listener) }
        }
    }

    fun scanUDP(
        timeoutMs: Int = 550,
        ports: IntArray = intArrayOf(8787, 8788),
        expectedServerId: String = "",
        earlyExitOnFirstMatch: Boolean = expectedServerId.isNotBlank(),
        onEndpointDiscovered: ((String) -> Unit)? = null,
    ): List<String> {
        if (isCellularOnlyNoWifi()) return emptyList()
        val found = linkedSetOf<String>()
        val expectedClean = expectedServerId.trim()
        runCatching {
            DatagramSocket().use { sock ->
                findActiveWifiNetwork()?.let { wifiNet -> runCatching { wifiNet.bindSocket(sock) } }
                sock.broadcast = true
                sock.soTimeout = timeoutMs
                val req = "MILO_DISCOVER_V1".toByteArray(Charsets.UTF_8)

                val targets = linkedSetOf(
                    InetAddress.getByName("255.255.255.255"),
                    InetAddress.getByName("127.0.0.1"),
                )
                runCatching {
                    val en = NetworkInterface.getNetworkInterfaces()
                    while (en.hasMoreElements()) {
                        val ni = en.nextElement()
                        if (!ni.isUp || ni.isLoopback) continue
                        for (ia in ni.interfaceAddresses) {
                            ia.broadcast?.let { targets.add(it) }
                        }
                    }
                }
                for (port in ports) {
                    for (t in targets) {
                        runCatching { sock.send(DatagramPacket(req, req.size, t, port)) }
                    }
                }

                var deadline = System.currentTimeMillis() + timeoutMs
                var narrowedAfterFirstHit = false
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    val left = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(10)
                    sock.soTimeout = left
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(pkt)
                        val msg = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                        val json = JSONObject(msg)
                        val serverId = json.optString("serverId", "").trim()
                        val kind = json.optString("kind", "")
                        if (serverId.isNotEmpty() || kind == "MILO_ANNOUNCE_V1") {
                            val port = json.optInt("port", 8787)
                            val senderIp = pkt.address?.hostAddress
                            if (!senderIp.isNullOrBlank()) {
                                val ep = "ws://$senderIp:$port/ws"
                                if (found.add(ep)) onEndpointDiscovered?.invoke(ep)
                            }
                            for (arrKey in arrayOf("addrs", "endpoints", "tailscaleEndpoints")) {
                                val eps = json.optJSONArray(arrKey)
                                if (eps != null) {
                                    for (i in 0 until eps.length()) {
                                        val ep = eps.optString(i)
                                        if (ep.startsWith("ws://") || ep.startsWith("wss://")) {
                                            if (found.add(ep)) onEndpointDiscovered?.invoke(ep)
                                        }
                                    }
                                }
                            }
                            val tun = json.optString("tunnelUrl", "")
                            if (tun.startsWith("ws://") || tun.startsWith("wss://") || tun.startsWith("http://") || tun.startsWith("https://")) {
                                normalizeWSUrl(tun)?.let { ep ->
                                    if (found.add(ep)) onEndpointDiscovered?.invoke(ep)
                                }
                            }
                            // Early exit immediately as soon as the target host responds over UDP!
                            if (expectedClean.isNotEmpty() && serverId == expectedClean) {
                                break
                            }
                            if (earlyExitOnFirstMatch && expectedClean.isEmpty() && found.isNotEmpty()) {
                                break
                            }
                            // Otherwise tighten remaining window to 90ms so multiple LAN hosts still answer quickly.
                            if (!narrowedAfterFirstHit && found.isNotEmpty()) {
                                narrowedAfterFirstHit = true
                                deadline = minOf(deadline, System.currentTimeMillis() + 90L)
                            }
                        }
                    } catch (_: Throwable) {
                        break
                    }
                }
            }
        }
        return found.toList()
    }

    /**
     * Discovers nearby hosts over UDP broadcast + mDNS with human-readable name and OS icon,
     * deduplicated by serverId (or normalized endpoint when serverId is absent).
     */
    fun scanNearbyHosts(
        timeoutMs: Int = 700,
        ports: IntArray = intArrayOf(8787, 8788),
    ): List<NearbyHostCandidate> {
        val byKey = LinkedHashMap<String, NearbyHostCandidate>()
        var tailnetFound: List<NearbyHostCandidate> = emptyList()
        val tailnetLatch = if (MiloTailscaleManager.isRunning) {
            CountDownLatch(1).also { latch ->
                probePool.execute {
                    try {
                        tailnetFound = MiloTailscaleManager.discoverTailnetMiloHosts(
                            timeoutMs = maxOf(timeoutMs + 600, 1400),
                        )
                    } finally {
                        latch.countDown()
                    }
                }
            }
        } else {
            null
        }
        runCatching {
            DatagramSocket().use { sock ->
                findActiveWifiNetwork()?.let { wifiNet -> runCatching { wifiNet.bindSocket(sock) } }
                sock.broadcast = true
                sock.soTimeout = timeoutMs
                val req = "MILO_DISCOVER_V1".toByteArray(Charsets.UTF_8)

                val targets = linkedSetOf(
                    InetAddress.getByName("255.255.255.255"),
                    InetAddress.getByName("127.0.0.1"),
                )
                runCatching {
                    val en = NetworkInterface.getNetworkInterfaces()
                    while (en.hasMoreElements()) {
                        val ni = en.nextElement()
                        if (!ni.isUp || ni.isLoopback) continue
                        for (ia in ni.interfaceAddresses) {
                            ia.broadcast?.let { targets.add(it) }
                        }
                    }
                }
                for (port in ports) {
                    for (t in targets) {
                        runCatching { sock.send(DatagramPacket(req, req.size, t, port)) }
                    }
                }

                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    val left = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(10)
                    sock.soTimeout = left
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(pkt)
                        val msg = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                        val json = JSONObject(msg)
                        val serverId = json.optString("serverId", "").trim()
                        val kind = json.optString("kind", "")
                        if (serverId.isNotEmpty() || kind == "MILO_ANNOUNCE_V1") {
                            val port = json.optInt("port", 8787)
                            val senderIp = pkt.address?.hostAddress?.trim().orEmpty()
                            val firstAddr = buildList {
                                if (senderIp.isNotEmpty()) {
                                    val fmtHost = if (senderIp.contains(':') && !senderIp.startsWith("[")) "[$senderIp]" else senderIp
                                    add("ws://$fmtHost:$port/ws")
                                }
                                for (arrKey in arrayOf("addrs", "endpoints")) {
                                    val eps = json.optJSONArray(arrKey)
                                    if (eps != null) {
                                        for (i in 0 until eps.length()) {
                                            val ep = eps.optString(i).trim()
                                            if (ep.startsWith("ws://") || ep.startsWith("wss://")) add(ep)
                                        }
                                    }
                                }
                            }.firstOrNull() ?: continue
                            val rawName = json.optString("name", "").trim()
                            val fallbackLabel = firstAddr.removePrefix("ws://").removePrefix("wss://").removeSuffix("/ws")
                            val osStr = json.optString("osKind", "MACOS").uppercase()
                            val osKind = runCatching { HostOsKind.valueOf(osStr) }.getOrDefault(HostOsKind.MACOS)
                            val dedupKey = serverId.ifEmpty { firstAddr }
                            if (!byKey.containsKey(dedupKey)) {
                                byKey[dedupKey] = NearbyHostCandidate(
                                    serverId = serverId,
                                    name = rawName.ifBlank { fallbackLabel },
                                    osKind = osKind,
                                    wsUrl = firstAddr,
                                )
                            }
                        }
                    } catch (_: Throwable) {
                        break
                    }
                }
            }
        }
        for ((url, serviceName) in nsdDiscovered) {
            if (byKey.values.none { it.wsUrl == url }) {
                val cleanName = serviceName.trim().ifBlank {
                    url.removePrefix("ws://").removePrefix("wss://").removeSuffix("/ws")
                }
                byKey[url] = NearbyHostCandidate(
                    serverId = "",
                    name = cleanName,
                    osKind = HostOsKind.MACOS,
                    wsUrl = url,
                )
            }
        }
        if (tailnetLatch != null) {
            runCatching { tailnetLatch.await(1600L, TimeUnit.MILLISECONDS) }
            for (cand in tailnetFound) {
                val dedupKey = cand.serverId.ifEmpty { cand.wsUrl }
                if (!byKey.containsKey(dedupKey) && byKey.values.none { it.wsUrl == cand.wsUrl }) {
                    byKey[dedupKey] = cand.copy(transportBadge = "Tailscale")
                }
            }
        }
        return byKey.values.toList()
    }

    private fun isAndroidEmulator(): Boolean = runCatching {
        val fp = android.os.Build.FINGERPRINT.orEmpty()
        val hw = android.os.Build.HARDWARE.orEmpty()
        fp.contains("generic", ignoreCase = true) ||
            fp.contains("emulator", ignoreCase = true) ||
            hw.contains("ranchu", ignoreCase = true) ||
            hw.contains("goldfish", ignoreCase = true)
    }.getOrDefault(false)

    fun probeFastest(
        explicitSeeds: List<String> = emptyList(),
        includeUDPScan: Boolean = true,
        probeTimeoutMs: Int = 1400,
        expectedServerId: String = "",
        returnOnFirstLanHit: Boolean = false,
    ): List<DiscoveredHostEndpoint> {
        val cellularOnly = isCellularOnlyNoWifi()
        val hasVpn = if (cellularOnly) hasActiveVpnNetwork() else false
        val seedCandidates = linkedSetOf<String>()
        seedCandidates.add("ws://127.0.0.1:8787/ws")
        if (isAndroidEmulator()) {
            seedCandidates.add("ws://10.0.2.2:8787/ws")
        }
        explicitSeeds.forEach { normalizeWSUrl(it)?.let(seedCandidates::add) }
        if (MiloTailscaleManager.isRunning) {
            MiloTailscaleManager.currentStatus.peers
                .filter { it.online && it.primaryIp.isNotBlank() }
                .take(12)
                .forEach { peer ->
                    val ip = peer.primaryIp
                    val fmtHost = if (ip.contains(':') && !ip.startsWith("[")) "[$ip]" else ip
                    seedCandidates.add("ws://$fmtHost:8787/ws")
                }
        }
        if (!cellularOnly) {
            nsdDiscovered.keys.forEach { seedCandidates.add(it) }
        }

        val submitted = ConcurrentHashMap.newKeySet<String>()
        val results = ConcurrentHashMap<String, DiscoveredHostEndpoint>()
        val expectedClean = expectedServerId.trim()
        val doneLatch = CountDownLatch(1)
        val inFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val closed = AtomicBoolean(false)
        var maxEffectiveTimeout = probeTimeoutMs

        fun maybeSignalDone() {
            if (inFlight.get() <= 0) {
                doneLatch.countDown()
            }
        }

        fun submitProbe(rawWs: String) {
            val ws = normalizeWSUrl(rawWs) ?: return
            if (ws.contains("/v1/relay/")) return
            val host = runCatching { URI(toHTTPBase(ws)).host.orEmpty() }.getOrDefault("")
            if (cellularOnly && !hasVpn && isPhysicalLanHost(host)) return
            if (!submitted.add(ws)) return

            val transport = classifyTransport(ws)
            // Tailscale / Cloudflare tunnel / SSH over 5G/proxy often needs > 900ms on first packet wake.
            val effectiveTimeout = when (transport) {
                TransportKind.TAILSCALE, TransportKind.TUNNEL, TransportKind.SSH -> maxOf(probeTimeoutMs, 2400)
                else -> probeTimeoutMs
            }
            if (effectiveTimeout > maxEffectiveTimeout) maxEffectiveTimeout = effectiveTimeout
            inFlight.incrementAndGet()
            probePool.execute {
                try {
                    if (closed.get()) return@execute
                    val httpBase = toHTTPBase(ws)
                    val t0 = System.nanoTime()
                    val resp = lanAwareHttpRequest("GET", "$httpBase/v1/health", null, effectiveTimeout)
                    if (resp != null && resp.first in 200..299) {
                        val json = JSONObject(resp.second)
                        if (json.optBoolean("ok", false)) {
                            val rtt = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                            val srvId = json.optString("serverId", "").trim()
                            val ep = DiscoveredHostEndpoint(
                                wsUrl = ws,
                                httpBase = httpBase,
                                serverId = srvId,
                                hostName = json.optString("name", "Milo Host"),
                                rttMs = rtt,
                                transport = transport,
                            )
                            results[ws] = ep
                            val isLanHit = transport == TransportKind.LAN || transport == TransportKind.USB
                            val matchesTarget = expectedClean.isEmpty() || srvId == expectedClean
                            if (returnOnFirstLanHit && isLanHit && matchesTarget) {
                                closed.set(true)
                                doneLatch.countDown()
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    inFlight.decrementAndGet()
                    maybeSignalDone()
                }
            }
        }

        val runUdp = includeUDPScan && !cellularOnly
        // Reserve a slot for parallel UDP scan so inFlight never hits 0 before UDP finishes.
        if (runUdp) {
            inFlight.incrementAndGet()
        }
        for (ws in seedCandidates) {
            submitProbe(ws)
        }
        if (runUdp) {
            probePool.execute {
                try {
                    if (!closed.get()) {
                        scanUDP(
                            timeoutMs = 450,
                            expectedServerId = expectedClean,
                            earlyExitOnFirstMatch = expectedClean.isNotEmpty(),
                            onEndpointDiscovered = { ep ->
                                if (!closed.get()) submitProbe(ep)
                            },
                        )
                    }
                } finally {
                    inFlight.decrementAndGet()
                    maybeSignalDone()
                }
            }
        }
        if (submitted.isEmpty() && !runUdp) return emptyList()
        maybeSignalDone()
        runCatching { doneLatch.await(maxEffectiveTimeout.toLong() + 250L, TimeUnit.MILLISECONDS) }
        closed.set(true)
        return results.values.sortedWith(
            compareBy<DiscoveredHostEndpoint> {
                if (it.transport == TransportKind.LAN || it.transport == TransportKind.USB) 0 else 1
            }.thenBy { it.rttMs },
        )
    }

    /**
     * Happy-Eyeballs fast-first probe: races all direct endpoints (and optional UDP broadcast)
     * in parallel and returns the instant the FIRST reachable endpoint matching [expectedServerId]
     * responds HTTP 200, instead of waiting for unreachable LAN/Docker IPs to time out.
     */
    fun probeFirstReachable(
        candidates: List<String>,
        expectedServerId: String = "",
        timeoutMs: Int = 2400,
        includeUDPScan: Boolean = false,
    ): DiscoveredHostEndpoint? {
        val cellularOnly = isCellularOnlyNoWifi()
        val hasVpn = if (cellularOnly) hasActiveVpnNetwork() else false
        val direct = candidates
            .mapNotNull { normalizeWSUrl(it) }
            .filterNot { it.contains("/v1/relay/") }
            .filterNot { ws ->
                if (!cellularOnly || hasVpn) return@filterNot false
                val host = runCatching { URI(toHTTPBase(ws)).host.orEmpty() }.getOrDefault("")
                isPhysicalLanHost(host)
            }
            .distinct()
        val runUdp = includeUDPScan && !cellularOnly
        if (direct.isEmpty() && !runUdp) return null

        val submitted = ConcurrentHashMap.newKeySet<String>()
        val winner = java.util.concurrent.atomic.AtomicReference<DiscoveredHostEndpoint?>(null)
        val remaining = java.util.concurrent.atomic.AtomicInteger(0)
        val doneLatch = CountDownLatch(1)
        var maxEffectiveTimeout = timeoutMs

        fun finishOne() {
            if (remaining.decrementAndGet() <= 0) {
                doneLatch.countDown()
            }
        }

        fun submitProbe(ws: String) {
            val norm = normalizeWSUrl(ws) ?: return
            if (norm.contains("/v1/relay/") || !submitted.add(norm)) return
            val transport = classifyTransport(norm)
            val effectiveTimeout = when (transport) {
                TransportKind.TAILSCALE, TransportKind.TUNNEL, TransportKind.SSH -> maxOf(timeoutMs, 2600)
                else -> minOf(timeoutMs, 1500)
            }
            if (effectiveTimeout > maxEffectiveTimeout) maxEffectiveTimeout = effectiveTimeout
            remaining.incrementAndGet()
            probePool.execute {
                try {
                    if (winner.get() != null) return@execute
                    val httpBase = toHTTPBase(norm)
                    val t0 = System.nanoTime()
                    val resp = lanAwareHttpRequest("GET", "$httpBase/v1/health", null, effectiveTimeout)
                    if (resp != null && resp.first in 200..299) {
                        val json = JSONObject(resp.second)
                        if (json.optBoolean("ok", false)) {
                            val srvId = json.optString("serverId", "").trim()
                            if (expectedServerId.isBlank() || srvId.isBlank() || srvId == expectedServerId) {
                                val rtt = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                                val ep = DiscoveredHostEndpoint(
                                    wsUrl = norm,
                                    httpBase = httpBase,
                                    serverId = srvId,
                                    hostName = json.optString("name", "Milo Host"),
                                    rttMs = rtt,
                                    transport = transport,
                                )
                                if (winner.compareAndSet(null, ep)) {
                                    doneLatch.countDown()
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    finishOne()
                }
            }
        }

        if (runUdp) remaining.incrementAndGet()
        for (ws in direct) submitProbe(ws)
        if (runUdp) {
            probePool.execute {
                try {
                    if (winner.get() == null) {
                        scanUDP(
                            timeoutMs = minOf(450, timeoutMs),
                            expectedServerId = expectedServerId,
                            earlyExitOnFirstMatch = expectedServerId.isNotBlank(),
                            onEndpointDiscovered = { ep ->
                                if (winner.get() == null) submitProbe(ep)
                            },
                        )
                    }
                } finally {
                    finishOne()
                }
            }
        }
        if (remaining.get() <= 0) return winner.get()
        runCatching { doneLatch.await(maxEffectiveTimeout.toLong() + 200L, TimeUnit.MILLISECONDS) }
        return winner.get()
    }

    fun sanitizeDirectAddressInput(raw: String): String {
        var s = raw.trim()
        while (s.length >= 2 && (
            (s.startsWith("\"") && s.endsWith("\"")) ||
                (s.startsWith("'") && s.endsWith("'")) ||
                (s.startsWith("“") && s.endsWith("”"))
            )
        ) {
            s = s.substring(1, s.length - 1).trim()
        }
        val lower = s.lowercase()
        if (lower.startsWith("milo://") || lower.contains("#offer=") || lower.contains("offer=")) {
            return s
        }
        s = s
            .replace('：', ':')
            .replace('。', '.')
            .replace('．', '.')
            .replace('／', '/')
            .replace('［', '[')
            .replace('］', ']')
            .replace('\u3000', ' ')
        return s.trim()
    }

    fun isValidSingleLabelHostname(rawHost: String): Boolean {
        val h = rawHost.trim()
        if (h.isEmpty() || h.length > 63 || h.contains('.') || h.contains(':') || h.contains('/')) return false
        if (h.startsWith('-') || h.endsWith('-')) return false
        var hasLetter = false
        for (ch in h) {
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' -> hasLetter = true
                ch in '0'..'9' || ch == '-' -> {}
                else -> return false
            }
        }
        return hasLetter
    }

    fun isTailscaleHost(rawHost: String): Boolean {
        val host = rawHost.trim().removeSurrounding("[", "]").substringBefore('%').lowercase()
        if (host.isEmpty()) return false
        if (host.endsWith(".ts.net") || host.endsWith(".tailscale.net") || host.contains(".ts.net")) return true
        val parts = host.split('.')
        if (parts.size == 4) {
            val a = parts[0].toIntOrNull()
            val b = parts[1].toIntOrNull()
            val c = parts[2].toIntOrNull()
            val d = parts[3].toIntOrNull()
            if (a != null && b != null && c != null && d != null &&
                a == 100 && b in 64..127 && c in 0..255 && d in 0..255
            ) {
                return true
            }
        }
        if (host.startsWith("fd7a:115c:a1e0:")) return true
        return false
    }

    fun isLoopbackHost(rawHost: String): Boolean {
        val host = rawHost.trim().removeSurrounding("[", "]").lowercase()
        return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "10.0.2.2" || host == "0:0:0:0:0:0:0:1"
    }

    fun isPrivateOrLocalHost(rawHost: String): Boolean {
        val host = rawHost.trim().removeSurrounding("[", "]").substringBefore('%').lowercase()
        if (host.isEmpty()) return false
        if (isLoopbackHost(host) || isTailscaleHost(host) || host.endsWith(".local") || host.endsWith(".lan") ||
            host.endsWith(".ts.net") || MiloTailscaleManager.isTailscaleAddressOrPeer(host)
        ) return true
        if (isValidSingleLabelHostname(host)) return true
        val parts = host.split('.')
        if (parts.size == 4) {
            val a = parts[0].toIntOrNull()
            val b = parts[1].toIntOrNull()
            val c = parts[2].toIntOrNull()
            val d = parts[3].toIntOrNull()
            if (a != null && b != null && c != null && d != null && a in 0..255 && b in 0..255 && c in 0..255 && d in 0..255) {
                if (a == 10 || a == 127) return true
                if (a == 192 && b == 168) return true
                if (a == 172 && b in 16..31) return true
                if (a == 169 && b == 254) return true
                if (a == 100 && b in 64..127) return true
            }
        }
        if (host.contains(':') && (host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd"))) return true
        return false
    }

    /**
     * Performs a bounded JSON HTTP request for Milo pairing/health endpoints.
     * For private LAN / Tailscale `http://` targets, uses a direct Socket HTTP/1.1 request so
     * Android's global `cleartextTrafficPermitted="false"` NetworkSecurityConfig remains intact
     * for all public internet traffic while LAN host discovery & pairing still function.
     */
    fun lanAwareHttpRequest(
        method: String,
        urlStr: String,
        jsonBody: String? = null,
        timeoutMs: Int = 4000,
        headers: Map<String, String> = emptyMap(),
    ): Pair<Int, String>? {
        val parsed = runCatching { URI(urlStr) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase().orEmpty()
        if (scheme != "http" && scheme != "https") return null
        val host = parsed.host?.trim().orEmpty()
        if (host.isEmpty()) return null

        // Use HttpURLConnection for HTTPS or explicit loopback (permitted by network_security_config).
        // Always bypass system HTTP proxies for loopback targets (e.g. SSH local port-forwards on 127.0.0.1).
        val loopback = isLoopbackHost(host)
        val localOrPrivate = loopback || isPrivateOrLocalHost(host)
        val useBuiltInTsnet = !loopback && MiloTailscaleManager.shouldRouteThroughBuiltIn(host)
        if ((scheme == "https" && !useBuiltInTsnet) || loopback) {
            var conn: HttpURLConnection? = null
            return try {
                val url = URL(urlStr)
                val opened = if (localOrPrivate) url.openConnection(Proxy.NO_PROXY) else url.openConnection()
                conn = (opened as? HttpURLConnection)?.apply {
                    requestMethod = method
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                    if (jsonBody != null) {
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                    }
                } ?: return null
                if (jsonBody != null) {
                    conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader()?.readText().orEmpty().take(1_048_576)
                code to text
            } finally {
                conn?.disconnect()
            }
        }

        // Only allow raw HTTP/1.1 socket for private LAN / Tailscale hosts (or built-in tsnet HTTPS).
        if (!isPrivateOrLocalHost(host) && !useBuiltInTsnet) return null
        val port = if (parsed.port > 0) parsed.port else if (scheme == "https") 443 else 80
        val cleanHost = host.removeSurrounding("[", "]")
        val pathAndQuery = buildString {
            append(if (parsed.rawPath.isNullOrEmpty()) "/" else parsed.rawPath)
            if (!parsed.rawQuery.isNullOrEmpty()) append('?').append(parsed.rawQuery)
        }
        val bodyBytes = jsonBody?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
        val rawSock = openSmartTcpSocket(cleanHost, port, timeoutMs, fallbackToUnbound = true, useNoProxyForLocal = true)
            ?: return null
        val activeSock: Socket = if (scheme == "https") {
            try {
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                (factory.createSocket(rawSock, cleanHost, port, true) as SSLSocket).apply {
                    soTimeout = timeoutMs
                    val params = sslParameters
                    if (!cleanHost.contains(':') && !cleanHost.all { it.isDigit() || it == '.' }) {
                        runCatching { params.serverNames = listOf(SNIHostName(cleanHost)) }
                    }
                    params.endpointIdentificationAlgorithm = "HTTPS"
                    sslParameters = params
                    startHandshake()
                }
            } catch (_: Throwable) {
                runCatching { rawSock.close() }
                return null
            }
        } else {
            rawSock
        }
        activeSock.use { sock ->
            sock.soTimeout = timeoutMs
            val hostBracketed = if (cleanHost.contains(':')) "[$cleanHost]" else cleanHost
            val hostHeader = if (port == 80) hostBracketed else "$hostBracketed:$port"
            val reqHead = buildString {
                append(method).append(' ').append(pathAndQuery).append(" HTTP/1.1\r\n")
                append("Host: ").append(hostHeader).append("\r\n")
                append("Connection: close\r\n")
                headers.forEach { (k, v) ->
                    val cleanK = k.replace("\r", "").replace("\n", "")
                    val cleanV = v.replace("\r", "").replace("\n", "")
                    append(cleanK).append(": ").append(cleanV).append("\r\n")
                }
                if (jsonBody != null) {
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                }
                append("\r\n")
            }
            val os = sock.getOutputStream()
            os.write(reqHead.toByteArray(Charsets.UTF_8))
            if (bodyBytes.isNotEmpty()) os.write(bodyBytes)
            os.flush()

            val inp = BufferedInputStream(sock.getInputStream(), 16384)
            val headerBuf = ByteArrayOutputStream()
            var crlfState = 0
            while (headerBuf.size() < 32 * 1024) {
                val b = inp.read()
                if (b < 0) break
                headerBuf.write(b)
                crlfState = when {
                    crlfState == 0 && b == '\r'.code -> 1
                    crlfState == 1 && b == '\n'.code -> 2
                    crlfState == 2 && b == '\r'.code -> 3
                    crlfState == 3 && b == '\n'.code -> 4
                    b == '\r'.code -> 1
                    else -> 0
                }
                if (crlfState == 4) break
            }
            val headerLines = String(headerBuf.toByteArray(), Charsets.UTF_8).split("\r\n")
            val statusCode = headerLines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: return null
            val isChunked = headerLines.any { it.startsWith("Transfer-Encoding:", true) && it.contains("chunked", true) }
            val contentLen = headerLines.firstOrNull { it.startsWith("Content-Length:", true) }
                ?.substringAfter(':')?.trim()?.toIntOrNull()
            val bodyOut = ByteArrayOutputStream()
            val maxBody = 1_048_576
            if (isChunked) {
                while (bodyOut.size() < maxBody) {
                    val lineBuf = StringBuilder()
                    while (true) {
                        val c = inp.read()
                        if (c < 0 || c == '\n'.code) break
                        if (c != '\r'.code) lineBuf.append(c.toChar())
                    }
                    val sz = lineBuf.toString().substringBefore(';').trim().toIntOrNull(16) ?: break
                    if (sz <= 0) break
                    val toRead = minOf(sz, maxBody - bodyOut.size())
                    val chunk = ByteArray(toRead)
                    var off = 0
                    while (off < toRead) {
                        val n = inp.read(chunk, off, toRead - off)
                        if (n <= 0) break
                        off += n
                    }
                    bodyOut.write(chunk, 0, off)
                    // consume trailing CRLF
                    inp.read()
                    inp.read()
                }
            } else {
                val buf = ByteArray(8192)
                var remaining = contentLen ?: maxBody
                while (remaining > 0 && bodyOut.size() < maxBody) {
                    val n = inp.read(buf, 0, minOf(buf.size, remaining, maxBody - bodyOut.size()))
                    if (n <= 0) break
                    bodyOut.write(buf, 0, n)
                    remaining -= n
                }
            }
            return statusCode to String(bodyOut.toByteArray(), Charsets.UTF_8)
        }
    }

    fun classifyTransport(wsUrl: String): TransportKind {
        val norm = normalizeWSUrl(wsUrl) ?: wsUrl
        if (norm.contains("/v1/relay/")) return TransportKind.RELAY
        if (MiloSshTunnelManager.isSshTunnelUrl(norm)) return TransportKind.SSH
        val host = runCatching { URI(toHTTPBase(norm)).host ?: URL(toHTTPBase(norm)).host }.getOrNull().orEmpty()
            .trim()
            .removeSurrounding("[", "]")
            .substringBefore('%')
            .lowercase()
        return when {
            host == "127.0.0.1" || host == "localhost" || host == "10.0.2.2" || host == "::1" -> TransportKind.USB
            isTailscaleHost(host) || MiloTailscaleManager.isTailscaleAddressOrPeer(host) -> TransportKind.TAILSCALE
            isValidSingleLabelHostname(host) -> TransportKind.TAILSCALE
            norm.startsWith("wss://", ignoreCase = true) || host.contains("trycloudflare.com") -> TransportKind.TUNNEL
            isCellularOnlyNoWifi() -> TransportKind.TAILSCALE
            else -> TransportKind.LAN
        }
    }

    private fun ensureDefaultDaemonPortForCleartextWs(wsUrlWithoutQuery: String): String {
        if (!wsUrlWithoutQuery.startsWith("ws://", ignoreCase = true)) return wsUrlWithoutQuery
        val httpForm = "http://" + wsUrlWithoutQuery.substring(5)
        val parsed = runCatching { URI(httpForm) }.getOrNull() ?: return wsUrlWithoutQuery
        if (parsed.port > 0) return wsUrlWithoutQuery
        val host = parsed.host?.trim().orEmpty()
        if (host.isEmpty() || !isPrivateOrLocalHost(host)) return wsUrlWithoutQuery
        val hostWithBrackets = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val path = parsed.rawPath.orEmpty().ifEmpty { "/ws" }
        return "ws://$hostWithBrackets:8787$path"
    }

    fun normalizeWSUrl(raw: String): String? {
        val sanitized = sanitizeDirectAddressInput(raw)
        val trimmed = sanitized.trim().substringBefore('#')
        if (trimmed.isEmpty()) return null
        val qIdx = trimmed.indexOf('?')
        val pathPart = (if (qIdx >= 0) trimmed.substring(0, qIdx) else trimmed).trim().trimEnd('/')
        val querySuffix = if (qIdx >= 0) trimmed.substring(qIdx) else ""
        if (pathPart.isEmpty()) return null
        if (pathPart.startsWith("ws://", ignoreCase = true) || pathPart.startsWith("wss://", ignoreCase = true)) {
            val schemeNormalized = if (pathPart.startsWith("wss://", ignoreCase = true)) {
                "wss://" + pathPart.substring(6)
            } else {
                "ws://" + pathPart.substring(5)
            }
            val fixed = if (schemeNormalized.endsWith("/ws") || schemeNormalized.contains("/v1/relay/")) {
                schemeNormalized
            } else {
                "$schemeNormalized/ws"
            }
            return ensureDefaultDaemonPortForCleartextWs(fixed) + querySuffix
        }
        if (pathPart.startsWith("http://", ignoreCase = true) || pathPart.startsWith("https://", ignoreCase = true)) {
            val base = when {
                pathPart.startsWith("https://", ignoreCase = true) -> "wss://" + pathPart.substring(8)
                else -> "ws://" + pathPart.substring(7)
            }.trimEnd('/')
            val cleanBase = if (base.endsWith("/pair")) base.removeSuffix("/pair") else base
            val fixed = if (cleanBase.endsWith("/ws") || cleanBase.contains("/v1/relay/")) cleanBase else "$cleanBase/ws"
            return ensureDefaultDaemonPortForCleartextWs(fixed) + querySuffix
        }
        val explicitWs = pathPart.endsWith("/ws")
        val hostPortRaw = if (explicitWs) pathPart.removeSuffix("/ws").trimEnd('/') else pathPart
        val bareCandidateHost = hostPortRaw.substringBefore(':')
        if (hostPortRaw.contains(".") ||
            hostPortRaw.contains(":") ||
            hostPortRaw.equals("localhost", ignoreCase = true) ||
            isValidSingleLabelHostname(hostPortRaw) ||
            (bareCandidateHost.isNotEmpty() && MiloTailscaleManager.isTailscaleAddressOrPeer(bareCandidateHost))
        ) {
            val colonCount = hostPortRaw.count { it == ':' }
            val withPort = when {
                hostPortRaw.startsWith("[") -> {
                    if (hostPortRaw.contains("]:")) hostPortRaw else "$hostPortRaw:8787"
                }
                colonCount > 1 -> "[$hostPortRaw]:8787"
                colonCount == 1 -> hostPortRaw
                else -> "$hostPortRaw:8787"
            }
            return "ws://$withPort/ws$querySuffix"
        }
        return null
    }

    fun toHTTPBase(wsUrl: String): String {
        val noPath = wsUrl
            .replaceFirst("wss://", "https://")
            .replaceFirst("ws://", "http://")
            .substringBefore("/ws")
            .substringBefore("/v1/relay")
        return noPath.trimEnd('/')
    }
}
