package com.lowkey.music.ui.screens.home

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lowkey.music.R
import com.lowkey.music.domain.model.ArtistTarget
import com.lowkey.music.domain.model.DownloadProgress
import com.lowkey.music.domain.model.EditorialSection
import com.lowkey.music.domain.model.GenreCategory
import com.lowkey.music.domain.model.MoodCategory
import com.lowkey.music.domain.model.PlaylistSummary
import com.lowkey.music.domain.model.ReelsCategory
import com.lowkey.music.domain.model.Track
import com.lowkey.music.ui.components.BespokeArtwork
import com.lowkey.music.ui.components.DeleteDownloadDialog
import com.lowkey.music.ui.components.GlassShimmerBox
import com.lowkey.music.ui.components.PlayingEqualizerBars
import com.lowkey.music.ui.components.TrackRowItem
import com.lowkey.music.ui.components.UserProfileAvatar
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.LowKeyTextStyles
import com.lowkey.music.ui.theme.liquidGlass
import com.lowkey.music.ui.theme.liquidGlassPill
import com.lowkey.music.ui.theme.tactileClickable
import com.lowkey.music.ui.theme.viceHorizonWash
import java.util.Calendar
import kotlin.math.absoluteValue

@Composable
fun HomeScreen(
    onOpenStats: () -> Unit,
    onOpenPlaylist: (PlaylistSummary) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onOpenArtist: (ArtistTarget) -> Unit,
    onOpenJam: () -> Unit,
    onOpenAiPlaylist: () -> Unit,
    onOpenDownloads: () -> Unit = {},
    onOpenProfile: () -> Unit = {},
    isJamActive: Boolean = false,
    jamParticipantCount: Int = 0,
    bottomContentPadding: Dp,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadsState.collectAsStateWithLifecycle()
    val downloadedIds by viewModel.downloadedTrackIds.collectAsStateWithLifecycle()
    val offlineTracks by viewModel.offlineTracks.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val account by viewModel.accountState.collectAsStateWithLifecycle()
    val localPhoto by viewModel.localProfilePhoto.collectAsStateWithLifecycle()
    val palette = LocalDynamicPalette.current
    var pendingDeleteOfflineTrack by remember { mutableStateOf<Track?>(null) }

    val reelsState = uiState.reelsState
    if (reelsState != null) {
        TrendingOnReelsView(
            state = reelsState,
            currentTrackId = playback.currentTrack?.id,
            isPlaying = playback.isPlaying,
            downloads = downloads,
            downloadedIds = downloadedIds,
            onBack = viewModel::closeTrendingOnReels,
            onSelectCategory = viewModel::selectReelsCategory,
            onPlayAll = { shuffled -> viewModel.playAllReels(shuffled) },
            onPlayTrack = { track -> viewModel.playTrack(track, reelsState.tracks) },
            onDownloadTrack = viewModel::downloadTrack,
            onDeleteDownload = viewModel::deleteDownload,
            onOpenArtist = onOpenArtist,
            onAddToPlaylist = onAddToPlaylist,
            bottomContentPadding = bottomContentPadding
        )
        return
    }

    val exploreState = uiState.exploreState
    if (exploreState != null) {
        MoodGenreExploreView(
            state = exploreState,
            currentTrackId = playback.currentTrack?.id,
            isPlaying = playback.isPlaying,
            downloads = downloads,
            downloadedIds = downloadedIds,
            onBack = viewModel::closeExploreCategory,
            onPlayTrack = { track -> viewModel.playTrack(track, exploreState.results.tracks) },
            onDownloadTrack = viewModel::downloadTrack,
            onDeleteDownload = viewModel::deleteDownload,
            onOpenArtist = onOpenArtist,
            onOpenPlaylist = onOpenPlaylist,
            onAddToPlaylist = onAddToPlaylist,
            bottomContentPadding = bottomContentPadding
        )
        return
    }

    val firstName = remember(account.displayName, account.email, account.isConnected) {
        if (!account.isConnected) null
        else account.displayName
            ?.trim()
            ?.substringBefore(" ")
            ?.takeIf { it.isNotBlank() }
            ?: account.email?.substringBefore("@")?.takeIf { it.isNotBlank() }
    }

    val greetingPrefix = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
    }

    val fullGreeting = if (firstName != null) "$greetingPrefix, $firstName" else greetingPrefix
    val pullState = rememberPullToRefreshState()

    PullToRefreshBox(
        isRefreshing = uiState.isLoading,
        onRefresh = { viewModel.refresh(forceRefresh = true) },
        state = pullState,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = uiState.isLoading,
                containerColor = LowKeyColors.ElevatedSlate,
                color = palette.tertiaryAccent,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
            )
        },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(top = 12.dp, bottom = bottomContentPadding),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            item(key = "header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .viceHorizonWash(alpha = 0.24f)
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.lowkey_logo),
                                contentDescription = "LowKey Music logo",
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(RoundedCornerShape(5.dp))
                            )
                            Text(
                                text = "LOWKEY MUSIC",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.tertiaryAccent
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = fullGreeting,
                            style = MaterialTheme.typography.displayMedium,
                            color = LowKeyColors.InkPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .height(40.dp)
                                .liquidGlassPill(
                                    isSelected = isJamActive,
                                    accentColor = LowKeyColors.OpusTeal
                                )
                                .tactileClickable(onClick = onOpenJam)
                                .padding(horizontal = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Group,
                                contentDescription = "Jam",
                                tint = if (isJamActive) LowKeyColors.OpusTeal else LowKeyColors.InkPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (isJamActive) "LIVE ${jamParticipantCount.coerceAtLeast(1)}" else "Jam",
                                style = LowKeyTextStyles.TabularBadge,
                                color = if (isJamActive) LowKeyColors.OpusTeal else LowKeyColors.InkPrimary
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .liquidGlassPill()
                                .tactileClickable(onClick = onOpenStats),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.BarChart,
                                contentDescription = "Listening Stats",
                                tint = LowKeyColors.InkPrimary,
                                modifier = Modifier.size(19.dp)
                            )
                        }

                        UserProfileAvatar(
                            localPhoto = localPhoto,
                            remoteAvatarUrl = account.avatarUrl,
                            displayName = account.displayName,
                            accentColor = palette.tertiaryAccent,
                            size = 38.dp,
                            onClick = onOpenProfile
                        )
                    }
                }
            }

            // AI Playlist Studio & Jam Quick Action Strip
            item(key = "studio_actions_strip") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .liquidGlass(
                                shape = RoundedCornerShape(20.dp),
                                tintColor = palette.tertiaryAccent,
                                tintAlpha = 0.22f
                            )
                            .tactileClickable { onOpenAiPlaylist() }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = LowKeyColors.HiResGold,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text("AI Playlist", style = MaterialTheme.typography.titleSmall, color = LowKeyColors.InkPrimary, maxLines = 1)
                            Text("Generate by vibe", style = MaterialTheme.typography.bodyMedium, color = LowKeyColors.InkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .liquidGlass(
                                shape = RoundedCornerShape(20.dp),
                                tintColor = LowKeyColors.OpusTeal,
                                tintAlpha = if (isJamActive) 0.28f else 0.16f
                            )
                            .tactileClickable { onOpenJam() }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Group,
                            contentDescription = null,
                            tint = LowKeyColors.OpusTeal,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = if (isJamActive) "Jam Live" else "Listen Together",
                                style = MaterialTheme.typography.titleSmall,
                                color = LowKeyColors.InkPrimary,
                                maxLines = 1
                            )
                            Text(
                                text = if (isJamActive) "${jamParticipantCount.coerceAtLeast(1)} in session" else "Host or join Jam",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Trending on Reels Spotlight Banner (Viral Instagram hits, cover mixes & remixes)
            item(key = "reels_spotlight_banner") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .liquidGlass(
                            shape = RoundedCornerShape(22.dp),
                            tintColor = LowKeyColors.CrimsonGlow,
                            tintAlpha = 0.22f
                        )
                        .tactileClickable { viewModel.openTrendingOnReels() }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .liquidGlassPill(isSelected = true, accentColor = LowKeyColors.CrimsonGlow),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Whatshot,
                                contentDescription = null,
                                tint = LowKeyColors.WarmAmber,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Trending on Reels",
                                style = MaterialTheme.typography.titleMedium,
                                color = LowKeyColors.InkPrimary
                            )
                            Text(
                                text = "Latest Instagram hits, cover mixes & remixes",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .liquidGlassPill(isSelected = true, accentColor = LowKeyColors.CrimsonGlow)
                            .padding(horizontal = 11.dp, vertical = 5.dp)
                    ) {
                        Text("EXPLORE", style = LowKeyTextStyles.TabularBadge, color = LowKeyColors.InkPrimary)
                    }
                }
            }

        // Moods, Podcasts & Activities Strip (Feel Good, Workout, Energize, Relax, Romance, Commute, Party, Sad, Focus, Sleep)
        item(key = "moods_strip") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Moods & Podcasts",
                    style = MaterialTheme.typography.titleLarge,
                    color = LowKeyColors.InkPrimary,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(MoodCategory.entries, key = { it.id }) { mood ->
                        val accent = Color(mood.accentHex)
                        Column(
                            modifier = Modifier
                                .width(136.dp)
                                .liquidGlass(
                                    shape = RoundedCornerShape(20.dp),
                                    tintColor = accent,
                                    tintAlpha = 0.22f,
                                    ambientGlowColor = accent,
                                    shadowElevation = 8.dp
                                )
                                .tactileClickable {
                                    viewModel.openExploreCategory(mood.title, mood.subtitle, mood.searchQuery)
                                }
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = mood.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = LowKeyColors.InkPrimary,
                                maxLines = 1
                            )
                            Text(
                                text = mood.subtitle,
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

        // Music Genres Pill Strip
        item(key = "genres_strip") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Genres",
                    style = MaterialTheme.typography.titleLarge,
                    color = LowKeyColors.InkPrimary,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(GenreCategory.entries, key = { it.id }) { genre ->
                        Box(
                            modifier = Modifier
                                .liquidGlassPill()
                                .tactileClickable {
                                    viewModel.openExploreCategory(genre.title, "Curated ${genre.title} mix", genre.searchQuery)
                                }
                                .padding(horizontal = 16.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = genre.title,
                                style = MaterialTheme.typography.labelLarge,
                                color = LowKeyColors.InkPrimary
                            )
                        }
                    }
                }
            }
        }

        if (!isOnline || (uiState.sections.isEmpty() && offlineTracks.isNotEmpty())) {
            item(key = "offline_mode_banner") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .liquidGlass(
                            shape = RoundedCornerShape(22.dp),
                            tintColor = LowKeyColors.OpusTeal,
                            tintAlpha = 0.18f
                        )
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (!isOnline) Icons.Rounded.CloudOff else Icons.Rounded.DownloadDone,
                                contentDescription = null,
                                tint = LowKeyColors.OpusTeal,
                                modifier = Modifier.size(22.dp)
                            )
                            Column {
                                Text(
                                    text = if (!isOnline) "Offline Mode • Ready to Play" else "Downloaded Music",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = LowKeyColors.InkPrimary
                                )
                                Text(
                                    text = if (offlineTracks.isEmpty()) {
                                        "No downloaded songs yet — connect to download tracks"
                                    } else {
                                        "${offlineTracks.size} offline songs ready with full EQ & DSP"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = LowKeyColors.InkSecondary
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .liquidGlassPill(isSelected = true, accentColor = LowKeyColors.OpusTeal)
                                .tactileClickable(onClick = onOpenDownloads)
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Text("DOWNLOADS", style = LowKeyTextStyles.TabularBadge, color = LowKeyColors.InkPrimary)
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
                                    .padding(vertical = 10.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = LowKeyColors.InkPrimary, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text("Play Downloads", style = MaterialTheme.typography.labelLarge, color = LowKeyColors.InkPrimary)
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .liquidGlassPill()
                                    .tactileClickable { viewModel.playAllOffline(shuffled = true) }
                                    .padding(vertical = 10.dp),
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

            if (!isOnline && offlineTracks.isNotEmpty()) {
                items(offlineTracks, key = { "home_offline_${it.id}" }) { track ->
                    val isLocalScanned = track.id.startsWith("local_ms_")
                    TrackRowItem(
                        track = track,
                        isCurrent = track.id == playback.currentTrack?.id,
                        isPlaying = playback.isPlaying,
                        onClick = { viewModel.playTrack(track, offlineTracks) },
                        downloadProgress = downloads[track.id],
                        isDownloaded = true,
                        showDeleteWhenDownloaded = !isLocalScanned,
                        onDownloadClick = if (isLocalScanned) null else ({ pendingDeleteOfflineTrack = track }),
                        onArtistClick = { t ->
                            onOpenArtist(ArtistTarget(t.artistId, t.artist, t.artworkUrl))
                        },
                        onMoreClick = { onAddToPlaylist(track) },
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
            }
        }

        if (uiState.isLoading && uiState.sections.isEmpty() && isOnline) {
            item(key = "loading_skeleton") {
                HomeLoadingSkeleton()
            }
        } else if (uiState.sections.isEmpty()) {
            if (isOnline) {
                item(key = "empty") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .liquidGlass(shape = RoundedCornerShape(24.dp))
                            .padding(24.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Feed unavailable",
                                style = MaterialTheme.typography.titleLarge,
                                color = LowKeyColors.InkPrimary
                            )
                            Text(
                                text = uiState.errorMessage ?: "Connect to network or pull down to refresh.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary
                            )
                        }
                    }
                }
            }
        } else {
            val heroSection = uiState.sections.firstOrNull { it.items.isNotEmpty() }
            if (heroSection != null) {
                item(key = "hero_quick_picks") {
                    QuickPicksHeroCarousel(
                        section = heroSection,
                        currentTrackId = playback.currentTrack?.id,
                        isPlaying = playback.isPlaying,
                        onTrackClick = { track -> viewModel.playSingleWithRadio(track) },
                        onArtistClick = { track ->
                            onOpenArtist(ArtistTarget(track.artistId, track.artist, track.artworkUrl))
                        }
                    )
                }
            }

            uiState.sections.drop(1).forEach { section ->
                if (section.items.isNotEmpty()) {
                    val isReels = section.id == "trending_on_reels"
                    item(key = "section_${section.id}") {
                        ParallaxGlassTrackShelf(
                            section = section,
                            currentTrackId = playback.currentTrack?.id,
                            isPlaying = playback.isPlaying,
                            onTrackClick = { track -> viewModel.playTrack(track, section.items) },
                            onArtistClick = { track ->
                                onOpenArtist(ArtistTarget(track.artistId, track.artist, track.artworkUrl))
                            },
                            onSeeAllClick = if (isReels) {
                                { viewModel.openTrendingOnReels() }
                            } else null
                        )
                    }
                } else if (section.playlists.isNotEmpty()) {
                    item(key = "playlists_${section.id}") {
                        EditorialPlaylistShelf(
                            title = section.title,
                            subtitle = section.subtitle,
                            playlists = section.playlists,
                            onPlaylistClick = onOpenPlaylist
                        )
                    }
                }
            }
        }
    }
    }

    pendingDeleteOfflineTrack?.let { targetTrack ->
        DeleteDownloadDialog(
            title = "Delete Downloaded Song?",
            message = "Remove '${targetTrack.title}' from offline device storage?",
            onConfirm = {
                viewModel.deleteDownload(targetTrack.id)
                pendingDeleteOfflineTrack = null
            },
            onDismiss = { pendingDeleteOfflineTrack = null }
        )
    }
}

