package com.lowkey.music.data.remote.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lowkey.music.BuildConfig
import com.lowkey.music.MainActivity
import com.lowkey.music.R
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import java.util.concurrent.TimeUnit

class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WorkerEntryPoint {
        fun appUpdateManager(): AppUpdateManager
        fun preferencesRepository(): UserPreferencesRepository
    }

    override suspend fun doWork(): Result {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            WorkerEntryPoint::class.java
        )
        val updateManager = entryPoint.appUpdateManager()
        val prefs = entryPoint.preferencesRepository()

        val latest = runCatching { updateManager.fetchLatestReleaseForWorker() }.getOrNull()
            ?: return Result.retry()

        if (!AppUpdateManager.isNewerVersion(latest.versionName, BuildConfig.VERSION_NAME)) {
            return Result.success()
        }

        val lastNotified = prefs.notifiedUpdateTag.first()
        if (lastNotified == latest.tagName) {
            return Result.success()
        }

        val posted = postUpdateNotification(applicationContext, latest)
        if (posted) {
            prefs.setNotifiedUpdateTag(latest.tagName)
        }
        return Result.success()
    }

    companion object {
        const val CHANNEL_ID = "app_updates"
        const val UPDATE_NOTIFICATION_ID = 7041
        const val EXTRA_OPEN_UPDATE_DIALOG = "extra_open_update_dialog"
        const val EXTRA_UPDATE_TAG = "extra_update_tag"
        private const val UNIQUE_WORK_NAME = "lowkey_periodic_update_check"
        private const val IMMEDIATE_WORK_NAME = "lowkey_immediate_update_check"

        fun postUpdateNotification(context: Context, info: AppUpdateInfo): Boolean {
            ensureNotificationChannel(context)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return false
            }

            val tapIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_UPDATE_DIALOG, true)
                putExtra(EXTRA_UPDATE_TAG, info.tagName)
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                UPDATE_NOTIFICATION_ID,
                tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("LowKey Music ${info.tagName} Available")
                .setContentText("Tap to view changelog and download the latest update.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            return runCatching {
                NotificationManagerCompat.from(context).notify(UPDATE_NOTIFICATION_ID, notification)
                true
            }.getOrDefault(false)
        }

        fun ensureNotificationChannel(context: Context) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_updates),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Notifications when a new LowKey Music release is available on GitHub"
                }
                manager.createNotificationChannel(channel)
            }
        }

        fun schedulePeriodicCheck(context: Context) {
            ensureNotificationChannel(context)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val workRequest = PeriodicWorkRequestBuilder<UpdateCheckWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                workRequest
            )
        }

        fun triggerImmediateCheck(context: Context) {
            ensureNotificationChannel(context)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<UpdateCheckWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
