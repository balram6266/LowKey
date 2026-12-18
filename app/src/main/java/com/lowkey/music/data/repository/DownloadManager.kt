package com.lowkey.music.data.repository

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.lowkey.music.data.local.db.LowKeyDao
import com.lowkey.music.data.local.db.TrackEntity
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import com.lowkey.music.domain.model.DownloadProgress
import com.lowkey.music.domain.model.DownloadStatus
import com.lowkey.music.domain.model.StreamSource
import com.lowkey.music.domain.model.Track
import com.lowkey.music.player.service.AudioFormatMonitor
import com.lowkey.music.player.service.StreamResolver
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume

data class ActiveDownloadItem(
    val track: Track,
    val progress: DownloadProgress
)

@Singleton
class TrackDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val streamResolver: StreamResolver,
    private val lowKeyDao: LowKeyDao,
    private val okHttpClient: OkHttpClient,
    private val preferencesRepository: UserPreferencesRepository,
    private val audioFormatMonitor: AudioFormatMonitor
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val concurrentTrackSemaphore = Semaphore(3)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val downloadClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val _downloads = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    val downloads: StateFlow<Map<String, DownloadProgress>> = _downloads.asStateFlow()

    private val _trackedTracks = MutableStateFlow<Map<String, Track>>(emptyMap())

    val activeTrackTitles: StateFlow<Map<String, String>> = combine(
        _trackedTracks,
        _downloads
    ) { tracksMap, progressMap ->
        tracksMap.filterKeys { id -> progressMap[id]?.status == DownloadStatus.DOWNLOADING }
            .mapValues { it.value.title }
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    val activeDownloadItems: StateFlow<List<ActiveDownloadItem>> = combine(
        _trackedTracks,
        _downloads
    ) { tracksMap, progressMap ->
        tracksMap.values.mapNotNull { track ->
            val prog = progressMap[track.id] ?: return@mapNotNull null
            if (prog.status == DownloadStatus.DOWNLOADING) {
                ActiveDownloadItem(track = track, progress = prog)
            } else null
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val failedDownloadItems: StateFlow<List<ActiveDownloadItem>> = combine(
        _trackedTracks,
        _downloads
    ) { tracksMap, progressMap ->
        tracksMap.values.mapNotNull { track ->
            val prog = progressMap[track.id] ?: return@mapNotNull null
            if (prog.status == DownloadStatus.FAILED) {
                ActiveDownloadItem(track = track, progress = prog)
            } else null
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val downloadedTrackIds: StateFlow<Set<String>> = lowKeyDao.observeDownloadedTracks()
        .map { list -> list.map { it.id }.toSet() }
        .stateIn(scope, SharingStarted.Eagerly, emptySet())

    init {
        cleanupStagingDir()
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

    private fun cleanupStagingDir() {
        runCatching {
            val stagingDir = File(context.cacheDir, "dl_staging")
            if (stagingDir.exists()) {
                stagingDir.listFiles()?.forEach { it.delete() }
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
        if (track.id.isBlank() || track.id.startsWith("local_ms_")) return
        val current = _downloads.value[track.id]
        if (current?.status == DownloadStatus.DOWNLOADING) return

        audioFormatMonitor.registerTrackHint(track.id, track.title, track.artist)
        _trackedTracks.update { it + (track.id to track) }
        updateState(track.id, 0f, DownloadStatus.DOWNLOADING, 0L, 0L, 0L, null)
        TrackDownloadService.start(context)

        val job = scope.launch {
            try {
                concurrentTrackSemaphore.withPermit {
                    val result = runCatching { downloadInternal(track) }
                        .getOrElse { err ->
                            if (err is CancellationException) throw err
                            DownloadAttemptOutcome.Failed(err.localizedMessage ?: "Download failed. Tap to retry.")
                        }
                    when (result) {
                        DownloadAttemptOutcome.Success -> {
                            _trackedTracks.update { it - track.id }
                        }
                        is DownloadAttemptOutcome.Failed -> {
                            updateState(
                                trackId = track.id,
                                progress = 0f,
                                status = DownloadStatus.FAILED,
                                errorMessage = result.reason
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                _downloads.update { it - track.id }
                _trackedTracks.update { it - track.id }
                throw ce
            } finally {
                activeJobs.remove(track.id)
            }
        }
        activeJobs[track.id] = job
    }

    fun cancelDownload(trackId: String) {
        activeJobs.remove(trackId)?.cancel()
        _downloads.update { it - trackId }
        _trackedTracks.update { it - trackId }
    }

    fun dismissFailedDownload(trackId: String) {
        _downloads.update { current ->
            if (current[trackId]?.status == DownloadStatus.FAILED) current - trackId else current
        }
        _trackedTracks.update { it - trackId }
    }

    fun deleteDownloadAsync(trackId: String) {
        scope.launch {
            deleteDownload(trackId)
        }
    }

    suspend fun deleteDownload(trackId: String) = withContext(Dispatchers.IO) {
        activeJobs.remove(trackId)?.cancel()
        runCatching {
            val existing = lowKeyDao.getTrackById(trackId)
            existing?.contentUri?.let { deletePhysicalFile(it) }
            existing?.localFilePath?.let { path ->
                if (path != existing.contentUri) deletePhysicalFile(path)
            }
            listOf("webm", "m4a").forEach { ext ->
                File(File(context.filesDir, "downloads"), "$trackId.$ext").takeIf { it.exists() }?.delete()
            }
            lowKeyDao.setDownloaded(trackId, false, null, null)
        }
        _downloads.update { it - trackId }
        _trackedTracks.update { it - trackId }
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

    private sealed interface DownloadAttemptOutcome {
        data object Success : DownloadAttemptOutcome
        data class Failed(val reason: String) : DownloadAttemptOutcome
    }

    private data class SavedAudioResult(
        val contentUri: String?,
        val localFilePath: String?,
        val durationMs: Long
    )

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private suspend fun downloadInternal(track: Track): DownloadAttemptOutcome = withContext(Dispatchers.IO) {
        val settings = preferencesRepository.audioSettings.first()
        if (settings.downloadWifiOnly && !isOnWifi()) {
            return@withContext DownloadAttemptOutcome.Failed("Wi-Fi Only is enabled in Download settings.")
        }

        val freeBytes = getAvailableDeviceStorageBytesAsync()
        if (freeBytes in 1L until MIN_REQUIRED_FREE_BYTES) {
            return@withContext DownloadAttemptOutcome.Failed("Low device storage. Free up space and retry.")
        }

        val coverBytesDeferred = async {
            if (settings.embedMetadataOnDownload) {
                AudioMetadataTagger.fetchArtworkBytes(downloadClient, track.artworkUrl)
            } else null
        }

        val stagingDir = File(context.cacheDir, "dl_staging").apply { mkdirs() }
        val excludedClients = LinkedHashSet<String>()
        var chosenStream: StreamSource? = null
        var stagedFile: File? = null
        var lastError = "Could not fetch playable audio stream."

        try {
            for (attempt in 0 until MAX_CLIENT_FALLBACK_ATTEMPTS) {
                if (!coroutineContext.isActive) throw CancellationException()

                val stream = runCatching {
                    streamResolver.resolveDownloadStream(track.id, excludedClients)
                }.getOrNull()
                if (stream == null) {
                    if (attempt == 0) {
                        lastError = "No downloadable audio stream found. Check connection."
                    }
                    break
                }

                val isWebm = stream.mimeType.contains("webm", true)
                val ext = if (isWebm) "webm" else "m4a"
                val candidateFile = File(stagingDir, "${track.id}_${System.currentTimeMillis()}_$attempt.$ext")
                val effectiveUa = stream.userAgent?.takeIf { it.isNotBlank() } ?: YOUTUBE_USER_AGENT

                val ok = if (settings.fastParallelDownloads) {
                    downloadAcceleratedToFile(track.id, stream.url, effectiveUa, candidateFile)
                } else {
                    downloadSingleStreamToFile(track.id, stream.url, effectiveUa, candidateFile)
                }

                if (ok && candidateFile.exists() && candidateFile.length() > MIN_VALID_AUDIO_BYTES) {
                    chosenStream = stream
                    stagedFile = candidateFile
                    break
                } else {
                    runCatching { candidateFile.delete() }
                    excludedClients += stream.sourceClient
                    streamResolver.invalidateStream(track.id, stream.sourceClient)
                    lastError = "Stream rejected (${stream.sourceClient}). Retrying…"
                }
            }

            val stream = chosenStream
            val readyFile = stagedFile
            if (stream == null || readyFile == null) {
                coverBytesDeferred.cancel()
                return@withContext DownloadAttemptOutcome.Failed(
                    if (lastError.endsWith("Retrying…")) "Download failed after fallback attempts. Tap to retry." else lastError
                )
            }

            val isWebm = stream.mimeType.contains("webm", true)
            val ext = if (isWebm) "webm" else "m4a"
            val mime = if (isWebm) "audio/webm" else "audio/mp4"
            val safeTitle = track.title.replace(Regex("""[^A-Za-z0-9._ -]"""), "_").trim().ifBlank { "track" }.take(40)
            val fileName = "${safeTitle}_${track.id}.$ext"

            val resolvedDurationMs = track.durationMs.takeIf { it > 0L }
                ?: AudioMetadataTagger.probeDurationMs(readyFile)

            if (!isWebm && settings.embedMetadataOnDownload) {
                val coverBytes = runCatching { coverBytesDeferred.await() }.getOrNull()
                AudioMetadataTagger.embedMp4Metadata(
                    file = readyFile,
                    title = track.title,
                    artist = track.artist,
                    album = track.album ?: "LowKey Music",
                    genre = track.genre,
                    coverArtBytes = coverBytes
                )
            } else {
                coverBytesDeferred.cancel()
            }

            val finalFileSize = readyFile.length()
            val savedResult: SavedAudioResult? = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    saveToPublicMediaStore(
                        track = track,
                        stagedFile = readyFile,
                        fileName = fileName,
                        mimeType = mime,
                        durationMs = resolvedDurationMs
                    ) ?: saveToAppPrivateMusicDir(
                        stagedFile = readyFile,
                        fileName = fileName,
                        durationMs = resolvedDurationMs
                    )
                } else {
                    saveLegacyPublicOrFallback(
                        stagedFile = readyFile,
                        fileName = fileName,
                        mimeType = mime,
                        durationMs = resolvedDurationMs
                    )
                }
            } finally {
                runCatching { readyFile.delete() }
            }

            if (savedResult != null && (!savedResult.contentUri.isNullOrBlank() || !savedResult.localFilePath.isNullOrBlank())) {
                val effectivePath = savedResult.localFilePath ?: savedResult.contentUri
                lowKeyDao.upsertTrackPreservingLocalState(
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
                lowKeyDao.setDownloaded(
                    trackId = track.id,
                    downloaded = true,
                    localPath = effectivePath,
                    contentUri = savedResult.contentUri,
                    durationMs = savedResult.durationMs,
                    genre = track.genre
                )
                updateState(
                    trackId = track.id,
                    progress = 1f,
                    status = DownloadStatus.COMPLETED,
                    speedBytesPerSec = 0L,
                    bytesDownloaded = finalFileSize,
                    totalBytes = finalFileSize,
                    errorMessage = null
                )
                DownloadAttemptOutcome.Success
            } else {
                DownloadAttemptOutcome.Failed("Unable to save audio file to device storage.")
            }
        } catch (ce: CancellationException) {
            coverBytesDeferred.cancel()
            stagedFile?.let { runCatching { it.delete() } }
            throw ce
        }
    }

    /**
     * Multi-connection HTTP Range downloader that bypasses single-stream CDN throttling on 5G/Wi-Fi.
     * Falls back cleanly to single-stream buffered download when range requests are unsupported or file is small.
     */
    private suspend fun downloadAcceleratedToFile(
        trackId: String,
        url: String,
        userAgent: String,
        targetFile: File
    ): Boolean = coroutineScope {
        val totalSize = probeContentLength(url, userAgent)
        if (totalSize > MIN_SEGMENTED_BYTES) {
            val segments = buildSegments(totalSize, PARALLEL_SEGMENTS)
            val preAllocated = runCatching {
                RandomAccessFile(targetFile, "rw").use { it.setLength(totalSize) }
                true
            }.getOrDefault(false)

            if (preAllocated) {
                val downloadedBytes = AtomicLong(0L)
                val startTimeMs = System.currentTimeMillis()
                val lastUiUpdateMs = AtomicLong(0L)

                val allOk = segments.map { (start, end) ->
                    async(Dispatchers.IO) {
                        downloadRangeSegment(
                            trackId = trackId,
                            url = url,
                            userAgent = userAgent,
                            targetFile = targetFile,
                            rangeStart = start,
                            rangeEnd = end,
                            totalSize = totalSize,
                            downloadedCounter = downloadedBytes,
                            startTimeMs = startTimeMs,
                            lastUiUpdateMs = lastUiUpdateMs
                        )
                    }
                }.awaitAll().all { it }

                if (allOk && targetFile.length() == totalSize) {
                    return@coroutineScope true
                }
                // Clean partial file before single-stream fallback
                runCatching { targetFile.delete() }
            }
        }

        downloadSingleStreamToFile(trackId, url, userAgent, targetFile)
    }

    private fun probeContentLength(url: String, userAgent: String): Long {
        // Check YouTube clen query parameter first (0 extra network round-trips)
        runCatching {
            Uri.parse(url).getQueryParameter("clen")?.toLongOrNull()?.takeIf { it > 0L }?.let { return it }
        }
        // Lightweight 1-byte Range probe to confirm 206 Partial Content support & exact total bytes
        return runCatching {
            val probeReq = Request.Builder()
                .url(url)
                .addHeader("User-Agent", userAgent)
                .addHeader("Range", "bytes=0-0")
                .build()
            downloadClient.newCall(probeReq).execute().use { resp ->
                if (resp.code == 206) {
                    val cr = resp.header("Content-Range").orEmpty()
                    val total = cr.substringAfter("/", "").trim().toLongOrNull()
                    if (total != null && total > 0L) return@use total
                }
                0L
            }
        }.getOrDefault(0L)
    }

    private fun buildSegments(totalBytes: Long, count: Int): List<Pair<Long, Long>> {
        val segmentCount = count.coerceIn(1, 6)
        val chunkSize = totalBytes / segmentCount
        return (0 until segmentCount).map { idx ->
            val start = idx * chunkSize
            val end = if (idx == segmentCount - 1) totalBytes - 1L else ((idx + 1) * chunkSize - 1L)
            start to end
        }
    }

    private suspend fun downloadRangeSegment(
        trackId: String,
        url: String,
        userAgent: String,
        targetFile: File,
        rangeStart: Long,
        rangeEnd: Long,
        totalSize: Long,
        downloadedCounter: AtomicLong,
        startTimeMs: Long,
        lastUiUpdateMs: AtomicLong
    ): Boolean {
        val expectedBytes = rangeEnd - rangeStart + 1L
        var segmentWritten = 0L

        for (attempt in 0..1) {
            if (!coroutineContext.isActive) throw CancellationException()
            if (attempt > 0) delay(350L)

            val currentStart = rangeStart + segmentWritten
            if (currentStart > rangeEnd) return true

            val ok = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .addHeader("User-Agent", userAgent)
                    .addHeader("Range", "bytes=$currentStart-$rangeEnd")
                    .build()
                downloadClient.newCall(req).execute().use { resp ->
                    // Strictly require 206 Partial Content; accepting 200 here would write byte 0 at rangeStart!
                    if (resp.code != 206) return@use false
                    val body = resp.body ?: return@use false
                    val buffer = ByteArray(IO_BUFFER_BYTES)

                    RandomAccessFile(targetFile, "rw").use { raf ->
                        raf.seek(currentStart)
                        body.byteStream().use { input ->
                            while (coroutineContext.isActive && segmentWritten < expectedBytes) {
                                val toRead = minOf(buffer.size.toLong(), expectedBytes - segmentWritten).toInt()
                                val read = input.read(buffer, 0, toRead)
                                if (read == -1) break
                                raf.write(buffer, 0, read)
                                segmentWritten += read
                                val totalNow = downloadedCounter.addAndGet(read.toLong())
                                maybeEmitProgress(
                                    trackId = trackId,
                                    bytesNow = totalNow,
                                    totalBytes = totalSize,
                                    startTimeMs = startTimeMs,
                                    lastUiUpdateMs = lastUiUpdateMs
                                )
                            }
                        }
                    }
                    segmentWritten >= expectedBytes
                }
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                false
            }
            if (ok) return true
        }
        return false
    }

    private suspend fun downloadSingleStreamToFile(
        trackId: String,
        url: String,
        userAgent: String,
        targetFile: File
    ): Boolean {
        val startTimeMs = System.currentTimeMillis()
        val lastUiUpdateMs = AtomicLong(0L)
        var bytesCopied = 0L
        var totalBytes = -1L

        for (attempt in 0..1) {
            if (!coroutineContext.isActive) throw CancellationException()
            if (attempt > 0) delay(400L)

            val canResume = attempt > 0 && bytesCopied > 0L
            val ok = runCatching {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .addHeader("User-Agent", userAgent)
                if (canResume) {
                    reqBuilder.addHeader("Range", "bytes=$bytesCopied-")
                } else {
                    bytesCopied = 0L
                    if (targetFile.exists()) targetFile.delete()
                }

                downloadClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val body = resp.body ?: return@use false

                    if (canResume && resp.code == 200) {
                        bytesCopied = 0L
                        if (targetFile.exists()) targetFile.delete()
                    }
                    val respLen = body.contentLength()
                    if (totalBytes <= 0L && respLen > 0L) {
                        totalBytes = bytesCopied + respLen
                    }

                    val append = canResume && resp.code == 206
                    val buffer = ByteArray(IO_BUFFER_BYTES)
                    body.byteStream().use { input ->
                        FileOutputStream(targetFile, append).buffered(IO_BUFFER_BYTES).use { output ->
                            while (coroutineContext.isActive) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                bytesCopied += read
                                if (totalBytes > 0L) {
                                    maybeEmitProgress(
                                        trackId = trackId,
                                        bytesNow = bytesCopied,
                                        totalBytes = totalBytes,
                                        startTimeMs = startTimeMs,
                                        lastUiUpdateMs = lastUiUpdateMs
                                    )
                                }
                            }
                        }
                    }
                    bytesCopied > 0L && (totalBytes <= 0L || bytesCopied >= totalBytes)
                }
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                false
            }
            if (ok) return true
        }
        return false
    }

    private fun maybeEmitProgress(
        trackId: String,
        bytesNow: Long,
        totalBytes: Long,
        startTimeMs: Long,
        lastUiUpdateMs: AtomicLong
    ) {
        val now = System.currentTimeMillis()
        val prev = lastUiUpdateMs.get()
        if (bytesNow < totalBytes && now - prev < 110L) return
        if (!lastUiUpdateMs.compareAndSet(prev, now)) return

        val elapsedSec = ((now - startTimeMs).coerceAtLeast(100L)) / 1000.0
        val speedBps = (bytesNow / elapsedSec).toLong().coerceAtLeast(0L)
        val pct = (bytesNow.toFloat() / totalBytes.toFloat() * 0.94f).coerceIn(0f, 0.94f)
        updateState(trackId, pct, DownloadStatus.DOWNLOADING, speedBps, bytesNow, totalBytes, null)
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
        val relativeMusicPath = "${Environment.DIRECTORY_MUSIC}/$APP_FOLDER_NAME"
        val audioValues = ContentValues().apply {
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
            put(MediaStore.Audio.Media.RELATIVE_PATH, relativeMusicPath)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }

        var itemUri = runCatching {
            resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, audioValues)
        }.getOrNull()
        var savedInDownloadsCollection = false

        if (itemUri != null && copyFileToContentUri(stagedFile, itemUri)) {
            markMediaStoreReady(itemUri, isDownloadsCollection = false)
        } else {
            itemUri?.let { runCatching { resolver.delete(it, null, null) } }
            itemUri = null

            // Fallback to MediaStore.Downloads if MediaStore.Audio rejects a container (e.g. WebM/Opus on OEMs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val dlValues = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, uniqueName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$APP_FOLDER_NAME")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val dlUri = runCatching {
                    resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, dlValues)
                }.getOrNull()
                if (dlUri != null && copyFileToContentUri(stagedFile, dlUri)) {
                    markMediaStoreReady(dlUri, isDownloadsCollection = true)
                    itemUri = dlUri
                    savedInDownloadsCollection = true
                } else {
                    dlUri?.let { runCatching { resolver.delete(it, null, null) } }
                }
            }
        }

        if (itemUri == null) return null

        val fallbackDir = if (savedInDownloadsCollection) {
            Environment.DIRECTORY_DOWNLOADS
        } else {
            Environment.DIRECTORY_MUSIC
        }

        val resolvedDataPath = runCatching {
            resolver.query(itemUri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: File(
            Environment.getExternalStoragePublicDirectory(fallbackDir),
            "$APP_FOLDER_NAME/$uniqueName"
        ).absolutePath

        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(resolvedDataPath), arrayOf(mimeType), null)
        }

        return SavedAudioResult(
            contentUri = itemUri.toString(),
            localFilePath = resolvedDataPath,
            durationMs = durationMs
        )
    }

    private fun copyFileToContentUri(stagedFile: File, itemUri: Uri): Boolean {
        return runCatching {
            val outStream = context.contentResolver.openOutputStream(itemUri) ?: return@runCatching false
            stagedFile.inputStream().buffered(IO_BUFFER_BYTES).use { input ->
                outStream.buffered(IO_BUFFER_BYTES).use { output ->
                    input.copyTo(output, bufferSize = IO_BUFFER_BYTES)
                }
            }
            true
        }.getOrDefault(false)
    }

    private fun markMediaStoreReady(itemUri: Uri, isDownloadsCollection: Boolean) {
        runCatching {
            val readyValues = ContentValues().apply {
                put(
                    if (isDownloadsCollection) MediaStore.Downloads.IS_PENDING
                    else MediaStore.Audio.Media.IS_PENDING,
                    0
                )
            }
            context.contentResolver.update(itemUri, readyValues, null, null)
        }
    }

    private fun saveToAppPrivateMusicDir(
        stagedFile: File,
        fileName: String,
        durationMs: Long
    ): SavedAudioResult? {
        val finalFile = File(appFallbackMusicDir, fileName)
        val copied = runCatching {
            stagedFile.copyTo(finalFile, overwrite = true)
            finalFile.exists() && finalFile.length() > 0L
        }.getOrDefault(false)
        if (!copied) return null
        return SavedAudioResult(
            contentUri = null,
            localFilePath = finalFile.absolutePath,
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

        if (!copied) {
            return if (canWritePublic) saveToAppPrivateMusicDir(stagedFile, fileName, durationMs) else null
        }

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

    private fun updateState(
        trackId: String,
        progress: Float,
        status: DownloadStatus,
        speedBytesPerSec: Long = 0L,
        bytesDownloaded: Long = 0L,
        totalBytes: Long = 0L,
        errorMessage: String? = null
    ) {
        _downloads.update { current ->
            current + (
                trackId to DownloadProgress(
                    trackId = trackId,
                    progress = progress,
                    status = status,
                    speedBytesPerSec = speedBytesPerSec,
                    bytesDownloaded = bytesDownloaded,
                    totalBytes = totalBytes,
                    errorMessage = errorMessage
                )
            )
        }
    }

    companion object {
        const val APP_FOLDER_NAME = "LowKey"
        private const val PARALLEL_SEGMENTS = 4
        private const val MAX_CLIENT_FALLBACK_ATTEMPTS = 5
        private const val MIN_SEGMENTED_BYTES = 512 * 1024L
        private const val MIN_VALID_AUDIO_BYTES = 1024L
        private const val MIN_REQUIRED_FREE_BYTES = 5L * 1024L * 1024L
        private const val IO_BUFFER_BYTES = 64 * 1024
        private const val YOUTUBE_USER_AGENT =
            "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14)"

        fun formatBytes(bytes: Long): String {
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) "%.1f GB".format(gb)
            else "%.1f MB".format(bytes / (1024.0 * 1024.0))
        }
    }
}
