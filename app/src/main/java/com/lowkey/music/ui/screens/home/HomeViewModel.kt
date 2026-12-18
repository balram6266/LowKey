package com.lowkey.music.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lowkey.music.data.local.prefs.LocalProfilePhoto
import com.lowkey.music.data.local.prefs.UserPreferencesRepository
import com.lowkey.music.data.repository.ActiveDownloadItem
import com.lowkey.music.data.repository.LocalAudioScanner
import com.lowkey.music.data.repository.TrackDownloadManager
import com.lowkey.music.data.repository.YouTubeMusicRepository
import com.lowkey.music.domain.model.DownloadProgress
import com.lowkey.music.domain.model.EditorialSection
import com.lowkey.music.domain.model.ReelsCategory
import com.lowkey.music.domain.model.SearchResults
import com.lowkey.music.domain.model.Track
import com.lowkey.music.domain.model.YtMusicAccount
import com.lowkey.music.player.PlaybackState
import com.lowkey.music.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ExploreCategoryState(
    val title: String,
    val subtitle: String,
    val isLoading: Boolean = true,
    val results: SearchResults = SearchResults()
)

data class ReelsExploreState(
    val selectedCategory: ReelsCategory = ReelsCategory.ALL,
    val isLoading: Boolean = true,
    val tracks: List<Track> = emptyList()
)

