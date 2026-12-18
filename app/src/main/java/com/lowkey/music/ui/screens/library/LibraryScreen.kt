package com.lowkey.music.ui.screens.library

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lowkey.music.data.local.prefs.AudioSettings
import com.lowkey.music.data.repository.TrackDownloadManager
import com.lowkey.music.domain.model.ArtistTarget
import com.lowkey.music.domain.model.AudioQualityTier
import com.lowkey.music.domain.model.PlaylistSummary
import com.lowkey.music.domain.model.Track
import com.lowkey.music.ui.components.BespokeArtwork
import com.lowkey.music.ui.components.DeleteDownloadDialog
import com.lowkey.music.ui.components.TrackRowItem
import com.lowkey.music.ui.components.UserProfileAvatar
import com.lowkey.music.ui.screens.playlist.CreatePlaylistDialog
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.LowKeyTextStyles
import com.lowkey.music.ui.theme.liquidGlass
import com.lowkey.music.ui.theme.liquidGlassPill
import com.lowkey.music.ui.theme.tactileClickable

@Composable
fun LibraryScreen(
    onOpenPlaylist: (PlaylistSummary) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onOpenArtist: (ArtistTarget) -> Unit,
    onOpenAiPlaylist: () -> Unit,
    onAccountSynced: () -> Unit = {},
    bottomContentPadding: Dp,
    viewModel: LibraryViewModel = hiltViewModel()
) {
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val account by viewModel.account.collectAsStateWithLifecycle()
    val localPhoto by viewModel.localProfilePhoto.collectAsStateWithLifecycle()
    val isSyncing by viewModel.isSyncing.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val likedTracks by viewModel.likedTracks.collectAsStateWithLifecycle()
    val downloadedTracks by viewModel.downloadedTracks.collectAsStateWithLifecycle()
    val offlineTracks by viewModel.offlineTracks.collectAsStateWithLifecycle()
    val activeDownloadItems by viewModel.activeDownloadItems.collectAsStateWithLifecycle()
    val failedDownloadItems by viewModel.failedDownloadItems.collectAsStateWithLifecycle()
    val hasLocalAudioPermission by viewModel.hasLocalAudioPermission.collectAsStateWithLifecycle()
    val historyTracks by viewModel.historyTracks.collectAsStateWithLifecycle()
    val favoriteArtists by viewModel.favoriteArtists.collectAsStateWithLifecycle()
    val audioSettings by viewModel.audioSettings.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadsState.collectAsStateWithLifecycle()
    val downloadedIds by viewModel.downloadedTrackIds.collectAsStateWithLifecycle()
    val usedStorageBytes by viewModel.usedStorageBytes.collectAsStateWithLifecycle()
    val availableStorageBytes by viewModel.availableStorageBytes.collectAsStateWithLifecycle()
    val palette = LocalDynamicPalette.current

    var showWebViewLogin by remember { mutableStateOf(false) }
    var showAudioSettings by remember { mutableStateOf(false) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var pendingDeleteTrack by remember { mutableStateOf<Track?>(null) }
    var showDeleteAllDownloadsDialog by remember { mutableStateOf(false) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.refreshLocalAudioLibrary()
        }
    }

    val derivedArtists = remember(likedTracks, historyTracks) {
        (likedTracks + historyTracks)
            .groupBy { it.artist }
            .map { (artist, tracks) -> artist to tracks }
            .sortedByDescending { it.second.size }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(top = 12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Library",
                style = MaterialTheme.typography.displayLarge,
                color = LowKeyColors.InkPrimary
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Connect YouTube Music Account Card
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .liquidGlass(
                    shape = RoundedCornerShape(22.dp),
                    tintColor = if (account.isConnected) palette.primaryGlow else LowKeyColors.GlassTintDark,
                    tintAlpha = if (account.isConnected) 0.28f else 0.58f
                )
                .tactileClickable {
                    if (account.isConnected) viewModel.syncNow(onAccountSynced) else showWebViewLogin = true
                }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UserProfileAvatar(
                localPhoto = localPhoto,
                remoteAvatarUrl = account.avatarUrl,
                displayName = account.displayName,
                accentColor = palette.tertiaryAccent,
                size = 44.dp
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (account.isConnected) account.displayName ?: "YouTube Music" else "Connect YouTube Music",
                    style = MaterialTheme.typography.titleMedium,
                    color = LowKeyColors.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (account.isConnected) {
                        account.email ?: account.handle ?: "Synced • Tap to refresh library"
                    } else {
                        "Sync Liked Songs, Playlists & Quick Picks"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = LowKeyColors.InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isSyncing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = palette.tertiaryAccent
                )
            } else if (account.isConnected) {
                IconButton(onClick = { viewModel.syncNow(onAccountSynced) }) {
                    Icon(Icons.Rounded.Sync, contentDescription = "Sync", tint = LowKeyColors.InkPrimary)
                }
                IconButton(onClick = { viewModel.disconnectAccount() }) {
                    Icon(Icons.Rounded.LinkOff, contentDescription = "Disconnect", tint = LowKeyColors.InkTertiary)
                }
            } else {
                Row(
                    modifier = Modifier
                        .liquidGlassPill(isSelected = true, accentColor = palette.tertiaryAccent)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(Icons.Rounded.Link, contentDescription = null, tint = LowKeyColors.InkPrimary, modifier = Modifier.size(15.dp))
                    Text("Sign In", style = MaterialTheme.typography.labelLarge, color = LowKeyColors.InkPrimary)
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Library Segmented Tabs
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(LibraryTab.entries, key = { it.name }) { tab ->
                val selected = selectedTab == tab
                Box(
                    modifier = Modifier
                        .liquidGlassPill(isSelected = selected, accentColor = palette.tertiaryAccent)
                        .tactileClickable { viewModel.selectTab(tab) }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        val pullRefreshState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = isSyncing,
            onRefresh = { viewModel.syncNow(onAccountSynced) },
            state = pullRefreshState,
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullRefreshState,
                    isRefreshing = isSyncing,
                    containerColor = LowKeyColors.ElevatedSlate,
                    color = palette.tertiaryAccent,
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            },
            modifier = Modifier.fillMaxSize()
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = bottomContentPadding),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
            when (selectedTab) {
                LibraryTab.PLAYLISTS -> {
                    item(key = "create_playlist_btn") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .liquidGlass(
                                    shape = RoundedCornerShape(18.dp),
                                    tintColor = palette.tertiaryAccent,
                                    tintAlpha = 0.22f
                                )
                                .tactileClickable { showCreatePlaylist = true }
                                .padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = palette.tertiaryAccent)
                            Text(
                                text = "Create New Playlist",
                                style = MaterialTheme.typography.titleMedium,
                                color = LowKeyColors.InkPrimary
                            )
                        }
                    }

                    item(key = "ai_playlist_btn") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .liquidGlass(
                                    shape = RoundedCornerShape(18.dp),
                                    tintColor = LowKeyColors.HiResGold,
                                    tintAlpha = 0.16f
                                )
                                .tactileClickable { onOpenAiPlaylist() }
                                .padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = LowKeyColors.HiResGold)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "AI Playlist Generator",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = LowKeyColors.InkPrimary
                                )
                                Text(
                                    text = "Describe any mood or vibe & generate a mix",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = LowKeyColors.InkSecondary
                                )
                            }
                        }
                    }

                    if (playlists.isEmpty()) {
                        item { EmptyLibraryNote("Create a playlist above or connect Google in Profile to sync your YT Music playlists.") }
                    } else {
                        items(playlists, key = { it.id }) { playlist ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .liquidGlass(shape = RoundedCornerShape(18.dp))
                                    .tactileClickable { onOpenPlaylist(playlist) }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BespokeArtwork(
                                    artworkUrl = playlist.artworkUrl,
                                    contentDescription = playlist.title,
                                    cornerRadius = 12.dp,
                                    modifier = Modifier.size(56.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = playlist.title,
                                        style = MaterialTheme.typography.titleMedium,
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

                LibraryTab.LIKED -> {
                    if (likedTracks.isEmpty()) {
                        item { EmptyLibraryNote("Like any track in Now Playing or sync your YouTube Music library.") }
                    } else {
                        items(likedTracks, key = { it.id }) { track ->
                            val isDone = track.id in downloadedIds || track.isDownloaded
                            TrackRowItem(
                                track = track,
                                isCurrent = track.id == playback.currentTrack?.id,
                                isPlaying = playback.isPlaying,
                                onClick = { viewModel.playTrack(track, likedTracks) },
                                downloadProgress = downloads[track.id],
                                isDownloaded = isDone,
                                onDownloadClick = {
                                    if (isDone) pendingDeleteTrack = track
                                    else viewModel.downloadTrack(track)
                                },
                                onArtistClick = { t ->
                                    onOpenArtist(ArtistTarget(t.artistId, t.artist, t.artworkUrl))
                                },
                                onMoreClick = { onAddToPlaylist(track) },
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        }
                    }
                }

                LibraryTab.ARTISTS -> {
                    if (favoriteArtists.isNotEmpty()) {
                        item(key = "fav_artists_hdr") {
                            Text(
                                text = "Favorite Artists",
                                style = MaterialTheme.typography.titleMedium,
                                color = LowKeyColors.CrimsonGlow,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                            )
                        }
                        items(favoriteArtists, key = { "fav_${it.id}" }) { fav ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .liquidGlass(
                                        shape = RoundedCornerShape(18.dp),
                                        tintColor = LowKeyColors.CrimsonGlow,
                                        tintAlpha = 0.14f
                                    )
                                    .tactileClickable {
                                        onOpenArtist(
                                            ArtistTarget(
                                                artistId = fav.artistId,
                                                artistName = fav.name,
                                                artworkUrl = fav.artworkUrl
                                            )
                                        )
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BespokeArtwork(
                                    artworkUrl = fav.artworkUrl,
                                    contentDescription = fav.name,
                                    cornerRadius = 28.dp,
                                    modifier = Modifier.size(52.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = fav.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = LowKeyColors.InkPrimary
                                    )
                                    Text(
                                        text = fav.subscribers ?: "Favorited Artist",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = LowKeyColors.InkSecondary
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.Favorite,
                                    contentDescription = "Favorite Artist",
                                    tint = LowKeyColors.CrimsonGlow,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    if (derivedArtists.isEmpty() && favoriteArtists.isEmpty()) {
                        item { EmptyLibraryNote("Play, like tracks, or mark favorite artists to populate this tab.") }
                    } else if (derivedArtists.isNotEmpty()) {
                        item(key = "rotation_artists_hdr") {
                            Text(
                                text = "Artists in Rotation",
                                style = MaterialTheme.typography.titleMedium,
                                color = LowKeyColors.InkSecondary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                            )
                        }
                        items(derivedArtists, key = { it.first }) { (artist, tracks) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .liquidGlass(shape = RoundedCornerShape(18.dp))
                                    .tactileClickable {
                                        val firstTrack = tracks.firstOrNull()
                                        onOpenArtist(
                                            ArtistTarget(
                                                artistId = firstTrack?.artistId,
                                                artistName = artist,
                                                artworkUrl = firstTrack?.artworkUrl
                                            )
                                        )
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BespokeArtwork(
                                    artworkUrl = tracks.firstOrNull()?.artworkUrl,
                                    contentDescription = artist,
                                    cornerRadius = 28.dp,
                                    modifier = Modifier.size(52.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = artist,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = LowKeyColors.InkPrimary
                                    )
                                    Text(
                                        text = "${tracks.size} track${if (tracks.size == 1) "" else "s"} in rotation",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = LowKeyColors.InkSecondary
                                    )
                                }
                            }
                        }
                    }
                }

                LibraryTab.DOWNLOADS -> {
                    item(key = "downloads_storage_banner") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .liquidGlass(shape = RoundedCornerShape(18.dp))
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Downloads & Offline Music",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = LowKeyColors.InkPrimary
                                    )
                                    Text(
                                        text = "${downloadedTracks.size} downloaded (${offlineTracks.size} total offline) • ${TrackDownloadManager.formatBytes(usedStorageBytes)}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = LowKeyColors.InkSecondary
                                    )
                                    Text(
                                        text = "Saved to Files → Music/LowKey",
                                        style = LowKeyTextStyles.TabularBadge,
                                        color = LowKeyColors.OpusTeal
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (downloadedTracks.isNotEmpty()) {
                                        Box(
                                            modifier = Modifier
                                                .liquidGlassPill(isSelected = true, accentColor = LowKeyColors.CrimsonGlow)
                                                .tactileClickable { showDeleteAllDownloadsDialog = true }
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        ) {
                                            Text(
                                                text = "Clear All",
                                                style = LowKeyTextStyles.TabularBadge,
                                                color = LowKeyColors.CrimsonGlow
                                            )
                                        }
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = TrackDownloadManager.formatBytes(availableStorageBytes),
                                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                                            color = LowKeyColors.OpusTeal
                                        )
                                        Text(
                                            text = "Free",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = LowKeyColors.InkTertiary
                                        )
                                    }
                                }
                            }

                            if (offlineTracks.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .liquidGlassPill(isSelected = true, accentColor = palette.tertiaryAccent)
                                            .tactileClickable { viewModel.playAllOffline(shuffled = false) }
                                            .padding(vertical = 9.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = LowKeyColors.InkPrimary, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text("Play All", style = MaterialTheme.typography.labelLarge, color = LowKeyColors.InkPrimary)
                                    }
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .liquidGlassPill()
                                            .tactileClickable { viewModel.playAllOffline(shuffled = true) }
                                            .padding(vertical = 9.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = LowKeyColors.InkPrimary, modifier = Modifier.size(17.dp))
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text("Shuffle", style = MaterialTheme.typography.labelLarge, color = LowKeyColors.InkPrimary)
                                    }
                                }
                            }
                        }
                    }

                    if (activeDownloadItems.isNotEmpty()) {
                        item(key = "active_downloads_hdr") {
                            Text(
                                text = "Downloading (${activeDownloadItems.size})",
                                style = MaterialTheme.typography.titleMedium,
                                color = LowKeyColors.OpusTeal,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                            )
                        }
                        items(activeDownloadItems, key = { "active_${it.track.id}" }) { item ->
                            val prog = item.progress
                            val pct = (prog.progress * 100f).toInt().coerceIn(0, 100)
                            val sizeReadout = if (prog.totalBytes > 0L) {
                                "${TrackDownloadManager.formatBytes(prog.bytesDownloaded)} / ${TrackDownloadManager.formatBytes(prog.totalBytes)}"
                            } else if (prog.bytesDownloaded > 0L) {
                                TrackDownloadManager.formatBytes(prog.bytesDownloaded)
                            } else {
                                "Preparing…"
                            }
                            val speedReadout = if (prog.speedBytesPerSec > 0L) {
                                val mbps = prog.speedBytesPerSec / (1024.0 * 1024.0)
                                if (mbps >= 1.0) " • %.1f MB/s".format(mbps)
                                else " • ${(prog.speedBytesPerSec / 1024L).coerceAtLeast(1L)} KB/s"
                            } else ""

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp)
                                    .liquidGlass(
                                        shape = RoundedCornerShape(18.dp),
                                        tintColor = LowKeyColors.OpusTeal,
                                        tintAlpha = 0.14f
                                    )
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    BespokeArtwork(
                                        artworkUrl = item.track.artworkUrl,
                                        contentDescription = item.track.title,
                                        cornerRadius = 10.dp,
                                        modifier = Modifier.size(46.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.track.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = LowKeyColors.InkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${item.track.artist} • $sizeReadout$speedReadout",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = LowKeyColors.InkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = "$pct%",
                                        style = LowKeyTextStyles.TabularBadge,
                                        color = LowKeyColors.OpusTeal
                                    )
                                    IconButton(
                                        onClick = { viewModel.cancelDownload(item.track.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Cancel download",
                                            tint = LowKeyColors.InkSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                LinearProgressIndicator(
                                    progress = { prog.progress.coerceIn(0f, 1f) },
                                    color = LowKeyColors.OpusTeal,
                                    trackColor = LowKeyColors.ElevatedSlate,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(50))
                                )
                            }
                        }
                    }

                    if (failedDownloadItems.isNotEmpty()) {
                        item(key = "failed_downloads_hdr") {
                            Text(
                                text = "Needs Attention (${failedDownloadItems.size})",
                                style = MaterialTheme.typography.titleMedium,
                                color = LowKeyColors.CrimsonGlow,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                            )
                        }
                        items(failedDownloadItems, key = { "failed_${it.track.id}" }) { item ->
                            val reason = item.progress.errorMessage ?: "Download failed. Tap Retry."
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp)
                                    .liquidGlass(
                                        shape = RoundedCornerShape(18.dp),
                                        tintColor = LowKeyColors.CrimsonGlow,
                                        tintAlpha = 0.14f
                                    )
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                BespokeArtwork(
                                    artworkUrl = item.track.artworkUrl,
                                    contentDescription = item.track.title,
                                    cornerRadius = 10.dp,
                                    modifier = Modifier.size(44.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.track.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = LowKeyColors.InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = LowKeyColors.CrimsonGlow,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .liquidGlassPill(isSelected = true, accentColor = LowKeyColors.OpusTeal)
                                        .tactileClickable { viewModel.downloadTrack(item.track) }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "Retry",
                                        style = LowKeyTextStyles.TabularBadge,
                                        color = LowKeyColors.InkPrimary
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.dismissFailedDownload(item.track.id) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Dismiss failed download",
                                        tint = LowKeyColors.InkSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (!hasLocalAudioPermission) {
                        item(key = "scan_local_audio_prompt") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 2.dp)
                                    .liquidGlass(
                                        shape = RoundedCornerShape(18.dp),
                                        tintColor = LowKeyColors.OpusTeal,
                                        tintAlpha = 0.16f
                                    )
                                    .tactileClickable {
                                        audioPermissionLauncher.launch(viewModel.requiredLocalAudioPermission())
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Include Device Audio Files",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = LowKeyColors.InkPrimary
                                    )
                                    Text(
                                        text = "Scan Music & local audio folders for offline playback",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = LowKeyColors.InkSecondary
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .liquidGlassPill(isSelected = true, accentColor = LowKeyColors.OpusTeal)
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "Scan",
                                        style = LowKeyTextStyles.TabularBadge,
                                        color = LowKeyColors.InkPrimary
                                    )
                                }
                            }
                        }
                    }

                    if (offlineTracks.isEmpty() && activeDownloadItems.isEmpty() && failedDownloadItems.isEmpty()) {
                        item { EmptyLibraryNote("Tap Download on any track or scan device music to listen offline with zero internet.") }
                    } else if (offlineTracks.isNotEmpty()) {
                        item(key = "downloaded_songs_hdr") {
                            Text(
                                text = "Downloaded & Offline Songs (${offlineTracks.size})",
                                style = MaterialTheme.typography.titleMedium,
                                color = LowKeyColors.InkPrimary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                            )
                        }
                        items(offlineTracks, key = { it.id }) { track ->
                            val isLocalScanned = track.id.startsWith("local_ms_")
                            TrackRowItem(
                                track = track,
                                isCurrent = track.id == playback.currentTrack?.id,
                                isPlaying = playback.isPlaying,
                                onClick = { viewModel.playTrack(track, offlineTracks) },
                                downloadProgress = downloads[track.id],
                                isDownloaded = true,
                                showDeleteWhenDownloaded = !isLocalScanned,
                                onDownloadClick = if (isLocalScanned) null else ({ pendingDeleteTrack = track }),
                                onArtistClick = { t ->
                                    onOpenArtist(ArtistTarget(t.artistId, t.artist, t.artworkUrl))
                                },
                                onMoreClick = { onAddToPlaylist(track) },
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        }
                    }
                }
            }
        }
        }
    }

    if (showWebViewLogin) {
        YtMusicLoginDialog(
            onDismiss = { showWebViewLogin = false },
            onAuthCaptured = { cookie ->
                showWebViewLogin = false
                viewModel.onCookieCaptured(cookie, onAccountSynced)
            }
        )
    }

    if (showAudioSettings) {
        AudioSettingsModal(
            settings = audioSettings,
            onDismiss = { showAudioSettings = false },
            onWifiQualityChange = viewModel::setWifiQuality,
            onMobileQualityChange = viewModel::setMobileQuality,
            onSkipSilenceChange = viewModel::setSkipSilence,
            onNormalizationChange = viewModel::setAudioNormalization
        )
    }

    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onCreate = { title ->
                showCreatePlaylist = false
                viewModel.createPlaylist(title)
            }
        )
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

    if (showDeleteAllDownloadsDialog) {
        DeleteDownloadDialog(
            title = "Clear All Downloads?",
            message = "Delete all ${downloadedTracks.size} downloaded songs from device storage?",
            confirmLabel = "Delete All",
            onConfirm = {
                viewModel.deleteAllDownloads()
                showDeleteAllDownloadsDialog = false
            },
            onDismiss = { showDeleteAllDownloadsDialog = false }
        )
    }
}

