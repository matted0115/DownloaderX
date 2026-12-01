package dev.velox.downloader.engine

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.velox.downloader.MainActivity
import dev.velox.downloader.R
import dev.velox.downloader.VeloxApplication
import dev.velox.downloader.ui.components.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Android 15-compliant dataSync Foreground Service:
 * - Resets running state cleanly onDestroy()
 * - Handles Android 15 6-hour dataSync onTimeout() gracefully without crashing
 * - Throttles progress notifications to 1 Hz to save SystemUI CPU & battery
 * - Posts completion alerts on a separate channel
 */
class VeloxDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var telemetryJob: Job? = null
    private var lastNotifyMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as VeloxApplication
        if (intent?.action == ACTION_PAUSE_ALL) {
            serviceScope.launch {
                app.downloadEngine.pauseAll()
                stopSelfSafely()
            }
            return START_NOT_STICKY
        }

        val initialNotification = buildProgressNotification(
            headline = "Preparing downloads…",
            subtitle = "Starting connections",
            progressPercent = -1
        )
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            initialNotification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )

        if (telemetryJob == null) {
            val manager = getSystemService(NotificationManager::class.java)
            telemetryJob = serviceScope.launch {
                app.downloadEngine.telemetry.collectLatest { state ->
                    if (state.activeTaskCount == 0) {
                        stopSelfSafely()
                    } else {
                        val now = System.currentTimeMillis()
                        if (now - lastNotifyMs < 950L) return@collectLatest
                        lastNotifyMs = now

                        val totalAll = state.taskMetrics.values.sumOf { it.totalBytes.coerceAtLeast(0L) }
                        val doneAll = state.taskMetrics.values.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
                        val pct = if (totalAll > 0L) ((doneAll * 100L) / totalAll).toInt().coerceIn(0, 100) else -1
                        val speedText = FormatUtils.formatSpeed(state.aggregateSpeedBytesPerSec)

                        val headline = if (state.activeTaskCount == 1) {
                            state.taskMetrics.values.firstOrNull()?.fileName ?: "Downloading file"
                        } else {
                            "${state.activeTaskCount} active downloads"
                        }

                        val subtitle = buildString {
                            append(speedText)
                            if (pct >= 0) append(" • $pct%")
                            if (state.activeThreadCount > 1) append(" • ${state.activeThreadCount}x")
                        }

                        manager.notify(
                            NOTIFICATION_ID,
                            buildProgressNotification(headline, subtitle, pct)
                        )
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    /**
     * Mandatory on Android 15+ (API 35+): dataSync foreground services must stop gracefully
     * if the 6-hour OS execution window is reached.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        val app = application as VeloxApplication
        serviceScope.launch {
            app.downloadEngine.pauseAll("Paused by Android background limit")
            stopSelfSafely()
        }
    }

    private fun stopSelfSafely() {
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        telemetryJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun buildProgressNotification(
        headline: String,
        subtitle: String,
        progressPercent: Int
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val pauseAllIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VeloxDownloadService::class.java).apply { action = ACTION_PAUSE_ALL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ACTIVE_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(headline)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .setProgress(100, progressPercent.coerceAtLeast(0), progressPercent < 0)
            .addAction(
                android.R.drawable.ic_media_pause,
                getString(R.string.notification_action_pause_all),
                pauseAllIntent
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ACTIVE_ID = "download_text_active"
        private const val CHANNEL_COMPLETE_ID = "download_text_completed"
        private const val NOTIFICATION_ID = 7001
        private const val ACTION_PAUSE_ALL = "dev.velox.downloader.ACTION_PAUSE_ALL"

        @Volatile
        private var running = false

        private fun ensureChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val activeChannel = NotificationChannel(
                CHANNEL_ACTIVE_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            val completeChannel = NotificationChannel(
                CHANNEL_COMPLETE_ID,
                context.getString(R.string.notification_complete_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notification_complete_channel_desc)
            }
            manager.createNotificationChannel(activeChannel)
            manager.createNotificationChannel(completeChannel)
        }

        fun start(context: Context) {
            if (running) return
            running = true
            runCatching {
                context.startForegroundService(Intent(context, VeloxDownloadService::class.java))
            }.onFailure {
                running = false
            }
        }

        fun stop(context: Context) {
            if (!running) return
            running = false
            runCatching {
                context.stopService(Intent(context, VeloxDownloadService::class.java))
            }
        }

        fun notifyCompleted(context: Context, taskId: Long, fileName: String, sizeBytes: Long) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) return

            runCatching {
                ensureChannels(context)
                val openIntent = PendingIntent.getActivity(
                    context,
                    (taskId % Int.MAX_VALUE).toInt(),
                    Intent(context, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val notification = NotificationCompat.Builder(context, CHANNEL_COMPLETE_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Download complete")
                    .setContentText("$fileName • ${FormatUtils.formatBytes(sizeBytes)}")
                    .setAutoCancel(true)
                    .setContentIntent(openIntent)
                    .build()
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.notify(8000 + (taskId % 1000).toInt(), notification)
            }
        }
    }
}