data class HomeUiState(
    val isLoading: Boolean = true,
    val isRefreshingRecommendations: Boolean = false,
    val sections: List<EditorialSection> = emptyList(),
    val exploreState: ExploreCategoryState? = null,
    val reelsState: ReelsExploreState? = null,
    val errorMessage: String? = null
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: YouTubeMusicRepository,
    private val playerController: PlayerController,
    private val downloadManager: TrackDownloadManager,
    private val localAudioScanner: LocalAudioScanner,
    preferencesRepository: UserPreferencesRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    val playbackState: StateFlow<PlaybackState> = playerController.state
    val downloadsState: StateFlow<Map<String, DownloadProgress>> = downloadManager.downloads
    val activeDownloadItems: StateFlow<List<ActiveDownloadItem>> = downloadManager.activeDownloadItems
    val downloadedTrackIds: StateFlow<Set<String>> = downloadManager.downloadedTrackIds
    val downloadedTracks: StateFlow<List<Track>> = repository.downloadedTracks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val isOnline: StateFlow<Boolean> = repository.observeIsOnline()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    val accountState: StateFlow<YtMusicAccount> = preferencesRepository.ytMusicAccount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), YtMusicAccount())
    val localProfilePhoto: StateFlow<LocalProfilePhoto> = preferencesRepository.localProfilePhoto
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LocalProfilePhoto())

    private val _scannedLocalTracks = MutableStateFlow<List<Track>>(emptyList())
    val offlineTracks: StateFlow<List<Track>> = kotlinx.coroutines.flow.combine(
        downloadedTracks,
        _scannedLocalTracks
    ) { downloaded, scanned ->
        localAudioScanner.mergeOfflineTracks(downloaded, scanned)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        viewModelScope.launch {
            val localQuick = runCatching { repository.getQuickLocalHomeFeed() }.getOrDefault(emptyList())
            if (localQuick.isNotEmpty() && _uiState.value.sections.isEmpty()) {
                _uiState.update { it.copy(sections = localQuick) }
            }
        }
        refresh(forceRefresh = false)
        observeCurrentlyPlayingForRecommendations()
        observeConnectivityForAutoRefresh()
        if (localAudioScanner.hasReadAudioPermission()) {
            viewModelScope.launch {
                _scannedLocalTracks.value = localAudioScanner.scanDeviceAudio()
            }
        }
    }

    private fun observeConnectivityForAutoRefresh() {
        viewModelScope.launch {
            isOnline.collect { online ->
                if (online && _uiState.value.sections.isEmpty() && !_uiState.value.isLoading) {
                    refresh(forceRefresh = false)
                }
            }
        }
    }

    fun playAllOffline(shuffled: Boolean = false) {
        val list = offlineTracks.value
        if (list.isEmpty()) return
        playerController.playQueue(if (shuffled) list.shuffled() else list, 0)
    }

    private fun observeCurrentlyPlayingForRecommendations() {
        viewModelScope.launch {
            playerController.state
                .map { it.currentTrack }
                .distinctUntilChanged { a, b -> a?.id == b?.id }
                .collectLatest { currentTrack ->
                    if (currentTrack == null) return@collectLatest
                    kotlinx.coroutines.delay(200L)
                    val recs = runCatching {
                        repository.getTasteMatchedRadio(currentTrack)
                    }.getOrDefault(emptyList()).take(14)
                    if (recs.isNotEmpty()) {
                        val section = EditorialSection(
                            id = "recommended_live_${currentTrack.id}",
                            title = "Recommended For You",
                            subtitle = "Matches ${currentTrack.title} • ${currentTrack.artist}",
                            items = recs
                        )
                        _uiState.update { prev ->
                            val updated = prev.sections.toMutableList()
                            val idx = updated.indexOfFirst { it.title == "Recommended For You" }
                            if (idx >= 0) updated[idx] = section
                            else updated.add(if (updated.isNotEmpty()) 1 else 0, section)
                            prev.copy(sections = updated)
                        }
                    }
                }
        }
    }

    fun refresh(forceRefresh: Boolean = true) {
        viewModelScope.launch {
            val previousQuickPickIds = _uiState.value.sections
                .firstOrNull { it.title == "Quick Picks" }
                ?.items?.map { it.id }?.toSet()
                ?: emptySet()

            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            launch { runCatching { repository.refreshAccountProfileIfConnected() } }
            runCatching {
                repository.getEditorialHomeFeed(
                    forceRefresh = forceRefresh,
                    previousQuickPickIds = previousQuickPickIds
                )
            }.onSuccess { sections ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        sections = sections,
                        errorMessage = if (sections.isEmpty()) "No editorial picks available yet. Pull down to retry." else null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.localizedMessage ?: "Failed to load editorial feed"
                    )
                }
            }
        }
    }

    fun refreshRecommendations() {
        if (_uiState.value.isRefreshingRecommendations) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingRecommendations = true) }
            val freshSection = runCatching { repository.getFreshRecommendations() }.getOrNull()
            if (freshSection != null) {
                _uiState.update { prev ->
                    val updated = prev.sections.toMutableList()
                    val recIdx = updated.indexOfFirst { it.title == "Recommended For You" }
                    if (recIdx >= 0) {
                        updated[recIdx] = freshSection
                    } else {
                        val insertAt = if (updated.isNotEmpty()) 1 else 0
                        updated.add(insertAt, freshSection)
                    }
                    prev.copy(sections = updated, isRefreshingRecommendations = false)
                }
            } else {
                _uiState.update { it.copy(isRefreshingRecommendations = false) }
            }
        }
    }

    fun openExploreCategory(title: String, subtitle: String, query: String) {
        _uiState.update {
            it.copy(
                exploreState = ExploreCategoryState(
                    title = title,
                    subtitle = subtitle,
                    isLoading = true
                )
            )
        }
        viewModelScope.launch {
            val res = runCatching { repository.getMoodOrGenreFeed(query) }.getOrDefault(SearchResults(query = query))
            _uiState.update { prev ->
                val cur = prev.exploreState ?: return@update prev
                prev.copy(exploreState = cur.copy(isLoading = false, results = res))
            }
        }
    }

    fun closeExploreCategory() {
        _uiState.update { it.copy(exploreState = null) }
    }

    fun openTrendingOnReels(category: ReelsCategory = ReelsCategory.ALL) {
        _uiState.update {
            it.copy(
                reelsState = ReelsExploreState(
                    selectedCategory = category,
                    isLoading = true
                )
            )
        }
        viewModelScope.launch {
            val tracks = runCatching { repository.getTrendingOnReels(category) }.getOrDefault(emptyList())
            _uiState.update { prev ->
                val cur = prev.reelsState ?: return@update prev
                prev.copy(reelsState = cur.copy(isLoading = false, tracks = tracks))
            }
        }
    }

    fun selectReelsCategory(category: ReelsCategory) {
        openTrendingOnReels(category)
    }

    fun closeTrendingOnReels() {
        _uiState.update { it.copy(reelsState = null) }
    }

    fun playAllReels(shuffled: Boolean = false) {
        val tracks = _uiState.value.reelsState?.tracks.orEmpty()
        if (tracks.isEmpty()) return
        val q = if (shuffled) tracks.shuffled() else tracks
        playerController.playQueue(q, 0)
    }

    fun playTrack(track: Track, sectionQueue: List<Track> = listOf(track)) {
        playerController.playTrack(track, sectionQueue)
    }

    fun playSingleWithRadio(track: Track) {
        playerController.playSingleTrackWithRadio(track)
    }

    fun startInfiniteRadio(track: Track) {
        playerController.startInfiniteRadio(track)
    }

    fun downloadTrack(track: Track) {
        downloadManager.startDownload(track)
    }

    fun deleteDownload(trackId: String) {
        downloadManager.deleteDownloadAsync(trackId)
    }
}
