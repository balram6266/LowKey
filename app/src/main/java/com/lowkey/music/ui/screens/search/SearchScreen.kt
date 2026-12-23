package com.lowkey.music.ui.screens.search

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lowkey.music.data.remote.recognition.SongRecognitionState
import com.lowkey.music.domain.model.ArtistTarget
import com.lowkey.music.domain.model.BrowseGenreCategory
import com.lowkey.music.domain.model.PlaylistSummary
import com.lowkey.music.domain.model.SearchFilter
import com.lowkey.music.domain.model.Track
import com.lowkey.music.ui.components.BespokeArtwork
import com.lowkey.music.ui.components.DeleteDownloadDialog
import com.lowkey.music.ui.components.GlassShimmerBox
import com.lowkey.music.ui.components.TrackRowItem
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.LowKeyTextStyles
import com.lowkey.music.ui.theme.liquidGlass
import com.lowkey.music.ui.theme.liquidGlassPill
import com.lowkey.music.ui.theme.tactileClickable

private enum class PendingAudioAction {
    VOICE_SEARCH,
    SONG_RECOGNITION
}

@Composable
fun SearchScreen(
    onOpenPlaylist: (PlaylistSummary) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onOpenArtist: (ArtistTarget) -> Unit,
    bottomContentPadding: Dp,
    viewModel: SearchViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadsState.collectAsStateWithLifecycle()
    val downloadedIds by viewModel.downloadedTrackIds.collectAsStateWithLifecycle()
    val recentSearches by viewModel.recentSearches.collectAsStateWithLifecycle()
    val recognitionState by viewModel.recognitionState.collectAsStateWithLifecycle()
    val palette = LocalDynamicPalette.current
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var pendingDeleteTrack by remember { mutableStateOf<Track?>(null) }
    var isSearchFocused by remember { mutableStateOf(false) }
    var showVoiceSearchDialog by remember { mutableStateOf(false) }
    var showMicPermissionDeniedDialog by remember { mutableStateOf(false) }
    var pendingAudioAction by remember { mutableStateOf<PendingAudioAction?>(null) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingAudioAction
        pendingAudioAction = null
        if (granted) {
            when (action) {
                PendingAudioAction.VOICE_SEARCH -> showVoiceSearchDialog = true
                PendingAudioAction.SONG_RECOGNITION -> viewModel.startSongRecognition()
                null -> Unit
            }
        } else {
            showMicPermissionDeniedDialog = true
        }
    }

    fun requestOrRunAudioAction(action: PendingAudioAction) {
        keyboard?.hide()
        focusManager.clearFocus()
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            when (action) {
                PendingAudioAction.VOICE_SEARCH -> showVoiceSearchDialog = true
                PendingAudioAction.SONG_RECOGNITION -> viewModel.startSongRecognition()
            }
        } else {
            pendingAudioAction = action
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val genreRows = remember { BrowseGenreCategory.entries.chunked(2) }

    val selectedGenre = uiState.selectedGenre
    if (selectedGenre != null) {
        GenreDetailScreen(
            category = selectedGenre,
            isLoading = uiState.isGenreLoading,
            results = uiState.genreResults,
            currentTrackId = playback.currentTrack?.id,
            isPlaying = playback.isPlaying,
            downloads = downloads,
            downloadedIds = downloadedIds,
            onBack = viewModel::closeGenre,
            onPlayAll = viewModel::playAllGenre,
            onPlayTrack = viewModel::playGenreTrack,
            onDownloadTrack = viewModel::downloadTrack,
            onDeleteDownload = viewModel::deleteDownload,
            onOpenArtist = onOpenArtist,
            onOpenPlaylist = onOpenPlaylist,
            onAddToPlaylist = onAddToPlaylist,
            bottomContentPadding = bottomContentPadding
        )
        return
    }

    BackHandler(enabled = isSearchFocused && uiState.query.isEmpty()) {
        focusManager.clearFocus()
        keyboard?.hide()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(top = 12.dp)
    ) {
        Text(
            text = "Search",
            style = MaterialTheme.typography.displayLarge,
            color = LowKeyColors.InkPrimary,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        Spacer(modifier = Modifier.height(14.dp))

        // Floating Translucent Search Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .height(52.dp)
                .liquidGlass(
                    shape = RoundedCornerShape(18.dp),
                    tintAlpha = 0.48f,
                    shadowElevation = 14.dp
                )
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = palette.tertiaryAccent,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (uiState.query.isEmpty()) {
                    Text(
                        text = "Songs, artists, podcasts, albums…",
                        style = MaterialTheme.typography.bodyLarge,
                        color = LowKeyColors.InkTertiary
                    )
                }
                BasicTextField(
                    value = uiState.query,
                    onValueChange = viewModel::onQueryChanged,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = LowKeyColors.InkPrimary),
                    cursorBrush = SolidColor(palette.tertiaryAccent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            keyboard?.hide()
                            focusManager.clearFocus()
                            viewModel.submitSearch()
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { isSearchFocused = it.isFocused }
                )
            }
            if (uiState.isSearching && uiState.query.isNotBlank()) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = palette.tertiaryAccent
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            if (uiState.query.isNotEmpty()) {
                IconButton(
                    onClick = { viewModel.onQueryChanged("") },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear query",
                        tint = LowKeyColors.InkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(2.dp))
            IconButton(
                onClick = { requestOrRunAudioAction(PendingAudioAction.VOICE_SEARCH) },
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = "Voice search",
                    tint = LowKeyColors.InkPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(palette.tertiaryAccent.copy(alpha = 0.20f))
                    .border(1.dp, palette.tertiaryAccent.copy(alpha = 0.45f), CircleShape)
                    .tactileClickable { requestOrRunAudioAction(PendingAudioAction.SONG_RECOGNITION) },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = "Recognize playing song",
                    tint = palette.tertiaryAccent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Filter Pills
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(SearchFilter.entries, key = { it.name }) { filter ->
                val selected = uiState.activeFilter == filter
                Box(
                    modifier = Modifier
                        .liquidGlassPill(isSelected = selected, accentColor = palette.tertiaryAccent)
                        .tactileClickable { viewModel.onSelectFilter(filter) }
                        .padding(horizontal = 15.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (uiState.query.isBlank()) {
            // When search bar is NOT focused and query is empty: show Search History (if any) + Browse Genres & Moods grid
            // When search bar IS focused and query is empty: hide Genre grid immediately & show Search History / hint
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 6.dp, bottom = bottomContentPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (recentSearches.isEmpty() && isSearchFocused) {
                    item(key = "no_recent") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 8.dp)
                                .liquidGlass(shape = RoundedCornerShape(20.dp))
                                .padding(20.dp)
                        ) {
                            Text(
                                text = "Start typing to get instant song, artist, and album previews as you search.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary
                            )
                        }
                    }
                } else if (recentSearches.isNotEmpty()) {
                    item(key = "recent_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Recent Searches",
                                style = MaterialTheme.typography.headlineMedium,
                                color = LowKeyColors.InkPrimary
                            )
                            Box(
                                modifier = Modifier
                                    .liquidGlassPill()
                                    .tactileClickable { viewModel.clearAllRecentSearches() }
                                    .padding(horizontal = 12.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = "Clear All",
                                    style = LowKeyTextStyles.TabularBadge,
                                    color = LowKeyColors.CrimsonGlow
                                )
                            }
                        }
                    }

                    items(recentSearches, key = { it }) { queryText ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .liquidGlass(shape = RoundedCornerShape(16.dp), shadowElevation = 4.dp)
                                .tactileClickable(pressedScale = 0.98f) {
                                    keyboard?.hide()
                                    focusManager.clearFocus()
                                    viewModel.submitSearch(queryText)
                                }
                                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = null,
                                tint = LowKeyColors.InkTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = queryText,
                                style = MaterialTheme.typography.bodyLarge,
                                color = LowKeyColors.InkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { viewModel.deleteRecentSearch(queryText) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remove recent search",
                                    tint = LowKeyColors.InkTertiary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                if (!isSearchFocused && uiState.query.isEmpty()) {
                    item(key = "browse_genres_header") {
                        Spacer(modifier = Modifier.height(if (recentSearches.isNotEmpty()) 10.dp else 2.dp))
                        SectionHeading("Browse Genres & Moods")
                    }
                    items(
                        items = genreRows,
                        key = { pair -> "genre_row_${pair.first().id}" },
                        contentType = { "genre_row" }
                    ) { pair ->
                        BrowseGenreRow(
                            pair = pair,
                            genreArtworks = uiState.genreArtworks,
                            onGenreClick = { category ->
                                keyboard?.hide()
                                focusManager.clearFocus()
                                viewModel.openGenre(category)
                            },
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = bottomContentPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Live Autocomplete Query Pills
                if (uiState.suggestions.isNotEmpty()) {
                    item(key = "live_suggestions_row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(uiState.suggestions, key = { it }) { suggestion ->
                                Row(
                                    modifier = Modifier
                                        .liquidGlassPill()
                                        .tactileClickable {
                                            keyboard?.hide()
                                            viewModel.submitSearch(suggestion)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = suggestion,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = LowKeyColors.InkPrimary
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.NorthWest,
                                        contentDescription = null,
                                        tint = LowKeyColors.InkTertiary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (uiState.isSearching && uiState.results.tracks.isEmpty()) {
                    item(key = "searching_shimmer") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            repeat(5) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    GlassShimmerBox(
                                        cornerRadius = 12.dp,
                                        modifier = Modifier.size(52.dp)
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        GlassShimmerBox(
                                            cornerRadius = 6.dp,
                                            modifier = Modifier.fillMaxWidth(0.72f).height(14.dp)
                                        )
                                        GlassShimmerBox(
                                            cornerRadius = 6.dp,
                                            modifier = Modifier.fillMaxWidth(0.45f).height(12.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Instant Top Tracks / Live Preview Results (tap to play immediately while typing)
                if (uiState.results.tracks.isNotEmpty()) {
                    item(key = "songs_header") {
                        SectionHeading("Top Matches & Songs")
                    }
                    items(uiState.results.tracks, key = { it.id }) { track ->
                        val isDone = track.id in downloadedIds || track.isDownloaded
                        TrackRowItem(
                            track = track,
                            isCurrent = track.id == playback.currentTrack?.id,
                            isPlaying = playback.isPlaying,
                            onClick = {
                                keyboard?.hide()
                                viewModel.playTrack(track)
                            },
                            downloadProgress = downloads[track.id],
                            isDownloaded = isDone,
                            onDownloadClick = {
                                if (isDone) pendingDeleteTrack = track
                                else viewModel.downloadTrack(track)
                            },
                            onArtistClick = { t ->
                                keyboard?.hide()
                                onOpenArtist(ArtistTarget(t.artistId, t.artist, t.artworkUrl))
                            },
                            onMoreClick = { onAddToPlaylist(track) },
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                    }
                }

                if (uiState.results.artists.isNotEmpty()) {
                    item(key = "artists_header") {
                        SectionHeading("Artists")
                    }
                    item(key = "artists_row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(uiState.results.artists, key = { it.id }) { artist ->
                                Column(
                                    modifier = Modifier
                                        .width(114.dp)
                                        .liquidGlass(shape = RoundedCornerShape(20.dp))
                                        .tactileClickable {
                                            keyboard?.hide()
                                            onOpenArtist(ArtistTarget(artist.id, artist.name, artist.artworkUrl))
                                        }
                                        .padding(10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    BespokeArtwork(
                                        artworkUrl = artist.artworkUrl,
                                        contentDescription = artist.name,
                                        cornerRadius = 48.dp,
                                        modifier = Modifier.size(86.dp)
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = artist.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = LowKeyColors.InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                if (uiState.results.albums.isNotEmpty()) {
                    item(key = "albums_header") {
                        SectionHeading("Albums")
                    }
                    item(key = "albums_row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(uiState.results.albums, key = { it.id }) { album ->
                                Column(
                                    modifier = Modifier
                                        .width(152.dp)
                                        .liquidGlass(shape = RoundedCornerShape(20.dp))
                                        .tactileClickable {
                                            onOpenPlaylist(
                                                PlaylistSummary(
                                                    id = album.id,
                                                    title = album.title,
                                                    subtitle = album.artist,
                                                    artworkUrl = album.artworkUrl,
                                                    isUserOwned = false
                                                )
                                            )
                                        }
                                        .padding(10.dp)
                                ) {
                                    BespokeArtwork(
                                        artworkUrl = album.artworkUrl,
                                        contentDescription = album.title,
                                        cornerRadius = 14.dp,
                                        modifier = Modifier.size(132.dp)
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = album.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = LowKeyColors.InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = album.artist,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = LowKeyColors.InkSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                if (uiState.results.playlists.isNotEmpty()) {
                    item(key = "playlists_header") {
                        SectionHeading("Playlists")
                    }
                    item(key = "playlists_row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 20.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(uiState.results.playlists, key = { it.id }) { playlist ->
                                Column(
                                    modifier = Modifier
                                        .width(152.dp)
                                        .liquidGlass(shape = RoundedCornerShape(20.dp))
                                        .tactileClickable { onOpenPlaylist(playlist) }
                                        .padding(10.dp)
                                ) {
                                    BespokeArtwork(
                                        artworkUrl = playlist.artworkUrl,
                                        contentDescription = playlist.title,
                                        cornerRadius = 14.dp,
                                        modifier = Modifier.size(132.dp)
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = playlist.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = LowKeyColors.InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = playlist.subtitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = LowKeyColors.InkSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDeleteTrack?.let { targetTrack ->
        DeleteDownloadDialog(
            title = "Delete Downloaded Song?",
            message = "Remove '${targetTrack.title}' from offline device storage?",
            onConfirm = {
                viewModel.deleteDownload(targetTrack.id)
                pendingDeleteTrack = null
            },
            onDismiss = { pendingDeleteTrack = null }
        )
    }

    if (showVoiceSearchDialog) {
        VoiceSearchDialog(
            onResult = { spokenQuery ->
                showVoiceSearchDialog = false
                keyboard?.hide()
                focusManager.clearFocus()
                viewModel.submitSearch(spokenQuery, saveHistory = true)
            },
            onDismiss = { showVoiceSearchDialog = false }
        )
    }

    if (recognitionState !is SongRecognitionState.Idle) {
        SongRecognitionDialog(
            state = recognitionState,
            onRetry = viewModel::startSongRecognition,
            onCancel = viewModel::cancelSongRecognition,
            onPlayFound = viewModel::playRecognizedSong,
            onSearchFound = viewModel::searchRecognizedSong
        )
    }

    if (showMicPermissionDeniedDialog) {
        AlertDialog(
            onDismissRequest = { showMicPermissionDeniedDialog = false },
            containerColor = LowKeyColors.Obsidian,
            titleContentColor = LowKeyColors.InkPrimary,
            textContentColor = LowKeyColors.InkSecondary,
            title = { Text("Microphone Permission Needed") },
            text = {
                Text(
                    "Allow microphone access so LowKey can listen to music playing around you or search by your voice."
                )
            },
            confirmButton = {
                TextButton(onClick = { showMicPermissionDeniedDialog = false }) {
                    Text("OK", color = palette.tertiaryAccent)
                }
            }
        )
    }
}

@Composable
private fun SectionHeading(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineMedium,
        color = LowKeyColors.InkPrimary,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
    )
}
