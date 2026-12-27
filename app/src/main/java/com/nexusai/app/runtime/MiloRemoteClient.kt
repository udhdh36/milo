package com.nexusai.app.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import com.nexusai.app.core.CounterReplayWindow
import com.nexusai.app.core.L
import com.nexusai.app.core.NativePhysicsEngine
import com.nexusai.app.model.ComposerAttachment
import com.nexusai.app.model.ConnectedDevice
import com.nexusai.app.model.GitStatusSummary
import com.nexusai.app.model.HostOsKind
import com.nexusai.app.model.PullRequestSummary
import com.nexusai.app.model.WorkspaceScript
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.net.Uri
import android.webkit.MimeTypeMap
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.thread

data class WireNotifyEvent(
    val kind: String,
    val title: String,
    val body: String,
    val targetId: String,
    val targetType: String = "",
    val senderId: String = "",
    val senderName: String = "",
    val senderAvatarStyle: String = "",
    val senderAvatarColor: String = "",
    val conversationName: String = "",
    val topicId: String = "",
    val sideChatId: String = "",
    val bubbleId: String = "",
    val projectId: String = "",
    val isGroup: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class WireTurnPhaseEvent(
    val targetType: String, // "session" | "bot"
    val phase: String,      // "connected"
    val sessionId: String = "",
    val messageId: String = "",
    val botConvId: String = "",
    val topicId: String = "",
    val sideChatId: String = "",
    val bubbleId: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
)

interface MiloSyncListener {
    fun onSnapshotReceived(snapshot: WireSnapshotPayload)
    fun onDeltaReceived(delta: WireDeltaPayload)
    fun onNotifyReceived(event: WireNotifyEvent)
    fun onTurnPhaseReceived(event: WireTurnPhaseEvent) {}
    fun onConnectionChanged(connected: Boolean, activeUrl: String?, serverId: String?, rttMs: Long?)
    fun onStandbySnapshotReceived(snapshot: WireSnapshotPayload) {}
    fun onStandbyStateChanged() {}
    fun onSyncCatchUpCompleted(serverId: String?) {}
    fun onAutoConnectFailed(hostName: String?) {}
}

/**
 * High-performance mobile client managing:
 * - Multi-path host discovery (ADB 127.0.0.1, UDP LAN scan, NsdManager _milo._tcp., Tailscale/saved hosts)
 * - X25519 + C++20 NEON ChaCha20-Poly1305 end-to-end encryption
 * - Rev-gap incremental catch-up ("hello" with lastRev)
 * - Offline outbound queue drained immediately upon reconnect
 * - ConnectivityManager fast-path reconnect + 24ms main-thread chunk coalescing
 */
object MiloRemoteClient {

    private const val PREFS_NAME = "milo_remote_prefs"
    private const val PAIRED_PREFS = "milo_paired_hosts"
    private const val KEY_PAIRED_JSON = "hosts_json"
    private const val KEY_LAST_WS_URL = "last_ws_url"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_DEVICE_TOKEN = "device_token"
    private const val KEY_PINNED_PUBKEY = "pinned_host_pubkey"
    private const val KEY_CLIENT_PRIV_B64 = "client_x25519_priv_b64"
    private const val KEY_CLIENT_PUB_B64 = "client_x25519_pub_b64"

    data class PairedHostRecord(
        val id: String,
        val name: String,
        val wsUrl: String,
        val deviceToken: String,
        val serverId: String,
        val hostPubKey: String,
        val osKind: HostOsKind,
        val endpoints: List<String> = emptyList(),
        val tailscaleEndpoints: List<String> = emptyList(),
        val tunnelUrl: String = "",
        val relayUrl: String = "",
        val safetyFingerprint: String = "",
    )

    data class PairExchangeResult(
        val ok: Boolean,
        val hostId: String = "",
        val hostName: String = "",
        val wsUrl: String = "",
        val serverId: String = "",
        val osKind: HostOsKind = HostOsKind.MACOS,
        val token: String = "",
        val error: String = "",
        val safetyFingerprint: String = "",
        val pendingApproval: Boolean = false,
        val approvalCode: String = "",
        val transport: TransportKind = TransportKind.LAN,
    )

    data class DirectConnectResult(
        val ok: Boolean,
        val hostId: String = "",
        val hostName: String = "",
        val wsUrl: String = "",
        val serverId: String = "",
        val osKind: HostOsKind = HostOsKind.MACOS,
        val transport: TransportKind = TransportKind.LAN,
        val rttMs: Long? = null,
        val needsPairing: Boolean = false,
        val error: String = "",
    )

    private val mainHandler: Handler? = runCatching {
        Looper.getMainLooper()?.let { Handler(it) }
    }.getOrNull()

    private val rng = SecureRandom()
    private val started = AtomicBoolean(false)
    private val discoverLoopRunning = AtomicBoolean(false)
    private val handshaking = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)
    private val lastRev = AtomicLong(0L)
    private val reqCounter = AtomicLong(0L)
    private val sendSeq = AtomicLong(0L)
    private val lastResyncRequestMs = AtomicLong(0L)
    private val sendCryptoLock = Any()
    private val socketLock = Any()
    private val rpcWriteExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "milo-rpc-send").apply { isDaemon = true }
    }
    private val rpcAsyncThreadIdx = AtomicInteger(0)
    private val rpcAsyncExecutor = ThreadPoolExecutor(
        2,
        8,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(256),
        { r -> Thread(r, "milo-rpc-async-${rpcAsyncThreadIdx.incrementAndGet()}").apply { isDaemon = true } },
        { r, _ -> thread(name = "milo-rpc-overflow", isDaemon = true) { r.run() } },
    ).apply { allowCoreThreadTimeOut(true) }

    // In-memory authoritative caches eliminate repeated AndroidKeyStore TEE Binder IPC + AES-GCM decryption
    // on hot paths while keeping JVM unit tests (appCtx == null) consistent.
    private val keyStoreLock = Any()
    @Volatile private var cachedAesKey: SecretKey? = null
    @Volatile private var keyStoreUnavailable: Boolean = false
    private val decryptedPrefCache = ConcurrentHashMap<String, String>()
    private const val MISSING_PREF_SENTINEL = "\u0000__MILO_PREF_MISSING__"
    @Volatile private var pairedHostsCacheLoaded: Boolean = false
    @Volatile private var cachedIdentityKeyPair: NativeX25519KeyPair? = null

    @Volatile private var memClientPrivB64: String? = null
    @Volatile private var memClientPubB64: String? = null
    @Volatile private var memDeviceId: String? = null
    @Volatile private var memDeviceToken: String? = null
    @Volatile private var memLocalAuthToken: String? = null
    @Volatile private var memPinnedPubKey: String? = null
    @Volatile private var memLastWsUrl: String? = null
    private val memPairedHosts = mutableListOf<PairedHostRecord>()

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var listener: MiloSyncListener? = null

    @Volatile
    private var socket: MiloWebSocket? = null

    @Volatile
    private var activeWsUrl: String? = null

    @Volatile
    private var activeServerId: String? = null

    @Volatile
    var activeSafetyCode: String = ""
        private set

    @Volatile
    var activeE2EEProtocol: String = ""
        private set

    @Volatile
    var activeTransportKind: TransportKind = TransportKind.LAN
        private set

    @Volatile
    var lastHandshakeClientNonce: String = ""
        private set

    @Volatile
    var lastHandshakeEphemeralPubB64: String = ""
        private set

    @Volatile
    private var e2eeKey: ByteArray? = null

    @Volatile
    private var c2sKey: ByteArray? = null

    @Volatile
    private var s2cKey: ByteArray? = null

    @Volatile
    private var isNKv2Active: Boolean = false

    @Volatile
    private var isBinaryEnvelopesActive: Boolean = false

    @Volatile
    private var pendingE2EEUpgradeReqId: String? = null

    @Volatile
    private var recvReplayWindow: CounterReplayWindow? = null

    @Volatile
    private var isRelayMode: Boolean = false

    @Volatile
    private var allowNewPairPin: Boolean = false

    @Volatile
    private var relayKeyPair: NativeX25519KeyPair? = null

    @Volatile
    private var relayReadyLatch: CountDownLatch? = null

    @Volatile
    private var pendingRelayOfferToken: String = ""

    @Volatile
    private var pendingRelayRequestApproval: Boolean = false

    @Volatile
    private var pendingRelayDeviceName: String = "Android Phone"

    @Volatile
    private var expectedHostPubKey: String = ""

    @Volatile
    private var expectedTargetServerId: String = ""

    @Volatile
    private var pendingSocketAuthToken: String = ""

    @Volatile
    private var onRelayPairDone: ((PairExchangeResult) -> Unit)? = null

    @Volatile
    private var onDirectConnectDone: ((Boolean, Throwable?) -> Unit)? = null

    private class StandbyHostSession(
        val serverId: String,
        val wsUrl: String,
        val transport: TransportKind,
        val rttMs: Long?,
        val hostPubKey: String,
        val deviceToken: String,
        val socket: MiloWebSocket,
        val c2sKey: ByteArray,
        val s2cKey: ByteArray,
        val sendSeq: AtomicLong,
        val recvReplayWindow: CounterReplayWindow,
        val safetyCode: String,
        val e2eeProtocol: String,
        val binaryEnvelopes: Boolean = false,
        val isRelayMode: Boolean,
        val relayKeyPair: NativeX25519KeyPair?,
        val lastRev: AtomicLong,
        @Volatile var hasPendingDeltas: Boolean = false,
        @Volatile var latestSnapshot: WireSnapshotPayload? = null,
        @Volatile var closed: Boolean = false,
    ) {
        val cryptoLock = Any()

        fun closeAndZero() {
            closed = true
            runCatching { socket.close() }
            synchronized(cryptoLock) {
                c2sKey.fill(0)
                s2cKey.fill(0)
                relayKeyPair?.priv32?.fill(0)
            }
        }
    }

    private const val MAX_STANDBY_HOSTS = 3
    private val standbySessions = ConcurrentHashMap<String, StandbyHostSession>()
    private val warmingServerIds = ConcurrentHashMap.newKeySet<String>()
    private val lastWorkingWsByServer = ConcurrentHashMap<String, String>()

    @Volatile
    private var activeRttMs: Long? = null

    private val directUpgradeInFlight = AtomicBoolean(false)
    private val lastDirectUpgradeProbeMs = AtomicLong(0L)
    private val lastRttPingMs = AtomicLong(0L)

    fun currentRttMs(): Long? = activeRttMs

    fun currentTransportKind(): TransportKind = activeTransportKind

    internal fun shouldTrackOrderedRpcRtt(method: String): Boolean = method == "ping"

    /**
     * Measures pure network + E2EE round-trip time via the zero-queue `ping` RPC without
     * polluting [activeRttMs] with CDP/website navigation latency or tearing down sockets.
     */
    fun refreshRttPingAsync() {
        if (!connected.get()) return
        val now = System.currentTimeMillis()
        val prev = lastRttPingMs.get()
        if (now - prev < 2_000L || !lastRttPingMs.compareAndSet(prev, now)) return
        callRPCOrderedAsync("ping", JSONObject(), timeoutMs = 4_000L) {}
    }

    internal fun recordRttSample(sampleMs: Long) {
        if (sampleMs <= 0L || sampleMs > 5_000L) return
        val prev = activeRttMs
        activeRttMs = if (prev == null || prev <= 0L) {
            sampleMs
        } else if (sampleMs > prev * 2) {
            (prev + sampleMs) / 2L
        } else {
            (prev * 3L + sampleMs) / 4L
        }.coerceAtLeast(1L)
    }

    fun currentTransportHint(): String {
        val kind = activeTransportKind
        val rtt = activeRttMs
        if (rtt != null && rtt > 0L) {
            return when {
                rtt <= 36L && kind != TransportKind.RELAY && kind != TransportKind.TUNNEL -> "lan"
                rtt <= 108L -> "fast"
                rtt <= 225L -> "wan"
                else -> "low_bw"
            }
        }
        return when (kind) {
            TransportKind.USB, TransportKind.LAN -> "lan"
            TransportKind.SSH, TransportKind.TAILSCALE -> "fast"
            TransportKind.TUNNEL, TransportKind.RELAY -> "wan"
        }
    }

    fun currentTransportBadge(): String {
        val kind = activeTransportKind
        val rtt = activeRttMs
        val tag = when (kind) {
            TransportKind.USB -> "USB"
            TransportKind.LAN -> L("局域网", "LAN")
            TransportKind.TAILSCALE -> "Tailscale"
            TransportKind.SSH -> "SSH"
            TransportKind.TUNNEL -> L("隧道", "Tunnel")
            TransportKind.RELAY -> L("中继", "Relay")
        }
        return if (rtt != null && rtt > 0L) "$tag ${rtt}ms" else tag
    }

    /**
     * Non-disruptively checks whether a much faster direct LAN (or lower-RTT direct) route to the
     * currently active host is reachable and hot-upgrades the WebSocket if found.
     */
    fun triggerFasterRouteCheck() {
        maybeUpgradeActiveConnectionToFasterDirect(forceNow = true)
    }

    @Volatile
    private var preferredServerId: String? = null

    private val manualConnectInFlight = AtomicInteger(0)

    fun beginManualConnect() {
        manualConnectInFlight.incrementAndGet()
    }

    fun endManualConnect() {
        manualConnectInFlight.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
    }

    @Volatile
    var lastHotSwapNeedsSync: Boolean = false
        private set

    private val hostSwitchGeneration = AtomicLong(0L)

    fun isHostHotStandby(idOrServerId: String): Boolean {
        val clean = idOrServerId.trim()
        if (clean.isEmpty()) return false
        val st = standbySessions[clean]
            ?: getSavedPairedHosts().firstOrNull { it.id == clean || it.serverId == clean }?.serverId?.let { standbySessions[it] }
        return st != null && !st.closed && st.socket.isOpen
    }

    fun hotStandbyRttMs(idOrServerId: String): Long? {
        val clean = idOrServerId.trim()
        if (clean.isEmpty()) return null
        val st = standbySessions[clean]
            ?: getSavedPairedHosts().firstOrNull { it.id == clean || it.serverId == clean }?.serverId?.let { standbySessions[it] }
        return if (st != null && !st.closed && st.socket.isOpen) st.rttMs else null
    }

    @Volatile
    private var explicitSeeds: List<String> = emptyList()

    private val pendingRpcs = ConcurrentHashMap<String, (JSONObject?) -> Unit>()
    private val outboundQueue = ConcurrentLinkedQueue<Triple<String?, String, JSONObject>>()
    private val inlineMainLock = Any()

    // 24ms streaming chunk coalescer to guarantee 120Hz Compose UI never thrashes
    private val chunkLock = Any()
    private val sessionThinkingBuf = linkedMapOf<Pair<String, String>, StringBuilder>()
    private val sessionChunkBuf = linkedMapOf<Pair<String, String>, StringBuilder>()
    private val botThinkingBuf = linkedMapOf<String, StringBuilder>()
    private val botChunkBuf = linkedMapOf<String, StringBuilder>()

    @Volatile
    private var pendingChunkFlush: Runnable? = null
    private var bufferedRevision = 0L

    val isConnected: Boolean
        get() = connected.get()

    val currentWsUrl: String?
        get() = activeWsUrl

    val currentServerId: String?
        get() = activeServerId

    fun setLocalAuthToken(token: String?) {
        memLocalAuthToken = token?.trim()?.takeIf { it.isNotEmpty() }
    }

    private var netCallback: ConnectivityManager.NetworkCallback? = null

    fun setListener(syncListener: MiloSyncListener?) {
        listener = syncListener
    }

    fun attachAndConnect(context: Context, savedSeeds: List<String> = emptyList()) {
        val ctx = context.applicationContext
        if (appCtx !== ctx) {
            appCtx = ctx
            decryptedPrefCache.clear()
            cachedIdentityKeyPair = null
            synchronized(memPairedHosts) {
                pairedHostsCacheLoaded = false
            }
        }
        explicitSeeds = savedSeeds
        MiloTailscaleManager.init(ctx)
        MiloHostDiscovery.startNsdDiscovery(ctx)
        registerNetworkCallback(ctx)

        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastSaved = prefs.getString(KEY_LAST_WS_URL, null) ?: memLastWsUrl
        val combinedSeeds = buildList {
            if (!lastSaved.isNullOrBlank()) add(lastSaved)
            addAll(savedSeeds)
            getSavedPairedHosts().forEach { rec ->
                addAll(rec.endpoints)
                addAll(rec.tailscaleEndpoints)
                if (rec.tunnelUrl.isNotBlank()) add(rec.tunnelUrl)
                if (rec.wsUrl.isNotBlank() && !rec.wsUrl.contains("/v1/relay/")) add(rec.wsUrl)
            }
        }
        explicitSeeds = combinedSeeds
        started.set(true)
        ensureDiscoveryLoop()
    }

    fun hasPairedRecordForServerId(serverId: String): Boolean {
        val clean = serverId.trim()
        if (clean.isEmpty()) return false
        return getSavedPairedHosts().any { it.serverId == clean && it.deviceToken.isNotBlank() }
    }

    fun connectDirect(wsUrl: String): Boolean {
        val normalized = MiloHostDiscovery.normalizeWSUrl(wsUrl) ?: return false
        hostSwitchGeneration.incrementAndGet()
        started.set(true)
        saveLastWsUrl(normalized)
        val matched = findSavedHostByEndpointOrServerId(normalized, "")
        val authTok = when {
            matched != null && matched.deviceToken.isNotBlank() -> matched.deviceToken
            isLoopbackWsUrl(normalized) -> memLocalAuthToken.orEmpty().ifBlank {
                if (getSavedPairedHosts().isEmpty()) currentDeviceToken().orEmpty() else ""
            }
            getSavedPairedHosts().isEmpty() -> {
                val lastUrl = appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.getString(KEY_LAST_WS_URL, null) ?: memLastWsUrl
                if (lastUrl != null && lastUrl.substringBefore('?') == normalized.substringBefore('?')) currentDeviceToken().orEmpty() else ""
            }
            else -> ""
        }
        if (matched != null) {
            if (matched.serverId.isNotBlank()) preferredServerId = matched.serverId
            if (matched.deviceToken.isNotBlank()) saveDeviceToken(matched.deviceToken)
            savePinnedPubKey(matched.hostPubKey.ifBlank { null })
        }
        openWebSocket(
            normalized,
            rttMs = null,
            expectedPubKey = matched?.hostPubKey.orEmpty(),
            expectedServerId = matched?.serverId.orEmpty(),
            authToken = authTok,
        )
        if (appCtx != null) {
            ensureDiscoveryLoop()
        }
        return true
    }

    /**
     * Smart direct connection for IP / Tailscale / SSH / LAN endpoints without requiring a pairing code
     * when the target computer has already been paired on this phone:
     * 1) Probes /v1/health to identify the target computer's real serverId & name.
     * 2) Looks up the matching SavedPairedHost by serverId (even if connecting via a brand-new Tailscale IP!).
     * 3) Reuses the saved encrypted deviceToken + pinned hostPubKey (fail-closed E2EE).
     * 4) Persists the newly working Tailscale/LAN endpoint onto that host record for automatic future roaming.
     * 5) Returns clear structured status (needsPairing=true on 401/no-token, or exact network error).
     */
    fun connectDirectWithResult(hostOrUrl: String, timeoutMs: Long = 8000L): DirectConnectResult {
        val normalized = MiloHostDiscovery.normalizeWSUrl(hostOrUrl)
            ?: return DirectConnectResult(ok = false, error = L("地址格式不正确，请输入 IP、Tailscale 地址或完整链接", "Invalid address. Enter an IP, Tailscale address, or full URL."))
        val transport = MiloHostDiscovery.classifyTransport(normalized)
        val httpBase = MiloHostDiscovery.toHTTPBase(normalized)

        beginManualConnect()
        try {
            var remoteServerId = ""
            var remoteHostName = ""
            var probeRttMs: Long? = null
            val healthTimeout = when (transport) {
                TransportKind.TAILSCALE, TransportKind.TUNNEL, TransportKind.SSH -> 5500
                else -> 3500
            }
            val probeStart = System.nanoTime()
            val healthResp = try {
                MiloHostDiscovery.lanAwareHttpRequest("GET", "$httpBase/v1/health", null, healthTimeout)
            } catch (t: Throwable) {
                val friendly = when (t) {
                    is java.net.SocketTimeoutException -> L("连接超时，请确认电脑已打开 Milo 且网络互通", "Connection timed out. Ensure Milo is open on your computer and reachable.")
                    is java.net.UnknownHostException -> L("无法解析该地址，请检查拼写或 DNS", "Cannot resolve address. Check spelling or DNS.")
                    is java.net.ConnectException -> L("无法连接到该地址，请确认电脑端 Milo 正在运行", "Cannot connect to address. Ensure Milo is running on your computer.")
                    else -> L("无法连接到目标电脑（${t.message ?: "网络不可达"}）", "Unable to reach target computer (${t.message ?: "network unreachable"})")
                }
                return DirectConnectResult(ok = false, wsUrl = normalized, transport = transport, error = friendly)
            }
            if (healthResp == null || healthResp.first !in 200..299) {
                return DirectConnectResult(
                    ok = false,
                    wsUrl = normalized,
                    transport = transport,
                    error = L("无法连接到目标电脑，请确认电脑已打开 Milo 且网络互通", "Unable to reach target computer. Ensure Milo is open and reachable."),
                )
            }
            probeRttMs = ((System.nanoTime() - probeStart) / 1_000_000L).coerceAtLeast(1L)
            runCatching { JSONObject(healthResp.second) }.getOrNull()?.let { obj ->
                remoteServerId = obj.optString("serverId", "").trim()
                remoteHostName = obj.optString("name", "").trim()
            }

            val savedHosts = getSavedPairedHosts()
            val matched = findSavedHostByEndpointOrServerId(normalized, remoteServerId)
            // Never leak an existing computer's deviceToken to a brand-new unpaired computer (different serverId).
            val allowGlobalFallback = matched == null && (savedHosts.isEmpty() || remoteServerId.isBlank())
            val fallbackGlobalTok = if (allowGlobalFallback) currentDeviceToken()?.takeIf { it.isNotBlank() } else null
            val localLoopTok = if (isLoopbackWsUrl(normalized)) memLocalAuthToken else null
            val tokenToUse = when {
                matched != null && matched.deviceToken.isNotBlank() -> matched.deviceToken
                fallbackGlobalTok != null -> fallbackGlobalTok
                localLoopTok != null -> localLoopTok
                else -> null
            }

            val displayHost = remoteHostName.ifBlank { matched?.name.orEmpty() }.ifBlank { L("这台电脑", "this computer") }
            if (tokenToUse.isNullOrBlank()) {
                return DirectConnectResult(
                    ok = false,
                    hostName = displayHost,
                    wsUrl = normalized,
                    serverId = remoteServerId,
                    osKind = matched?.osKind ?: HostOsKind.MACOS,
                    transport = transport,
                    rttMs = probeRttMs,
                    needsPairing = true,
                    error = L("首次连接「$displayHost」需要在电脑上确认", "First-time connection to \"$displayHost\" requires confirmation on your computer"),
                )
            }

            if (matched != null && matched.deviceToken.isNotBlank()) {
                saveDeviceToken(matched.deviceToken)
            }
            val expectedPin = matched?.hostPubKey.orEmpty()
            if (expectedPin.isNotBlank()) {
                savePinnedPubKey(expectedPin)
            }
            if (remoteServerId.isNotBlank()) {
                preferredServerId = remoteServerId
            }
            started.set(true)

            val latch = CountDownLatch(1)
            var wsOk = false
            var wsErr: Throwable? = null
            openWebSocket(
                wsUrl = normalized,
                rttMs = probeRttMs,
                expectedPubKey = expectedPin,
                expectedServerId = remoteServerId,
                authToken = tokenToUse,
                onDirectDone = { ok, err ->
                    wsOk = ok
                    wsErr = err
                    latch.countDown()
                },
            )
            val completed = runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            val connectedToTarget = wsOk && connected.get() &&
                (remoteServerId.isBlank() || activeServerId.isNullOrBlank() || activeServerId == remoteServerId)
            if (!completed && !connectedToTarget) {
                synchronized(socketLock) {
                    if (!connected.get()) {
                        onDirectConnectDone = null
                        socket?.close()
                    }
                }
                return DirectConnectResult(
                    ok = false,
                    hostName = displayHost,
                    wsUrl = normalized,
                    serverId = remoteServerId,
                    osKind = matched?.osKind ?: HostOsKind.MACOS,
                    transport = transport,
                    rttMs = probeRttMs,
                    error = L("连接握手超时，请稍后重试", "Connection handshake timed out. Please try again."),
                )
            }
            if (!connectedToTarget) {
                val errMsg = wsErr?.message.orEmpty()
                val isUnauthorized = errMsg.contains("401") || errMsg.contains("403") || errMsg.contains("unauthorized", ignoreCase = true)
                val isPinMismatch = errMsg.contains("host_pubkey_mismatch", ignoreCase = true)
                val friendly = when {
                    isUnauthorized -> L("此手机尚未与「$displayHost」配对或已被移除，正在发起电脑确认…", "This phone is not paired with \"$displayHost\" or was revoked. Requesting host confirmation…")
                    isPinMismatch -> L("安全校验未通过：目标电脑身份与历史记录不一致", "Security check failed: target computer identity does not match saved record")
                    else -> L("连接已中断，请确认网络稳定后重试", "Connection interrupted. Check network stability and retry.")
                }
                return DirectConnectResult(
                    ok = false,
                    hostName = displayHost,
                    wsUrl = normalized,
                    serverId = remoteServerId,
                    osKind = matched?.osKind ?: HostOsKind.MACOS,
                    transport = transport,
                    rttMs = probeRttMs,
                    needsPairing = isUnauthorized,
                    error = friendly,
                )
            }

            if (transport != TransportKind.SSH && !isLoopbackWsUrl(normalized)) {
                saveLastWsUrl(normalized)
            }
            val finalServerId = activeServerId?.takeIf { it.isNotBlank() } ?: remoteServerId
            val finalRecord = mergeEndpointIntoSavedHost(
                serverId = finalServerId,
                hostName = remoteHostName,
                wsUrl = normalized,
                transport = transport,
                tokenUsed = if (tokenToUse != localLoopTok) tokenToUse else "",
            )
            refreshExplicitSeedsFromSavedHosts(extraSeed = if (transport != TransportKind.SSH) normalized else null)
            if (appCtx != null) {
                ensureDiscoveryLoop()
            }
            return DirectConnectResult(
                ok = true,
                hostId = finalRecord?.id ?: finalServerId.ifBlank { "host_${normalized.hashCode()}" },
                hostName = finalRecord?.name?.ifBlank { displayHost } ?: displayHost,
                wsUrl = normalized,
                serverId = finalServerId,
                osKind = finalRecord?.osKind ?: matched?.osKind ?: HostOsKind.MACOS,
                transport = transport,
                rttMs = probeRttMs,
            )
        } finally {
            endManualConnect()
        }
    }

    private fun findSavedHostByEndpointOrServerId(normalizedWs: String, serverId: String): PairedHostRecord? {
        val hosts = getSavedPairedHosts()
        if (serverId.isNotBlank()) {
            hosts.firstOrNull { it.serverId == serverId }?.let { return it }
        }
        if (normalizedWs.isNotBlank()) {
            hosts.firstOrNull {
                it.wsUrl == normalizedWs ||
                    it.endpoints.contains(normalizedWs) ||
                    it.tailscaleEndpoints.contains(normalizedWs) ||
                    it.tunnelUrl == normalizedWs ||
                    it.relayUrl == normalizedWs
            }?.let { return it }
        }
        return null
    }

    private fun mergeEndpointIntoSavedHost(
        serverId: String,
        hostName: String,
        wsUrl: String,
        transport: TransportKind,
        tokenUsed: String = "",
    ): PairedHostRecord? {
        if (wsUrl.isBlank()) return null
        val existing = findSavedHostByEndpointOrServerId(wsUrl, serverId)
        val shouldPersistEndpoint = transport != TransportKind.SSH && !isLoopbackWsUrl(wsUrl)
        if (existing == null) {
            if (serverId.isBlank() || tokenUsed.isBlank()) return null
            val created = PairedHostRecord(
                id = serverId,
                name = hostName.ifBlank { "Mac Host" },
                wsUrl = if (shouldPersistEndpoint) wsUrl else "",
                deviceToken = tokenUsed,
                serverId = serverId,
                hostPubKey = getEncryptedRemotePref(KEY_PINNED_PUBKEY) ?: memPinnedPubKey.orEmpty(),
                osKind = HostOsKind.MACOS,
                endpoints = if (transport == TransportKind.LAN && shouldPersistEndpoint) listOf(wsUrl) else emptyList(),
                tailscaleEndpoints = if (transport == TransportKind.TAILSCALE) listOf(wsUrl) else emptyList(),
                tunnelUrl = if (transport == TransportKind.TUNNEL) wsUrl else "",
            )
            savePairedHost(created)
            return created
        }
        val nextLan = if (transport == TransportKind.LAN && shouldPersistEndpoint) {
            (listOf(wsUrl) + existing.endpoints).distinct()
        } else {
            existing.endpoints
        }
        val nextTs = if (transport == TransportKind.TAILSCALE) {
            (listOf(wsUrl) + existing.tailscaleEndpoints).distinct()
        } else {
            existing.tailscaleEndpoints
        }
        val nextTunnel = if (transport == TransportKind.TUNNEL) wsUrl else existing.tunnelUrl
        val updated = existing.copy(
            name = hostName.ifBlank { existing.name },
            wsUrl = if (shouldPersistEndpoint) wsUrl else existing.wsUrl,
            endpoints = nextLan,
            tailscaleEndpoints = nextTs,
            tunnelUrl = nextTunnel,
        )
        savePairedHost(updated)
        return updated
    }

    private fun refreshExplicitSeedsFromSavedHosts(extraSeed: String? = null) {
        val merged = buildList {
            if (!extraSeed.isNullOrBlank()) add(extraSeed)
            addAll(explicitSeeds)
            getSavedPairedHosts().forEach { rec ->
                addAll(rec.endpoints)
                addAll(rec.tailscaleEndpoints)
                if (rec.tunnelUrl.isNotBlank()) add(rec.tunnelUrl)
                if (rec.wsUrl.isNotBlank() && !rec.wsUrl.contains("/v1/relay/")) add(rec.wsUrl)
            }
        }.filter { it.isNotBlank() && !it.contains("/v1/relay/") }.distinct()
        explicitSeeds = merged
    }

    private fun syncSavedHostFromSnapshot(snap: WireSnapshotPayload, currentUrl: String?) {
        val sid = snap.serverId.trim()
        if (sid.isEmpty()) return
        val existing = getSavedPairedHosts().firstOrNull { it.serverId == sid } ?: return
        val curClean = currentUrl?.trim().orEmpty()
        val curTransport = if (curClean.isNotEmpty()) MiloHostDiscovery.classifyTransport(curClean) else null
        val mergedLan = buildList {
            snap.endpoints.forEach { raw ->
                val norm = MiloHostDiscovery.normalizeWSUrl(raw) ?: return@forEach
                if (!isLoopbackWsUrl(norm) && MiloHostDiscovery.classifyTransport(norm) == TransportKind.LAN) add(norm)
            }
            if (curTransport == TransportKind.LAN && !isLoopbackWsUrl(curClean)) add(curClean)
            addAll(existing.endpoints)
        }.distinct()
        val mergedTs = buildList {
            snap.tailscaleEndpoints.forEach { raw ->
                MiloHostDiscovery.normalizeWSUrl(raw)?.let { add(it) }
            }
            if (curTransport == TransportKind.TAILSCALE) add(curClean)
            addAll(existing.tailscaleEndpoints)
        }.distinct()
        val nextTunnel = snap.tunnelUrl.trim().ifBlank { existing.tunnelUrl }
        val nextRelay = if (snap.relayUrl.isNotBlank()) {
            buildRelayUrlForServerId(snap.relayUrl, sid)
        } else {
            existing.relayUrl
        }
        val nextPubKey = existing.hostPubKey.ifBlank { snap.hostPublicKey.trim() }
        val snapOsKind = snap.connectedHosts.firstOrNull { it.id == sid || it.isCurrent }?.osKind ?: existing.osKind
        val updated = existing.copy(
            name = snap.hostName.trim().ifBlank { existing.name },
            hostPubKey = nextPubKey,
            osKind = snapOsKind,
            endpoints = mergedLan,
            tailscaleEndpoints = mergedTs,
            tunnelUrl = nextTunnel,
            relayUrl = nextRelay,
        )
        if (updated != existing) {
            savePairedHost(updated)
            refreshExplicitSeedsFromSavedHosts()
        }
    }

    internal fun pickBestPairedEndpoint(
        candidates: List<DiscoveredHostEndpoint>,
        savedHosts: List<PairedHostRecord> = getSavedPairedHosts(),
        preferredId: String? = preferredServerId,
    ): Pair<DiscoveredHostEndpoint, PairedHostRecord?>? {
        if (candidates.isEmpty()) return null
        if (savedHosts.isEmpty()) {
            val hasAuth = !currentDeviceToken().isNullOrBlank() || !memLocalAuthToken.isNullOrBlank()
            return if (hasAuth) candidates.first() to null else null
        }
        val byServerId = savedHosts.filter { it.serverId.isNotBlank() }.associateBy { it.serverId }
        val matched = candidates.mapNotNull { cand ->
            val rec = (if (cand.serverId.isNotBlank()) byServerId[cand.serverId] else null)
                ?: savedHosts.firstOrNull {
                    it.wsUrl == cand.wsUrl ||
                        it.endpoints.contains(cand.wsUrl) ||
                        it.tailscaleEndpoints.contains(cand.wsUrl) ||
                        it.tunnelUrl == cand.wsUrl
                }
            if (rec != null && rec.deviceToken.isNotBlank()) cand to rec else null
        }
        if (matched.isEmpty()) return null
        if (!preferredId.isNullOrBlank()) {
            matched.firstOrNull { it.second.serverId == preferredId || it.second.id == preferredId }?.let { return it }
        }
        return matched.minByOrNull { it.first.rttMs }
    }

    fun pairWithOfferUriResult(
        offerInput: String,
        deviceName: String = "Android Phone",
        pollApprovalMs: Long = 0L,
        onPendingApproval: ((hostName: String) -> Unit)? = null,
    ): PairExchangeResult {
        val rawOffer = MiloOfferCodec.parsePairingOffer(offerInput, rejectExpired = false)
            ?: return PairExchangeResult(ok = false, error = L("无效的连接链接", "Invalid pairing link"))
        if (rawOffer.isExpired) {
            return PairExchangeResult(ok = false, error = L("该连接链接已过期，请在电脑端刷新二维码", "Pairing link expired. Refresh the QR code on your computer."))
        }
        val offer = rawOffer
        beginManualConnect()
        try {
            val directCandidates = offer.allDirectEndpoints()
            val kp = getOrCreateClientIdentityKeyPair() ?: generateX25519KeyPairOrNull()
            val pubB64 = kp?.let { Base64.getEncoder().encodeToString(it.pub32) } ?: ""
            val devId = getOrCreateDeviceId()
            var lastError = ""
            val triedUrls = linkedSetOf<String>()

            val tryDirectList: (List<Pair<String, TransportKind>>) -> PairExchangeResult? = { list ->
                var matched: PairExchangeResult? = null
                for ((candWs, candTransport) in list) {
                    if (!triedUrls.add(candWs)) continue
                    val res = postHttpPairExchange(
                        normalizedWs = candWs,
                        offerToken = offer.offerToken,
                        clientPubB64 = pubB64,
                        deviceName = deviceName,
                        deviceId = devId,
                        transport = candTransport,
                        expectedServerId = offer.serverId,
                        expectedHostPubKey = offer.hostPubKey,
                        fallbackHostName = offer.name,
                        pollApprovalMs = pollApprovalMs,
                        onPendingApproval = onPendingApproval,
                    )
                    if (res.ok || res.pendingApproval) {
                        matched = res
                        break
                    }
                    if (res.error.isNotBlank()) lastError = res.error
                }
                matched
            }

            // 1. Happy-Eyeballs fast-first parallel reachability probe: pair immediately on the FIRST
            // reachable direct candidate instead of waiting for every dead LAN/Docker IP to time out.
            if (directCandidates.isNotEmpty()) {
                val firstWinner = MiloHostDiscovery.probeFirstReachable(
                    candidates = directCandidates,
                    expectedServerId = offer.serverId,
                    timeoutMs = 1800,
                )
                if (firstWinner != null) {
                    tryDirectList(listOf(firstWinner.wsUrl to firstWinner.transport))?.let { return it }
                    val remaining = directCandidates
                        .mapNotNull { MiloHostDiscovery.normalizeWSUrl(it) }
                        .filter { it !in triedUrls }
                    if (remaining.isNotEmpty()) {
                        val moreProbed = MiloHostDiscovery.probeFastest(
                            explicitSeeds = remaining,
                            includeUDPScan = false,
                            probeTimeoutMs = 1500,
                            expectedServerId = offer.serverId,
                            returnOnFirstLanHit = true,
                        ).map { it.wsUrl to it.transport }
                        tryDirectList(moreProbed)?.let { return it }
                    }
                }
            }

            // 2. If no direct endpoint responded to probing and a Relay Hub is advertised,
            // connect via Relay immediately instead of waiting 10–25s timing out on dead private LAN IPs.
            if (offer.relayUrl.isNotBlank()) {
                val baseRelay = MiloHostDiscovery.normalizeWSUrl(offer.relayUrl) ?: offer.relayUrl
                val relayWs = buildRelayUrlForServerId(baseRelay, offer.serverId)
                val latch = CountDownLatch(1)
                var relayRes = PairExchangeResult(ok = false, error = L("远程中继连接超时", "Remote relay connection timed out"), transport = TransportKind.RELAY)
                started.set(true)
                openWebSocket(
                    wsUrl = relayWs,
                    rttMs = null,
                    relayOfferToken = offer.offerToken,
                    relayRequestApproval = offer.offerToken.isBlank(),
                    relayDeviceName = deviceName,
                    expectedPubKey = offer.hostPubKey,
                    onRelayDone = { r ->
                        relayRes = r
                        latch.countDown()
                    },
                )
                runCatching { latch.await(10_000L, TimeUnit.MILLISECONDS) }
                if (relayRes.ok || relayRes.pendingApproval) return relayRes
                if (relayRes.error.isNotBlank()) lastError = relayRes.error
            }

            // 3. Last resort: try any remaining unprobed direct endpoints (e.g. if /v1/health timed out under load).
            val unprobedCandidates = buildList<Pair<String, TransportKind>> {
                directCandidates.forEach { raw ->
                    val norm = MiloHostDiscovery.normalizeWSUrl(raw)
                    if (norm != null && norm !in triedUrls && none { it.first == norm }) {
                        add(norm to MiloHostDiscovery.classifyTransport(norm))
                    }
                }
            }
            tryDirectList(unprobedCandidates)?.let { return it }

            return PairExchangeResult(
                ok = false,
                error = lastError.ifBlank { L("无法通过局域网 / Tailscale / 隧道连接电脑", "Unable to reach computer via LAN, Tailscale, or tunnel") },
            )
        } finally {
            endManualConnect()
        }
    }

    /**
     * Auto-registers this phone over an authenticated SSH local port-forward tunnel using
     * the remote user's transient ~/.milo/local_auth_token (zero pairing code, zero approval click).
     */
    fun pairViaSshAutoAuth(
        localWsUrl: String,
        remoteLocalAuthToken: String,
        deviceName: String = "Android Phone",
    ): PairExchangeResult {
        val normalizedWs = MiloHostDiscovery.normalizeWSUrl(localWsUrl)
            ?: return PairExchangeResult(ok = false, error = L("无效的 SSH 本地隧道地址", "Invalid SSH local tunnel address"))
        if (!isLoopbackWsUrl(normalizedWs)) {
            return PairExchangeResult(ok = false, error = L("SSH 自动认证仅允许本地回环隧道地址", "SSH auto-auth is restricted to local loopback tunnel URLs"))
        }
        val cleanTok = remoteLocalAuthToken.trim()
        if (cleanTok.isEmpty()) {
            return PairExchangeResult(ok = false, error = L("未读取到宿主机本机令牌", "Could not read host local auth token"))
        }
        val kp = getOrCreateClientIdentityKeyPair() ?: generateX25519KeyPairOrNull()
        val pubB64 = kp?.let { Base64.getEncoder().encodeToString(it.pub32) } ?: ""
        return postHttpPairExchange(
            normalizedWs = normalizedWs,
            offerToken = "",
            clientPubB64 = pubB64,
            deviceName = deviceName,
            deviceId = getOrCreateDeviceId(),
            transport = TransportKind.SSH,
            extraHeaders = mapOf("Authorization" to "Bearer $cleanTok"),
        )
    }

    /**
     * AirDrop-style direct connection request without a pairing code or QR link:
     * sends a rate-limited approval request to the target computer so the user simply clicks "允许" on Mac.
     */
    fun requestDirectPairingApproval(
        hostOrUrl: String,
        deviceName: String = "Android Phone",
        pollApprovalMs: Long = 60_000L,
        onPendingApproval: ((hostName: String) -> Unit)? = null,
    ): PairExchangeResult {
        if (MiloOfferCodec.isOfferInput(hostOrUrl)) {
            return pairWithOfferUriResult(hostOrUrl, deviceName, pollApprovalMs, onPendingApproval)
        }
        val normalizedWs = MiloHostDiscovery.normalizeWSUrl(hostOrUrl)
            ?: return PairExchangeResult(ok = false, error = L("无效的主机地址", "Invalid host address"))
        if (normalizedWs.contains("/v1/relay/")) {
            val latch = CountDownLatch(1)
            var relayRes = PairExchangeResult(ok = false, error = L("中继连接超时，请检查中继地址", "Relay connection timed out. Check relay URL."), transport = TransportKind.RELAY)
            started.set(true)
            openWebSocket(
                wsUrl = normalizedWs,
                rttMs = 1L,
                relayRequestApproval = true,
                relayDeviceName = deviceName,
                allowNewPair = true,
                onRelayDone = { r ->
                    relayRes = r
                    latch.countDown()
                },
            )
            runCatching { latch.await(6000L, TimeUnit.MILLISECONDS) }
            if (!relayRes.ok && !relayRes.pendingApproval) {
                synchronized(socketLock) {
                    if (!connected.get()) socket?.close()
                }
            }
            return relayRes
        }
        val kp = getOrCreateClientIdentityKeyPair() ?: generateX25519KeyPairOrNull()
        val pubB64 = kp?.let { Base64.getEncoder().encodeToString(it.pub32) } ?: ""
        return postHttpPairExchange(
            normalizedWs = normalizedWs,
            offerToken = "",
            clientPubB64 = pubB64,
            deviceName = deviceName,
            deviceId = getOrCreateDeviceId(),
            transport = MiloHostDiscovery.classifyTransport(normalizedWs),
            pollApprovalMs = pollApprovalMs,
            onPendingApproval = onPendingApproval,
        )
    }

    fun pollPairApprovalBlocking(
        httpBase: String,
        deviceId: String,
        approvalCode: String,
        normalizedWs: String,
        transport: TransportKind = MiloHostDiscovery.classifyTransport(normalizedWs),
        timeoutMs: Long = 60_000L,
    ): PairExchangeResult {
        if (!canUseDirectHttpTransport(normalizedWs)) {
            return PairExchangeResult(
                ok = false,
                error = L("非加密通道禁止明文轮询配对状态", "Cleartext pairing status polling blocked on unencrypted transport"),
                transport = transport,
            )
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            try {
                val urlStr = "$httpBase/v1/pair/status?deviceId=${URLEncoder.encode(deviceId, "UTF-8")}&approvalCode=${URLEncoder.encode(approvalCode, "UTF-8")}"
                val resp = MiloHostDiscovery.lanAwareHttpRequest("GET", urlStr, null, 3000)
                if (resp != null && resp.first in 200..299) {
                    val obj = JSONObject(resp.second)
                    val status = obj.optString("status", "")
                    if (status == "APPROVED" && obj.optBoolean("ok", false)) {
                        return finalizeHttpPairSuccess(obj, normalizedWs, transport)
                    }
                    if (status == "REVOKED") {
                        return PairExchangeResult(ok = false, error = L("电脑端已拒绝此连接请求", "Connection request declined by computer"))
                    }
                }
            } catch (_: Throwable) {
            }
            Thread.sleep(750L)
        }
        return PairExchangeResult(
            ok = false,
            pendingApproval = true,
            approvalCode = approvalCode,
            error = L("等待电脑端点击「允许」超时，请重试", "Timed out waiting for approval on computer. Please retry."),
        )
    }

    private fun exchangePairOverEncryptedWs(
        normalizedWs: String,
        offerToken: String,
        clientPubB64: String,
        deviceName: String,
        deviceId: String,
        transport: TransportKind,
        expectedServerId: String = "",
        expectedHostPubKey: String = "",
        fallbackHostName: String = "",
        pollApprovalMs: Long = 0L,
        onPendingApproval: ((hostName: String) -> Unit)? = null,
    ): PairExchangeResult? {
        val sep = if (normalizedWs.contains('?')) '&' else '?'
        val connectUrl = if (normalizedWs.contains("e2ee=")) normalizedWs else "${normalizedWs}${sep}e2ee=1"
        val openLatch = CountDownLatch(1)
        val upgLatch = CountDownLatch(1)
        val pendingReplyId = java.util.concurrent.atomic.AtomicReference<String>(
            "m_pair_ex_${reqCounter.incrementAndGet()}",
        )
        val pendingReplyRef = java.util.concurrent.atomic.AtomicReference<JSONObject?>(null)
        val pendingReplyLatch = java.util.concurrent.atomic.AtomicReference<CountDownLatch>(CountDownLatch(1))
        val upgRef = java.util.concurrent.atomic.AtomicReference<JSONObject?>(null)
        val upgId = "m_pair_upg_${reqCounter.incrementAndGet()}"
        val exId = pendingReplyId.get()
        val stS2c = java.util.concurrent.atomic.AtomicReference<ByteArray?>(null)
        val stWin = java.util.concurrent.atomic.AtomicReference<CounterReplayWindow?>(null)
        val established = AtomicBoolean(false)

        lateinit var ws: MiloWebSocket
        ws = MiloWebSocket(
            wsUrl = connectUrl,
            headers = emptyMap(),
            onOpen = { openLatch.countDown() },
            onText = { txt ->
                if (!established.get()) {
                    val obj = runCatching { JSONObject(txt) }.getOrNull()
                    if (obj != null && obj.optString("id", "") == upgId) {
                        upgRef.set(obj)
                    } else {
                        ws.close()
                    }
                    upgLatch.countDown()
                } else {
                    val s2c = stS2c.get()
                    val win = stWin.get()
                    val b64 = runCatching { JSONObject(txt).optString("e2ee2", "") }.getOrDefault("")
                    val pkt = if (b64.isNotEmpty()) runCatching { Base64.getDecoder().decode(b64) }.getOrNull() else null
                    val plain = if (s2c != null && win != null && pkt != null) {
                        synchronized(win) {
                            NativePhysicsEngine.sessionOpenCounter(s2c, NativePhysicsEngine.DIR_SERVER_TO_CLIENT, win, pkt)
                        }
                    } else null
                    val env = if (plain != null) runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() else null
                    if (env != null && env.optString("id", "") == pendingReplyId.get()) {
                        pendingReplyRef.set(env)
                        pendingReplyLatch.get().countDown()
                    } else if (env == null) {
                        ws.close()
                        pendingReplyLatch.get().countDown()
                    }
                }
            },
            onClosed = {
                openLatch.countDown()
                upgLatch.countDown()
                pendingReplyLatch.get().countDown()
            },
            onBinary = { pkt ->
                if (established.get()) {
                    val s2c = stS2c.get()
                    val win = stWin.get()
                    val plain = if (s2c != null && win != null) {
                        synchronized(win) {
                            NativePhysicsEngine.sessionOpenCounter(s2c, NativePhysicsEngine.DIR_SERVER_TO_CLIENT, win, pkt)
                        }
                    } else null
                    val env = if (plain != null) decodeBinaryEnvelopeJson(plain) else null
                    if (env != null && env.optString("id", "") == pendingReplyId.get()) {
                        pendingReplyRef.set(env)
                        pendingReplyLatch.get().countDown()
                    }
                }
            },
        )
        ws.connect(connectTimeoutMs = 4500)
        var c2s: ByteArray? = null
        try {
            if (!runCatching { openLatch.await(5000L, TimeUnit.MILLISECONDS) }.getOrDefault(false) || !ws.isOpen) {
                return null
            }
            val kp = generateX25519KeyPairOrNull() ?: return null
            val binEnv: Boolean
            try {
                val ephemPubB64 = Base64.getEncoder().encodeToString(kp.pub32)
                val clientNonce = generateRandomNonceB64(32)
                val upgReq = JSONObject().apply {
                    put("id", upgId)
                    put("method", "e2ee.upgrade")
                    put("params", JSONObject().apply {
                        put("clientPubKey", ephemPubB64)
                        put("protocol", "nk-v2")
                        put("clientNonce", clientNonce)
                        put("binaryFrames", true)
                        put("binaryEnvelopes", true)
                    })
                }.toString()
                if (!ws.sendText(upgReq) || !runCatching { upgLatch.await(5000L, TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
                    return null
                }
                val upgObj = upgRef.get() ?: return null
                if (!upgObj.optBoolean("ok", false)) return null
                val uRes = upgObj.optJSONObject("result") ?: return null
                val hostPub = uRes.optString("hostPubKey", "")
                val srvId = uRes.optString("serverId", "")
                val proto = uRes.optString("protocol", "")
                val srvNonce = uRes.optString("serverNonce", "")
                binEnv = uRes.optBoolean("binaryEnvelopes", false)
                if (!proto.equals("nk-v2", ignoreCase = true) || hostPub.isBlank() || srvId.isBlank() || srvNonce.isBlank()) {
                    return PairExchangeResult(ok = false, error = L("目标电脑未启用安全加密通道", "Target computer does not have E2EE enabled"))
                }
                if (expectedServerId.isNotBlank() && expectedServerId != srvId) {
                    return PairExchangeResult(ok = false, error = L("宿主机 Server ID 不匹配，疑似中间人拦截", "Host Server ID mismatch — possible MITM interception"))
                }
                if (expectedHostPubKey.isNotBlank() && expectedHostPubKey != hostPub) {
                    return PairExchangeResult(ok = false, error = L("宿主机公钥指纹不匹配，已拦截异常连接", "Host public key fingerprint mismatch — connection blocked"))
                }
                val keys = deriveDirectionalSessionKeys(kp, hostPub, "$srvId|$clientNonce|$srvNonce")
                    ?: return PairExchangeResult(ok = false, error = L("密钥协商失败", "Key negotiation failed"))
                c2s = keys.c2sKey
                stS2c.set(keys.s2cKey)
                stWin.set(CounterReplayWindow())
                established.set(true)
            } finally {
                kp.priv32.fill(0)
            }

            val c2sKey = c2s ?: return null
            var sendSeq = 1L
            fun callEncryptedPairRpc(reqId: String, payloadJson: String, timeoutMs: Long): JSONObject? {
                val latch = CountDownLatch(1)
                pendingReplyRef.set(null)
                pendingReplyId.set(reqId)
                pendingReplyLatch.set(latch)
                val sealed = NativePhysicsEngine.sessionSealCounter(
                    c2sKey,
                    NativePhysicsEngine.DIR_CLIENT_TO_SERVER,
                    sendSeq++,
                    payloadJson.toByteArray(Charsets.UTF_8),
                ) ?: return null
                val sent = if (binEnv) ws.sendBinary(sealed) else ws.sendText("{\"e2ee2\":\"" + Base64.getEncoder().encodeToString(sealed) + "\"}")
                if (!sent || !runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
                    return null
                }
                return pendingReplyRef.get()
            }

            val exPayload = JSONObject().apply {
                put("id", exId)
                put("method", "pair.exchange")
                put("params", JSONObject().apply {
                    if (offerToken.isNotBlank()) put("offerToken", offerToken)
                    put("clientPubKey", clientPubB64)
                    put("deviceName", deviceName)
                    put("platform", "Android")
                    put("osKind", "ANDROID")
                    put("deviceId", deviceId)
                    put("transport", transport.name)
                })
            }.toString()
            val exEnv = callEncryptedPairRpc(exId, exPayload, 6000L) ?: return null
            val res = exEnv.optJSONObject("result")
            if (res != null && res.optBoolean("pendingApproval", false)) {
                val approvalCode = res.optString("approvalCode", "")
                val pendingDevId = res.optString("deviceId", deviceId)
                val srvId = res.optString("serverId", "")
                val targetName = res.optString("hostName", fallbackHostName).ifBlank { L("电脑", "Computer") }
                onPendingApproval?.let { cb -> postMain { cb(targetName) } }
                if (pollApprovalMs > 0L) {
                    // Poll pair.status strictly inside the already-established Noise_NK-v2 E2EE WebSocket
                    // so approvalCode and newly issued deviceToken never traverse cleartext HTTP on LAN.
                    val deadline = System.currentTimeMillis() + pollApprovalMs
                    while (System.currentTimeMillis() < deadline && ws.isOpen) {
                        val stId = "m_pair_st_${reqCounter.incrementAndGet()}"
                        val stPayload = JSONObject().apply {
                            put("id", stId)
                            put("method", "pair.status")
                            put("params", JSONObject().apply {
                                put("deviceId", pendingDevId)
                                put("approvalCode", approvalCode)
                            })
                        }.toString()
                        val stEnv = callEncryptedPairRpc(stId, stPayload, 4000L)
                        if (stEnv != null) {
                            val stRes = stEnv.optJSONObject("result")
                            val status = stRes?.optString("status", "").orEmpty()
                            if (status == "APPROVED" && stRes != null && stRes.optBoolean("ok", false)) {
                                ws.close()
                                return finalizeHttpPairSuccess(stRes, normalizedWs, transport)
                            }
                            if (status == "REVOKED") {
                                ws.close()
                                return PairExchangeResult(ok = false, error = L("电脑端已拒绝此连接请求", "Connection request declined by computer"))
                            }
                            if (!stEnv.optBoolean("ok", true) && canUseDirectHttpTransport(normalizedWs)) {
                                // Legacy daemon without pair.status RPC: fallback only permitted on TLS/loopback.
                                val httpBase = MiloHostDiscovery.toHTTPBase(normalizedWs)
                                ws.close()
                                return pollPairApprovalBlocking(httpBase, pendingDevId, approvalCode, normalizedWs, transport, maxOf(1000L, deadline - System.currentTimeMillis()))
                            }
                        }
                        Thread.sleep(750L)
                    }
                    return PairExchangeResult(
                        ok = false,
                        hostId = srvId.ifBlank { pendingDevId },
                        hostName = targetName,
                        wsUrl = normalizedWs,
                        serverId = srvId,
                        pendingApproval = true,
                        approvalCode = approvalCode,
                        error = L("等待电脑端点击「允许」超时，请重试", "Timed out waiting for approval on computer. Please retry."),
                        transport = transport,
                    )
                }
                return PairExchangeResult(
                    ok = false,
                    hostId = srvId.ifBlank { pendingDevId },
                    hostName = targetName,
                    wsUrl = normalizedWs,
                    serverId = srvId,
                    error = exEnv.optString("error", "").ifBlank { L("请在电脑「$targetName」上点击「允许」", "Click \"Allow\" on \"$targetName\"") },
                    safetyFingerprint = res.optString("safetyFingerprint", ""),
                    pendingApproval = true,
                    approvalCode = approvalCode,
                    transport = transport,
                )
            }
            if (!exEnv.optBoolean("ok", false) || res == null) {
                return PairExchangeResult(
                    ok = false,
                    error = exEnv.optString("error", L("连接请求被拒绝", "Connection request declined")),
                )
            }
            ws.close()
            return finalizeHttpPairSuccess(res, normalizedWs, transport)
        } finally {
            ws.close()
            c2s?.fill(0)
            stS2c.get()?.fill(0)
        }
    }

    private fun postHttpPairExchange(
        normalizedWs: String,
        offerToken: String,
        clientPubB64: String,
        deviceName: String,
        deviceId: String,
        transport: TransportKind,
        expectedServerId: String = "",
        expectedHostPubKey: String = "",
        fallbackHostName: String = "",
        pollApprovalMs: Long = 0L,
        extraHeaders: Map<String, String> = emptyMap(),
        onPendingApproval: ((hostName: String) -> Unit)? = null,
    ): PairExchangeResult {
        if (!canUseDirectHttpTransport(normalizedWs)) {
            if (extraHeaders.isNotEmpty() || normalizedWs.contains("/v1/relay/", ignoreCase = true)) {
                return PairExchangeResult(
                    ok = false,
                    error = L("非受信直连通道禁止 HTTP 配对", "Direct HTTP pairing is blocked on untrusted transport"),
                    transport = transport,
                )
            }
            return exchangePairOverEncryptedWs(
                normalizedWs = normalizedWs,
                offerToken = offerToken,
                clientPubB64 = clientPubB64,
                deviceName = deviceName,
                deviceId = deviceId,
                transport = transport,
                expectedServerId = expectedServerId,
                expectedHostPubKey = expectedHostPubKey,
                fallbackHostName = fallbackHostName,
                pollApprovalMs = pollApprovalMs,
                onPendingApproval = onPendingApproval,
            ) ?: PairExchangeResult(
                ok = false,
                error = L("端到端加密配对通道建立失败，已拒绝降级为明文连接", "Failed to establish E2EE pairing channel; cleartext fallback blocked"),
                transport = transport,
            )
        }
        val httpBase = MiloHostDiscovery.toHTTPBase(normalizedWs)
        val body = JSONObject().apply {
            if (offerToken.isNotBlank()) put("offerToken", offerToken)
            put("clientPubKey", clientPubB64)
            put("deviceName", deviceName)
            put("platform", "Android")
            put("osKind", "ANDROID")
            put("deviceId", deviceId)
            put("transport", transport.name)
        }.toString()

        beginManualConnect()
        return try {
            val urlStr = "$httpBase/v1/pair/exchange"
            val parsed = URL(urlStr)
            if (!parsed.protocol.equals("http", true) && !parsed.protocol.equals("https", true)) {
                return PairExchangeResult(ok = false, error = L("无效的宿主机地址协议（仅支持 http/https）", "Invalid host URL scheme (http/https only)"))
            }
            val resp = MiloHostDiscovery.lanAwareHttpRequest("POST", urlStr, body, 8000, headers = extraHeaders)
                ?: return PairExchangeResult(ok = false, error = L("无法连接目标电脑 $httpBase", "Unable to connect to $httpBase"))
            val code = resp.first
            val rawText = resp.second
            val res = runCatching { JSONObject(rawText) }.getOrNull()
                ?: return PairExchangeResult(ok = false, error = L("连接响应解析失败 (HTTP $code)", "Failed to parse response (HTTP $code)"))

            val hostPub = res.optString("hostPubKey", "")
            val srvId = res.optString("serverId", "")
            if (expectedServerId.isNotBlank() && (srvId.isBlank() || expectedServerId != srvId)) {
                return PairExchangeResult(ok = false, error = L("宿主机 Server ID 不匹配，疑似中间人拦截", "Host Server ID mismatch — possible MITM interception"))
            }
            if (expectedHostPubKey.isNotBlank() && (hostPub.isBlank() || expectedHostPubKey != hostPub)) {
                return PairExchangeResult(ok = false, error = L("宿主机公钥指纹不匹配，已拦截异常连接", "Host public key fingerprint mismatch — connection blocked"))
            }

            if (res.optBoolean("pendingApproval", false)) {
                val approvalCode = res.optString("approvalCode", "")
                val pendingDevId = res.optString("deviceId", deviceId)
                val targetName = res.optString("hostName", fallbackHostName).ifBlank { L("电脑", "Computer") }
                onPendingApproval?.let { cb -> postMain { cb(targetName) } }
                if (pollApprovalMs > 0L) {
                    return pollPairApprovalBlocking(httpBase, pendingDevId, approvalCode, normalizedWs, transport, pollApprovalMs)
                }
                return PairExchangeResult(
                    ok = false,
                    hostId = srvId.ifBlank { pendingDevId },
                    hostName = targetName,
                    wsUrl = normalizedWs,
                    serverId = srvId,
                    error = res.optString("error", L("请在电脑「$targetName」上点击「允许」", "Click \"Allow\" on \"$targetName\"")),
                    safetyFingerprint = res.optString("safetyFingerprint", ""),
                    pendingApproval = true,
                    approvalCode = approvalCode,
                    transport = transport,
                )
            }

            if (code !in 200..299 || !res.optBoolean("ok", false)) {
                return PairExchangeResult(
                    ok = false,
                    error = res.optString("error", L("连接请求被拒绝或不可达 (HTTP $code)", "Connection declined or unreachable (HTTP $code)")),
                )
            }
            finalizeHttpPairSuccess(res, normalizedWs, transport)
        } catch (t: Throwable) {
            PairExchangeResult(ok = false, error = t.message ?: L("无法连接目标电脑 $httpBase", "Unable to connect to $httpBase"))
        } finally {
            endManualConnect()
        }
    }

    private fun finalizeHttpPairSuccess(
        res: JSONObject,
        normalizedWs: String,
        transport: TransportKind,
    ): PairExchangeResult {
        val tok = res.optString("deviceToken", "")
        val srvId = res.optString("serverId", "")
        val hostName = res.optString("hostName", MiloHostDiscovery.toHTTPBase(normalizedWs))
        val hostPub = res.optString("hostPubKey", "")
        val safetyFP = res.optString("safetyFingerprint", "")
        val osKind = runCatching { HostOsKind.valueOf(res.optString("osKind", "MACOS").uppercase()) }.getOrDefault(HostOsKind.MACOS)
        val eps = decodeStrArr(res.optJSONArray("endpoints")).filterNot { isLoopbackWsUrl(it) }
        val tsEps = decodeStrArr(res.optJSONArray("tailscaleEndpoints"))
        val tunUrl = res.optString("tunnelUrl", "")
        val rawRelayUrl = res.optString("relayUrl", "")
        val permRelayUrl = buildRelayUrlForServerId(rawRelayUrl, srvId)

        val isEphemeralSsh = transport == TransportKind.SSH && isLoopbackWsUrl(normalizedWs)
        val persistedWsUrl = if (isEphemeralSsh) {
            tsEps.firstOrNull() ?: eps.firstOrNull() ?: tunUrl
        } else {
            normalizedWs
        }

        if (srvId.isNotBlank()) {
            preferredServerId = srvId
        }
        saveDeviceToken(tok)
        if (persistedWsUrl.isNotBlank()) {
            saveLastWsUrl(persistedWsUrl)
        }
        savePinnedPubKey(hostPub.ifBlank { null })
        val recId = srvId.ifBlank { "host_${normalizedWs.hashCode()}" }
        savePairedHost(
            PairedHostRecord(
                id = recId,
                name = hostName.ifBlank { "Mac Host" },
                wsUrl = persistedWsUrl,
                deviceToken = tok,
                serverId = srvId,
                hostPubKey = hostPub,
                osKind = osKind,
                endpoints = eps,
                tailscaleEndpoints = tsEps,
                tunnelUrl = tunUrl,
                relayUrl = permRelayUrl,
                safetyFingerprint = safetyFP,
            ),
        )
        refreshExplicitSeedsFromSavedHosts(extraSeed = persistedWsUrl.ifBlank { null })
        started.set(true)
        val shouldParkPrev = activeServerId != null && srvId.isNotBlank() && activeServerId != srvId
        openWebSocket(
            normalizedWs,
            rttMs = 1L,
            expectedPubKey = hostPub,
            expectedServerId = srvId,
            authToken = tok,
            parkExisting = shouldParkPrev,
        )
        if (appCtx != null) {
            ensureDiscoveryLoop()
        }
        return PairExchangeResult(
            ok = true,
            hostId = recId,
            hostName = hostName,
            wsUrl = persistedWsUrl.ifBlank { normalizedWs },
            serverId = srvId,
            osKind = osKind,
            token = tok,
            safetyFingerprint = safetyFP,
            transport = transport,
        )
    }

    fun getSavedPairedHosts(): List<PairedHostRecord> {
        synchronized(memPairedHosts) {
            if (pairedHostsCacheLoaded || (appCtx == null && testRawSecretStore == null)) {
                return memPairedHosts.toList()
            }
        }
        val raw = when (val outcome = readEncryptedRemotePrefOutcome(KEY_PAIRED_JSON, prefsName = PAIRED_PREFS, useCache = false)) {
            is SecretReadOutcome.Missing -> {
                synchronized(memPairedHosts) {
                    pairedHostsDecryptionFailed = false
                    pairedHostsCacheLoaded = true
                    return memPairedHosts.toList()
                }
            }
            is SecretReadOutcome.DecryptionFailed -> {
                synchronized(memPairedHosts) {
                    pairedHostsDecryptionFailed = true
                    // Do NOT set pairedHostsCacheLoaded = true or wipe memPairedHosts on transient Keystore failure!
                    return memPairedHosts.toList()
                }
            }
            is SecretReadOutcome.Plain -> outcome.value
        }
        val parsed = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        PairedHostRecord(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            wsUrl = o.optString("wsUrl"),
                            deviceToken = o.optString("deviceToken", ""),
                            serverId = o.optString("serverId", ""),
                            hostPubKey = o.optString("hostPubKey", ""),
                            osKind = runCatching { HostOsKind.valueOf(o.optString("osKind", "MACOS")) }.getOrDefault(HostOsKind.MACOS),
                            endpoints = decodeStrArr(o.optJSONArray("endpoints")),
                            tailscaleEndpoints = decodeStrArr(o.optJSONArray("tailscaleEndpoints")),
                            tunnelUrl = o.optString("tunnelUrl", ""),
                            relayUrl = o.optString("relayUrl", ""),
                            safetyFingerprint = o.optString("safetyFingerprint", ""),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
        synchronized(memPairedHosts) {
            pairedHostsDecryptionFailed = false
            memPairedHosts.clear()
            memPairedHosts.addAll(parsed)
            pairedHostsCacheLoaded = true
            return memPairedHosts.toList()
        }
    }

    fun hasSavedPairedHosts(): Boolean = getSavedPairedHosts().isNotEmpty()

    private fun persistPairedHostsList(updated: List<PairedHostRecord>) {
        val stillDecryptionFailed = pairedHostsDecryptionFailed &&
            readEncryptedRemotePrefOutcome(KEY_PAIRED_JSON, prefsName = PAIRED_PREFS, useCache = false) is SecretReadOutcome.DecryptionFailed
        synchronized(memPairedHosts) {
            memPairedHosts.clear()
            memPairedHosts.addAll(updated)
            if (!stillDecryptionFailed) {
                pairedHostsDecryptionFailed = false
                pairedHostsCacheLoaded = true
            }
        }
        if (stillDecryptionFailed) {
            // Never overwrite an unreadable enc:v1: paired-hosts database on disk with a partial in-memory list.
            return
        }
        val arr = JSONArray().apply {
            updated.forEach { r ->
                put(
                    JSONObject().apply {
                        put("id", r.id)
                        put("name", r.name)
                        put("wsUrl", r.wsUrl)
                        put("deviceToken", r.deviceToken)
                        put("serverId", r.serverId)
                        put("hostPubKey", r.hostPubKey)
                        put("osKind", r.osKind.name)
                        if (r.endpoints.isNotEmpty()) put("endpoints", JSONArray(r.endpoints))
                        if (r.tailscaleEndpoints.isNotEmpty()) put("tailscaleEndpoints", JSONArray(r.tailscaleEndpoints))
                        if (r.tunnelUrl.isNotBlank()) put("tunnelUrl", r.tunnelUrl)
                        if (r.relayUrl.isNotBlank()) put("relayUrl", r.relayUrl)
                        if (r.safetyFingerprint.isNotBlank()) put("safetyFingerprint", r.safetyFingerprint)
                    },
                )
            }
        }
        putEncryptedRemotePref(KEY_PAIRED_JSON, arr.toString(), prefsName = PAIRED_PREFS, useCache = false)
    }

    internal fun savePairedHost(record: PairedHostRecord) {
        val existing = getSavedPairedHosts().filterNot {
            it.id == record.id ||
                (record.serverId.isNotBlank() && it.serverId == record.serverId) ||
                (
                    record.wsUrl.isNotBlank() &&
                        it.wsUrl == record.wsUrl &&
                        (record.serverId.isBlank() || it.serverId.isBlank() || it.serverId == record.serverId)
                    )
        }
        persistPairedHostsList(listOf(record) + existing)
    }

    // JVM tests have no main Looper. Serialize a UI action with incoming postMain callbacks.
    internal fun <T> runOnInlineMainForTests(action: () -> T): T {
        check(mainHandler == null)
        return synchronized(inlineMainLock, action)
    }

    internal fun clearInMemorySessionForTests() {
        memDeviceToken = null
        memPinnedPubKey = null
        memLastWsUrl = null
        preferredServerId = null
        lastWorkingWsByServer.clear()
        decryptedPrefCache.clear()
        cachedIdentityKeyPair = null
        ephemeralFallbackIdentityKeyPair = null
        synchronized(memPairedHosts) {
            pairedHostsCacheLoaded = false
            pairedHostsDecryptionFailed = false
        }
    }

    fun removePairedHost(idOrServerIdOrUrl: String): Boolean {
        val clean = idOrServerIdOrUrl.trim()
        if (clean.isEmpty()) return false
        val before = getSavedPairedHosts()
        val updated = before.filterNot { rec ->
            rec.id == clean ||
                (rec.serverId.isNotBlank() && rec.serverId == clean) ||
                rec.wsUrl == clean ||
                rec.endpoints.contains(clean) ||
                rec.relayUrl == clean
        }
        if (updated.size == before.size) return false
        persistPairedHostsList(updated)
        val removedRecords = before.filterNot { it in updated }
        removedRecords.forEach { rec ->
            if (rec.serverId.isNotBlank()) standbySessions.remove(rec.serverId)?.closeAndZero()
            standbySessions.remove(rec.id)?.closeAndZero()
        }
        val removedUrls = removedRecords.flatMap {
            listOf(it.wsUrl, it.tunnelUrl, it.relayUrl) + it.endpoints + it.tailscaleEndpoints
        }.filter { it.isNotBlank() }.toSet()
        if (memLastWsUrl in removedUrls) memLastWsUrl = null
        appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.let { prefs ->
            if (prefs.getString(KEY_LAST_WS_URL, null) in removedUrls) {
                prefs.edit().remove(KEY_LAST_WS_URL).apply()
            }
        }
        return true
    }

    fun removeOtherPairedHosts(keepIdsOrUrls: Set<String>): Int {
        val before = getSavedPairedHosts()
        val kept = before.filter { rec ->
            rec.id in keepIdsOrUrls ||
                (rec.serverId.isNotBlank() && rec.serverId in keepIdsOrUrls) ||
                rec.wsUrl in keepIdsOrUrls ||
                (activeServerId != null && rec.serverId == activeServerId) ||
                (activeWsUrl != null && (rec.wsUrl == activeWsUrl || rec.endpoints.contains(activeWsUrl) || rec.relayUrl == activeWsUrl))
        }
        val removed = before.size - kept.size
        if (removed > 0) {
            before.filterNot { it in kept }.forEach { rec ->
                if (rec.serverId.isNotBlank()) standbySessions.remove(rec.serverId)?.closeAndZero()
                standbySessions.remove(rec.id)?.closeAndZero()
            }
            persistPairedHostsList(kept)
            val keptUrls = kept.flatMap {
                listOf(it.wsUrl, it.tunnelUrl, it.relayUrl) + it.endpoints + it.tailscaleEndpoints
            }.filter { it.isNotBlank() }.toSet()
            explicitSeeds = explicitSeeds.filter { it in keptUrls }
            if (memLastWsUrl != null && memLastWsUrl !in keptUrls) memLastWsUrl = null
            appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.let { prefs ->
                val curLast = prefs.getString(KEY_LAST_WS_URL, null)
                if (curLast != null && curLast !in keptUrls) {
                    prefs.edit().remove(KEY_LAST_WS_URL).apply()
                }
            }
        }
        return removed
    }

    /**
     * Parks the currently active authenticated NK-v2 WebSocket into [standbySessions] without closing it,
     * so switching back to it later is instantaneous (< 1ms, zero TCP/TLS/X25519/hello handshake).
     * Must be called while holding [socketLock].
     */
    private fun parkActiveConnectionLocked() {
        val ws = socket ?: return
        val sid = activeServerId?.trim().orEmpty()
        val url = activeWsUrl?.trim().orEmpty()
        if (!connected.get() || !isNKv2Active || sid.isEmpty() || url.isEmpty() || !ws.isOpen) {
            e2eeKey?.fill(0)
            e2eeKey = null
            synchronized(sendCryptoLock) {
                c2sKey?.fill(0)
                c2sKey = null
                isNKv2Active = false
                isBinaryEnvelopesActive = false
                sendSeq.set(0L)
            }
            s2cKey?.fill(0)
            s2cKey = null
            recvReplayWindow = null
            relayKeyPair?.priv32?.fill(0)
            relayKeyPair = null
            ws.close()
            socket = null
            return
        }
        val curC2s: ByteArray?
        val curSeq: Long
        val curBinEnv: Boolean
        synchronized(sendCryptoLock) {
            curC2s = c2sKey
            curSeq = sendSeq.get()
            curBinEnv = isBinaryEnvelopesActive
            c2sKey = null
            isNKv2Active = false
            isBinaryEnvelopesActive = false
        }
        val curS2c = s2cKey
        val curWin = recvReplayWindow
        if (curC2s == null || curS2c == null || curWin == null) {
            curC2s?.fill(0)
            curS2c?.fill(0)
            e2eeKey?.fill(0)
            e2eeKey = null
            s2cKey = null
            recvReplayWindow = null
            relayKeyPair?.priv32?.fill(0)
            relayKeyPair = null
            ws.close()
            socket = null
            return
        }
        val savedRec = getSavedPairedHosts().firstOrNull { it.serverId == sid || it.id == sid }
        val tok = savedRec?.deviceToken?.takeIf { it.isNotBlank() } ?: currentDeviceToken().orEmpty()
        val pub = savedRec?.hostPubKey?.takeIf { it.isNotBlank() } ?: expectedHostPubKey
        val parked = StandbyHostSession(
            serverId = sid,
            wsUrl = url,
            transport = activeTransportKind,
            rttMs = activeRttMs,
            hostPubKey = pub,
            deviceToken = tok,
            socket = ws,
            c2sKey = curC2s,
            s2cKey = curS2c,
            sendSeq = AtomicLong(curSeq),
            recvReplayWindow = curWin,
            safetyCode = activeSafetyCode,
            e2eeProtocol = activeE2EEProtocol.ifBlank { "nk-v2" },
            binaryEnvelopes = curBinEnv,
            isRelayMode = isRelayMode,
            relayKeyPair = relayKeyPair,
            lastRev = AtomicLong(lastRev.get()),
        )
        standbySessions.put(sid, parked)?.let { prev ->
            if (prev.socket !== ws) prev.closeAndZero()
        }
        // Evict oldest standby if pool exceeds cap
        while (standbySessions.size > MAX_STANDBY_HOSTS) {
            val victimKey = standbySessions.keys.firstOrNull { it != sid } ?: break
            standbySessions.remove(victimKey)?.closeAndZero()
        }
        // Detach from active fields WITHOUT closing ws or zeroing keys now owned by parked
        socket = null
        s2cKey = null
        e2eeKey = null
        recvReplayWindow = null
        relayKeyPair = null
        pendingE2EEUpgradeReqId = null
        connected.set(false)
        handshaking.set(false)
    }

    private fun closeAllStandbySessions() {
        val keys = standbySessions.keys.toList()
        for (k in keys) {
            standbySessions.remove(k)?.closeAndZero()
        }
    }

    private fun buildDirectEndpointsForTarget(target: PairedHostRecord): List<String> = buildList {
        val lastOk = if (target.serverId.isNotBlank()) lastWorkingWsByServer[target.serverId] else null
        if (!lastOk.isNullOrBlank() && !lastOk.contains("/v1/relay/")) add(lastOk)
        if (target.wsUrl.isNotBlank() && !target.wsUrl.contains("/v1/relay/")) add(target.wsUrl)
        addAll(target.tailscaleEndpoints)
        addAll(target.endpoints)
        if (target.tunnelUrl.isNotBlank()) add(target.tunnelUrl)
    }.filterNot { u -> isLoopbackWsUrl(u) && !MiloSshTunnelManager.isSshTunnelUrl(u) }.distinct()

    internal fun lastAppliedRev(): Long = lastRev.get()

    internal fun standbyHostLastRev(idOrUrl: String): Long {
        val clean = idOrUrl.trim()
        if (clean.isEmpty()) return 0L
        val target = getSavedPairedHosts().firstOrNull {
            it.id == clean || it.serverId == clean || it.wsUrl == clean
        }
        val sid = target?.serverId?.ifBlank { target.id } ?: clean
        val st = standbySessions[sid] ?: return 0L
        if (st.closed || !st.socket.isOpen) return 0L
        return st.lastRev.get()
    }

    /**
     * Attempts a synchronous < 1ms hot-swap to a pre-warmed E2EE standby connection for [idOrUrl].
     * Returns true iff promoted immediately (caller needs zero network wait); false if cold dial is needed.
     */
    fun tryInstantSelectPairedHost(
        idOrUrl: String,
        requireFullSnapshot: Boolean = false,
        expectedRev: Long? = null,
    ): Boolean {
        val target = getSavedPairedHosts().firstOrNull {
            it.id == idOrUrl || it.serverId == idOrUrl || it.wsUrl == idOrUrl
        } ?: return false
        val targetSid = target.serverId.ifBlank { target.id }
        if (targetSid.isBlank()) return false

        // Already active on this exact host and connected -> instant no-op!
        if (connected.get() && activeServerId == targetSid && socket?.isOpen == true) {
            hostSwitchGeneration.incrementAndGet()
            deferredResyncPending.set(false)
            preferredServerId = targetSid
            val revMismatch = expectedRev != null && expectedRev > 0L && lastRev.get() != expectedRev
            val effectiveRequireFull = requireFullSnapshot || revMismatch
            lastHotSwapNeedsSync = effectiveRequireFull
            if (effectiveRequireFull) {
                lastRev.set(0L)
                fireRPC(
                    "hello",
                    JSONObject().apply {
                        put("lastRev", 0L)
                        put("compactSnapshot", true)
                    },
                )
            }
            return true
        }

        val promoted: StandbyHostSession = synchronized(socketLock) {
            val st = standbySessions[targetSid] ?: return false
            if (st.closed || !st.socket.isOpen) {
                standbySessions.remove(targetSid, st)
                st.closeAndZero()
                return false
            }
            standbySessions.remove(targetSid, st)
            synchronized(st.cryptoLock) {
                if (st.closed || !st.socket.isOpen) {
                    st.closeAndZero()
                    return false
                }
                // Park outgoing active host so switching back is also < 1ms!
                parkActiveConnectionLocked()

                onDirectConnectDone?.let { stale ->
                    onDirectConnectDone = null
                    stale(false, IllegalStateException("replaced"))
                }
                clearChunkBuffers()
                drainAndFailPendingRpcs()
                LiveBrowserManager.clearAllSessions()
                deferredResyncPending.set(false)

                synchronized(sendCryptoLock) {
                    c2sKey = st.c2sKey
                    sendSeq.set(st.sendSeq.get())
                    isNKv2Active = true
                    isBinaryEnvelopesActive = st.binaryEnvelopes
                }
                socket = st.socket
                activeWsUrl = st.wsUrl
                activeServerId = st.serverId
                activeTransportKind = st.transport
                activeRttMs = st.rttMs
                s2cKey = st.s2cKey
                recvReplayWindow = st.recvReplayWindow
                activeSafetyCode = st.safetyCode
                activeE2EEProtocol = st.e2eeProtocol
                isRelayMode = st.isRelayMode
                relayKeyPair = st.relayKeyPair
                expectedHostPubKey = st.hostPubKey
                lastRev.set(st.lastRev.get())
                preferredServerId = st.serverId
                started.set(true)
                handshaking.set(false)
                connected.set(true)
            }
            st
        }

        hostSwitchGeneration.incrementAndGet()
        if (promoted.deviceToken.isNotBlank()) saveDeviceToken(promoted.deviceToken)
        savePinnedPubKey(promoted.hostPubKey.ifBlank { null })
        if (!isLoopbackWsUrl(promoted.wsUrl)) saveLastWsUrl(promoted.wsUrl)
        lastWorkingWsByServer[promoted.serverId] = promoted.wsUrl

        appCtx?.let { MiloStreamService.updateConnectionState(it, true, target.name) }
        postMain {
            listener?.onConnectionChanged(true, promoted.wsUrl, promoted.serverId, promoted.rttMs)
            listener?.onStandbyStateChanged()
        }
        drainOutboundQueue()
        LiveBrowserManager.onTransportReconnected()
        val revMismatch = expectedRev != null && expectedRev > 0L && promoted.lastRev.get() != expectedRev
        val effectiveRequireFull = requireFullSnapshot || revMismatch
        lastHotSwapNeedsSync = effectiveRequireFull || promoted.hasPendingDeltas
        // Send a single catch-up hello: full snapshot when caller has no local cache or rev disagrees,
        // or incremental catch-up when background deltas happened while parked.
        if (effectiveRequireFull) {
            lastRev.set(0L)
            fireRPC(
                "hello",
                JSONObject().apply {
                    put("lastRev", 0L)
                    put("compactSnapshot", true)
                },
            )
        } else if (promoted.hasPendingDeltas) {
            fireRPC(
                "hello",
                JSONObject().apply {
                    put("lastRev", promoted.lastRev.get())
                    put("compactSnapshot", true)
                },
            )
        }
        if (promoted.transport != TransportKind.LAN && promoted.transport != TransportKind.USB) {
            maybeUpgradeActiveConnectionToFasterDirect(forceNow = true)
        }
        return true
    }

    fun selectPairedHost(idOrUrl: String, forceFullSnapshot: Boolean = false): Boolean {
        if (tryInstantSelectPairedHost(idOrUrl, requireFullSnapshot = forceFullSnapshot)) return true
        val target = getSavedPairedHosts().firstOrNull {
            it.id == idOrUrl || it.serverId == idOrUrl || it.wsUrl == idOrUrl
        } ?: return false
        return reconnectSavedHost(target.id, forceFullSnapshot = forceFullSnapshot)
    }

    fun reconnectSavedHost(
        idOrServerId: String? = null,
        forceRelay: Boolean = false,
        forceFullSnapshot: Boolean = false,
    ): Boolean {
        val hosts = getSavedPairedHosts()
        val target = if (idOrServerId.isNullOrBlank()) {
            hosts.firstOrNull()
        } else {
            hosts.firstOrNull { it.id == idOrServerId || it.serverId == idOrServerId || it.wsUrl == idOrServerId }
        } ?: return false

        if (!forceRelay && tryInstantSelectPairedHost(target.serverId.ifBlank { target.id }, requireFullSnapshot = forceFullSnapshot)) {
            return true
        }

        val switchGen = hostSwitchGeneration.incrementAndGet()
        beginManualConnect()
        try {
            if (target.serverId.isNotBlank()) preferredServerId = target.serverId
            if (target.deviceToken.isNotBlank()) saveDeviceToken(target.deviceToken)
            savePinnedPubKey(target.hostPubKey.ifBlank { null })
            started.set(true)
            if (forceFullSnapshot) {
                lastRev.set(0L)
            }

            val shouldParkExisting = !forceRelay && activeServerId != null && activeServerId != target.serverId
            if (activeServerId != null && activeServerId != target.serverId) {
                synchronized(socketLock) {
                    if (shouldParkExisting) {
                        parkActiveConnectionLocked()
                    } else {
                        socket?.close()
                        socket = null
                        connected.set(false)
                        handshaking.set(false)
                    }
                    activeServerId = target.serverId.ifBlank { null }
                    lastRev.set(0L)
                    purgeOutboundQueueForOtherServers(target.serverId)
                    clearChunkBuffers()
                    drainAndFailPendingRpcs()
                    LiveBrowserManager.clearAllSessions()
                }
            }

            val relayTarget = when {
                target.relayUrl.isNotBlank() -> buildRelayUrlForServerId(target.relayUrl, target.serverId)
                target.wsUrl.contains("/v1/relay/") -> buildRelayUrlForServerId(target.wsUrl, target.serverId)
                else -> ""
            }

            if (!forceRelay) {
                val directPool = buildDirectEndpointsForTarget(target)
                val cellularNoWifi = MiloHostDiscovery.isCellularOnlyNoWifi()
                val hasNonLanDirect = directPool.any { MiloHostDiscovery.classifyTransport(it) != TransportKind.LAN }
                // On pure cellular (no Wi-Fi) with only LAN candidates + a configured Relay, jump straight to Relay in 0ms!
                val skipDirectForCellularRelay = cellularNoWifi && !hasNonLanDirect && relayTarget.isNotBlank()
                if (directPool.isNotEmpty() && !skipDirectForCellularRelay) {
                    val winner: DiscoveredHostEndpoint? = if (relayTarget.isNotBlank()) {
                        // Happy-Eyeballs race: give LAN/Tailscale/Tunnel 750ms head start, then fall back to Relay
                        // immediately instead of blocking 3–15s on dead RFC1918 IPs.
                        val probeWinnerRef = AtomicReference<DiscoveredHostEndpoint?>(null)
                        val probeDone = CountDownLatch(1)
                        rpcAsyncExecutor.execute {
                            try {
                                probeWinnerRef.set(
                                    MiloHostDiscovery.probeFirstReachable(
                                        candidates = directPool,
                                        expectedServerId = target.serverId,
                                        timeoutMs = 2200,
                                        includeUDPScan = !cellularNoWifi,
                                    ),
                                )
                            } finally {
                                probeDone.countDown()
                            }
                        }
                        runCatching { probeDone.await(750L, TimeUnit.MILLISECONDS) }
                        probeWinnerRef.get()
                    } else {
                        MiloHostDiscovery.probeFirstReachable(
                            candidates = directPool,
                            expectedServerId = target.serverId,
                            timeoutMs = 2800,
                            includeUDPScan = !cellularNoWifi,
                        )
                    }
                    if (hostSwitchGeneration.get() != switchGen) return false
                    if (winner != null) {
                        if (target.serverId.isNotBlank()) lastWorkingWsByServer[target.serverId] = winner.wsUrl
                        saveLastWsUrl(winner.wsUrl)
                        openWebSocket(
                            winner.wsUrl,
                            rttMs = winner.rttMs,
                            expectedPubKey = target.hostPubKey,
                            expectedServerId = target.serverId,
                            authToken = target.deviceToken,
                            parkExisting = false,
                        )
                        return true
                    }
                }
            }

            if (hostSwitchGeneration.get() != switchGen) return false
            if (relayTarget.isNotBlank()) {
                saveLastWsUrl(relayTarget)
                openWebSocket(
                    relayTarget,
                    rttMs = null,
                    expectedPubKey = target.hostPubKey,
                    expectedServerId = target.serverId,
                    authToken = target.deviceToken,
                    parkExisting = false,
                )
                return true
            }
            val fallbackWs = target.wsUrl.takeIf { it.isNotBlank() && (!isLoopbackWsUrl(it) || MiloSshTunnelManager.isSshTunnelUrl(it)) }
                ?: target.tailscaleEndpoints.firstOrNull()
                ?: target.endpoints.firstOrNull { !isLoopbackWsUrl(it) }
                ?: ""
            if (fallbackWs.isNotBlank()) {
                saveLastWsUrl(fallbackWs)
                openWebSocket(
                    fallbackWs,
                    rttMs = null,
                    expectedPubKey = target.hostPubKey,
                    expectedServerId = target.serverId,
                    authToken = target.deviceToken,
                    parkExisting = false,
                )
                return true
            }
            return false
        } finally {
            endManualConnect()
        }
    }

    /**
     * Quietly pre-warms E2EE standby connections for other saved paired hosts (up to [MAX_STANDBY_HOSTS])
     * so switching hosts in the UI is truly instantaneous (< 1ms).
     */
    fun warmStandbyHostsAsync() {
        val activeSid = activeServerId?.trim().orEmpty()
        val others = getSavedPairedHosts().filter { rec ->
            val sid = rec.serverId.trim()
            sid.isNotBlank() &&
                sid != activeSid &&
                rec.deviceToken.isNotBlank() &&
                !isHostHotStandby(sid) &&
                !warmingServerIds.contains(sid)
        }.take(MAX_STANDBY_HOSTS)
        if (others.isEmpty()) return
        for (rec in others) {
            val sid = rec.serverId.trim()
            if (!warmingServerIds.add(sid)) continue
            thread(name = "milo-warm-${sid.take(8)}", isDaemon = true) {
                try {
                    warmStandbyHostBlocking(rec)
                } finally {
                    warmingServerIds.remove(sid)
                }
            }
        }
    }

    internal fun warmStandbyHostBlocking(record: PairedHostRecord): Boolean {
        val sid = record.serverId.trim()
        if (sid.isEmpty() || record.deviceToken.isBlank()) return false
        if (activeServerId == sid || isHostHotStandby(sid)) return true

        val directPool = buildDirectEndpointsForTarget(record)
        val winner = if (directPool.isNotEmpty()) {
            MiloHostDiscovery.probeFirstReachable(directPool, expectedServerId = sid, timeoutMs = 4500)
        } else null
        val targetWsUrl = winner?.wsUrl
            ?: record.wsUrl.takeIf { it.isNotBlank() && !it.contains("/v1/relay/") && (!isLoopbackWsUrl(it) || MiloSshTunnelManager.isSshTunnelUrl(it)) }
            ?: return false
        if (activeServerId == sid || isHostHotStandby(sid)) return true

        val sep = if (targetWsUrl.contains('?')) '&' else '?'
        val connectUrl = if (targetWsUrl.contains("e2ee=")) targetWsUrl else "${targetWsUrl}${sep}e2ee=1"
        val transport = winner?.transport ?: MiloHostDiscovery.classifyTransport(targetWsUrl)
        val rttMs = winner?.rttMs

        val openLatch = CountDownLatch(1)
        val upgradeLatch = CountDownLatch(1)
        val authLatch = CountDownLatch(1)
        val helloLatch = CountDownLatch(1)
        val upgradeRespRef = java.util.concurrent.atomic.AtomicReference<JSONObject?>(null)
        val authRespRef = java.util.concurrent.atomic.AtomicReference<JSONObject?>(null)
        val helloRespRef = java.util.concurrent.atomic.AtomicReference<JSONObject?>(null)
        val upgradeReqId = "m_warm_upg_${reqCounter.incrementAndGet()}"
        val authReqId = "m_warm_auth_${reqCounter.incrementAndGet()}"
        val helloReqId = "m_warm_hello_${reqCounter.incrementAndGet()}"

        val stS2c = java.util.concurrent.atomic.AtomicReference<ByteArray?>(null)
        val stWin = java.util.concurrent.atomic.AtomicReference<CounterReplayWindow?>(null)
        val stEstablished = AtomicBoolean(false)
        val handshakeFinished = AtomicBoolean(false)
        val sawWarmupDelta = AtomicBoolean(false)

        lateinit var ws: MiloWebSocket
        ws = MiloWebSocket(
            wsUrl = connectUrl,
            headers = if (canUseDirectHttpTransport(connectUrl)) mapOf("Authorization" to "Bearer ${record.deviceToken}") else emptyMap(),
            onOpen = { openLatch.countDown() },
            onText = { txt ->
                if (handshakeFinished.get()) {
                    handleIncomingTextForSocket(ws, txt)
                } else {
                    if (!stEstablished.get()) {
                        val obj = runCatching { JSONObject(txt) }.getOrNull()
                        if (obj != null && obj.optString("id", "") == upgradeReqId) {
                            upgradeRespRef.set(obj)
                            upgradeLatch.countDown()
                        } else {
                            ws.close()
                            upgradeLatch.countDown()
                        }
                    } else {
                        val s2c = stS2c.get()
                        val win = stWin.get()
                        val e2ee2B64 = if (txt.length > 12 && txt.startsWith("{\"e2ee2\":\"") && txt.endsWith("\"}")) {
                            txt.substring(10, txt.length - 2)
                        } else {
                            runCatching { JSONObject(txt).optString("e2ee2", "") }.getOrDefault("")
                        }
                        val pkt = if (e2ee2B64.isNotEmpty()) runCatching { Base64.getDecoder().decode(e2ee2B64) }.getOrNull() else null
                        val plain = if (s2c != null && win != null && pkt != null) {
                            synchronized(win) {
                                NativePhysicsEngine.sessionOpenCounter(s2c, NativePhysicsEngine.DIR_SERVER_TO_CLIENT, win, pkt)
                            }
                        } else null
                        val env = if (plain != null) runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() else null
                        if (env == null) {
                            ws.close()
                            authLatch.countDown()
                            helloLatch.countDown()
                        } else {
                            val envId = env.optString("id", "")
                            val envType = env.optString("type", "")
                            if (envId == authReqId) {
                                authRespRef.set(env)
                                authLatch.countDown()
                            } else if (envId == helloReqId || envType == "sync.snapshot") {
                                helloRespRef.set(env)
                                helloLatch.countDown()
                            } else if (envType == "sync.delta" || envType == "sync.delta_batch") {
                                sawWarmupDelta.set(true)
                            }
                        }
                    }
                }
            },
            onClosed = { closeErr ->
                openLatch.countDown()
                upgradeLatch.countDown()
                authLatch.countDown()
                helloLatch.countDown()
                if (handshakeFinished.get()) {
                    handleSocketClosed(ws, closeErr)
                }
            },
            onBinary = { pkt ->
                if (handshakeFinished.get()) {
                    handleIncomingBinaryForSocket(ws, pkt)
                } else if (stEstablished.get()) {
                    val s2c = stS2c.get()
                    val win = stWin.get()
                    val plain = if (s2c != null && win != null) {
                        synchronized(win) {
                            NativePhysicsEngine.sessionOpenCounter(s2c, NativePhysicsEngine.DIR_SERVER_TO_CLIENT, win, pkt)
                        }
                    } else null
                    if (plain != null && plain.isNotEmpty() && (plain[0].toInt() and 0xFF) == 0xBF) {
                        return@MiloWebSocket
                    }
                    val env = if (plain != null) decodeBinaryEnvelopeJson(plain) else null
                    if (env == null) {
                        ws.close()
                        authLatch.countDown()
                        helloLatch.countDown()
                    } else {
                        val envId = env.optString("id", "")
                        val envType = env.optString("type", "")
                        if (envId == authReqId) {
                            authRespRef.set(env)
                            authLatch.countDown()
                        } else if (envId == helloReqId || envType == "sync.snapshot") {
                            helloRespRef.set(env)
                            helloLatch.countDown()
                        } else if (envType == "sync.delta" || envType == "sync.delta_batch") {
                            sawWarmupDelta.set(true)
                        }
                    }
                } else {
                    ws.close()
                    upgradeLatch.countDown()
                }
            },
        )
        ws.connect(connectTimeoutMs = 5000)
        if (!runCatching { openLatch.await(5500L, TimeUnit.MILLISECONDS) }.getOrDefault(false) || !ws.isOpen) {
            ws.close()
            return false
        }

        val kp = generateX25519KeyPairOrNull() ?: run {
            ws.close()
            return false
        }
        var c2sKeyLocal: ByteArray? = null
        var s2cKeyLocal: ByteArray? = null
        var safetyLocal = ""
        var verifiedServerId = sid
        var verifiedHostPub = record.hostPubKey
        var standbyBinEnvelopes = false
        try {
            val cliPubB64 = Base64.getEncoder().encodeToString(kp.pub32)
            val clientNonce = generateRandomNonceB64(32)
            val upgBody = JSONObject().apply {
                put("id", upgradeReqId)
                put("method", "e2ee.upgrade")
                put(
                    "params",
                    JSONObject().apply {
                        put("clientPubKey", cliPubB64)
                        put("protocol", "nk-v2")
                        put("clientNonce", clientNonce)
                        put("binaryFrames", true)
                        put("binaryEnvelopes", true)
                    },
                )
            }.toString()
            if (!ws.sendText(upgBody) || !runCatching { upgradeLatch.await(6000L, TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
                ws.close()
                return false
            }
            val upgResp = upgradeRespRef.get()
            if (upgResp == null || !upgResp.optBoolean("ok", false)) {
                ws.close()
                return false
            }
            val res = upgResp.optJSONObject("result")
            val hostPubB64 = res?.optString("hostPubKey", "").orEmpty()
            val serverIdResp = res?.optString("serverId", "").orEmpty()
            val proto = res?.optString("protocol", "").orEmpty()
            val serverNonce = res?.optString("serverNonce", "").orEmpty()
            standbyBinEnvelopes = res?.optBoolean("binaryEnvelopes", false) == true
            if (!proto.equals("nk-v2", ignoreCase = true) || hostPubB64.isBlank() || serverIdResp.isBlank() || serverNonce.isBlank()) {
                ws.close()
                return false
            }
            if (serverIdResp != sid) {
                ws.close()
                return false
            }
            if (record.hostPubKey.isNotBlank() && record.hostPubKey != hostPubB64) {
                ws.close()
                return false
            }
            val sessionCtx = "$serverIdResp|$clientNonce|$serverNonce"
            val keys = deriveDirectionalSessionKeys(kp, hostPubB64, sessionCtx) ?: run {
                ws.close()
                return false
            }
            c2sKeyLocal = keys.c2sKey
            s2cKeyLocal = keys.s2cKey
            safetyLocal = keys.safetyLabel
            verifiedServerId = serverIdResp
            verifiedHostPub = hostPubB64
            stS2c.set(keys.s2cKey)
            stWin.set(CounterReplayWindow())
            stEstablished.set(true)
        } finally {
            kp.priv32.fill(0)
        }

        val c2s = c2sKeyLocal ?: return false
        val s2c = s2cKeyLocal ?: return false
        val win = stWin.get() ?: return false
        val localSendSeq = AtomicLong(0L)

        // Authenticate deviceToken over the encrypted nk-v2 channel before hello when not already sent over loopback/WSS
        if (!canUseDirectHttpTransport(connectUrl)) {
            val authPlain = JSONObject().apply {
                put("id", authReqId)
                put("method", "pair.auth")
                put("params", JSONObject().apply {
                    put("deviceToken", record.deviceToken)
                    put("deviceId", getOrCreateDeviceId())
                })
            }.toString().toByteArray(Charsets.UTF_8)
            val seqAuth = localSendSeq.incrementAndGet()
            val sealedAuth = NativePhysicsEngine.sessionSealCounter(c2s, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, seqAuth, authPlain)
            val sentAuth = if (sealedAuth == null) {
                false
            } else if (standbyBinEnvelopes) {
                ws.sendBinary(sealedAuth)
            } else {
                ws.sendText("{\"e2ee2\":\"" + Base64.getEncoder().encodeToString(sealedAuth) + "\"}")
            }
            if (!sentAuth || !runCatching { authLatch.await(5000L, TimeUnit.MILLISECONDS) }.getOrDefault(false) ||
                authRespRef.get()?.optBoolean("ok", false) != true
            ) {
                ws.close()
                c2s.fill(0)
                s2c.fill(0)
                return false
            }
        }

        // Fetch initial compact snapshot over the encrypted standby channel
        val helloPlain = JSONObject().apply {
            put("id", helloReqId)
            put("method", "hello")
            put(
                "params",
                JSONObject().apply {
                    put("lastRev", 0L)
                    put("compactSnapshot", true)
                },
            )
        }.toString().toByteArray(Charsets.UTF_8)
        val seq1 = localSendSeq.incrementAndGet()
        val sealedHello = NativePhysicsEngine.sessionSealCounter(c2s, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, seq1, helloPlain)
        val sentHello = if (sealedHello == null) {
            false
        } else if (standbyBinEnvelopes) {
            ws.sendBinary(sealedHello)
        } else {
            ws.sendText("{\"e2ee2\":\"" + Base64.getEncoder().encodeToString(sealedHello) + "\"}")
        }
        if (!sentHello) {
            ws.close()
            c2s.fill(0)
            s2c.fill(0)
            return false
        }
        if (!runCatching { helloLatch.await(10_000L, TimeUnit.MILLISECONDS) }.getOrDefault(false)) {
            ws.close()
            c2s.fill(0)
            s2c.fill(0)
            return false
        }
        val helloEnv = helloRespRef.get()
        val snapObj = helloEnv?.optJSONObject("snapshot")
        val decodedSnap = if (snapObj != null) runCatching { MiloWireCodec.decodeSnapshot(snapObj) }.getOrNull() else null

        val session = StandbyHostSession(
            serverId = verifiedServerId,
            wsUrl = targetWsUrl,
            transport = transport,
            rttMs = rttMs,
            hostPubKey = verifiedHostPub,
            deviceToken = record.deviceToken,
            socket = ws,
            c2sKey = c2s,
            s2cKey = s2c,
            sendSeq = localSendSeq,
            recvReplayWindow = win,
            safetyCode = safetyLocal,
            e2eeProtocol = "nk-v2",
            binaryEnvelopes = standbyBinEnvelopes,
            isRelayMode = false,
            relayKeyPair = null,
            lastRev = AtomicLong(decodedSnap?.rev ?: 0L),
            hasPendingDeltas = sawWarmupDelta.get(),
            latestSnapshot = decodedSnap,
        )

        val installed = synchronized(socketLock) {
            if (activeServerId == verifiedServerId || !ws.isOpen) {
                false
            } else {
                standbySessions.put(verifiedServerId, session)?.let { old ->
                    if (old.socket !== ws) old.closeAndZero()
                }
                handshakeFinished.set(true)
                true
            }
        }
        if (!installed) {
            session.closeAndZero()
            return false
        }
        lastWorkingWsByServer[verifiedServerId] = targetWsUrl
        if (decodedSnap != null) {
            syncSavedHostFromSnapshot(decodedSnap, targetWsUrl)
            postMain {
                listener?.onStandbySnapshotReceived(decodedSnap)
                listener?.onStandbyStateChanged()
            }
        } else {
            postMain { listener?.onStandbyStateChanged() }
        }
        return true
    }

    private fun drainAndFailPendingRpcs() {
        val keys = pendingRpcs.keys.toList()
        for (k in keys) {
            pendingRpcs.remove(k)?.invoke(null)
        }
    }

    fun disconnect() {
        hostSwitchGeneration.incrementAndGet()
        deferredResyncPending.set(false)
        started.set(false)
        synchronized(socketLock) {
            handshaking.set(false)
            connected.set(false)
            lastRev.set(0L)
            activeServerId = null
            activeRttMs = null
            outboundQueue.clear()
            synchronized(sendCryptoLock) {
                e2eeKey?.fill(0)
                e2eeKey = null
                c2sKey?.fill(0)
                c2sKey = null
                s2cKey?.fill(0)
                s2cKey = null
                isNKv2Active = false
                isBinaryEnvelopesActive = false
                sendSeq.set(0L)
            }
            recvReplayWindow = null
            pendingE2EEUpgradeReqId = null
            pendingSocketAuthToken = ""
            expectedTargetServerId = ""
            relayKeyPair?.priv32?.fill(0)
            relayKeyPair = null
            clearChunkBuffers()
            socket?.close()
            socket = null
            closeAllStandbySessions()
        }
        drainAndFailPendingRpcs()
        LiveBrowserManager.clearAllSessions()
        MiloHostDiscovery.stopNsdDiscovery()
        unregisterNetworkCallback()
        appCtx?.let { MiloStreamService.updateConnectionState(it, false) }
        postMain { listener?.onConnectionChanged(false, null, null, null) }
    }

    fun fireRPC(method: String, params: JSONObject) {
        val targetServer = activeServerId
        if (!connected.get()) {
            outboundQueue.add(Triple(targetServer, method, params))
            return
        }
        rpcWriteExecutor.execute {
            if (!connected.get() || !sendRPCNoWait(method, params)) {
                outboundQueue.add(Triple(targetServer, method, params))
            }
        }
    }

    /**
     * Lazy fire-and-forget RPC overload that executes [buildParams] off the Android UI thread on
     * [rpcWriteExecutor] so large `session.upsert` payloads (hundreds of processSteps / messages)
     * never stall main-thread taps or animations.
     */
    fun fireRPC(method: String, buildParams: () -> JSONObject) {
        val targetServer = activeServerId
        rpcWriteExecutor.execute {
            val params = buildParams()
            if (!connected.get() || !sendRPCNoWait(method, params)) {
                outboundQueue.add(Triple(targetServer, method, params))
            }
        }
    }

    /**
     * Sends a lightweight ephemeral RPC (such as browser screencast ack or live touch input)
     * strictly when connected, never enqueueing stale interactive events into offline outboundQueue.
     */
    fun sendTransientRPC(method: String, params: JSONObject) {
        if (!connected.get()) return
        rpcWriteExecutor.execute {
            if (connected.get()) {
                sendRawEnvelope("", method, params)
            }
        }
    }

    /**
     * Runs a coalesced transient RPC producer right at send time on [rpcWriteExecutor] so
     * high-rate 60-120Hz scroll deltas collapse in O(1) memory with zero queue backlog.
     */
    internal fun submitCoalescedTransientRPC(method: String, buildParams: () -> JSONObject?) {
        if (!connected.get()) return
        rpcWriteExecutor.execute {
            val p = buildParams() ?: return@execute
            if (connected.get()) {
                sendRawEnvelope("", method, p)
            }
        }
    }

    /**
     * Strictly FIFO non-blocking RPC queued on the exact same single-threaded [rpcWriteExecutor]
     * as [sendTransientRPC], guaranteeing touchStart -> touchMove -> touchEnd -> text/key ordering
     * on the wire with zero extra Thread creation per event.
     */
    fun callRPCOrderedAsync(
        method: String,
        params: JSONObject,
        timeoutMs: Long = 10_000L,
        onResult: (JSONObject?) -> Unit,
    ) {
        if (!connected.get()) {
            postMain { onResult(null) }
            return
        }
        val reqId = "m_rpc_${reqCounter.incrementAndGet()}"
        val delivered = AtomicBoolean(false)
        val sentAtNs = AtomicLong(0L)
        val trackRtt = shouldTrackOrderedRpcRtt(method)
        val timeoutRunnable = Runnable {
            if (delivered.compareAndSet(false, true)) {
                pendingRpcs.remove(reqId)
                onResult(null)
            }
        }
        pendingRpcs[reqId] = { obj ->
            if (delivered.compareAndSet(false, true)) {
                if (trackRtt && obj != null) {
                    val t0 = sentAtNs.get()
                    if (t0 > 0L) {
                        recordRttSample(((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L))
                    }
                }
                mainHandler?.removeCallbacks(timeoutRunnable)
                postMain { onResult(obj) }
            }
        }
        mainHandler?.postDelayed(timeoutRunnable, timeoutMs)
        rpcWriteExecutor.execute {
            if (trackRtt) sentAtNs.set(System.nanoTime())
            if (!connected.get() || !sendRawEnvelope(reqId, method, params)) {
                if (delivered.compareAndSet(false, true)) {
                    pendingRpcs.remove(reqId)
                    mainHandler?.removeCallbacks(timeoutRunnable)
                    postMain { onResult(null) }
                }
            }
        }
    }

    /**
     * Non-blocking RPC invocation that executes on a background thread and invokes [onResult]
     * on the Android main thread (or directly in JVM unit tests when mainHandler is null).
     */
    fun callRPCAsync(
        method: String,
        params: JSONObject,
        timeoutMs: Long = 10_000L,
        onResult: (JSONObject?) -> Unit,
    ) {
        if (!connected.get()) {
            postMain { onResult(null) }
            return
        }
        rpcAsyncExecutor.execute {
            val res = callRPCBlocking(method, params, timeoutMs)
            postMain { onResult(res) }
        }
    }

    fun callRPCBlocking(method: String, params: JSONObject, timeoutMs: Long = 5000L): JSONObject? {
        val reqId = "m_rpc_${reqCounter.incrementAndGet()}"
        val latch = CountDownLatch(1)
        var result: JSONObject? = null
        val trackRtt = method == "e2ee.upgrade" || method == "pair.auth" || method == "ping"
        val t0Ns = if (trackRtt) System.nanoTime() else 0L
        pendingRpcs[reqId] = { obj ->
            if (trackRtt && obj != null && t0Ns > 0L) {
                recordRttSample(((System.nanoTime() - t0Ns) / 1_000_000L).coerceAtLeast(1L))
            }
            result = obj
            latch.countDown()
        }
        if (method == "e2ee.upgrade") {
            pendingE2EEUpgradeReqId = reqId
        }
        try {
            if (!sendRawEnvelope(reqId, method, params)) {
                pendingRpcs.remove(reqId)
                return null
            }
            runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
            pendingRpcs.remove(reqId)
            return result
        } finally {
            if (method == "e2ee.upgrade" && pendingE2EEUpgradeReqId == reqId) {
                pendingE2EEUpgradeReqId = null
            }
        }
    }

    private fun ensureDiscoveryLoop() {
        if (!discoverLoopRunning.compareAndSet(false, true)) return
        thread(name = "milo-discover", isDaemon = true) {
            try {
                var backoffMs = 800L
                var lastStandbyHealMs = 0L
                while (started.get()) {
                    if (connected.get() || handshaking.get() || manualConnectInFlight.get() > 0) {
                        if (connected.get() && !handshaking.get() && manualConnectInFlight.get() == 0 && appCtx != null) {
                            val now = System.currentTimeMillis()
                            if (now - lastStandbyHealMs >= 20_000L) {
                                lastStandbyHealMs = now
                                warmStandbyHostsAsync()
                            }
                            if (activeTransportKind != TransportKind.LAN && activeTransportKind != TransportKind.USB) {
                                maybeUpgradeActiveConnectionToFasterDirect(forceNow = false)
                            }
                        }
                        Thread.sleep(2000L)
                        continue
                    }
                    val savedHosts = getSavedPairedHosts()
                    val preferredTarget = preferredServerId?.takeIf { it.isNotBlank() }?.let { pid ->
                        savedHosts.firstOrNull { it.serverId == pid || it.id == pid }
                    } ?: savedHosts.firstOrNull()
                    val combined = buildList {
                        addAll(explicitSeeds)
                        savedHosts.forEach { h ->
                            addAll(h.endpoints)
                            addAll(h.tailscaleEndpoints)
                            if (h.tunnelUrl.isNotBlank()) add(h.tunnelUrl)
                            if (h.wsUrl.isNotBlank() && !h.wsUrl.contains("/v1/relay/")) add(h.wsUrl)
                        }
                    }.distinct()
                    val best = MiloHostDiscovery.probeFastest(
                        explicitSeeds = combined,
                        includeUDPScan = !MiloHostDiscovery.isCellularOnlyNoWifi(),
                        probeTimeoutMs = 1200,
                        expectedServerId = preferredServerId.orEmpty(),
                        returnOnFirstLanHit = true,
                    )
                    if (connected.get() || handshaking.get() || manualConnectInFlight.get() > 0) {
                        Thread.sleep(1000L)
                        continue
                    }
                    val picked = pickBestPairedEndpoint(best)
                    if (picked != null) {
                        val (target, matchedRec) = picked
                        if (matchedRec != null) {
                            if (matchedRec.deviceToken.isNotBlank()) saveDeviceToken(matchedRec.deviceToken)
                            if (matchedRec.hostPubKey.isNotBlank()) savePinnedPubKey(matchedRec.hostPubKey)
                        }
                        saveLastWsUrl(target.wsUrl)
                        openWebSocket(
                            target.wsUrl,
                            rttMs = target.rttMs,
                            expectedPubKey = matchedRec?.hostPubKey.orEmpty(),
                            expectedServerId = matchedRec?.serverId ?: target.serverId,
                            authToken = matchedRec?.deviceToken.orEmpty(),
                        )
                        backoffMs = 1000L
                        Thread.sleep(3000L)
                        if (started.get() && !connected.get() && !handshaking.get() && manualConnectInFlight.get() == 0 && preferredTarget != null) {
                            val failName = matchedRec?.name?.takeIf { it.isNotBlank() } ?: preferredTarget.name
                            postMain { listener?.onAutoConnectFailed(failName) }
                        }
                    } else if (reconnectSavedHost(idOrServerId = preferredServerId, forceRelay = true)) {
                        backoffMs = 1500L
                        Thread.sleep(4000L)
                        if (started.get() && !connected.get() && !handshaking.get() && manualConnectInFlight.get() == 0 && preferredTarget != null) {
                            postMain { listener?.onAutoConnectFailed(preferredTarget.name) }
                        }
                    } else {
                        if (started.get() && !connected.get() && !handshaking.get() && manualConnectInFlight.get() == 0 && preferredTarget != null) {
                            postMain { listener?.onAutoConnectFailed(preferredTarget.name) }
                        }
                        Thread.sleep(backoffMs)
                        backoffMs = (backoffMs * 2L).coerceAtMost(8000L)
                    }
                }
            } finally {
                discoverLoopRunning.set(false)
            }
        }
    }

    private fun openWebSocket(
        wsUrl: String,
        rttMs: Long?,
        relayOfferToken: String = "",
        relayRequestApproval: Boolean = false,
        relayDeviceName: String = "Android Phone",
        expectedPubKey: String = "",
        expectedServerId: String = "",
        authToken: String? = null,
        allowNewPair: Boolean = false,
        parkExisting: Boolean = false,
        onRelayDone: ((PairExchangeResult) -> Unit)? = null,
        onDirectDone: ((Boolean, Throwable?) -> Unit)? = null,
    ) {
        synchronized(socketLock) {
            onDirectConnectDone?.let { stale ->
                onDirectConnectDone = null
                stale(false, IllegalStateException("replaced"))
            }
            val switchingHost = parkExisting ||
                (expectedServerId.isNotBlank() && activeServerId != null && activeServerId != expectedServerId)
            if (parkExisting) {
                parkActiveConnectionLocked()
            } else {
                socket?.close()
                relayKeyPair?.priv32?.fill(0)
            }
            deferredResyncPending.set(false)
            clearChunkBuffers()
            drainAndFailPendingRpcs()
            if (switchingHost) {
                LiveBrowserManager.clearAllSessions()
            }
            synchronized(sendCryptoLock) {
                if (!parkExisting) {
                    e2eeKey?.fill(0)
                    c2sKey?.fill(0)
                    s2cKey?.fill(0)
                }
                e2eeKey = null
                c2sKey = null
                s2cKey = null
                isNKv2Active = false
                isBinaryEnvelopesActive = false
                sendSeq.set(0L)
            }
            pendingE2EEUpgradeReqId = null
            recvReplayWindow = null
            activeSafetyCode = ""
            activeE2EEProtocol = ""
            activeRttMs = rttMs

            val relay = wsUrl.contains("/v1/relay/")
            isRelayMode = relay
            allowNewPairPin = allowNewPair
            activeTransportKind = MiloHostDiscovery.classifyTransport(wsUrl)
            // Always generate a fresh per-connection ephemeral X25519 keypair for relay sessions
            // so counter seq=1..N never reuses a (key, nonce) pair across reconnects.
            val freshRelayKp = if (relay) generateX25519KeyPairOrNull() else null
            relayKeyPair = freshRelayKp
            if (freshRelayKp != null) {
                lastHandshakeEphemeralPubB64 = Base64.getEncoder().encodeToString(freshRelayKp.pub32)
            }
            relayReadyLatch = if (relay) CountDownLatch(1) else null
            pendingRelayOfferToken = relayOfferToken
            pendingRelayRequestApproval = relayRequestApproval
            pendingRelayDeviceName = relayDeviceName
            expectedHostPubKey = expectedPubKey
            expectedTargetServerId = expectedServerId
            val resolvedAuthToken = authToken ?: run {
                val rec = findSavedHostByEndpointOrServerId(wsUrl, expectedServerId)
                when {
                    rec != null && rec.deviceToken.isNotBlank() -> rec.deviceToken
                    isLoopbackWsUrl(wsUrl) -> memLocalAuthToken.orEmpty().ifBlank { currentDeviceToken().orEmpty() }
                    getSavedPairedHosts().isEmpty() -> currentDeviceToken().orEmpty()
                    else -> ""
                }
            }
            pendingSocketAuthToken = resolvedAuthToken
            onRelayPairDone = onRelayDone
            onDirectConnectDone = onDirectDone
            handshaking.set(true)
            connected.set(false)
            activeWsUrl = wsUrl

            // Request ?e2ee=1 on direct WebSockets so daemon withholds plaintext initial snapshot until e2ee.upgrade finishes.
            val connectUrl = if (relay || wsUrl.contains("e2ee=")) {
                wsUrl
            } else {
                val sep = if (wsUrl.contains('?')) '&' else '?'
                "${wsUrl}${sep}e2ee=1"
            }

            lateinit var ws: MiloWebSocket
            ws = MiloWebSocket(
                wsUrl = connectUrl,
                headers = buildAuthHeaders(connectUrl, resolvedAuthToken),
                onOpen = {
                    thread(name = "milo-ws-handshake", isDaemon = true) {
                        try {
                            performHandshake(ws, wsUrl, rttMs)
                        } finally {
                            if (socket === ws) handshaking.set(false)
                            onRelayPairDone?.let { cb ->
                                onRelayPairDone = null
                                if (!connected.get()) {
                                    cb(PairExchangeResult(ok = false, error = L("中继配对握手未完成", "Relay pairing handshake incomplete"), transport = TransportKind.RELAY))
                                }
                            }
                            onDirectConnectDone?.let { cb ->
                                onDirectConnectDone = null
                                cb(connected.get(), if (connected.get()) null else IllegalStateException("handshake_failed"))
                            }
                        }
                    }
                },
                onText = { txt -> handleIncomingTextForSocket(ws, txt) },
                onClosed = { closeErr -> handleSocketClosed(ws, closeErr) },
                onBinary = { pkt -> handleIncomingBinaryForSocket(ws, pkt) },
            )
            socket = ws
            ws.connect()
        }
    }

    internal fun decodeBinaryEnvelopeJson(plain: ByteArray): JSONObject? {
        if (plain.size <= 1) return null
        return when (plain[0].toInt() and 0xFF) {
            0xBD -> runCatching {
                JSONObject(String(plain, 1, plain.size - 1, Charsets.UTF_8))
            }.getOrNull()
            0xBE -> runCatching {
                GZIPInputStream(ByteArrayInputStream(plain, 1, plain.size - 1), 8192).use { gz ->
                    val out = ByteArrayOutputStream((plain.size * 4).coerceAtMost(2 * 1024 * 1024))
                    val buf = ByteArray(16384)
                    var total = 0L
                    while (true) {
                        val n = gz.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > 32L * 1024L * 1024L) {
                            throw SecurityException("Decompressed E2EE envelope exceeded 32 MiB")
                        }
                        out.write(buf, 0, n)
                    }
                    JSONObject(String(out.toByteArray(), Charsets.UTF_8))
                }
            }.getOrNull()
            else -> null
        }
    }

    private fun applyStandbyEnvelope(st: StandbyHostSession, env: JSONObject) {
        when (env.optString("type", "")) {
            "sync.snapshot" -> {
                val snapObj = env.optJSONObject("snapshot") ?: return
                val snap = runCatching { MiloWireCodec.decodeSnapshot(snapObj) }.getOrNull() ?: return
                st.lastRev.set(snap.rev)
                st.latestSnapshot = snap
                st.hasPendingDeltas = false
                syncSavedHostFromSnapshot(snap, st.wsUrl)
                postMain { listener?.onStandbySnapshotReceived(snap) }
            }
            "sync.delta", "sync.delta_batch" -> {
                // Keep st.lastRev pinned to st.latestSnapshot.rev so promotion fetches ONLY missing deltas!
                st.hasPendingDeltas = true
            }
        }
    }

    private fun handleIncomingBinaryOnStandby(ws: MiloWebSocket, pkt: ByteArray) {
        val st = standbySessions.values.firstOrNull { it.socket === ws } ?: return
        val env: JSONObject? = synchronized(st.cryptoLock) {
            if (st.closed) return
            val plain = synchronized(st.recvReplayWindow) {
                NativePhysicsEngine.sessionOpenCounter(
                    st.s2cKey,
                    NativePhysicsEngine.DIR_SERVER_TO_CLIENT,
                    st.recvReplayWindow,
                    pkt,
                )
            }
            if (plain == null) {
                standbySessions.remove(st.serverId, st)
                st.closeAndZero()
                postMain { listener?.onStandbyStateChanged() }
                return
            }
            if (plain.isNotEmpty() && (plain[0].toInt() and 0xFF) == 0xBF) {
                return
            }
            val parsed = decodeBinaryEnvelopeJson(plain)
            if (parsed == null) {
                standbySessions.remove(st.serverId, st)
                st.closeAndZero()
                postMain { listener?.onStandbyStateChanged() }
                return
            }
            parsed
        }
        if (env != null) applyStandbyEnvelope(st, env)
    }

    private fun handleIncomingBinaryForSocket(ws: MiloWebSocket, pkt: ByteArray) {
        var activeS2c: ByteArray? = null
        var activeWin: CounterReplayWindow? = null
        var activeNk = false
        val isActive = synchronized(socketLock) {
            if (socket === ws) {
                activeS2c = s2cKey
                activeWin = recvReplayWindow
                activeNk = isNKv2Active
                true
            } else {
                false
            }
        }
        if (!isActive) {
            handleIncomingBinaryOnStandby(ws, pkt)
            return
        }
        val s2c = activeS2c
        val win = activeWin
        if (!activeNk || s2c == null || s2c.size != 32 || win == null) {
            if (synchronized(socketLock) { socket === ws }) {
                ws.close()
            } else {
                handleIncomingBinaryOnStandby(ws, pkt)
            }
            return
        }
        val plain = synchronized(win) {
            NativePhysicsEngine.sessionOpenCounter(
                s2c,
                NativePhysicsEngine.DIR_SERVER_TO_CLIENT,
                win,
                pkt,
            )
        }
        if (plain == null || plain.isEmpty()) {
            if (synchronized(socketLock) { socket === ws && s2cKey === s2c }) {
                ws.close()
            }
            return
        }
        val magic = plain[0].toInt() and 0xFF
        if (magic == 0xBF) {
            // Binary live browser frame format: [0xBF magic (1B)][metaLen uint32 BE (4B)][metaJSON][rawJPEG]
            if (plain.size <= 5) return
            val metaLen = ((plain[1].toInt() and 0xFF) shl 24) or
                ((plain[2].toInt() and 0xFF) shl 16) or
                ((plain[3].toInt() and 0xFF) shl 8) or
                (plain[4].toInt() and 0xFF)
            if (metaLen <= 0 || 5 + metaLen >= plain.size) {
                return
            }
            val metaObj = runCatching {
                JSONObject(String(plain, 5, metaLen, Charsets.UTF_8))
            }.getOrNull() ?: return
            val jpegOffset = 5 + metaLen
            val jpegLen = plain.size - jpegOffset
            if (synchronized(socketLock) { socket === ws }) {
                LiveBrowserManager.onIncomingBinaryFrame(metaObj, plain, jpegOffset, jpegLen)
            }
            return
        }
        val env = decodeBinaryEnvelopeJson(plain)
        if (env == null) {
            if (synchronized(socketLock) { socket === ws }) {
                ws.close()
            }
            return
        }
        if (synchronized(socketLock) { socket === ws }) {
            handleEnvelopeObject(env)
        } else {
            val st = standbySessions.values.firstOrNull { it.socket === ws }
            if (st != null) applyStandbyEnvelope(st, env)
        }
    }

    private fun handleIncomingTextOnStandby(ws: MiloWebSocket, raw: String) {
        val st = standbySessions.values.firstOrNull { it.socket === ws } ?: return
        val env: JSONObject? = synchronized(st.cryptoLock) {
            if (st.closed) return
            val e2ee2B64 = if (raw.length > 12 && raw.startsWith("{\"e2ee2\":\"") && raw.endsWith("\"}")) {
                raw.substring(10, raw.length - 2)
            } else {
                runCatching { JSONObject(raw).optString("e2ee2", "") }.getOrDefault("")
            }
            if (e2ee2B64.isEmpty()) {
                standbySessions.remove(st.serverId, st)
                st.closeAndZero()
                postMain { listener?.onStandbyStateChanged() }
                return
            }
            val pkt = runCatching { Base64.getDecoder().decode(e2ee2B64) }.getOrNull()
            val plain = if (pkt != null) {
                synchronized(st.recvReplayWindow) {
                    NativePhysicsEngine.sessionOpenCounter(
                        st.s2cKey,
                        NativePhysicsEngine.DIR_SERVER_TO_CLIENT,
                        st.recvReplayWindow,
                        pkt,
                    )
                }
            } else null
            val parsed = if (plain != null) runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() else null
            if (parsed == null) {
                standbySessions.remove(st.serverId, st)
                st.closeAndZero()
                postMain { listener?.onStandbyStateChanged() }
                return
            }
            parsed
        }
        if (env != null) applyStandbyEnvelope(st, env)
    }

    private fun handleIncomingTextForSocket(ws: MiloWebSocket, raw: String) {
        var activeS2c: ByteArray? = null
        var activeWin: CounterReplayWindow? = null
        var activeNk = false
        var activeRelay = false
        var expectedUpg: String? = null
        val isActive = synchronized(socketLock) {
            if (socket === ws) {
                activeS2c = s2cKey
                activeWin = recvReplayWindow
                activeNk = isNKv2Active
                activeRelay = isRelayMode
                expectedUpg = pendingE2EEUpgradeReqId
                true
            } else {
                false
            }
        }
        if (!isActive) {
            handleIncomingTextOnStandby(ws, raw)
            return
        }
        if (!activeRelay && activeNk) {
            val s2c = activeS2c
            val win = activeWin
            if (s2c == null || s2c.size != 32 || win == null) {
                if (synchronized(socketLock) { socket === ws }) ws.close() else handleIncomingTextOnStandby(ws, raw)
                return
            }
            val e2ee2B64 = if (raw.length > 12 && raw.startsWith("{\"e2ee2\":\"") && raw.endsWith("\"}")) {
                raw.substring(10, raw.length - 2)
            } else {
                runCatching { JSONObject(raw).optString("e2ee2", "") }.getOrDefault("")
            }
            if (e2ee2B64.isEmpty()) {
                if (synchronized(socketLock) { socket === ws }) ws.close()
                return
            }
            val pkt = runCatching { Base64.getDecoder().decode(e2ee2B64) }.getOrNull()
            val plain = if (pkt != null) {
                synchronized(win) {
                    NativePhysicsEngine.sessionOpenCounter(
                        s2c,
                        NativePhysicsEngine.DIR_SERVER_TO_CLIENT,
                        win,
                        pkt,
                    )
                }
            } else null
            val env = if (plain != null) runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() else null
            if (env == null) {
                if (synchronized(socketLock) { socket === ws && s2cKey === s2c }) ws.close()
                return
            }
            if (synchronized(socketLock) { socket === ws }) {
                handleEnvelopeObject(env)
            } else {
                val st = standbySessions.values.firstOrNull { it.socket === ws }
                if (st != null) applyStandbyEnvelope(st, env)
            }
            return
        }
        if (!activeRelay && !activeNk) {
            val obj = runCatching { JSONObject(raw) }.getOrNull()
            if (obj == null || expectedUpg.isNullOrBlank() || obj.optString("id", "") != expectedUpg) {
                if (synchronized(socketLock) { socket === ws }) ws.close()
                return
            }
            handleEnvelopeObject(obj)
            return
        }
        handleIncomingText(raw)
    }

    private fun handleSocketClosed(ws: MiloWebSocket, closeErr: Throwable?) {
        val closedActiveUrl: String?
        val closedActiveSid: String?
        var wasActive = false
        synchronized(socketLock) {
            if (socket === ws) {
                wasActive = true
                closedActiveUrl = activeWsUrl
                closedActiveSid = activeServerId
                handshaking.set(false)
                connected.set(false)
                e2eeKey = null
                synchronized(sendCryptoLock) {
                    c2sKey = null
                    isNKv2Active = false
                    isBinaryEnvelopesActive = false
                }
                s2cKey = null
                pendingE2EEUpgradeReqId = null
                recvReplayWindow = null
                relayKeyPair?.priv32?.fill(0)
                relayKeyPair = null
                relayReadyLatch?.countDown()
                onRelayPairDone?.let { cb ->
                    onRelayPairDone = null
                    cb(
                        PairExchangeResult(
                            ok = false,
                            error = closeErr?.message?.takeIf { it.isNotBlank() } ?: L("无法连接到中继服务器", "Unable to connect to relay server"),
                            transport = TransportKind.RELAY,
                        ),
                    )
                }
                onDirectConnectDone?.let { cb ->
                    onDirectConnectDone = null
                    cb(false, closeErr)
                }
            } else {
                closedActiveUrl = null
                closedActiveSid = null
            }
        }
        if (wasActive) {
            drainAndFailPendingRpcs()
            appCtx?.let { MiloStreamService.updateConnectionState(it, false) }
            postMain { listener?.onConnectionChanged(false, closedActiveUrl, closedActiveSid, null) }
            return
        }
        val st = standbySessions.values.firstOrNull { it.socket === ws }
        if (st != null) {
            standbySessions.remove(st.serverId, st)
            st.closeAndZero()
            postMain { listener?.onStandbyStateChanged() }
        }
    }

    private fun purgeOutboundQueueForOtherServers(newServerId: String) {
        if (newServerId.isBlank()) return
        val it = outboundQueue.iterator()
        while (it.hasNext()) {
            val item = it.next()
            if (item.first == null || item.first != newServerId) {
                it.remove()
            }
        }
    }

    private fun generateRandomNonceB64(numBytes: Int = 32): String {
        val raw = ByteArray(numBytes).also { rng.nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    private fun performHandshake(ws: MiloWebSocket, wsUrl: String, rttMs: Long?) {
        if (isRelayMode) {
            runCatching { relayReadyLatch?.await(4500L, TimeUnit.MILLISECONDS) }
            if (socket !== ws || !isNKv2Active || c2sKey == null || s2cKey == null) {
                if (socket === ws) ws.close()
                return
            }
            val needsPairExchange = pendingRelayOfferToken.isNotBlank() || pendingRelayRequestApproval
            if (needsPairExchange) {
                val idKp = getOrCreateClientIdentityKeyPair() ?: relayKeyPair
                val cliPubB64 = idKp?.let { Base64.getEncoder().encodeToString(it.pub32) }.orEmpty()
                val exResp = callRPCBlocking(
                    "pair.exchange",
                    JSONObject().apply {
                        if (pendingRelayOfferToken.isNotBlank()) put("offerToken", pendingRelayOfferToken)
                        if (cliPubB64.isNotBlank()) put("clientPubKey", cliPubB64)
                        put("deviceName", pendingRelayDeviceName)
                        put("platform", "Android")
                        put("osKind", "ANDROID")
                        put("deviceId", getOrCreateDeviceId())
                        put("transport", "RELAY")
                    },
                    5000L,
                )
                val resObj = exResp?.optJSONObject("result")
                if (exResp == null || !exResp.optBoolean("ok", false) || resObj == null) {
                    val pending = resObj?.optBoolean("pendingApproval", false) == true
                    val approvalCode = resObj?.optString("approvalCode", "").orEmpty()
                    val err = exResp?.optString("error", L("Relay 配对验证失败", "Relay pairing verification failed")) ?: L("Relay 配对超时", "Relay pairing timed out")
                    onRelayPairDone?.let { cb ->
                        onRelayPairDone = null
                        cb(
                            PairExchangeResult(
                                ok = false,
                                serverId = resObj?.optString("serverId", activeServerId.orEmpty()).orEmpty(),
                                error = err,
                                safetyFingerprint = resObj?.optString("safetyFingerprint", activeSafetyCode).orEmpty(),
                                pendingApproval = pending,
                                approvalCode = approvalCode,
                                transport = TransportKind.RELAY,
                            ),
                        )
                    }
                    ws.close()
                    return
                }
                val srvId = resObj.optString("serverId", activeServerId.orEmpty())
                val hostName = resObj.optString("hostName", "Mac Host")
                val hostPub = resObj.optString("hostPubKey", "")
                val tok = resObj.optString("deviceToken", "")
                val safetyFP = activeSafetyCode.ifBlank { resObj.optString("safetyFingerprint", "") }
                val osKind = runCatching { HostOsKind.valueOf(resObj.optString("osKind", "MACOS").uppercase()) }.getOrDefault(HostOsKind.MACOS)
                val eps = decodeStrArr(resObj.optJSONArray("endpoints"))
                val tsEps = decodeStrArr(resObj.optJSONArray("tailscaleEndpoints"))
                val tunUrl = resObj.optString("tunnelUrl", "")
                val rawRelay = resObj.optString("relayUrl", wsUrl).ifBlank { wsUrl }
                val permRelay = buildRelayUrlForServerId(rawRelay, srvId)
                if (srvId.isNotBlank()) preferredServerId = srvId
                if (tok.isNotBlank()) saveDeviceToken(tok)
                if (hostPub.isNotBlank()) savePinnedPubKey(hostPub)
                saveLastWsUrl(permRelay)
                val recId = srvId.ifBlank { "relay_${srvId.hashCode()}" }
                savePairedHost(
                    PairedHostRecord(
                        id = recId,
                        name = hostName,
                        wsUrl = permRelay,
                        deviceToken = tok,
                        serverId = srvId,
                        hostPubKey = hostPub,
                        osKind = osKind,
                        endpoints = eps,
                        tailscaleEndpoints = tsEps,
                        tunnelUrl = tunUrl,
                        relayUrl = permRelay,
                        safetyFingerprint = safetyFP,
                    ),
                )
                refreshExplicitSeedsFromSavedHosts()
                if (safetyFP.isNotBlank()) activeSafetyCode = safetyFP
                onRelayPairDone?.let { cb ->
                    onRelayPairDone = null
                    cb(
                        PairExchangeResult(
                            ok = true,
                            hostId = recId,
                            hostName = hostName,
                            wsUrl = permRelay,
                            serverId = srvId,
                            osKind = osKind,
                            token = tok,
                            safetyFingerprint = safetyFP,
                            transport = TransportKind.RELAY,
                        ),
                    )
                }
            } else {
                val authResp = callRPCBlocking(
                    "pair.auth",
                    JSONObject().apply {
                        put("deviceToken", currentDeviceToken().orEmpty())
                        put("deviceId", getOrCreateDeviceId())
                    },
                    4000L,
                )
                if (authResp?.optBoolean("ok", false) != true) {
                    ws.close()
                    return
                }
            }
        } else {
            // 1. Fresh per-connection ephemeral X25519 + bilateral nonce Noise_NK v2 upgrade (fail-closed)
            val kp = generateX25519KeyPairOrNull()
            if (kp == null) {
                if (socket === ws) ws.close()
                return
            }
            var e2eeEstablished = false
            try {
                val cliPubB64 = Base64.getEncoder().encodeToString(kp.pub32)
                val clientNonce = generateRandomNonceB64(32)
                lastHandshakeClientNonce = clientNonce
                lastHandshakeEphemeralPubB64 = cliPubB64
                val upgResp = callRPCBlocking(
                    "e2ee.upgrade",
                    JSONObject().apply {
                        put("clientPubKey", cliPubB64)
                        put("protocol", "nk-v2")
                        put("clientNonce", clientNonce)
                        put("binaryFrames", true)
                        put("binaryEnvelopes", true)
                    },
                    8000L,
                )
                if (upgResp != null && upgResp.optBoolean("ok", false)) {
                    val res = upgResp.optJSONObject("result")
                    val hostPubB64 = res?.optString("hostPubKey", "") ?: ""
                    val serverId = res?.optString("serverId", "") ?: ""
                    val proto = res?.optString("protocol", "") ?: ""
                    val serverNonce = res?.optString("serverNonce", "") ?: ""
                    val binEnvelopes = res?.optBoolean("binaryEnvelopes", false) == true
                    val daemonTransport = res?.optString("transport", "")?.trim()?.uppercase().orEmpty()
                    // Reject silent nk-v2 -> v1 downgrade, missing serverNonce, and empty host keys.
                    if (!proto.equals("nk-v2", ignoreCase = true) || hostPubB64.isBlank() || serverId.isBlank() || serverNonce.isBlank()) {
                        if (socket === ws) ws.close()
                        return
                    }
                    if (daemonTransport == "TAILSCALE" && activeTransportKind == TransportKind.LAN) {
                        activeTransportKind = TransportKind.TAILSCALE
                    } else if (daemonTransport == "TUNNEL" && activeTransportKind == TransportKind.LAN) {
                        activeTransportKind = TransportKind.TUNNEL
                    }
                    if (expectedTargetServerId.isNotBlank() && expectedTargetServerId != serverId) {
                        onDirectConnectDone?.let { cb ->
                            onDirectConnectDone = null
                            cb(false, SecurityException("server_id_mismatch"))
                        }
                        if (socket === ws) ws.close()
                        return
                    }
                    val pinned = try {
                        effectivePinnedPubKey(wsUrl, serverId)
                    } catch (sec: SecurityException) {
                        onDirectConnectDone?.let { cb ->
                            onDirectConnectDone = null
                            cb(false, sec)
                        }
                        if (socket === ws) ws.close()
                        return
                    }
                    if (!allowNewPairPin && pinned.isNotBlank() && pinned != hostPubB64) {
                        onDirectConnectDone?.let { cb ->
                            onDirectConnectDone = null
                            cb(false, SecurityException("host_pubkey_mismatch"))
                        }
                        if (socket === ws) ws.close()
                        return
                    }
                    val sessionCtx = "$serverId|$clientNonce|$serverNonce"
                    deriveDirectionalSessionKeys(kp, hostPubB64, sessionCtx)?.let { keys ->
                        var shouldPersistPin = false
                        synchronized(socketLock) {
                            if (socket === ws) {
                                if (serverId.isNotBlank() && activeServerId != null && activeServerId != serverId) {
                                    lastRev.set(0L)
                                    purgeOutboundQueueForOtherServers(serverId)
                                    LiveBrowserManager.clearAllSessions()
                                }
                                synchronized(sendCryptoLock) {
                                    c2sKey?.fill(0)
                                    c2sKey = keys.c2sKey
                                    s2cKey?.fill(0)
                                    s2cKey = keys.s2cKey
                                    isNKv2Active = true
                                    isBinaryEnvelopesActive = binEnvelopes
                                    sendSeq.set(0L)
                                }
                                recvReplayWindow = CounterReplayWindow()
                                activeE2EEProtocol = "nk-v2"
                                activeSafetyCode = keys.safetyLabel
                                activeServerId = serverId
                                shouldPersistPin = allowNewPairPin || pinned == hostPubB64 || getSavedPairedHosts().isEmpty()
                                e2eeEstablished = true
                            }
                        }
                        if (shouldPersistPin) {
                            savePinnedPubKey(hostPubB64)
                        }
                    }
                }
            } finally {
                kp.priv32.fill(0)
            }
            if (!e2eeEstablished) {
                if (socket === ws) ws.close()
                return
            }
            // Authenticate deviceToken strictly INSIDE the verified nk-v2 encrypted channel on remote ws://
            val authTok = pendingSocketAuthToken
            if (!canUseDirectHttpTransport(wsUrl)) {
                if (authTok.isBlank()) {
                    onDirectConnectDone?.let { cb ->
                        onDirectConnectDone = null
                        cb(false, SecurityException("unauthorized: missing_device_token"))
                    }
                    if (socket === ws) ws.close()
                    return
                }
                val authResp = callRPCBlocking(
                    "pair.auth",
                    JSONObject().apply {
                        put("deviceToken", authTok)
                        put("deviceId", getOrCreateDeviceId())
                    },
                    5000L,
                )
                if (authResp?.optBoolean("ok", false) != true) {
                    onDirectConnectDone?.let { cb ->
                        onDirectConnectDone = null
                        cb(false, SecurityException("unauthorized: ${authResp?.optString("error", "pair_auth_failed").orEmpty()}"))
                    }
                    if (socket === ws) ws.close()
                    return
                }
            }
        }

        // 2. Hello handshake (resumes cleanly with lastRev and fetches snapshot inside E2EE channel)
        val helloResp = callRPCBlocking(
            "hello",
            JSONObject().apply {
                put("lastRev", lastRev.get())
                put("compactSnapshot", true)
            },
            15_000L,
        )
        if (helloResp != null && socket === ws) {
            applySyncEnvelope(helloResp, suppressAutoConnCallback = true)
            connected.set(true)
            val finalRtt = rttMs ?: activeRttMs
            activeRttMs = finalRtt
            activeServerId?.takeIf { it.isNotBlank() }?.let { sid ->
                if (!wsUrl.contains("/v1/relay/") && !isLoopbackWsUrl(wsUrl)) {
                    lastWorkingWsByServer[sid] = wsUrl
                }
            }
            onDirectConnectDone?.let { cb ->
                onDirectConnectDone = null
                cb(true, null)
            }
            val hostName = getSavedPairedHosts().firstOrNull {
                it.serverId.isNotBlank() && it.serverId == activeServerId
            }?.name.orEmpty()
            appCtx?.let { MiloStreamService.updateConnectionState(it, true, hostName) }
            postMain { listener?.onConnectionChanged(true, wsUrl, activeServerId, finalRtt) }
            drainOutboundQueue()
            LiveBrowserManager.onTransportReconnected()
            refreshRttPingAsync()
            if (appCtx != null) {
                warmStandbyHostsAsync()
                if (activeTransportKind != TransportKind.LAN && activeTransportKind != TransportKind.USB) {
                    mainHandler?.postDelayed({
                        maybeUpgradeActiveConnectionToFasterDirect(forceNow = false)
                    }, 700L)
                }
            }
        } else if (socket === ws) {
            ws.close()
        }
    }

    private fun drainOutboundQueue() {
        rpcWriteExecutor.execute {
            val curServer = activeServerId
            while (connected.get()) {
                val item = outboundQueue.poll() ?: break
                if (item.first != null && curServer != null && item.first != curServer) {
                    continue
                }
                if (!sendRPCNoWait(item.second, item.third)) {
                    outboundQueue.add(item)
                    break
                }
            }
        }
    }

    private fun sendRPCNoWait(method: String, params: JSONObject): Boolean {
        val id = "m_rpc_${reqCounter.incrementAndGet()}"
        return sendRawEnvelope(id, method, params)
    }

    private fun sendRawEnvelope(reqId: String, method: String, params: JSONObject): Boolean {
        val ws = socket ?: return false
        val bodyBytes = JSONObject().apply {
            if (reqId.isNotEmpty()) put("id", reqId)
            put("method", method)
            put("params", params)
        }.toString().toByteArray(Charsets.UTF_8)

        if (isRelayMode) {
            val rkp = relayKeyPair ?: return false
            synchronized(sendCryptoLock) {
                val c2s = c2sKey
                if (!isNKv2Active || c2s == null || c2s.size != 32) return false
                val seq = sendSeq.incrementAndGet()
                val sealed = NativePhysicsEngine.sessionSealCounter(c2s, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, seq, bodyBytes) ?: return false
                val packet = ByteArray(32 + sealed.size)
                System.arraycopy(rkp.pub32, 0, packet, 0, 32)
                System.arraycopy(sealed, 0, packet, 32, sealed.size)
                val relayWire = "{\"type\":\"relay.msg2\",\"payload\":\"" + Base64.getEncoder().encodeToString(packet) + "\"}"
                return ws.sendText(relayWire)
            }
        }
        synchronized(sendCryptoLock) {
            val c2s = c2sKey
            if (isNKv2Active) {
                if (c2s == null || c2s.size != 32) return false
                val seq = sendSeq.incrementAndGet()
                val sealed = NativePhysicsEngine.sessionSealCounter(c2s, NativePhysicsEngine.DIR_CLIENT_TO_SERVER, seq, bodyBytes) ?: return false
                if (isBinaryEnvelopesActive) {
                    return ws.sendBinary(sealed)
                }
                return ws.sendText("{\"e2ee2\":\"" + Base64.getEncoder().encodeToString(sealed) + "\"}")
            }
            // Fail-closed: only e2ee.upgrade may be sent before Noise_NK v2 session is established.
            if (method != "e2ee.upgrade") return false
            return ws.sendText(String(bodyBytes, Charsets.UTF_8))
        }
    }

    private fun handleIncomingText(raw: String) {
        if (isRelayMode) {
            val ctrl = runCatching { JSONObject(raw) }.getOrNull() ?: run {
                socket?.close()
                return
            }
            when (ctrl.optString("type")) {
                "relay.ready" -> {
                    val serverId = ctrl.optString("serverId", "")
                    val hostPubB64 = ctrl.optString("pubKey", "")
                    val pinned = try {
                        effectivePinnedPubKey(activeWsUrl.orEmpty(), serverId)
                    } catch (_: SecurityException) {
                        relayReadyLatch?.countDown()
                        socket?.close()
                        return
                    }
                    if (!allowNewPairPin && pinned.isNotBlank() && (hostPubB64.isBlank() || pinned != hostPubB64)) {
                        relayReadyLatch?.countDown()
                        socket?.close()
                        return
                    }
                    val rkp = relayKeyPair
                    var derived = false
                    if (rkp != null && serverId.isNotBlank() && hostPubB64.isNotBlank()) {
                        deriveDirectionalSessionKeys(rkp, hostPubB64, serverId)?.let { keys ->
                            val nextWin = CounterReplayWindow()
                            synchronized(sendCryptoLock) {
                                c2sKey?.fill(0)
                                c2sKey = keys.c2sKey
                                s2cKey?.fill(0)
                                s2cKey = keys.s2cKey
                                isNKv2Active = true
                                sendSeq.set(0L)
                                recvReplayWindow = nextWin
                            }
                            activeE2EEProtocol = "nk-v2"
                            activeSafetyCode = keys.safetyLabel
                            if (serverId.isNotBlank() && activeServerId != null && activeServerId != serverId) {
                                lastRev.set(0L)
                                purgeOutboundQueueForOtherServers(serverId)
                                LiveBrowserManager.clearAllSessions()
                            }
                            activeServerId = serverId
                            derived = true
                        }
                    }
                    relayReadyLatch?.countDown()
                    if (!derived) {
                        socket?.close()
                    }
                    return
                }
                "relay.msg2" -> {
                    val s2c = s2cKey
                    val win = recvReplayWindow
                    val payloadB64 = ctrl.optString("payload", "")
                    val pkt = if (payloadB64.isNotEmpty()) runCatching { Base64.getDecoder().decode(payloadB64) }.getOrNull() else null
                    val plain = if (s2c != null && win != null && pkt != null) {
                        synchronized(win) {
                            NativePhysicsEngine.sessionOpenCounter(
                                s2c,
                                NativePhysicsEngine.DIR_SERVER_TO_CLIENT,
                                win,
                                pkt,
                            )
                        }
                    } else null
                    if (plain == null || plain.isEmpty()) {
                        socket?.close()
                        return
                    }
                    val magic = plain[0].toInt() and 0xFF
                    if (magic == 0xBF) {
                        if (plain.size <= 5) return
                        val metaLen = ((plain[1].toInt() and 0xFF) shl 24) or
                            ((plain[2].toInt() and 0xFF) shl 16) or
                            ((plain[3].toInt() and 0xFF) shl 8) or
                            (plain[4].toInt() and 0xFF)
                        if (metaLen <= 0 || 5 + metaLen >= plain.size) return
                        val metaObj = runCatching {
                            JSONObject(String(plain, 5, metaLen, Charsets.UTF_8))
                        }.getOrNull() ?: return
                        LiveBrowserManager.onIncomingBinaryFrame(metaObj, plain, 5 + metaLen, plain.size - 5 - metaLen)
                        return
                    }
                    val env = if (magic == 0xBD || magic == 0xBE) {
                        decodeBinaryEnvelopeJson(plain)
                    } else {
                        runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull()
                    }
                    if (env == null) {
                        socket?.close()
                        return
                    }
                    handleEnvelopeObject(env)
                    return
                }
                "relay.wake" -> return
                "relay.error" -> {
                    relayReadyLatch?.countDown()
                    socket?.close()
                    return
                }
                else -> {
                    // Fail-closed: never fall through out of relay mode to plaintext frame processing.
                    socket?.close()
                    return
                }
            }
        }
        val s2c = s2cKey
        if (isNKv2Active) {
            if (s2c == null || s2c.size != 32) {
                socket?.close()
                return
            }
            val e2ee2B64 = if (raw.length > 12 && raw.startsWith("{\"e2ee2\":\"") && raw.endsWith("\"}")) {
                raw.substring(10, raw.length - 2)
            } else {
                runCatching { JSONObject(raw).optString("e2ee2", "") }.getOrDefault("")
            }
            if (e2ee2B64.isEmpty()) {
                // Fail-closed: plaintext or downgrade frame received after NK-v2 upgrade.
                socket?.close()
                return
            }
            val pkt = runCatching { Base64.getDecoder().decode(e2ee2B64) }.getOrNull()
            val win = recvReplayWindow
            val plain = if (pkt != null && win != null) {
                synchronized(win) {
                    NativePhysicsEngine.sessionOpenCounter(
                        s2c,
                        NativePhysicsEngine.DIR_SERVER_TO_CLIENT,
                        win,
                        pkt,
                    )
                }
            } else null
            val env = if (plain != null) runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() else null
            if (env == null) {
                socket?.close()
                return
            }
            handleEnvelopeObject(env)
            return
        }
        // Before E2EE is established, ONLY accept the exact response matching our pending e2ee.upgrade request.
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        val expectedUpgradeId = pendingE2EEUpgradeReqId
        if (obj == null || expectedUpgradeId.isNullOrBlank() || obj.optString("id", "") != expectedUpgradeId) {
            socket?.close()
            return
        }
        handleEnvelopeObject(obj)
    }

    private fun handleEnvelopeObject(env: JSONObject) {
        val id = env.optString("id", "")
        val pendingCb = if (id.isNotEmpty()) pendingRpcs.remove(id) else null
        if (pendingCb != null) {
            pendingCb.invoke(env)
            return
        }
        applySyncEnvelope(env, suppressAutoConnCallback = false)
    }

    internal fun applySyncEnvelope(env: JSONObject, suppressAutoConnCallback: Boolean = false) {
        when (env.optString("type", "")) {
            "sync.snapshot" -> {
                val snapObj = env.optJSONObject("snapshot") ?: return
                val snap = MiloWireCodec.decodeSnapshot(snapObj)
                clearChunkBuffers()
                lastRev.set(snap.rev)
                activeServerId = snap.serverId.ifEmpty { activeServerId }
                syncSavedHostFromSnapshot(snap, activeWsUrl)
                val snapSid = activeServerId
                val snapUrl = activeWsUrl
                val firstConn = !connected.getAndSet(true)
                postMain {
                    val liveSid = activeServerId
                    if (snapSid.isNullOrBlank() || liveSid.isNullOrBlank() || snapSid == liveSid) {
                        listener?.onSnapshotReceived(snap)
                        if (!suppressAutoConnCallback && firstConn) {
                            listener?.onConnectionChanged(true, snapUrl, snapSid, activeRttMs)
                        }
                    }
                }
                if (!suppressAutoConnCallback && firstConn) {
                    drainOutboundQueue()
                    LiveBrowserManager.onTransportReconnected()
                }
            }

            "sync.delta" -> {
                val dObj = env.optJSONObject("delta") ?: return
                dispatchDeltaObj(dObj)
            }

            "sync.delta_batch" -> {
                val arr = env.optJSONArray("deltas")
                var gapTriggered = false
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        if (!dispatchDeltaObj(item)) {
                            gapTriggered = true
                            break
                        }
                    }
                }
                flushChunksNowSync()
                val batchSid = activeServerId
                val batchUrl = activeWsUrl
                val firstConn = !connected.getAndSet(true)
                postMain {
                    val liveSid = activeServerId
                    if (batchSid.isNullOrBlank() || liveSid.isNullOrBlank() || batchSid == liveSid) {
                        if (!suppressAutoConnCallback && firstConn) {
                            listener?.onConnectionChanged(true, batchUrl, batchSid, activeRttMs)
                        }
                        if (!gapTriggered) {
                            listener?.onSyncCatchUpCompleted(batchSid)
                        }
                    }
                }
                if (!suppressAutoConnCallback && firstConn) {
                    drainOutboundQueue()
                    LiveBrowserManager.onTransportReconnected()
                }
            }

            "notify" -> {
                flushChunksNowSync()
                val n = env.optJSONObject("notify") ?: return
                val tsMs = env.optLong("timestampMs", 0L).takeIf { it > 0L } ?: System.currentTimeMillis()
                val event = WireNotifyEvent(
                    kind = n.optString("kind", ""),
                    title = n.optString("title", ""),
                    body = n.optString("body", ""),
                    targetId = n.optString("targetId", ""),
                    targetType = n.optString("targetType", ""),
                    senderId = n.optString("senderId", ""),
                    senderName = n.optString("senderName", ""),
                    senderAvatarStyle = n.optString("senderAvatarStyle", ""),
                    senderAvatarColor = n.optString("senderAvatarColor", ""),
                    conversationName = n.optString("conversationName", ""),
                    topicId = n.optString("topicId", ""),
                    sideChatId = n.optString("sideChatId", ""),
                    bubbleId = n.optString("bubbleId", ""),
                    projectId = n.optString("projectId", ""),
                    isGroup = n.optBoolean("isGroup", false),
                    timestampMs = tsMs,
                )
                postMain {
                    val activeListener = listener
                    if (activeListener != null) {
                        activeListener.onNotifyReceived(event)
                    } else {
                        appCtx?.let { ctx ->
                            MiloStreamService.postAlert(ctx, MiloStreamService.buildAlertSpecFromWire(event))
                        }
                    }
                }
            }

            "browser.frame" -> {
                val bf = env.optJSONObject("browserFrame") ?: return
                LiveBrowserManager.onIncomingFrameEnvelope(bf)
            }

            "turn.phase" -> {
                val tp = env.optJSONObject("turnPhase") ?: return
                val event = WireTurnPhaseEvent(
                    targetType = tp.optString("targetType", ""),
                    phase = tp.optString("phase", ""),
                    sessionId = tp.optString("sessionId", ""),
                    messageId = tp.optString("messageId", ""),
                    botConvId = tp.optString("botConvId", ""),
                    topicId = tp.optString("topicId", ""),
                    sideChatId = tp.optString("sideChatId", ""),
                    bubbleId = tp.optString("bubbleId", ""),
                    timestampMs = env.optLong("timestampMs", 0L).takeIf { it > 0L } ?: System.currentTimeMillis(),
                )
                val serverId = activeServerId
                postMain {
                    if (serverId != activeServerId) return@postMain
                    listener?.onTurnPhaseReceived(event)
                }
            }
        }
    }

    private val deferredResyncPending = AtomicBoolean(false)

    private fun requestSnapshotResync() {
        val now = System.currentTimeMillis()
        val prev = lastResyncRequestMs.get()
        if (now - prev < 1200L) {
            // Throttled: never drop the request (a rev gap would otherwise be skipped permanently);
            // retry once the throttle window has elapsed, scoped strictly to this connection epoch & serverId.
            val scheduledEpoch = hostSwitchGeneration.get()
            val scheduledServerId = activeServerId
            if (deferredResyncPending.compareAndSet(false, true)) {
                val delay = (1200L - (now - prev)).coerceAtLeast(50L)
                val retry = Runnable {
                    if (hostSwitchGeneration.get() != scheduledEpoch || activeServerId != scheduledServerId) {
                        return@Runnable
                    }
                    deferredResyncPending.set(false)
                    if (isConnected && hostSwitchGeneration.get() == scheduledEpoch && activeServerId == scheduledServerId) {
                        requestSnapshotResync()
                    }
                }
                val h = mainHandler
                if (h != null) h.postDelayed(retry, delay) else thread(isDaemon = true) { Thread.sleep(delay); retry.run() }
            }
            return
        }
        if (!lastResyncRequestMs.compareAndSet(prev, now)) return
        fireRPC(
            "hello",
            JSONObject().apply {
                put("lastRev", 0L)
                put("compactSnapshot", true)
            },
        )
    }

    private fun dispatchDeltaObj(dObj: JSONObject): Boolean {
        val delta = MiloWireCodec.decodeDelta(dObj)
        if (delta.rev > 0L) {
            val prevRev = lastRev.get()
            if (prevRev > 0L && delta.rev <= prevRev) {
                return true
            }
            if (prevRev > 0L && delta.rev > prevRev + 1L) {
                // Do not advance lastRev past a missing gap until snapshot resync succeeds.
                requestSnapshotResync()
                return false
            }
            lastRev.updateAndGet { cur -> maxOf(cur, delta.rev) }
        }

        if (delta.kind == "hostStatusUpdate") {
            val sid = activeServerId?.trim().orEmpty()
            if (sid.isNotEmpty()) {
                val existing = getSavedPairedHosts().firstOrNull { it.serverId == sid }
                if (existing != null) {
                    val nextTunnel = delta.tunnelUrl?.trim()?.ifBlank { existing.tunnelUrl } ?: existing.tunnelUrl
                    val nextRelay = delta.relayUrl?.trim()?.let {
                        if (it.isNotBlank()) buildRelayUrlForServerId(it, sid) else existing.relayUrl
                    } ?: existing.relayUrl
                    val updated = existing.copy(tunnelUrl = nextTunnel, relayUrl = nextRelay)
                    if (updated != existing) {
                        savePairedHost(updated)
                        refreshExplicitSeedsFromSavedHosts()
                    }
                }
            }
        }

        // Coalesce high-rate token chunks into 12ms frames
        if (delta.kind == "thinkingChunk" && delta.sessionId != null && delta.messageId != null && delta.textReplace == null && !delta.textAppend.isNullOrEmpty()) {
            synchronized(chunkLock) {
                val key = delta.sessionId to delta.messageId
                sessionThinkingBuf.getOrPut(key) { StringBuilder() }.append(delta.textAppend)
                bufferedRevision = delta.rev
                scheduleChunkFlushLocked()
            }
            return true
        }
        if (delta.kind == "messageChunk" && delta.sessionId != null && delta.messageId != null && delta.textReplace == null && !delta.textAppend.isNullOrEmpty()) {
            synchronized(chunkLock) {
                val key = delta.sessionId to delta.messageId
                sessionChunkBuf.getOrPut(key) { StringBuilder() }.append(delta.textAppend)
                bufferedRevision = delta.rev
                scheduleChunkFlushLocked()
            }
            return true
        }
        if (delta.kind == "botThinkingChunk" && delta.botConvId != null && delta.bubbleId != null && delta.textReplace == null && !delta.textAppend.isNullOrEmpty()) {
            synchronized(chunkLock) {
                val key = "${delta.botConvId}\u0000${delta.topicId.orEmpty()}\u0000${delta.sideChatId.orEmpty()}\u0000${delta.bubbleId}"
                botThinkingBuf.getOrPut(key) { StringBuilder() }.append(delta.textAppend)
                bufferedRevision = delta.rev
                scheduleChunkFlushLocked()
            }
            return true
        }
        if (delta.kind == "botBubbleChunk" && delta.botConvId != null && delta.bubbleId != null && delta.textReplace == null && !delta.textAppend.isNullOrEmpty()) {
            synchronized(chunkLock) {
                val key = "${delta.botConvId}\u0000${delta.topicId.orEmpty()}\u0000${delta.sideChatId.orEmpty()}\u0000${delta.bubbleId}"
                botChunkBuf.getOrPut(key) { StringBuilder() }.append(delta.textAppend)
                bufferedRevision = delta.rev
                scheduleChunkFlushLocked()
            }
            return true
        }

        // Flush any buffered text chunks first so final messages stay in strict causal order
        flushChunksNowSync()
        val serverId = activeServerId
        postMain {
            if (serverId != activeServerId) return@postMain
            listener?.onDeltaReceived(delta)
        }
        return true
    }

    @Volatile private var lastChunkFlushElapsedMs: Long = 0L

    private fun clearChunkBuffers() {
        synchronized(chunkLock) {
            pendingChunkFlush = null
            lastChunkFlushElapsedMs = 0L
            sessionThinkingBuf.clear()
            sessionChunkBuf.clear()
            botThinkingBuf.clear()
            botChunkBuf.clear()
        }
    }

    private fun scheduleChunkFlushLocked() {
        if (pendingChunkFlush != null) return
        val h = mainHandler
        if (h == null) {
            flushChunksNowSync()
            return
        }
        // A timer invalidated by a snapshot or a final event must not drain a later batch.
        val task = object : Runnable {
            override fun run() = flushChunksNowSync(this)
        }
        pendingChunkFlush = task
        val nowMs = System.nanoTime() / 1_000_000L
        if (lastChunkFlushElapsedMs == 0L || nowMs - lastChunkFlushElapsedMs >= 12L) {
            h.post(task)
        } else {
            h.postDelayed(task, 12L)
        }
    }

    private fun flushChunksNowSync(expected: Runnable? = null) {
        val batchRev: Long
        val serverId: String?
        val thinkingBatches: List<Pair<Pair<String, String>, String>>
        val sessBatches: List<Pair<Pair<String, String>, String>>
        val botThinkBatches: List<Pair<String, String>>
        val botBatches: List<Pair<String, String>>
        synchronized(chunkLock) {
            if (expected != null && pendingChunkFlush !== expected) return
            pendingChunkFlush = null
            batchRev = bufferedRevision
            serverId = activeServerId
            lastChunkFlushElapsedMs = System.nanoTime() / 1_000_000L
            thinkingBatches = sessionThinkingBuf.entries.map { it.key to it.value.toString() }
            sessionThinkingBuf.clear()
            sessBatches = sessionChunkBuf.entries.map { it.key to it.value.toString() }
            sessionChunkBuf.clear()
            botThinkBatches = botThinkingBuf.entries.map { it.key to it.value.toString() }
            botThinkingBuf.clear()
            botBatches = botChunkBuf.entries.map { it.key to it.value.toString() }
            botChunkBuf.clear()
        }
        if (thinkingBatches.isEmpty() && sessBatches.isEmpty() && botThinkBatches.isEmpty() && botBatches.isEmpty()) return
        postMain {
            if (serverId != activeServerId) return@postMain
            thinkingBatches.forEach { (k, text) ->
                listener?.onDeltaReceived(
                    WireDeltaPayload(
                        rev = batchRev,
                        kind = "thinkingChunk",
                        session = null,
                        sessions = emptyList(),
                        deletedSessionId = null,
                        sessionId = k.first,
                        messageId = k.second,
                        textAppend = text,
                        project = null,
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
                    ),
                )
            }
            sessBatches.forEach { (k, text) ->
                listener?.onDeltaReceived(
                    WireDeltaPayload(
                        rev = batchRev,
                        kind = "messageChunk",
                        session = null,
                        sessions = emptyList(),
                        deletedSessionId = null,
                        sessionId = k.first,
                        messageId = k.second,
                        textAppend = text,
                        project = null,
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
                    ),
                )
            }
            botThinkBatches.forEach { (rawKey, text) ->
                val parts = rawKey.split("\u0000")
                val convId = parts.getOrElse(0) { "" }
                val topicId = parts.getOrElse(1) { "" }.ifEmpty { null }
                val sideId = parts.getOrElse(2) { "" }.ifEmpty { null }
                val bId = parts.getOrElse(3) { "" }
                listener?.onDeltaReceived(
                    WireDeltaPayload(
                        rev = batchRev,
                        kind = "botThinkingChunk",
                        session = null,
                        sessions = emptyList(),
                        deletedSessionId = null,
                        sessionId = null,
                        messageId = null,
                        textAppend = text,
                        project = null,
                        deletedProjectId = null,
                        bot = null,
                        deletedBotId = null,
                        botConv = null,
                        deletedBotConvId = null,
                        botConvId = convId,
                        topicId = topicId,
                        sideChatId = sideId,
                        bubbleId = bId,
                        processStep = null,
                        scheduledTask = null,
                        deletedTaskId = null,
                        providerSubscriptions = null,
                        connectedHosts = null,
                        hostEndpoints = emptyMap(),
                        quota = null,
                    ),
                )
            }
            botBatches.forEach { (rawKey, text) ->
                val parts = rawKey.split("\u0000")
                val convId = parts.getOrElse(0) { "" }
                val topicId = parts.getOrElse(1) { "" }.ifEmpty { null }
                val sideId = parts.getOrElse(2) { "" }.ifEmpty { null }
                val bId = parts.getOrElse(3) { "" }
                listener?.onDeltaReceived(
                    WireDeltaPayload(
                        rev = batchRev,
                        kind = "botBubbleChunk",
                        session = null,
                        sessions = emptyList(),
                        deletedSessionId = null,
                        sessionId = null,
                        messageId = null,
                        textAppend = text,
                        project = null,
                        deletedProjectId = null,
                        bot = null,
                        deletedBotId = null,
                        botConv = null,
                        deletedBotConvId = null,
                        botConvId = convId,
                        topicId = topicId,
                        sideChatId = sideId,
                        bubbleId = bId,
                        processStep = null,
                        scheduledTask = null,
                        deletedTaskId = null,
                        providerSubscriptions = null,
                        connectedHosts = null,
                        hostEndpoints = emptyMap(),
                        quota = null,
                    ),
                )
            }
        }
    }

    private fun postMain(block: () -> Unit) {
        val h = mainHandler
        if (h != null && Looper.myLooper() != h.looper) {
            h.post(block)
        } else {
            synchronized(inlineMainLock) {
                block()
            }
        }
    }

    private fun registerNetworkCallback(context: Context) {
        if (netCallback != null) return
        val cm = runCatching { context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull() ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!started.get() || handshaking.get()) return
                if (!connected.get()) {
                    discoverAndConnectOnceFast()
                } else if (activeTransportKind != TransportKind.LAN && activeTransportKind != TransportKind.USB) {
                    // User just joined Wi-Fi (or switched network) while connected via slow WAN/Relay:
                    // immediately probe for a 2ms LAN direct route to the exact same active host!
                    maybeUpgradeActiveConnectionToFasterDirect(forceNow = true)
                }
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: android.net.NetworkCapabilities) {
                if (!started.get() || handshaking.get()) return
                if (connected.get() &&
                    activeTransportKind != TransportKind.LAN &&
                    activeTransportKind != TransportKind.USB &&
                    networkCapabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                ) {
                    maybeUpgradeActiveConnectionToFasterDirect(forceNow = true)
                }
            }

            override fun onLost(network: Network) {
                if (!started.get()) return
                thread(name = "milo-net-lost-reprobe", isDaemon = true) {
                    runCatching { Thread.sleep(450L) }
                    if (started.get() && !connected.get() && !handshaking.get()) {
                        discoverAndConnectOnceFast()
                    }
                }
            }
        }
        netCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun maybeUpgradeActiveConnectionToFasterDirect(forceNow: Boolean) {
        if (appCtx == null || !started.get() || !connected.get() || handshaking.get() || manualConnectInFlight.get() > 0) {
            return
        }
        val curKind = activeTransportKind
        if (curKind == TransportKind.LAN || curKind == TransportKind.USB) return
        val curSid = activeServerId?.trim().orEmpty()
        if (curSid.isEmpty()) return
        val now = System.currentTimeMillis()
        val minInterval = if (forceNow) 2_500L else 15_000L
        if (now - lastDirectUpgradeProbeMs.get() < minInterval) return
        if (!directUpgradeInFlight.compareAndSet(false, true)) return
        lastDirectUpgradeProbeMs.set(now)

        thread(name = "milo-direct-upgrade", isDaemon = true) {
            try {
                val rec = getSavedPairedHosts().firstOrNull { it.serverId == curSid } ?: return@thread
                val seeds = buildList {
                    addAll(rec.endpoints)
                    addAll(rec.tailscaleEndpoints)
                }.filter { it.isNotBlank() && !it.contains("/v1/relay/") && !it.contains("127.0.0.1") }.distinct()
                val probed = MiloHostDiscovery.probeFastest(
                    explicitSeeds = seeds,
                    includeUDPScan = !MiloHostDiscovery.isCellularOnlyNoWifi(),
                    probeTimeoutMs = 950,
                    expectedServerId = curSid,
                    returnOnFirstLanHit = true,
                )
                if (!connected.get() || handshaking.get() || manualConnectInFlight.get() > 0 || activeServerId != curSid) {
                    return@thread
                }
                val sameHost = probed.filter { cand ->
                    cand.serverId == curSid &&
                        cand.wsUrl != activeWsUrl &&
                        cand.transport != TransportKind.RELAY &&
                        cand.transport != TransportKind.TUNNEL
                }
                val bestLan = sameHost.firstOrNull { it.transport == TransportKind.LAN || it.transport == TransportKind.USB }
                // Never tear down an active direct/Tailscale browser takeover stream mid-session!
                // Only upgrade during active browsing when escaping RELAY/TUNNEL onto verified <=35ms local LAN/USB.
                val browserBusy = LiveBrowserManager.hasActiveSubscriptions()
                if (browserBusy && curKind != TransportKind.RELAY && curKind != TransportKind.TUNNEL) {
                    return@thread
                }
                val curRtt = activeRttMs ?: 250L
                val bestFastDirect = if (browserBusy) {
                    null
                } else {
                    sameHost.minByOrNull { it.rttMs }?.takeIf { cand ->
                        cand.rttMs + 35L < curRtt && cand.rttMs < (curRtt * 0.6).toLong()
                    }
                }
                val chosen = (if (browserBusy) bestLan?.takeIf { it.rttMs <= 35L } else bestLan)
                    ?: bestFastDirect
                    ?: return@thread
                if (rec.deviceToken.isNotBlank()) saveDeviceToken(rec.deviceToken)
                if (rec.hostPubKey.isNotBlank()) savePinnedPubKey(rec.hostPubKey)
                saveLastWsUrl(chosen.wsUrl)
                openWebSocket(
                    wsUrl = chosen.wsUrl,
                    rttMs = chosen.rttMs,
                    expectedPubKey = rec.hostPubKey,
                    expectedServerId = rec.serverId,
                    authToken = rec.deviceToken,
                )
            } finally {
                directUpgradeInFlight.set(false)
            }
        }
    }

    private fun unregisterNetworkCallback() {
        val ctx = appCtx ?: return
        val cb = netCallback ?: return
        netCallback = null
        val cm = runCatching { ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager }.getOrNull() ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun discoverAndConnectOnceFast() {
        thread(name = "milo-net-reprobe", isDaemon = true) {
            val combined = buildList {
                addAll(explicitSeeds)
                getSavedPairedHosts().forEach { h ->
                    addAll(h.endpoints)
                    addAll(h.tailscaleEndpoints)
                    if (h.tunnelUrl.isNotBlank()) add(h.tunnelUrl)
                    if (h.wsUrl.isNotBlank() && !h.wsUrl.contains("/v1/relay/")) add(h.wsUrl)
                }
            }.distinct()
            if (manualConnectInFlight.get() > 0) return@thread
            val best = MiloHostDiscovery.probeFastest(
                explicitSeeds = combined,
                includeUDPScan = !MiloHostDiscovery.isCellularOnlyNoWifi(),
                probeTimeoutMs = 1000,
                expectedServerId = preferredServerId.orEmpty(),
                returnOnFirstLanHit = true,
            )
            if (manualConnectInFlight.get() > 0) return@thread
            val picked = pickBestPairedEndpoint(best)
            if (picked != null) {
                val (target, matchedRec) = picked
                if (!connected.get() && !handshaking.get() && manualConnectInFlight.get() == 0) {
                    if (matchedRec != null) {
                        if (matchedRec.deviceToken.isNotBlank()) saveDeviceToken(matchedRec.deviceToken)
                        if (matchedRec.hostPubKey.isNotBlank()) savePinnedPubKey(matchedRec.hostPubKey)
                    }
                    saveLastWsUrl(target.wsUrl)
                    openWebSocket(
                        target.wsUrl,
                        rttMs = target.rttMs,
                        expectedPubKey = matchedRec?.hostPubKey.orEmpty(),
                        expectedServerId = matchedRec?.serverId ?: target.serverId,
                        authToken = matchedRec?.deviceToken.orEmpty(),
                    )
                }
            } else if (!connected.get() && !handshaking.get() && manualConnectInFlight.get() == 0) {
                reconnectSavedHost(idOrServerId = preferredServerId, forceRelay = true)
            }
        }
    }

    private fun isLoopbackWsUrl(wsUrl: String): Boolean {
        val host = runCatching { URL(MiloHostDiscovery.toHTTPBase(wsUrl)).host }.getOrNull().orEmpty()
        return MiloHostDiscovery.isLoopbackHost(host)
    }

    internal fun canUseDirectHttpTransport(wsUrl: String): Boolean {
        if (wsUrl.contains("/v1/relay/", ignoreCase = true)) {
            return false
        }
        val host = runCatching { URL(MiloHostDiscovery.toHTTPBase(wsUrl)).host }.getOrNull().orEmpty()
        if (host.isNotEmpty() && MiloTailscaleManager.shouldRouteThroughBuiltIn(host)) {
            return false
        }
        return wsUrl.startsWith("wss://", ignoreCase = true) || isLoopbackWsUrl(wsUrl)
    }

    private fun buildAuthHeaders(wsUrl: String, explicitToken: String? = null): Map<String, String> {
        // Never leak host Bearer tokens in cleartext HTTP WS upgrade headers over Relay or non-loopback ws://.
        // Remote ws:// connections authenticate via pair.auth INSIDE the verified nk-v2 E2EE channel.
        if (wsUrl.contains("/v1/relay/") || !canUseDirectHttpTransport(wsUrl)) return emptyMap()
        val tok = explicitToken?.takeIf { it.isNotBlank() }
            ?: if (isLoopbackWsUrl(wsUrl)) memLocalAuthToken?.takeIf { it.isNotBlank() } ?: currentDeviceToken() else currentDeviceToken()
        return if (!tok.isNullOrBlank()) mapOf("Authorization" to "Bearer $tok") else emptyMap()
    }

    private const val ENC_PREF_PREFIX = "enc:v1:"
    private const val TEST_ENC_MARKER = "enc:v1:test:"
    private const val KEYSTORE_ALIAS = "milo_prefs_aes_v1"

    internal sealed interface SecretReadOutcome {
        data object Missing : SecretReadOutcome
        data class Plain(val value: String) : SecretReadOutcome
        data object DecryptionFailed : SecretReadOutcome
    }

    @Volatile private var testRawSecretStore: MutableMap<String, String>? = null
    @Volatile private var testForceDecryptFail: Boolean = false
    @Volatile private var testForceEncryptFail: Boolean = false
    @Volatile private var pairedHostsDecryptionFailed: Boolean = false
    @Volatile private var ephemeralFallbackIdentityKeyPair: NativeX25519KeyPair? = null

    private fun testStoreKey(prefsName: String, key: String): String =
        if (prefsName == PREFS_NAME) key else "$prefsName::$key"

    internal fun <T> withTestSecretStoreForTests(
        initial: Map<String, String> = emptyMap(),
        forceDecryptFail: Boolean = false,
        forceEncryptFail: Boolean = false,
        block: (MutableMap<String, String>) -> T,
    ): T {
        val prevStore = testRawSecretStore
        val prevDecFail = testForceDecryptFail
        val prevEncFail = testForceEncryptFail
        val store = LinkedHashMap<String, String>(initial)
        decryptedPrefCache.clear()
        cachedIdentityKeyPair = null
        ephemeralFallbackIdentityKeyPair = null
        memClientPrivB64 = null
        memClientPubB64 = null
        synchronized(memPairedHosts) {
            memPairedHosts.clear()
            pairedHostsCacheLoaded = false
            pairedHostsDecryptionFailed = false
        }
        testRawSecretStore = store
        testForceDecryptFail = forceDecryptFail
        testForceEncryptFail = forceEncryptFail
        return try {
            block(store)
        } finally {
            testRawSecretStore = prevStore
            testForceDecryptFail = prevDecFail
            testForceEncryptFail = prevEncFail
            decryptedPrefCache.clear()
            cachedIdentityKeyPair = null
            ephemeralFallbackIdentityKeyPair = null
            memClientPrivB64 = null
            memClientPubB64 = null
            synchronized(memPairedHosts) {
                memPairedHosts.clear()
                pairedHostsCacheLoaded = false
                pairedHostsDecryptionFailed = false
            }
        }
    }

    internal fun setTestCipherFaultsForTests(decryptFail: Boolean, encryptFail: Boolean = false) {
        testForceDecryptFail = decryptFail
        testForceEncryptFail = encryptFail
        decryptedPrefCache.clear()
    }

    private fun getOrCreateKeyStoreAesKey(): SecretKey? {
        if (appCtx == null) return null
        cachedAesKey?.let { return it }
        if (keyStoreUnavailable) return null
        synchronized(keyStoreLock) {
            cachedAesKey?.let { return it }
            if (keyStoreUnavailable) return null
            val resolved = runCatching {
                val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return@runCatching it }
                val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                val spec = KeyGenParameterSpec.Builder(
                    KEYSTORE_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                kg.init(spec)
                kg.generateKey()
            }.getOrNull()
            if (resolved != null) {
                cachedAesKey = resolved
            } else if (java.security.Security.getProvider("AndroidKeyStore") == null) {
                keyStoreUnavailable = true
            }
            return resolved
        }
    }

    /** Fail-closed on Android: returns null instead of plaintext if Keystore encryption fails. */
    private fun encryptSecretPref(plain: String): String? {
        if (testForceEncryptFail) return null
        if (plain.isEmpty()) return ""
        if (testRawSecretStore != null && appCtx == null) {
            return TEST_ENC_MARKER + Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))
        }
        if (appCtx == null) return plain
        val key = getOrCreateKeyStoreAesKey() ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            ENC_PREF_PREFIX + Base64.getEncoder().encodeToString(combined)
        }.getOrNull()
    }

    private fun decryptSecretPref(stored: String?): String? {
        if (stored == null) return null
        if (!stored.startsWith(ENC_PREF_PREFIX)) return stored
        if (testForceDecryptFail) return null
        if (stored.startsWith(TEST_ENC_MARKER) && testRawSecretStore != null && appCtx == null) {
            return runCatching {
                String(Base64.getDecoder().decode(stored.removePrefix(TEST_ENC_MARKER)), Charsets.UTF_8)
            }.getOrNull()
        }
        val key = getOrCreateKeyStoreAesKey() ?: return null
        return runCatching {
            val combined = Base64.getDecoder().decode(stored.removePrefix(ENC_PREF_PREFIX))
            if (combined.size <= 12) return@runCatching null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, combined, 0, 12))
            String(cipher.doFinal(combined, 12, combined.size - 12), Charsets.UTF_8)
        }.getOrNull()
    }

    internal fun readEncryptedRemotePrefOutcome(
        key: String,
        prefsName: String = PREFS_NAME,
        useCache: Boolean = (prefsName == PREFS_NAME),
    ): SecretReadOutcome {
        testRawSecretStore?.let { store ->
            if (useCache) {
                decryptedPrefCache[key]?.let { cached ->
                    return if (cached == MISSING_PREF_SENTINEL) SecretReadOutcome.Missing else SecretReadOutcome.Plain(cached)
                }
            }
            val sk = testStoreKey(prefsName, key)
            if (!store.containsKey(sk)) {
                if (useCache) decryptedPrefCache[key] = MISSING_PREF_SENTINEL
                return SecretReadOutcome.Missing
            }
            val stored = store[sk] ?: run {
                if (useCache) decryptedPrefCache[key] = MISSING_PREF_SENTINEL
                return SecretReadOutcome.Missing
            }
            val plain = decryptSecretPref(stored) ?: return SecretReadOutcome.DecryptionFailed
            if (useCache) decryptedPrefCache[key] = plain
            if (!stored.startsWith(ENC_PREF_PREFIX) && plain.isNotBlank()) {
                encryptSecretPref(plain)?.takeIf { it.startsWith(ENC_PREF_PREFIX) }?.let { enc ->
                    store[sk] = enc
                }
            }
            return SecretReadOutcome.Plain(plain)
        }

        val ctx = appCtx ?: return SecretReadOutcome.Missing
        if (useCache) {
            decryptedPrefCache[key]?.let { cached ->
                return if (cached == MISSING_PREF_SENTINEL) SecretReadOutcome.Missing else SecretReadOutcome.Plain(cached)
            }
        }
        val prefs = ctx.getSharedPreferences(prefsName, Context.MODE_PRIVATE) ?: return SecretReadOutcome.Missing
        if (!prefs.contains(key)) {
            if (useCache) decryptedPrefCache[key] = MISSING_PREF_SENTINEL
            return SecretReadOutcome.Missing
        }
        val stored = prefs.getString(key, null)
        if (stored == null) {
            if (useCache) decryptedPrefCache[key] = MISSING_PREF_SENTINEL
            return SecretReadOutcome.Missing
        }
        val plain = decryptSecretPref(stored) ?: return SecretReadOutcome.DecryptionFailed
        if (useCache) decryptedPrefCache[key] = plain
        if (!stored.startsWith(ENC_PREF_PREFIX) && plain.isNotBlank()) {
            encryptSecretPref(plain)?.takeIf { it.startsWith(ENC_PREF_PREFIX) }?.let { enc ->
                prefs.edit().putString(key, enc).apply()
            }
        }
        return SecretReadOutcome.Plain(plain)
    }

    private fun getEncryptedRemotePref(key: String): String? =
        (readEncryptedRemotePrefOutcome(key) as? SecretReadOutcome.Plain)?.value

    private fun putEncryptedRemotePref(
        key: String,
        value: String?,
        prefsName: String = PREFS_NAME,
        useCache: Boolean = (prefsName == PREFS_NAME),
    ): Boolean {
        testRawSecretStore?.let { store ->
            val sk = testStoreKey(prefsName, key)
            if (value.isNullOrBlank()) {
                if (useCache) decryptedPrefCache[key] = MISSING_PREF_SENTINEL
                store.remove(sk)
                return true
            }
            val enc = encryptSecretPref(value) ?: return false
            if (useCache) decryptedPrefCache[key] = value
            store[sk] = enc
            return true
        }
        val ed = appCtx?.getSharedPreferences(prefsName, Context.MODE_PRIVATE)?.edit() ?: return false
        if (value.isNullOrBlank()) {
            if (useCache) decryptedPrefCache[key] = MISSING_PREF_SENTINEL
            ed.remove(key)
        } else {
            val enc = encryptSecretPref(value) ?: return false
            if (useCache) decryptedPrefCache[key] = value
            ed.putString(key, enc)
        }
        ed.apply()
        return true
    }

    private fun readPlainRemotePref(key: String, prefsName: String = PREFS_NAME): String? {
        testRawSecretStore?.let { store ->
            return store[testStoreKey(prefsName, key)]
        }
        return appCtx?.getSharedPreferences(prefsName, Context.MODE_PRIVATE)?.getString(key, null)
    }

    private fun writePlainRemotePref(key: String, value: String?, prefsName: String = PREFS_NAME) {
        testRawSecretStore?.let { store ->
            val sk = testStoreKey(prefsName, key)
            if (value == null) store.remove(sk) else store[sk] = value
            return
        }
        val ed = appCtx?.getSharedPreferences(prefsName, Context.MODE_PRIVATE)?.edit() ?: return
        if (value == null) ed.remove(key) else ed.putString(key, value)
        ed.apply()
    }

    internal fun readEncryptedSecret(key: String): String? = getEncryptedRemotePref(key)

    internal fun readEncryptedSecretOutcome(key: String): SecretReadOutcome =
        readEncryptedRemotePrefOutcome(key)

    internal fun writeEncryptedSecret(key: String, value: String?): Boolean =
        putEncryptedRemotePref(key, value)

    private fun currentDeviceToken(): String? =
        getEncryptedRemotePref(KEY_DEVICE_TOKEN) ?: memDeviceToken

    private fun saveDeviceToken(token: String) {
        memDeviceToken = token
        putEncryptedRemotePref(KEY_DEVICE_TOKEN, token)
    }

    private fun savePinnedPubKey(pubKey: String?) {
        memPinnedPubKey = pubKey
        putEncryptedRemotePref(KEY_PINNED_PUBKEY, pubKey)
    }

    private fun saveLastWsUrl(wsUrl: String) {
        memLastWsUrl = wsUrl
        appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()?.putString(KEY_LAST_WS_URL, wsUrl)?.apply()
    }

    internal fun effectivePinnedPubKey(wsUrl: String, serverId: String): String {
        if (expectedHostPubKey.isNotBlank()) return expectedHostPubKey
        val savedHosts = getSavedPairedHosts()
        if (serverId.isNotBlank()) {
            val matched = savedHosts.firstOrNull { it.serverId == serverId }
            if (matched != null) {
                return matched.hostPubKey
            }
            if (!allowNewPairPin && savedHosts.isNotEmpty() && !isLoopbackWsUrl(wsUrl)) {
                throw SecurityException("host_pubkey_mismatch: unrecognized_server_id")
            }
        }
        val lastUrl = appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.getString(KEY_LAST_WS_URL, null) ?: memLastWsUrl
        val lastPin = getEncryptedRemotePref(KEY_PINNED_PUBKEY) ?: memPinnedPubKey
        if (!lastPin.isNullOrBlank() && (lastUrl == null || lastUrl == wsUrl || wsUrl.contains(lastUrl.substringBefore('?')))) {
            return lastPin
        }
        return ""
    }

    private fun buildRelayUrlForServerId(rawRelayUrl: String, serverId: String): String {
        val clean = rawRelayUrl.trim()
        if (clean.isBlank() || serverId.isBlank()) return clean
        val norm = MiloHostDiscovery.normalizeWSUrl(clean) ?: clean
        val withoutQuery = norm.substringBefore('?')
        val base = when {
            withoutQuery.contains("/v1/relay/host") -> withoutQuery.replace("/v1/relay/host", "/v1/relay/client")
            withoutQuery.contains("/v1/relay/") -> withoutQuery
            withoutQuery.endsWith("/ws") -> withoutQuery.removeSuffix("/ws") + "/v1/relay/client"
            else -> withoutQuery.trimEnd('/') + "/v1/relay/client"
        }
        return "$base?serverId=$serverId"
    }

    private fun decodeStrArr(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    private fun getOrCreateDeviceId(): String {
        memDeviceId?.takeIf { it.isNotBlank() }?.let { return it }
        val prefs = appCtx?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs?.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) {
            memDeviceId = existing
            return existing
        }
        val created = "mob_" + System.currentTimeMillis()
        memDeviceId = created
        prefs?.edit()?.putString(KEY_DEVICE_ID, created)?.apply()
        return created
    }

    private data class NativeX25519KeyPair(
        val priv32: ByteArray,
        val pub32: ByteArray,
    )

    internal fun getOrCreateClientIdentityPublicKeyB64ForTests(): String? =
        getOrCreateClientIdentityKeyPair()?.let { Base64.getEncoder().encodeToString(it.pub32) }

    private fun getOrCreateClientIdentityKeyPair(): NativeX25519KeyPair? {
        cachedIdentityKeyPair?.let { cached ->
            return NativeX25519KeyPair(cached.priv32.copyOf(), cached.pub32.copyOf())
        }
        when (val privOutcome = readEncryptedRemotePrefOutcome(KEY_CLIENT_PRIV_B64)) {
            is SecretReadOutcome.DecryptionFailed -> {
                // Keystore decryption failed for an existing persisted private key:
                // NEVER overwrite KEY_CLIENT_PRIV_B64 or KEY_CLIENT_PUB_B64 on disk!
                val ephem = ephemeralFallbackIdentityKeyPair ?: generateX25519KeyPairOrNull()?.also {
                    ephemeralFallbackIdentityKeyPair = it
                } ?: return null
                return NativeX25519KeyPair(ephem.priv32.copyOf(), ephem.pub32.copyOf())
            }
            is SecretReadOutcome.Plain -> {
                val priv = runCatching { Base64.getDecoder().decode(privOutcome.value) }.getOrNull()
                if (priv != null && priv.size == 32) {
                    // Always derive pub32 authoritatively from priv32 — never trust an unverified plaintext KEY_CLIENT_PUB_B64!
                    val derivedPub = NativePhysicsEngine.x25519PublicKey(priv) ?: return null
                    val derivedPubB64 = Base64.getEncoder().encodeToString(derivedPub)
                    if (readPlainRemotePref(KEY_CLIENT_PUB_B64) != derivedPubB64) {
                        writePlainRemotePref(KEY_CLIENT_PUB_B64, derivedPubB64)
                    }
                    val kp = NativeX25519KeyPair(priv, derivedPub)
                    memClientPrivB64 = privOutcome.value
                    memClientPubB64 = derivedPubB64
                    cachedIdentityKeyPair = kp
                    return NativeX25519KeyPair(priv.copyOf(), derivedPub.copyOf())
                }
            }
            is SecretReadOutcome.Missing -> {
                val memPriv = memClientPrivB64
                if (!memPriv.isNullOrBlank()) {
                    val priv = runCatching { Base64.getDecoder().decode(memPriv) }.getOrNull()
                    if (priv != null && priv.size == 32) {
                        val derivedPub = NativePhysicsEngine.x25519PublicKey(priv) ?: return null
                        val kp = NativeX25519KeyPair(priv, derivedPub)
                        memClientPubB64 = Base64.getEncoder().encodeToString(derivedPub)
                        cachedIdentityKeyPair = kp
                        return NativeX25519KeyPair(priv.copyOf(), derivedPub.copyOf())
                    }
                }
            }
        }
        val kp = generateX25519KeyPairOrNull() ?: return null
        val encPriv = Base64.getEncoder().encodeToString(kp.priv32)
        val encPub = Base64.getEncoder().encodeToString(kp.pub32)
        memClientPrivB64 = encPriv
        memClientPubB64 = encPub
        cachedIdentityKeyPair = kp
        if (putEncryptedRemotePref(KEY_CLIENT_PRIV_B64, encPriv)) {
            writePlainRemotePref(KEY_CLIENT_PUB_B64, encPub)
        }
        return NativeX25519KeyPair(kp.priv32.copyOf(), kp.pub32.copyOf())
    }

    private fun generateX25519KeyPairOrNull(): NativeX25519KeyPair? {
        val priv = ByteArray(32).also { rng.nextBytes(it) }
        val pub = NativePhysicsEngine.x25519PublicKey(priv) ?: return null
        return NativeX25519KeyPair(priv32 = priv, pub32 = pub)
    }

    private fun deriveDirectionalSessionKeys(
        kp: NativeX25519KeyPair,
        peerPubB64: String,
        serverId: String,
    ) = runCatching {
        val raw32 = Base64.getDecoder().decode(peerPubB64)
        if (raw32.size != 32) return null
        val sharedSecret = NativePhysicsEngine.x25519SharedSecret(kp.priv32, raw32) ?: return null
        NativePhysicsEngine.deriveDirectionalSession(sharedSecret, kp.pub32, raw32, serverId)
    }.getOrNull()

    private fun deriveSharedKey(kp: NativeX25519KeyPair, peerPubB64: String, serverId: String): ByteArray? = runCatching {
        val raw32 = Base64.getDecoder().decode(peerPubB64)
        if (raw32.size != 32) return null
        val sharedSecret = NativePhysicsEngine.x25519SharedSecret(kp.priv32, raw32) ?: return null
        NativePhysicsEngine.hkdfSha256(
            ikm = sharedSecret,
            salt = serverId.toByteArray(Charsets.UTF_8),
            info = "milo-e2ee-v1".toByteArray(Charsets.UTF_8),
        )
    }.getOrNull()

    data class UploadedAttachmentInfo(
        val fileName: String,
        val localPath: String,
        val downloadPath: String,
        val sizeBytes: Long,
        val mimeType: String,
    )

    sealed class UploadAttachmentOutcome {
        data class Success(val info: UploadedAttachmentInfo) : UploadAttachmentOutcome()
        object Cancelled : UploadAttachmentOutcome()
        data class Failure(val reason: String) : UploadAttachmentOutcome()
    }

    private const val MAX_ATTACHMENT_BYTES = 512L * 1024L * 1024L
    private const val MAX_EXTERNAL_DOWNLOAD_BYTES = 50L * 1024L * 1024L
    private const val WS_UPLOAD_CHUNK_BYTES = 512 * 1024
    private const val WS_FETCH_CHUNK_BYTES = 512L * 1024L
    private const val MAX_EXTERNAL_REDIRECT_HOPS = 5

    private fun isPublicHttpsDownloadUrl(urlStr: String): Boolean {
        val u = runCatching { URL(urlStr) }.getOrNull() ?: return false
        if (!u.protocol.equals("https", ignoreCase = true)) return false
        val host = u.host?.trim().orEmpty()
        if (host.isEmpty() || MiloHostDiscovery.isPrivateOrLocalHost(host)) return false
        return runCatching {
            val addrs = java.net.InetAddress.getAllByName(host)
            addrs.isNotEmpty() && addrs.none { addr ->
                addr.isAnyLocalAddress ||
                    addr.isLoopbackAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress ||
                    addr.isMulticastAddress ||
                    MiloHostDiscovery.isPrivateOrLocalHost(addr.hostAddress.orEmpty())
            }
        }.getOrDefault(false)
    }

    private fun openAttachmentInputStream(context: Context, rawUri: String): Pair<InputStream, Long>? {
        return runCatching {
            val u = Uri.parse(rawUri)
            when {
                u.scheme == "file" && u.path != null -> {
                    val f = File(u.path!!)
                    if (!f.exists() || !f.isFile || f.length() > MAX_ATTACHMENT_BYTES) return@runCatching null
                    FileInputStream(f) to f.length()
                }
                u.scheme == null && rawUri.startsWith("/") -> {
                    val f = File(rawUri)
                    if (!f.exists() || !f.isFile || f.length() > MAX_ATTACHMENT_BYTES) return@runCatching null
                    FileInputStream(f) to f.length()
                }
                else -> {
                    val knownLen = runCatching {
                        context.contentResolver.openAssetFileDescriptor(u, "r")?.use { afd ->
                            afd.length.takeIf { it >= 0L } ?: -1L
                        }
                    }.getOrNull() ?: -1L
                    if (knownLen > MAX_ATTACHMENT_BYTES) return@runCatching null
                    val inp = context.contentResolver.openInputStream(u) ?: return@runCatching null
                    inp to knownLen
                }
            }
        }.getOrNull()
    }

    /** Aborts an in-flight chunked upload on the daemon so partial `.part_*` files are cleaned immediately. */
    fun abortAttachmentUploadBlocking(uploadId: String) {
        val cleanId = uploadId.trim()
        if (cleanId.isEmpty() || !isConnected) return
        val activeWs = activeWsUrl
        if (!isRelayMode && !activeWs.isNullOrBlank() && canUseDirectHttpTransport(activeWs)) {
            val httpBase = MiloHostDiscovery.toHTTPBase(activeWs)
            val tok = currentDeviceToken()?.takeIf { it.isNotBlank() }
                ?: if (isLoopbackWsUrl(activeWs)) memLocalAuthToken else null
            var conn: HttpURLConnection? = null
            val ok = runCatching {
                val encId = URLEncoder.encode(cleanId, "UTF-8")
                conn = (URL("$httpBase/v1/attachments?uploadId=$encId").openConnection() as HttpURLConnection).apply {
                    requestMethod = "DELETE"
                    connectTimeout = 5000
                    readTimeout = 8000
                    if (!tok.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $tok")
                }
                conn!!.responseCode in 200..299
            }.getOrDefault(false)
            conn?.disconnect()
            if (ok) return
        }
        runCatching {
            callRPCBlocking(
                "attachment.uploadAbort",
                JSONObject().apply { put("uploadId", cleanId) },
                8000L,
            )
        }
    }

    fun abortAttachmentUploadAsync(uploadId: String) {
        val cleanId = uploadId.trim()
        if (cleanId.isEmpty()) return
        Thread({ abortAttachmentUploadBlocking(cleanId) }, "milo-abort-up").apply { isDaemon = true }.start()
    }

    /**
     * Streams a local attachment to the connected daemon with live byte progress and cancellation support.
     * Uses direct HTTP only when `canUseDirectHttpTransport` permits (loopback / WSS), otherwise E2EE WS chunks.
     */
    fun uploadAttachmentWithProgress(
        context: Context,
        att: ComposerAttachment,
        uploadId: String = "up_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().replace("-", "").take(12)}",
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: ((sentBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): UploadAttachmentOutcome {
        val raw = att.uriString?.trim()?.takeIf { it.isNotBlank() && !it.startsWith("/v1/attachments/") }
            ?: return UploadAttachmentOutcome.Failure(L("找不到本地附件路径", "Local attachment path not found"))
        if (!isConnected) return UploadAttachmentOutcome.Failure(L("未连接到宿主机守护进程", "Not connected to host daemon"))
        if (cancelFlag.get()) return UploadAttachmentOutcome.Cancelled

        val activeWs = activeWsUrl
        if (!isRelayMode && !activeWs.isNullOrBlank() && canUseDirectHttpTransport(activeWs)) {
            val source = openAttachmentInputStream(context, raw)
                ?: return UploadAttachmentOutcome.Failure(L("无法读取附件或文件超过 512 MB 限制", "Cannot read attachment or file exceeds 512 MB limit"))
            val totalHint = source.second.takeIf { it > 0L } ?: (att.sizeBytes ?: 0L)
            val httpBase = MiloHostDiscovery.toHTTPBase(activeWs)
            val tok = currentDeviceToken()?.takeIf { it.isNotBlank() }
                ?: if (isLoopbackWsUrl(activeWs)) memLocalAuthToken else null
            val encName = URLEncoder.encode(att.name, "UTF-8")
            var conn: HttpURLConnection? = null
            var terminalFailure: String? = null
            var cancelled = false
            var uploadedInfo: UploadedAttachmentInfo? = null
            try {
                conn = (URL("$httpBase/v1/attachments?name=$encName&kind=${att.kind.name}").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10000
                    readTimeout = 180000
                    doOutput = true
                    setRequestProperty("Content-Type", att.mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream")
                    if (!tok.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $tok")
                    if (source.second >= 0L) {
                        setFixedLengthStreamingMode(source.second)
                    } else {
                        setChunkedStreamingMode(65536)
                    }
                }
                var totalSent = 0L
                var lastReportMs = 0L
                source.first.use { inp ->
                    conn!!.outputStream.use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelFlag.get()) {
                                cancelled = true
                                break
                            }
                            val n = inp.read(buf)
                            if (n <= 0) break
                            totalSent += n
                            if (totalSent > MAX_ATTACHMENT_BYTES) {
                                terminalFailure = L("附件超过 512 MB 大小上限", "Attachment exceeds 512 MB limit")
                                break
                            }
                            out.write(buf, 0, n)
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 80L || (totalHint > 0L && totalSent == totalHint)) {
                                lastReportMs = now
                                onProgress?.invoke(totalSent, totalHint)
                            }
                        }
                        if (!cancelled && terminalFailure == null) {
                            out.flush()
                        }
                    }
                }
                if (!cancelled && terminalFailure == null) {
                    val code = conn!!.responseCode
                    if (code in 200..299) {
                        val obj = JSONObject(conn!!.inputStream.bufferedReader().readText())
                        if (obj.optBoolean("ok", false)) {
                            val lp = obj.optString("localPath", "")
                            if (lp.isNotBlank()) {
                                val finalSize = obj.optLong("sizeBytes", totalSent)
                                onProgress?.invoke(finalSize, finalSize)
                                uploadedInfo = UploadedAttachmentInfo(
                                    fileName = obj.optString("fileName", att.name),
                                    localPath = lp,
                                    downloadPath = obj.optString("downloadPath", "/v1/attachments/${obj.optString("fileName", att.name)}"),
                                    sizeBytes = finalSize,
                                    mimeType = obj.optString("mimeType", att.mimeType.orEmpty()),
                                )
                            }
                        } else {
                            val err = obj.optString("error", "").trim()
                            if (err.isNotEmpty()) terminalFailure = err
                        }
                    } else if (code == 401 || code == 403) {
                        terminalFailure = L("设备鉴权失效（HTTP $code），请重新配对或连接", "Device authentication expired (HTTP $code). Please re-pair or reconnect.")
                    } else if (code == 413) {
                        terminalFailure = L("附件体积超过宿主机限制（HTTP 413）", "Attachment size exceeds host limit (HTTP 413)")
                    }
                }
            } catch (_: Throwable) {
                if (cancelFlag.get()) cancelled = true
            } finally {
                runCatching { conn?.disconnect() }
                runCatching { source.first.close() }
            }
            if (cancelled || cancelFlag.get()) return UploadAttachmentOutcome.Cancelled
            if (uploadedInfo != null) return UploadAttachmentOutcome.Success(uploadedInfo)
            if (terminalFailure != null) return UploadAttachmentOutcome.Failure(terminalFailure)
            // Transient HTTP failure falls through to E2EE WS chunked upload below.
        }

        val chunkSource = openAttachmentInputStream(context, raw)
            ?: return UploadAttachmentOutcome.Failure(L("无法读取附件或文件超过 512 MB 限制", "Cannot read attachment or file exceeds 512 MB limit"))
        return uploadChunks(chunkSource.first, chunkSource.second, att, cancelFlag, onProgress,
            abort = { abortAttachmentUploadAsync(uploadId) },
        ) { offset, b64, eof ->
            callRPCBlocking(
                "attachment.uploadChunk",
                JSONObject().apply {
                    put("uploadId", uploadId)
                    put("name", att.name)
                    put("kind", att.kind.name)
                    put("offset", offset)
                    put("dataBase64", b64)
                    put("eof", eof)
                },
                45000L,
            )
        }
    }

    internal fun uploadChunks(
        source: InputStream,
        length: Long,
        att: ComposerAttachment,
        cancelFlag: AtomicBoolean,
        onProgress: ((Long, Long) -> Unit)?,
        abort: () -> Unit,
        send: (Long, String, Boolean) -> JSONObject?,
    ): UploadAttachmentOutcome {
        var started = false
        var completed = false
        try {
            source.use { input ->
                val totalHint = if (length >= 0) length else att.sizeBytes ?: 0L
                // One byte of lookahead distinguishes an exact chunk boundary from EOF.
                val buffer = ByteArray(WS_UPLOAD_CHUNK_BYTES)
                var carry = -1
                var offset = 0L
                while (true) {
                    if (cancelFlag.get()) return UploadAttachmentOutcome.Cancelled
                    var count = 0
                    if (carry >= 0) buffer[count++] = carry.toByte()
                    while (count < buffer.size) {
                        if (cancelFlag.get()) return UploadAttachmentOutcome.Cancelled
                        val n = input.read(buffer, count, buffer.size - count)
                        if (n < 0) break
                        if (n == 0) throw java.io.IOException("No read progress")
                        count += n
                    }
                    if (cancelFlag.get()) return UploadAttachmentOutcome.Cancelled
                    carry = if (count == buffer.size) input.read() else -1
                    val eof = carry < 0
                    val next = offset + count
                    if (next > MAX_ATTACHMENT_BYTES || (!eof && next == MAX_ATTACHMENT_BYTES)) {
                        return UploadAttachmentOutcome.Failure(L("附件超过 512 MB 大小上限", "Attachment exceeds 512 MB limit"))
                    }
                    if (length >= 0 && (next > length || eof != (next == length))) {
                        return UploadAttachmentOutcome.Failure(L("附件大小已变化，请重新选择", "Attachment size changed. Select it again."))
                    }
                    if (count == 0) return UploadAttachmentOutcome.Failure(L("附件为空", "Empty attachment"))
                    if (cancelFlag.get()) return UploadAttachmentOutcome.Cancelled
                    val bytes = if (count == buffer.size) buffer else buffer.copyOf(count)
                    started = true
                    val resp = send(offset, Base64.getEncoder().encodeToString(bytes), eof)
                    if (cancelFlag.get()) return UploadAttachmentOutcome.Cancelled
                    if (resp == null) return UploadAttachmentOutcome.Failure(L("上传超时或连接已断开", "Upload timed out or connection lost"))
                    if (!resp.optBoolean("ok", false)) {
                        val err = resp.optString("error", "").trim().ifEmpty { L("宿主机拒绝接收附件", "Host rejected attachment") }
                        return UploadAttachmentOutcome.Failure(err)
                    }
                    val res = resp.optJSONObject("result")
                    if (res == null || !res.optBoolean("ok", true) ||
                        res.optBoolean("done", eof) != eof || res.optLong("sizeBytes", next) != next) {
                        return UploadAttachmentOutcome.Failure(L("宿主机返回格式异常", "Malformed response from host"))
                    }
                    offset = next
                    if (eof) {
                        val lp = res.optString("localPath", "")
                        if (lp.isBlank()) return UploadAttachmentOutcome.Failure(L("宿主机未返回附件路径", "Host did not return attachment path"))
                        val fn = res.optString("fileName", att.name)
                        completed = true
                        onProgress?.invoke(next, next)
                        return UploadAttachmentOutcome.Success(UploadedAttachmentInfo(
                            fileName = fn,
                            localPath = lp,
                            downloadPath = res.optString("downloadPath", "/v1/attachments/$fn"),
                            sizeBytes = next,
                            mimeType = res.optString("mimeType", att.mimeType.orEmpty()),
                        ))
                    }
                    onProgress?.invoke(next, totalHint)
                }
            }
        } catch (_: Exception) {
            if (cancelFlag.get()) return UploadAttachmentOutcome.Cancelled
            return UploadAttachmentOutcome.Failure(L("附件传输中断，请重试", "Attachment transfer interrupted. Please retry."))
        } finally {
            if (started && !completed) abort()
        }
    }

    fun uploadAttachmentBlocking(context: Context, att: ComposerAttachment): UploadedAttachmentInfo? =
        (uploadAttachmentWithProgress(context, att) as? UploadAttachmentOutcome.Success)?.info

    /** Fetches a lightweight daemon-generated thumbnail (JPEG) for fast image/video card previews,
     *  and persists any video duration metadata into a sibling `<dest>.dur` sidecar file. */
    fun fetchAttachmentThumbBlocking(
        downloadPathOrName: String,
        destFile: File,
        maxDim: Int = 512,
    ): Boolean {
        val trimmed = downloadPathOrName.trim()
        if (trimmed.isEmpty()) return false
        val isExternalHttp = (trimmed.startsWith("http://") || trimmed.startsWith("https://")) && !trimmed.contains("/v1/attachments/")
        if (isExternalHttp) return false
        val fileName = trimmed.substringBefore('?').substringAfterLast('/').trim()
        if (fileName.isEmpty() || fileName == "." || fileName == ".." || fileName.startsWith(".part_")) {
            return false
        }
        destFile.parentFile?.mkdirs()
        if (destFile.exists() && destFile.length() > 0L) return true
        val clampedDim = maxDim.coerceIn(64, 1024)
        val partFile = File(destFile.parentFile, ".part_th_${System.nanoTime()}_$fileName.jpg")
        val durFile = File(destFile.parentFile, "${destFile.name}.dur")
        fun persistDuration(durMs: Long) {
            if (durMs > 0L) {
                runCatching { durFile.writeText(durMs.toString()) }
            }
        }
        try {
            val activeWs = activeWsUrl ?: return false
            if (!isRelayMode && canUseDirectHttpTransport(activeWs)) {
                val httpBase = MiloHostDiscovery.toHTTPBase(activeWs)
                val encFile = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
                val tok = currentDeviceToken()?.takeIf { it.isNotBlank() }
                    ?: if (isLoopbackWsUrl(activeWs)) memLocalAuthToken else null
                var conn: HttpURLConnection? = null
                var hdrDurationMs = 0L
                val ok = runCatching {
                    conn = (URL("$httpBase/v1/attachments/$encFile/thumb?maxDim=$clampedDim").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 6000
                        readTimeout = 20000
                        if (!tok.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $tok")
                    }
                    if (conn!!.responseCode in 200..299) {
                        hdrDurationMs = conn!!.getHeaderField("X-Milo-Duration-Ms")?.trim()?.toLongOrNull() ?: 0L
                        streamToPartFile(conn!!.inputStream, partFile, 8L * 1024L * 1024L)
                    } else false
                }.getOrDefault(false)
                conn?.disconnect()
                if (ok && partFile.length() > 0L && movePartToDest(partFile, destFile)) {
                    persistDuration(hdrDurationMs)
                    return true
                }
                partFile.delete()
            }
            if (!isConnected) return false
            val resp = callRPCBlocking(
                "attachment.thumb",
                JSONObject().apply {
                    put("fileName", fileName)
                    put("path", trimmed)
                    put("maxDim", clampedDim)
                },
                20000L,
            ) ?: return false
            if (!resp.optBoolean("ok", false)) return false
            val res = resp.optJSONObject("result") ?: return false
            val b64 = res.optString("dataBase64", "")
            if (b64.isEmpty() || b64.length > 11_500_000) return false
            val bytes = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: return false
            if (bytes.isEmpty() || bytes.size > 8 * 1024 * 1024) return false
            val rpcDurationMs = res.optLong("durationMs", 0L)
            FileOutputStream(partFile).use { out ->
                out.write(bytes)
                out.flush()
            }
            if (movePartToDest(partFile, destFile)) {
                persistDuration(rpcDurationMs)
                return true
            }
            return false
        } catch (_: Throwable) {
            return false
        } finally {
            if (partFile.exists()) runCatching { partFile.delete() }
        }
    }

    /** Downloads a daemon-hosted or HTTP attachment straight to disk without loading it into memory. */
    fun downloadAttachmentToFileBlocking(
        context: Context?,
        downloadPathOrName: String,
        destFile: File,
        cancelFlag: AtomicBoolean? = null,
        maxBytes: Long = MAX_ATTACHMENT_BYTES,
        onProgress: ((receivedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): Boolean {
        val effectiveCap = maxBytes.coerceAtLeast(1L)
        val trimmed = downloadPathOrName.trim()
        if (trimmed.isEmpty()) return false
        val isExternalHttp = (trimmed.startsWith("http://") || trimmed.startsWith("https://")) && !trimmed.contains("/v1/attachments/")
        val fileName = trimmed.substringBefore('?').substringAfterLast('/').trim()
        if (!isExternalHttp && (fileName.isEmpty() || fileName == "." || fileName == ".." || fileName.startsWith(".part_"))) {
            return false
        }

        destFile.parentFile?.mkdirs()
        if (destFile.exists() && destFile.length() > 0L) {
            if (destFile.length() > effectiveCap) return false
            onProgress?.invoke(destFile.length(), destFile.length())
            return true
        }
        val partFile = File(destFile.parentFile, ".part_${System.nanoTime()}_${fileName.ifBlank { "media" }}")
        try {
            if (isExternalHttp) {
                val externalCap = minOf(effectiveCap, MAX_EXTERNAL_DOWNLOAD_BYTES)
                var currentUrl = trimmed
                var hops = 0
                while (hops <= MAX_EXTERNAL_REDIRECT_HOPS) {
                    if (cancelFlag?.get() == true) return false
                    if (!isPublicHttpsDownloadUrl(currentUrl)) return false
                    var conn: HttpURLConnection? = null
                    var redirectTarget: String? = null
                    val ok = runCatching {
                        conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                            instanceFollowRedirects = false
                            connectTimeout = 10000
                            readTimeout = 60000
                        }
                        val code = conn!!.responseCode
                        if (code in 300..399) {
                            val loc = conn!!.getHeaderField("Location")?.trim().orEmpty()
                            if (loc.isNotEmpty()) {
                                redirectTarget = runCatching { URL(URL(currentUrl), loc).toString() }.getOrNull()
                            }
                            false
                        } else if (code in 200..299) {
                            val totalHint = conn!!.contentLengthLong.takeIf { it > 0L } ?: -1L
                            if (totalHint > externalCap) {
                                false
                            } else {
                                streamToPartFile(
                                    conn!!.inputStream,
                                    partFile,
                                    externalCap,
                                    totalHint,
                                    cancelFlag,
                                    onProgress,
                                )
                            }
                        } else false
                    }.getOrDefault(false)
                    conn?.disconnect()
                    if (ok && movePartToDest(partFile, destFile)) return true
                    if (redirectTarget != null) {
                        partFile.delete()
                        currentUrl = redirectTarget!!
                        hops++
                        continue
                    }
                    return false
                }
                return false
            }

            val attachmentCap = minOf(effectiveCap, MAX_ATTACHMENT_BYTES)
            val activeWs = activeWsUrl ?: return false
            if (!isRelayMode && canUseDirectHttpTransport(activeWs)) {
                val httpBase = MiloHostDiscovery.toHTTPBase(activeWs)
                val encFile = URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
                val tok = currentDeviceToken()?.takeIf { it.isNotBlank() }
                    ?: if (isLoopbackWsUrl(activeWs)) memLocalAuthToken else null
                var conn: HttpURLConnection? = null
                val ok = runCatching {
                    conn = (URL("$httpBase/v1/attachments/$encFile").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000
                        readTimeout = 180000
                        if (!tok.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $tok")
                    }
                    if (conn!!.responseCode in 200..299) {
                        val totalHint = conn!!.contentLengthLong.takeIf { it > 0L } ?: -1L
                        if (totalHint > attachmentCap) {
                            false
                        } else {
                            streamToPartFile(
                                conn!!.inputStream,
                                partFile,
                                attachmentCap,
                                totalHint,
                                cancelFlag,
                                onProgress,
                            )
                        }
                    } else false
                }.getOrDefault(false)
                conn?.disconnect()
                if (ok && movePartToDest(partFile, destFile)) return true
                partFile.delete()
                if (cancelFlag?.get() == true) return false
            }

            if (!isConnected) return false
            FileOutputStream(partFile).use { fos ->
                var offset = 0L
                while (true) {
                    if (cancelFlag?.get() == true) return false
                    val resp = callRPCBlocking(
                        "attachment.fetchChunk",
                        JSONObject().apply {
                            put("fileName", fileName)
                            put("path", trimmed)
                            put("offset", offset)
                            put("length", WS_FETCH_CHUNK_BYTES)
                        },
                        45000L,
                    ) ?: return false
                    if (!resp.optBoolean("ok", false)) return false
                    val res = resp.optJSONObject("result") ?: return false
                    val b64 = res.optString("dataBase64", "")
                    if (b64.length > (WS_FETCH_CHUNK_BYTES * 2).coerceAtLeast(4 * 1024 * 1024)) return false
                    val chunk = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: return false
                    if (offset + chunk.size > attachmentCap) return false
                    if (chunk.isNotEmpty()) {
                        fos.write(chunk)
                        offset += chunk.size
                    }
                    val total = res.optLong("totalBytes", 0L)
                    if (total > attachmentCap) return false
                    onProgress?.invoke(offset, maxOf(total, offset))
                    if (res.optBoolean("eof", false) || (chunk.isEmpty() && total <= offset)) {
                        fos.flush()
                        break
                    }
                    if (chunk.isEmpty()) return false
                }
            }
            return movePartToDest(partFile, destFile)
        } catch (_: Throwable) {
            return false
        } finally {
            if (partFile.exists()) runCatching { partFile.delete() }
        }
    }

    private fun streamToPartFile(
        inp: InputStream,
        partFile: File,
        maxBytes: Long = MAX_ATTACHMENT_BYTES,
        totalHint: Long = -1L,
        cancelFlag: AtomicBoolean? = null,
        onProgress: ((receivedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): Boolean {
        var total = 0L
        var lastEmitMs = 0L
        inp.use { src ->
            FileOutputStream(partFile).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (cancelFlag?.get() == true) return false
                    val n = src.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > maxBytes) return false
                    out.write(buf, 0, n)
                    if (onProgress != null) {
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 80L || (totalHint > 0L && total >= totalHint)) {
                            lastEmitMs = now
                            onProgress.invoke(total, if (totalHint > 0L) maxOf(totalHint, total) else total)
                        }
                    }
                }
                out.flush()
            }
        }
        onProgress?.invoke(total, if (totalHint > 0L) maxOf(totalHint, total) else total)
        return total >= 0L
    }

    private fun movePartToDest(partFile: File, destFile: File): Boolean {
        if (!partFile.exists()) return false
        if (destFile.exists() && destFile.length() > 0L) return true
        if (partFile.renameTo(destFile)) return true
        FileInputStream(partFile).use { inp ->
            FileOutputStream(destFile).use { out ->
                inp.copyTo(out, 64 * 1024)
                out.flush()
            }
        }
        return destFile.exists()
    }

    internal const val MAX_IN_MEMORY_ATTACHMENT_BYTES = 24L * 1024L * 1024L

    fun downloadAttachmentBytes(downloadPathOrName: String): ByteArray? {
        val tmp = File.createTempFile("milo_dl_", ".bin")
        return try {
            if (!downloadAttachmentToFileBlocking(null, downloadPathOrName, tmp, maxBytes = MAX_IN_MEMORY_ATTACHMENT_BYTES)) {
                null
            } else if (tmp.length() > MAX_IN_MEMORY_ATTACHMENT_BYTES) {
                null
            } else {
                tmp.readBytes()
            }
        } finally {
            runCatching { tmp.delete() }
        }
    }

    fun evalSandboxBlocking(language: String, code: String): Triple<String, Long, String>? {
        val resp = callRPCBlocking(
            "sandbox.eval",
            JSONObject().apply { put("language", language); put("code", code) },
            15000L,
        ) ?: return null
        if (!resp.optBoolean("ok", false)) return null
        val r = resp.optJSONObject("result") ?: return null
        return Triple(r.optString("output", ""), r.optLong("elapsedMs", 0L), r.optString("error", ""))
    }

    fun configureProviderBlocking(
        provider: String,
        apiKey: String?,
        baseUrl: String?,
        defaultModel: String?,
        customModels: List<String> = emptyList(),
        clearApiKey: Boolean = false,
        enabled: Boolean? = null,
    ): Boolean {
        val params = JSONObject().apply {
            put("provider", provider)
            if (apiKey != null) put("apiKey", apiKey)
            if (clearApiKey) put("clearApiKey", true)
            if (baseUrl != null) put("baseUrl", baseUrl)
            if (defaultModel != null) put("defaultModel", defaultModel)
            put("customModels", JSONArray(customModels))
            if (enabled != null) put("enabled", enabled)
        }
        return callRPCBlocking("provider.configure", params, 12000L)?.optBoolean("ok", false) == true
    }

    fun checkProviderUpdateBlocking(provider: String): JSONObject? =
        callRPCBlocking("provider.checkUpdate", JSONObject().apply { put("provider", provider) }, 10000L)

    fun updateProviderCliBlocking(provider: String): JSONObject? =
        callRPCBlocking("provider.updateCli", JSONObject().apply { put("provider", provider) }, 125000L)

    fun runProviderAuthActionBlocking(provider: String, action: String): JSONObject? =
        callRPCBlocking(
            "provider.authAction",
            JSONObject().apply {
                put("provider", provider)
                put("action", action)
            },
            12000L,
        )

    fun fetchOpenCodeConfigBlocking(): JSONObject? =
        callRPCBlocking("provider.opencodeConfig.get", JSONObject(), 8000L)

    fun saveOpenCodeConfigBlocking(model: String, smallModel: String): JSONObject? =
        callRPCBlocking(
            "provider.opencodeConfig.set",
            JSONObject().apply {
                put("model", model)
                put("smallModel", smallModel)
            },
            12000L,
        )

    fun configureRelayBlocking(relayUrl: String): Boolean =
        callRPCBlocking("relay.configure", JSONObject().apply { put("relayUrl", relayUrl) }, 6000L)?.optBoolean("ok", false) == true

    fun execTerminalBlocking(projectId: String?, sessionId: String?, command: String): Triple<String, Long, String>? {
        val resp = callRPCBlocking(
            "terminal.exec",
            JSONObject().apply {
                if (projectId != null) put("projectId", projectId)
                if (sessionId != null) put("sessionId", sessionId)
                put("command", command)
            },
            30000L,
        ) ?: return null
        if (!resp.optBoolean("ok", false)) return null
        val r = resp.optJSONObject("result") ?: return null
        return Triple(r.optString("output", ""), r.optLong("elapsedMs", 0L), r.optString("error", ""))
    }

    fun listWorkspaceScriptsBlocking(projectId: String): List<WorkspaceScript> {
        val resp = callRPCBlocking("workspace.scripts.list", JSONObject().apply { put("projectId", projectId) }, 6000L) ?: return emptyList()
        val resAny = resp.opt("result")
        val arr = (resAny as? JSONArray) ?: (resAny as? JSONObject)?.optJSONArray("scripts") ?: return emptyList()
        return List(arr.length()) { i -> MiloWireCodec.decodeWorkspaceScript(arr.getJSONObject(i)) }
    }

    fun startWorkspaceScriptBlocking(projectId: String, scriptId: String): Pair<Boolean, String> {
        val resp = callRPCBlocking(
            "workspace.scripts.start",
            JSONObject().apply { put("projectId", projectId); put("scriptId", scriptId) },
            6000L,
        ) ?: return false to L("请求超时", "Request timed out")
        val r = resp.optJSONObject("result")
        return (r?.optBoolean("ok", false) == true) to (r?.optString("error", "") ?: resp.optString("error", ""))
    }

    fun stopWorkspaceScriptBlocking(projectId: String, scriptId: String): Boolean {
        val resp = callRPCBlocking(
            "workspace.scripts.stop",
            JSONObject().apply { put("projectId", projectId); put("scriptId", scriptId) },
            6000L,
        ) ?: return false
        return resp.optJSONObject("result")?.optBoolean("ok", false) == true
    }

    fun fetchGitStatusBlocking(projectId: String): GitStatusSummary? {
        val resp = callRPCBlocking("git.status", JSONObject().apply { put("projectId", projectId) }, 8000L) ?: return null
        val r = resp.optJSONObject("result") ?: return null
        return MiloWireCodec.decodeGitStatus(r)
    }

    fun checkoutGitBranchBlocking(projectId: String, branch: String, create: Boolean): Pair<Boolean, String> {
        val resp = callRPCBlocking(
            "git.checkout",
            JSONObject().apply { put("projectId", projectId); put("branch", branch); put("create", create) },
            10000L,
        ) ?: return false to L("请求超时", "Request timed out")
        val r = resp.optJSONObject("result")
        return (r?.optBoolean("ok", false) == true) to (r?.optString("error", "") ?: resp.optString("error", ""))
    }

    fun commitGitChangesBlocking(projectId: String, message: String, push: Boolean): Pair<Boolean, String> {
        val resp = callRPCBlocking(
            "git.commit",
            JSONObject().apply { put("projectId", projectId); put("message", message); put("push", push) },
            20000L,
        ) ?: return false to L("请求超时", "Request timed out")
        val r = resp.optJSONObject("result")
        val ok = r?.optBoolean("ok", false) == true
        val msg = if (ok) r?.optString("output", L("已提交", "Committed")) ?: L("已提交", "Committed") else (r?.optString("error", "") ?: resp.optString("error", L("提交失败", "Commit failed")))
        return ok to msg
    }

    fun createPullRequestBlocking(projectId: String, title: String, body: String, base: String = ""): Pair<Boolean, String> {
        val resp = callRPCBlocking(
            "git.pr.create",
            JSONObject().apply { put("projectId", projectId); put("title", title); put("body", body); put("base", base) },
            20000L,
        ) ?: return false to L("请求超时", "Request timed out")
        val r = resp.optJSONObject("result")
        val ok = r?.optBoolean("ok", false) == true
        return ok to (if (ok) r?.optString("url", "") ?: "" else (r?.optString("error", "") ?: resp.optString("error", "")))
    }

    fun mergeSubagentBlocking(subagentId: String, sessionId: String = subagentId): Pair<Boolean, String> {
        val resp = callRPCBlocking(
            "session.mergeSubagent",
            JSONObject().apply {
                put("sessionId", sessionId)
                put("subagentId", subagentId)
            },
            15000L,
        ) ?: return false to L("请求超时", "Request timed out")
        val r = resp.optJSONObject("result")
        val ok = r?.optBoolean("ok", false) == true
        val okMsg = r?.optString("summary", "")?.ifBlank { r.optString("output", L("已合并", "Merged")) } ?: L("已合并", "Merged")
        return ok to (if (ok) okMsg else (r?.optString("error", "") ?: resp.optString("error", "")))
    }

    fun generateStudioImageBlocking(prompt: String, style: String, ratio: String, providerName: String = ""): Triple<String, String, String>? {
        val resp = callRPCBlocking(
            "studio.generateImage",
            JSONObject().apply {
                put("prompt", prompt)
                put("style", style)
                put("ratio", ratio)
                put("providerName", providerName)
            },
            45000L,
        ) ?: return null
        val r = resp.optJSONObject("result") ?: return null
        return Triple(r.optString("localPath", ""), r.optString("downloadPath", ""), r.optString("providerUsed", ""))
    }

    fun runQuickLLMBlocking(task: String, input: String, targetLang: String = "", providerName: String = "", modelName: String = ""): Triple<Boolean, String, String> {
        val resp = callRPCBlocking(
            "llm.quick",
            JSONObject().apply {
                put("task", task)
                put("input", input)
                put("targetLang", targetLang)
                put("providerName", providerName)
                put("modelName", modelName)
            },
            45000L,
        ) ?: return Triple(false, "", L("守护进程未连接或请求超时", "Daemon disconnected or request timed out"))
        val r = resp.optJSONObject("result") ?: return Triple(false, "", resp.optString("error", L("请求失败", "Request failed")))
        val ok = r.optBoolean("ok", false)
        return Triple(ok, r.optString("text", ""), r.optString("providerUsed", ""))
    }

    private fun isBlockedOfflineProxyAddress(addr: java.net.InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isMulticastAddress) {
            return true
        }
        val raw = addr.address
        if (raw.size == 4) {
            val a = raw[0].toInt() and 0xFF
            val b = raw[1].toInt() and 0xFF
            if (a == 0 || a == 127 || a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 100 && b in 64..127)) {
                return true
            }
        } else if (raw.size == 16) {
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            // Unique local fc00::/7, 6to4 2002::/16, NAT64 64:ff9b::/96
            if ((b0 and 0xFE) == 0xFC) return true
            if (b0 == 0x20 && b1 == 0x02) return true
            if (b0 == 0x00 && b1 == 0x64 && (raw[2].toInt() and 0xFF) == 0xFF && (raw[3].toInt() and 0xFF) == 0x9B) return true
        }
        return false
    }

    fun executeHTTPProxyBlocking(method: String, urlStr: String, body: String = ""): Triple<Int, String, Long> {
        val cleanUrl = urlStr.trim()
        if (cleanUrl.isEmpty()) {
            return Triple(0, L("请输入有效的 HTTP/HTTPS URL", "Enter a valid HTTP/HTTPS URL"), 0L)
        }
        val parsedUrl = runCatching { URL(cleanUrl) }.getOrNull()
        val parsedScheme = parsedUrl?.protocol?.lowercase()
        if (parsedUrl == null || (parsedScheme != "http" && parsedScheme != "https")) {
            return Triple(0, L("无效的 URL（请以 http:// 或 https:// 开头）", "Invalid URL (must start with http:// or https://)"), 0L)
        }
        if (isConnected) {
            val resp = callRPCBlocking(
                "http.proxy",
                JSONObject().apply { put("method", method); put("url", cleanUrl); put("body", body) },
                20000L,
            )
            val r = resp?.optJSONObject("result")
            if (r != null) {
                return Triple(r.optInt("statusCode", r.optInt("status", 0)), r.optString("body", ""), r.optLong("elapsedMs", 0L))
            }
        }
        val t0 = System.currentTimeMillis()
        val host = parsedUrl.host.orEmpty().trim()
        val resolved = runCatching { java.net.InetAddress.getAllByName(host) }.getOrNull()
        if (host.isEmpty() || resolved.isNullOrEmpty() || resolved.any { isBlockedOfflineProxyAddress(it) }) {
            return Triple(0, L("离线模式禁止访问本机或内网私有地址", "Offline mode blocks localhost and private network addresses"), System.currentTimeMillis() - t0)
        }
        var conn: HttpURLConnection? = null
        return try {
            val opened = parsedUrl.openConnection(java.net.Proxy.NO_PROXY) as? HttpURLConnection
                ?: return Triple(0, L("仅支持 HTTP/HTTPS 协议请求", "Only HTTP/HTTPS requests are supported"), System.currentTimeMillis() - t0)
            conn = opened.apply {
                instanceFollowRedirects = false
                requestMethod = method
                connectTimeout = 8000
                readTimeout = 15000
                setRequestProperty("Accept", "application/json")
                if (body.isNotBlank() && method != "GET" && method != "HEAD") {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }
            if (body.isNotBlank() && method != "GET" && method != "HEAD") {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code < 400) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val txt = if (stream != null) {
                stream.use { ins ->
                    val cap = 64 * 1024
                    val buf = ByteArray(4096)
                    val out = ByteArrayOutputStream(4096)
                    var total = 0
                    while (total < cap) {
                        val n = ins.read(buf, 0, minOf(buf.size, cap - total))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    String(out.toByteArray(), Charsets.UTF_8)
                }
            } else ""
            Triple(code, txt.take(4000), System.currentTimeMillis() - t0)
        } catch (t: Throwable) {
            Triple(0, t.message ?: L("请求异常", "Request failed"), System.currentTimeMillis() - t0)
        } finally {
            conn?.disconnect()
        }
    }
}
