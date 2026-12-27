package com.nexusai.app.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.LruCache
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.IconCompat
import com.nexusai.app.MainActivity
import com.nexusai.app.R
import com.nexusai.app.core.BotAvatarDrawable
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.NotificationTextSanitizer
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.state.AppStore
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Foreground keep-alive service + sender-attributed notification dispatcher for chat, Bot,
 * group, routine, proactive, and approval alerts.
 */
class MiloStreamService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        val connected = intent?.getBooleanExtra(EXTRA_CONNECTED, MiloRemoteClient.isConnected) ?: MiloRemoteClient.isConnected
        val hostLabel = intent?.getStringExtra(EXTRA_HOST_LABEL).orEmpty()
        if (!connected && !MiloRemoteClient.isConnected) {
            clearStreamNotificationTracking()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        recordStreamNotificationState(active = true, connected = connected, hostLabel = hostLabel)
        val notif = buildStreamNotification(this, connected, hostLabel)

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID_STREAM, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID_STREAM, notif)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        clearStreamNotificationTracking()
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        clearStreamNotificationTracking()
        stopSelf(startId)
    }

    data class NotificationTarget(
        val targetType: String, // "bot" | "session" | "device" | ""
        val targetId: String,
        val topicId: String = "",
        val sideChatId: String = "",
        val bubbleId: String = "",
        val senderId: String = "",
        val kind: String = "",
    ) {
        val isNavigable: Boolean
            get() = targetId.isNotBlank() || targetType == "device" || kind == "deviceApprovalRequired"
    }

    data class AlertSpec(
        val kind: String,
        val title: String,
        val body: String,
        val targetType: String = "",
        val targetId: String = "",
        val senderId: String = "",
        val senderName: String = "",
        val senderAvatarStyle: BotAvatarStyle? = null,
        val senderAvatarColor: Int? = null,
        val conversationName: String = "",
        val topicId: String = "",
        val sideChatId: String = "",
        val bubbleId: String = "",
        val isGroup: Boolean = false,
        val timestampMs: Long = System.currentTimeMillis(),
    )

    internal data class ResolvedAlertPresentation(
        val notifKey: String,
        val targetType: String,
        val senderName: String,
        val conversationTitle: String,
        val contentTitle: String,
        val messageBody: String,
        val subText: String,
        val useMessagingStyle: Boolean,
        val isGroupConversation: Boolean,
    )

    private data class AlertHistoryEntry(
        val senderKey: String,
        val senderName: String,
        val avatarStyle: BotAvatarStyle?,
        val avatarColor: Int?,
        val text: String,
        val timestampMs: Long,
    )

    companion object {
        const val CHANNEL_STREAM = "milo_stream"
        const val CHANNEL_ALERT = "milo_alerts"
        const val ACTION_OPEN_NOTIFICATION = "com.nexusai.app.ACTION_OPEN_NOTIFICATION"
        const val EXTRA_NOTIFY_TARGET_TYPE = "extra_notify_target_type"
        const val EXTRA_NOTIFY_TARGET_ID = "extra_notify_target_id"
        const val EXTRA_NOTIFY_TOPIC_ID = "extra_notify_topic_id"
        const val EXTRA_NOTIFY_SIDE_CHAT_ID = "extra_notify_side_chat_id"
        const val EXTRA_NOTIFY_BUBBLE_ID = "extra_notify_bubble_id"
        const val EXTRA_NOTIFY_SENDER_ID = "extra_notify_sender_id"
        const val EXTRA_NOTIFY_KIND = "extra_notify_kind"

        private const val EXTRA_CONNECTED = "extra_connected"
        private const val EXTRA_HOST_LABEL = "extra_host_label"
        private const val NOTIF_ID_STREAM = 1041
        private const val NOTIF_ID_BASE = 3000
        private const val NOTIF_ID_SPAN = 900_000
        private const val MAX_HISTORY_PER_CONVERSATION = 6

        private val streamStateLock = Any()

        @Volatile
        private var isServiceActive: Boolean = false

        @Volatile
        private var lastStreamNotifConnected: Boolean? = null

        @Volatile
        private var lastStreamNotifHostLabel: String? = null

        internal fun shouldDispatchStreamNotificationUpdate(
            isActive: Boolean,
            lastConnected: Boolean?,
            lastHostLabel: String?,
            nextConnected: Boolean,
            nextHostLabel: String,
        ): Boolean {
            if (!isActive) return true
            return lastConnected != nextConnected || lastHostLabel != nextHostLabel.trim()
        }

        private fun recordStreamNotificationState(active: Boolean, connected: Boolean, hostLabel: String) {
            synchronized(streamStateLock) {
                isServiceActive = active
                lastStreamNotifConnected = connected
                lastStreamNotifHostLabel = hostLabel.trim()
            }
        }

        private fun clearStreamNotificationTracking() {
            synchronized(streamStateLock) {
                isServiceActive = false
                lastStreamNotifConnected = null
                lastStreamNotifHostLabel = null
            }
        }

        private val alertHistory = ConcurrentHashMap<String, MutableList<AlertHistoryEntry>>()
        private val activeKeysByTarget = ConcurrentHashMap<String, MutableSet<String>>()
        private val avatarBitmapCache = object : LruCache<String, Bitmap>(32) {}

        private fun buildStreamNotification(context: Context, connected: Boolean, hostLabel: String = ""): Notification {
            val openIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val title = if (connected) {
                if (hostLabel.isNotBlank()) L("已连接 $hostLabel", "Connected to $hostLabel") else L("Milo 宿主引擎已连接", "Milo Host Engine Connected")
            } else {
                L("Milo 宿主引擎未连接", "Milo Host Engine Disconnected")
            }
            val text = if (connected) {
                L("保持实时流式同步与加密信道在线", "Keeping live streaming sync & encrypted channel active")
            } else {
                L("后台保活运行中，正在等待宿主机恢复连接", "Running in background, waiting for host to reconnect")
            }
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, CHANNEL_STREAM)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }
            return builder
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openIntent)
                .build()
        }

        fun updateConnectionState(context: Context, connected: Boolean, hostLabel: String = "") {
            val cleanLabel = hostLabel.trim()
            val shouldUpdate = synchronized(streamStateLock) {
                if (!isServiceActive) {
                    false
                } else if (!shouldDispatchStreamNotificationUpdate(
                        isActive = true,
                        lastConnected = lastStreamNotifConnected,
                        lastHostLabel = lastStreamNotifHostLabel,
                        nextConnected = connected,
                        nextHostLabel = cleanLabel,
                    )
                ) {
                    false
                } else {
                    lastStreamNotifConnected = connected
                    lastStreamNotifHostLabel = cleanLabel
                    true
                }
            }
            if (!shouldUpdate) return
            val appCtx = context.applicationContext
            ensureChannels(appCtx)
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            runCatching {
                nm.notify(NOTIF_ID_STREAM, buildStreamNotification(appCtx, connected, cleanLabel))
            }
        }

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_STREAM) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_STREAM, L("后台流式同步", "Background Streaming Sync"), NotificationManager.IMPORTANCE_LOW).apply {
                        setShowBadge(false)
                    },
                )
            }
            if (nm.getNotificationChannel(CHANNEL_ALERT) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ALERT, L("消息与审批提醒", "Messages & Approval Alerts"), NotificationManager.IMPORTANCE_HIGH).apply {
                        setShowBadge(true)
                    },
                )
            }
        }

        fun setRunning(context: Context, running: Boolean, hostLabel: String = "") {
            val appCtx = context.applicationContext
            val cleanLabel = hostLabel.trim()
            val shouldRun = running && MiloRemoteClient.isConnected
            if (shouldRun) {
                val skipRedundant = synchronized(streamStateLock) {
                    isServiceActive && !shouldDispatchStreamNotificationUpdate(
                        isActive = true,
                        lastConnected = lastStreamNotifConnected,
                        lastHostLabel = lastStreamNotifHostLabel,
                        nextConnected = true,
                        nextHostLabel = cleanLabel,
                    )
                }
                if (skipRedundant) return
            }
            val intent = Intent(appCtx, MiloStreamService::class.java).apply {
                putExtra(EXTRA_CONNECTED, MiloRemoteClient.isConnected)
                if (cleanLabel.isNotBlank()) putExtra(EXTRA_HOST_LABEL, cleanLabel)
            }
            runCatching {
                if (shouldRun) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        appCtx.startForegroundService(intent)
                    } else {
                        appCtx.startService(intent)
                    }
                } else {
                    clearStreamNotificationTracking()
                    appCtx.stopService(intent)
                }
            }
        }

        internal fun formatAlertContent(title: String, body: String): Pair<String, String> =
            MiloL10n.localize(NotificationTextSanitizer.stripMarkdownForNotification(title)) to
                MiloL10n.localize(NotificationTextSanitizer.stripMarkdownForNotification(body))

        internal fun inferTargetType(targetType: String, kind: String, targetId: String): String {
            val explicit = targetType.trim().lowercase()
            if (explicit == "bot" || explicit == "session" || explicit == "device") return explicit
            if (kind == "deviceApprovalRequired") return "device"
            if (kind == "routine_alert" || kind == "proactive_spark" || kind == "proactive_status") return "bot"
            if (kind == "subagent_complete") return "session"
            val tid = targetId.trim()
            if (tid.startsWith("bconv_") || tid.startsWith("bc_") || tid.startsWith("grp_")) return "bot"
            if (tid.startsWith("sess_") || tid.startsWith("s_")) return "session"
            if (tid.startsWith("dev_")) return "device"
            return ""
        }

        internal fun buildNotificationKey(
            targetType: String,
            targetId: String,
            topicId: String = "",
            sideChatId: String = "",
        ): String {
            val type = targetType.trim().lowercase().ifBlank { "general" }
            val tid = targetId.trim().ifBlank { "default" }
            val sb = StringBuilder(type).append(':').append(tid)
            val cleanTopic = topicId.trim()
            val cleanSide = sideChatId.trim()
            if (cleanTopic.isNotEmpty()) sb.append(":topic:").append(cleanTopic)
            if (cleanSide.isNotEmpty()) sb.append(":side:").append(cleanSide)
            return sb.toString()
        }

        internal fun stableNotificationId(notifKey: String): Int {
            var h = 1125899906842597L
            for (ch in notifKey) {
                h = 31L * h + ch.code.toLong()
            }
            val bucket = abs(h % NOTIF_ID_SPAN.toLong()).toInt()
            return NOTIF_ID_BASE + bucket
        }

        internal fun parseAvatarStyle(raw: String): BotAvatarStyle? {
            val key = raw.trim()
            if (key.isEmpty()) return null
            return BotAvatarStyle.entries.firstOrNull { it.name.equals(key, ignoreCase = true) }
        }

        internal fun parseAvatarColor(raw: String): Int? {
            val clean = raw.trim()
            if (clean.isEmpty()) return null
            val hex = clean.removePrefix("#")
            val parsed = hex.toLongOrNull(16) ?: return null
            return when (hex.length) {
                6 -> (0xFF000000L or parsed).toInt()
                8 -> parsed.toInt()
                else -> null
            }
        }

        internal fun stripRedundantSenderPrefix(body: String, senderName: String): String {
            val cleanBody = body.trim()
            val cleanSender = senderName.trim()
            if (cleanBody.isEmpty() || cleanSender.isEmpty()) return cleanBody
            val prefixes = listOf("$cleanSender：", "$cleanSender: ", "$cleanSender:")
            for (prefix in prefixes) {
                if (cleanBody.startsWith(prefix)) {
                    val rest = cleanBody.removePrefix(prefix).trim()
                    if (rest.isNotEmpty()) return rest
                }
            }
            return cleanBody
        }

        internal fun buildAlertSpecFromWire(event: WireNotifyEvent): AlertSpec {
            val inferredType = inferTargetType(event.targetType, event.kind, event.targetId)
            val style = parseAvatarStyle(event.senderAvatarStyle)
            val color = parseAvatarColor(event.senderAvatarColor) ?: style?.defaultColor
            return AlertSpec(
                kind = event.kind,
                title = event.title,
                body = event.body,
                targetType = inferredType,
                targetId = event.targetId,
                senderId = event.senderId,
                senderName = event.senderName,
                senderAvatarStyle = style,
                senderAvatarColor = color,
                conversationName = event.conversationName,
                topicId = event.topicId,
                sideChatId = event.sideChatId,
                bubbleId = event.bubbleId,
                isGroup = event.isGroup,
                timestampMs = event.timestampMs,
            )
        }

        internal fun resolvePresentation(spec: AlertSpec): ResolvedAlertPresentation {
            val (cleanTitle, cleanBody) = formatAlertContent(spec.title, spec.body)
            val cleanSender = MiloL10n.localize(NotificationTextSanitizer.stripMarkdownForNotification(spec.senderName))
            val cleanConv = MiloL10n.localize(NotificationTextSanitizer.stripMarkdownForNotification(spec.conversationName))
            val resolvedType = inferTargetType(spec.targetType, spec.kind, spec.targetId)
            val notifKey = buildNotificationKey(resolvedType, spec.targetId, spec.topicId, spec.sideChatId)

            val isBot = resolvedType == "bot"
            val senderDisplay = when {
                cleanSender.isNotBlank() -> cleanSender
                !spec.isGroup && cleanConv.isNotBlank() -> cleanConv
                else -> inferSenderFromLegacyTitle(cleanTitle).ifBlank { L("助手", "Assistant") }
            }
            val convDisplay = when {
                spec.isGroup -> cleanConv.ifBlank { cleanTitle.ifBlank { senderDisplay } }
                cleanConv.isNotBlank() -> cleanConv
                else -> senderDisplay
            }

            if (isBot) {
                val baseBody = if (spec.isGroup) {
                    stripRedundantSenderPrefix(cleanBody, senderDisplay)
                } else {
                    cleanBody
                }
                val tagPrefix = when {
                    spec.kind == "approval_required" && (cleanTitle.contains("接管") || cleanTitle.contains("takeover", ignoreCase = true)) ->
                        L("[需要接管] ", "[Takeover] ")
                    spec.kind == "approval_required" ->
                        L("[等待审批] ", "[Approval] ")
                    spec.kind == "routine_alert" -> {
                        val routineLabel = extractTrailingDetail(cleanTitle, senderDisplay)
                        if (routineLabel.isNotBlank()) "[$routineLabel] " else L("[巡检] ", "[Routine] ")
                    }
                    else -> ""
                }
                val finalMessage = (tagPrefix + baseBody).trim().ifBlank { cleanTitle.ifBlank { L("发来一条新消息", "Sent a new message") } }
                val subText = when {
                    spec.kind == "approval_required" && (cleanTitle.contains("接管") || cleanTitle.contains("takeover", ignoreCase = true)) ->
                        L("需要你接管", "Needs your takeover")
                    spec.kind == "approval_required" ->
                        L("等待审批", "Awaiting approval")
                    spec.kind == "proactive_spark" ->
                        extractTrailingDetail(cleanTitle, senderDisplay)
                    else -> ""
                }
                val fallbackContentTitle = if (spec.isGroup) convDisplay else senderDisplay
                return ResolvedAlertPresentation(
                    notifKey = notifKey,
                    targetType = resolvedType,
                    senderName = senderDisplay,
                    conversationTitle = convDisplay,
                    contentTitle = fallbackContentTitle,
                    messageBody = finalMessage,
                    subText = subText,
                    useMessagingStyle = true,
                    isGroupConversation = spec.isGroup,
                )
            }

            if (resolvedType == "session") {
                val sessionTitle = cleanConv.ifBlank { cleanSender.ifBlank { cleanTitle.ifBlank { L("对话", "Chat") } } }
                val contentTitle = when (spec.kind) {
                    "approval_required" -> "$sessionTitle · ${L("等待审批", "Awaiting Approval")}"
                    "subagent_complete" -> cleanTitle.ifBlank { "$sessionTitle · ${L("子代理已完成", "Subagents Completed")}" }
                    else -> sessionTitle
                }
                val body = cleanBody.ifBlank { L("已完成回复", "Reply completed") }
                return ResolvedAlertPresentation(
                    notifKey = notifKey,
                    targetType = resolvedType,
                    senderName = sessionTitle,
                    conversationTitle = sessionTitle,
                    contentTitle = contentTitle,
                    messageBody = body,
                    subText = if (spec.kind == "approval_required") L("等待审批", "Awaiting approval") else "",
                    useMessagingStyle = false,
                    isGroupConversation = false,
                )
            }

            // Device approval or fallback
            val fallbackTitle = cleanTitle.ifBlank { cleanSender.ifBlank { "Milo" } }
            val fallbackBody = cleanBody.ifBlank { fallbackTitle }
            return ResolvedAlertPresentation(
                notifKey = notifKey,
                targetType = resolvedType,
                senderName = cleanSender.ifBlank { fallbackTitle },
                conversationTitle = fallbackTitle,
                contentTitle = fallbackTitle,
                messageBody = fallbackBody,
                subText = "",
                useMessagingStyle = false,
                isGroupConversation = false,
            )
        }

        private fun inferSenderFromLegacyTitle(cleanTitle: String): String {
            val t = cleanTitle.trim()
            if (t.isEmpty()) return ""
            val suffixes = listOf(
                " 已回复",
                " 等待审批",
                " 需要你接管",
                " replied",
                " awaiting approval",
                " needs your takeover",
            )
            for (suffix in suffixes) {
                if (t.endsWith(suffix, ignoreCase = true)) {
                    return t.dropLast(suffix.length).trim()
                }
            }
            val dotIdx = t.indexOf(" · ")
            if (dotIdx > 0) return t.substring(0, dotIdx).trim()
            return t
        }

        private fun extractTrailingDetail(cleanTitle: String, senderName: String): String {
            val prefix = "$senderName · "
            if (senderName.isNotBlank() && cleanTitle.startsWith(prefix)) {
                return cleanTitle.removePrefix(prefix).trim()
            }
            val dotIdx = cleanTitle.indexOf(" · ")
            if (dotIdx > 0 && dotIdx + 3 < cleanTitle.length) {
                return cleanTitle.substring(dotIdx + 3).trim()
            }
            return ""
        }

        private fun encodeUriPart(raw: String): String =
            URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

        internal fun buildNotificationUriString(spec: AlertSpec, resolvedType: String): String {
            val type = resolvedType.ifBlank { "general" }
            val id = spec.targetId.ifBlank { "default" }
            val parts = mutableListOf<String>()
            if (spec.topicId.isNotBlank()) parts += "topicId=${encodeUriPart(spec.topicId)}"
            if (spec.sideChatId.isNotBlank()) parts += "sideChatId=${encodeUriPart(spec.sideChatId)}"
            if (spec.bubbleId.isNotBlank()) parts += "bubbleId=${encodeUriPart(spec.bubbleId)}"
            if (spec.senderId.isNotBlank()) parts += "senderId=${encodeUriPart(spec.senderId)}"
            if (spec.kind.isNotBlank()) parts += "kind=${encodeUriPart(spec.kind)}"
            val query = if (parts.isEmpty()) "" else "?${parts.joinToString("&")}"
            return "milo://notify/${encodeUriPart(type)}/${encodeUriPart(id)}$query"
        }

        fun parseNotificationTarget(intent: Intent?): NotificationTarget? {
            if (intent == null) return null
            val targetId = intent.getStringExtra(EXTRA_NOTIFY_TARGET_ID)?.trim().orEmpty()
            val targetType = intent.getStringExtra(EXTRA_NOTIFY_TARGET_TYPE)?.trim().orEmpty()
            val topicId = intent.getStringExtra(EXTRA_NOTIFY_TOPIC_ID)?.trim().orEmpty()
            val sideChatId = intent.getStringExtra(EXTRA_NOTIFY_SIDE_CHAT_ID)?.trim().orEmpty()
            val bubbleId = intent.getStringExtra(EXTRA_NOTIFY_BUBBLE_ID)?.trim().orEmpty()
            val senderId = intent.getStringExtra(EXTRA_NOTIFY_SENDER_ID)?.trim().orEmpty()
            val kind = intent.getStringExtra(EXTRA_NOTIFY_KIND)?.trim().orEmpty()
            if (targetId.isNotBlank() || targetType.isNotBlank() || kind == "deviceApprovalRequired") {
                val target = NotificationTarget(
                    targetType = inferTargetType(targetType, kind, targetId),
                    targetId = targetId,
                    topicId = topicId,
                    sideChatId = sideChatId,
                    bubbleId = bubbleId,
                    senderId = senderId,
                    kind = kind,
                )
                return if (target.isNavigable) target else null
            }
            // Fallback: parse from milo://notify/<type>/<id>?... URI if extras were stripped
            val data = intent.data ?: return null
            if (data.scheme == "milo" && data.host == "notify") {
                val segs = data.pathSegments.orEmpty()
                val uType = segs.getOrNull(0).orEmpty()
                val uId = segs.getOrNull(1).orEmpty()
                val uKind = data.getQueryParameter("kind").orEmpty()
                val target = NotificationTarget(
                    targetType = inferTargetType(uType, uKind, uId),
                    targetId = if (uId == "default") "" else uId,
                    topicId = data.getQueryParameter("topicId").orEmpty(),
                    sideChatId = data.getQueryParameter("sideChatId").orEmpty(),
                    bubbleId = data.getQueryParameter("bubbleId").orEmpty(),
                    senderId = data.getQueryParameter("senderId").orEmpty(),
                    kind = uKind,
                )
                return if (target.isNavigable) target else null
            }
            return null
        }

        fun clearNotificationExtras(intent: Intent?) {
            if (intent == null) return
            intent.removeExtra(EXTRA_NOTIFY_TARGET_TYPE)
            intent.removeExtra(EXTRA_NOTIFY_TARGET_ID)
            intent.removeExtra(EXTRA_NOTIFY_TOPIC_ID)
            intent.removeExtra(EXTRA_NOTIFY_SIDE_CHAT_ID)
            intent.removeExtra(EXTRA_NOTIFY_BUBBLE_ID)
            intent.removeExtra(EXTRA_NOTIFY_SENDER_ID)
            intent.removeExtra(EXTRA_NOTIFY_KIND)
            if (intent.action == ACTION_OPEN_NOTIFICATION) {
                intent.action = null
            }
            if (intent.data?.scheme == "milo" && intent.data?.host == "notify") {
                intent.data = null
            }
        }

        fun postAlert(context: Context, title: String, body: String) {
            postAlert(context, AlertSpec(kind = "task_complete", title = title, body = body))
        }

        fun postAlert(context: Context, spec: AlertSpec) {
            val appCtx = context.applicationContext
            ensureChannels(appCtx)
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val presentation = resolvePresentation(spec)
            val notifKey = presentation.notifKey
            val notifId = stableNotificationId(notifKey)
            val timestamp = if (spec.timestampMs > 0L) spec.timestampMs else System.currentTimeMillis()

            val launchIntent = Intent(appCtx, MainActivity::class.java).apply {
                action = ACTION_OPEN_NOTIFICATION
                data = Uri.parse(buildNotificationUriString(spec, presentation.targetType))
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_NOTIFY_TARGET_TYPE, presentation.targetType)
                putExtra(EXTRA_NOTIFY_TARGET_ID, spec.targetId)
                if (spec.topicId.isNotBlank()) putExtra(EXTRA_NOTIFY_TOPIC_ID, spec.topicId)
                if (spec.sideChatId.isNotBlank()) putExtra(EXTRA_NOTIFY_SIDE_CHAT_ID, spec.sideChatId)
                if (spec.bubbleId.isNotBlank()) putExtra(EXTRA_NOTIFY_BUBBLE_ID, spec.bubbleId)
                if (spec.senderId.isNotBlank()) putExtra(EXTRA_NOTIFY_SENDER_ID, spec.senderId)
                if (spec.kind.isNotBlank()) putExtra(EXTRA_NOTIFY_KIND, spec.kind)
            }
            val openIntent = PendingIntent.getActivity(
                appCtx,
                notifId,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val largeIcon = when {
                spec.senderAvatarStyle != null -> renderBotAvatarBitmap(
                    style = spec.senderAvatarStyle,
                    accentColor = spec.senderAvatarColor ?: spec.senderAvatarStyle.defaultColor,
                )
                presentation.targetType == "session" -> renderBadgeAvatarBitmap(
                    label = presentation.conversationTitle,
                    bgColor = 0xFF171717.toInt(),
                )
                presentation.targetType == "device" -> renderBadgeAvatarBitmap(
                    label = presentation.senderName,
                    bgColor = 0xFF2F2F2F.toInt(),
                )
                else -> null
            }

            val builder = NotificationCompat.Builder(appCtx, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(presentation.contentTitle)
                .setContentText(presentation.messageBody)
                .setAutoCancel(true)
                .setWhen(timestamp)
                .setShowWhen(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setContentIntent(openIntent)
                .setCategory(
                    if (presentation.targetType == "device") {
                        NotificationCompat.CATEGORY_STATUS
                    } else {
                        NotificationCompat.CATEGORY_MESSAGE
                    },
                )
                .apply {
                    if (largeIcon != null) setLargeIcon(largeIcon)
                    if (presentation.subText.isNotBlank()) setSubText(presentation.subText)
                }

            if (presentation.useMessagingStyle) {
                val senderKey = spec.senderId.ifBlank { presentation.senderName }
                val history = alertHistory.compute(notifKey) { _, existing ->
                    val list = existing ?: mutableListOf()
                    list.add(
                        AlertHistoryEntry(
                            senderKey = senderKey,
                            senderName = presentation.senderName,
                            avatarStyle = spec.senderAvatarStyle,
                            avatarColor = spec.senderAvatarColor,
                            text = presentation.messageBody,
                            timestampMs = timestamp,
                        ),
                    )
                    while (list.size > MAX_HISTORY_PER_CONVERSATION) {
                        list.removeAt(0)
                    }
                    list
                }.orEmpty().toList()

                val mePerson = Person.Builder()
                    .setKey("milo_user_self")
                    .setName(L("我", "Me"))
                    .build()
                val style = NotificationCompat.MessagingStyle(mePerson)
                    .setGroupConversation(presentation.isGroupConversation)
                if (presentation.isGroupConversation && presentation.conversationTitle.isNotBlank()) {
                    style.setConversationTitle(presentation.conversationTitle)
                }
                for (entry in history) {
                    val personBitmap = entry.avatarStyle?.let { st ->
                        renderBotAvatarBitmap(st, entry.avatarColor ?: st.defaultColor)
                    } ?: renderBadgeAvatarBitmap(entry.senderName, 0xFF171717.toInt())
                    val senderPerson = Person.Builder()
                        .setKey("milo_bot_${entry.senderKey}")
                        .setName(entry.senderName)
                        .apply {
                            if (personBitmap != null) {
                                setIcon(IconCompat.createWithBitmap(personBitmap))
                            }
                        }
                        .build()
                    style.addMessage(entry.text, entry.timestampMs, senderPerson)
                }
                builder.setStyle(style)
            } else {
                builder.setStyle(
                    NotificationCompat.BigTextStyle()
                        .setBigContentTitle(presentation.contentTitle)
                        .bigText(presentation.messageBody),
                )
            }

            if (spec.targetId.isNotBlank()) {
                val baseKey = "${presentation.targetType}:${spec.targetId}"
                activeKeysByTarget.computeIfAbsent(baseKey) { ConcurrentHashMap.newKeySet() }.add(notifKey)
            }

            runCatching { nm.notify(notifKey, notifId, builder.build()) }
        }

        fun cancelAlertForTarget(
            context: Context,
            targetType: String,
            targetId: String,
            topicId: String = "",
            sideChatId: String = "",
            cancelAllScopesForTarget: Boolean = false,
        ) {
            if (targetId.isBlank()) return
            val appCtx = context.applicationContext
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val normType = targetType.trim().lowercase().ifBlank { "general" }
            val baseKey = "$normType:$targetId"
            if (cancelAllScopesForTarget) {
                val keys = activeKeysByTarget.remove(baseKey).orEmpty()
                for (key in keys) {
                    alertHistory.remove(key)
                    runCatching { nm.cancel(key, stableNotificationId(key)) }
                }
                val rootKey = buildNotificationKey(normType, targetId)
                alertHistory.remove(rootKey)
                runCatching { nm.cancel(rootKey, stableNotificationId(rootKey)) }
                return
            }
            val key = buildNotificationKey(normType, targetId, topicId, sideChatId)
            alertHistory.remove(key)
            activeKeysByTarget[baseKey]?.remove(key)
            runCatching { nm.cancel(key, stableNotificationId(key)) }
        }

        internal fun clearCachesForTest() {
            alertHistory.clear()
            activeKeysByTarget.clear()
        }

        private fun renderBotAvatarBitmap(style: BotAvatarStyle, accentColor: Int): Bitmap? {
            val isDark = AppStore.isDarkMode
            val cacheKey = "bot:${style.name}:${accentColor}:$isDark"
            avatarBitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
            return runCatching {
                val size = 192
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                val bgColor = computeAvatarCircleBackground(accentColor, isDark)
                val clipPath = Path().apply {
                    addCircle(size / 2f, size / 2f, size / 2f, Path.Direction.CW)
                }
                canvas.save()
                canvas.clipPath(clipPath)
                canvas.drawColor(bgColor)
                val pad = (size * 0.11f).toInt()
                val drawable = BotAvatarDrawable(style, accentColor).apply {
                    compactReadabilityBoost = true
                    setBounds(pad, pad, size - pad, size - pad)
                }
                drawable.draw(canvas)
                canvas.restore()
                avatarBitmapCache.put(cacheKey, bmp)
                bmp
            }.getOrNull()
        }

        private fun computeAvatarCircleBackground(accentColor: Int, isDark: Boolean): Int {
            val opaque = ColorUtils.setAlphaComponent(accentColor, 255)
            val base = if (isDark) 0xFF212121.toInt() else 0xFFF4F4F4.toInt()
            return ColorUtils.blendARGB(base, opaque, if (isDark) 0.18f else 0.12f)
        }

        private fun renderBadgeAvatarBitmap(label: String, bgColor: Int): Bitmap? {
            val glyph = label.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "M"
            val cacheKey = "badge:$glyph:$bgColor"
            avatarBitmapCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
            return runCatching {
                val size = 192
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = bgColor
                    style = Paint.Style.FILL
                }
                canvas.drawCircle(size / 2f, size / 2f, size / 2f, bgPaint)
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    textSize = size * 0.44f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                }
                val fm = textPaint.fontMetrics
                val baseline = size / 2f - (fm.ascent + fm.descent) / 2f
                canvas.drawText(glyph, size / 2f, baseline, textPaint)
                avatarBitmapCache.put(cacheKey, bmp)
                bmp
            }.getOrNull()
        }
    }
}
