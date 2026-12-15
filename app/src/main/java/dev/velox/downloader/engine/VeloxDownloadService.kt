package dev.velox.downloader.engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Battery-engineered Android 15+ dataSync Foreground Service:
 * - Works seamlessly in both foreground and background when transfers are active, and shuts down
 *   completely within 450ms of going idle for zero idle battery drain
 * - Uses WIFI_MODE_FULL_HIGH_PERF ONLY when screen is off AND device is on Wi-Fi (never burns
 *   extra radio power with LOW_LATENCY or while screen is on / on cellular)
 * - Coalesces notification updates (~1.4s minimum cadence + skips redundant unchanged updates)
 * - Handles Android 15 6-hour dataSync onTimeout() immediately and safely without crashing
 */
class VeloxDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var telemetryJob: Job? = null
    private var idleStopJob: Job? = null
    private var lastNotifyMs: Long = 0L
    private var lastNotifiedPercent: Int = Int.MIN_VALUE
    private var lastNotifiedSpeed: Long = -1L
    private var lastNotifiedHeadline: String = ""
    private var lastWakeLockRenewMs: Long = 0L

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var screenReceiverRegistered = false
    private var inForeground = false
    private var startGeneration = 0L

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val app = application as? VeloxApplication ?: return
            if (app.downloadEngine.hasActiveTasks()) {
                syncTransferLocks()
            } else {
                releaseTransferLocks()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            ContextCompat.registerReceiver(this, screenStateReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            screenReceiverRegistered = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as VeloxApplication
        startGeneration++
        val myGen = startGeneration
        idleStopJob?.cancel()
        idleStopJob = null

        if (!inForeground) {
            val initialNotification = buildProgressNotification(
                headline = "DownloaderX Active",
                subtitle = if (intent?.action == ACTION_PAUSE_ALL) "Pausing transfers…" else "Starting multi-connection transfer…",
                progressPercent = -1
            )
            val started = runCatching {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    initialNotification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
                true
            }.getOrDefault(false)
            if (!started) {
                running.set(false)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            inForeground = true
        }

        if (intent?.action == ACTION_PAUSE_ALL) {
            serviceScope.launch {
                app.downloadEngine.pauseAll()
                stopSelfSafely(myGen)
            }
            return START_NOT_STICKY
        }

        running.set(true)

        if (app.downloadEngine.hasActiveTasks()) {
            syncTransferLocks()
        }

        if (telemetryJob == null) {
            val manager = getSystemService(NotificationManager::class.java)
            telemetryJob = serviceScope.launch {
                app.downloadEngine.telemetry.collectLatest { state ->
                    if (state.activeTaskCount == 0) {
                        if (app.downloadEngine.hasActiveTasks()) return@collectLatest
                        val idleGen = startGeneration
                        idleStopJob?.cancel()
                        idleStopJob = launch {
                            delay(450L)
                            if (!app.downloadEngine.hasActiveTasks() && startGeneration == idleGen) {
                                stopSelfSafely(idleGen)
                            }
                        }
                    } else {
                        idleStopJob?.cancel()
                        idleStopJob = null
                        syncTransferLocks()

                        val now = System.currentTimeMillis()
                        if (now - lastNotifyMs < NOTIFY_INTERVAL_MS) return@collectLatest

                        val totalAll = state.taskMetrics.values.sumOf { it.totalBytes.coerceAtLeast(0L) }
                        val doneAll = state.taskMetrics.values.sumOf { it.downloadedBytes.coerceAtLeast(0L) }
                        val pct = if (totalAll > 0L) ((doneAll * 100L) / totalAll).toInt().coerceIn(0, 100) else -1
                        val headline = if (state.activeTaskCount == 1) {
                            state.taskMetrics.values.firstOrNull()?.fileName ?: "Downloading file"
                        } else {
                            "${state.activeTaskCount} active downloads"
                        }

                        // Skip redundant SystemUI IPC if progress and speed haven't meaningfully moved
                        val speedChanged = lastNotifiedSpeed <= 0L ||
                            abs(state.aggregateSpeedBytesPerSec - lastNotifiedSpeed) > (lastNotifiedSpeed / 6L).coerceAtLeast(64 * 1024L)
                        val heartbeatDue = now - lastNotifyMs >= NOTIFY_HEARTBEAT_MS
                        if (pct == lastNotifiedPercent && headline == lastNotifiedHeadline && !speedChanged && !heartbeatDue) {
                            return@collectLatest
                        }

                        lastNotifyMs = now
                        lastNotifiedPercent = pct
                        lastNotifiedSpeed = state.aggregateSpeedBytesPerSec
                        lastNotifiedHeadline = headline

                        val speedText = FormatUtils.formatSpeed(state.aggregateSpeedBytesPerSec)
                        val etaSec = if (totalAll > 0L && state.aggregateSpeedBytesPerSec > 0L && doneAll < totalAll) {
                            ((totalAll - doneAll) / state.aggregateSpeedBytesPerSec).coerceAtLeast(1L)
                        } else {
                            -1L
                        }

                        val subtitle = buildString {
                            append(speedText)
                            if (pct >= 0) append(" • $pct%")
                            if (etaSec > 0L) append(" • ${FormatUtils.formatEta(etaSec)} left")
                            if (state.activeThreadCount > 1) append(" • ${state.activeThreadCount}x")
                        }

                        if (canPostNotifications()) {
                            runCatching {
                                manager.notify(
                                    NOTIFICATION_ID,
                                    buildProgressNotification(headline, subtitle, pct)
                                )
                            }
                        }
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    /**
     * Mandatory on Android 15+ (API 35+): dataSync foreground services must stop immediately
     * when the OS 6-hour execution window expires to avoid RemoteServiceException.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        val app = application as? VeloxApplication
        running.set(false)
        inForeground = false
        idleStopJob?.cancel()
        releaseTransferLocks()
        // Trigger non-blocking pause on app's own scope, then stop foreground & service immediately
        app?.downloadEngine?.pauseAllAsync("Paused by Android 15 background limit")
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf(startId)
    }

    @SuppressLint("WakelockTimeout")
    private fun syncTransferLocks() {
        val now = System.currentTimeMillis()
        val pm = getSystemService(PowerManager::class.java)
        val screenOff = pm?.isInteractive == false

        // Only hold PARTIAL_WAKE_LOCK when screen is off so foreground downloads add zero wake-lock overhead
        runCatching {
            if (screenOff) {
                val wl = wakeLock ?: (pm
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DownloaderX::ActiveTransferLock")
                    ?.apply { setReferenceCounted(false) }
                    ?.also { wakeLock = it })
                if (wl != null && (!wl.isHeld || now - lastWakeLockRenewMs > WAKELOCK_RENEW_MS)) {
                    wl.acquire(WAKELOCK_SAFETY_TIMEOUT_MS)
                    lastWakeLockRenewMs = now
                }
            } else {
                wakeLock?.let { if (it.isHeld) it.release() }
            }
        }

        // Only hold WIFI_MODE_FULL_HIGH_PERF when screen is off AND device is actively on Wi-Fi
        val onWifi = isCurrentlyOnWifi()
        runCatching {
            if (screenOff && onWifi) {
                @Suppress("DEPRECATION")
                val wifi = wifiLock ?: (applicationContext.getSystemService(WifiManager::class.java)
                    ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DownloaderX::WifiTransferLock")
                    ?.apply { setReferenceCounted(false) }
                    ?.also { wifiLock = it })
                if (wifi != null && !wifi.isHeld) {
                    wifi.acquire()
                }
            } else {
                wifiLock?.let { if (it.isHeld) it.release() }
            }
        }
    }

    private fun isCurrentlyOnWifi(): Boolean {
        return runCatching {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }.getOrDefault(false)
    }

    private fun releaseTransferLocks() {
        runCatching {
            wakeLock?.let { if (it.isHeld) it.release() }
        }
        runCatching {
            wifiLock?.let { if (it.isHeld) it.release() }
        }
    }

    private fun canPostNotifications(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun stopSelfSafely(expectedGen: Long = startGeneration) {
        if (expectedGen != startGeneration) return
        running.set(false)
        inForeground = false
        idleStopJob?.cancel()
        releaseTransferLocks()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        running.set(false)
        inForeground = false
        idleStopJob?.cancel()
        if (screenReceiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            screenReceiverRegistered = false
        }
        releaseTransferLocks()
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
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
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
        private const val CHANNEL_ACTIVE_ID = "downloaderx_active"
        private const val CHANNEL_COMPLETE_ID = "downloaderx_completed"
        private const val NOTIFICATION_ID = 7001
        private const val ACTION_PAUSE_ALL = "dev.velox.downloader.ACTION_PAUSE_ALL"
        private const val NOTIFY_INTERVAL_MS = 1_400L
        private const val NOTIFY_HEARTBEAT_MS = 4_500L
        private const val WAKELOCK_SAFETY_TIMEOUT_MS = 15L * 60L * 1000L
        private const val WAKELOCK_RENEW_MS = 10L * 60L * 1000L

        private val running = AtomicBoolean(false)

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
            if (!running.compareAndSet(false, true)) return
            runCatching {
                context.startForegroundService(Intent(context, VeloxDownloadService::class.java))
            }.onFailure {
                running.set(false)
            }
        }

        fun stop(context: Context) {
            if (!running.compareAndSet(true, false)) return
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