@Composable
private fun EmptyLibraryNote(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .liquidGlass(shape = RoundedCornerShape(20.dp))
            .padding(20.dp)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = LowKeyColors.InkSecondary
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtMusicLoginDialog(
    onDismiss: () -> Unit,
    onAuthCaptured: (String) -> Unit
) {
    val palette = LocalDynamicPalette.current
    var loadProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(LowKeyColors.VoidBlack)
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Sign in with Google",
                        style = MaterialTheme.typography.titleLarge,
                        color = LowKeyColors.InkPrimary
                    )
                    Text(
                        text = "Your session stays signed in until you log out",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LowKeyColors.InkSecondary
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = LowKeyColors.InkPrimary)
                }
            }

            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                    color = palette.tertiaryAccent,
                    trackColor = LowKeyColors.ElevatedSlate
                )
            }

            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)
                    WebView(ctx).apply {
                        webViewRef = this
                        cookieManager.setAcceptThirdPartyCookies(this, true)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        var captured = false
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                val currentUrl = url.orEmpty()
                                val ytmCookie = cookieManager.getCookie("https://music.youtube.com").orEmpty()
                                val ytCookie = cookieManager.getCookie("https://www.youtube.com").orEmpty()
                                val mergedCookie = mergeCookies(ytmCookie, ytCookie)

                                val reachedYtm = currentUrl.startsWith("https://music.youtube.com")
                                val hasAuth = mergedCookie.contains("SAPISID=") ||
                                    mergedCookie.contains("__Secure-3PAPISID=")

                                if (!captured && reachedYtm && hasAuth) {
                                    captured = true
                                    cookieManager.flush()
                                    onAuthCaptured(mergedCookie)
                                }
                            }
                        }
                        loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F")
                    }
                }
            )
        }
    }
}