@Composable
private fun TrendingOnReelsView(
    state: ReelsExploreState,
    currentTrackId: String?,
    isPlaying: Boolean,
    downloads: Map<String, DownloadProgress>,
    downloadedIds: Set<String>,
    onBack: () -> Unit,
    onSelectCategory: (ReelsCategory) -> Unit,
    onPlayAll: (Boolean) -> Unit,
    onPlayTrack: (Track) -> Unit,
    onDownloadTrack: (Track) -> Unit,
    onDeleteDownload: (String) -> Unit,
    onOpenArtist: (ArtistTarget) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    bottomContentPadding: Dp
) {
    val palette = LocalDynamicPalette.current
    var pendingDeleteTrack by remember { mutableStateOf<Track?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(top = 10.dp, bottom = bottomContentPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "reels_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .liquidGlassPill()
                        .tactileClickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = LowKeyColors.InkPrimary)
                }
                Column {
                    Text("INSTAGRAM VIRAL • COVERS • REMIXES", style = MaterialTheme.typography.labelSmall, color = LowKeyColors.WarmAmber)
                    Text("Trending on Reels", style = MaterialTheme.typography.headlineLarge, color = LowKeyColors.InkPrimary)
                }
            }
        }

        item(key = "reels_categories") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(ReelsCategory.entries, key = { it.name }) { category ->
                    val selected = state.selectedCategory == category
                    Box(
                        modifier = Modifier
                            .liquidGlassPill(isSelected = selected, accentColor = LowKeyColors.CrimsonGlow)
                            .tactileClickable { onSelectCategory(category) }
                            .padding(horizontal = 15.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = category.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary
                        )
                    }
                }
            }
        }

        if (!state.isLoading && state.tracks.isNotEmpty()) {
            item(key = "reels_actions") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .liquidGlassPill(isSelected = true, accentColor = palette.tertiaryAccent)
                            .tactileClickable { onPlayAll(false) }
                            .padding(vertical = 11.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = LowKeyColors.InkPrimary, modifier = Modifier.size(19.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Play Viral Mix", style = MaterialTheme.typography.titleSmall, color = LowKeyColors.InkPrimary)
                    }
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .liquidGlassPill()
                            .tactileClickable { onPlayAll(true) }
                            .padding(vertical = 11.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = LowKeyColors.InkPrimary, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Shuffle", style = MaterialTheme.typography.titleSmall, color = LowKeyColors.InkPrimary)
                    }
                }
            }
        }

        if (state.isLoading) {
            item(key = "reels_loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = LowKeyColors.CrimsonGlow, strokeWidth = 2.5.dp)
                }
            }
        } else if (state.tracks.isEmpty()) {
            item(key = "reels_empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .liquidGlass(shape = RoundedCornerShape(20.dp))
                        .padding(20.dp)
                ) {
                    Text(
                        text = "No trending Reels tracks loaded right now. Try switching category or check network.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LowKeyColors.InkSecondary
                    )
                }
            }
        } else {
            items(state.tracks, key = { it.id }) { track ->
                val isDone = track.id in downloadedIds || track.isDownloaded
                TrackRowItem(
                    track = track,
                    isCurrent = track.id == currentTrackId,
                    isPlaying = isPlaying,
                    onClick = { onPlayTrack(track) },
                    downloadProgress = downloads[track.id],
                    isDownloaded = isDone,
                    onDownloadClick = {
                        if (isDone) pendingDeleteTrack = track
                        else onDownloadTrack(track)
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

    pendingDeleteTrack?.let { targetTrack ->
        DeleteDownloadDialog(
            title = "Delete Downloaded Song?",
            message = "Remove '${targetTrack.title}' from offline device storage?",
            onConfirm = {
                onDeleteDownload(targetTrack.id)
                pendingDeleteTrack = null
            },
            onDismiss = { pendingDeleteTrack = null }
        )
    }
}

@Composable
private fun MoodGenreExploreView(
    state: ExploreCategoryState,
    currentTrackId: String?,
    isPlaying: Boolean,
    downloads: Map<String, DownloadProgress>,
    downloadedIds: Set<String>,
    onBack: () -> Unit,
    onPlayTrack: (Track) -> Unit,
    onDownloadTrack: (Track) -> Unit,
    onDeleteDownload: (String) -> Unit,
    onOpenArtist: (ArtistTarget) -> Unit,
    onOpenPlaylist: (PlaylistSummary) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    bottomContentPadding: Dp
) {
    val palette = LocalDynamicPalette.current
    var pendingDeleteTrack by remember { mutableStateOf<Track?>(null) }
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        contentPadding = PaddingValues(top = 10.dp, bottom = bottomContentPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "explore_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .liquidGlassPill()
                        .tactileClickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = LowKeyColors.InkPrimary)
                }
                Column {
                    Text(state.subtitle.uppercase(), style = MaterialTheme.typography.labelSmall, color = palette.tertiaryAccent)
                    Text(state.title, style = MaterialTheme.typography.headlineLarge, color = LowKeyColors.InkPrimary)
                }
            }
        }

        if (state.isLoading) {
            item(key = "explore_loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = palette.tertiaryAccent, strokeWidth = 2.5.dp)
                }
            }
        } else {
            if (state.results.playlists.isNotEmpty()) {
                item(key = "explore_playlists") {
                    EditorialPlaylistShelf(
                        title = "Curated Playlists",
                        subtitle = null,
                        playlists = state.results.playlists,
                        onPlaylistClick = onOpenPlaylist
                    )
                }
            }
            if (state.results.tracks.isNotEmpty()) {
                item(key = "explore_tracks_hdr") {
                    Text(
                        text = "Top Picks",
                        style = MaterialTheme.typography.headlineMedium,
                        color = LowKeyColors.InkPrimary,
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
                items(state.results.tracks, key = { it.id }) { track ->
                    val isDone = track.id in downloadedIds || track.isDownloaded
                    TrackRowItem(
                        track = track,
                        isCurrent = track.id == currentTrackId,
                        isPlaying = isPlaying,
                        onClick = { onPlayTrack(track) },
                        downloadProgress = downloads[track.id],
                        isDownloaded = isDone,
                        onDownloadClick = {
                            if (isDone) pendingDeleteTrack = track
                            else onDownloadTrack(track)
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
    }

    pendingDeleteTrack?.let { targetTrack ->
        DeleteDownloadDialog(
            title = "Delete Downloaded Song?",
            message = "Remove '${targetTrack.title}' from offline device storage?",
            onConfirm = {
                onDeleteDownload(targetTrack.id)
                pendingDeleteTrack = null
            },
            onDismiss = { pendingDeleteTrack = null }
        )
    }
}

@Composable
private fun HomeLoadingSkeleton() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassShimmerBox(
                cornerRadius = 8.dp,
                modifier = Modifier.width(150.dp).height(24.dp)
            )
            GlassShimmerBox(
                cornerRadius = 28.dp,
                modifier = Modifier.fillMaxWidth().height(232.dp)
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            GlassShimmerBox(
                cornerRadius = 8.dp,
                modifier = Modifier.width(180.dp).height(20.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                repeat(2) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        GlassShimmerBox(
                            cornerRadius = 18.dp,
                            modifier = Modifier.fillMaxWidth().height(144.dp)
                        )
                        GlassShimmerBox(
                            cornerRadius = 6.dp,
                            modifier = Modifier.fillMaxWidth(0.75f).height(14.dp)
                        )
                        GlassShimmerBox(
                            cornerRadius = 6.dp,
                            modifier = Modifier.fillMaxWidth(0.50f).height(12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickPicksHeroCarousel(
    section: EditorialSection,
    currentTrackId: String? = null,
    isPlaying: Boolean = false,
    onTrackClick: (Track) -> Unit,
    onArtistClick: (Track) -> Unit
) {
    val palette = LocalDynamicPalette.current
    val items = section.items.take(8)
    if (items.isEmpty()) return
    val pagerState = rememberPagerState(pageCount = { items.size })

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.headlineLarge,
                color = LowKeyColors.InkPrimary
            )
            section.subtitle?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LowKeyColors.InkSecondary
                )
            }
        }

        HorizontalPager(
            state = pagerState,
            contentPadding = PaddingValues(horizontal = 24.dp),
            pageSpacing = 14.dp,
            beyondViewportPageCount = 1
        ) { page ->
            val track = items[page]
            val pageOffset by remember {
                derivedStateOf {
                    ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).absoluteValue
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(236.dp)
                    .graphicsLayer {
                        val scale = lerp(1f, 0.93f, pageOffset.coerceIn(0f, 1f))
                        scaleX = scale
                        scaleY = scale
                        alpha = lerp(1f, 0.72f, pageOffset.coerceIn(0f, 1f))
                    }
                    .liquidGlass(
                        shape = RoundedCornerShape(28.dp),
                        tintColor = palette.primaryGlow,
                        tintAlpha = 0.26f,
                        sheenAlpha = 0.24f,
                        specularTopAlpha = 0.74f,
                        ambientGlowColor = palette.primaryGlow
                    )
                    .tactileClickable(pressedScale = 0.97f) { onTrackClick(track) }
                    .padding(18.dp)
            ) {
                // Top-right music glyph + quality badge
                Row(
                    modifier = Modifier.align(Alignment.TopEnd),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .liquidGlassPill()
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = track.audioQualityBadge,
                            style = LowKeyTextStyles.TabularBadge,
                            color = LowKeyColors.OpusTeal
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.90f),
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    BespokeArtwork(
                        artworkUrl = track.artworkUrl,
                        contentDescription = track.title,
                        cornerRadius = 16.dp,
                        glowColor = palette.primaryGlow,
                        hiRes = false,
                        modifier = Modifier
                            .size(96.dp)
                            .graphicsLayer {
                                translationX = (pagerState.currentPage - page + pagerState.currentPageOffsetFraction) * 14f
                            }
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.headlineMedium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodyLarge,
                            color = Color.White.copy(alpha = 0.78f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.tactileClickable { onArtistClick(track) }
                        )
                    }

                    val isCurrentTrack = track.id == currentTrackId
                    Row(
                        modifier = Modifier
                            .liquidGlassPill(
                                isSelected = isCurrentTrack,
                                accentColor = palette.tertiaryAccent
                            )
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isCurrentTrack) {
                            PlayingEqualizerBars(
                                isPlaying = isPlaying,
                                color = Color.White,
                                modifier = Modifier.size(width = 14.dp, height = 14.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Play",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text(
                            text = if (isCurrentTrack && isPlaying) "Playing" else "Play",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ParallaxGlassTrackShelf(
    section: EditorialSection,
    currentTrackId: String?,
    isPlaying: Boolean,
    onTrackClick: (Track) -> Unit,
    onArtistClick: (Track) -> Unit,
    onSeeAllClick: (() -> Unit)? = null
) {
    val palette = LocalDynamicPalette.current
    val listState = rememberLazyListState()

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = section.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = LowKeyColors.InkPrimary
                )
                section.subtitle?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = LowKeyColors.InkSecondary
                    )
                }
            }
            if (onSeeAllClick != null) {
                Box(
                    modifier = Modifier
                        .liquidGlassPill(isSelected = true, accentColor = LowKeyColors.CrimsonGlow)
                        .tactileClickable(onClick = onSeeAllClick)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text("See All", style = LowKeyTextStyles.TabularBadge, color = LowKeyColors.InkPrimary)
                }
            }
        }

        if (section.title.contains("Listen Again", ignoreCase = true) && section.items.size <= 5) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                section.items.forEach { track ->
                    TrackRowItem(
                        track = track,
                        isCurrent = track.id == currentTrackId,
                        isPlaying = isPlaying,
                        onClick = { onTrackClick(track) },
                        onArtistClick = onArtistClick
                    )
                }
            }
        } else {
            LazyRow(
                state = listState,
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                itemsIndexed(section.items, key = { idx, t -> "${section.id}_${t.id}_$idx" }) { index, track ->
                    val parallaxOffset by remember {
                        derivedStateOf {
                            val itemInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }
                            if (itemInfo == null) 0f
                            else {
                                val viewportCenter = listState.layoutInfo.viewportEndOffset / 2f
                                val itemCenter = itemInfo.offset + itemInfo.size / 2f
                                ((itemCenter - viewportCenter) / viewportCenter).coerceIn(-1f, 1f) * 14f
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .width(164.dp)
                            .liquidGlass(
                                shape = RoundedCornerShape(22.dp),
                                tintColor = if (track.id == currentTrackId) palette.primaryGlow else LowKeyColors.GlassTintDark,
                                tintAlpha = if (track.id == currentTrackId) 0.34f else 0.46f,
                                shadowElevation = 0.dp
                            )
                            .tactileClickable(pressedScale = 0.96f) { onTrackClick(track) }
                            .padding(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(144.dp)
                                .clip(RoundedCornerShape(15.dp))
                        ) {
                            BespokeArtwork(
                                artworkUrl = track.artworkUrl,
                                contentDescription = track.title,
                                cornerRadius = 15.dp,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        translationX = parallaxOffset
                                        scaleX = 1.08f
                                        scaleY = 1.08f
                                    }
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (track.id == currentTrackId) palette.tertiaryAccent else LowKeyColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = LowKeyColors.InkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.tactileClickable { onArtistClick(track) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorialPlaylistShelf(
    title: String,
    subtitle: String?,
    playlists: List<PlaylistSummary>,
    onPlaylistClick: (PlaylistSummary) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                color = LowKeyColors.InkPrimary
            )
            subtitle?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LowKeyColors.InkSecondary
                )
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(playlists, key = { it.id }) { playlist ->
                Column(
                    modifier = Modifier
                        .width(168.dp)
                        .liquidGlass(shape = RoundedCornerShape(22.dp))
                        .tactileClickable(pressedScale = 0.96f) { onPlaylistClick(playlist) }
                        .padding(10.dp)
                ) {
                    BespokeArtwork(
                        artworkUrl = playlist.artworkUrl,
                        contentDescription = playlist.title,
                        cornerRadius = 15.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(148.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = playlist.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = LowKeyColors.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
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
