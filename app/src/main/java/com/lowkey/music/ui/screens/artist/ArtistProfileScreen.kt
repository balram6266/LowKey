package com.lowkey.music.ui.screens.artist

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.lowkey.music.domain.model.AlbumSummary
import com.lowkey.music.domain.model.AppTheme
import com.lowkey.music.domain.model.ArtistSummary
import com.lowkey.music.domain.model.ArtistTarget
import com.lowkey.music.domain.model.PlaylistSummary
import com.lowkey.music.domain.model.Track
import com.lowkey.music.ui.components.BespokeArtwork
import com.lowkey.music.ui.components.DeleteDownloadDialog
import com.lowkey.music.ui.components.TrackRowItem
import com.lowkey.music.ui.theme.LocalActiveTheme
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LocalReducedMotion
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.LowKeyTextStyles
import com.lowkey.music.ui.theme.ViceNeonColors
import com.lowkey.music.ui.theme.liquidGlass
import com.lowkey.music.ui.theme.liquidGlassPill
import com.lowkey.music.ui.theme.tactileClickable
import com.lowkey.music.ui.theme.viceHorizonWash

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ArtistProfileScreen(
    target: ArtistTarget,
    onBack: () -> Unit,
    onOpenAlbum: (PlaylistSummary) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onOpenArtist: (ArtistTarget) -> Unit = {},
    bottomContentPadding: Dp,
    viewModel: ArtistProfileViewModel = hiltViewModel()
) {
    LaunchedEffect(target.artistId, target.artistName) {
        viewModel.loadArtist(target)
    }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadsState.collectAsStateWithLifecycle()
    val downloadedIds by viewModel.downloadedTrackIds.collectAsStateWithLifecycle()
    val palette = LocalDynamicPalette.current
    val activeTheme = LocalActiveTheme.current
    val reducedMotion = LocalReducedMotion.current
    var pendingDeleteTrack by remember { mutableStateOf<Track?>(null) }

    val profile = uiState.profile
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val heroHeightDp = 390.dp
    val heroHeightPx = with(density) { heroHeightDp.toPx() }

    // NestedScrollConnection for collapsible/parallax hero feedback
    var overscrollPullPx by remember { mutableFloatStateOf(0f) }
    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (overscrollPullPx > 0f && available.y < 0f) {
                    val consumed = available.y.coerceAtLeast(-overscrollPullPx)
                    overscrollPullPx = (overscrollPullPx + consumed).coerceAtLeast(0f)
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (available.y > 0f) {
                    overscrollPullPx = (overscrollPullPx + available.y * 0.35f).coerceAtMost(140f)
                }
                return Offset.Zero
            }
        }
    }

    val heroScrollProgress by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / (heroHeightPx * 0.65f)).coerceIn(0f, 1f)
        }
    }

    val bgScrimTarget = when (activeTheme) {
        AppTheme.GTA_VI -> ViceNeonColors.TwilightBase
        AppTheme.DEFAULT -> LowKeyColors.PureAmoledBlack
        AppTheme.LIQUID_GLASS -> LowKeyColors.VoidBlack
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(nestedScrollConnection)
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 0.dp, bottom = bottomContentPadding),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Edge-to-Edge Full-Bleed Collapsible Hero Banner
            item(key = "artist_hero_banner") {
                ArtistHeroBanner(
                    artworkUrl = profile?.artworkUrl ?: target.artworkUrl,
                    motionArtworkUrl = profile?.motionArtworkUrl,
                    artistName = profile?.name ?: target.artistName,
                    listenerLine = buildString {
                        val listeners = profile?.monthlyListeners ?: profile?.subscribers
                        if (!listeners.isNullOrBlank()) append(listeners)
                        val count = profile?.songs?.size ?: 0
                        if (count > 0) {
                            if (isNotEmpty()) append(" • ")
                            append("$count tracks")
                        }
                    },
                    heroHeight = heroHeightDp,
                    scrollOffsetPx = if (listState.firstVisibleItemIndex == 0) {
                        listState.firstVisibleItemScrollOffset.toFloat()
                    } else heroHeightPx,
                    overscrollPullPx = overscrollPullPx,
                    bgColor = bgScrimTarget,
                    reducedMotion = reducedMotion,
                    onPlayAll = { viewModel.playAll(shuffled = false) },
                    onShuffleAll = { viewModel.playAll(shuffled = true) }
                )
            }

            // 2. Expandable About Card (Bio, Origin/Active Info, Primary Genre Chips)
            val hasAboutContent = !profile?.description.isNullOrBlank() ||
                !profile?.originInfo.isNullOrBlank() ||
                !profile?.genres.isNullOrEmpty()
            if (hasAboutContent && profile != null) {
                item(key = "artist_about_card") {
                    ArtistAboutSection(
                        bio = profile.description,
                        originInfo = profile.originInfo,
                        genres = profile.genres,
                        isExpanded = uiState.isAboutExpanded,
                        onToggleExpand = viewModel::toggleAboutExpanded
                    )
                }
            }

            if (uiState.isLoading) {
                item(key = "artist_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = palette.tertiaryAccent, strokeWidth = 2.5.dp)
                    }
                }
            } else {
                val songs = profile?.songs.orEmpty()
                if (songs.isEmpty()) {
                    item(key = "artist_empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp)
                                .liquidGlass(shape = RoundedCornerShape(20.dp))
                                .padding(20.dp)
                        ) {
                            Text(
                                text = uiState.errorMessage ?: "No tracks found for this artist yet.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary
                            )
                        }
                    }
                } else {
                    // 3. Track Heading + Interactive Sort & Genre Filter Chips
                    item(key = "artist_songs_filters") {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Top Songs",
                                    style = MaterialTheme.typography.headlineMedium,
                                    color = LowKeyColors.InkPrimary
                                )
                                Text(
                                    text = "${uiState.filteredSongs.size} shown",
                                    style = LowKeyTextStyles.TabularBadge,
                                    color = LowKeyColors.InkTertiary
                                )
                            }

                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 20.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(ArtistTrackSort.entries, key = { "sort_${it.name}" }) { sortOption ->
                                    val selected = uiState.sortMode == sortOption
                                    Box(
                                        modifier = Modifier
                                            .liquidGlassPill(
                                                isSelected = selected,
                                                accentColor = palette.tertiaryAccent
                                            )
                                            .tactileClickable { viewModel.selectSortMode(sortOption) }
                                            .padding(horizontal = 14.dp, vertical = 7.dp)
                                    ) {
                                        Text(
                                            text = sortOption.label,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (selected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary
                                        )
                                    }
                                }

                                items(uiState.availableGenres, key = { "genre_$it" }) { genre ->
                                    val selected = uiState.selectedGenre == genre
                                    Box(
                                        modifier = Modifier
                                            .liquidGlassPill(
                                                isSelected = selected,
                                                accentColor = palette.primaryGlow
                                            )
                                            .tactileClickable { viewModel.selectGenre(genre) }
                                            .padding(horizontal = 14.dp, vertical = 7.dp)
                                    ) {
                                        Text(
                                            text = genre,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (selected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (uiState.filteredSongs.isEmpty()) {
                        item(key = "artist_filtered_empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .liquidGlass(shape = RoundedCornerShape(18.dp))
                                    .padding(16.dp)
                            ) {
                                Text(
                                    text = "No ${uiState.selectedGenre} tracks found for ${profile?.name ?: target.artistName}. Tap 'All' to view all songs.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = LowKeyColors.InkSecondary
                                )
                            }
                        }
                    } else {
                        items(uiState.filteredSongs, key = { it.id }) { track ->
                            val isDone = track.id in downloadedIds || track.isDownloaded
                            TrackRowItem(
                                track = track,
                                isCurrent = track.id == playback.currentTrack?.id,
                                isPlaying = playback.isPlaying,
                                onClick = { viewModel.playTrack(track) },
                                downloadProgress = downloads[track.id],
                                isDownloaded = isDone,
                                onDownloadClick = {
                                    if (isDone) pendingDeleteTrack = track
                                    else viewModel.downloadTrack(track)
                                },
                                onMoreClick = { onAddToPlaylist(track) },
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                        }
                    }
                }

                val albums = profile?.albums.orEmpty()
                if (albums.isNotEmpty()) {
                    item(key = "artist_albums") {
                        ArtistReleaseShelf(
                            title = "Albums",
                            releases = albums,
                            onOpenRelease = onOpenAlbum
                        )
                    }
                }

                val singles = profile?.singles.orEmpty()
                if (singles.isNotEmpty()) {
                    item(key = "artist_singles") {
                        ArtistReleaseShelf(
                            title = "Singles & EPs",
                            releases = singles,
                            onOpenRelease = onOpenAlbum
                        )
                    }
                }

                // 4. Similar Artists / Recommended For You Carousel
                val similar = profile?.similarArtists.orEmpty()
                if (similar.isNotEmpty()) {
                    item(key = "artist_similar_carousel") {
                        SimilarArtistsShelf(
                            artists = similar,
                            onOpenArtist = onOpenArtist
                        )
                    }
                }
            }
        }

        // Pinned Collapsing Top Bar over Hero Banner
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(bgScrimTarget.copy(alpha = (heroScrollProgress * 0.92f).coerceIn(0f, 0.92f)))
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .liquidGlassPill()
                    .tactileClickable(onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = LowKeyColors.InkPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }

            AnimatedVisibility(
                visible = heroScrollProgress > 0.72f,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
            ) {
                Text(
                    text = profile?.name ?: target.artistName,
                    style = MaterialTheme.typography.titleMedium,
                    color = LowKeyColors.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .liquidGlassPill(
                        isSelected = uiState.isFavorite,
                        accentColor = LowKeyColors.CrimsonGlow
                    )
                    .tactileClickable { viewModel.toggleFavorite() }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (uiState.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = if (uiState.isFavorite) "Remove favorite artist" else "Mark favorite artist",
                    tint = if (uiState.isFavorite) LowKeyColors.CrimsonGlow else LowKeyColors.InkPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (uiState.isFavorite) "Favorite" else "Follow",
                    style = MaterialTheme.typography.labelLarge,
                    color = LowKeyColors.InkPrimary
                )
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
}

@Composable
private fun ArtistHeroBanner(
    artworkUrl: String?,
    motionArtworkUrl: String?,
    artistName: String,
    listenerLine: String,
    heroHeight: Dp,
    scrollOffsetPx: Float,
    overscrollPullPx: Float,
    bgColor: Color,
    reducedMotion: Boolean,
    onPlayAll: () -> Unit,
    onShuffleAll: () -> Unit
) {
    val palette = LocalDynamicPalette.current
    val resolvedUrl = remember(artworkUrl, motionArtworkUrl) {
        val raw = motionArtworkUrl?.takeIf { it.isNotBlank() } ?: artworkUrl
        raw?.replace(Regex("""=w\d+-h\d+[^&\s]*"""), "=w1440-h1440-l95-rj")
            ?.replace(Regex("""=s\d+[^&\s]*"""), "=s1440")
    }

    // Subtle Ken-Burns motion respecting reduced-motion preference
    val kenBurnsScale = if (!reducedMotion) {
        val transition = rememberInfiniteTransition(label = "artistHeroKenBurns")
        val s by transition.animateFloat(
            initialValue = 1.02f,
            targetValue = 1.09f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 11_000, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "kbScale"
        )
        s
    } else 1.02f

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heroHeight)
            .clip(RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp))
    ) {
        if (!resolvedUrl.isNullOrBlank()) {
            AsyncImage(
                model = resolvedUrl,
                contentDescription = artistName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val pullZoom = 1f + (overscrollPullPx / 650f)
                        scaleX = kenBurnsScale * pullZoom
                        scaleY = kenBurnsScale * pullZoom
                        translationY = scrollOffsetPx * 0.36f
                    }
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.primaryGlow.copy(alpha = 0.4f))
            )
        }

        // GTA VI Vice Horizon backdrop wash when active
        Box(
            modifier = Modifier
                .fillMaxSize()
                .viceHorizonWash(alpha = 0.32f)
        )

        // Apple Music-style gradient scrim melting seamlessly into page background
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.36f),
                        0.42f to Color.Transparent,
                        0.72f to bgColor.copy(alpha = 0.72f),
                        1.0f to bgColor
                    )
                )
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = artistName,
                style = MaterialTheme.typography.displayLarge,
                color = LowKeyColors.InkPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (listenerLine.isNotBlank()) {
                Text(
                    text = listenerLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LowKeyColors.InkSecondary
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .liquidGlassPill(isSelected = true, accentColor = palette.tertiaryAccent)
                        .tactileClickable(onClick = onPlayAll)
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = LowKeyColors.InkPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Play", style = MaterialTheme.typography.titleSmall, color = LowKeyColors.InkPrimary)
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .liquidGlassPill()
                        .tactileClickable(onClick = onShuffleAll)
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = null,
                        tint = LowKeyColors.InkPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Shuffle", style = MaterialTheme.typography.titleSmall, color = LowKeyColors.InkPrimary)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArtistAboutSection(
    bio: String?,
    originInfo: String?,
    genres: List<String>,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit
) {
    val palette = LocalDynamicPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .liquidGlass(shape = RoundedCornerShape(20.dp))
            .tactileClickable(pressedScale = 0.99f, onClick = onToggleExpand)
            .animateContentSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "About",
                style = MaterialTheme.typography.titleMedium,
                color = LowKeyColors.InkPrimary
            )
            Icon(
                imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (isExpanded) "Collapse bio" else "Expand bio",
                tint = LowKeyColors.InkSecondary,
                modifier = Modifier.size(20.dp)
            )
        }

        if (!originInfo.isNullOrBlank()) {
            Text(
                text = originInfo,
                style = LowKeyTextStyles.TabularBadge,
                color = palette.tertiaryAccent
            )
        }

        if (!bio.isNullOrBlank()) {
            Text(
                text = bio,
                style = MaterialTheme.typography.bodyMedium,
                color = LowKeyColors.InkSecondary,
                maxLines = if (isExpanded) 12 else 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (genres.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                genres.forEach { genre ->
                    Box(
                        modifier = Modifier
                            .liquidGlassPill(isSelected = true, accentColor = palette.primaryGlow)
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = genre,
                            style = LowKeyTextStyles.TabularBadge,
                            color = LowKeyColors.InkPrimary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SimilarArtistsShelf(
    artists: List<ArtistSummary>,
    onOpenArtist: (ArtistTarget) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            Text(
                text = "Similar Artists",
                style = MaterialTheme.typography.headlineMedium,
                color = LowKeyColors.InkPrimary
            )
            Text(
                text = "Recommended for your taste & listening history",
                style = MaterialTheme.typography.bodyMedium,
                color = LowKeyColors.InkSecondary
            )
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(artists, key = { it.id }) { artist ->
                Column(
                    modifier = Modifier
                        .width(136.dp)
                        .liquidGlass(shape = RoundedCornerShape(20.dp))
                        .tactileClickable {
                            onOpenArtist(
                                ArtistTarget(
                                    artistId = artist.id.takeIf { !it.startsWith("name:") },
                                    artistName = artist.name,
                                    artworkUrl = artist.artworkUrl
                                )
                            )
                        }
                        .padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    BespokeArtwork(
                        artworkUrl = artist.artworkUrl,
                        contentDescription = artist.name,
                        cornerRadius = 58.dp,
                        hiRes = true,
                        modifier = Modifier
                            .size(106.dp)
                            .clip(CircleShape)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = artist.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = LowKeyColors.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    artist.subscribers?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium,
                            color = LowKeyColors.InkTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistReleaseShelf(
    title: String,
    releases: List<AlbumSummary>,
    onOpenRelease: (PlaylistSummary) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = LowKeyColors.InkPrimary,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(releases, key = { it.id }) { release ->
                Column(
                    modifier = Modifier
                        .width(150.dp)
                        .liquidGlass(shape = RoundedCornerShape(20.dp))
                        .tactileClickable {
                            onOpenRelease(
                                PlaylistSummary(
                                    id = release.id,
                                    title = release.title,
                                    subtitle = release.year ?: release.artist,
                                    artworkUrl = release.artworkUrl,
                                    isUserOwned = false
                                )
                            )
                        }
                        .padding(10.dp)
                ) {
                    BespokeArtwork(
                        artworkUrl = release.artworkUrl,
                        contentDescription = release.title,
                        cornerRadius = 14.dp,
                        modifier = Modifier.size(130.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = release.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = LowKeyColors.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    release.year?.let {
                        Text(
                            text = it,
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
