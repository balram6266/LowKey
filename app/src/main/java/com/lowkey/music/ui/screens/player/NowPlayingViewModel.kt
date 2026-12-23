package com.lowkey.music.ui.screens.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lowkey.music.data.local.db.LowKeyDao
import com.lowkey.music.data.local.prefs.AudioSettings
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import com.lowkey.music.data.repository.LyricsRepository
import com.lowkey.music.data.repository.TrackDownloadManager
import com.lowkey.music.data.repository.YouTubeMusicRepository
import com.lowkey.music.domain.model.AudioQualityTier
import com.lowkey.music.domain.model.DolbyAtmosMode
import com.lowkey.music.domain.model.DownloadProgress
import com.lowkey.music.domain.model.DownloadStatus
import com.lowkey.music.domain.model.EqState
import com.lowkey.music.domain.model.EqualizerPreset
import com.lowkey.music.domain.model.SyncedLyrics
import com.lowkey.music.domain.model.Track
import com.lowkey.music.player.PlaybackState
import com.lowkey.music.player.PlayerController
import com.lowkey.music.player.dsp.AudioEffectsController
import com.lowkey.music.player.dsp.SpatializerStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NowPlayingViewModel @Inject constructor(
    private val playerController: PlayerController,
    private val lyricsRepository: LyricsRepository,
    private val youTubeMusicRepository: YouTubeMusicRepository,
    private val downloadManager: TrackDownloadManager,
    private val preferencesRepository: UserPreferencesRepository,
    private val lowKeyDao: LowKeyDao,
    private val audioEffectsController: AudioEffectsController
) : ViewModel() {

    val playbackState: StateFlow<PlaybackState> = playerController.state
    val positionMs: StateFlow<Long> = playerController.positionMs
    val downloadsState: StateFlow<Map<String, DownloadProgress>> = downloadManager.downloads
    val spatializerStatus: StateFlow<SpatializerStatus> = audioEffectsController.spatializerStatus

    val eqState: StateFlow<EqState> = preferencesRepository.eqState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EqState())

    val audioSettings: StateFlow<AudioSettings> = preferencesRepository.audioSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AudioSettings())

    fun isOnWifi(): Boolean = youTubeMusicRepository.isCurrentlyOnWifi()

    val isCurrentTrackLiked: StateFlow<Boolean> = playbackState
        .map { it.currentTrack?.id }
        .distinctUntilChanged()
        .flatMapLatest { trackId ->
            if (trackId == null) flowOf(false)
            else lowKeyDao.observeLikedTracks().map { list -> list.any { it.id == trackId } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val isCurrentTrackDownloaded: StateFlow<Boolean> = playbackState
        .map { it.currentTrack?.id }
        .distinctUntilChanged()
        .flatMapLatest { trackId ->
            if (trackId == null) flowOf(false)
            else lowKeyDao.observeDownloadedTracks().map { list -> list.any { it.id == trackId } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val _lyrics = MutableStateFlow<SyncedLyrics?>(null)
    val lyrics: StateFlow<SyncedLyrics?> = _lyrics.asStateFlow()

    private val _isLyricsLoading = MutableStateFlow(false)
    val isLyricsLoading: StateFlow<Boolean> = _isLyricsLoading.asStateFlow()

    private val _isDownloading = MutableStateFlow(false)
    val isDownloading: StateFlow<Boolean> = _isDownloading.asStateFlow()

    init {
        viewModelScope.launch {
            playbackState
                .map { it.currentTrack }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collectLatest { track ->
                    if (track == null) {
                        _lyrics.value = null
                        _isLyricsLoading.value = false
                    } else {
                        _isLyricsLoading.value = true
                        _lyrics.value = lyricsRepository.getLyricsForTrack(track)
                        _isLyricsLoading.value = false
                    }
                }
        }
    }

    fun togglePlayPause() = playerController.togglePlayPause()
    fun retryCurrentTrack() = playerController.retryCurrentTrack()
    fun seekTo(ms: Long) = playerController.seekTo(ms)
    fun skipNext() = playerController.skipNext()
    fun skipPrevious(forcePrevious: Boolean = false) = playerController.skipPrevious(forcePrevious)
    fun toggleShuffle() = playerController.toggleShuffle()
    fun cycleRepeat() = playerController.cycleRepeatMode()
    fun toggleInfiniteRadio() = playerController.toggleInfiniteRadio()
    fun moveQueueItem(from: Int, to: Int) = playerController.moveQueueItem(from, to)
    fun removeQueueItem(index: Int) = playerController.removeQueueItem(index)
    fun jumpToQueueIndex(index: Int) = playerController.jumpToQueueIndex(index)
    fun setSleepTimer(minutes: Int?) = playerController.setSleepTimer(minutes)

    fun toggleLike() {
        val track = playbackState.value.currentTrack ?: return
        viewModelScope.launch {
            youTubeMusicRepository.toggleLike(track)
        }
    }

    fun downloadCurrentTrack() {
        val track = playbackState.value.currentTrack ?: return
        if (isCurrentTrackDownloaded.value) {
            viewModelScope.launch { downloadManager.deleteDownload(track.id) }
            return
        }
        val active = downloadsState.value[track.id]?.status == DownloadStatus.DOWNLOADING
        if (active) return
        downloadManager.startDownload(track)
    }

    fun deleteCurrentDownload() {
        val track = playbackState.value.currentTrack ?: return
        viewModelScope.launch { downloadManager.deleteDownload(track.id) }
    }

    fun setEqEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.saveEqState(eqState.value.copy(equalizerEnabled = enabled))
        }
    }

    fun selectEqPreset(preset: EqualizerPreset) {
        viewModelScope.launch {
            val nextBands = if (preset == EqualizerPreset.CUSTOM) eqState.value.bandsDb else preset.bandsDb
            preferencesRepository.saveEqState(
                eqState.value.copy(
                    equalizerEnabled = true,
                    preset = preset,
                    bandsDb = nextBands
                )
            )
        }
    }

    fun updateEqBand(index: Int, gainDb: Float) {
        val current = eqState.value
        if (index !in current.bandsDb.indices) return
        val updated = current.bandsDb.toMutableList().apply {
            this[index] = gainDb.coerceIn(-12f, 12f)
        }
        viewModelScope.launch {
            preferencesRepository.saveEqState(
                current.copy(
                    equalizerEnabled = true,
                    preset = EqualizerPreset.CUSTOM,
                    bandsDb = updated
                )
            )
        }
    }

    fun setBassBoostEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.saveEqState(eqState.value.copy(bassBoostEnabled = enabled))
        }
    }

    fun setBassBoost(strength: Float) {
        viewModelScope.launch {
            preferencesRepository.saveEqState(
                eqState.value.copy(bassBoostEnabled = true, bassBoostStrength = strength.coerceIn(0f, 1f))
            )
        }
    }

    fun setVirtualizer(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.saveEqState(eqState.value.copy(dolbyAtmosEnabled = enabled))
        }
    }

    fun setAtmosMode(mode: DolbyAtmosMode) {
        viewModelScope.launch {
            preferencesRepository.saveEqState(
                eqState.value.copy(dolbyAtmosEnabled = true, atmosMode = mode)
            )
        }
    }

    fun setWifiQuality(tier: AudioQualityTier) {
        viewModelScope.launch { preferencesRepository.setWifiQuality(tier) }
    }

    fun setMobileQuality(tier: AudioQualityTier) {
        viewModelScope.launch { preferencesRepository.setMobileQuality(tier) }
    }

    fun setAudioEnhancement(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAudioEnhancement(enabled) }
    }

    fun setAudioNormalization(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAudioNormalization(enabled) }
    }

    fun setSkipSilence(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setSkipSilence(enabled) }
    }
}
