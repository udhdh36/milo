package com.nexusai.app.runtime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * High-speed, zero-lag client manager for in-chat portrait live browser takeover streams.
 *
 * Performance guarantees:
 * - 0ms instant first-frame cache seeded directly from BotTakeoverCard.previewBase64
 *   and shared seamlessly between the inline chat bubble card and full-screen sheet.
 * - Single-slot coalesced off-main-thread JPEG decoding (RGB_565 for 2x decode speed & 50% RAM),
 *   skipping stale frames automatically so lag never builds up on cellular or Relay links.
 * - Ack-driven flow control (`browser.takeover.ack`) + reference-counted subscriptions that
 *   auto-promote inline -> fullscreen quality and cleanly stop daemon screencasting when idle.
 */
object LiveBrowserManager {

    data class LiveBrowserFrame(
        val sessionId: String,
        val seq: Long = 0L,
        val bitmap: Bitmap? = null,
        val width: Int = 390,
        val height: Int = 760,
        val viewportWidth: Int = 390,
        val viewportHeight: Int = 760,
        val viewportMode: String = "MOBILE",
        val controlMode: String = "USER",
        val pageUrl: String = "",
        val pageTitle: String = "",
        val focusedInputKind: String = "",
        val focusedInputLabel: String = "",
        val hasPasswordField: Boolean = false,
        val canGoBack: Boolean = false,
        val canGoForward: Boolean = false,
        val isLoading: Boolean = false,
        val timestampMs: Long = System.currentTimeMillis(),
    )

    interface Listener {
        fun onFrameUpdated(frame: LiveBrowserFrame)
        fun onError(message: String) {}
    }

    private data class Subscription(
        val token: String,
        val sessionId: String,
        val mode: String, // "inline" | "fullscreen"
        val url: String = "",
        val controlMode: String = "",
        val listener: Listener,
    )

    private data class RawIncomingFrame(
        val sessionId: String,
        val seq: Long,
        val dataB64: String = "",
        val jpegBytes: ByteArray? = null,
        val jpegOffset: Int = 0,
        val jpegLength: Int = 0,
        val width: Int,
        val height: Int,
        val viewportWidth: Int,
        val viewportHeight: Int,
        val viewportMode: String,
        val controlMode: String,
        val pageUrl: String,
        val pageTitle: String,
        val focusedInputKind: String,
        val focusedInputLabel: String,
        val hasPasswordField: Boolean,
        val canGoBack: Boolean,
        val canGoForward: Boolean,
        val isLoading: Boolean,
        val timestampMs: Long,
        val shouldAck: Boolean,
    )

    private val mainHandler: Handler? = runCatching {
        Looper.getMainLooper()?.let { Handler(it) }
    }.getOrNull()

