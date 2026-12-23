package com.lowkey.music.player.service

import com.lowkey.music.domain.model.AudioQualityTier
import com.lowkey.music.domain.model.AudioStreamFormatInfo
import com.lowkey.music.domain.model.StreamSource
import com.lowkey.music.domain.model.Track
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class RadioQueueRequest(
    val seedTrack: Track,
    val force: Boolean = false,
    val advanceWhenReady: Boolean = false
)

interface StreamResolver {
    suspend fun resolveStream(trackId: String): StreamSource?
    suspend fun resolveDownloadStream(
        trackId: String,
        excludedClients: Set<String> = emptySet()
    ): StreamSource? = resolveStream(trackId)
    suspend fun prewarmStream(trackId: String) {}
    fun invalidateStream(trackId: String, failedClient: String? = null, isHardError: Boolean = false) {}
    fun clearFailedClients(trackId: String) {}
    fun reportClientSuccess(trackId: String, clientName: String?) {}
    fun invalidateAllCachedStreams() {}
}

interface RadioProvider {
    suspend fun getTasteMatchedRadio(
        seedTrack: Track,
        excludeIds: Set<String> = emptySet(),
        bypassCache: Boolean = false
    ): List<Track>
}

@Singleton
class AudioFormatMonitor @Inject constructor() {
    private val _formatInfo = MutableStateFlow(AudioStreamFormatInfo())
    val formatInfo: StateFlow<AudioStreamFormatInfo> = _formatInfo.asStateFlow()

    private val _playbackError = MutableStateFlow<String?>(null)
    val playbackError: StateFlow<String?> = _playbackError.asStateFlow()

    private val _isFetchingRadio = MutableStateFlow(false)
    val isFetchingRadio: StateFlow<Boolean> = _isFetchingRadio.asStateFlow()

    private val _radioRequests = MutableSharedFlow<RadioQueueRequest>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val radioRequests: SharedFlow<RadioQueueRequest> = _radioRequests.asSharedFlow()

    @Volatile
    var isJamGuestMode: Boolean = false

    private val resolvedStreams = ConcurrentHashMap<String, StreamSource>()
    private val localSourceHints = ConcurrentHashMap<String, Pair<String?, String?>>()
    private val trackHints = ConcurrentHashMap<String, Pair<String, String>>()

    fun setFetchingRadio(fetching: Boolean) {
        _isFetchingRadio.value = fetching
    }

    fun requestRadioFill(
        seedTrack: Track,
        force: Boolean = false,
        advanceWhenReady: Boolean = false
    ) {
        _radioRequests.tryEmit(
            RadioQueueRequest(
                seedTrack = seedTrack,
                force = force,
                advanceWhenReady = advanceWhenReady
            )
        )
    }

    fun registerLocalSource(trackId: String, contentUri: String?, localFilePath: String?) {
        if (!contentUri.isNullOrBlank() || !localFilePath.isNullOrBlank()) {
            localSourceHints[trackId] = contentUri to localFilePath
        }
    }

    fun registerTrackHint(trackId: String, title: String, artist: String) {
        if (trackId.isNotBlank() && title.isNotBlank()) {
            trackHints[trackId] = title to artist
        }
    }

    fun getTrackHint(trackId: String): Pair<String, String>? = trackHints[trackId]

    fun getLocalSourceHint(trackId: String): Pair<String?, String?>? = localSourceHints[trackId]

    fun clearResolvedStream(trackId: String) {
        resolvedStreams.remove(trackId)
    }

    fun reportPlaybackError(message: String?) {
        _playbackError.value = message
    }

    @Volatile
    var activeTrackId: String? = null

    @Volatile
    var isEnhancedActive: Boolean = true

    @Volatile
    var activeQualityTier: AudioQualityTier = AudioQualityTier.MAXIMUM

    fun recordResolvedStream(trackId: String, source: StreamSource) {
        resolvedStreams[trackId] = source
        if (activeTrackId == null || activeTrackId == trackId) {
            emitFromStream(source)
        }
    }

    fun onActiveTrackChanged(trackId: String) {
        activeTrackId = trackId
        resolvedStreams[trackId]?.let { emitFromStream(it) }
    }

    fun getResolvedStream(trackId: String?): StreamSource? = trackId?.let { resolvedStreams[it] }

    fun updateFormat(info: AudioStreamFormatInfo) {
        _formatInfo.value = info.copy(isEnhanced = isEnhancedActive)
    }

    fun setEnhancementEnabled(enabled: Boolean) {
        isEnhancedActive = enabled
        _formatInfo.value = _formatInfo.value.copy(isEnhanced = enabled)
    }

    fun setPreferredQualityTier(tier: AudioQualityTier) {
        activeQualityTier = tier
        _formatInfo.value = _formatInfo.value.copy(qualityTier = tier)
    }

    private fun emitFromStream(source: StreamSource) {
        val khz = if (source.sampleRateHz % 1000 == 0) {
            "${source.sampleRateHz / 1000}kHz"
        } else {
            "%.1fkHz".format(source.sampleRateHz / 1000f)
        }
        val bitDepth = if (source.isHiRes) "24-BIT / " else ""
        val isOffline = source.codecLabel.startsWith("OFFLINE", ignoreCase = true)
        _formatInfo.value = AudioStreamFormatInfo(
            badgeLabel = source.codecLabel,
            detailReadout = "$bitDepth$khz • ${source.bitrateKbps} kbps",
            isHiRes = source.isHiRes,
            isEnhanced = isEnhancedActive,
            codec = when {
                source.mimeType.contains("opus", true) -> "Opus"
                source.mimeType.contains("flac", true) -> "FLAC"
                else -> "AAC"
            },
            sampleRateHz = source.sampleRateHz,
            bitrateKbps = source.bitrateKbps,
            qualityTier = source.qualityTier,
            isOffline = isOffline
        )
    }
}
