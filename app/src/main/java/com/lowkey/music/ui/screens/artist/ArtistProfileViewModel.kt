package com.lowkey.music.ui.screens.artist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lowkey.music.data.repository.TrackDownloadManager
import com.lowkey.music.data.repository.YouTubeMusicRepository
import com.lowkey.music.domain.model.ArtistProfile
import com.lowkey.music.domain.model.ArtistTarget
import com.lowkey.music.domain.model.DownloadProgress
import com.lowkey.music.domain.model.Track
import com.lowkey.music.player.PlaybackState
import com.lowkey.music.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class ArtistTrackSort(val label: String) {
    POPULAR("Popular"),
    RECENT("Recent")
}

data class ArtistProfileUiState(
    val isLoading: Boolean = true,
    val profile: ArtistProfile? = null,
    val isFavorite: Boolean = false,
    val sortMode: ArtistTrackSort = ArtistTrackSort.POPULAR,
    val selectedGenre: String = "All",
    val availableGenres: List<String> = listOf("All"),
    val filteredSongs: List<Track> = emptyList(),
    val isAboutExpanded: Boolean = false,
    val errorMessage: String? = null
)

@HiltViewModel
class ArtistProfileViewModel @Inject constructor(
    private val repository: YouTubeMusicRepository,
    private val playerController: PlayerController,
    private val downloadManager: TrackDownloadManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(ArtistProfileUiState())
    val uiState: StateFlow<ArtistProfileUiState> = _uiState.asStateFlow()

    val playbackState: StateFlow<PlaybackState> = playerController.state
    val downloadsState: StateFlow<Map<String, DownloadProgress>> = downloadManager.downloads
    val downloadedTrackIds: StateFlow<Set<String>> = downloadManager.downloadedTrackIds

    private var currentKey: String? = null

    fun loadArtist(target: ArtistTarget) {
        val key = "${target.artistId.orEmpty()}|${target.artistName}"
        if (currentKey == key && _uiState.value.profile != null && !_uiState.value.isLoading) return
        currentKey = key

        _uiState.value = ArtistProfileUiState(
            isLoading = true,
            profile = ArtistProfile(
                id = target.artistId ?: "name:${target.artistName.lowercase()}",
                name = target.artistName,
                artworkUrl = target.artworkUrl
            )
        )

        viewModelScope.launch {
            runCatching {
                repository.getArtistProfile(
                    artistId = target.artistId,
                    artistName = target.artistName,
                    fallbackArtworkUrl = target.artworkUrl
                )
            }.onSuccess { profile ->
                val genres = buildAvailableGenres(profile)
                val defaultFiltered = applyFilterAndSort(
                    songs = profile.songs,
                    sortMode = ArtistTrackSort.POPULAR,
                    selectedGenre = "All"
                )
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        profile = profile,
                        isFavorite = profile.isFavorite,
                        sortMode = ArtistTrackSort.POPULAR,
                        selectedGenre = "All",
                        availableGenres = genres,
                        filteredSongs = defaultFiltered,
                        errorMessage = if (profile.songs.isEmpty()) "No songs found for ${profile.name}" else null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.localizedMessage ?: "Failed to load artist profile"
                    )
                }
            }
        }
    }

    fun selectSortMode(sortMode: ArtistTrackSort) {
        _uiState.update { state ->
            val songs = state.profile?.songs.orEmpty()
            state.copy(
                sortMode = sortMode,
                filteredSongs = applyFilterAndSort(songs, sortMode, state.selectedGenre)
            )
        }
    }

    fun selectGenre(genre: String) {
        _uiState.update { state ->
            val songs = state.profile?.songs.orEmpty()
            state.copy(
                selectedGenre = genre,
                filteredSongs = applyFilterAndSort(songs, state.sortMode, genre)
            )
        }
    }

    fun toggleAboutExpanded() {
        _uiState.update { it.copy(isAboutExpanded = !it.isAboutExpanded) }
    }

    fun toggleFavorite() {
        val profile = _uiState.value.profile ?: return
        viewModelScope.launch {
            val next = repository.toggleFavoriteArtist(profile)
            _uiState.update { state ->
                state.copy(
                    isFavorite = next,
                    profile = state.profile?.copy(isFavorite = next)
                )
            }
        }
    }

    fun playAll(shuffled: Boolean = false) {
        val songs = _uiState.value.filteredSongs.ifEmpty { _uiState.value.profile?.songs.orEmpty() }
        if (songs.isEmpty()) return
        val queue = if (shuffled) songs.shuffled() else songs
        playerController.playQueue(queue, 0)
    }

    fun playTrack(track: Track) {
        val songs = _uiState.value.filteredSongs
            .ifEmpty { _uiState.value.profile?.songs.orEmpty() }
            .ifEmpty { listOf(track) }
        playerController.playTrack(track, songs)
    }

    fun downloadTrack(track: Track) = downloadManager.startDownload(track)

    fun deleteDownload(trackId: String) = downloadManager.deleteDownloadAsync(trackId)

    private fun buildAvailableGenres(profile: ArtistProfile): List<String> {
        val dynamic = (profile.songs.mapNotNull { it.genre } + profile.genres)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        return (listOf("All") + dynamic).distinct()
    }

    private fun applyFilterAndSort(
        songs: List<Track>,
        sortMode: ArtistTrackSort,
        selectedGenre: String
    ): List<Track> {
        val genreFiltered = if (selectedGenre == "All") {
            songs
        } else {
            songs.filter { it.genre.equals(selectedGenre, ignoreCase = true) }
        }
        return when (sortMode) {
            ArtistTrackSort.POPULAR -> genreFiltered
            ArtistTrackSort.RECENT -> {
                val withYear = genreFiltered.filter { (it.releaseYear ?: 0) > 0 }
                if (withYear.isNotEmpty()) {
                    genreFiltered.sortedWith(compareByDescending<Track> { it.releaseYear ?: 0 })
                } else {
                    genreFiltered.reversed()
                }
            }
        }
    }
}