    private val decodeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
            r.run()
        }, "milo-browser-decode").apply {
            isDaemon = true
            priority = Thread.MAX_PRIORITY - 1
        }
    }

    private val subSeq = AtomicInteger(0)
    private val latestFrames = ConcurrentHashMap<String, LiveBrowserFrame>()
    private val pendingDecodeBySession = ConcurrentHashMap<String, AtomicReference<RawIncomingFrame?>>()
    private val subscriptions = ConcurrentHashMap<String, Subscription>()
    private val activeServerModeBySession = ConcurrentHashMap<String, String>()
    private val posterSeededHash = ConcurrentHashMap<String, Int>()

    // Per-session 2-slot double-buffered mutable RGB_565 bitmap pool (exclusively accessed on
    // single-threaded decodeExecutor), preventing cross-session visual leakage and RenderThread tearing.
    private val sessionBitmapPools = ConcurrentHashMap<String, Array<Bitmap?>>()
    private val sessionBitmapPoolIdx = ConcurrentHashMap<String, Int>()

    // Zero-backlog client-side scroll/move/ack coalescers so slow WAN TCP sockets never build an uplink queue.
    private class PendingScrollAcc(
        var x: Double,
        var y: Double,
        var dx: Double,
        var dy: Double,
        var queued: Boolean,
    )
    private class PendingMoveAcc(
        var action: String,
        var x: Double,
        var y: Double,
        var queued: Boolean,
    )
    private val scrollAccLock = Any()
    private val pendingScrollBySession = HashMap<String, PendingScrollAcc>()
    private val pendingMoveBySession = HashMap<String, PendingMoveAcc>()
    private val ackAccLock = Any()
    private val pendingAckSeqBySession = HashMap<String, Long>()

    // --- Card Auto-Collapse / Fold State (Idle + New Message + Manual Toggle) ---
    const val IDLE_COLLAPSE_TIMEOUT_MS = 150_000L // 2.5 minutes idle auto-retract
    const val IME_SENTINEL = "\u200B\u200B\u200B\u200B"
    private const val PREFS_BROWSER = "milo_live_browser_prefs"
    private const val KEY_RECENT_SITES = "recent_sites_v1"
    private const val MAX_RECENT_SITES = 8

    data class RecentBrowserSite(
        val host: String,
        val url: String,
    )

    private val manualCollapsedBubbles = ConcurrentHashMap.newKeySet<String>()
    private val manualExpandedAtMs = ConcurrentHashMap<String, Long>()
    private val lastInteractionByBubble = ConcurrentHashMap<String, Long>()
    private val activeFullscreenSessions = ConcurrentHashMap.newKeySet<String>()
    private val recentSitesMem = CopyOnWriteArrayList<RecentBrowserSite>()
    @Volatile
    private var recentSitesLoaded = false

    fun markFullscreenActive(sessionId: String, active: Boolean) {
        val sid = normalizeSessionId(sessionId)
        if (active) activeFullscreenSessions.add(sid) else activeFullscreenSessions.remove(sid)
    }

    fun isFullscreenActive(sessionId: String): Boolean =
        normalizeSessionId(sessionId) in activeFullscreenSessions

    fun hasActiveSubscriptions(): Boolean = subscriptions.isNotEmpty()

    internal fun activeServerModeForTest(sessionId: String): String? =
        activeServerModeBySession[normalizeSessionId(sessionId)]

    internal fun shouldDropOutOfOrderFrame(shouldAck: Boolean, nextSeq: Long, prevSeq: Long): Boolean {
        if (nextSeq <= 0L || prevSeq <= nextSeq) return false
        val diff = prevSeq - nextSeq
        if (shouldAck) {
            // Live stream frames arrive over a single FIFO WebSocket: drop only tiny local reorderings
            // (diff <= 6 with nextSeq > 3), while accepting any daemon/tab restart (e.g. 3 -> 1, 50 -> 1, or 850 -> 9).
            if (nextSeq == 1L || (nextSeq <= 3L && prevSeq >= 5L)) return false
            return diff <= 6L
        }
        return diff < 10_000L
    }

    fun touchBubbleInteraction(bubbleId: String, nowMs: Long = System.currentTimeMillis()) {
        if (bubbleId.isBlank()) return
        lastInteractionByBubble[bubbleId] = nowMs
    }

    fun collapseBubble(bubbleId: String) {
        if (bubbleId.isBlank()) return
        manualExpandedAtMs.remove(bubbleId)
        manualCollapsedBubbles.add(bubbleId)
    }

    fun expandBubble(bubbleId: String, nowMs: Long = System.currentTimeMillis()) {
        if (bubbleId.isBlank()) return
        manualCollapsedBubbles.remove(bubbleId)
        manualExpandedAtMs[bubbleId] = nowMs
        lastInteractionByBubble[bubbleId] = nowMs
    }

    fun clearBubbleFoldState(bubbleId: String) {
        if (bubbleId.isBlank()) return
        manualCollapsedBubbles.remove(bubbleId)
        manualExpandedAtMs.remove(bubbleId)
        lastInteractionByBubble.remove(bubbleId)
    }

    fun clearManualExpandOverrides() {
        manualExpandedAtMs.clear()
    }

    fun resetCollapseStateForTest() {
        manualCollapsedBubbles.clear()
        manualExpandedAtMs.clear()
        lastInteractionByBubble.clear()
        activeFullscreenSessions.clear()
        recentSitesMem.clear()
        recentSitesLoaded = false
    }

    /**
     * Determines whether an in-chat portrait browser takeover card should render as a compact
     * collapsed 1-line capsule (stopping live streaming) vs expanded portrait preview:
     * 1. Resolved cards are always compact.
     * 2. Manual collapse ("收起") always collapses immediately.
     * 3. Manual expand ("展开") keeps the card open until [IDLE_COLLAPSE_TIMEOUT_MS] elapses.
     * 4. Superseded cards (user sent newer messages or Bot pushed a newer browser card) auto-collapse.
     * 5. Idle cards with no user interaction for >= [IDLE_COLLAPSE_TIMEOUT_MS] auto-collapse
     *    (unless the user currently has the full-screen takeover sheet open for that session).
     */
    fun isBubbleCollapsed(
        bubbleId: String,
        isResolved: Boolean,
        bubbleCreatedAtMs: Long,
        isLatestBrowserCard: Boolean,
        hasNewerMessagesAfter: Boolean,
        sessionId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (isResolved) return true
        if (bubbleId in manualCollapsedBubbles) return true
        val sid = normalizeSessionId(sessionId)
        val inFullscreen = sid in activeFullscreenSessions
        val manualExp = manualExpandedAtMs[bubbleId]
        if (manualExp != null) {
            if (inFullscreen) return false
            val anchor = maxOf(manualExp, lastInteractionByBubble[bubbleId] ?: 0L)
            return nowMs - anchor >= IDLE_COLLAPSE_TIMEOUT_MS
        }
        if (!isLatestBrowserCard || hasNewerMessagesAfter) return true
        if (inFullscreen) return false
        val anchor = maxOf(lastInteractionByBubble[bubbleId] ?: 0L, bubbleCreatedAtMs)
        return anchor > 0L && (nowMs - anchor >= IDLE_COLLAPSE_TIMEOUT_MS)
    }

    fun remainingIdleMs(
        bubbleId: String,
        bubbleCreatedAtMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val anchor = maxOf(
            manualExpandedAtMs[bubbleId] ?: 0L,
            lastInteractionByBubble[bubbleId] ?: 0L,
            bubbleCreatedAtMs,
        )
        if (anchor <= 0L) return IDLE_COLLAPSE_TIMEOUT_MS
        return (IDLE_COLLAPSE_TIMEOUT_MS - (nowMs - anchor)).coerceAtLeast(0L)
    }

    /**
     * Computes minimal (backspaces, insertText) delta between previous synced text and current
     * committed IME text so live typing & Chinese pinyin commit stream straight to the webpage.
     */
    fun computeImeDelta(previous: String, current: String): Pair<Int, String> {
        if (previous == current) return 0 to ""
        var prefix = 0
        val minLen = minOf(previous.length, current.length)
        while (prefix < minLen && previous[prefix] == current[prefix]) {
            prefix++
        }
        // Avoid splitting a UTF-16 surrogate pair at the common prefix boundary.
        if (prefix > 0 && prefix < previous.length && Character.isHighSurrogate(previous[prefix - 1])) {
            prefix--
        }
        val deletedSlice = previous.substring(prefix)
        val backspaces = deletedSlice.codePointCount(0, deletedSlice.length)
        val added = current.substring(prefix).replace("\u200B", "")
        return backspaces to added
    }

    /**
     * Strips query parameters & fragments before storing into MRU quick-login history so OAuth
     * tokens, session codes, or magic links are NEVER persisted on disk.
     */
    fun sanitizeUrlForHistory(rawUrl: String): RecentBrowserSite? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.equals("about:blank", ignoreCase = true)) return null
        val normalized = if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            return null
        }
        val withoutFrag = normalized.substringBefore('#')
        val withoutQuery = withoutFrag.substringBefore('?')
        val host = displayHost(withoutQuery)
        if (host.isBlank() || host == "实时网页" || host.startsWith("127.0.0.1") || host.startsWith("localhost")) {
            return null
        }
        val cleanUrl = withoutQuery.trimEnd('/')
        return RecentBrowserSite(host = host, url = cleanUrl)
    }

    fun recordRecentSite(context: Context?, rawUrl: String) {
        val site = sanitizeUrlForHistory(rawUrl) ?: return
        ensureRecentSitesLoaded(context)
        val updated = buildList {
            add(site)
            for (existing in recentSitesMem) {
                if (!existing.host.equals(site.host, ignoreCase = true)) {
                    add(existing)
                }
                if (size >= MAX_RECENT_SITES) break
            }
        }
        recentSitesMem.clear()
        recentSitesMem.addAll(updated)
        if (context != null) {
            val arr = JSONArray()
            for (s in updated) {
                arr.put(JSONObject().apply {
                    put("host", s.host)
                    put("url", s.url)
                })
            }
            runCatching {
                context.getSharedPreferences(PREFS_BROWSER, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_RECENT_SITES, arr.toString())
                    .apply()
            }
        }
    }

    fun getRecentSites(context: Context?): List<RecentBrowserSite> {
        ensureRecentSitesLoaded(context)
        if (recentSitesMem.isNotEmpty()) return recentSitesMem.toList()
        return listOf(
            RecentBrowserSite("github.com", "https://github.com/login"),
            RecentBrowserSite("accounts.google.com", "https://accounts.google.com"),
            RecentBrowserSite("x.com", "https://x.com/i/flow/login"),
            RecentBrowserSite("notion.so", "https://www.notion.so/login"),
        )
    }

    private fun ensureRecentSitesLoaded(context: Context?) {
        if (recentSitesLoaded || context == null) return
        recentSitesLoaded = true
        runCatching {
            val raw = context.getSharedPreferences(PREFS_BROWSER, Context.MODE_PRIVATE)
                .getString(KEY_RECENT_SITES, null)
                .orEmpty()
            if (raw.isBlank()) return
            val arr = JSONArray(raw)
            val list = ArrayList<RecentBrowserSite>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val h = o.optString("host", "").trim()
                val u = o.optString("url", "").trim()
                if (h.isNotEmpty() && u.isNotEmpty()) {
                    list.add(RecentBrowserSite(h, u))
                }
            }
            if (list.isNotEmpty()) {
                recentSitesMem.clear()
                recentSitesMem.addAll(list.take(MAX_RECENT_SITES))
            }
        }
    }

    private fun postMain(block: () -> Unit) {
        val h = mainHandler
        if (h != null) h.post(block) else block()
    }

    fun normalizeSessionId(sessionId: String): String =
        sessionId.trim().ifEmpty { "default" }

    fun latestFrame(sessionId: String): LiveBrowserFrame? =
        latestFrames[normalizeSessionId(sessionId)]

    fun clearSessionCache(sessionId: String) {
        val sid = normalizeSessionId(sessionId)
        latestFrames.remove(sid)
        posterSeededHash.remove(sid)
        pendingDecodeBySession.remove(sid)
        sessionBitmapPools.remove(sid)
        sessionBitmapPoolIdx.remove(sid)
        synchronized(scrollAccLock) {
            pendingScrollBySession.remove(sid)
            pendingMoveBySession.remove(sid)
        }
        synchronized(ackAccLock) {
            pendingAckSeqBySession.remove(sid)
        }
    }

    fun clearAllSessions() {
        latestFrames.clear()
        posterSeededHash.clear()
        pendingDecodeBySession.clear()
        sessionBitmapPools.clear()
        sessionBitmapPoolIdx.clear()
        activeServerModeBySession.clear()
        synchronized(scrollAccLock) {
            pendingScrollBySession.clear()
            pendingMoveBySession.clear()
        }
        synchronized(ackAccLock) {
            pendingAckSeqBySession.clear()
        }
    }

    /**
     * Decodes a compact poster JPEG carried inside BotTakeoverCard on a background thread so
     * both the inline bubble preview and full-screen sheet paint frame 1 at 0ms with zero spinner.
     */
    fun seedPosterIfNeeded(
        sessionId: String,
        previewBase64: String,
        pageUrl: String,
        pageTitle: String,
        viewportMode: String,
        viewportWidth: Int,
        viewportHeight: Int,
    ) {
        if (previewBase64.isBlank()) return
        val sid = normalizeSessionId(sessionId)
        val existing = latestFrames[sid]
        if (existing != null && existing.seq > 0L && existing.bitmap != null) {
            return // Already receiving live frames newer than the static poster.
        }
        val hash = previewBase64.hashCode()
        if (posterSeededHash[sid] == hash && existing?.bitmap != null) {
            return
        }
        posterSeededHash[sid] = hash
        decodeExecutor.execute {
            val cur = latestFrames[sid]
            if (cur != null && cur.seq > 0L && cur.bitmap != null) return@execute
            val bmp = decodeBase64Bitmap(sid, previewBase64)
            val frame = LiveBrowserFrame(
                sessionId = sid,
                seq = 0L,
                bitmap = bmp,
                width = bmp?.width ?: viewportWidth.coerceAtLeast(320),
                height = bmp?.height ?: viewportHeight.coerceAtLeast(460),
                viewportWidth = viewportWidth.coerceIn(280, 1920),
                viewportHeight = viewportHeight.coerceIn(320, 2400),
                viewportMode = viewportMode.ifBlank { "MOBILE" },
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                timestampMs = System.currentTimeMillis(),
            )
            latestFrames[sid] = frame
            notifyListeners(sid, frame)
        }
    }

    /**
     * Called directly from MiloRemoteClient WS reader thread on every `browser.frame` push event.
     * Coalesces back-to-back frames per session into a single pending slot so decoding never lags.
     */
    fun onIncomingFrameEnvelope(obj: JSONObject) {
        val sid = normalizeSessionId(obj.optString("sessionId", ""))
        val dataB64 = obj.optString("data", "")
        val seq = obj.optLong("seq", 0L)
        if (dataB64.isEmpty()) {
            // Lightweight metadata-only envelope (Seq=0): update URL/loading/focus flags immediately
            // without BitmapFactory decoding or ACK round-trips.
            val prev = latestFrames[sid]
            val updated = (prev ?: LiveBrowserFrame(sessionId = sid)).copy(
                viewportWidth = obj.optInt("viewportWidth", prev?.viewportWidth ?: 390).coerceIn(280, 1920),
                viewportHeight = obj.optInt("viewportHeight", prev?.viewportHeight ?: 760).coerceIn(320, 2400),
                viewportMode = obj.optString("viewportMode", prev?.viewportMode ?: "MOBILE").ifBlank { "MOBILE" },
                controlMode = obj.optString("controlMode", "").ifBlank { prev?.controlMode ?: "USER" },
                pageUrl = obj.optString("pageUrl", "").ifEmpty { prev?.pageUrl.orEmpty() },
                pageTitle = obj.optString("pageTitle", "").ifEmpty { prev?.pageTitle.orEmpty() },
                focusedInputKind = obj.optString("focusedInputKind", ""),
                focusedInputLabel = obj.optString("focusedInputLabel", ""),
                hasPasswordField = obj.optBoolean("hasPasswordField", false),
                canGoBack = obj.optBoolean("canGoBack", false),
                canGoForward = obj.optBoolean("canGoForward", false),
                isLoading = obj.optBoolean("isLoading", false),
                timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
            )
            latestFrames[sid] = updated
            notifyListeners(sid, updated)
            return
        }
        val raw = RawIncomingFrame(
            sessionId = sid,
            seq = seq,
            dataB64 = dataB64,
            width = obj.optInt("width", 390),
            height = obj.optInt("height", 760),
            viewportWidth = obj.optInt("viewportWidth", 390),
            viewportHeight = obj.optInt("viewportHeight", 760),
            viewportMode = obj.optString("viewportMode", "MOBILE").ifBlank { "MOBILE" },
            controlMode = obj.optString("controlMode", "").ifBlank { latestFrames[sid]?.controlMode ?: "USER" },
            pageUrl = obj.optString("pageUrl", ""),
            pageTitle = obj.optString("pageTitle", ""),
            focusedInputKind = obj.optString("focusedInputKind", ""),
            focusedInputLabel = obj.optString("focusedInputLabel", ""),
            hasPasswordField = obj.optBoolean("hasPasswordField", false),
            canGoBack = obj.optBoolean("canGoBack", false),
            canGoForward = obj.optBoolean("canGoForward", false),
            isLoading = obj.optBoolean("isLoading", false),
            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
            shouldAck = true,
        )
        enqueueCoalescedDecode(raw)
    }

    /**
     * Zero-copy binary E2EE live browser frame entry point (OpBinary = 0x2):
     * skips both server & client Base64 layers and feeds raw JPEG bytes directly to BitmapFactory.
     */
    fun onIncomingBinaryFrame(
        metaObj: JSONObject,
        rawBuf: ByteArray,
        jpegOffset: Int,
        jpegLength: Int,
    ) {
        if (jpegLength <= 0 || jpegOffset < 0 || jpegOffset + jpegLength > rawBuf.size) return
        val sid = normalizeSessionId(metaObj.optString("sessionId", ""))
        val raw = RawIncomingFrame(
            sessionId = sid,
            seq = metaObj.optLong("seq", 0L),
            jpegBytes = rawBuf,
            jpegOffset = jpegOffset,
            jpegLength = jpegLength,
            width = metaObj.optInt("width", 390),
            height = metaObj.optInt("height", 760),
            viewportWidth = metaObj.optInt("viewportWidth", 390),
            viewportHeight = metaObj.optInt("viewportHeight", 760),
            viewportMode = metaObj.optString("viewportMode", "MOBILE").ifBlank { "MOBILE" },
            controlMode = metaObj.optString("controlMode", "").ifBlank { latestFrames[sid]?.controlMode ?: "USER" },
            pageUrl = metaObj.optString("pageUrl", ""),
            pageTitle = metaObj.optString("pageTitle", ""),
            focusedInputKind = metaObj.optString("focusedInputKind", ""),
            focusedInputLabel = metaObj.optString("focusedInputLabel", ""),
            hasPasswordField = metaObj.optBoolean("hasPasswordField", false),
            canGoBack = metaObj.optBoolean("canGoBack", false),
            canGoForward = metaObj.optBoolean("canGoForward", false),
            isLoading = metaObj.optBoolean("isLoading", false),
            timestampMs = metaObj.optLong("timestampMs", System.currentTimeMillis()),
            shouldAck = true,
        )
        enqueueCoalescedDecode(raw)
    }

    private fun enqueueCoalescedDecode(raw: RawIncomingFrame) {
        // Pipeline ACK immediately on the WebSocket reader thread (0.0ms wait, never delayed behind an
        // in-progress BitmapFactory decode on decodeExecutor!).
        if (raw.shouldAck && raw.seq > 0L) {
            sendAck(raw.sessionId, raw.seq)
        }
        val slot = pendingDecodeBySession.computeIfAbsent(raw.sessionId) { AtomicReference(null) }
        var wasEmpty = false
        while (true) {
            val prev = slot.get()
            val merged = if (prev != null && (raw.pageUrl.isEmpty() || raw.pageTitle.isEmpty())) {
                raw.copy(
                    pageUrl = raw.pageUrl.ifEmpty { prev.pageUrl },
                    pageTitle = raw.pageTitle.ifEmpty { prev.pageTitle },
                )
            } else {
                raw
            }
            if (slot.compareAndSet(prev, merged)) {
                wasEmpty = (prev == null)
                break
            }
        }
        if (!wasEmpty) {
            return
        }
        decodeExecutor.execute {
            while (true) {
                val next = slot.getAndSet(null) ?: break
                val bmp = if (next.jpegBytes != null && next.jpegLength > 0) {
                    decodeJpegBytesBitmap(next.sessionId, next.jpegBytes, next.jpegOffset, next.jpegLength)
                } else {
                    decodeBase64Bitmap(next.sessionId, next.dataB64)
                }
                val prevFrame = latestFrames[next.sessionId]
                // Guard against late/out-of-order RPC state snapshots (shouldAck=false) overwriting a newer live binary frame,
                // while NEVER dropping authoritative live stream frames (shouldAck=true) when a host tab/daemon restarts at seq=1.
                if (prevFrame != null && shouldDropOutOfOrderFrame(next.shouldAck, next.seq, prevFrame.seq)) {
                    continue
                }
                val frame = LiveBrowserFrame(
                    sessionId = next.sessionId,
                    seq = next.seq,
                    bitmap = bmp ?: prevFrame?.bitmap,
                    width = bmp?.width ?: next.width.coerceAtLeast(320),
                    height = bmp?.height ?: next.height.coerceAtLeast(460),
                    viewportWidth = next.viewportWidth.coerceIn(280, 1920),
                    viewportHeight = next.viewportHeight.coerceIn(320, 2400),
                    viewportMode = next.viewportMode,
                    controlMode = next.controlMode.ifBlank { prevFrame?.controlMode ?: "USER" },
                    pageUrl = next.pageUrl.ifEmpty { prevFrame?.pageUrl.orEmpty() },
                    pageTitle = next.pageTitle.ifEmpty { prevFrame?.pageTitle.orEmpty() },
                    focusedInputKind = next.focusedInputKind,
                    focusedInputLabel = next.focusedInputLabel,
                    hasPasswordField = next.hasPasswordField,
                    canGoBack = next.canGoBack,
                    canGoForward = next.canGoForward,
                    isLoading = next.isLoading,
                    timestampMs = next.timestampMs,
                )
                latestFrames[next.sessionId] = frame
                notifyListeners(next.sessionId, frame)
            }
        }
    }

    private fun decodeJpegBytesBitmap(sessionId: String, bytes: ByteArray, offset: Int, length: Int): Bitmap? = runCatching {
        if (length <= 0 || offset < 0 || offset + length > bytes.size) return null
        val pool = sessionBitmapPools.computeIfAbsent(sessionId) { arrayOfNulls(3) }
        val activeDisplayed = latestFrames[sessionId]?.bitmap
        var slot = sessionBitmapPoolIdx.getOrDefault(sessionId, 0) % pool.size
        if (pool[slot] != null && pool[slot] === activeDisplayed) {
            slot = (slot + 1) % pool.size
        }
        val reuseCandidate = pool[slot]?.takeIf { !it.isRecycled && it.isMutable && it !== activeDisplayed }
        var decoded: Bitmap? = null
        if (reuseCandidate != null) {
            decoded = runCatching {
                val reuseOpts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                    inMutable = true
                    inSampleSize = 1
                    inBitmap = reuseCandidate
                }
                BitmapFactory.decodeByteArray(bytes, offset, length, reuseOpts)
            }.getOrNull()
        }
        if (decoded == null) {
            val freshOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
                inMutable = true
            }
            decoded = BitmapFactory.decodeByteArray(bytes, offset, length, freshOpts)
        }
        if (decoded != null) {
            pool[slot] = decoded
            sessionBitmapPoolIdx[sessionId] = (slot + 1) % pool.size
        }
        decoded
    }.getOrNull()

    private fun decodeBase64Bitmap(sessionId: String, b64: String): Bitmap? = runCatching {
        if (b64.isEmpty()) return null
        val bytes = Base64.getDecoder().decode(b64)
        if (bytes.isEmpty()) return null
        decodeJpegBytesBitmap(sessionId, bytes, 0, bytes.size)
    }.getOrNull()

    private fun notifyListeners(sessionId: String, frame: LiveBrowserFrame) {
        val targets = subscriptions.values.filter { it.sessionId == sessionId }
        if (targets.isEmpty()) return
        postMain {
            for (sub in targets) {
                sub.listener.onFrameUpdated(frame)
            }
        }
    }

    private fun sendAck(sessionId: String, seq: Long) {
        if (seq <= 0L) return
        var shouldSchedule = false
        synchronized(ackAccLock) {
            val prev = pendingAckSeqBySession[sessionId]
            if (prev == null) {
                pendingAckSeqBySession[sessionId] = seq
                shouldSchedule = true
            } else if (seq > prev) {
                pendingAckSeqBySession[sessionId] = seq
            }
        }
        if (shouldSchedule) {
            MiloRemoteClient.submitCoalescedTransientRPC("browser.takeover.ack") {
                val highest: Long
                synchronized(ackAccLock) {
                    highest = pendingAckSeqBySession.remove(sessionId) ?: return@submitCoalescedTransientRPC null
                }
                JSONObject().apply {
                    put("sessionId", sessionId)
                    put("seq", highest)
                }
            }
        }
    }

    /**
     * Subscribes to a live portrait browser stream and returns a cancellation token.
     * Immediately emits the cached frame (0ms!) if available while negotiating live streaming with the remote host.
     */
    fun attach(
        sessionId: String,
        mode: String = "inline",
        url: String = "",
        viewportMode: String = "MOBILE",
        width: Int = 390,
        height: Int = 760,
        controlMode: String = "",
        listener: Listener,
    ): String {
        val sid = normalizeSessionId(sessionId)
        val normMode = if (mode.equals("fullscreen", ignoreCase = true)) "fullscreen" else "inline"
        val token = "lb_${subSeq.incrementAndGet()}"
        subscriptions[token] = Subscription(
            token = token,
            sessionId = sid,
            mode = normMode,
            url = url,
            controlMode = controlMode,
            listener = listener,
        )

        // Emit cached frame right away for 0ms open latency.
        latestFrames[sid]?.let { cached ->
            postMain { listener.onFrameUpdated(cached) }
        }

        val attachStartedMs = System.currentTimeMillis()
        syncServerSubscription(
            sessionId = sid,
            url = url,
            viewportMode = viewportMode,
            width = width,
            height = height,
            controlMode = controlMode,
            forceAttach = (normMode == "fullscreen"),
        )
        if (normMode == "fullscreen") {
            for (delayMs in longArrayOf(1400L, 3200L)) {
                mainHandler?.postDelayed({
                    if (!subscriptions.containsKey(token)) return@postDelayed
                    val latest = latestFrames[sid]
                    if (latest != null && latest.timestampMs >= attachStartedMs && latest.bitmap != null) {
                        return@postDelayed
                    }
                    syncServerSubscription(
                        sessionId = sid,
                        url = latest?.pageUrl?.takeIf { !isBlankPageUrl(it) } ?: url,
                        viewportMode = latest?.viewportMode?.ifBlank { viewportMode } ?: viewportMode,
                        width = width,
                        height = height,
                        controlMode = controlMode,
                        forceAttach = true,
                    )
                }, delayMs)
            }
        }
        return token
    }

    fun detach(token: String?) {
        if (token.isNullOrBlank()) return
        val removed = subscriptions.remove(token) ?: return
        syncServerSubscription(removed.sessionId)
    }

    /**
     * Re-subscribes any active live browser views automatically after a Wi-Fi/5G/Tailscale/Relay reconnect.
     */
    fun onTransportReconnected() {
        // Reset cached sequence watermarks across transport/daemon reconnects while keeping the last
        // rendered bitmap on screen at 0ms until the first fresh live frame arrives.
        for ((k, v) in latestFrames.entries) {
            if (v.seq > 0L) {
                latestFrames[k] = v.copy(seq = 0L)
            }
        }
        val sessions = subscriptions.values.map { it.sessionId }.distinct()
        if (sessions.isEmpty()) return
        activeServerModeBySession.clear()
        for (sid in sessions) {
            val activeSubs = subscriptions.values.filter { it.sessionId == sid }
            val fsSub = activeSubs.firstOrNull { it.mode == "fullscreen" } ?: activeSubs.firstOrNull()
            val prev = latestFrames[sid]
            val targetUrl = prev?.pageUrl?.takeIf { !isBlankPageUrl(it) } ?: fsSub?.url.orEmpty()
            val ctrl = fsSub?.controlMode?.takeIf { it.isNotBlank() } ?: prev?.controlMode.orEmpty()
            syncServerSubscription(
                sessionId = sid,
                url = targetUrl,
                viewportMode = prev?.viewportMode ?: "MOBILE",
                width = prev?.viewportWidth ?: 390,
                height = prev?.viewportHeight ?: 760,
                controlMode = ctrl,
            )
        }
    }

    private fun syncServerSubscription(
        sessionId: String,
        url: String = "",
        viewportMode: String = "MOBILE",
        width: Int = 390,
        height: Int = 760,
        controlMode: String = "",
        forceAttach: Boolean = false,
    ) {
        val activeForSession = subscriptions.values.filter { it.sessionId == sessionId }
        if (activeForSession.isEmpty()) {
            activeServerModeBySession.remove(sessionId)
            MiloRemoteClient.sendTransientRPC(
                "browser.takeover.detach",
                JSONObject().apply { put("sessionId", sessionId) },
            )
            return
        }
        val desiredMode = if (activeForSession.any { it.mode == "fullscreen" }) "fullscreen" else "inline"
        val prevMode = activeServerModeBySession.put(sessionId, desiredMode)
        if (!forceAttach && prevMode == desiredMode && url.isBlank() && latestFrames[sessionId]?.seq?.let { it > 0L } == true) {
            return
        }
        val resolvedCtrl = controlMode.ifBlank {
            activeForSession.firstOrNull { it.mode == "fullscreen" && it.controlMode.isNotBlank() }?.controlMode.orEmpty()
        }
        val params = JSONObject().apply {
            put("sessionId", sessionId)
            put("mode", desiredMode)
            put("viewportMode", viewportMode.ifBlank { "MOBILE" })
            put("transportHint", MiloRemoteClient.currentTransportHint())
            put("binaryFrames", true)
            if (width > 0) put("width", width)
            if (height > 0) put("height", height)
            if (url.isNotBlank()) put("url", url)
            if (resolvedCtrl.isNotBlank()) put("controlMode", resolvedCtrl)
        }
        MiloRemoteClient.callRPCOrderedAsync("browser.takeover.attach", params, timeoutMs = 18_000L) { env ->
            if (env == null || !env.optBoolean("ok", false)) {
                // Roll back optimistic mode cache so reconnect or retry will re-send attach cleanly!
                activeServerModeBySession.remove(sessionId, desiredMode)
                if (env != null) {
                    val err = env.optString("error", "无法连接宿主机实时浏览器")
                    subscriptions.values.filter { it.sessionId == sessionId }.forEach { it.listener.onError(err) }
                }
                return@callRPCOrderedAsync
            }
            val res = env.optJSONObject("result") ?: return@callRPCOrderedAsync
            applyStatePayload(sessionId, res)
        }
    }

    private fun applyStatePayload(sessionId: String, res: JSONObject) {
        val sid = normalizeSessionId(res.optString("sessionId", sessionId))
        val frameB64 = res.optString("frameBase64", "")
        if (frameB64.isNotEmpty()) {
            enqueueCoalescedDecode(
                RawIncomingFrame(
                    sessionId = sid,
                    seq = res.optLong("seq", 0L),
                    dataB64 = frameB64,
                    width = res.optInt("frameWidth", res.optInt("viewportWidth", 390)),
                    height = res.optInt("frameHeight", res.optInt("viewportHeight", 760)),
                    viewportWidth = res.optInt("viewportWidth", 390),
                    viewportHeight = res.optInt("viewportHeight", 760),
                    viewportMode = res.optString("viewportMode", "MOBILE").ifBlank { "MOBILE" },
                    controlMode = res.optString("controlMode", "").ifBlank { latestFrames[sid]?.controlMode ?: "USER" },
                    pageUrl = res.optString("pageUrl", ""),
                    pageTitle = res.optString("pageTitle", ""),
                    focusedInputKind = res.optString("focusedInputKind", ""),
                    focusedInputLabel = res.optString("focusedInputLabel", ""),
                    hasPasswordField = res.optBoolean("hasPasswordField", false),
                    canGoBack = res.optBoolean("canGoBack", false),
                    canGoForward = res.optBoolean("canGoForward", false),
                    isLoading = res.optBoolean("isLoading", false),
                    timestampMs = System.currentTimeMillis(),
                    shouldAck = false,
                ),
            )
        } else {
            val prev = latestFrames[sid]
            val updated = (prev ?: LiveBrowserFrame(sessionId = sid)).copy(
                viewportWidth = res.optInt("viewportWidth", prev?.viewportWidth ?: 390).coerceIn(280, 1920),
                viewportHeight = res.optInt("viewportHeight", prev?.viewportHeight ?: 760).coerceIn(320, 2400),
                viewportMode = res.optString("viewportMode", prev?.viewportMode ?: "MOBILE").ifBlank { "MOBILE" },
                controlMode = res.optString("controlMode", "").ifBlank { prev?.controlMode ?: "USER" },
                pageUrl = res.optString("pageUrl", prev?.pageUrl.orEmpty()).ifEmpty { prev?.pageUrl.orEmpty() },
                pageTitle = res.optString("pageTitle", prev?.pageTitle.orEmpty()).ifEmpty { prev?.pageTitle.orEmpty() },
                focusedInputKind = res.optString("focusedInputKind", ""),
                focusedInputLabel = res.optString("focusedInputLabel", ""),
                hasPasswordField = res.optBoolean("hasPasswordField", false),
                canGoBack = res.optBoolean("canGoBack", prev?.canGoBack ?: false),
                canGoForward = res.optBoolean("canGoForward", prev?.canGoForward ?: false),
                isLoading = res.optBoolean("isLoading", false),
                timestampMs = System.currentTimeMillis(),
            )
            latestFrames[sid] = updated
            notifyListeners(sid, updated)
        }
    }

    fun sendInput(
        sessionId: String,
        action: String,
        x: Double = 0.0,
        y: Double = 0.0,
        x2: Double = 0.0,
        y2: Double = 0.0,
        deltaX: Double = 0.0,
        deltaY: Double = 0.0,
        durationMs: Int = 0,
        steps: Int = 0,
        text: String = "",
        key: String = "",
        repeat: Int = 0,
        url: String = "",
        onState: ((LiveBrowserFrame?) -> Unit)? = null,
    ) {
        val sid = normalizeSessionId(sessionId)
        if (action == "scroll" && onState == null) {
            var shouldSchedule = false
            synchronized(scrollAccLock) {
                val acc = pendingScrollBySession[sid]
                if (acc == null) {
                    pendingScrollBySession[sid] = PendingScrollAcc(
                        x = x.coerceIn(0.0, 1.0),
                        y = y.coerceIn(0.0, 1.0),
                        dx = deltaX,
                        dy = deltaY,
                        queued = true,
                    )
                    shouldSchedule = true
                } else {
                    if (x != 0.0 || y != 0.0) {
                        acc.x = x.coerceIn(0.0, 1.0)
                        acc.y = y.coerceIn(0.0, 1.0)
                    }
                    acc.dx += deltaX
                    acc.dy += deltaY
                    if (!acc.queued) {
                        acc.queued = true
                        shouldSchedule = true
                    }
                }
            }
            if (shouldSchedule) {
                MiloRemoteClient.submitCoalescedTransientRPC("browser.takeover.input") {
                    val snapX: Double
                    val snapY: Double
                    val snapDx: Double
                    val snapDy: Double
                    synchronized(scrollAccLock) {
                        val acc = pendingScrollBySession.remove(sid) ?: return@submitCoalescedTransientRPC null
                        acc.queued = false
                        snapX = acc.x
                        snapY = acc.y
                        snapDx = acc.dx
                        snapDy = acc.dy
                    }
                    if (snapDx == 0.0 && snapDy == 0.0) return@submitCoalescedTransientRPC null
                    JSONObject().apply {
                        put("sessionId", sid)
                        put("action", "scroll")
                        if (snapX != 0.0 || snapY != 0.0) {
                            put("x", snapX)
                            put("y", snapY)
                        }
                        if (snapDx != 0.0) put("deltaX", snapDx)
                        if (snapDy != 0.0) put("deltaY", snapDy)
                    }
                }
            }
            return
        }
        if ((action == "touchMove" || action == "mouseMove") && onState == null) {
            var shouldSchedule = false
            synchronized(scrollAccLock) {
                val acc = pendingMoveBySession[sid]
                if (acc == null) {
                    pendingMoveBySession[sid] = PendingMoveAcc(
                        action = action,
                        x = x.coerceIn(0.0, 1.0),
                        y = y.coerceIn(0.0, 1.0),
                        queued = true,
                    )
                    shouldSchedule = true
                } else {
                    acc.action = action
                    acc.x = x.coerceIn(0.0, 1.0)
                    acc.y = y.coerceIn(0.0, 1.0)
                    if (!acc.queued) {
                        acc.queued = true
                        shouldSchedule = true
                    }
                }
            }
            if (shouldSchedule) {
                MiloRemoteClient.submitCoalescedTransientRPC("browser.takeover.input") {
                    val snapAct: String
                    val snapX: Double
                    val snapY: Double
                    synchronized(scrollAccLock) {
                        val acc = pendingMoveBySession.remove(sid) ?: return@submitCoalescedTransientRPC null
                        acc.queued = false
                        snapAct = acc.action
                        snapX = acc.x
                        snapY = acc.y
                    }
                    JSONObject().apply {
                        put("sessionId", sid)
                        put("action", snapAct)
                        put("x", snapX)
                        put("y", snapY)
                    }
                }
            }
            return
        }
        // Drop any queued coalesced move packet before discrete pointer boundaries so a stale
        // touchMove/mouseMove can never flush AFTER touchEnd/tap and wedge an orphaned touch on milod.
        when (action) {
            "tap", "click", "touchStart", "touchEnd", "touchCancel", "mouseDown", "mouseUp" -> {
                synchronized(scrollAccLock) {
                    pendingMoveBySession.remove(sid)
                }
            }
        }
        val alwaysHasCoords = when (action) {
            "tap", "click", "touchStart", "touchMove", "touchEnd", "touchCancel", "mouseDown", "mouseMove", "mouseUp", "drag" -> true
            else -> false
        }
        val params = JSONObject().apply {
            put("sessionId", sid)
            put("action", action)
            if (alwaysHasCoords || x != 0.0 || y != 0.0) {
                put("x", x.coerceIn(0.0, 1.0))
                put("y", y.coerceIn(0.0, 1.0))
            }
            if (x2 != 0.0 || y2 != 0.0) {
                put("x2", x2.coerceIn(0.0, 1.0))
                put("y2", y2.coerceIn(0.0, 1.0))
            }
            if (deltaX != 0.0) put("deltaX", deltaX)
            if (deltaY != 0.0) put("deltaY", deltaY)
            if (durationMs > 0) put("durationMs", durationMs)
            if (steps > 0) put("steps", steps)
            if (text.isNotEmpty()) put("text", text)
            if (key.isNotEmpty()) put("key", key)
            if (repeat > 1) put("repeat", repeat.coerceIn(1, 64))
            if (url.isNotEmpty()) put("url", url)
        }
        val isFastTransient = onState == null && (
            action == "touchStart" ||
                action == "touchMove" ||
                action == "touchCancel" ||
                action == "mouseDown" ||
                action == "mouseMove" ||
                action == "scroll" ||
                action == "text" ||
                (action == "key" && key.equals("Backspace", ignoreCase = true))
            )
        if (isFastTransient) {
            MiloRemoteClient.sendTransientRPC("browser.takeover.input", params)
            return
        }
        MiloRemoteClient.callRPCOrderedAsync("browser.takeover.input", params, timeoutMs = 10_000L) { env ->
            val res = env?.optJSONObject("result")
            if (env?.optBoolean("ok", false) == true && res != null) {
                applyStatePayload(sid, res)
                onState?.invoke(latestFrames[sid])
            } else {
                val err = env?.optString("error", "").orEmpty()
                if (err.isNotBlank() && action == "navigate") {
                    subscriptions.values.filter { it.sessionId == sid }.forEach { it.listener.onError(err) }
                }
                onState?.invoke(null)
            }
        }
    }

    /**
     * Switches browser control between USER ("接管" / "全由你掌控") and BOT ("交回" / Watch-Only),
     * keeping the live stream running so the user can watch the Bot or re-take control anytime.
     */
    fun setControlMode(
        sessionId: String,
        controlMode: String,
        convId: String = "",
        bubbleId: String = "",
        handoffValue: String = "",
        onDone: ((ok: Boolean, frame: LiveBrowserFrame?) -> Unit)? = null,
    ) {
        val sid = normalizeSessionId(sessionId)
        val normMode = if (controlMode.equals("BOT", ignoreCase = true)) "BOT" else "USER"
        val cleanHandoff = handoffValue.trim()
        val params = JSONObject().apply {
            put("sessionId", sid)
            put("controlMode", normMode)
            if (convId.isNotBlank()) put("conversationId", convId)
            if (bubbleId.isNotBlank()) put("bubbleId", bubbleId)
            if (cleanHandoff.isNotEmpty()) put("handoffValue", cleanHandoff)
        }
        MiloRemoteClient.callRPCOrderedAsync("browser.takeover.setControl", params, timeoutMs = 10_000L) { env ->
            val ok = env?.optBoolean("ok", false) == true
            val res = env?.optJSONObject("result")
            if (ok && res != null) {
                applyStatePayload(sid, res)
            } else {
                latestFrames[sid]?.let { prev ->
                    val updated = prev.copy(controlMode = normMode)
                    latestFrames[sid] = updated
                    notifyListeners(sid, updated)
                }
            }
            onDone?.invoke(ok, latestFrames[sid])
        }
    }

    /**
     * Stops the active browser task completely: closes the Chrome tab, stops streaming,
     * halts any active Bot turn / unresolved takeover card, and clears local frame cache.
     */
    fun stopTask(
        sessionId: String,
        convId: String = "",
        bubbleId: String = "",
        onDone: ((Boolean) -> Unit)? = null,
    ) {
        val sid = normalizeSessionId(sessionId)
        activeServerModeBySession.remove(sid)
        clearSessionCache(sid)
        if (bubbleId.isNotBlank()) clearBubbleFoldState(bubbleId)
        val params = JSONObject().apply {
            put("sessionId", sid)
            if (convId.isNotBlank()) put("conversationId", convId)
            if (bubbleId.isNotBlank()) put("bubbleId", bubbleId)
        }
        MiloRemoteClient.callRPCOrderedAsync("browser.takeover.stop", params, timeoutMs = 8_000L) { env ->
            onDone?.invoke(env?.optBoolean("ok", false) == true)
        }
    }

    fun resize(
        sessionId: String,
        viewportMode: String,
        width: Int,
        height: Int,
        onDone: ((Boolean) -> Unit)? = null,
    ) {
        val sid = normalizeSessionId(sessionId)
        val params = JSONObject().apply {
            put("sessionId", sid)
            put("viewportMode", viewportMode)
            put("width", width.coerceIn(320, 1920))
            put("height", height.coerceIn(460, 2200))
        }
        MiloRemoteClient.callRPCOrderedAsync("browser.takeover.resize", params, timeoutMs = 8_000L) { env ->
            val ok = env?.optBoolean("ok", false) == true
            val res = env?.optJSONObject("result")
            if (ok && res != null) {
                applyStatePayload(sid, res)
            }
            onDone?.invoke(ok)
        }
    }

    /**
     * Sends private credentials strictly over the E2EE channel into the host browser DOM.
     * Never persisted, never logged, never passed to any LLM.
     */
    fun fillCredentials(
        sessionId: String,
        username: String,
        password: String,
        otp: String,
        autoSubmit: Boolean,
        onDone: (ok: Boolean, summary: String) -> Unit,
    ) {
        val sid = normalizeSessionId(sessionId)
        val params = JSONObject().apply {
            put("sessionId", sid)
            if (username.isNotEmpty()) put("username", username)
            if (password.isNotEmpty()) put("password", password)
            if (otp.isNotEmpty()) put("otp", otp)
            put("autoSubmit", autoSubmit)
        }
        MiloRemoteClient.callRPCOrderedAsync("browser.takeover.fillCredentials", params, timeoutMs = 8_000L) { env ->
            if (env?.optBoolean("ok", false) != true) {
                onDone(false, env?.optString("error", "填入失败，请直接点击网页输入框").orEmpty())
                return@callRPCOrderedAsync
            }
            val r = env.optJSONObject("result")
            val parts = mutableListOf<String>()
            if (r?.optBoolean("filledUsername", false) == true) parts.add("账号")
            if (r?.optBoolean("filledPassword", false) == true) parts.add("密码")
            if (r?.optBoolean("filledOtp", false) == true) parts.add("验证码")
            if (r?.optBoolean("submitted", false) == true) parts.add("已提交")
            val msg = if (parts.isEmpty()) "未在当前页面找到可见输入框，请先点开登录页" else "已加密填入：${parts.joinToString(" · ")}"
            onDone(parts.isNotEmpty(), msg)
        }
    }

    fun snapshotPng(
        sessionId: String,
        onDone: (bitmap: Bitmap?, pageUrl: String, error: String?) -> Unit,
    ) {
        val sid = normalizeSessionId(sessionId)
        MiloRemoteClient.callRPCAsync(
            "browser.takeover.snapshot",
            JSONObject().apply { put("sessionId", sid) },
            timeoutMs = 10_000L,
        ) { env ->
            if (env?.optBoolean("ok", false) != true) {
                val fallback = latestFrames[sid]?.bitmap
                onDone(fallback, latestFrames[sid]?.pageUrl.orEmpty(), env?.optString("error", "截屏失败"))
                return@callRPCAsync
            }
            val res = env.optJSONObject("result")
            val b64 = res?.optString("pngBase64", "").orEmpty()
            val url = res?.optString("pageUrl", "").orEmpty()
            if (b64.isEmpty()) {
                onDone(latestFrames[sid]?.bitmap, url, "页面画面为空")
                return@callRPCAsync
            }
            decodeExecutor.execute {
                val bmp = runCatching {
                    val bytes = Base64.getDecoder().decode(b64)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.getOrNull() ?: latestFrames[sid]?.bitmap
                postMain { onDone(bmp, url, if (bmp == null) "解码失败" else null) }
            }
        }
    }

    fun openProactiveTakeover(
        convId: String,
        url: String,
        title: String = "",
        onDone: (ok: Boolean, error: String?) -> Unit,
    ) {
        val params = JSONObject().apply {
            put("conversationId", convId)
            if (url.isNotBlank()) put("url", url.trim())
            if (title.isNotBlank()) put("title", title.trim())
        }
        MiloRemoteClient.callRPCAsync("bot.openBrowserTakeover", params, timeoutMs = 18_000L) { env ->
            if (env?.optBoolean("ok", false) == true) {
                onDone(true, null)
            } else {
                onDone(false, env?.optString("error", "无法打开竖屏浏览器").orEmpty())
            }
        }
    }

    /** Utility: normalize raw address-bar input into a direct https:// URL or search query URL. */
    fun normalizeAddressBarInput(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        val looksLikeDomain = !trimmed.contains(' ') && trimmed.contains('.') && !trimmed.startsWith('.') && !trimmed.endsWith('.')
        if (looksLikeDomain) {
            return "https://$trimmed"
        }
        val encoded = runCatching { java.net.URLEncoder.encode(trimmed, "UTF-8") }.getOrDefault(trimmed)
        return "https://www.google.com/search?q=$encoded"
    }

    fun isBlankPageUrl(url: String): Boolean {
        val t = url.trim()
        return t.isEmpty() || t.equals("about:blank", ignoreCase = true) || t.startsWith("data:text/html,", ignoreCase = true)
    }

    /** Utility: extract concise host display label for top chrome pill (e.g. `github.com`). */
    fun displayHost(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed == "about:blank") return "实时网页"
        return runCatching {
            val withoutScheme = trimmed.substringAfter("://", trimmed)
            val host = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            host.removePrefix("www.").ifEmpty { trimmed.take(28) }
        }.getOrDefault(trimmed.take(28))
    }

    /**
     * Reads currently selected text (DOM selection or focused input selection) from the host browser
     * over the E2EE channel so the user can copy it into the phone clipboard with 1 tap.
     */
    fun copySelection(
        sessionId: String,
        onDone: (selectedText: String?) -> Unit,
    ) {
        val sid = normalizeSessionId(sessionId)
        val params = JSONObject().apply {
            put("sessionId", sid)
            put("action", "copySelection")
        }
        MiloRemoteClient.callRPCOrderedAsync("browser.takeover.input", params, timeoutMs = 8_000L) { env ->
            val ok = env?.optBoolean("ok", false) == true
            val res = env?.optJSONObject("result")
            if (ok && res != null) {
                onDone(res.optString("selectedText", ""))
            } else {
                onDone(null)
            }
        }
    }

    /**
     * Pastes text from the phone's clipboard directly into the remote browser's focused field.
     */
    fun pasteText(
        sessionId: String,
        text: String,
        onDone: (ok: Boolean) -> Unit,
    ) {
        if (text.isEmpty()) {
            onDone(false)
            return
        }
        val sid = normalizeSessionId(sessionId)
        val params = JSONObject().apply {
            put("sessionId", sid)
            put("action", "paste")
            put("text", text)
        }
        MiloRemoteClient.callRPCOrderedAsync("browser.takeover.input", params, timeoutMs = 8_000L) { env ->
            val ok = env?.optBoolean("ok", false) == true
            val res = env?.optJSONObject("result")
            if (ok && res != null) {
                applyStatePayload(sid, res)
            }
            onDone(ok)
        }
    }

    /**
     * Computes effective touch slop for remote browser taps, honoring Android's high-DPI digitizer
     * calibration (`scaledTouchSlop`) with a sensible minimum floor so natural thumb contact area jitter
     * is never prematurely hijacked as a 1px scroll or drag instead of a tap.
     */
    fun computeEffectiveTouchSlopPx(scaledTouchSlopPx: Float, minFloorPx: Float): Float =
        maxOf(scaledTouchSlopPx, minFloorPx)

    /** Pure coordinate projection helper (unit-testable on JVM). */
    fun projectTouchToNormalized(
        touchX: Float,
        touchY: Float,
        dstLeft: Float,
        dstTop: Float,
        dstRight: Float,
        dstBottom: Float,
    ): Pair<Double, Double>? {
        return projectZoomedTouchToNormalized(
            touchX = touchX,
            touchY = touchY,
            dstLeft = dstLeft,
            dstTop = dstTop,
            dstRight = dstRight,
            dstBottom = dstBottom,
            zoomScale = 1f,
            panX = 0f,
            panY = 0f,
        )
    }

    /**
     * Inverse-projects a screen touch through the active pinch-zoom & pan transform back onto
     * normalized [0..1] remote viewport coordinates so taps stay 1:1 pixel-accurate at any zoom level.
     */
    fun projectZoomedTouchToNormalized(
        touchX: Float,
        touchY: Float,
        dstLeft: Float,
        dstTop: Float,
        dstRight: Float,
        dstBottom: Float,
        zoomScale: Float,
        panX: Float,
        panY: Float,
    ): Pair<Double, Double>? {
        val w = dstRight - dstLeft
        val h = dstBottom - dstTop
        val s = zoomScale.coerceAtLeast(0.01f)
        if (w <= 1f || h <= 1f) return null
        val unzoomedX = (touchX - panX) / s
        val unzoomedY = (touchY - panY) / s
        val nx = ((unzoomedX - dstLeft) / w).toDouble().coerceIn(0.0, 1.0)
        val ny = ((unzoomedY - dstTop) / h).toDouble().coerceIn(0.0, 1.0)
        return nx to ny
    }
}
