package dev.velox.downloader.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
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

class VeloxDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var telemetryJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as VeloxApplication
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                serviceScope.launch {
                    app.downloadEngine.pauseAll()
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val initialNotification = buildNotification(
            activeTasks = 1,
            activeThreads = 0,
            speedBytesPerSec = 0L,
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
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        val totalAll = state.taskMetrics.values.sumOf { it.totalBytes.coerceAtLeast(0L) }
                        val doneAll = state.taskMetrics.values.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
                        val pct = if (totalAll > 0L) ((doneAll * 100L) / totalAll).toInt().coerceIn(0, 100) else -1

                        manager.notify(
                            NOTIFICATION_ID,
                            buildNotification(
                                activeTasks = state.activeTaskCount,
                                activeThreads = state.activeThreadCount,
                                speedBytesPerSec = state.aggregateSpeedBytesPerSec,
                                progressPercent = pct
                            )
                        )
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        telemetryJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(
        activeTasks: Int,
        activeThreads: Int,
        speedBytesPerSec: Long,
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

        val speedText = FormatUtils.formatSpeed(speedBytesPerSec)
        val taskWord = if (activeTasks == 1) "download" else "downloads"
        val title = "$speedText • $activeTasks active $taskWord"
        val subtitle = if (activeThreads > 0) {
            "$activeThreads parallel segments running"
        } else {
            "Preparing transfer segments"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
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
        private const val CHANNEL_ID = "velox_active_transfers"
        private const val NOTIFICATION_ID = 7001
        private const val ACTION_PAUSE_ALL = "dev.velox.downloader.ACTION_PAUSE_ALL"
        private const val ACTION_STOP = "dev.velox.downloader.ACTION_STOP"

        @Volatile
        private var running = false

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
                context.startService(
                    Intent(context, VeloxDownloadService::class.java).apply { action = ACTION_STOP }
                )
            }
        }
    }
}
