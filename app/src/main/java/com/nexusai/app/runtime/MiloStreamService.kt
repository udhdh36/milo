package com.nexusai.app.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.nexusai.app.MainActivity
import com.nexusai.app.core.L
import com.nexusai.app.core.MiloL10n
import com.nexusai.app.core.NotificationTextSanitizer

/**
 * Foreground keep-alive service + local alert dispatcher for streaming turns & approval gates.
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
            isServiceActive = false
            stopSelf(startId)
            return START_NOT_STICKY
        }
        isServiceActive = true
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
        isServiceActive = false
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        isServiceActive = false
        stopSelf(startId)
    }

    companion object {
        const val CHANNEL_STREAM = "milo_stream"
        const val CHANNEL_ALERT = "milo_alerts"
        private const val EXTRA_CONNECTED = "extra_connected"
        private const val EXTRA_HOST_LABEL = "extra_host_label"
        private const val NOTIF_ID_STREAM = 1041
        private var alertSeq = 2000

        @Volatile
        private var isServiceActive: Boolean = false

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
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setOngoing(true)
                .setContentIntent(openIntent)
                .build()
        }

        fun updateConnectionState(context: Context, connected: Boolean, hostLabel: String = "") {
            if (!isServiceActive) return
            val appCtx = context.applicationContext
            ensureChannels(appCtx)
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            runCatching {
                nm.notify(NOTIF_ID_STREAM, buildStreamNotification(appCtx, connected, hostLabel))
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
                    NotificationChannel(CHANNEL_ALERT, L("任务完成与审批提醒", "Task Completion & Approval Alerts"), NotificationManager.IMPORTANCE_HIGH),
                )
            }
        }

        fun setRunning(context: Context, running: Boolean, hostLabel: String = "") {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, MiloStreamService::class.java).apply {
                putExtra(EXTRA_CONNECTED, MiloRemoteClient.isConnected)
                if (hostLabel.isNotBlank()) putExtra(EXTRA_HOST_LABEL, hostLabel)
            }
            runCatching {
                if (running && MiloRemoteClient.isConnected) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        appCtx.startForegroundService(intent)
                    } else {
                        appCtx.startService(intent)
                    }
                } else {
                    isServiceActive = false
                    appCtx.stopService(intent)
                }
            }
        }

        internal fun formatAlertContent(title: String, body: String): Pair<String, String> =
            MiloL10n.localize(NotificationTextSanitizer.stripMarkdownForNotification(title)) to
                MiloL10n.localize(NotificationTextSanitizer.stripMarkdownForNotification(body))

        fun postAlert(context: Context, title: String, body: String) {
            val appCtx = context.applicationContext
            ensureChannels(appCtx)
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val openIntent = PendingIntent.getActivity(
                appCtx,
                1,
                Intent(appCtx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val (cleanTitle, cleanBody) = formatAlertContent(title, body)
            val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(appCtx, CHANNEL_ALERT)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(appCtx)
            }
                .setContentTitle(cleanTitle)
                .setContentText(cleanBody)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setAutoCancel(true)
                .setContentIntent(openIntent)
                .build()

            alertSeq += 1
            runCatching { nm.notify(alertSeq, notif) }
        }
    }
}
