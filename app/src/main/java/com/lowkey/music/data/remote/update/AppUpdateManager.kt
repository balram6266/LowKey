package com.lowkey.music.data.remote.update

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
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
import javax.inject.Inject
import javax.inject.Singleton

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
    data class Downloading(val info: AppUpdateInfo, val progress: Float) : AppUpdateState
    data class ReadyToInstall(val info: AppUpdateInfo, val apkFile: File) : AppUpdateState
    data class Error(val message: String, val fallbackUrl: String? = null) : AppUpdateState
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

    private val _whatsNewNotes = MutableStateFlow<String?>(null)
    val whatsNewNotes: StateFlow<String?> = _whatsNewNotes.asStateFlow()

    private var hasAutoChecked = false
    private var hasCheckedWhatsNew = false
    private var downloadJob: Job? = null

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

    fun checkForUpdate(manual: Boolean = false, ignoreDismissed: Boolean = false) {
        if (!manual && !ignoreDismissed && hasAutoChecked) return
        if (!manual && !ignoreDismissed) hasAutoChecked = true
        if (_state.value is AppUpdateState.Downloading || _state.value is AppUpdateState.Checking) return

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
                    if (lastNotified != latest.tagName || (now - lastNotifiedAt) >= 24L * 60L * 60L * 1000L) {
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
            _state.value = AppUpdateState.Downloading(info, 0f)
            postProgressNotification(info, 0, indeterminate = true)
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

                val request = Request.Builder()
                    .url(apkUrl)
                    .header("User-Agent", "LowKey-Music-Android/${BuildConfig.VERSION_NAME}")
                    .build()

                okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("Download failed (HTTP ${response.code}).")
                    }
                    val body = response.body ?: throw IllegalStateException("Empty APK response.")
                    val totalBytes = body.contentLength().takeIf { it > 0L } ?: info.apkSizeBytes
                    val buffer = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var lastNotifiedPct = -1

                    body.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                val progress = if (totalBytes > 0L) {
                                    (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else 0f
                                _state.value = AppUpdateState.Downloading(info, progress)
                                val pct = (progress * 100).toInt().coerceIn(0, 100)
                                if (pct != lastNotifiedPct && (pct % 5 == 0 || pct == 100)) {
                                    lastNotifiedPct = pct
                                    postProgressNotification(info, pct, indeterminate = totalBytes <= 0L)
                                }
                            }
                        }
                    }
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
                    fallbackUrl = info.htmlUrl
                )
            }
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

    private fun postProgressNotification(info: AppUpdateInfo, progressPct: Int, indeterminate: Boolean) {
        UpdateCheckWorker.ensureNotificationChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val builder = NotificationCompat.Builder(context, UpdateCheckWorker.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_update_notification)
            .setContentTitle("Downloading LowKey ${info.tagName}")
            .setContentText(if (indeterminate) "Downloading APK…" else "$progressPct% complete")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progressPct, indeterminate)

        runCatching {
            NotificationManagerCompat.from(context).notify(DOWNLOAD_NOTIFICATION_ID, builder.build())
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
                Regex("""href="([^"]+\.apk)"""").find(html)?.groupValues?.getOrNull(1)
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
        val RELEASES_PAGE_URL = "https://github.com/${BuildConfig.GITHUB_REPO}/releases"
        private val LATEST_RELEASE_API_URL = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest"
        private val TAG_RELEASE_API_URL_PREFIX = "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/tags/"

        private val DEFAULT_WHATS_NEW_NOTES = """
            ### Highlights in v${BuildConfig.VERSION_NAME}
            - Instant Song Playback & Auto-Recovery: fast direct stream engine with multi-client fallback, automatic 403/timeout recovery, and 350ms fast-start buffering so songs play immediately without stalling or pausing.
            - Pre-Resolved Queue & Seamless Next Song: upcoming tracks pre-resolve in the background for instant transitions and zero-gap Up Next playback.
            - Smarter Live Recommendations: taste-matched radio blends YouTube Music affinity, listening history, and artist diversity while keeping the next song ready.
            - Supersmooth 120Hz UI: zero-allocation ambient shader caching, isolated scrubber updates, and instant local-first Home feed loading.
            - Reliable Update Push Notifications: rich update notifications with changelogs, 24h reminders for older builds, and GitHub rate-limit fallback.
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
