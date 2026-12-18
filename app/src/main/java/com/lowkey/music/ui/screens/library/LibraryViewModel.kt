package com.lowkey.music.ui.screens.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lowkey.music.data.local.prefs.AudioSettings
import com.lowkey.music.data.local.prefs.LocalProfilePhoto
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import com.lowkey.music.data.repository.ActiveDownloadItem
import com.lowkey.music.data.repository.LocalAudioScanner
import com.lowkey.music.data.repository.TrackDownloadManager
import com.lowkey.music.data.repository.YouTubeMusicRepository
import com.lowkey.music.domain.model.AudioQualityTier
import com.lowkey.music.domain.model.DownloadProgress
import com.lowkey.music.domain.model.FavoriteArtist
import com.lowkey.music.domain.model.PlaylistSummary
import com.lowkey.music.domain.model.Track
import com.lowkey.music.domain.model.YtMusicAccount
import com.lowkey.music.player.PlaybackState
import com.lowkey.music.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class LibraryTab(val label: String) {
    PLAYLISTS("Playlists"),
    LIKED("Liked Songs"),
    ARTISTS("Artists"),
    DOWNLOADS("Downloads")
}

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: YouTubeMusicRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val playerController: PlayerController,
    private val downloadManager: TrackDownloadManager,
    private val localAudioScanner: LocalAudioScanner
) : ViewModel() {

    val playbackState: StateFlow<PlaybackState> = playerController.state
    val downloadsState: StateFlow<Map<String, DownloadProgress>> = downloadManager.downloads
    val activeDownloadItems: StateFlow<List<ActiveDownloadItem>> = downloadManager.activeDownloadItems
    val failedDownloadItems: StateFlow<List<ActiveDownloadItem>> = downloadManager.failedDownloadItems
    val downloadedTrackIds: StateFlow<Set<String>> = downloadManager.downloadedTrackIds

    val account: StateFlow<YtMusicAccount> = preferencesRepository.ytMusicAccount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), YtMusicAccount())

    val localProfilePhoto: StateFlow<LocalProfilePhoto> = preferencesRepository.localProfilePhoto
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LocalProfilePhoto())

    val audioSettings: StateFlow<AudioSettings> = preferencesRepository.audioSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AudioSettings())

    val playlists: StateFlow<List<PlaylistSummary>> = repository.playlists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val likedTracks: StateFlow<List<Track>> = repository.likedTracks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val downloadedTracks: StateFlow<List<Track>> = repository.downloadedTracks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _scannedLocalTracks = MutableStateFlow<List<Track>>(emptyList())
    private val _hasLocalAudioPermission = MutableStateFlow(localAudioScanner.hasReadAudioPermission())
    val hasLocalAudioPermission: StateFlow<Boolean> = _hasLocalAudioPermission.asStateFlow()

    val offlineTracks: StateFlow<List<Track>> = combine(
        downloadedTracks,
        _scannedLocalTracks
    ) { downloaded, scanned ->
        localAudioScanner.mergeOfflineTracks(downloaded, scanned)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val historyTracks: StateFlow<List<Track>> = repository.listeningHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val favoriteArtists: StateFlow<List<FavoriteArtist>> = repository.favoriteArtists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selectedTab = MutableStateFlow(LibraryTab.PLAYLISTS)
    val selectedTab: StateFlow<LibraryTab> = _selectedTab.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _usedStorageBytes = MutableStateFlow(0L)
    val usedStorageBytes: StateFlow<Long> = _usedStorageBytes.asStateFlow()

    private val _availableStorageBytes = MutableStateFlow(0L)
    val availableStorageBytes: StateFlow<Long> = _availableStorageBytes.asStateFlow()

    init {
        viewModelScope.launch {
            downloadedTracks.collect {
                refreshStorageInfo()
            }
        }
        refreshLocalAudioLibrary()
    }

    fun requiredLocalAudioPermission(): String = localAudioScanner.requiredReadPermission()

    fun refreshLocalAudioLibrary() {
        val granted = localAudioScanner.hasReadAudioPermission()
        _hasLocalAudioPermission.value = granted
        if (!granted) return
        viewModelScope.launch {
            _scannedLocalTracks.value = localAudioScanner.scanDeviceAudio()
        }
    }

    fun refreshStorageInfo() {
        viewModelScope.launch {
            _usedStorageBytes.value = downloadManager.getDownloadedStorageBytesAsync()
            _availableStorageBytes.value = downloadManager.getAvailableDeviceStorageBytesAsync()
        }
    }

    fun selectTab(tab: LibraryTab) {
        _selectedTab.value = tab
    }

    fun onCookieCaptured(cookieHeader: String, onSynced: () -> Unit = {}) {
        viewModelScope.launch {
            _isSyncing.value = true
            runCatching {
                repository.syncAccountAndLibrary(cookieHeader)
            }
            _isSyncing.value = false
            onSynced()
        }
    }

    fun syncNow(onSynced: () -> Unit = {}) {
        val cookie = account.value.cookieHeader ?: return
        onCookieCaptured(cookie, onSynced)
    }

    fun disconnectAccount() {
        viewModelScope.launch {
            preferencesRepository.clearYtMusicAccount()
        }
    }

    fun playTrack(track: Track, queue: List<Track>) {
        playerController.playTrack(track, queue)
    }

    fun playAllOffline(shuffled: Boolean = false) {
        val list = offlineTracks.value
        if (list.isEmpty()) return
        playerController.playQueue(if (shuffled) list.shuffled() else list, 0)
    }

    fun playPlaylist(playlistId: String) {
        viewModelScope.launch {
            val tracks = repository.getPlaylistTracks(playlistId)
            if (tracks.isNotEmpty()) {
                playerController.playQueue(tracks, 0)
            }
        }
    }

    fun setWifiQuality(tier: AudioQualityTier) {
        viewModelScope.launch { preferencesRepository.setWifiQuality(tier) }
    }

    fun setMobileQuality(tier: AudioQualityTier) {
        viewModelScope.launch { preferencesRepository.setMobileQuality(tier) }
    }

    fun setSkipSilence(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setSkipSilence(enabled) }
    }

    fun setAudioNormalization(enabled: Boolean) {
        viewModelScope.launch { preferencesRepository.setAudioNormalization(enabled) }
    }

    fun downloadTrack(track: Track) {
        downloadManager.startDownload(track)
    }

    fun cancelDownload(trackId: String) {
        downloadManager.cancelDownload(trackId)
    }

    fun dismissFailedDownload(trackId: String) {
        downloadManager.dismissFailedDownload(trackId)
    }

    fun deleteDownload(trackId: String) {
        viewModelScope.launch { downloadManager.deleteDownload(trackId) }
    }

    fun deleteAllDownloads() {
        viewModelScope.launch { downloadManager.deleteAllDownloads() }
    }

    fun createPlaylist(title: String) {
        if (title.isBlank()) return
        viewModelScope.launch {
            repository.createLocalPlaylist(title)
        }
    }

    fun addTrackToPlaylist(playlistId: String, track: Track) {
        viewModelScope.launch {
            repository.addTrackToPlaylist(playlistId, track)
        }
    }

    fun createPlaylistAndAddTrack(title: String, track: Track) {
        if (title.isBlank()) return
        viewModelScope.launch {
            val playlist = repository.createLocalPlaylist(title)
            repository.addTrackToPlaylist(playlist.id, track)
        }
    }
}
