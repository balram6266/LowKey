package com.lowkey.music.data.remote.update

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.lowkey.music.BuildConfig
import com.lowkey.music.R
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

data class AppUpdateInfo(
    val versionName: String,
    val tagName: String,
    val title: String,
    val releaseNotes: String,
    val apkDownloadUrl: String?,
    val apkName: String,
    val apkSizeBytes: Long,
    val htmlUrl: String
) {
    val hasApkAsset: Boolean get() = !apkDownloadUrl.isNullOrBlank()
}

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class UpToDate(val currentVersion: String) : AppUpdateState
    data class Available(val info: AppUpdateInfo) : AppUpdateState
    data class Downloading(
        val info: AppUpdateInfo,
        val progress: Float,
        val downloadedBytes: Long = 0L,
        val totalBytes: Long = 0L,
        val speedBytesPerSec: Long = 0L
    ) : AppUpdateState
    data class ReadyToInstall(val info: AppUpdateInfo, val apkFile: File) : AppUpdateState
    data class Error(
        val message: String,
        val fallbackUrl: String? = null,
        val retryInfo: AppUpdateInfo? = null
    ) : AppUpdateState
}

@Singleton
class AppUpdateManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val preferencesRepository: UserPreferencesRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private val downloadClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val _whatsNewNotes = MutableStateFlow<String?>(null)
    val whatsNewNotes: StateFlow<String?> = _whatsNewNotes.asStateFlow()

    private var hasAutoChecked = false
    private var lastCheckTimeMs = 0L
    private var hasCheckedWhatsNew = false
    private var downloadJob: Job? = null

    fun checkOnResume() {
        val now = System.currentTimeMillis()
        if (hasAutoChecked && (now - lastCheckTimeMs) < RESUME_CHECK_INTERVAL_MS) return
        checkForUpdate(manual = false, ignoreDismissed = false, forceRecheck = hasAutoChecked)
    }

    fun checkWhatsNewOnLaunch() {
        if (hasCheckedWhatsNew) return
        hasCheckedWhatsNew = true
        scope.launch {
            val lastSeenCode = runCatching { preferencesRepository.lastSeenVersionCode.first() }.getOrDefault(0)
            if (BuildConfig.VERSION_CODE > lastSeenCode) {
                val remoteBody = runCatching {
                    fetchReleaseNotesForTag("v${BuildConfig.VERSION_NAME}")
                }.getOrNull()?.takeIf { it.isNotBlank() }
                _whatsNewNotes.value = remoteBody ?: DEFAULT_WHATS_NEW_NOTES
            }
        }
    }

    fun acknowledgeWhatsNew() {
        _whatsNewNotes.value = null
        scope.launch {
            preferencesRepository.setLastSeenVersionCode(BuildConfig.VERSION_CODE)
        }
    }

    fun checkForUpdate(
        manual: Boolean = false,
        ignoreDismissed: Boolean = false,
        forceRecheck: Boolean = false
    ) {
        if (!manual && !ignoreDismissed && !forceRecheck && hasAutoChecked) return
        if (!manual && !ignoreDismissed) hasAutoChecked = true
        if (_state.value is AppUpdateState.Downloading || _state.value is AppUpdateState.Checking) return
        lastCheckTimeMs = System.currentTimeMillis()

        scope.launch {
            if (manual || ignoreDismissed) {
                _state.value = AppUpdateState.Checking
            }
            val result = runCatching { fetchLatestRelease() }
            result.onSuccess { latest ->
                if (latest != null && isNewerVersion(latest.versionName, BuildConfig.VERSION_NAME)) {
                    val lastNotified = runCatching { preferencesRepository.notifiedUpdateTag.first() }.getOrNull()
                    val lastNotifiedAt = runCatching { preferencesRepository.notifiedUpdateAtMs.first() }.getOrDefault(0L)
                    val now = System.currentTimeMillis()
                    if (manual || lastNotified != latest.tagName || (now - lastNotifiedAt) >= 24L * 60L * 60L * 1000L) {
                        if (UpdateCheckWorker.postUpdateNotification(context, latest)) {
                            preferencesRepository.setNotifiedUpdateTag(latest.tagName, now)
                        }
                    }
                    val dismissed = if (!manual && !ignoreDismissed) {
                        runCatching { preferencesRepository.dismissedUpdateVersion.first() }.getOrNull()
                    } else null
                    if (dismissed == latest.tagName || dismissed == latest.versionName) {
                        _state.value = AppUpdateState.Idle
                    } else {
                        _state.value = AppUpdateState.Available(latest)
                    }
                } else {
                    cleanupCachedApks()
                    _state.value = if (manual || ignoreDismissed) {
                        AppUpdateState.UpToDate(BuildConfig.VERSION_NAME)
                    } else {
                        AppUpdateState.Idle
                    }
                }
            }.onFailure { err ->
                _state.value = if (manual || ignoreDismissed) {
                    AppUpdateState.Error(
                        message = err.localizedMessage ?: "Unable to check GitHub Releases right now.",
                        fallbackUrl = RELEASES_PAGE_URL
                    )
                } else {
                    AppUpdateState.Idle
                }
            }
        }
    }

    suspend fun fetchLatestReleaseForWorker(): AppUpdateInfo? = withContext(Dispatchers.IO) {
        fetchLatestRelease()
    }

    fun dismissForLater(info: AppUpdateInfo) {
        scope.launch {
            preferencesRepository.setDismissedUpdateVersion(info.tagName)
        }
        _state.value = AppUpdateState.Idle
    }

    fun startUpdateDownload(info: AppUpdateInfo) {
        val apkUrl = info.apkDownloadUrl
        if (apkUrl.isNullOrBlank()) {
            openUrlInBrowser(info.htmlUrl.ifBlank { RELEASES_PAGE_URL })
            _state.value = AppUpdateState.Idle
            return
        }

        downloadJob?.cancel()
        downloadJob = scope.launch {
            _state.value = AppUpdateState.Downloading(info, 0f, 0L, info.apkSizeBytes, 0L)
            postProgressNotification(info, 0, indeterminate = true, speedBytesPerSec = 0L)

            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wakeLock = runCatching {
                pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LowKey:UpdateDownload")?.apply {
                    acquire(10 * 60 * 1000L)
                }
            }.getOrNull()

            try {
                val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
                val safeName = info.apkName.ifBlank { "LowKey-Music-v${info.versionName}.apk" }
                val targetFile = File(updatesDir, safeName)
                val tempFile = File(updatesDir, "$safeName.part")

                if (isValidApkFile(targetFile) && (info.apkSizeBytes <= 0L || targetFile.length() == info.apkSizeBytes)) {
                    cancelProgressNotification()
                    _state.value = AppUpdateState.ReadyToInstall(info, targetFile)
                    withContext(Dispatchers.Main) { installApk(targetFile) }
                    return@launch
                }

                val probe = probeApkEndpoint(apkUrl, info.apkSizeBytes)
                val effectiveUrl = probe.finalUrl
                val totalBytes = probe.totalBytes

                val downloadedOk = if (probe.supportsRanges && totalBytes > 512L * 1024L) {
                    downloadAcceleratedApk(
                        info = info,
                        url = effectiveUrl,
                        totalBytes = totalBytes,
                        tempFile = tempFile
                    )
                } else {
                    false
                }

                if (!downloadedOk) {
                    downloadResumableSingleStream(
                        info = info,
                        primaryUrl = effectiveUrl,
                        canonicalUrl = apkUrl,
                        knownTotalBytes = totalBytes,
                        tempFile = tempFile,
                        supportsRanges = probe.supportsRanges
                    )
                }

                if (targetFile.exists()) targetFile.delete()
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }

                if (!isValidApkFile(targetFile)) {
                    runCatching { targetFile.delete() }
                    throw IllegalStateException("Downloaded APK failed integrity verification.")
                }

                cancelProgressNotification()
                _state.value = AppUpdateState.ReadyToInstall(info, targetFile)
                withContext(Dispatchers.Main) {
                    installApk(targetFile)
                }
            } catch (e: CancellationException) {
                cancelProgressNotification()
                throw e
            } catch (e: Exception) {
                cancelProgressNotification()
                _state.value = AppUpdateState.Error(
                    message = e.localizedMessage ?: "Failed to download update APK.",
                    fallbackUrl = info.htmlUrl,
                    retryInfo = info
                )
            } finally {
                runCatching {
                    if (wakeLock?.isHeld == true) wakeLock.release()
                }
            }
        }
    }

    private data class ApkEndpointProbe(
        val finalUrl: String,
        val totalBytes: Long,
        val supportsRanges: Boolean
    )

    private fun probeApkEndpoint(apkUrl: String, fallbackSize: Long): ApkEndpointProbe {
        return runCatching {
            val req = Request.Builder()
                .url(apkUrl)
                .header("User-Agent", "LowKey-Music-Android/${BuildConfig.VERSION_NAME}")
                .header("Range", "bytes=0-0")
                .build()
            downloadClient.newCall(req).execute().use { resp ->
                val resolvedUrl = resp.request.url.toString().ifBlank { apkUrl }
                val acceptRanges = resp.header("Accept-Ranges").orEmpty().contains("bytes", ignoreCase = true)
                val rangeTotal = if (resp.code == 206) {
                    resp.header("Content-Range").orEmpty()
                        .substringAfter("/", "")
                        .trim()
                        .toLongOrNull()
                } else null
                val fullLen = if (resp.code == 200) {
                    resp.body?.contentLength()?.takeIf { it > 0L }
                } else null
                val total = rangeTotal ?: fullLen ?: fallbackSize
                ApkEndpointProbe(
                    finalUrl = resolvedUrl,
                    totalBytes = total,
                    supportsRanges = resp.code == 206 || acceptRanges
                )
            }
        }.getOrDefault(ApkEndpointProbe(apkUrl, fallbackSize, supportsRanges = false))
    }

    private suspend fun downloadAcceleratedApk(
        info: AppUpdateInfo,
        url: String,
        totalBytes: Long,
        tempFile: File
    ): Boolean = coroutineScope {
        val segmentCount = 6
        val chunkSize = totalBytes / segmentCount
        val segments = (0 until segmentCount).map { idx ->
            val start = idx * chunkSize
            val end = if (idx == segmentCount - 1) totalBytes - 1L else ((idx + 1) * chunkSize - 1L)
            start to end
        }

        val preAllocated = runCatching {
            if (tempFile.exists()) tempFile.delete()
            RandomAccessFile(tempFile, "rw").use { it.setLength(totalBytes) }
            true
        }.getOrDefault(false)
        if (!preAllocated) return@coroutineScope false

        val downloadedCounter = AtomicLong(0L)
        val startTimeMs = System.currentTimeMillis()
        val lastUiUpdateMs = AtomicLong(0L)
        val lastNotifiedPct = AtomicInteger(-1)

        val allOk = segments.map { (start, end) ->
            async(Dispatchers.IO) {
                downloadRangeSegmentWithRetry(
                    info = info,
                    url = url,
                    tempFile = tempFile,
                    rangeStart = start,
                    rangeEnd = end,
                    totalBytes = totalBytes,
                    downloadedCounter = downloadedCounter,
                    startTimeMs = startTimeMs,
                    lastUiUpdateMs = lastUiUpdateMs,
                    lastNotifiedPct = lastNotifiedPct
                )
            }
        }.awaitAll().all { it }

        if (allOk && tempFile.length() == totalBytes) {
            true
        } else {
            runCatching { tempFile.delete() }
            false
        }
    }

    private suspend fun downloadRangeSegmentWithRetry(
        info: AppUpdateInfo,
        url: String,
        tempFile: File,
        rangeStart: Long,
        rangeEnd: Long,
        totalBytes: Long,
        downloadedCounter: AtomicLong,
        startTimeMs: Long,
        lastUiUpdateMs: AtomicLong,
        lastNotifiedPct: AtomicInteger
    ): Boolean {
        val expectedTotal = rangeEnd - rangeStart + 1L
        var segmentWritten = 0L

        for (attempt in 0..3) {
            if (attempt > 0) {
                delay(500L * attempt)
            }
            val currentStart = rangeStart + segmentWritten
            if (currentStart > rangeEnd) return true

            val ok = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "LowKey-Music-Android/${BuildConfig.VERSION_NAME}")
                    .header("Range", "bytes=$currentStart-$rangeEnd")
                    .build()

                downloadClient.newCall(req).execute().use { resp ->
                    // Strictly require 206 Partial Content; accepting 200 here would write byte 0 at currentStart!
                    if (resp.code != 206) return@use false
                    val body = resp.body ?: return@use false
                    val buffer = ByteArray(64 * 1024)
                    RandomAccessFile(tempFile, "rw").use { raf ->
                        raf.seek(currentStart)
                        body.byteStream().use { input ->
                            while (coroutineContext.isActive) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                val remaining = expectedTotal - segmentWritten
                                if (remaining <= 0L) break
                                val toWrite = minOf(read.toLong(), remaining).toInt()
                                raf.write(buffer, 0, toWrite)
                                segmentWritten += toWrite
                                val totalDone = downloadedCounter.addAndGet(toWrite.toLong())
                                emitDownloadProgress(
                                    info = info,
                                    downloaded = totalDone,
                                    totalBytes = totalBytes,
                                    startTimeMs = startTimeMs,
                                    lastUiUpdateMs = lastUiUpdateMs,
                                    lastNotifiedPct = lastNotifiedPct
                                )
                            }
                        }
                    }
                    segmentWritten >= expectedTotal
                }
            }.getOrDefault(false)

            if (ok) return true
        }
        return false
    }

    private suspend fun downloadResumableSingleStream(
        info: AppUpdateInfo,
        primaryUrl: String,
        canonicalUrl: String,
        knownTotalBytes: Long,
        tempFile: File,
        supportsRanges: Boolean
    ) {
        if (tempFile.exists()) tempFile.delete()
        var currentUrl = primaryUrl
        var currentSupportsRanges = supportsRanges
        var downloaded = 0L
        var totalBytes = knownTotalBytes
        val startTimeMs = System.currentTimeMillis()
        val lastUiUpdateMs = AtomicLong(0L)
        val lastNotifiedPct = AtomicInteger(-1)
        var lastError: Exception? = null

        for (attempt in 0..3) {
            if (attempt > 0) delay(600L * attempt)
            try {
                val canResume = currentSupportsRanges && downloaded > 0L
                val reqBuilder = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", "LowKey-Music-Android/${BuildConfig.VERSION_NAME}")
                if (canResume) {
                    reqBuilder.header("Range", "bytes=$downloaded-")
                } else if (downloaded > 0L) {
                    downloaded = 0L
                    if (tempFile.exists()) tempFile.delete()
                }

                downloadClient.newCall(reqBuilder.build()).execute().use { response ->
                    if (response.code == 416) {
                        downloaded = 0L
                        if (tempFile.exists()) tempFile.delete()
                        throw IllegalStateException("Range offset reset required (HTTP 416).")
                    }
                    if (!response.isSuccessful) {
                        // Signed GitHub CDN redirect URLs can expire or reject direct reuse; fall back to canonical release URL
                        if (currentUrl != canonicalUrl && response.code in listOf(400, 403, 404, 410)) {
                            currentUrl = canonicalUrl
                            currentSupportsRanges = false
                            downloaded = 0L
                            if (tempFile.exists()) tempFile.delete()
                        }
                        throw IllegalStateException("Download failed (HTTP ${response.code}).")
                    }
                    val body = response.body ?: throw IllegalStateException("Empty APK response.")
                    if (response.code == 200 && downloaded > 0L) {
                        downloaded = 0L
                        if (tempFile.exists()) tempFile.delete()
                    }
                    if (totalBytes <= 0L) {
                        val len = body.contentLength()
                        if (len > 0L) totalBytes = downloaded + len
                    }
                    val buffer = ByteArray(64 * 1024)
                    body.byteStream().use { input ->
                        FileOutputStream(tempFile, canResume && response.code == 206).use { output ->
                            while (coroutineContext.isActive) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                emitDownloadProgress(
                                    info = info,
                                    downloaded = downloaded,
                                    totalBytes = totalBytes,
                                    startTimeMs = startTimeMs,
                                    lastUiUpdateMs = lastUiUpdateMs,
                                    lastNotifiedPct = lastNotifiedPct
                                )
                            }
                        }
                    }
                }
                if (totalBytes <= 0L || downloaded >= totalBytes) return
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Download timed out before completing.")
    }

    private fun emitDownloadProgress(
        info: AppUpdateInfo,
        downloaded: Long,
        totalBytes: Long,
        startTimeMs: Long,
        lastUiUpdateMs: AtomicLong,
        lastNotifiedPct: AtomicInteger
    ) {
        val now = System.currentTimeMillis()
        val prevUi = lastUiUpdateMs.get()
        val isComplete = totalBytes > 0L && downloaded >= totalBytes
        if (!isComplete && now - prevUi < 100L) return
        if (!isComplete && !lastUiUpdateMs.compareAndSet(prevUi, now)) return

        val elapsedSec = ((now - startTimeMs).coerceAtLeast(250L)) / 1000.0
        val speedBps = (downloaded / elapsedSec).toLong().coerceAtLeast(0L)
        val progress = if (totalBytes > 0L) {
            (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else 0f

        _state.value = AppUpdateState.Downloading(
            info = info,
            progress = progress,
            downloadedBytes = downloaded,
            totalBytes = totalBytes,
            speedBytesPerSec = speedBps
        )

        val pct = (progress * 100).toInt().coerceIn(0, 100)
        val prevPct = lastNotifiedPct.get()
        if ((pct != prevPct && (pct % 4 == 0 || pct == 100)) && lastNotifiedPct.compareAndSet(prevPct, pct)) {
            postProgressNotification(info, pct, indeterminate = totalBytes <= 0L, speedBytesPerSec = speedBps)
        }
    }

    fun cancelDownloadOrDismiss() {
        downloadJob?.cancel()
        downloadJob = null
        cancelProgressNotification()
        _state.value = AppUpdateState.Idle
    }

    fun installApk(apkFile: File) {
        if (!isValidApkFile(apkFile)) {
            _state.value = AppUpdateState.Error("Update file is missing or invalid. Please download again.", RELEASES_PAGE_URL)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(settingsIntent) }
            return
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(installIntent)
        }.onFailure { err ->
            _state.value = AppUpdateState.Error(
                message = err.localizedMessage ?: "Could not open package installer.",
                fallbackUrl = RELEASES_PAGE_URL
            )
        }
    }

    private fun openUrlInBrowser(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }

    private fun isValidApkFile(file: File): Boolean {
        if (!file.exists() || file.length() < 100_000L) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val b0 = raf.read()
                val b1 = raf.read()
                b0 == 0x50 && b1 == 0x4B // 'PK' ZIP/APK magic bytes
            }
        }.getOrDefault(false)
    }

    private fun postProgressNotification(
        info: AppUpdateInfo,
        progressPct: Int,
        indeterminate: Boolean,
        speedBytesPerSec: Long = 0L
    ) {
        UpdateCheckWorker.ensureNotificationChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val speedText = formatTransferSpeed(speedBytesPerSec)
        val statusText = when {
            indeterminate -> "Connecting to release server…"
            speedText.isNotBlank() -> "$progressPct% • $speedText"
            else -> "$progressPct% complete"
        }
        val builder = NotificationCompat.Builder(context, UpdateCheckWorker.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_update_notification)
            .setContentTitle("Downloading LowKey ${info.tagName}")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progressPct, indeterminate)

        runCatching {
            NotificationManagerCompat.from(context).notify(DOWNLOAD_NOTIFICATION_ID, builder.build())
        }
    }

    private fun formatTransferSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        return if (bytesPerSec >= 1024L * 1024L) {
            String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
        } else {
            String.format(Locale.US, "%d KB/s", (bytesPerSec / 1024L).coerceAtLeast(1L))
        }
    }

    private fun cancelProgressNotification() {
        runCatching {
            NotificationManagerCompat.from(context).cancel(DOWNLOAD_NOTIFICATION_ID)
        }
    }

    private fun fetchLatestRelease(): AppUpdateInfo? {
        val request = Request.Builder()
            .url(LATEST_RELEASE_API_URL)
            .header("Accept", "application/vnd.github+json")
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "LowKey-Music-Android/${BuildConfig.VERSION_NAME}")
            .build()

        val apiResult = runCatching {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val raw = response.body?.string() ?: return@use null
                val root = json.parseToJsonElement(raw).jsonObject
                val tagName = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val cleanVersion = tagName.removePrefix("v").removePrefix("V").trim()
                if (cleanVersion.isBlank()) return@use null

                val title = root["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .ifBlank { "LowKey Music v$cleanVersion" }
                val body = root["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .ifBlank { RELEASES_PAGE_URL }

                val assets = root["assets"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject }
                val apkAsset = assets.firstOrNull { asset ->
                    val name = asset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    name.endsWith(".apk", ignoreCase = true)
                }

                val apkUrl = apkAsset?.get("browser_download_url")?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotBlank() }
                val apkName = apkAsset?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .ifBlank { "LowKey-Music-v$cleanVersion.apk" }
                val apkSize = apkAsset?.get("size")?.jsonPrimitive?.longOrNull ?: 0L

                AppUpdateInfo(
                    versionName = cleanVersion,
                    tagName = tagName,
                    title = title,
                    releaseNotes = body,
                    apkDownloadUrl = apkUrl,
                    apkName = apkName,
                    apkSizeBytes = apkSize,
                    htmlUrl = htmlUrl
                )
            }
        }.getOrNull()

        return apiResult ?: fetchLatestReleaseViaWebFallback()
    }

    /**
     * Unauthenticated GitHub API fallback via web redirect + expanded_assets HTML,
     * immune to the 60 req/hr shared-IP GitHub REST API rate limit.
     */
    private fun fetchLatestReleaseViaWebFallback(): AppUpdateInfo? {
        val latestReq = Request.Builder()
            .url("https://github.com/${BuildConfig.GITHUB_REPO}/releases/latest")
            .header("Cache-Control", "no-cache")
            .header("User-Agent", "LowKey-Music-Android/${BuildConfig.VERSION_NAME}")
            .build()
        val tagName = okHttpClient.newCall(latestReq).execute().use { resp ->
            val finalUrl = resp.request.url.toString()
            Regex("""/releases/tag/([^/?#]+)""").find(finalUrl)?.groupValues?.getOrNull(1)?.trim()
        } ?: return null

        val cleanVersion = tagName.removePrefix("v").removePrefix("V").trim()
        if (cleanVersion.isBlank()) return null

        val assetsUrl = "https://github.com/${BuildConfig.GITHUB_REPO}/releases/expanded_assets/$tagName"
        val assetsReq = Request.Builder()
            .url(assetsUrl)
            .header("User-Agent", "LowKey-Music-Android/${BuildConfig.VERSION_NAME}")
            .build()
        val apkHref = runCatching {
            okHttpClient.newCall(assetsReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val html = resp.body?.string().orEmpty()
                Regex("""href="([^"]+\.apk(?:\?[^"]*)?)"""").find(html)?.groupValues?.getOrNull(1)
            }
        }.getOrNull()

        val apkUrl = apkHref?.let { href ->
            if (href.startsWith("http")) href else "https://github.com$href"
        }
        val apkName = apkUrl?.substringAfterLast("/")?.takeIf { it.endsWith(".apk", true) }
            ?: "LowKey-Music-v$cleanVersion.apk"

        return AppUpdateInfo(
            versionName = cleanVersion,
            tagName = tagName,
            title = "LowKey Music $tagName",
            releaseNotes = "Update $tagName is available on GitHub Releases.",
            apkDownloadUrl = apkUrl,
            apkName = apkName,
            apkSizeBytes = 0L,
            htmlUrl = "https://github.com/${BuildConfig.GITHUB_REPO}/releases/tag/$tagName"
        )
    }

    private fun fetchReleaseNotesForTag(tag: String): String? {
        val request = Request.Builder()
            .url("$TAG_RELEASE_API_URL_PREFIX$tag")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "LowKey-Music-Android/${BuildConfig.VERSION_NAME}")
            .build()

        return okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val raw = response.body?.string() ?: return@use null
            val root = json.parseToJsonElement(raw).jsonObject
            root["body"]?.jsonPrimitive?.contentOrNull?.trim()
        }
    }

    private fun cleanupCachedApks() {
        runCatching {
            val dir = File(context.cacheDir, "updates")
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    companion object {
        private const val DOWNLOAD_NOTIFICATION_ID = 7042
        private const val RESUME_CHECK_INTERVAL_MS = 30L * 60L * 1000L
        val RELEASES_PAGE_URL = "https://github.com/${BuildConfig.GITHUB_REPO}/releases"
        private val LATEST_RELEASE_API_URL = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest"
        private val TAG_RELEASE_API_URL_PREFIX = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/tags/"

        private val DEFAULT_WHATS_NEW_NOTES = """
            ### Highlights in v${BuildConfig.VERSION_NAME}
            - Instant Song Loading: hedged multi-client InnerTube resolver (IOS, Android, VR 1.62 & VisionOS) with client health cooldowns, tight timeouts, and disk-first SimpleCache hits.
            - Nonstop Auto-Play & Background Radio: Infinite Radio now runs directly inside the playback service with relaxed dedup fallback, decoder fallback, network-switch cache refresh, and smart HTTP 403/error recovery so music never stops mid-queue or screen-off.
            - Spotify / Apple Music UI Polish: live Up Next Queue tab in Now Playing, animated equalizer bars, smooth artwork & play/pause transitions, shimmer loading skeletons, lighter 120Hz lyrics blur, and one-tap Retry on playback errors.
            - Smart Update Notifications: automatic foreground resume checks and in-app update badge in Profile → About.
        """.trimIndent()

        fun isNewerVersion(remote: String, current: String): Boolean {
            val rParts = remote.substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
            val cParts = current.substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(rParts.size, cParts.size)
            for (i in 0 until maxLen) {
                val r = rParts.getOrElse(i) { 0 }
                val c = cParts.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }
    }
}
