package com.lowkey.music.player.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.lowkey.music.MainActivity
import com.lowkey.music.data.local.db.LowKeyDao
import com.lowkey.music.data.local.db.TrackEntity
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import com.lowkey.music.domain.model.AudioQualityTier
import com.lowkey.music.domain.model.AudioStreamFormatInfo
import com.lowkey.music.domain.model.Track
import com.lowkey.music.player.dsp.AudioEffectsController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

@AndroidEntryPoint
class LowKeyPlaybackService : MediaSessionService() {

    @Inject lateinit var okHttpClient: OkHttpClient
    @Inject lateinit var streamResolver: StreamResolver
    @Inject lateinit var radioProvider: RadioProvider
    @Inject lateinit var audioEffectsController: AudioEffectsController
    @Inject lateinit var audioFormatMonitor: AudioFormatMonitor
    @Inject lateinit var preferencesRepository: UserPreferencesRepository
    @Inject lateinit var lowKeyDao: LowKeyDao
    @Inject lateinit var simpleCache: SimpleCache

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var mediaSession: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null
    private val retryCounts = ConcurrentHashMap<String, Int>()
    private var consecutiveFailedTracks: Int = 0
    private var radioFetchJob: Job? = null
    private var activeRadioSeedId: String? = null
    private var advanceWhenRadioArrives: Boolean = false
    private val sessionPlayedIds = linkedSetOf<String>()
    private val sessionPlayedKeys = linkedSetOf<String>()

    @Volatile
    private var infiniteRadioEnabled: Boolean = true

    override fun onCreate() {
        super.onCreate()
        val player = buildExoPlayer()
        exoPlayer = player

        val launchIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(launchIntent)
            .build()

        observePreferences(player)
        observeRadioRequests(player)
    }

    private fun observeRadioRequests(player: ExoPlayer) {
        serviceScope.launch {
            audioFormatMonitor.radioRequests.collect { req ->
                if (audioFormatMonitor.isJamGuestMode) return@collect
                if (req.force) {
                    advanceWhenRadioArrives = req.advanceWhenReady
                }
                ensureRadioQueueFilled(
                    player = player,
                    seedTrack = req.seedTrack,
                    force = req.force,
                    advanceWhenReady = req.advanceWhenReady
                )
            }
        }
    }

    private fun buildExoPlayer(): ExoPlayer {
        val okHttpFactory = OkHttpDataSource.Factory(okHttpClient)

        val baseUpstream = DefaultDataSource.Factory(this, okHttpFactory)

        val mediaUpstream: DataSource.Factory = CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(baseUpstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        val directOrCachedFactory = DataSource.Factory {
            val localDs = baseUpstream.createDataSource()
            val cachedDs = mediaUpstream.createDataSource()
            object : DataSource {
                private var active: DataSource? = null
                override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
                    localDs.addTransferListener(transferListener)
                    cachedDs.addTransferListener(transferListener)
                }

                override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
                    val scheme = dataSpec.uri.scheme.orEmpty()
                    val target = if (scheme == "content" || scheme == "file") localDs else cachedDs
                    active = target
                    return target.open(dataSpec)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    return active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT
                }

                override fun getUri(): Uri? = active?.uri

                override fun getResponseHeaders(): Map<String, List<String>> =
                    active?.responseHeaders ?: emptyMap()

                override fun close() {
                    active?.close()
                    active = null
                }
            }
        }