private fun mergeCookies(primary: String, secondary: String): String {
    val map = LinkedHashMap<String, String>()
    listOf(secondary, primary).forEach { raw ->
        raw.split(";").forEach { part ->
            val idx = part.indexOf('=')
            if (idx > 0) {
                val key = part.substring(0, idx).trim()
                val value = part.substring(idx + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    map[key] = value
                }
            }
        }
    }
    return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

@Composable
fun AudioSettingsModal(
    settings: AudioSettings,
    onDismiss: () -> Unit,
    onWifiQualityChange: (AudioQualityTier) -> Unit,
    onMobileQualityChange: (AudioQualityTier) -> Unit,
    onSkipSilenceChange: (Boolean) -> Unit,
    onNormalizationChange: (Boolean) -> Unit
) {
    val palette = LocalDynamicPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LowKeyColors.Obsidian,
        contentColor = LowKeyColors.InkPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text(
                text = "Audiophile Playback",
                style = MaterialTheme.typography.headlineMedium,
                color = LowKeyColors.InkPrimary
            )

            QualityTierSelector(
                title = "Wi-Fi Streaming Quality",
                selected = settings.wifiQuality,
                accent = palette.tertiaryAccent,
                onSelect = onWifiQualityChange
            )

            QualityTierSelector(
                title = "Mobile Data Quality",
                selected = settings.mobileQuality,
                accent = palette.tertiaryAccent,
                onSelect = onMobileQualityChange
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(shape = RoundedCornerShape(18.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Skip Silence", style = MaterialTheme.typography.titleMedium, color = LowKeyColors.InkPrimary)
                    Text("Trim dead air between tracks", style = MaterialTheme.typography.bodyMedium, color = LowKeyColors.InkSecondary)
                }
                Switch(
                    checked = settings.skipSilence,
                    onCheckedChange = onSkipSilenceChange,
                    colors = SwitchDefaults.colors(checkedTrackColor = palette.tertiaryAccent)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(shape = RoundedCornerShape(18.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Audio Normalization", style = MaterialTheme.typography.titleMedium, color = LowKeyColors.InkPrimary)
                    Text("ReplayGain / LoudnessEnhancer leveling", style = MaterialTheme.typography.bodyMedium, color = LowKeyColors.InkSecondary)
                }
                Switch(
                    checked = settings.audioNormalization,
                    onCheckedChange = onNormalizationChange,
                    colors = SwitchDefaults.colors(checkedTrackColor = palette.tertiaryAccent)
                )
            }
        }
    }
}

@Composable
private fun QualityTierSelector(
    title: String,
    selected: AudioQualityTier,
    accent: androidx.compose.ui.graphics.Color,
    onSelect: (AudioQualityTier) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = LowKeyColors.InkPrimary
        )
        AudioQualityTier.entries.forEach { tier ->
            val isSelected = tier == selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(
                        shape = RoundedCornerShape(16.dp),
                        tintColor = if (isSelected) accent else LowKeyColors.GlassTintDark,
                        tintAlpha = if (isSelected) 0.22f else 0.50f,
                        shadowElevation = 0.dp
                    )
                    .tactileClickable { onSelect(tier) }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tier.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (isSelected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary
                    )
                    Text(
                        text = tier.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = LowKeyColors.InkTertiary
                    )
                }
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}
