package com.lowkey.music.data.repository

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.lowkey.music.data.local.db.FavoriteArtistEntity
import com.lowkey.music.data.local.db.LowKeyDao
import com.lowkey.music.data.local.db.PlaylistEntity
import com.lowkey.music.data.local.db.PlaylistTrackCrossRef
import com.lowkey.music.data.local.db.TrackEntity
import com.lowkey.music.data.local.prefs.AudioSettings
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import com.lowkey.music.data.remote.youtube.InnerTubeClient
import com.lowkey.music.data.remote.youtube.NewPipeDownloader
import com.lowkey.music.domain.model.AlbumSummary
import com.lowkey.music.domain.model.ArtistProfile
import com.lowkey.music.domain.model.ArtistSummary
import com.lowkey.music.domain.model.AudioQualityTier
import com.lowkey.music.domain.model.BrowseGenreCategory
import com.lowkey.music.domain.model.EditorialSection
import com.lowkey.music.domain.model.FavoriteArtist
import com.lowkey.music.domain.model.PlaylistSummary
import com.lowkey.music.domain.model.ReelsCategory
import com.lowkey.music.domain.model.SearchFilter
import com.lowkey.music.domain.model.SearchResults
import com.lowkey.music.domain.model.StreamSource
import com.lowkey.music.domain.model.Track
import com.lowkey.music.player.service.AudioFormatMonitor
import com.lowkey.music.player.service.RadioProvider
import com.lowkey.music.player.service.StreamResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class YouTubeMusicRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val innerTubeClient: InnerTubeClient,
    private val lowKeyDao: LowKeyDao,
    private val preferencesRepository: UserPreferencesRepository,
    private val okHttpClient: OkHttpClient,
    private val audioFormatMonitor: AudioFormatMonitor
) : StreamResolver, RadioProvider {

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class CachedStream(val source: StreamSource, val expiresAtMs: Long)
    private data class CachedRadio(val tracks: List<Track>, val expiresAtMs: Long)

    private val streamCache = ConcurrentHashMap<String, CachedStream>()
    private val inFlightStreams = ConcurrentHashMap<String, CompletableDeferred<StreamSource?>>()
    private val failedClientsByTrack = ConcurrentHashMap<String, MutableSet<String>>()

    private val radioCache = ConcurrentHashMap<String, CachedRadio>()
    private val inFlightRadio = ConcurrentHashMap<String, CompletableDeferred<List<Track>>>()

    @Volatile
    private var latestAudioSettings: AudioSettings = AudioSettings()

    @Volatile
    private var hasLoadedAudioSettings: Boolean = false

    @Volatile
    private var latestCookieHeader: String? = null

    @Volatile
    private var cachedMoodGenreEndpoints: List<InnerTubeClient.MoodGenreEndpoint>? = null

    @Volatile
    private var cachedHomeSections: List<EditorialSection>? = null

    @Volatile
    private var lastNetworkHandle: Long? = null

    init {
        repoScope.launch {
            preferencesRepository.audioSettings.collect { settings ->
                latestAudioSettings = settings
                hasLoadedAudioSettings = true
            }
        }
        repoScope.launch {
            preferencesRepository.ytMusicAccount.collect { account ->
                latestCookieHeader = account.cookieHeader
            }
        }
        registerNetworkSwitchObserver()
    }

    /**
     * googlevideo.com stream URLs are IP-bound; switching between Wi-Fi and cellular causes
     * immediate HTTP 403s on cached URLs unless invalidated on network handoff.
     */
    private fun registerNetworkSwitchObserver() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        lastNetworkHandle = runCatching { cm.activeNetwork?.networkHandle }.getOrNull()
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val newHandle = network.networkHandle
                    val prev = lastNetworkHandle
                    lastNetworkHandle = newHandle
                    if (prev != null && prev != newHandle) {
                        invalidateAllCachedStreams()
                    }
                }
            })
        }
    }

    val likedTracks: Flow<List<Track>> = lowKeyDao.observeLikedTracks().map { list -> list.map { it.toDomain() } }
    val downloadedTracks: Flow<List<Track>> = lowKeyDao.observeDownloadedTracks().map { list -> list.map { it.toDomain() } }
    val listeningHistory: Flow<List<Track>> = lowKeyDao.observeListeningHistory().map { list -> list.map { it.toDomain() } }
    val playlists: Flow<List<PlaylistSummary>> = lowKeyDao.observePlaylists().map { list -> list.map { it.toDomain() } }
    val favoriteArtists: Flow<List<FavoriteArtist>> = lowKeyDao.observeFavoriteArtists().map { list -> list.map { it.toDomain() } }

    private suspend fun currentAudioSettings(): AudioSettings {
        if (hasLoadedAudioSettings) return latestAudioSettings
        return preferencesRepository.audioSettings.first().also {
            latestAudioSettings = it
            hasLoadedAudioSettings = true
        }
    }

    override fun invalidateStream(trackId: String, failedClient: String?, isHardError: Boolean) {
        AudioQualityTier.entries.forEach { tier ->
            streamCache.remove("${trackId}_${tier.name}")
        }
        audioFormatMonitor.clearResolvedStream(trackId)
        if (!failedClient.isNullOrBlank()) {
            failedClientsByTrack
                .computeIfAbsent(trackId) { ConcurrentHashMap.newKeySet() }
                .add(failedClient)
            innerTubeClient.reportClientFailure(failedClient, isHardError = isHardError)
        }
    }

    override fun clearFailedClients(trackId: String) {
        failedClientsByTrack.remove(trackId)
    }

    override fun reportClientSuccess(trackId: String, clientName: String?) {
        failedClientsByTrack.remove(trackId)
        innerTubeClient.reportClientSuccess(clientName)
    }

    override fun invalidateAllCachedStreams() {
        streamCache.clear()
        failedClientsByTrack.clear()
        innerTubeClient.resetClientHealth()
    }

    override suspend fun prewarmStream(trackId: String) {
        if (trackId.isBlank() || trackId.startsWith("local_ms_")) return
        val settings = currentAudioSettings()
        val tier = if (isOnWifi()) settings.wifiQuality else settings.mobileQuality
        val cacheKey = "${trackId}_${tier.name}"
        val now = System.currentTimeMillis()
        if (streamCache[cacheKey]?.let { it.expiresAtMs > now } == true) return
        if (inFlightStreams.containsKey(cacheKey)) return
        // Launch on repoScope so short caller cancellations never abort an in-flight stream resolution
        repoScope.launch {
            runCatching {
                withTimeoutOrNull(10_000L) {
                    resolveStream(trackId)
                }
            }
        }
    }

    override suspend fun resolveStream(trackId: String): StreamSource? = withContext(Dispatchers.IO) {
        if (trackId.isBlank()) return@withContext null
        val settings = currentAudioSettings()
        val tier = if (isOnWifi()) settings.wifiQuality else settings.mobileQuality
        val cacheKey = "${trackId}_${tier.name}"
        val now = System.currentTimeMillis()
        streamCache[cacheKey]?.takeIf { it.expiresAtMs > now }?.let { return@withContext it.source }

        val newDeferred = CompletableDeferred<StreamSource?>()
        val existing = inFlightStreams.putIfAbsent(cacheKey, newDeferred)
        if (existing != null) {
            return@withContext existing.await()
        }

        try {
            val resolved = resolveStreamInternal(trackId, tier)
            if (resolved != null) {
                val expiry = computeUrlExpiryMs(resolved.url, now)
                streamCache[cacheKey] = CachedStream(resolved, expiry)
            }
            newDeferred.complete(resolved)
            resolved
        } catch (t: Throwable) {
            newDeferred.complete(null)
            null
        } finally {
            inFlightStreams.remove(cacheKey, newDeferred)
        }
    }

    private suspend fun resolveStreamInternal(
        trackId: String,
        tier: AudioQualityTier
    ): StreamSource? {
        val excluded = failedClientsByTrack[trackId]?.toSet().orEmpty()
        val cookie = latestCookieHeader ?: preferencesRepository.ytMusicAccount.first().cookieHeader

        // 1. Ultra-fast hedged InnerTube /player API (IOS -> ANDROID -> ANDROID_VR 1.62 -> ANDROID_MUSIC -> VISIONOS)
        val innerTubeStream = resolveViaInnerTube(trackId, tier, cookie, excluded)
        if (innerTubeStream != null) return innerTubeStream

        // 2. Fallback: NewPipeExtractor (with tight timeout so a slow JS scrape never blocks playback)
        if ("NEWPIPE_YT" !in excluded) {
            val npYt = withTimeoutOrNull(10_000L) {
                resolveViaNewPipe("https://www.youtube.com/watch?v=$trackId", tier, "NEWPIPE_YT")
            }
            if (npYt != null) return npYt
        }
        if ("NEWPIPE_YTM" !in excluded) {
            val npYtm = withTimeoutOrNull(9_000L) {
                resolveViaNewPipe("https://music.youtube.com/watch?v=$trackId", tier, "NEWPIPE_YTM")
            }
            if (npYtm != null) return npYtm
        }

        // 3. Rescue fallback: if this specific videoId is restricted/unplayable, resolve an alternate playable videoId by title+artist
        if ("RESCUE_SEARCH" !in excluded) {
            val hint = audioFormatMonitor.getTrackHint(trackId)
                ?: lowKeyDao.getTrackById(trackId)?.let { it.title to it.artist }
            if (hint != null && hint.first.isNotBlank()) {
                val query = "${hint.first} ${hint.second}".trim()
                val candidates = runCatching {
                    withTimeoutOrNull(6_000L) {
                        innerTubeClient.search(query, SearchFilter.SONGS, cookie).tracks
                    }
                }.getOrNull().orEmpty()
                    .filter { it.id.isNotBlank() && it.id != trackId }
                    .take(3)
                for (alt in candidates) {
                    val altStream = resolveViaInnerTube(alt.id, tier, cookie, emptySet())
                        ?: withTimeoutOrNull(8_000L) {
                            resolveViaNewPipe("https://www.youtube.com/watch?v=${alt.id}", tier, "RESCUE_SEARCH")
                        }
                    if (altStream != null) {
                        return altStream.copy(sourceClient = "RESCUE_SEARCH")
                    }
                }
            }
        }

        // 4. Final reset: if every client was excluded by transient errors, allow a fresh InnerTube pass on next retry
        if (excluded.isNotEmpty()) {
            failedClientsByTrack.remove(trackId)
        }

        return null
    }

    private suspend fun resolveViaInnerTube(
        videoId: String,
        tier: AudioQualityTier,
        cookie: String?,
        excludedClients: Set<String>
    ): StreamSource? {
        val bundle = runCatching {
            innerTubeClient.fetchDirectAudioFormats(videoId, cookie, excludedClients)
        }.getOrNull() ?: return null

        val selected = selectInnerTubeFormatForTier(bundle.formats, tier) ?: return null
        val codecLabel = formatCodecLabel(selected.bitrateKbps, selected.isOpus)
        return StreamSource(
            url = selected.url,
            mimeType = selected.mimeType,
            bitrateKbps = selected.bitrateKbps,
            sampleRateHz = selected.sampleRateHz,
            codecLabel = codecLabel,
            isHiRes = selected.bitrateKbps >= 250 || tier == AudioQualityTier.MAXIMUM,
            qualityTier = tier,
            userAgent = bundle.userAgent,
            sourceClient = bundle.clientName
        )
    }

    private fun resolveViaNewPipe(
        watchUrl: String,
        tier: AudioQualityTier,
        clientTag: String
    ): StreamSource? {
        val streamInfo = runCatching {
            StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
        }.getOrNull() ?: return null

        val audioStreams = streamInfo.audioStreams.filter { !it.content.isNullOrBlank() }
        if (audioStreams.isEmpty()) return null

        val selected = selectAudioStreamForTier(audioStreams, tier) ?: return null
        val isOpus = selected.format == MediaFormat.WEBMA_OPUS || selected.codec.orEmpty().contains("opus", true)
        val bitrate = normalizeKbps(selected)
        return StreamSource(
            url = selected.content,
            mimeType = selected.format?.mimeType ?: if (isOpus) "audio/webm" else "audio/mp4",
            bitrateKbps = bitrate,
            sampleRateHz = if (isOpus) 48_000 else 44_100,
            codecLabel = formatCodecLabel(bitrate, isOpus),
            isHiRes = bitrate >= 250 || tier == AudioQualityTier.MAXIMUM,
            qualityTier = tier,
            userAgent = NewPipeDownloader.USER_AGENT,
            sourceClient = clientTag
        )
    }

    private fun formatCodecLabel(bitrate: Int, isOpus: Boolean): String = when {
        bitrate >= 300 -> "ULTRA ${bitrate.coerceAtMost(326)}K"
        bitrate >= 230 -> "${if (isOpus) "OPUS" else "AAC"} ${bitrate}K"
        isOpus -> "OPUS ${bitrate}K"
        else -> "AAC ${bitrate}K"
    }

    private fun computeUrlExpiryMs(url: String, nowMs: Long): Long {
        val defaultExpiry = nowMs + 3 * 60 * 60 * 1000L
        val expireSec = Regex("""[?&]expire=(\d+)""").find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()
            ?: return defaultExpiry
        val urlExpiryMs = (expireSec * 1_000L) - 120_000L
        return if (urlExpiryMs > nowMs + 60_000L) minOf(defaultExpiry, urlExpiryMs) else defaultExpiry
    }

    private fun selectInnerTubeFormatForTier(
        formats: List<InnerTubeClient.InnerTubeAudioFormat>,
        tier: AudioQualityTier
    ): InnerTubeClient.InnerTubeAudioFormat? {
        if (formats.isEmpty()) return null
        return when (tier) {
            AudioQualityTier.MAXIMUM -> {
                val underCap = formats.filter { it.bitrateKbps <= 326 }
                val pool = underCap.ifEmpty { formats }
                pool.sortedWith(
                    compareByDescending<InnerTubeClient.InnerTubeAudioFormat> { it.bitrateKbps }
                        .thenByDescending { it.isOpus }
                ).firstOrNull()
            }
            AudioQualityTier.STUDIO_256 -> {
                val highPool = formats.filter { it.bitrateKbps >= 192 }
                if (highPool.isNotEmpty()) {
                    highPool.minByOrNull { kotlin.math.abs(it.bitrateKbps - 256) }
                } else {
                    formats.sortedWith(
                        compareByDescending<InnerTubeClient.InnerTubeAudioFormat> { it.isM4a }
                            .thenByDescending { it.bitrateKbps }
                    ).firstOrNull()
                }
            }
            AudioQualityTier.HIGH -> {
                val midPool = formats.filter { it.bitrateKbps in 96..192 }
                val pool = midPool.ifEmpty { formats }
                pool.sortedWith(
                    compareBy<InnerTubeClient.InnerTubeAudioFormat> { kotlin.math.abs(it.bitrateKbps - 160) }
                        .thenByDescending { it.isOpus }
                ).firstOrNull()
            }
            AudioQualityTier.LOW -> {
                formats.sortedWith(
                    compareBy<InnerTubeClient.InnerTubeAudioFormat> { kotlin.math.abs(it.bitrateKbps - 64) }
                        .thenBy { it.bitrateKbps }
                ).firstOrNull()
            }
        }
    }

    override suspend fun resolveDownloadStream(
        trackId: String,
        excludedClients: Set<String>
    ): StreamSource? = withContext(Dispatchers.IO) {
        if (trackId.isBlank()) return@withContext null
        val downloadTier = currentAudioSettings().downloadQuality
        val cookie = latestCookieHeader ?: preferencesRepository.ytMusicAccount.first().cookieHeader

        // 1. Fast InnerTube direct stream resolution (respecting excluded clients)
        resolveDownloadViaInnerTube(trackId, downloadTier, cookie, excludedClients)?.let {
            return@withContext it
        }

        // 2. Fallback: NewPipeExtractor (www.youtube.com then music.youtube.com)
        if ("NEWPIPE_YT" !in excludedClients) {
            resolveDownloadViaNewPipe("https://www.youtube.com/watch?v=$trackId", downloadTier, "NEWPIPE_YT")?.let {
                return@withContext it
            }
        }
        if ("NEWPIPE_YTM" !in excludedClients) {
            resolveDownloadViaNewPipe("https://music.youtube.com/watch?v=$trackId", downloadTier, "NEWPIPE_YTM")?.let {
                return@withContext it
            }
        }

        // 3. Rescue fallback: resolve an alternate playable videoId by title + artist
        if ("RESCUE_SEARCH" !in excludedClients) {
            val hint = audioFormatMonitor.getTrackHint(trackId)
                ?: lowKeyDao.getTrackById(trackId)?.let { it.title to it.artist }
            if (hint != null && hint.first.isNotBlank()) {
                val query = "${hint.first} ${hint.second}".trim()
                val candidates = runCatching {
                    innerTubeClient.search(query, SearchFilter.SONGS, cookie).tracks
                }.getOrDefault(emptyList())
                    .filter { it.id.isNotBlank() && it.id != trackId }
                    .take(3)
                for (alt in candidates) {
                    val altStream = resolveDownloadViaInnerTube(alt.id, downloadTier, cookie, emptySet())
                        ?: resolveDownloadViaNewPipe("https://www.youtube.com/watch?v=${alt.id}", downloadTier, "RESCUE_SEARCH")
                    if (altStream != null) {
                        return@withContext altStream.copy(sourceClient = "RESCUE_SEARCH")
                    }
                }
            }
        }

        null
    }

    private suspend fun resolveDownloadViaInnerTube(
        videoId: String,
        downloadTier: AudioQualityTier,
        cookie: String?,
        excludedClients: Set<String>
    ): StreamSource? {
        val bundle = runCatching {
            innerTubeClient.fetchDirectAudioFormats(videoId, cookie, excludedClients)
        }.getOrNull() ?: return null
        if (bundle.formats.isEmpty()) return null

        // Prefer M4A / AAC >= 96 kbps for universal MediaStore + iTunes cover art tagging;
        // fall back to full format pool if only low-bitrate M4A or Opus is available.
        val goodM4aPool = bundle.formats.filter { it.isM4a && it.bitrateKbps >= 96 }
        val anyM4aPool = bundle.formats.filter { it.isM4a }
        val pool = when {
            goodM4aPool.isNotEmpty() -> goodM4aPool
            downloadTier == AudioQualityTier.LOW && anyM4aPool.isNotEmpty() -> anyM4aPool
            else -> anyM4aPool.ifEmpty { bundle.formats }
        }
        val selected = selectInnerTubeFormatForTier(pool, downloadTier)
            ?: pool.maxByOrNull { it.bitrateKbps }
            ?: return null

        val label = if (selected.isOpus) "OPUS ${selected.bitrateKbps}K" else "AAC ${selected.bitrateKbps}K"
        return StreamSource(
            url = selected.url,
            mimeType = selected.mimeType,
            bitrateKbps = selected.bitrateKbps,
            sampleRateHz = selected.sampleRateHz,
            codecLabel = label,
            isHiRes = selected.bitrateKbps >= 250 || downloadTier == AudioQualityTier.MAXIMUM,
            qualityTier = downloadTier,
            userAgent = bundle.userAgent,
            sourceClient = bundle.clientName
        )
    }

    private fun resolveDownloadViaNewPipe(
        watchUrl: String,
        downloadTier: AudioQualityTier,
        clientTag: String
    ): StreamSource? {
        val streamInfo = runCatching {
            StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
        }.getOrNull() ?: return null

        val audioStreams = streamInfo.audioStreams.filter { !it.content.isNullOrBlank() }
        if (audioStreams.isEmpty()) return null

        val m4aStreams = audioStreams.filter {
            it.format == MediaFormat.M4A || it.format?.mimeType?.contains("mp4", true) == true
        }
        val pool = m4aStreams.ifEmpty { audioStreams }
        val selected = selectAudioStreamForTier(pool, downloadTier)
            ?: pool.maxByOrNull { normalizeKbps(it) }
            ?: return null

        val isOpus = selected.format == MediaFormat.WEBMA_OPUS || selected.codec.orEmpty().contains("opus", true)
        val bitrate = normalizeKbps(selected)
        val codecLabel = if (isOpus) "OPUS ${bitrate}K" else "AAC ${bitrate}K"

        return StreamSource(
            url = selected.content,
            mimeType = selected.format?.mimeType ?: if (isOpus) "audio/webm" else "audio/mp4",
            bitrateKbps = bitrate,
            sampleRateHz = if (isOpus) 48_000 else 44_100,
            codecLabel = codecLabel,
            isHiRes = bitrate >= 250 || downloadTier == AudioQualityTier.MAXIMUM,
            qualityTier = downloadTier,
            userAgent = NewPipeDownloader.USER_AGENT,
            sourceClient = clientTag
        )
    }

    fun observeIsOnline(): Flow<Boolean> = callbackFlow {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        fun checkConnected(): Boolean {
            val net = cm?.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
        trySend(checkConnected())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(checkConnected())
            }
            override fun onLost(network: Network) {
                trySend(checkConnected())
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                trySend(
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                )
            }
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { cm?.registerNetworkCallback(req, callback) }
        awaitClose { runCatching { cm?.unregisterNetworkCallback(callback) } }
    }.distinctUntilChanged()

    fun isCurrentlyOnWifi(): Boolean = isOnWifi()

    suspend fun refreshAccountProfileIfConnected() = withContext(Dispatchers.IO) {
        val current = preferencesRepository.ytMusicAccount.first()
        val cookie = current.cookieHeader
        if (!current.isConnected || cookie.isNullOrBlank()) return@withContext
        val fresh = runCatching { innerTubeClient.fetchAccountMenuInfo(cookie) }.getOrNull() ?: return@withContext
        preferencesRepository.saveYtMusicAccount(
            cookieHeader = cookie,
            displayName = fresh.displayName ?: current.displayName,
            email = fresh.email ?: current.email,
            handle = fresh.handle ?: current.handle,
            avatarUrl = fresh.avatarUrl ?: current.avatarUrl
        )
    }

    override suspend fun getTasteMatchedRadio(
        seedTrack: Track,
        excludeIds: Set<String>,
        bypassCache: Boolean
    ): List<Track> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!bypassCache) {
            val cached = radioCache[seedTrack.id]?.takeIf { it.expiresAtMs > now }
            if (cached != null) {
                return@withContext filterExcludedRadio(cached.tracks, seedTrack.id, excludeIds)
            }
        }

        val deferred = CompletableDeferred<List<Track>>()
        val existing = if (bypassCache) null else inFlightRadio.putIfAbsent(seedTrack.id, deferred)
        if (existing != null) {
            val shared = existing.await()
            return@withContext filterExcludedRadio(shared, seedTrack.id, excludeIds)
        }
        if (bypassCache) {
            inFlightRadio[seedTrack.id] = deferred
        }

        try {
            val ranked = buildTasteMatchedRadioInternal(seedTrack)
            if (ranked.isNotEmpty()) {
                radioCache[seedTrack.id] = CachedRadio(ranked, now + 10 * 60_000L)
            }
            deferred.complete(ranked)
            filterExcludedRadio(ranked, seedTrack.id, excludeIds)
        } catch (t: Throwable) {
            deferred.complete(emptyList())
            emptyList()
        } finally {
            inFlightRadio.remove(seedTrack.id, deferred)
        }
    }

    private fun filterExcludedRadio(
        tracks: List<Track>,
        seedId: String,
        excludeIds: Set<String>
    ): List<Track> = tracks.filterNot { it.id == seedId || it.id in excludeIds }

    private suspend fun buildTasteMatchedRadioInternal(seedTrack: Track): List<Track> = coroutineScope {
        val cookie = latestCookieHeader ?: preferencesRepository.ytMusicAccount.first().cookieHeader

        val isYtId = seedTrack.id.matches(Regex("""^[0-9A-Za-z_-]{11}$"""))
        val effectiveSeedId = if (isYtId) {
            seedTrack.id
        } else {
            val cleanQuery = "${cleanTitleForRadio(seedTrack.title)} ${seedTrack.artist.substringBefore(",").trim()}".trim()
            runCatching {
                innerTubeClient.search(cleanQuery, SearchFilter.SONGS, cookie).tracks.firstOrNull()?.id
            }.getOrNull()
        }

        val favArtistsDeferred = async { runCatching { lowKeyDao.observeFavoriteArtists().first() }.getOrDefault(emptyList()) }
        val likedDeferred = async { runCatching { lowKeyDao.observeLikedTracks().first() }.getOrDefault(emptyList()) }
        val historyDeferred = async { runCatching { lowKeyDao.observeListeningHistory(25).first() }.getOrDefault(emptyList()) }

        val rawCandidates = mutableListOf<Track>()

        if (!effectiveSeedId.isNullOrBlank()) {
            // Layer 1: YouTube Music RDAMVM Radio Mix (best ML match for current song's mood/era/language)
            val radioAmvm = runCatching {
                innerTubeClient.fetchUpNextRadio(effectiveSeedId, cookie, "RDAMVM")
            }.getOrDefault(emptyList())
            rawCandidates += radioAmvm

            // Layer 2: Supplement with RD Auto-Mix if RDAMVM is sparse
            if (rawCandidates.size < 12) {
                val radioRd = runCatching {
                    innerTubeClient.fetchUpNextRadio(effectiveSeedId, cookie, "RD")
                }.getOrDefault(emptyList())
                rawCandidates += radioRd
            }

            // Layer 3: NewPipe Related Streams fallback if InnerTube radio returned very few tracks
            if (rawCandidates.size < 6) {
                val relatedTracks = runCatching {
                    val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$effectiveSeedId")
                    info.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { item ->
                        val vid = extractVideoId(item.url)
                        if (vid.isBlank() || vid == effectiveSeedId) null
                        else Track(
                            id = vid,
                            title = item.name.orEmpty(),
                            artist = item.uploaderName.orEmpty().ifBlank { seedTrack.artist },
                            durationMs = (item.duration.coerceAtLeast(0L)) * 1_000L,
                            artworkUrl = item.thumbnails.maxByOrNull { it.width }?.url
                        )
                    }
                }.getOrDefault(emptyList())
                rawCandidates += relatedTracks
            }
        }

        // Layer 4: Artist + Mood Search Fallback if still sparse
        if (rawCandidates.size < 8) {
            val primaryArtist = seedTrack.artist.split(",", "&", "•", "feat.", "ft.").firstOrNull()?.trim().orEmpty()
            val fallbackQuery = if (primaryArtist.isNotBlank() && !primaryArtist.equals("Unknown Artist", true)) {
                "$primaryArtist top songs"
            } else {
                cleanTitleForRadio(seedTrack.title)
            }
            if (fallbackQuery.isNotBlank()) {
                val searched = runCatching {
                    innerTubeClient.search(fallbackQuery, SearchFilter.SONGS, cookie).tracks
                }.getOrDefault(emptyList())
                    .ifEmpty { searchWithNewPipeFallback(fallbackQuery, SearchFilter.SONGS).tracks }
                rawCandidates += searched
            }
        }

        val favArtistNames = favArtistsDeferred.await().map { it.name.lowercase() }.toSet()
        val likedTracks = likedDeferred.await()
        val historyTracks = historyDeferred.await()

        val userArtistAffinity = (likedTracks + historyTracks)
            .map { it.artist.substringBefore(",").trim().lowercase() }
            .filter { it.isNotBlank() }
            .groupingBy { it }
            .eachCount()

        val seedTitleLower = seedTrack.title.lowercase()
        val seedPrimaryArtist = seedTrack.artist.split(",", "&", "•").firstOrNull()?.trim()?.lowercase().orEmpty()
        val seedGenres = InnerTubeClient.inferGenres("${seedTrack.title} ${seedTrack.album.orEmpty()} ${seedTrack.artist}").toSet()
        val seedIsEditOrRemix = listOf("slowed", "reverb", "lofi", "remix", "8d", "karaoke", "live", "unplugged")
            .any { seedTitleLower.contains(it) }
        val seedNormKey = normalizeRadioKey(seedTrack)

        val seenIds = hashSetOf(seedTrack.id).apply {
            if (!effectiveSeedId.isNullOrBlank()) add(effectiveSeedId)
        }
        val seenKeys = hashSetOf(seedNormKey)

        val filtered = rawCandidates.mapIndexedNotNull { originalIdx, candidate ->
            if (candidate.id.isBlank() || candidate.title.isBlank()) return@mapIndexedNotNull null
            if (!seenIds.add(candidate.id)) return@mapIndexedNotNull null

            val normKey = normalizeRadioKey(candidate)
            if (!seenKeys.add(normKey)) return@mapIndexedNotNull null

            // Filter out full-album compilations, long podcasts, or ultra-short clips
            if (candidate.durationMs in 1L..25_000L) return@mapIndexedNotNull null
            if (seedTrack.durationMs <= 600_000L && candidate.durationMs > 660_000L) return@mapIndexedNotNull null

            // Filter noisy uploads unless user intentionally played that style
            val tLower = candidate.title.lowercase()
            if (!seedIsEditOrRemix && (
                    tLower.contains("8d audio") ||
                        tLower.contains("karaoke") ||
                        tLower.contains("reaction") ||
                        tLower.contains("tutorial") ||
                        tLower.contains("1 hour") ||
                        tLower.contains("slowed + reverb")
                    )
            ) {
                return@mapIndexedNotNull null
            }

            // Compute blended score: preserve YouTube ML rank while elevating taste & seed match
            val rankScore = (40.0 - originalIdx * 0.85).coerceAtLeast(2.0)
            val candArtistLower = candidate.artist.split(",", "&", "•").firstOrNull()?.trim()?.lowercase().orEmpty()
            var bonus = 0.0
            if (candArtistLower.isNotBlank()) {
                if (candArtistLower == seedPrimaryArtist) bonus += 4.5
                if (candArtistLower in favArtistNames) bonus += 4.0
                bonus += ((userArtistAffinity[candArtistLower] ?: 0) * 0.8).coerceAtMost(4.0)
            }
            val candGenres = InnerTubeClient.inferGenres("${candidate.title} ${candidate.album.orEmpty()} ${candidate.artist}")
            if (candGenres.any { it in seedGenres }) bonus += 3.0

            candidate to (rankScore + bonus)
        }.sortedByDescending { it.second }.map { it.first }

        // Diversity pass: prevent >2 consecutive songs from the exact same artist right in Up Next
        diversifyArtistOrder(filtered).take(25)
    }

    private fun diversifyArtistOrder(tracks: List<Track>): List<Track> {
        if (tracks.size <= 3) return tracks
        val remaining = tracks.toMutableList()
        val result = ArrayList<Track>(tracks.size)
        var lastArtist = ""
        var consecutiveCount = 0

        while (remaining.isNotEmpty()) {
            val pickIdx = remaining.indexOfFirst { track ->
                val a = track.artist.substringBefore(",").trim().lowercase()
                !(a.isNotBlank() && a == lastArtist && consecutiveCount >= 1)
            }.takeIf { it >= 0 } ?: 0

            val chosen = remaining.removeAt(pickIdx)
            val chosenArtist = chosen.artist.substringBefore(",").trim().lowercase()
            if (chosenArtist.isNotBlank() && chosenArtist == lastArtist) {
                consecutiveCount++
            } else {
                lastArtist = chosenArtist
                consecutiveCount = 1
            }
            result += chosen
        }
        return result
    }

    private fun cleanTitleForRadio(title: String): String = title
        .replace(Regex("""\(.*?\)"""), "")
        .replace(Regex("""\[.*?]"""), "")
        .replace(Regex("""\b(official|video|audio|lyrics|hd|4k)\b""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun normalizeRadioKey(track: Track): String {
        val cleanTitle = cleanTitleForRadio(track.title)
            .lowercase()
            .replace(Regex("""[^a-z0-9]"""), "")
        val cleanArtist = track.artist
            .lowercase()
            .replace(" - topic", "")
            .substringBefore(",")
            .substringBefore("&")
            .replace(Regex("""[^a-z0-9]"""), "")
        return "$cleanTitle|$cleanArtist"
    }

    suspend fun getFreshRecommendations(): EditorialSection? = withContext(Dispatchers.IO) {
        val cookie = preferencesRepository.ytMusicAccount.first().cookieHeader
        val history = lowKeyDao.observeListeningHistory(15).first().map { it.toDomain() }
        val liked = lowKeyDao.observeLikedTracks().first().map { it.toDomain() }
        val favArtists = lowKeyDao.observeFavoriteArtists().first()
        val listenEvents = lowKeyDao.observeListenEvents().first()

        // Weight top seeds by actual listening duration + likes + history
        val topPlayedIds = listenEvents
            .groupBy { it.trackId }
            .mapValues { (_, events) -> events.sumOf { it.listenedDurationMs } }
            .entries.sortedByDescending { it.value }
            .map { it.key }
        val trackMap = (liked + history).associateBy { it.id }
        val weightedSeeds = (topPlayedIds.mapNotNull { trackMap[it] } + liked + history)
            .distinctBy { it.id }
            .shuffled()
            .take(3)

        val multiSeedTracks = coroutineScope {
            val radioJobs = weightedSeeds.map { seed ->
                async { runCatching { innerTubeClient.fetchUpNextRadio(seed.id, cookie) }.getOrDefault(emptyList()) }
            }
            val artistJobs = favArtists.shuffled().take(2).map { artist ->
                async { runCatching { search("${artist.name} songs", SearchFilter.SONGS).tracks.take(6) }.getOrDefault(emptyList()) }
            }
            (radioJobs.awaitAll().flatten() + artistJobs.awaitAll().flatten())
                .distinctBy { it.id }
        }

        if (multiSeedTracks.isNotEmpty()) {
            val subtitleHint = weightedSeeds.firstOrNull()?.let { "Inspired by ${it.title} & your taste" }
                ?: "Tailored to your YT Music taste"
            return@withContext EditorialSection(
                id = "recommended_mix_${System.currentTimeMillis()}",
                title = "Recommended For You",
                subtitle = subtitleHint,
                items = multiSeedTracks.shuffled().take(18)
            )
        }

        val remote = runCatching { innerTubeClient.fetchHomeFeed(cookie) }.getOrDefault(emptyList())
        remote.firstOrNull { it.items.isNotEmpty() }?.copy(
            id = "recommended_mix_${System.currentTimeMillis()}",
            title = "Recommended For You",
            items = remote.first { it.items.isNotEmpty() }.items.shuffled()
        ) ?: fallbackSearchSection(
            id = "recommended_mix_${System.currentTimeMillis()}",
            title = "Recommended For You",
            subtitle = "Fresh curated picks",
            query = listOf("top hits 2026", "indie chill classics", "late night r&b", "timeless classic hits").random()
        )
    }

    suspend fun getTrendingOnReels(category: ReelsCategory = ReelsCategory.ALL): List<Track> = withContext(Dispatchers.IO) {
        coroutineScope {
            val cookie = preferencesRepository.ytMusicAccount.first().cookieHeader
            val tracks = category.queries.map { q ->
                async {
                    val yt = runCatching { innerTubeClient.search(q, SearchFilter.SONGS, cookie).tracks }.getOrDefault(emptyList())
                    yt.ifEmpty { searchWithNewPipeFallback(q, SearchFilter.SONGS).tracks }
                }
            }.awaitAll().flatten()
                .filter { it.id.isNotBlank() && it.title.isNotBlank() }
                .distinctBy { it.id }
            tracks
        }
    }

    suspend fun getMoodOrGenreFeed(query: String): SearchResults = withContext(Dispatchers.IO) {
        val cookie = preferencesRepository.ytMusicAccount.first().cookieHeader
        val songs = runCatching { innerTubeClient.search(query, SearchFilter.SONGS, cookie) }.getOrNull()
        val playlists = runCatching { innerTubeClient.search(query, SearchFilter.PLAYLISTS, cookie) }.getOrNull()

        val combinedTracks = songs?.tracks.orEmpty().ifEmpty {
            searchWithNewPipeFallback(query, SearchFilter.SONGS).tracks
        }
        val combinedPlaylists = playlists?.playlists.orEmpty()
        SearchResults(
            query = query,
            tracks = combinedTracks,
            playlists = combinedPlaylists
        )
    }

    suspend fun getBrowseGenreFeed(category: BrowseGenreCategory): SearchResults = withContext(Dispatchers.IO) {
        coroutineScope {
            val cookie = preferencesRepository.ytMusicAccount.first().cookieHeader

            val endpoints = cachedMoodGenreEndpoints ?: runCatching {
                innerTubeClient.fetchMoodsAndGenresDirectory(cookie)
            }.getOrDefault(emptyList()).also {
                if (it.isNotEmpty()) cachedMoodGenreEndpoints = it
            }

            val matchedEndpoint = endpoints.firstOrNull { ep ->
                ep.title.equals(category.title, ignoreCase = true) ||
                    ep.title.contains(category.title, ignoreCase = true) ||
                    (category == BrowseGenreCategory.RNB && ep.title.contains("R&B", ignoreCase = true)) ||
                    (category == BrowseGenreCategory.HIP_HOP && ep.title.contains("Hip", ignoreCase = true)) ||
                    (category == BrowseGenreCategory.ELECTRONIC && ep.title.contains("Dance", ignoreCase = true)) ||
                    (category == BrowseGenreCategory.BOLLYWOOD && ep.title.contains("Indian", ignoreCase = true)) ||
                    (category == BrowseGenreCategory.ACOUSTIC && ep.title.contains("Folk", ignoreCase = true))
            }

            val browseDeferred = async {
                if (matchedEndpoint != null) {
                    runCatching {
                        innerTubeClient.fetchMoodOrGenreCategory(
                            browseId = matchedEndpoint.browseId,
                            params = matchedEndpoint.params,
                            cookie = cookie
                        )
                    }.getOrNull()
                } else null
            }

            val songsDeferred = async {
                runCatching { innerTubeClient.search(category.searchQuery, SearchFilter.SONGS, cookie) }.getOrNull()
                    ?.takeIf { it.tracks.isNotEmpty() }
                    ?: searchWithNewPipeFallback(category.searchQuery, SearchFilter.SONGS)
            }

            val playlistsDeferred = async {
                runCatching { innerTubeClient.search(category.searchQuery, SearchFilter.PLAYLISTS, cookie) }.getOrNull()
            }

            val browseRes = browseDeferred.await()
            val songsRes = songsDeferred.await()
            val playlistsRes = playlistsDeferred.await()

            val combinedPlaylists = (browseRes?.playlists.orEmpty() + playlistsRes?.playlists.orEmpty())
                .distinctBy { it.id }

            // Fetch tracks from top featured genre playlist if browse endpoint returned playlists but sparse tracks
            val extraPlaylistTracks = if ((browseRes?.tracks.orEmpty().size + songsRes.tracks.size) < 12 &&
                combinedPlaylists.isNotEmpty()
            ) {
                runCatching {
                    innerTubeClient.fetchPlaylistTracks(combinedPlaylists.first().id, cookie)
                }.getOrDefault(emptyList())
            } else emptyList()

            val combinedTracks = (browseRes?.tracks.orEmpty() + songsRes.tracks + extraPlaylistTracks)
                .filter { it.id.isNotBlank() && it.title.isNotBlank() }
                .distinctBy { it.id }

            SearchResults(
                query = category.title,
                tracks = combinedTracks,
                playlists = combinedPlaylists
            )
        }
    }

    suspend fun createLocalPlaylist(title: String, subtitle: String = "Personal Playlist"): PlaylistSummary =
        withContext(Dispatchers.IO) {
            val id = "local_${UUID.randomUUID()}"
            val entity = PlaylistEntity(
                id = id,
                title = title.trim(),
                subtitle = subtitle.ifBlank { "Personal Playlist" },
                artworkUrl = null,
                trackCount = 0,
                isUserOwned = true
            )
            lowKeyDao.upsertPlaylist(entity)
            entity.toDomain()
        }

    suspend fun addTrackToPlaylist(playlistId: String, track: Track) = withContext(Dispatchers.IO) {
        lowKeyDao.upsertTrackPreservingLocalState(TrackEntity.fromDomain(track))
        val pos = lowKeyDao.getNextPlaylistPosition(playlistId)
        lowKeyDao.upsertPlaylistTrack(PlaylistTrackCrossRef(playlistId, track.id, pos))
        lowKeyDao.refreshPlaylistCount(playlistId)
        val existing = lowKeyDao.getPlaylistById(playlistId)
        if (existing != null && existing.artworkUrl.isNullOrBlank() && !track.artworkUrl.isNullOrBlank()) {
            lowKeyDao.upsertPlaylist(existing.copy(artworkUrl = track.artworkUrl))
        }
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = withContext(Dispatchers.IO) {
        lowKeyDao.removeTrackFromPlaylist(playlistId, trackId)
        lowKeyDao.refreshPlaylistCount(playlistId)
    }

    suspend fun deleteLocalPlaylist(playlistId: String) = withContext(Dispatchers.IO) {
        lowKeyDao.deletePlaylistRefs(playlistId)
        lowKeyDao.deletePlaylist(playlistId)
    }

    fun observePlaylistTracksFlow(playlistId: String): Flow<List<Track>> =
        lowKeyDao.observePlaylistTracks(playlistId).map { list -> list.map { it.toDomain() } }

    suspend fun getQuickLocalHomeFeed(): List<EditorialSection> = withContext(Dispatchers.IO) {
        cachedHomeSections?.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val history = runCatching { lowKeyDao.observeListeningHistory(16).first().map { it.toDomain() } }.getOrDefault(emptyList())
        val liked = runCatching { lowKeyDao.observeLikedTracks().first().map { it.toDomain() } }.getOrDefault(emptyList())
        val forgotten = runCatching { lowKeyDao.observeForgottenFavorites(14).first().map { it.toDomain() } }.getOrDefault(emptyList())
        buildList {
            if (history.isNotEmpty()) {
                add(
                    EditorialSection(
                        id = "quick_picks_local",
                        title = "Quick Picks",
                        subtitle = "Instant picks from your rotation",
                        items = (history + liked).distinctBy { it.id }.take(12)
                    )
                )
                add(
                    EditorialSection(
                        id = "listen_again",
                        title = "Listen Again",
                        subtitle = "Your recent rotation",
                        items = history
                    )
                )
            }
            if (forgotten.isNotEmpty()) {
                add(
                    EditorialSection(
                        id = "forgotten_favorites",
                        title = "Forgotten Favorites",
                        subtitle = "Deep cuts you kept on repeat",
                        items = forgotten
                    )
                )
            }
        }
    }

    suspend fun getEditorialHomeFeed(
        forceRefresh: Boolean = false,
        previousQuickPickIds: Set<String> = emptySet()
    ): List<EditorialSection> = withContext(Dispatchers.IO) {
        coroutineScope {
            val cookie = latestCookieHeader ?: preferencesRepository.ytMusicAccount.first().cookieHeader
            val historyDeferred = async { lowKeyDao.observeListeningHistory(18).first().map { it.toDomain() } }
            val likedDeferred = async { lowKeyDao.observeLikedTracks().first().map { it.toDomain() } }
            val forgottenDeferred = async { lowKeyDao.observeForgottenFavorites(14).first().map { it.toDomain() } }
            val favArtistsDeferred = async { lowKeyDao.observeFavoriteArtists().first() }
            val remoteDeferred = async { runCatching { innerTubeClient.fetchHomeFeed(cookie, maxContinuations = 1) }.getOrDefault(emptyList()) }
            val chartsDeferred = async { runCatching { innerTubeClient.fetchTrendingCharts(cookie) }.getOrDefault(emptyList()) }
            val reelsDeferred = async { runCatching { getTrendingOnReels(ReelsCategory.ALL) }.getOrDefault(emptyList()) }

            val trendingDeferred = async {
                runCatching { innerTubeClient.search("trending hindi bollywood songs", SearchFilter.SONGS, cookie).tracks }.getOrDefault(emptyList())
                    .ifEmpty { searchWithNewPipeFallback("trending hindi bollywood songs", SearchFilter.SONGS).tracks }
            }
            val mixesDeferred = async {
                val playlists = runCatching { innerTubeClient.search("bollywood hindi mix playlist", SearchFilter.PLAYLISTS, cookie).playlists }.getOrDefault(emptyList())
                val tracks = runCatching { innerTubeClient.search("nonstop hindi bollywood mix", SearchFilter.SONGS, cookie).tracks }.getOrDefault(emptyList())
                playlists to tracks
            }
            val coversDeferred = async {
                runCatching { innerTubeClient.search("hindi acoustic unplugged cover songs", SearchFilter.SONGS, cookie).tracks }.getOrDefault(emptyList())
                    .ifEmpty { searchWithNewPipeFallback("hindi acoustic cover songs", SearchFilter.SONGS).tracks }
            }
            val remixesDeferred = async {
                runCatching { innerTubeClient.search("bollywood punjabi dj remix songs", SearchFilter.SONGS, cookie).tracks }.getOrDefault(emptyList())
                    .ifEmpty { searchWithNewPipeFallback("bollywood remix songs", SearchFilter.SONGS).tracks }
            }

            // Start personalized recommendations in parallel using fast Room queries
            val history = historyDeferred.await()
            val likedDomain = likedDeferred.await()
            val forgotten = forgottenDeferred.await()
            val favArtists = favArtistsDeferred.await()

            val seedPool = (history + likedDomain + forgotten).distinctBy { it.id }
            val topSeeds = if (forceRefresh && seedPool.size > 2) seedPool.shuffled().take(2) else seedPool.take(2)
            val personalizedRecsDeferred = async {
                if (topSeeds.isEmpty() && favArtists.isEmpty()) emptyList()
                else {
                    val radioResults = topSeeds.map { seed ->
                        async { runCatching { getTasteMatchedRadio(seed, if (forceRefresh) previousQuickPickIds else emptySet()) }.getOrDefault(emptyList()) }
                    }
                    val artistResults = favArtists.shuffled().take(2).map { artist ->
                        async { runCatching { search("${artist.name} top songs", SearchFilter.SONGS).tracks.take(6) }.getOrDefault(emptyList()) }
                    }
                    (radioResults.awaitAll().flatten() + artistResults.awaitAll().flatten())
                        .distinctBy { it.id }
                        .filterNot { t -> topSeeds.any { it.id == t.id } }
                }
            }

            val remoteSections = remoteDeferred.await()
            val chartTracks = chartsDeferred.await()
            val reelsTracks = reelsDeferred.await()
            val trendingTracks = (chartTracks + trendingDeferred.await()).distinctBy { it.id }
            val (mixPlaylists, mixTracks) = mixesDeferred.await()
            val coverTracks = coversDeferred.await()
            val remixTracks = remixesDeferred.await()
            val recPool = personalizedRecsDeferred.await()

            val result = mutableListOf<EditorialSection>()

            // Quick Picks — personalized with YT Music home feed + taste + charts
            val quickPickPool = buildList {
                remoteSections.flatMap { it.items }.forEach { add(it) }
                if (forceRefresh || size < 12) {
                    addAll(trendingTracks)
                }
                if (size < 10) {
                    val freshQuery = listOf(
                        "top hindi hits 2026",
                        "indian indie pop trending",
                        "late night hindi acoustic",
                        "arijit singh top songs",
                        "punjabi hits trending"
                    ).random()
                    addAll(searchWithNewPipeFallback(freshQuery, SearchFilter.SONGS).tracks)
                }
            }.distinctBy { it.id }

            val quickPickItems = if (forceRefresh && previousQuickPickIds.isNotEmpty()) {
                val unseen = quickPickPool.filterNot { it.id in previousQuickPickIds }.shuffled()
                (unseen + quickPickPool.filter { it.id in previousQuickPickIds }.shuffled()).take(14)
            } else if (forceRefresh) {
                quickPickPool.shuffled().take(14)
            } else {
                quickPickPool.take(14)
            }

            if (quickPickItems.isNotEmpty()) {
                result += EditorialSection(
                    id = "quick_picks_${if (forceRefresh) System.currentTimeMillis() else "init"}",
                    title = "Quick Picks",
                    subtitle = "Tailored picks • Pull down to refresh",
                    items = quickPickItems
                )
            }

            // Extraordinary Multi-Seed Personalized Recommendations (History + Likes + Favorite Artists)
            if (recPool.isNotEmpty()) {
                val recs = (if (forceRefresh) recPool.shuffled() else recPool).take(16)
                val subtitle = when {
                    topSeeds.isNotEmpty() -> "Inspired by ${topSeeds.first().title} & your taste"
                    favArtists.isNotEmpty() -> "Because you listen to ${favArtists.first().name}"
                    else -> "Personalized for you"
                }
                result += EditorialSection(
                    id = "recommended_for_you_${topSeeds.firstOrNull()?.id ?: "taste"}",
                    title = "Recommended For You",
                    subtitle = subtitle,
                    items = recs
                )
            }

            // Trending on Reels — Latest Instagram viral hits, cover mixes & remixes
            if (reelsTracks.isNotEmpty()) {
                result += EditorialSection(
                    id = "trending_on_reels",
                    title = "Trending on Reels",
                    subtitle = "Latest Instagram viral hits, cover mixes & remixes",
                    items = (if (forceRefresh) reelsTracks.shuffled() else reelsTracks).take(16)
                )
            }

            if (history.isNotEmpty()) {
                result += EditorialSection(
                    id = "listen_again",
                    title = "Listen Again",
                    subtitle = "Your recent rotation",
                    items = history
                )
            }

            // Trending Songs (YT Music Charts + Rising)
            if (trendingTracks.isNotEmpty()) {
                result += EditorialSection(
                    id = "trending_songs",
                    title = "Trending Songs",
                    subtitle = "YouTube Music charts & rising tracks",
                    items = (if (forceRefresh) trendingTracks.shuffled() else trendingTracks).take(16)
                )
            }

            // Mixes (Playlists + Tracks)
            if (mixPlaylists.isNotEmpty()) {
                result += EditorialSection(
                    id = "mixes_playlists",
                    title = "Mixes",
                    subtitle = "Endless mood & genre mixes",
                    playlists = (if (forceRefresh) mixPlaylists.shuffled() else mixPlaylists).take(12)
                )
            } else if (mixTracks.isNotEmpty()) {
                result += EditorialSection(
                    id = "mixes_tracks",
                    title = "Mixes",
                    subtitle = "Curated continuous mixes",
                    items = mixTracks.take(12)
                )
            }

            // Covers
            if (coverTracks.isNotEmpty()) {
                result += EditorialSection(
                    id = "covers_shelf",
                    title = "Covers",
                    subtitle = "Acoustic & studio reimaginations",
                    items = (if (forceRefresh) coverTracks.shuffled() else coverTracks).take(12)
                )
            }

            // Remixes
            if (remixTracks.isNotEmpty()) {
                result += EditorialSection(
                    id = "remixes_shelf",
                    title = "Remixes",
                    subtitle = "Club, slowed & electronic edits",
                    items = (if (forceRefresh) remixTracks.shuffled() else remixTracks).take(12)
                )
            }

            if (forgotten.isNotEmpty()) {
                result += EditorialSection(
                    id = "forgotten_favorites",
                    title = "Forgotten Favorites",
                    subtitle = "Deep cuts you kept on repeat",
                    items = forgotten
                )
            }

            val usedTitles = result.map { it.title }.toSet()
            remoteSections.filterNot { it.title in usedTitles }.take(5).forEach { result += it }
            if (result.isNotEmpty()) {
                cachedHomeSections = result
            }
            result
        }
    }

    suspend fun search(query: String, filter: SearchFilter): SearchResults = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext SearchResults()
        val cookie = preferencesRepository.ytMusicAccount.first().cookieHeader
        val innerTubeResults = runCatching {
            innerTubeClient.search(query, filter, cookie)
        }.getOrNull()

        if (innerTubeResults != null && (
                innerTubeResults.tracks.isNotEmpty() ||
                    innerTubeResults.albums.isNotEmpty() ||
                    innerTubeResults.artists.isNotEmpty() ||
                    innerTubeResults.playlists.isNotEmpty()
                )
        ) {
            return@withContext innerTubeResults
        }

        searchWithNewPipeFallback(query, filter)
    }

    suspend fun getSearchSuggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        val cookie = preferencesRepository.ytMusicAccount.first().cookieHeader
        innerTubeClient.fetchSearchSuggestions(query, cookie)
    }

    private suspend fun upsertTracksPreservingLocalState(
        tracks: List<Track>,
        markLiked: Boolean? = null,
        basePlayCount: Int = 0,
        lastPlayedAtFn: ((Int) -> Long)? = null
    ) {
        if (tracks.isEmpty()) return
        val existingById = tracks.map { it.id }
            .distinct()
            .chunked(500)
            .flatMap { chunk -> lowKeyDao.getTracksByIds(chunk) }
            .associateBy { it.id }
        val entities = tracks.mapIndexed { idx, t ->
            val existing = existingById[t.id]
            TrackEntity(
                id = t.id,
                title = t.title,
                artist = t.artist,
                artistId = t.artistId ?: existing?.artistId,
                album = t.album ?: existing?.album,
                albumId = t.albumId ?: existing?.albumId,
                durationMs = if (t.durationMs > 0L) t.durationMs else (existing?.durationMs ?: 0L),
                artworkUrl = t.artworkUrl ?: existing?.artworkUrl,
                isExplicit = t.isExplicit,
                isVideo = t.isVideo,
                isLiked = markLiked ?: (existing?.isLiked ?: t.isLiked),
                isDownloaded = existing?.isDownloaded ?: t.isDownloaded,
                localFilePath = existing?.localFilePath ?: t.localFilePath,
                contentUri = existing?.contentUri ?: t.contentUri,
                genre = existing?.genre ?: t.genre,
                audioQualityBadge = existing?.audioQualityBadge ?: t.audioQualityBadge,
                playCount = maxOf(existing?.playCount ?: 0, basePlayCount),
                lastPlayedAt = lastPlayedAtFn?.invoke(idx) ?: (existing?.lastPlayedAt ?: 0L)
            )
        }
        lowKeyDao.upsertTracks(entities)
    }

    suspend fun syncAccountAndLibrary(cookie: String): Boolean = withContext(Dispatchers.IO) {
        coroutineScope {
            val accountDeferred = async { runCatching { innerTubeClient.fetchAccountMenuInfo(cookie) }.getOrNull() }
            val likedDeferred = async { runCatching { innerTubeClient.fetchLikedSongs(cookie) }.getOrDefault(emptyList()) }
            val historyDeferred = async { runCatching { innerTubeClient.fetchHistoryTracks(cookie) }.getOrDefault(emptyList()) }
            val playlistsDeferred = async { runCatching { innerTubeClient.fetchLibraryPlaylists(cookie) }.getOrDefault(emptyList()) }
            val artistsDeferred = async { runCatching { innerTubeClient.fetchLibraryArtists(cookie) }.getOrDefault(emptyList()) }
            val homeFeedDeferred = async { runCatching { innerTubeClient.fetchHomeFeed(cookie) }.getOrDefault(emptyList()) }
            val chartsDeferred = async { runCatching { innerTubeClient.fetchTrendingCharts(cookie) }.getOrDefault(emptyList()) }

            val account = accountDeferred.await()
            preferencesRepository.saveYtMusicAccount(
                cookieHeader = cookie,
                displayName = account?.displayName ?: "YouTube Music",
                email = account?.email,
                handle = account?.handle,
                avatarUrl = account?.avatarUrl
            )

            // 1. Sync Liked Songs
            val liked = likedDeferred.await().map { it.copy(isLiked = true) }
            if (liked.isNotEmpty()) {
                upsertTracksPreservingLocalState(liked, markLiked = true)
                lowKeyDao.upsertPlaylist(
                    PlaylistEntity(
                        id = "VLLM",
                        title = "Liked Music",
                        subtitle = "${liked.size} liked songs",
                        artworkUrl = liked.firstOrNull()?.artworkUrl,
                        trackCount = liked.size,
                        isUserOwned = true
                    )
                )
                lowKeyDao.upsertPlaylistTracks(
                    liked.mapIndexed { idx, t -> PlaylistTrackCrossRef("VLLM", t.id, idx) }
                )
            }

            // 2. Sync Listening History & Recent Songs
            val remoteHistory = historyDeferred.await()
            if (remoteHistory.isNotEmpty()) {
                val now = System.currentTimeMillis()
                upsertTracksPreservingLocalState(
                    tracks = remoteHistory,
                    basePlayCount = 2,
                    lastPlayedAtFn = { idx -> now - idx * 60_000L }
                )
            }

            // 3. Sync Library & Subscribed Artists
            val remoteArtists = artistsDeferred.await()
            remoteArtists.forEach { artist ->
                lowKeyDao.upsertFavoriteArtist(
                    FavoriteArtistEntity(
                        id = artist.id,
                        name = artist.name,
                        artistId = artist.id,
                        artworkUrl = artist.artworkUrl,
                        subscribers = artist.subscribers
                    )
                )
            }

            // 4. Sync All Playlists & Tracks
            val remotePlaylists = playlistsDeferred.await()
            if (remotePlaylists.isNotEmpty()) {
                lowKeyDao.upsertPlaylists(
                    remotePlaylists.map {
                        PlaylistEntity(
                            id = it.id,
                            title = it.title,
                            subtitle = it.subtitle,
                            artworkUrl = it.artworkUrl,
                            trackCount = it.trackCount,
                            isUserOwned = true
                        )
                    }
                )
                remotePlaylists.take(20).map { playlist ->
                    async {
                        val tracks = runCatching { innerTubeClient.fetchPlaylistTracks(playlist.id, cookie) }.getOrDefault(emptyList())
                        if (tracks.isNotEmpty()) {
                            upsertTracksPreservingLocalState(tracks)
                            lowKeyDao.upsertPlaylistTracks(
                                tracks.mapIndexed { idx, t ->
                                    PlaylistTrackCrossRef(playlist.id, t.id, idx)
                                }
                            )
                            lowKeyDao.refreshPlaylistCount(playlist.id)
                        }
                    }
                }.awaitAll()
            }

            // 5. Seed Personalized Home Feed & Charts into Track Cache
            val homeTracks = homeFeedDeferred.await().flatMap { it.items }
            val chartTracks = chartsDeferred.await()
            upsertTracksPreservingLocalState((homeTracks + chartTracks).distinctBy { it.id })

            true
        }
    }

    suspend fun getArtistProfile(
        artistId: String?,
        artistName: String,
        fallbackArtworkUrl: String? = null
    ): ArtistProfile = withContext(Dispatchers.IO) {
        val cookie = preferencesRepository.ytMusicAccount.first().cookieHeader
        val remote = runCatching {
            innerTubeClient.fetchArtistProfile(artistId, artistName, cookie)
        }.getOrNull()

        val baseProfile = if (remote != null && remote.songs.isNotEmpty()) {
            remote
        } else {
            val cleanName = artistName.split(",", "&", "•").firstOrNull()?.trim().orEmpty().ifBlank { artistName }
            val fallbackTracks = searchWithNewPipeFallback("$cleanName songs", SearchFilter.SONGS).tracks
            val merged = ((remote?.songs ?: emptyList()) + fallbackTracks).distinctBy { it.id }
            val fallbackGenres = remote?.genres?.takeIf { it.isNotEmpty() }
                ?: InnerTubeClient.inferGenres("$cleanName ${merged.joinToString(" ") { it.title }}")
            val primaryGenre = fallbackGenres.firstOrNull() ?: "Pop"
            val taggedSongs = merged.map { t ->
                if (t.genre.isNullOrBlank()) t.copy(genre = InnerTubeClient.inferGenres(t.title).firstOrNull() ?: primaryGenre)
                else t
            }
            ArtistProfile(
                id = remote?.id ?: artistId ?: "name:${cleanName.lowercase()}",
                name = remote?.name ?: cleanName,
                artworkUrl = remote?.artworkUrl ?: fallbackArtworkUrl ?: taggedSongs.firstOrNull()?.artworkUrl,
                motionArtworkUrl = remote?.motionArtworkUrl,
                subscribers = remote?.subscribers,
                monthlyListeners = remote?.monthlyListeners ?: remote?.subscribers,
                description = remote?.description,
                originInfo = remote?.originInfo,
                genres = fallbackGenres,
                songs = taggedSongs,
                albums = remote?.albums.orEmpty(),
                singles = remote?.singles.orEmpty(),
                similarArtists = remote?.similarArtists.orEmpty()
            )
        }

        val favKey = baseProfile.id
        val isFav = lowKeyDao.findFavoriteArtist(favKey, baseProfile.name) != null
        val rankedSimilar = getRankedSimilarArtists(baseProfile)
        baseProfile.copy(
            artworkUrl = baseProfile.artworkUrl ?: fallbackArtworkUrl,
            similarArtists = rankedSimilar,
            isFavorite = isFav
        )
    }

    suspend fun getRankedSimilarArtists(profile: ArtistProfile): List<ArtistSummary> = withContext(Dispatchers.IO) {
        val cookie = preferencesRepository.ytMusicAccount.first().cookieHeader
        val candidates = profile.similarArtists.toMutableList()
        if (candidates.size < 6) {
            val genreSeed = profile.genres.firstOrNull() ?: profile.name
            val searched = runCatching {
                innerTubeClient.search("$genreSeed artists", SearchFilter.ARTISTS, cookie).artists
            }.getOrDefault(emptyList())
            candidates += searched
        }

        val likedTracks = runCatching { lowKeyDao.observeLikedTracks().first() }.getOrDefault(emptyList())
        val historyTracks = runCatching { lowKeyDao.observeListeningHistory(40).first() }.getOrDefault(emptyList())
        val favArtists = runCatching { lowKeyDao.observeFavoriteArtists().first() }.getOrDefault(emptyList())

        val userArtistCounts = (likedTracks + historyTracks)
            .map { it.artist.lowercase() }
            .groupingBy { it }
            .eachCount()
        val favNames = favArtists.map { it.name.lowercase() }.toSet()
        val userGenreSet = (likedTracks + historyTracks)
            .flatMap { InnerTubeClient.inferGenres("${it.title} ${it.album.orEmpty()} ${it.genre.orEmpty()}") }
            .groupingBy { it }
            .eachCount()

        val profileGenreSet = profile.genres.map { it.lowercase() }.toSet()

        candidates
            .filter { !it.name.equals(profile.name, ignoreCase = true) && it.name.isNotBlank() }
            .distinctBy { it.name.lowercase() }
            .sortedByDescending { candidate ->
                val lowerName = candidate.name.lowercase()
                var score = 0
                if (lowerName in favNames) score += 5
                userArtistCounts.entries.forEach { (artist, count) ->
                    if (artist.contains(lowerName) || lowerName.contains(artist)) score += (count * 2).coerceAtMost(8)
                }
                val candidateGenres = InnerTubeClient.inferGenres("${candidate.name} ${candidate.subscribers.orEmpty()}")
                candidateGenres.forEach { g ->
                    if (g.lowercase() in profileGenreSet) score += 3
                    score += (userGenreSet[g] ?: 0).coerceAtMost(4)
                }
                score
            }
            .take(12)
    }

    fun observeIsFavoriteArtist(artistId: String?, artistName: String): Flow<Boolean> {
        val cleanName = artistName.split(",", "&", "•").firstOrNull()?.trim().orEmpty().ifBlank { artistName }
        val key = artistId?.takeIf { it.isNotBlank() } ?: "name:${cleanName.lowercase()}"
        return lowKeyDao.observeIsFavoriteArtist(key, cleanName)
    }

    suspend fun toggleFavoriteArtist(profile: ArtistProfile): Boolean = withContext(Dispatchers.IO) {
        val key = profile.id.ifBlank { "name:${profile.name.lowercase()}" }
        val existing = lowKeyDao.findFavoriteArtist(key, profile.name)
        if (existing != null) {
            lowKeyDao.deleteFavoriteArtist(key, profile.name)
            false
        } else {
            lowKeyDao.upsertFavoriteArtist(
                FavoriteArtistEntity(
                    id = key,
                    name = profile.name,
                    artistId = profile.id.takeIf { !it.startsWith("name:") },
                    artworkUrl = profile.artworkUrl,
                    subscribers = profile.subscribers
                )
            )
            true
        }
    }

    suspend fun getPlaylistTracks(playlistId: String): List<Track> = withContext(Dispatchers.IO) {
        val local = lowKeyDao.observePlaylistTracks(playlistId).first().map { it.toDomain() }
        if (local.isNotEmpty()) return@withContext local
        val cookie = preferencesRepository.ytMusicAccount.first().cookieHeader
        innerTubeClient.fetchPlaylistTracks(playlistId, cookie)
    }

    suspend fun toggleLike(track: Track): Boolean = withContext(Dispatchers.IO) {
        val existing = lowKeyDao.getTrackById(track.id)
        val nextLiked = !(existing?.isLiked ?: track.isLiked)
        if (existing == null) {
            lowKeyDao.upsertTrack(TrackEntity.fromDomain(track.copy(isLiked = nextLiked)))
        } else {
            lowKeyDao.setLiked(track.id, nextLiked)
        }
        nextLiked
    }

    suspend fun downloadTrack(track: Track): Boolean = withContext(Dispatchers.IO) {
        val stream = resolveStream(track.id) ?: return@withContext false
        val dir = File(context.filesDir, "downloads").apply { mkdirs() }
        val ext = if (stream.mimeType.contains("webm", true)) "webm" else "m4a"
        val outFile = File(dir, "${track.id}.$ext")

        val request = Request.Builder()
            .url(stream.url)
            .addHeader(
                "User-Agent",
                stream.userAgent?.takeIf { it.isNotBlank() }
                    ?: "com.google.android.apps.youtube.music/7.29.52 (Linux; U; Android 14)"
            )
            .build()

        val success = runCatching {
            okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                resp.body?.byteStream()?.use { input ->
                    outFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                } ?: return@use false
                true
            }
        }.getOrDefault(false)

        if (success && outFile.exists() && outFile.length() > 0L) {
            val existing = lowKeyDao.getTrackById(track.id)
            if (existing == null) {
                lowKeyDao.upsertTrack(
                    TrackEntity.fromDomain(
                        track.copy(isDownloaded = true, localFilePath = outFile.absolutePath)
                    )
                )
            } else {
                lowKeyDao.setDownloaded(track.id, true, outFile.absolutePath)
            }
            true
        } else {
            false
        }
    }

    private fun selectAudioStreamForTier(
        streams: List<AudioStream>,
        tier: AudioQualityTier
    ): AudioStream? {
        return when (tier) {
            AudioQualityTier.MAXIMUM -> {
                val underCap = streams.filter { normalizeKbps(it) <= 326 }
                val pool = underCap.ifEmpty { streams }
                pool.sortedWith(
                    compareByDescending<AudioStream> { normalizeKbps(it) }
                        .thenByDescending { it.format == MediaFormat.WEBMA_OPUS }
                ).firstOrNull()
            }
            AudioQualityTier.STUDIO_256 -> {
                val highAacOrOpus = streams.filter { normalizeKbps(it) >= 192 }
                if (highAacOrOpus.isNotEmpty()) {
                    highAacOrOpus.minByOrNull { kotlin.math.abs(normalizeKbps(it) - 256) }
                } else {
                    streams.sortedWith(
                        compareByDescending<AudioStream> { it.format == MediaFormat.M4A }
                            .thenByDescending { normalizeKbps(it) }
                    ).firstOrNull()
                }
            }
            AudioQualityTier.HIGH -> {
                val midPool = streams.filter { normalizeKbps(it) in 96..192 }
                val pool = midPool.ifEmpty { streams }
                pool.sortedWith(
                    compareBy<AudioStream> { kotlin.math.abs(normalizeKbps(it) - 160) }
                        .thenByDescending { it.format == MediaFormat.WEBMA_OPUS }
                ).firstOrNull()
            }
            AudioQualityTier.LOW -> {
                streams.sortedWith(
                    compareBy<AudioStream> { kotlin.math.abs(normalizeKbps(it) - 64) }
                        .thenBy { normalizeKbps(it) }
                ).firstOrNull()
            }
        }
    }

    private fun normalizeKbps(stream: AudioStream): Int {
        val avg = stream.averageBitrate
        val raw = stream.bitrate
        return when {
            avg > 1000 -> avg / 1000
            avg > 0 -> avg
            raw > 1000 -> raw / 1000
            raw > 0 -> raw
            else -> 160
        }
    }

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return true
        val caps = cm.getNetworkCapabilities(network) ?: return true
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun fallbackSearchSection(
        id: String,
        title: String,
        subtitle: String,
        query: String
    ): EditorialSection? {
        val results = searchWithNewPipeFallback(query, SearchFilter.SONGS)
        if (results.tracks.isEmpty()) return null
        return EditorialSection(
            id = id,
            title = title,
            subtitle = subtitle,
            items = results.tracks.take(12)
        )
    }

    private fun searchWithNewPipeFallback(query: String, filter: SearchFilter): SearchResults {
        val contentFilter = when (filter) {
            SearchFilter.SONGS, SearchFilter.ALL -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS)
            SearchFilter.VIDEOS -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_VIDEOS)
            SearchFilter.ALBUMS -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS)
            SearchFilter.ARTISTS -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS)
            SearchFilter.PLAYLISTS -> listOf(YoutubeSearchQueryHandlerFactory.MUSIC_PLAYLISTS)
        }

        return runCatching {
            val qh = ServiceList.YouTube.searchQHFactory.fromQuery(query, contentFilter, null)
            val info = SearchInfo.getInfo(ServiceList.YouTube, qh)
            val tracks = mutableListOf<Track>()
            val albums = mutableListOf<AlbumSummary>()
            val artists = mutableListOf<ArtistSummary>()
            val playlists = mutableListOf<PlaylistSummary>()

            info.relatedItems.forEach { item ->
                if (item is StreamInfoItem) {
                    val videoId = extractVideoId(item.url)
                    if (videoId.isNotBlank()) {
                        tracks += Track(
                            id = videoId,
                            title = item.name.orEmpty(),
                            artist = item.uploaderName.orEmpty().ifBlank { "YouTube Music" },
                            durationMs = (item.duration.coerceAtLeast(0L)) * 1_000L,
                            artworkUrl = item.thumbnails.maxByOrNull { it.width }?.url,
                            isVideo = filter == SearchFilter.VIDEOS
                        )
                    }
                }
            }

            SearchResults(
                query = query,
                tracks = tracks,
                albums = albums,
                artists = artists,
                playlists = playlists
            )
        }.getOrDefault(SearchResults(query = query))
    }

    private fun extractVideoId(url: String): String {
        val regex = Regex("""(?:v=|/)([0-9A-Za-z_-]{11})(?:[?&/]|$)""")
        return regex.find(url)?.groupValues?.getOrNull(1).orEmpty()
    }
}
