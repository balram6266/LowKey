package com.lowkey.music.player

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.lowkey.music.data.local.db.ListenEventEntity
import com.lowkey.music.data.local.db.LowKeyDao
import com.lowkey.music.data.local.db.TrackEntity
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import com.lowkey.music.domain.model.AudioStreamFormatInfo
import com.lowkey.music.domain.model.Track
import com.lowkey.music.player.service.AudioFormatMonitor
import com.lowkey.music.player.service.LowKeyPlaybackService
import com.lowkey.music.player.service.RadioProvider
import com.lowkey.music.player.service.StreamResolver
import com.lowkey.music.ui.theme.ArtworkPaletteExtractor
import com.lowkey.music.ui.theme.DynamicTrackPalette
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

data class PlaybackState(
    val currentTrack: Track? = null,
    val queue: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val infiniteRadioEnabled: Boolean = true,
    val isFetchingRadio: Boolean = false,
    val formatInfo: AudioStreamFormatInfo = AudioStreamFormatInfo(),
    val dynamicPalette: DynamicTrackPalette = DynamicTrackPalette.Default,
    val sleepTimerRemainingMs: Long? = null,
    val playbackError: String? = null
)

@Singleton
class PlayerController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val audioFormatMonitor: AudioFormatMonitor,
    private val lowKeyDao: LowKeyDao,
    private val radioProvider: RadioProvider,
    private val streamResolver: StreamResolver,
    private val preferencesRepository: UserPreferencesRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _seekRevision = MutableStateFlow(0L)
    val seekRevision: StateFlow<Long> = _seekRevision.asStateFlow()

    var isJamGuestMode: Boolean
        get() = audioFormatMonitor.isJamGuestMode
        set(value) {
            audioFormatMonitor.isJamGuestMode = value
        }

    private var controller: MediaController? = null
    private var isConnectingController: Boolean = false
    private var controllerConnectRetries: Int = 0
    private var pendingControllerAction: ((MediaController) -> Unit)? = null

    private var positionTickerJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var prewarmJob: Job? = null
    private var lastPaletteArtworkUrl: String? = null

    private var activeTrackForStats: Track? = null
    private var accumulatedListenMs: Long = 0L
    private var lastTickTimestampMs: Long = 0L

    init {
        connectController()
        scope.launch {
            audioFormatMonitor.formatInfo.collectLatest { info ->
                _state.update { it.copy(formatInfo = info) }
            }
        }
        scope.launch {
            audioFormatMonitor.playbackError.collectLatest { err ->
                _state.update { it.copy(playbackError = err) }
            }
        }
        scope.launch {
            audioFormatMonitor.isFetchingRadio.collectLatest { fetching ->
                _state.update { it.copy(isFetchingRadio = fetching) }
            }
        }
        scope.launch {
            preferencesRepository.audioSettings.collectLatest { settings ->
                _state.update { it.copy(infiniteRadioEnabled = settings.infiniteRadioEnabled) }
            }
        }
    }

    private fun connectController() {
        if (controller != null || isConnectingController) return
        isConnectingController = true
        scope.launch {
            try {
                val token = SessionToken(
                    context,
                    ComponentName(context, LowKeyPlaybackService::class.java)
                )
                val mc = MediaController.Builder(context, token)
                    .setListener(object : MediaController.Listener {
                        override fun onDisconnected(disconnected: MediaController) {
                            if (controller === disconnected) {
                                controller = null
                                connectController()
                            }
                        }
                    })
                    .buildAsync()
                    .await()
                controller = mc
                controllerConnectRetries = 0
                mc.addListener(controllerListener)
                val pending = pendingControllerAction
                pendingControllerAction = null
                if (pending != null) {
                    pending(mc)
                } else {
                    syncFromController(mc)
                }
                startPositionTicker()
            } catch (_: Throwable) {
                if (controllerConnectRetries < 2) {
                    controllerConnectRetries++
                    delay(400L * controllerConnectRetries)
                    isConnectingController = false
                    connectController()
                    return@launch
                }
            } finally {
                isConnectingController = false
            }
        }
    }

    private inline fun withController(crossinline action: (MediaController) -> Unit) {
        val mc = controller
        if (mc != null && mc.isConnected) {
            action(mc)
        } else {
            controller = null
            pendingControllerAction = { connected -> action(connected) }
            connectController()
        }
    }

    private val controllerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val rebuildQueue = events.containsAny(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_PLAYLIST_METADATA_CHANGED
            )
            syncFromController(player, rebuildQueue = rebuildQueue)
        }
    }

    private fun syncFromController(player: Player, rebuildQueue: Boolean = true) {
        val existingQueue = _state.value.queue
        val items = if (rebuildQueue || existingQueue.size != player.mediaItemCount) {
            (0 until player.mediaItemCount).map { idx ->
                player.getMediaItemAt(idx).toDomainTrack()
            }
        } else {
            existingQueue
        }
        val currentIdx = player.currentMediaItemIndex.takeIf { it in items.indices } ?: -1
        val currentTrack = items.getOrNull(currentIdx)
        val duration = player.duration.takeIf { it > 0L } ?: currentTrack?.durationMs ?: 0L

        if (activeTrackForStats?.id != currentTrack?.id || !player.isPlaying) {
            flushListenStats()
        }
        if (player.isPlaying && currentTrack != null) {
            activeTrackForStats = currentTrack
            if (lastTickTimestampMs == 0L) lastTickTimestampMs = System.currentTimeMillis()
        } else {
            lastTickTimestampMs = 0L
        }

        val curPos = player.currentPosition.coerceAtLeast(0L)
        if (_positionMs.value != curPos) {
            _positionMs.value = curPos
        }
        val isBufferingNow = player.playbackState == Player.STATE_BUFFERING && player.playWhenReady
        _state.update { prev ->
            prev.copy(
                currentTrack = currentTrack,
                queue = items,
                currentIndex = currentIdx,
                isPlaying = player.isPlaying,
                isBuffering = isBufferingNow,
                durationMs = duration,
                shuffleEnabled = player.shuffleModeEnabled,
                repeatMode = player.repeatMode
            )
        }

        if (currentIdx >= 0 && items.isNotEmpty()) {
            prewarmQueueAhead(items, currentIdx)
        }

        val artUrl = currentTrack?.artworkUrl
        if (artUrl != lastPaletteArtworkUrl) {
            lastPaletteArtworkUrl = artUrl
            val nextArtUrl = items.getOrNull(currentIdx + 1)?.artworkUrl
            scope.launch {
                val palette = ArtworkPaletteExtractor.extract(context, artUrl)
                _state.update { it.copy(dynamicPalette = palette) }
                // Pre-extract next track's palette so transitions morph ambient glow instantaneously
                if (!nextArtUrl.isNullOrBlank() && nextArtUrl != artUrl) {
                    ArtworkPaletteExtractor.extract(context, nextArtUrl)
                }
            }
        }
    }

    private fun startPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = scope.launch {
            while (isActive) {
                val mc = controller
                if (mc != null && mc.isPlaying) {
                    val now = System.currentTimeMillis()
                    if (lastTickTimestampMs > 0L) {
                        val delta = (now - lastTickTimestampMs).coerceIn(0L, 1_500L)
                        accumulatedListenMs += delta
                        if (accumulatedListenMs >= 20_000L) {
                            flushListenStats()
                        }
                    }
                    lastTickTimestampMs = now

                    val pos = mc.currentPosition.coerceAtLeast(0L)
                    if (_positionMs.value != pos) {
                        _positionMs.value = pos
                    }
                    val newDuration = mc.duration
                    if (newDuration > 0L && newDuration != _state.value.durationMs) {
                        _state.update { it.copy(durationMs = newDuration) }
                    }
                }
                delay(200L)
            }
        }
    }

    private fun flushListenStats() {
        val track = activeTrackForStats ?: return
        val listened = accumulatedListenMs
        accumulatedListenMs = 0L
        lastTickTimestampMs = 0L
        if (listened < 4_000L) return

        scope.launch(Dispatchers.IO) {
            runCatching {
                lowKeyDao.insertListenEvent(
                    ListenEventEntity(
                        trackId = track.id,
                        title = track.title,
                        artist = track.artist,
                        album = track.album,
                        artworkUrl = track.artworkUrl,
                        timestampMs = System.currentTimeMillis(),
                        listenedDurationMs = listened
                    )
                )
            }
        }
    }

    /**
     * Clears the player queue, plays ONLY [track] immediately, and asynchronously appends
     * YouTube Music Up Next / Radio recommendations (`RDAMVM<videoId>`) behind it.
     * Used for Search results, Quick Picks, and Genre single-track taps.
     */
    fun playSingleTrackWithRadio(track: Track) {
        playQueue(listOf(track), 0)
        if (!isJamGuestMode && !track.id.startsWith("local_ms_")) {
            audioFormatMonitor.requestRadioFill(track, force = true, advanceWhenReady = false)
        }
    }

    fun playTrack(track: Track, contextQueue: List<Track> = listOf(track)) {
        val queue = if (contextQueue.any { it.id == track.id }) contextQueue else listOf(track) + contextQueue
        val startIndex = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        playQueue(queue, startIndex)

        // If playing a single track (or short context), automatically build a taste-matched YouTube Music radio queue
        if (!isJamGuestMode && queue.size <= 3 && _state.value.infiniteRadioEnabled && !track.id.startsWith("local_ms_")) {
            audioFormatMonitor.requestRadioFill(track, force = true, advanceWhenReady = false)
        }
    }

    fun startInfiniteRadio(seedTrack: Track) {
        scope.launch {
            preferencesRepository.setInfiniteRadio(true)
        }
        playQueue(listOf(seedTrack), 0)
        audioFormatMonitor.requestRadioFill(seedTrack, force = true, advanceWhenReady = false)
    }

    fun toggleInfiniteRadio() {
        val next = !_state.value.infiniteRadioEnabled
        scope.launch {
            preferencesRepository.setInfiniteRadio(next)
        }
        if (next) {
            val current = _state.value.currentTrack
            if (current != null && !current.id.startsWith("local_ms_") && _state.value.queue.size - _state.value.currentIndex <= 4) {
                audioFormatMonitor.requestRadioFill(current, force = true, advanceWhenReady = false)
            }
        }
    }

    private fun prewarmQueueAhead(queue: List<Track>, currentIndex: Int) {
        val upcoming = buildList {
            for (offset in 1..3) {
                val track = queue.getOrNull(currentIndex + offset) ?: continue
                if (!track.id.startsWith("local_ms_") && track.localFilePath.isNullOrBlank() && track.contentUri.isNullOrBlank()) {
                    audioFormatMonitor.registerTrackHint(track.id, track.title, track.artist)
                    add(track.id)
                }
            }
        }
        if (upcoming.isEmpty()) return
        prewarmJob?.cancel()
        prewarmJob = scope.launch(Dispatchers.IO) {
            upcoming.forEach { id ->
                runCatching { streamResolver.prewarmStream(id) }
            }
        }
    }

    fun retryCurrentTrack() {
        audioFormatMonitor.reportPlaybackError(null)
        withController { mc ->
            mc.currentMediaItem?.mediaId?.let { id ->
                streamResolver.clearFailedClients(id)
                streamResolver.invalidateStream(id)
            }
            mc.prepare()
            mc.play()
        }
    }

    fun playQueue(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        audioFormatMonitor.reportPlaybackError(null)
        val seenIds = HashSet<String>()
        val seenKeys = HashSet<String>()
        val targetStartId = tracks.getOrNull(startIndex)?.id
        val deduped = tracks.filter { t ->
            val k = normalizeTrackKey(t)
            seenIds.add(t.id) && seenKeys.add(k)
        }.ifEmpty { tracks }
        val resolvedStart = deduped.indexOfFirst { it.id == targetStartId }.takeIf { it >= 0 }
            ?: startIndex.coerceIn(0, deduped.lastIndex)

        val targetTrack = deduped[resolvedStart]
        deduped.forEach { t ->
            audioFormatMonitor.registerTrackHint(t.id, t.title, t.artist)
            audioFormatMonitor.registerLocalSource(t.id, t.contentUri, t.localFilePath)
        }

        // Optimistic immediate UI update so tapping a song feels instantaneous
        _positionMs.value = 0L
        _state.update { prev ->
            prev.copy(
                currentTrack = targetTrack,
                queue = deduped,
                currentIndex = resolvedStart,
                isBuffering = true,
                durationMs = targetTrack.durationMs,
                playbackError = null
            )
        }

        scope.launch(Dispatchers.IO) {
            lowKeyDao.upsertTracksPreservingLocalState(deduped.map { TrackEntity.fromDomain(it) })
        }
        prewarmQueueAhead(deduped, resolvedStart - 1)

        withController { mc ->
            val mediaItems = deduped.map { it.toMediaItem() }
            mc.setMediaItems(mediaItems, resolvedStart, 0L)
            mc.prepare()
            mc.play()
        }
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

    fun enqueueNext(track: Track) {
        withController { mc ->
            val insertIdx = (mc.currentMediaItemIndex + 1).coerceAtMost(mc.mediaItemCount)
            mc.addMediaItem(insertIdx, track.toMediaItem())
            scope.launch(Dispatchers.IO) {
                runCatching { streamResolver.prewarmStream(track.id) }
            }
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val mc = controller ?: return
        if (fromIndex in 0 until mc.mediaItemCount && toIndex in 0 until mc.mediaItemCount && fromIndex != toIndex) {
            mc.moveMediaItem(fromIndex, toIndex)
        }
    }

    fun removeQueueItem(index: Int) {
        val mc = controller ?: return
        if (index in 0 until mc.mediaItemCount) {
            mc.removeMediaItem(index)
        }
    }

    fun jumpToQueueIndex(index: Int) {
        audioFormatMonitor.reportPlaybackError(null)
        withController { mc ->
            if (index in 0 until mc.mediaItemCount) {
                mc.seekTo(index, 0L)
                mc.prepare()
                mc.play()
            }
        }
    }

    fun togglePlayPause() {
        audioFormatMonitor.reportPlaybackError(null)
        withController { mc ->
            when {
                mc.playbackState == Player.STATE_IDLE -> {
                    mc.currentMediaItem?.mediaId?.let { id ->
                        streamResolver.invalidateStream(id)
                    }
                    mc.prepare()
                    mc.play()
                }
                mc.playbackState == Player.STATE_ENDED -> {
                    mc.seekTo(0L)
                    mc.prepare()
                    mc.play()
                }
                mc.playWhenReady -> mc.pause()
                else -> mc.play()
            }
        }
    }

    fun setPlayWhenReady(play: Boolean) {
        withController { mc ->
            if (play) {
                audioFormatMonitor.reportPlaybackError(null)
                if (mc.playbackState == Player.STATE_IDLE) {
                    mc.prepare()
                } else if (mc.playbackState == Player.STATE_ENDED) {
                    mc.seekTo(0L)
                    mc.prepare()
                }
                mc.play()
            } else if (mc.playWhenReady || mc.isPlaying) {
                mc.pause()
            }
        }
    }

    fun syncFromJam(
        tracks: List<Track>,
        startIndex: Int,
        positionMs: Long,
        shouldPlay: Boolean
    ) {
        if (tracks.isEmpty()) return
        withController { mc ->
            val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
            val mediaItems = tracks.map { it.toMediaItem() }
            mc.setMediaItems(mediaItems, safeIdx, positionMs.coerceAtLeast(0L))
            mc.prepare()
            mc.playWhenReady = shouldPlay
        }
    }

    fun appendToQueueEnd(track: Track) {
        withController { mc ->
            mc.addMediaItem(track.toMediaItem())
        }
    }

    fun seekTo(positionMs: Long) {
        val mc = controller ?: return
        val clamped = positionMs.coerceAtLeast(0L)
        mc.seekTo(clamped)
        _positionMs.value = clamped
        _seekRevision.value = System.currentTimeMillis()
    }

    fun skipNext() {
        audioFormatMonitor.reportPlaybackError(null)
        withController { mc ->
            if (mc.hasNextMediaItem()) {
                mc.seekToNextMediaItem()
                if (mc.playbackState == Player.STATE_IDLE) {
                    mc.prepare()
                }
                mc.play()
            } else if (!isJamGuestMode && _state.value.infiniteRadioEnabled) {
                val cur = _state.value.currentTrack ?: return@withController
                if (!cur.id.startsWith("local_ms_")) {
                    audioFormatMonitor.requestRadioFill(cur, force = true, advanceWhenReady = true)
                }
            }
        }
    }

    fun skipPrevious(forcePrevious: Boolean = false) {
        audioFormatMonitor.reportPlaybackError(null)
        withController { mc ->
            if (!forcePrevious && mc.currentPosition > 3_500L) {
                mc.seekTo(0L)
            } else if (mc.hasPreviousMediaItem()) {
                mc.seekToPreviousMediaItem()
                if (mc.playbackState == Player.STATE_IDLE) {
                    mc.prepare()
                }
                mc.play()
            } else {
                mc.seekTo(0L)
            }
        }
    }

    fun toggleShuffle() {
        val mc = controller ?: return
        mc.shuffleModeEnabled = !mc.shuffleModeEnabled
    }

    fun cycleRepeatMode() {
        val mc = controller ?: return
        mc.repeatMode = when (mc.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun setSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        if (minutes == null || minutes <= 0) {
            _state.update { it.copy(sleepTimerRemainingMs = null) }
            return
        }
        sleepTimerJob = scope.launch {
            var remaining = minutes * 60_000L
            while (remaining > 0 && isActive) {
                _state.update { it.copy(sleepTimerRemainingMs = remaining) }
                delay(1_000L)
                remaining -= 1_000L
            }
            _state.update { it.copy(sleepTimerRemainingMs = null) }
            controller?.pause()
        }
    }

    private fun Track.toMediaItem(): MediaItem {
        audioFormatMonitor.registerLocalSource(id, contentUri, localFilePath)
        audioFormatMonitor.registerTrackHint(id, title, artist)
        return LowKeyPlaybackService.TrackToMediaItem(
            id = id,
            title = title,
            artist = artist,
            artistId = artistId,
            album = album,
            artworkUrl = artworkUrl,
            durationMs = durationMs,
            badge = audioQualityBadge,
            contentUri = contentUri,
            localFilePath = localFilePath,
            genre = genre
        )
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
}
