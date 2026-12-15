package com.lowkey.music.data.repository

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.lowkey.music.data.local.db.LowKeyDao
import com.lowkey.music.data.local.db.TrackEntity
import com.lowkey.music.domain.model.DownloadProgress
import com.lowkey.music.domain.model.DownloadStatus
import com.lowkey.music.domain.model.Track
import com.lowkey.music.player.service.StreamResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class TrackDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val streamResolver: StreamResolver,
    private val lowKeyDao: LowKeyDao,
    private val okHttpClient: OkHttpClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadProgress>> = _downloads.asStateFlow()

    val downloadedTrackIds: StateFlow<Set<String>> = lowKeyDao.observeDownloadedTracks()
        .map { list -> list.map { it.id }.toSet() }
        .stateIn(scope, SharingStarted.Eagerly, emptySet())

    init {
        scope.launch {
            lowKeyDao.observeDownloadedTracks().collect { tracks ->
                val persistedIds = tracks.map { it.id }.toSet()
                _downloads.update { current ->
                    val next = current.toMutableMap()
                    persistedIds.forEach { id ->
                        if (next[id]?.status != DownloadStatus.DOWNLOADING) {
                            next[id] = DownloadProgress(id, 1f, DownloadStatus.COMPLETED)
                        }
                    }
                    next.entries.removeAll { (id, prog) ->
                        prog.status == DownloadStatus.COMPLETED && id !in persistedIds
                    }
                    next
                }
            }
        }
    }

    private val appFallbackMusicDir: File
        get() {
            val extDir = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
            val base = extDir ?: context.filesDir
            return File(base, APP_FOLDER_NAME).apply { mkdirs() }
        }

    fun needsLegacyWritePermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
    }

    fun startDownload(track: Track) {
        val current = _downloads.value[track.id]
        if (current?.status == DownloadStatus.DOWNLOADING) return

        updateState(track.id, 0f, DownloadStatus.DOWNLOADING)
        scope.launch {
            val ok = runCatching { downloadInternal(track) }.getOrDefault(false)
            if (!ok) {
                updateState(track.id, 0f, DownloadStatus.FAILED)
            }
        }
    }

    fun deleteDownloadAsync(trackId: String) {
        scope.launch {
            deleteDownload(trackId)
        }
    }

    suspend fun deleteDownload(trackId: String) = withContext(Dispatchers.IO) {
        runCatching {
            val existing = lowKeyDao.getTrackById(trackId)
            existing?.contentUri?.let { deletePhysicalFile(it) }
            existing?.localFilePath?.let { path ->
                if (path != existing.contentUri) deletePhysicalFile(path)
            }
            // Clean up any fallback files stored by ID
            listOf("webm", "m4a").forEach { ext ->
                File(File(context.filesDir, "downloads"), "$trackId.$ext").takeIf { it.exists() }?.delete()
            }
            lowKeyDao.setDownloaded(trackId, false, null, null)
        }
        _downloads.update { it - trackId }
    }

    suspend fun deleteAllDownloads() = withContext(Dispatchers.IO) {
        val all = runCatching { lowKeyDao.observeDownloadedTracks().first() }.getOrDefault(emptyList())
        all.forEach { track ->
            track.contentUri?.let { deletePhysicalFile(it) }
            track.localFilePath?.let { path ->
                if (path != track.contentUri) deletePhysicalFile(path)
            }
            lowKeyDao.setDownloaded(track.id, false, null, null)
        }
        _downloads.update { current ->
            current.filterValues { it.status == DownloadStatus.DOWNLOADING }
        }
    }

    private fun deletePhysicalFile(path: String) {
        runCatching {
            if (path.startsWith("content://")) {
                context.contentResolver.delete(Uri.parse(path), null, null)
            } else {
                File(path).takeIf { it.exists() }?.delete()
            }
        }
    }

    suspend fun getDownloadedStorageBytesAsync(): Long = withContext(Dispatchers.IO) {
        runCatching {
            val downloaded = lowKeyDao.observeDownloadedTracks().first()
            var total = 0L
            downloaded.forEach { track ->
                val target = track.contentUri ?: track.localFilePath ?: return@forEach
                total += runCatching {
                    if (target.startsWith("content://")) {
                        context.contentResolver.openAssetFileDescriptor(Uri.parse(target), "r")?.use {
                            it.length.coerceAtLeast(0L)
                        } ?: 0L
                    } else {
                        File(target).takeIf { it.exists() }?.length() ?: 0L
                    }
                }.getOrDefault(0L)
            }
            total
        }.getOrDefault(0L)
    }

    suspend fun getAvailableDeviceStorageBytesAsync(): Long = withContext(Dispatchers.IO) {
        runCatching {
            val path = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)?.path
                ?: Environment.getDataDirectory().path
            StatFs(path).availableBytes.coerceAtLeast(0L)
        }.getOrDefault(0L)
    }

    private data class SavedAudioResult(
        val contentUri: String?,
        val localFilePath: String?,
        val durationMs: Long
    )

    private suspend fun downloadInternal(track: Track): Boolean = withContext(Dispatchers.IO) {
        val stream = runCatching { streamResolver.resolveStream(track.id) }.getOrNull() ?: return@withContext false
        val isWebm = stream.mimeType.contains("webm", true)
        val ext = if (isWebm) "webm" else "m4a"
        val mime = if (isWebm) "audio/webm" else "audio/mp4"
        val safeTitle = track.title.replace(Regex("""[^A-Za-z0-9._ -]"""), "_").trim().ifBlank { "track" }.take(40)
        val fileName = "${safeTitle}_${track.id}.$ext"

        val request = Request.Builder()
            .url(stream.url)
            .addHeader("User-Agent", "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14)")
            .build()

        // 1. Download to cache staging file first so we can probe duration and embed metadata + cover art cleanly
        val stagingDir = File(context.cacheDir, "dl_staging").apply { mkdirs() }
        val stagedFile = File(stagingDir, "${track.id}_${System.currentTimeMillis()}.$ext")

        val downloadedOk = downloadStreamToFile(track.id, request, stagedFile)
        if (!downloadedOk || !stagedFile.exists() || stagedFile.length() <= 0L) {
            runCatching { stagedFile.delete() }
            return@withContext false
        }

        val resolvedDurationMs = track.durationMs.takeIf { it > 0L }
            ?: AudioMetadataTagger.probeDurationMs(stagedFile)

        if (!isWebm) {
            val coverBytes = AudioMetadataTagger.fetchArtworkBytes(okHttpClient, track.artworkUrl)
            AudioMetadataTagger.embedMp4Metadata(
                file = stagedFile,
                title = track.title,
                artist = track.artist,
                album = track.album ?: "LowKey Music",
                genre = track.genre,
                coverArtBytes = coverBytes
            )
        }

        val savedResult: SavedAudioResult? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToPublicMediaStore(
                    track = track,
                    stagedFile = stagedFile,
                    fileName = fileName,
                    mimeType = mime,
                    durationMs = resolvedDurationMs
                )
            } else {
                saveLegacyPublicOrFallback(
                    stagedFile = stagedFile,
                    fileName = fileName,
                    mimeType = mime,
                    durationMs = resolvedDurationMs
                )
            }
        } finally {
            runCatching { stagedFile.delete() }
        }

        if (savedResult != null && (!savedResult.contentUri.isNullOrBlank() || !savedResult.localFilePath.isNullOrBlank())) {
            val effectivePath = savedResult.localFilePath ?: savedResult.contentUri
            val existing = lowKeyDao.getTrackById(track.id)
            if (existing == null) {
                lowKeyDao.upsertTrack(
                    TrackEntity.fromDomain(
                        track.copy(
                            durationMs = savedResult.durationMs.takeIf { it > 0L } ?: track.durationMs,
                            isDownloaded = true,
                            localFilePath = effectivePath,
                            contentUri = savedResult.contentUri,
                            audioQualityBadge = stream.codecLabel
                        )
                    )
                )
            } else {
                lowKeyDao.setDownloaded(
                    trackId = track.id,
                    downloaded = true,
                    localPath = effectivePath,
                    contentUri = savedResult.contentUri,
                    durationMs = savedResult.durationMs,
                    genre = track.genre
                )
            }
            updateState(track.id, 1f, DownloadStatus.COMPLETED)
            true
        } else {
            false
        }
    }

    private fun downloadStreamToFile(trackId: String, request: Request, targetFile: File): Boolean {
        return runCatching {
            okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val body = resp.body ?: return@use false
                val totalBytes = body.contentLength()
                var bytesCopied = 0L
                val buffer = ByteArray(16 * 1024)

                body.byteStream().use { input ->
                    targetFile.outputStream().use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            bytesCopied += read
                            if (totalBytes > 0L) {
                                // Reserve final 5% for metadata embedding & MediaStore commit
                                updateState(trackId, (bytesCopied.toFloat() / totalBytes * 0.94f).coerceIn(0f, 0.94f), DownloadStatus.DOWNLOADING)
                            }
                        }
                    }
                }
                bytesCopied > 0L
            }
        }.getOrDefault(false)
    }

    private fun saveToPublicMediaStore(
        track: Track,
        stagedFile: File,
        fileName: String,
        mimeType: String,
        durationMs: Long
    ): SavedAudioResult? {
        val resolver = context.contentResolver
        val uniqueName = "${System.currentTimeMillis() % 100000}_$fileName"
        val relativePath = "${Environment.DIRECTORY_MUSIC}/$APP_FOLDER_NAME"
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, uniqueName)
            put(MediaStore.Audio.Media.TITLE, track.title)
            put(MediaStore.Audio.Media.ARTIST, track.artist)
            put(MediaStore.Audio.Media.ALBUM, track.album ?: "LowKey Music")
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            if (durationMs > 0L) {
                put(MediaStore.Audio.Media.DURATION, durationMs)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !track.genre.isNullOrBlank()) {
                put(MediaStore.Audio.Media.GENRE, track.genre)
            }
            put(MediaStore.Audio.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }

        val itemUri = runCatching {
            resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return null

        val copied = runCatching {
            stagedFile.inputStream().use { input ->
                resolver.openOutputStream(itemUri)?.use { output ->
                    input.copyTo(output, bufferSize = 16 * 1024)
                } ?: return@use false
            }
            true
        }.getOrDefault(false)

        if (!copied) {
            runCatching { resolver.delete(itemUri, null, null) }
            return null
        }

        runCatching {
            val readyValues = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            resolver.update(itemUri, readyValues, null, null)
        }

        val resolvedDataPath = runCatching {
            resolver.query(itemUri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "$APP_FOLDER_NAME/$uniqueName"
        ).absolutePath

        return SavedAudioResult(
            contentUri = itemUri.toString(),
            localFilePath = resolvedDataPath,
            durationMs = durationMs
        )
    }

    @Suppress("DEPRECATION")
    private suspend fun saveLegacyPublicOrFallback(
        stagedFile: File,
        fileName: String,
        mimeType: String,
        durationMs: Long
    ): SavedAudioResult? {
        val canWritePublic = !needsLegacyWritePermission()
        val destDir = if (canWritePublic) {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), APP_FOLDER_NAME)
                .apply { mkdirs() }
        } else {
            appFallbackMusicDir
        }

        val finalFile = File(destDir, fileName)
        val copied = runCatching {
            stagedFile.copyTo(finalFile, overwrite = true)
            finalFile.exists() && finalFile.length() > 0L
        }.getOrDefault(false)

        if (!copied) return null

        val scannedUri = if (canWritePublic) {
            scanFileSuspending(finalFile.absolutePath, mimeType)
        } else {
            null
        }

        return SavedAudioResult(
            contentUri = scannedUri?.toString(),
            localFilePath = finalFile.absolutePath,
            durationMs = durationMs
        )
    }

    private suspend fun scanFileSuspending(path: String, mimeType: String): Uri? =
        suspendCancellableCoroutine { cont ->
            MediaScannerConnection.scanFile(
                context,
                arrayOf(path),
                arrayOf(mimeType)
            ) { _, uri ->
                if (cont.isActive) cont.resume(uri)
            }
        }

    private fun updateState(trackId: String, progress: Float, status: DownloadStatus) {
        _downloads.update { current ->
            current + (trackId to DownloadProgress(trackId, progress, status))
        }
    }

    companion object {
        const val APP_FOLDER_NAME = "LowKey"

        fun formatBytes(bytes: Long): String {
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) "%.1f GB".format(gb)
            else "%.1f MB".format(bytes / (1024.0 * 1024.0))
        }
    }
}
