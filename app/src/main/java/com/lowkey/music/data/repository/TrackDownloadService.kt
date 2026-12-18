package com.lowkey.music.data.repository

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
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lowkey.music.MainActivity
import com.lowkey.music.R
import com.lowkey.music.domain.model.DownloadStatus
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground DataSync service that keeps TrackDownloadManager running at full 5G/Wi-Fi speed
 * when the app is backgrounded or the screen turns off.
 */
@AndroidEntryPoint
class TrackDownloadService : Service() {

    @Inject lateinit var downloadManager: TrackDownloadManager

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        acquireLocks()
        promoteToForeground(buildNotification("Preparing download…", null, 0, indeterminate = true))
        observeDownloads()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToForeground(buildNotification("Downloading music…", null, 0, indeterminate = true))
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun observeDownloads() {
        observerJob?.cancel()
        observerJob = serviceScope.launch {
            combine(
                downloadManager.downloads,
                downloadManager.activeTrackTitles
            ) { progressMap, titlesMap ->
                progressMap to titlesMap
            }.collect { (progressMap, titlesMap) ->
                val active = progressMap.values.filter { it.status == DownloadStatus.DOWNLOADING }
                if (active.isEmpty()) {
                    delay(650L)
                    val stillEmpty = downloadManager.downloads.value.values.none {
                        it.status == DownloadStatus.DOWNLOADING
                    }
                    if (stillEmpty) {
                        ServiceCompat.stopForeground(this@TrackDownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    return@collect
                }

                val avgProgress = (active.map { it.progress }.average().toFloat() * 100f)
                    .toInt()
                    .coerceIn(0, 100)
                val totalSpeed = active.sumOf { it.speedBytesPerSec }
                val firstTitle = active.firstOrNull()?.let { titlesMap[it.trackId] } ?: "Track"
                val title = if (active.size == 1) {
                    "Downloading $firstTitle"
                } else {
                    "Downloading ${active.size} tracks ($firstTitle)"
                }
                val speedText = formatSpeed(totalSpeed)
                val subText = if (speedText != null) "$avgProgress% • $speedText" else "$avgProgress%"

                val notification = buildNotification(
                    title = title,
                    subText = subText,
                    progressPct = avgProgress,
                    indeterminate = avgProgress == 0
                )
                postNotification(notification)
            }
        }
    }

    private fun promoteToForeground(notification: Notification) {
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
    }

    private fun postNotification(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        runCatching {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(
        title: String,
        subText: String?,
        progressPct: Int,
        indeterminate: Boolean
    ): Notification {
        val tapIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_update_notification)
            .setContentTitle(title)
            .setContentText(subText ?: "High-speed background download")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, progressPct, indeterminate)
            .setContentIntent(pendingIntent)
            .build()
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LowKey:DownloadWakeLock")?.apply {
                setReferenceCounted(false)
                acquire(15 * 60 * 1000L)
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "LowKey:DownloadWifiLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    override fun onDestroy() {
        observerJob?.cancel()
        serviceScope.cancel()
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        wakeLock = null
        wifiLock = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 7051

        fun start(context: Context) {
            ensureChannel(context)
            val intent = Intent(context, TrackDownloadService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_downloads),
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "High-speed offline music downloads"
                }
                nm.createNotificationChannel(ch)
            }
        }

        private fun formatSpeed(bytesPerSec: Long): String? {
            if (bytesPerSec <= 0L) return null
            val mbps = bytesPerSec / (1024.0 * 1024.0)
            return if (mbps >= 1.0) "%.1f MB/s".format(mbps)
            else "${(bytesPerSec / 1024L).coerceAtLeast(1L)} KB/s"
        }
    }
}