        val resolvingFactory: DataSource.Factory = ResolvingDataSource.Factory(directOrCachedFactory) { dataSpec ->
            val uri = dataSpec.uri
            if (uri.scheme == SCHEME_LOWKEY && uri.host == HOST_TRACK) {
                val trackId = uri.lastPathSegment.orEmpty()
                val resolution = runBlocking(Dispatchers.IO) {
                    // 1. Check in-memory local source hint first (avoids unnecessary Room query when playing offline)
                    val hint = audioFormatMonitor.getLocalSourceHint(trackId)
                    val queryLocalUri = uri.getQueryParameter("localUri")
                    val fastLocalUri = resolvePlayableLocalUri(hint?.first ?: queryLocalUri?.takeIf { it.startsWith("content://") })
                        ?: resolvePlayableLocalUri(hint?.second ?: queryLocalUri?.takeIf { !it.startsWith("content://") })
                    val resolvedLocal = if (fastLocalUri != null) {
                        fastLocalUri to (hint?.second ?: hint?.first ?: queryLocalUri)
                    } else {
                        val dbTrack = runCatching { lowKeyDao.getTrackById(trackId) }.getOrNull()
                        val dbLocal = resolvePlayableLocalUri(dbTrack?.contentUri)
                            ?: resolvePlayableLocalUri(dbTrack?.localFilePath)
                        dbLocal to (dbTrack?.localFilePath ?: dbTrack?.contentUri)
                    }
                    val localUri = resolvedLocal.first
                    if (localUri != null) {
                        val localSource = probeLocalAudioFormat(localUri, resolvedLocal.second)
                        audioFormatMonitor.recordResolvedStream(trackId, localSource)
                        ResolvedDataTarget(localUri, isLocal = true, cacheTierKey = "OFFLINE", userAgent = null)
                    } else {
                        // 2. If full audio is already in SimpleCache for active tier, serve straight from disk with ZERO network call
                        val activeTier = audioFormatMonitor.activeQualityTier
                        val cacheKey = "lowkey_${trackId}_${activeTier.name}"
                        if (isRangeFullyCached(cacheKey, dataSpec.position)) {
                            ResolvedDataTarget(
                                uri = Uri.parse("https://cached.lowkey.local/$trackId"),
                                isLocal = false,
                                cacheTierKey = activeTier.name,
                                userAgent = DEFAULT_STREAM_UA
                            )
                        } else {
                            // 3. Fast hedged stream resolution (typically 300-800ms)
                            val stream = withTimeoutOrNull(16_000L) {
                                streamResolver.resolveStream(trackId)
                            } ?: throw IOException("Unable to resolve playable audio stream for $trackId")
                            audioFormatMonitor.recordResolvedStream(trackId, stream)
                            ResolvedDataTarget(
                                uri = Uri.parse(stream.url),
                                isLocal = false,
                                cacheTierKey = stream.qualityTier.name,
                                userAgent = stream.userAgent
                            )
                        }
                    }
                }
                val builder = dataSpec.buildUpon()
                    .setUri(resolution.uri)
                    .setKey(if (resolution.isLocal) null else "lowkey_${trackId}_${resolution.cacheTierKey}")
                if (!resolution.isLocal) {
                    builder.setHttpRequestHeaders(
                        mapOf("User-Agent" to (resolution.userAgent ?: DEFAULT_STREAM_UA))
                    )
                }
                builder.build()
            } else {
                dataSpec
            }
        }

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableAudioFloatOutput(false)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, 60_000, 250, 1_200)
            .setBackBuffer(15_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        return ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(DefaultMediaSourceFactory(resolvingFactory))
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
            .apply {
                addListener(playerListener)
                addAnalyticsListener(analyticsListener)
                if (audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                    audioEffectsController.attachToSession(audioSessionId)
                }
            }
    }

    private fun probeLocalAudioFormat(
        uri: Uri,
        localPath: String?
    ): com.lowkey.music.domain.model.StreamSource {
        val defaultMime = if (localPath.orEmpty().endsWith(".webm")) "audio/webm" else "audio/mp4"
        var mime = defaultMime
        var sampleRate = 48_000
        var bitrateKbps = 160
        val extractor = MediaExtractor()
        runCatching {
            extractor.setDataSource(this, uri, null)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val trackMime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (trackMime.startsWith("audio/")) {
                    mime = trackMime
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        bitrateKbps = (fmt.getInteger(MediaFormat.KEY_BIT_RATE) / 1000).coerceAtLeast(32)
                    }
                    break
                }
            }
        }
        runCatching { extractor.release() }
        val isOpus = mime.contains("opus", true) || mime.contains("webm", true)
        val codecTag = when {
            mime.contains("flac", true) -> "FLAC"
            mime.contains("mpeg", true) || mime.contains("mp3", true) -> "MP3"
            isOpus -> "OPUS"
            else -> "AAC"
        }
        return com.lowkey.music.domain.model.StreamSource(
            url = uri.toString(),
            mimeType = mime,
            bitrateKbps = bitrateKbps,
            sampleRateHz = sampleRate,
            codecLabel = "OFFLINE $codecTag",
            isHiRes = bitrateKbps >= 250 || mime.contains("flac", true),
            qualityTier = audioFormatMonitor.activeQualityTier
        )
    }

    private fun isOnWifi(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(network) ?: return true
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun resolvePlayableLocalUri(localPath: String?): Uri? {
        if (localPath.isNullOrBlank()) return null
        if (localPath.startsWith("content://")) {
            val parsed = Uri.parse(localPath)
            val exists = runCatching {
                contentResolver.openAssetFileDescriptor(parsed, "r")?.use { true } ?: false
            }.getOrDefault(false)
            return if (exists) parsed else null
        }
        val file = File(localPath)
        return if (file.exists() && file.length() > 0L) Uri.fromFile(file) else null
    }

    private fun isRangeFullyCached(cacheKey: String, position: Long): Boolean = runCatching {
        val totalLen = ContentMetadata.getContentLength(simpleCache.getContentMetadata(cacheKey))
        if (totalLen <= 0L || position >= totalLen) return@runCatching false
        simpleCache.isCached(cacheKey, position, (totalLen - position).coerceAtLeast(1L))
    }.getOrDefault(false)

    private fun observePreferences(player: ExoPlayer) {
        serviceScope.launch {
            var lastQualityPair: Pair<AudioQualityTier, AudioQualityTier>? = null
            preferencesRepository.audioSettings.collectLatest { settings ->
                infiniteRadioEnabled = settings.infiniteRadioEnabled
                player.skipSilenceEnabled = settings.skipSilence
                audioEffectsController.applyNormalization(settings.audioNormalization)
                audioEffectsController.applyEnhancement(settings.audioEnhancement)
                audioFormatMonitor.setEnhancementEnabled(settings.audioEnhancement)
                val activeTier = if (isOnWifi()) settings.wifiQuality else settings.mobileQuality
                audioFormatMonitor.setPreferredQualityTier(activeTier)

                val qualityPair = settings.wifiQuality to settings.mobileQuality
                if (lastQualityPair != null && lastQualityPair != qualityPair && player.mediaItemCount > 0) {
                    val activeTrackId = player.currentMediaItem?.mediaId
                    val activeResolved = audioFormatMonitor.getResolvedStream(activeTrackId)
                    val isOfflineActive = activeResolved?.codecLabel?.startsWith("OFFLINE", ignoreCase = true) == true
                    if (!isOfflineActive) {
                        // Force ExoPlayer to tear down & re-resolve the online MediaSource at exact current position
                        val idx = player.currentMediaItemIndex
                        val pos = player.currentPosition.coerceAtLeast(0L)
                        val wasPlaying = player.playWhenReady
                        if (idx in 0 until player.mediaItemCount) {
                            val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
                            player.stop()
                            player.setMediaItems(items, idx, pos)
                            player.prepare()
                            player.playWhenReady = wasPlaying
                        }
                    }
                }
                lastQualityPair = qualityPair
            }
        }
        serviceScope.launch {
            preferencesRepository.eqState.collectLatest { eqState ->
                audioEffectsController.applyEqState(eqState)
            }
        }
    }

    private data class ResolvedDataTarget(
        val uri: Uri,
        val isLocal: Boolean,
        val cacheTierKey: String,
        val userAgent: String?
    )

    private val playerListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                audioEffectsController.attachToSession(audioSessionId)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = exoPlayer ?: return
            when (playbackState) {
                Player.STATE_READY -> {
                    consecutiveFailedTracks = 0
                    val activeId = player.currentMediaItem?.mediaId
                    if (!activeId.isNullOrBlank()) {
                        retryCounts.remove(activeId)
                        val resolved = audioFormatMonitor.getResolvedStream(activeId)
                        streamResolver.reportClientSuccess(activeId, resolved?.sourceClient)
                    }
                    audioFormatMonitor.reportPlaybackError(null)
                }
                Player.STATE_ENDED -> {
                    if (!audioFormatMonitor.isJamGuestMode &&
                        infiniteRadioEnabled &&
                        player.repeatMode == Player.REPEAT_MODE_OFF
                    ) {
                        val lastItem = player.currentMediaItem
                            ?: (player.mediaItemCount - 1).takeIf { it >= 0 }?.let { player.getMediaItemAt(it) }
                        val seedTrack = lastItem?.toDomainTrack()
                        if (seedTrack != null && !seedTrack.id.startsWith("local_ms_")) {
                            ensureRadioQueueFilled(
                                player = player,
                                seedTrack = seedTrack,
                                force = true,
                                advanceWhenReady = true
                            )
                        }
                    }
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val trackId = mediaItem?.mediaId ?: return
            val title = mediaItem.mediaMetadata.title?.toString().orEmpty()
            val artist = mediaItem.mediaMetadata.artist?.toString().orEmpty()
            if (title.isNotBlank()) {
                audioFormatMonitor.registerTrackHint(trackId, title, artist)
            }
            val currentTrack = mediaItem.toDomainTrack()
            recordSessionPlayed(currentTrack)
            audioFormatMonitor.reportPlaybackError(null)
            audioFormatMonitor.onActiveTrackChanged(trackId)
            val sessionId = exoPlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
            if (sessionId != C.AUDIO_SESSION_ID_UNSET) {
                audioEffectsController.attachToSession(sessionId)
            }
            serviceScope.launch(Dispatchers.IO) {
                lowKeyDao.recordPlay(trackId)
            }

            val player = exoPlayer ?: return
            val cur = player.currentMediaItemIndex

            // Autonomous Infinite Radio continuation inside the Service so background/locked playback never stops
            if (!audioFormatMonitor.isJamGuestMode &&
                infiniteRadioEnabled &&
                !trackId.startsWith("local_ms_") &&
                cur >= 0 &&
                player.mediaItemCount - cur <= 4
            ) {
                ensureRadioQueueFilled(
                    player = player,
                    seedTrack = currentTrack,
                    force = false,
                    advanceWhenReady = false
                )
            }

            // Pre-resolve the next 3 tracks in timeline so transitions & skipNext are instantaneous
            val nextIds = buildList {
                for (offset in 1..3) {
                    val idx = cur + offset
                    if (idx in 0 until player.mediaItemCount) {
                        val item = player.getMediaItemAt(idx)
                        val nId = item.mediaId
                        if (nId.startsWith("local_ms_")) continue
                        val nTitle = item.mediaMetadata.title?.toString().orEmpty()
                        val nArtist = item.mediaMetadata.artist?.toString().orEmpty()
                        if (nTitle.isNotBlank()) {
                            audioFormatMonitor.registerTrackHint(nId, nTitle, nArtist)
                        }
                        add(nId)
                    }
                }
            }
            if (nextIds.isNotEmpty()) {
                serviceScope.launch(Dispatchers.IO) {
                    nextIds.forEach { nextId ->
                        runCatching { streamResolver.prewarmStream(nextId) }
                    }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val player = exoPlayer ?: return
            val currentItem = player.currentMediaItem ?: return
            val trackId = currentItem.mediaId
            val currentTrack = currentItem.toDomainTrack()
            val failedClient = audioFormatMonitor.getResolvedStream(trackId)?.sourceClient
            val attempts = (retryCounts[trackId] ?: 0) + 1
            val idx = player.currentMediaItemIndex.coerceAtLeast(0)
            val pos = player.currentPosition.coerceAtLeast(0L)
            val duration = player.duration.takeIf { it > 0L } ?: currentTrack.durationMs

            val isHttp403Or410 = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS &&
                (error.cause?.message?.contains("403") == true || error.cause?.message?.contains("410") == true)
            val shouldPurgeCache = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE

            serviceScope.launch {
                withContext(Dispatchers.IO) {
                    streamResolver.invalidateStream(trackId, failedClient, isHardError = isHttp403Or410)
                    if (shouldPurgeCache) {
                        AudioQualityTier.entries.forEach { tier ->
                            runCatching { simpleCache.removeResource("lowkey_${trackId}_${tier.name}") }
                        }
                        runCatching { simpleCache.removeResource("lowkey_${trackId}_DEFAULT") }
                    }
                }

                if (attempts <= 3) {
                    retryCounts[trackId] = attempts
                    val backoffMs = when (attempts) {
                        1 -> 220L
                        2 -> 550L
                        else -> 1_100L
                    }
                    delay(backoffMs)
                    if (player.currentMediaItem?.mediaId != trackId) return@launch

                    val safeSeekPos = when {
                        shouldPurgeCache -> 0L
                        pos < 4_000L -> 0L
                        duration > 0L && pos >= duration - 2_500L -> 0L
                        attempts >= 3 && !isHttp403Or410 -> 0L
                        else -> pos
                    }
                    player.seekTo(idx, safeSeekPos)
                    player.prepare()
                    player.playWhenReady = true
                } else {
                    retryCounts.remove(trackId)
                    withContext(Dispatchers.IO) {
                        streamResolver.clearFailedClients(trackId)
                    }
                    consecutiveFailedTracks++
                    if (player.currentMediaItem?.mediaId != trackId) return@launch

                    if (consecutiveFailedTracks <= 5) {
                        if (player.hasNextMediaItem()) {
                            player.seekToNextMediaItem()
                            player.prepare()
                            player.playWhenReady = true
                        } else if (!audioFormatMonitor.isJamGuestMode &&
                            infiniteRadioEnabled &&
                            !trackId.startsWith("local_ms_")
                        ) {
                            ensureRadioQueueFilled(
                                player = player,
                                seedTrack = currentTrack,
                                force = true,
                                advanceWhenReady = true
                            )
                        } else {
                            audioFormatMonitor.reportPlaybackError(
                                "Couldn't load this song. Tap Retry."
                            )
                        }
                    } else {
                        consecutiveFailedTracks = 0
                        audioFormatMonitor.reportPlaybackError(
                            "Playback paused — check your connection and tap Retry."
                        )
                    }
                }
            }
        }
    }

    private fun recordSessionPlayed(track: Track) {
        sessionPlayedIds += track.id
        sessionPlayedKeys += normalizeTrackKey(track)
        if (sessionPlayedIds.size > 200) {
            sessionPlayedIds.remove(sessionPlayedIds.first())
        }
        if (sessionPlayedKeys.size > 200) {
            sessionPlayedKeys.remove(sessionPlayedKeys.first())
        }
    }

    private fun ensureRadioQueueFilled(
        player: ExoPlayer,
        seedTrack: Track,
        force: Boolean,
        advanceWhenReady: Boolean
    ) {
        if (radioFetchJob?.isActive == true) {
            if (!force && activeRadioSeedId == seedTrack.id) return
            if (advanceWhenReady) {
                advanceWhenRadioArrives = true
            }
            if (!force) return
            radioFetchJob?.cancel()
        }
        activeRadioSeedId = seedTrack.id
        if (advanceWhenReady) advanceWhenRadioArrives = true

        radioFetchJob = serviceScope.launch {
            audioFormatMonitor.setFetchingRadio(true)
            try {
                val currentItems = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).toDomainTrack() }
                val currentIds = currentItems.map { it.id }.toSet()
                val currentKeys = currentItems.map { normalizeTrackKey(it) }.toSet()

                // Pass 1: exclude everything currently in queue + full session played history
                val strictExcludes = currentIds + seedTrack.id + sessionPlayedIds
                var rawNext = runCatching {
                    radioProvider.getTasteMatchedRadio(seedTrack, strictExcludes, bypassCache = false)
                }.getOrDefault(emptyList())

                var fresh = filterFreshTracks(rawNext, currentIds, currentKeys, sessionPlayedKeys, seedTrack.id)

                // Pass 2: if radio ran dry after a long session, relax to only the last 25 played tracks
                if (fresh.size < 4) {
                    val recentIds = sessionPlayedIds.toList().takeLast(25).toSet()
                    val recentKeys = sessionPlayedKeys.toList().takeLast(25).toSet()
                    val relaxedRaw = runCatching {
                        radioProvider.getTasteMatchedRadio(
                            seedTrack = seedTrack,
                            excludeIds = currentIds + seedTrack.id + recentIds,
                            bypassCache = fresh.isEmpty()
                        )
                    }.getOrDefault(emptyList())
                    fresh = filterFreshTracks(relaxedRaw, currentIds, currentKeys, recentKeys, seedTrack.id)
                }

                // Pass 3: absolute last resort — allow anything not literally already in the active queue window
                if (fresh.isEmpty() && rawNext.isEmpty()) {
                    val lastResort = runCatching {
                        radioProvider.getTasteMatchedRadio(seedTrack, setOf(seedTrack.id), bypassCache = true)
                    }.getOrDefault(emptyList())
                    fresh = filterFreshTracks(lastResort, setOf(seedTrack.id), emptySet(), emptySet(), seedTrack.id)
                }

                if (fresh.isNotEmpty()) {
                    // Verify user hasn't replaced the queue with an unrelated track
                    val activeId = player.currentMediaItem?.mediaId
                    val seedStillInQueue = activeId == null || activeId == seedTrack.id ||
                        (0 until player.mediaItemCount).any { player.getMediaItemAt(it).mediaId == seedTrack.id } ||
                        (force && activeRadioSeedId == seedTrack.id)
                    if (seedStillInQueue) {
                        val toAppend = fresh.take(20)
                        launch(Dispatchers.IO) {
                            lowKeyDao.upsertTracksPreservingLocalState(toAppend.map { TrackEntity.fromDomain(it) })
                            toAppend.take(3).forEach { nextTrack ->
                                audioFormatMonitor.registerTrackHint(nextTrack.id, nextTrack.title, nextTrack.artist)
                                runCatching { streamResolver.prewarmStream(nextTrack.id) }
                            }
                        }
                        val previousCount = player.mediaItemCount
                        val wasEnded = player.playbackState == Player.STATE_ENDED
                        val shouldAutoAdvance = advanceWhenRadioArrives || (wasEnded && player.playWhenReady)
                        advanceWhenRadioArrives = false

                        player.addMediaItems(toAppend.map { t ->
                            audioFormatMonitor.registerLocalSource(t.id, t.contentUri, t.localFilePath)
                            audioFormatMonitor.registerTrackHint(t.id, t.title, t.artist)
                            TrackToMediaItem(
                                id = t.id,
                                title = t.title,
                                artist = t.artist,
                                artistId = t.artistId,
                                album = t.album,
                                artworkUrl = t.artworkUrl,
                                durationMs = t.durationMs,
                                badge = t.audioQualityBadge,
                                contentUri = t.contentUri,
                                localFilePath = t.localFilePath,
                                genre = t.genre
                            )
                        })

                        if (shouldAutoAdvance && previousCount in 0 until player.mediaItemCount) {
                            player.seekTo(previousCount, 0L)
                            player.prepare()
                            player.play()
                        }
                    }
                }
            } finally {
                if (activeRadioSeedId == seedTrack.id) {
                    activeRadioSeedId = null
                    advanceWhenRadioArrives = false
                    audioFormatMonitor.setFetchingRadio(false)
                }
            }
        }
    }

    private fun filterFreshTracks(
        candidates: List<Track>,
        currentIds: Set<String>,
        currentKeys: Set<String>,
        playedKeys: Set<String>,
        seedId: String
    ): List<Track> {
        val seenIds = (currentIds + seedId).toMutableSet()
        val seenKeys = (currentKeys + playedKeys).toMutableSet()
        return candidates.filter { track ->
            val key = normalizeTrackKey(track)
            seenIds.add(track.id) && seenKeys.add(key)
        }
    }

    private fun MediaItem.toDomainTrack(): Track {
        val meta = mediaMetadata
        val extras = meta.extras
        val contentUri = extras?.getString("contentUri")
        val localFilePath = extras?.getString("localFilePath")
        return Track(
            id = mediaId,
            title = meta.title?.toString().orEmpty().ifBlank { "Unknown Title" },
            artist = meta.artist?.toString().orEmpty().ifBlank { "Unknown Artist" },
            artistId = extras?.getString("artistId"),
            album = meta.albumTitle?.toString(),
            durationMs = extras?.getLong("durationMs") ?: 0L,
            artworkUrl = meta.artworkUri?.toString(),
            isDownloaded = !contentUri.isNullOrBlank() || !localFilePath.isNullOrBlank(),
            localFilePath = localFilePath,
            contentUri = contentUri,
            genre = extras?.getString("genre"),
            audioQualityBadge = extras?.getString("badge") ?: "OPUS 251"
        )
    }

    private fun normalizeTrackKey(track: Track): String {
        val cleanTitle = track.title
            .lowercase()
            .replace(Regex("""\(.*?\)"""), "")
            .replace(Regex("""\[.*?]"""), "")
            .replace(Regex("""\b(official|video|audio|lyrics|hd|4k)\b"""), "")
            .replace(Regex("""[^a-z0-9]"""), "")
        val cleanArtist = track.artist
            .lowercase()
            .replace(" - topic", "")
            .substringBefore(",")
            .substringBefore("&")
            .replace(Regex("""[^a-z0-9]"""), "")
        return "$cleanTitle|$cleanArtist"
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
        ) {
            val activeId = exoPlayer?.currentMediaItem?.mediaId ?: audioFormatMonitor.activeTrackId
            val resolved = audioFormatMonitor.getResolvedStream(activeId)
            val sampleRate = format.sampleRate.takeIf { it > 0 } ?: resolved?.sampleRateHz ?: 48_000
            val bitrateKbps = (format.bitrate / 1000).takeIf { it > 0 } ?: resolved?.bitrateKbps ?: 160
            val mime = format.sampleMimeType ?: resolved?.mimeType.orEmpty()

            val codecName = when {
                mime.contains("opus", ignoreCase = true) -> "Opus"
                mime.contains("flac", ignoreCase = true) -> "FLAC"
                mime.contains("mp4a", ignoreCase = true) || mime == MimeTypes.AUDIO_AAC -> "AAC"
                mime.contains("vorbis", ignoreCase = true) -> "Vorbis"
                else -> "PCM"
            }

            val qualityTier = resolved?.qualityTier ?: audioFormatMonitor.activeQualityTier
            val isOffline = resolved?.codecLabel?.startsWith("OFFLINE", ignoreCase = true) == true
            val isLosslessOrHiRes = codecName == "FLAC" || sampleRate > 48_000 || bitrateKbps >= 250 ||
                qualityTier == com.lowkey.music.domain.model.AudioQualityTier.MAXIMUM
            val badgeLabel = resolved?.codecLabel ?: when {
                codecName == "FLAC" || sampleRate > 48_000 -> "HI-RES"
                bitrateKbps >= 300 -> "ULTRA ${bitrateKbps.coerceAtMost(326)}K"
                codecName == "Opus" && bitrateKbps >= 120 -> "OPUS ${bitrateKbps}K"
                codecName == "AAC" && bitrateKbps >= 200 -> "AAC ${bitrateKbps}K"
                else -> "$codecName ${bitrateKbps}K"
            }

            val khz = if (sampleRate % 1000 == 0) "${sampleRate / 1000}kHz" else "%.1fkHz".format(sampleRate / 1000f)
            val bitDepth = if (isLosslessOrHiRes) "24-BIT / " else ""
            audioFormatMonitor.updateFormat(
                AudioStreamFormatInfo(
                    badgeLabel = badgeLabel,
                    detailReadout = "$bitDepth$khz • $bitrateKbps kbps",
                    isHiRes = isLosslessOrHiRes,
                    isEnhanced = audioFormatMonitor.isEnhancedActive,
                    codec = codecName,
                    sampleRateHz = sampleRate,
                    bitrateKbps = bitrateKbps,
                    qualityTier = qualityTier,
                    isOffline = isOffline
                )
            )
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        radioFetchJob?.cancel()
        serviceScope.cancel()
        audioEffectsController.releaseEffects()
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        exoPlayer = null
        super.onDestroy()
    }

    companion object {
        const val SCHEME_LOWKEY = "lowkey"
        const val HOST_TRACK = "track"
        private const val DEFAULT_STREAM_UA =
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

        fun buildTrackUri(trackId: String, localUri: String? = null): Uri {
            val builder = Uri.parse("$SCHEME_LOWKEY://$HOST_TRACK/$trackId").buildUpon()
            if (!localUri.isNullOrBlank()) {
                builder.appendQueryParameter("localUri", localUri)
            }
            return builder.build()
        }

        fun TrackToMediaItem(
            id: String,
            title: String,
            artist: String,
            artistId: String? = null,
            album: String?,
            artworkUrl: String?,
            durationMs: Long,
            badge: String,
            contentUri: String? = null,
            localFilePath: String? = null,
            genre: String? = null
        ): MediaItem {
            val extras = Bundle().apply {
                putString("badge", badge)
                putLong("durationMs", durationMs)
                if (!artistId.isNullOrBlank()) putString("artistId", artistId)
                if (!contentUri.isNullOrBlank()) putString("contentUri", contentUri)
                if (!localFilePath.isNullOrBlank()) putString("localFilePath", localFilePath)
                if (!genre.isNullOrBlank()) putString("genre", genre)
            }
            val localHint = contentUri?.takeIf { it.isNotBlank() } ?: localFilePath?.takeIf { it.isNotBlank() }
            return MediaItem.Builder()
                .setMediaId(id)
                .setUri(buildTrackUri(id, localHint))
                .setMediaMetadata(
                    androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(title)
                        .setArtist(artist)
                        .setAlbumTitle(album)
                        .setArtworkUri(artworkUrl?.let(Uri::parse))
                        .setExtras(extras)
                        .build()
                )
                .build()
        }
    }
}
