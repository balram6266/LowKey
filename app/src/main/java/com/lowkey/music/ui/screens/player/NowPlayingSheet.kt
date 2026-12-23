package com.lowkey.music.ui.screens.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.lowkey.music.domain.model.ArtistTarget
import com.lowkey.music.domain.model.AudioQualityTier
import com.lowkey.music.domain.model.DownloadProgress
import com.lowkey.music.domain.model.DownloadStatus
import com.lowkey.music.domain.model.SyncedLyrics
import com.lowkey.music.domain.model.Track
import com.lowkey.music.player.PlaybackState
import com.lowkey.music.ui.components.AudiophileQualityBadge
import com.lowkey.music.ui.components.BespokeArtwork
import com.lowkey.music.ui.components.DeleteDownloadDialog
import com.lowkey.music.ui.components.LiquidScrubberBar
import com.lowkey.music.ui.components.formatTimeMs
import com.lowkey.music.ui.theme.AmbientMeshBackground
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.LowKeyTextStyles
import com.lowkey.music.ui.theme.RealTimeLiquidGlassBox
import com.lowkey.music.ui.theme.frostedCircularButton
import com.lowkey.music.ui.theme.liquidGlass
import com.lowkey.music.ui.theme.liquidGlassPill
import com.lowkey.music.ui.theme.tactileClickable
import kotlin.math.roundToInt

enum class NowPlayingMode {
    ARTWORK,
    LYRICS,
    QUEUE
}

@Composable
fun LiquidGlassMiniPlayer(
    playback: PlaybackState,
    positionMsFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    modifier: Modifier = Modifier
) {
    val track = playback.currentTrack ?: return
    val palette = LocalDynamicPalette.current
    val haptics = LocalHapticFeedback.current
    var swipeOffsetX by remember { mutableFloatStateOf(0f) }
    val animatedSwipeX by animateFloatAsState(
        targetValue = swipeOffsetX,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
        label = "miniSwipeX"
    )

    RealTimeLiquidGlassBox(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationX = animatedSwipeX * 0.42f
            }
            .pointerInput(track.id) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        swipeOffsetX = (swipeOffsetX + dragAmount).coerceIn(-220f, 220f)
                    },
                    onDragEnd = {
                        when {
                            swipeOffsetX < -85f -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSkipNext()
                            }
                            swipeOffsetX > 85f -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSkipPrevious()
                            }
                        }
                        swipeOffsetX = 0f
                    },
                    onDragCancel = { swipeOffsetX = 0f }
                )
            }
            .tactileClickable(pressedScale = 0.985f, onClick = onExpand),
        shape = RoundedCornerShape(50),
        tintColor = palette.deepShadow,
        tintAlpha = 0.50f,
        blurRadiusDp = 22.dp,
        specularTopAlpha = 0.72f,
        shadowElevation = 20.dp,
        ambientGlowColor = palette.primaryGlow
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AnimatedContent(
                    targetState = track.artworkUrl,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(180)) },
                    label = "miniArtCrossfade"
                ) { artUrl ->
                    BespokeArtwork(
                        artworkUrl = artUrl,
                        contentDescription = track.title,
                        cornerRadius = 22.dp,
                        modifier = Modifier.size(44.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = LowKeyColors.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (playback.isBuffering) "Loading…" else track.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (playback.isBuffering) palette.tertiaryAccent else LowKeyColors.InkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        val tierPrefix = when (playback.formatInfo.qualityTier) {
                            AudioQualityTier.LOW -> "SAVER"
                            AudioQualityTier.HIGH -> "HIGH"
                            AudioQualityTier.STUDIO_256 -> "STUDIO"
                            AudioQualityTier.MAXIMUM -> "ULTRA"
                        }
                        Text(
                            text = "• ${if (playback.formatInfo.isOffline) "OFFLINE" else tierPrefix} • ${playback.formatInfo.badgeLabel}",
                            style = LowKeyTextStyles.TabularBadge,
                            color = if (playback.formatInfo.isHiRes) LowKeyColors.HiResGold else LowKeyColors.OpusTeal
                        )
                    }
                }

                IconButton(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onTogglePlayPause()
                }) {
                    if (playback.isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = LowKeyColors.InkPrimary
                        )
                    } else {
                        AnimatedContent(
                            targetState = playback.isPlaying,
                            transitionSpec = {
                                (fadeIn(tween(140)) + scaleIn(initialScale = 0.82f)) togetherWith
                                    (fadeOut(tween(100)) + scaleOut(targetScale = 0.82f))
                            },
                            label = "miniPlayPauseIcon"
                        ) { playing ->
                            Icon(
                                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Play or Pause",
                                tint = LowKeyColors.InkPrimary,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                }

                IconButton(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSkipNext()
                }) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next",
                        tint = LowKeyColors.InkPrimary,
                        modifier = Modifier.size(25.dp)
                    )
                }
            }

            MiniPlayerProgressStrip(
                positionMsFlow = positionMsFlow,
                durationMs = playback.durationMs,
                accentColor = palette.tertiaryAccent
            )
        }
    }
}

@Composable
private fun MiniPlayerProgressStrip(
    positionMsFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    durationMs: Long,
    accentColor: Color
) {
    val positionMs by positionMsFlow.collectAsStateWithLifecycle()
    val progress = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.5.dp)
    ) {
        drawRect(color = Color.White.copy(alpha = 0.08f))
        if (progress > 0f) {
            drawRect(
                brush = Brush.horizontalGradient(listOf(accentColor, Color.White)),
                size = Size(width = size.width * progress, height = size.height)
            )
        }
    }
}

@Composable
fun NowPlayingFullScreen(
    viewModel: NowPlayingViewModel,
    showEqualizerSheet: Boolean,
    onSetShowEqualizerSheet: (Boolean) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onOpenArtist: (ArtistTarget) -> Unit,
    onOpenJam: () -> Unit,
    isJamActive: Boolean = false,
    jamParticipantCount: Int = 0,
    onCollapse: () -> Unit
) {
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    val isLyricsLoading by viewModel.isLyricsLoading.collectAsStateWithLifecycle()
    val isLiked by viewModel.isCurrentTrackLiked.collectAsStateWithLifecycle()
    val isDownloaded by viewModel.isCurrentTrackDownloaded.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadsState.collectAsStateWithLifecycle()
    val eqState by viewModel.eqState.collectAsStateWithLifecycle()
    val spatializerStatus by viewModel.spatializerStatus.collectAsStateWithLifecycle()
    val audioSettings by viewModel.audioSettings.collectAsStateWithLifecycle()

    val track = playback.currentTrack ?: return
    val downloadProgress = downloads[track.id]
    val palette = LocalDynamicPalette.current
    val haptics = LocalHapticFeedback.current

    var mode by remember { mutableStateOf(NowPlayingMode.ARTWORK) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var showAudioQualitySheet by remember { mutableStateOf(false) }
    var showDeleteDownloadDialog by remember { mutableStateOf(false) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val animatedDragY by animateFloatAsState(
        targetValue = dragOffsetY,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "dismissDragY"
    )

    val artworkZoom by animateFloatAsState(
        targetValue = if (playback.isPlaying) 1.03f else 1.0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow),
        label = "immersiveArtworkScale"
    )

    val bestPartTargetMs = remember(track.id, lyrics, playback.durationMs) {
        detectBestPartTimestampMs(lyrics, playback.durationMs)
    }

    AmbientMeshBackground(
        palette = palette,
        intensity = if (mode == NowPlayingMode.LYRICS) 1.18f else 1.05f,
        animateMotion = true,
        allowPureAmoledBlack = false,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                translationY = animatedDragY.coerceAtLeast(0f)
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onVerticalDrag = { change, dragAmount ->
                        if (dragOffsetY > 0f || dragAmount > 0f) {
                            change.consume()
                            dragOffsetY = (dragOffsetY + dragAmount).coerceAtLeast(0f)
                        }
                    },
                    onDragEnd = {
                        if (dragOffsetY > 220f) {
                            onCollapse()
                        }
                        dragOffsetY = 0f
                    },
                    onDragCancel = { dragOffsetY = 0f }
                )
            }
    ) {
        // Full-Bleed Edge-to-Edge Artwork starting from top edge behind status bar
        // Masked with a vertical alpha gradient scrim (DstIn) into the dynamic blurred Palette background
        if (mode == NowPlayingMode.ARTWORK) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.62f)
                    .align(Alignment.TopCenter)
                    .clipToBounds()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.0f to Color.Black,
                                0.48f to Color.Black,
                                0.68f to Color.Black.copy(alpha = 0.72f),
                                0.84f to Color.Black.copy(alpha = 0.28f),
                                0.94f to Color.Black.copy(alpha = 0.06f),
                                1.0f to Color.Transparent
                            ),
                            blendMode = BlendMode.DstIn
                        )
                    }
            ) {
                AnimatedContent(
                    targetState = track.id to track.artworkUrl,
                    transitionSpec = { fadeIn(tween(340)) togetherWith fadeOut(tween(260)) },
                    label = "fullArtworkCrossfade",
                    modifier = Modifier.fillMaxSize()
                ) { (_, artUrl) ->
                    BespokeArtwork(
                        artworkUrl = artUrl,
                        contentDescription = track.title,
                        cornerRadius = 0.dp,
                        hiRes = true,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = artworkZoom
                                scaleY = artworkZoom
                            }
                    )
                }
                // Subtle top status-bar protective scrim so top frosted buttons stay crisp
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.Black.copy(alpha = 0.36f),
                                1.0f to Color.Transparent
                            )
                        )
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(bottom = 14.dp)
        ) {
            // Top Controls Bar: Frosted Circular Dismiss | Jam Pill | Frosted Circular EQ
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .frostedCircularButton()
                        .tactileClickable(onClick = onCollapse),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Collapse",
                        tint = LowKeyColors.InkPrimary,
                        modifier = Modifier.size(24.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .height(38.dp)
                            .liquidGlassPill(
                                isSelected = isJamActive,
                                accentColor = LowKeyColors.OpusTeal
                            )
                            .tactileClickable(onClick = onOpenJam)
                            .padding(horizontal = 12.dp),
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
                            text = if (isJamActive) "LIVE • ${jamParticipantCount.coerceAtLeast(1)}" else "Jam",
                            style = LowKeyTextStyles.TabularBadge,
                            color = if (isJamActive) LowKeyColors.OpusTeal else LowKeyColors.InkPrimary
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .frostedCircularButton(
                                isActive = eqState.equalizerEnabled || eqState.bassBoostEnabled || eqState.dolbyAtmosEnabled,
                                accentColor = palette.tertiaryAccent
                            )
                            .tactileClickable { onSetShowEqualizerSheet(true) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "Equalizer & Dolby Atmos",
                            tint = LowKeyColors.InkPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Center Stage: Immersive Full-Bleed Artwork Overlay (swipe left/right for next/previous) OR Live Synced Lyrics
            var stageSwipeX by remember { mutableFloatStateOf(0f) }
            val animatedStageSwipeX by animateFloatAsState(
                targetValue = stageSwipeX,
                animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
                label = "stageSwipeX"
            )

            AnimatedContent(
                targetState = mode,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer {
                        if (mode == NowPlayingMode.ARTWORK) {
                            translationX = animatedStageSwipeX * 0.35f
                        }
                    }
                    .pointerInput(track.id, mode) {
                        if (mode == NowPlayingMode.ARTWORK) {
                            detectHorizontalDragGestures(
                                onHorizontalDrag = { change, dragAmount ->
                                    change.consume()
                                    stageSwipeX = (stageSwipeX + dragAmount).coerceIn(-280f, 280f)
                                },
                                onDragEnd = {
                                    when {
                                        stageSwipeX < -95f -> viewModel.skipNext()
                                        stageSwipeX > 95f -> viewModel.skipPrevious(forcePrevious = true)
                                    }
                                    stageSwipeX = 0f
                                },
                                onDragCancel = { stageSwipeX = 0f }
                            )
                        }
                    },
                label = "nowPlayingMode"
            ) { activeMode ->
                when (activeMode) {
                    NowPlayingMode.ARTWORK -> {
                        ImmersiveArtworkStage(
                            track = track,
                            positionMsFlow = viewModel.positionMs,
                            lyrics = lyrics,
                            isLiked = isLiked,
                            isDownloaded = isDownloaded,
                            downloadProgress = downloadProgress,
                            isAtmosOn = eqState.dolbyAtmosEnabled,
                            bestPartMs = bestPartTargetMs,
                            onJumpBestPart = { targetMs -> viewModel.seekTo(targetMs) },
                            onToggleLike = viewModel::toggleLike,
                            onDownload = {
                                if (isDownloaded) showDeleteDownloadDialog = true
                                else viewModel.downloadCurrentTrack()
                            },
                            onArtistClick = {
                                onOpenArtist(
                                    ArtistTarget(
                                        artistId = track.artistId,
                                        artistName = track.artist,
                                        artworkUrl = track.artworkUrl
                                    )
                                )
                            },
                            onAddToPlaylist = { onAddToPlaylist(track) },
                            onOpenEqualizer = { onSetShowEqualizerSheet(true) },
                            onOpenFullLyrics = { mode = NowPlayingMode.LYRICS }
                        )
                    }
                    NowPlayingMode.LYRICS -> {
                        LiveLyricsView(
                            lyrics = lyrics,
                            isLoading = isLyricsLoading,
                            positionMsFlow = viewModel.positionMs,
                            onSeekToMs = viewModel::seekTo
                        )
                    }
                    NowPlayingMode.QUEUE -> {
                        QueueView(
                            queue = playback.queue,
                            currentIndex = playback.currentIndex,
                            isPlaying = playback.isPlaying,
                            onJumpToIndex = viewModel::jumpToQueueIndex,
                            onMoveItem = viewModel::moveQueueItem,
                            onRemoveItem = viewModel::removeQueueItem,
                            infiniteRadioEnabled = playback.infiniteRadioEnabled,
                            isFetchingRadio = playback.isFetchingRadio
                        )
                    }
                }
            }

            // Scrubber + Transport + Utility Strip (Lyrics | Infinite Radio | Sleep)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (mode != NowPlayingMode.ARTWORK) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleLarge,
                            color = LowKeyColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            modifier = Modifier.tactileClickable {
                                onOpenArtist(
                                    ArtistTarget(
                                        artistId = track.artistId,
                                        artistName = track.artist,
                                        artworkUrl = track.artworkUrl
                                    )
                                )
                            },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = track.artist,
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = "View artist",
                                tint = LowKeyColors.InkSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Custom Scrub Bar (isolated state collection avoids recomposing NowPlayingFullScreen every 200ms)
                NowPlayingScrubberSection(
                    positionMsFlow = viewModel.positionMs,
                    durationMs = playback.durationMs,
                    isPlaying = playback.isPlaying,
                    onSeek = viewModel::seekTo,
                    modifier = Modifier.padding(top = 6.dp, bottom = 4.dp)
                )

                playback.playbackError?.let { errMsg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(
                                shape = RoundedCornerShape(14.dp),
                                tintColor = LowKeyColors.CrimsonGlow,
                                tintAlpha = 0.20f,
                                shadowElevation = 0.dp
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = LowKeyColors.CrimsonGlow,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = errMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = LowKeyColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            modifier = Modifier
                                .liquidGlassPill(isSelected = true, accentColor = palette.tertiaryAccent)
                                .tactileClickable { viewModel.retryCurrentTrack() }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "Retry",
                                style = LowKeyTextStyles.TabularBadge,
                                color = LowKeyColors.InkPrimary
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = viewModel::toggleShuffle) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (playback.shuffleEnabled) palette.tertiaryAccent else LowKeyColors.InkSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .tactileClickable(pressedScale = 0.88f, onClick = { viewModel.skipPrevious(false) }),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "Previous",
                            tint = LowKeyColors.InkPrimary,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.96f))
                            .tactileClickable(pressedScale = 0.90f) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.togglePlayPause()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (playback.isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.8.dp,
                                color = LowKeyColors.VoidBlack
                            )
                        } else {
                            AnimatedContent(
                                targetState = playback.isPlaying,
                                transitionSpec = {
                                    (fadeIn(tween(150)) + scaleIn(initialScale = 0.80f)) togetherWith
                                        (fadeOut(tween(100)) + scaleOut(targetScale = 0.80f))
                                },
                                label = "fullPlayPauseIcon"
                            ) { playing ->
                                Icon(
                                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = "Play or Pause",
                                    tint = LowKeyColors.VoidBlack,
                                    modifier = Modifier.size(40.dp)
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .tactileClickable(pressedScale = 0.88f, onClick = viewModel::skipNext),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Next",
                            tint = LowKeyColors.InkPrimary,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    IconButton(onClick = viewModel::cycleRepeat) {
                        val icon = if (playback.repeatMode == Player.REPEAT_MODE_ONE) {
                            Icons.Rounded.RepeatOne
                        } else {
                            Icons.Rounded.Repeat
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = "Repeat",
                            tint = if (playback.repeatMode != Player.REPEAT_MODE_OFF) palette.tertiaryAccent else LowKeyColors.InkSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                // Apple Music Style Interactive Volume Slider
                AppleMusicVolumeSlider()

                // Bottom Utility Strip: Lyrics | Queue | Infinite Radio | Sleep
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ModeActionPill(
                        icon = Icons.Rounded.Lyrics,
                        label = "Lyrics",
                        selected = mode == NowPlayingMode.LYRICS,
                        accent = palette.tertiaryAccent,
                        onClick = {
                            mode = if (mode == NowPlayingMode.LYRICS) NowPlayingMode.ARTWORK else NowPlayingMode.LYRICS
                        }
                    )

                    ModeActionPill(
                        icon = Icons.AutoMirrored.Rounded.QueueMusic,
                        label = "Queue",
                        selected = mode == NowPlayingMode.QUEUE,
                        accent = palette.primaryGlow,
                        onClick = {
                            mode = if (mode == NowPlayingMode.QUEUE) NowPlayingMode.ARTWORK else NowPlayingMode.QUEUE
                        }
                    )

                    ModeActionPill(
                        icon = Icons.Rounded.AllInclusive,
                        label = if (playback.isFetchingRadio) "Radio…" else "Radio",
                        selected = playback.infiniteRadioEnabled,
                        accent = LowKeyColors.OpusTeal,
                        onClick = viewModel::toggleInfiniteRadio
                    )

                    ModeActionPill(
                        icon = Icons.Rounded.Bedtime,
                        label = playback.sleepTimerRemainingMs?.let { formatTimeMs(it) } ?: "Sleep",
                        selected = playback.sleepTimerRemainingMs != null,
                        accent = LowKeyColors.WarmAmber,
                        onClick = { showSleepTimerSheet = true }
                    )
                }

                // Centered Audio Codec / Quality Pill at the very bottom
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    AudiophileQualityBadge(
                        formatInfo = playback.formatInfo,
                        onClick = { showAudioQualitySheet = true }
                    )
                }
            }
        }
    }

    if (showEqualizerSheet) {
        EqualizerSheet(
            eqState = eqState,
            spatializerStatus = spatializerStatus,
            onDismiss = { onSetShowEqualizerSheet(false) },
            onToggleEqEnabled = viewModel::setEqEnabled,
            onSelectPreset = viewModel::selectEqPreset,
            onUpdateBand = viewModel::updateEqBand,
            onToggleBassBoost = viewModel::setBassBoostEnabled,
            onSetBassBoost = viewModel::setBassBoost,
            onToggleDolbyAtmos = viewModel::setVirtualizer,
            onSelectAtmosMode = viewModel::setAtmosMode
        )
    }

    if (showAudioQualitySheet) {
        AudioQualityEngineSheet(
            formatInfo = playback.formatInfo,
            settings = audioSettings,
            isOnWifi = viewModel.isOnWifi(),
            onSelectWifiQuality = viewModel::setWifiQuality,
            onSelectMobileQuality = viewModel::setMobileQuality,
            onToggleEnhancement = viewModel::setAudioEnhancement,
            onToggleNormalization = viewModel::setAudioNormalization,
            onToggleSkipSilence = viewModel::setSkipSilence,
            onOpenEqualizer = { onSetShowEqualizerSheet(true) },
            onDismiss = { showAudioQualitySheet = false }
        )
    }

    if (showDeleteDownloadDialog) {
        DeleteDownloadDialog(
            title = "Delete Downloaded Song?",
            message = "Remove '${track.title}' from offline device storage?",
            onConfirm = {
                viewModel.deleteCurrentDownload()
                showDeleteDownloadDialog = false
            },
            onDismiss = { showDeleteDownloadDialog = false }
        )
    }

    if (showSleepTimerSheet) {
        SleepTimerSheet(
            remainingMs = playback.sleepTimerRemainingMs,
            onSelectMinutes = { mins ->
                viewModel.setSleepTimer(mins)
                showSleepTimerSheet = false
            },
            onDismiss = { showSleepTimerSheet = false }
        )
    }
}

@Composable
private fun ImmersiveArtworkStage(
    track: Track,
    positionMsFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    lyrics: SyncedLyrics?,
    isLiked: Boolean,
    isDownloaded: Boolean,
    downloadProgress: DownloadProgress?,
    isAtmosOn: Boolean,
    bestPartMs: Long?,
    onJumpBestPart: (Long) -> Unit,
    onToggleLike: () -> Unit,
    onDownload: () -> Unit,
    onArtistClick: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onOpenFullLyrics: () -> Unit
) {
    val palette = LocalDynamicPalette.current
    val isDownloading = downloadProgress?.status == DownloadStatus.DOWNLOADING
    val positionMs by positionMsFlow.collectAsStateWithLifecycle()
    val isNearBestPart = bestPartMs != null && kotlin.math.abs(positionMs - bestPartMs) < 12_000L

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.Bottom
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (bestPartMs != null) {
                Row(
                    modifier = Modifier
                        .liquidGlassPill(
                            isSelected = isNearBestPart,
                            accentColor = palette.tertiaryAccent
                        )
                        .tactileClickable { onJumpBestPart(bestPartMs) }
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = if (isNearBestPart) LowKeyColors.HiResGold else palette.tertiaryAccent,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Best Part",
                        style = MaterialTheme.typography.labelLarge,
                        color = LowKeyColors.InkPrimary
                    )
                }
            }

            if (isAtmosOn) {
                Row(
                    modifier = Modifier
                        .liquidGlassPill(isSelected = true, accentColor = LowKeyColors.OpusTeal)
                        .tactileClickable(onClick = onOpenEqualizer)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = "DOLBY ATMOS",
                        style = LowKeyTextStyles.TabularBadge,
                        color = LowKeyColors.OpusTeal
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.displayMedium,
                    color = LowKeyColors.InkPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.tactileClickable(pressedScale = 0.96f, onClick = onArtistClick),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.titleMedium,
                        color = LowKeyColors.InkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = "Open artist profile",
                        tint = LowKeyColors.InkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Frosted Circular Action Buttons
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .frostedCircularButton()
                        .tactileClickable(onClick = onAddToPlaylist),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        contentDescription = "Add to playlist",
                        tint = LowKeyColors.InkPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                }

                val isFailed = downloadProgress?.status == DownloadStatus.FAILED
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .frostedCircularButton(
                            isActive = isDownloaded || isFailed,
                            accentColor = if (isFailed) LowKeyColors.CrimsonGlow else LowKeyColors.OpusTeal
                        )
                        .tactileClickable(onClick = onDownload),
                    contentAlignment = Alignment.Center
                ) {
                    if (isDownloading) {
                        CircularProgressIndicator(
                            progress = { downloadProgress?.progress ?: 0f },
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = LowKeyColors.OpusTeal
                        )
                    } else {
                        Icon(
                            imageVector = when {
                                isDownloaded -> Icons.Rounded.CheckCircle
                                isFailed -> Icons.Rounded.ErrorOutline
                                else -> Icons.Rounded.Download
                            },
                            contentDescription = when {
                                isDownloaded -> "Remove offline download"
                                isFailed -> "Download failed — tap to retry"
                                else -> "Download offline"
                            },
                            tint = when {
                                isDownloaded -> LowKeyColors.OpusTeal
                                isFailed -> LowKeyColors.CrimsonGlow
                                else -> LowKeyColors.InkPrimary
                            },
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .frostedCircularButton(isActive = isLiked, accentColor = LowKeyColors.CrimsonGlow)
                        .tactileClickable(onClick = onToggleLike),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "Like track",
                        tint = if (isLiked) LowKeyColors.CrimsonGlow else LowKeyColors.InkPrimary,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        }

        InlineSyncedLyricPill(
            positionMsFlow = positionMsFlow,
            lyrics = lyrics,
            onOpenFullLyrics = onOpenFullLyrics
        )
        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun InlineSyncedLyricPill(
    positionMsFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    lyrics: SyncedLyrics?,
    onOpenFullLyrics: () -> Unit
) {
    if (lyrics == null) return
    val palette = LocalDynamicPalette.current
    val positionMs by positionMsFlow.collectAsStateWithLifecycle()
    val activeLyricLine = remember(lyrics, positionMs) {
        when {
            lyrics.isSynced -> lyrics.lines.lastOrNull { it.timestampMs <= positionMs + 180L }?.text
            !lyrics.plainLyrics.isNullOrBlank() -> lyrics.plainLyrics.lineSequence().firstOrNull { it.isNotBlank() }
            else -> null
        }
    }
    if (!activeLyricLine.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = RoundedCornerShape(50),
                    tintColor = palette.primaryGlow,
                    tintAlpha = 0.24f,
                    shadowElevation = 0.dp
                )
                .tactileClickable(pressedScale = 0.98f, onClick = onOpenFullLyrics)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Lyrics,
                contentDescription = null,
                tint = palette.tertiaryAccent,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = activeLyricLine,
                style = MaterialTheme.typography.bodyMedium,
                color = LowKeyColors.InkPrimary.copy(alpha = 0.94f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ModeActionPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .liquidGlassPill(isSelected = selected, accentColor = accent)
            .tactileClickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary,
            modifier = Modifier.size(17.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary
        )
    }
}

@Composable
private fun AppleMusicVolumeSlider(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val maxVolume = remember(audioManager) {
        audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
    }
    var currentVol by remember(audioManager) {
        mutableIntStateOf(audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: (maxVolume / 2))
    }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(currentVol.toFloat() / maxVolume.toFloat()) }
    var barWidthPx by remember { mutableFloatStateOf(1f) }

    DisposableEffect(context, audioManager) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (!isDragging && audioManager != null) {
                    currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                }
            }
        }
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    val fraction = if (isDragging) dragFraction else (currentVol.toFloat() / maxVolume.toFloat()).coerceIn(0f, 1f)

    fun applyVolumeFraction(f: Float) {
        val clamped = f.coerceIn(0f, 1f)
        val targetStep = (clamped * maxVolume).roundToInt().coerceIn(0, maxVolume)
        currentVol = targetStep
        audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.VolumeDown,
            contentDescription = "Lower volume",
            tint = LowKeyColors.InkSecondary.copy(alpha = 0.78f),
            modifier = Modifier
                .size(18.dp)
                .tactileClickable {
                    val next = (currentVol - 1).coerceAtLeast(0)
                    currentVol = next
                    audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                }
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .height(22.dp)
                .onSizeChanged { barWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(maxVolume) {
                    detectTapGestures { offset ->
                        applyVolumeFraction(offset.x / barWidthPx)
                    }
                }
                .pointerInput(maxVolume) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            dragFraction = (offset.x / barWidthPx).coerceIn(0f, 1f)
                            applyVolumeFraction(dragFraction)
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            dragFraction = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                            applyVolumeFraction(dragFraction)
                        },
                        onDragEnd = { isDragging = false },
                        onDragCancel = { isDragging = false }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isDragging) 6.dp else 4.dp)
            ) {
                val h = size.height
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.18f),
                    topLeft = Offset.Zero,
                    size = Size(size.width, h),
                    cornerRadius = CornerRadius(h / 2f, h / 2f)
                )
                val activeW = (size.width * fraction).coerceIn(0f, size.width)
                if (activeW > 1f) {
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.88f),
                        topLeft = Offset.Zero,
                        size = Size(activeW, h),
                        cornerRadius = CornerRadius(h / 2f, h / 2f)
                    )
                }
            }
        }

        Icon(
            imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
            contentDescription = "Raise volume",
            tint = LowKeyColors.InkSecondary.copy(alpha = 0.78f),
            modifier = Modifier
                .size(18.dp)
                .tactileClickable {
                    val next = (currentVol + 1).coerceAtMost(maxVolume)
                    currentVol = next
                    audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                }
        )
    }
}

private fun detectBestPartTimestampMs(lyrics: SyncedLyrics?, durationMs: Long): Long? {
    if (lyrics != null && lyrics.isSynced && lyrics.lines.size >= 6) {
        val counts = HashMap<String, Int>()
        val firstTime = HashMap<String, Long>()
        for (line in lyrics.lines) {
            val clean = line.text.lowercase().replace(Regex("[^a-z0-9 ]"), "").trim()
            if (clean.length < 10) continue
            counts[clean] = (counts[clean] ?: 0) + 1
            firstTime.putIfAbsent(clean, line.timestampMs)
        }
        val chorusEntry = counts.entries
            .filter { it.value >= 2 }
            .maxByOrNull { it.value }
        if (chorusEntry != null) {
            return firstTime[chorusEntry.key]
        }
        // Otherwise jump ~36% into the lyrics
        val midIdx = (lyrics.lines.size * 0.36f).toInt().coerceIn(0, lyrics.lines.lastIndex)
        return lyrics.lines[midIdx].timestampMs
    }
    return if (durationMs > 25_000L) (durationMs * 0.36f).toLong() else null
}

@Composable
private fun SleepTimerSheet(
    remainingMs: Long?,
    onSelectMinutes: (Int?) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalDynamicPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = LowKeyColors.Obsidian,
        contentColor = LowKeyColors.InkPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Sleep Timer",
                style = MaterialTheme.typography.headlineMedium,
                color = LowKeyColors.InkPrimary
            )
            val options = listOf(10, 20, 30, 45, 60, 90)
            options.forEach { mins ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(shape = RoundedCornerShape(16.dp), shadowElevation = 0.dp)
                        .tactileClickable { onSelectMinutes(mins) }
                        .padding(horizontal = 16.dp, vertical = 13.dp)
                ) {
                    Text(
                        text = "$mins minutes",
                        style = MaterialTheme.typography.titleMedium,
                        color = LowKeyColors.InkPrimary
                    )
                }
            }
            if (remainingMs != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(
                            shape = RoundedCornerShape(16.dp),
                            tintColor = palette.tertiaryAccent,
                            tintAlpha = 0.25f,
                            shadowElevation = 0.dp
                        )
                        .tactileClickable { onSelectMinutes(null) }
                        .padding(horizontal = 16.dp, vertical = 13.dp)
                ) {
                    Text(
                        text = "Cancel Sleep Timer (${formatTimeMs(remainingMs)})",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.tertiaryAccent
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingScrubberSection(
    positionMsFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    durationMs: Long,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val scrubberPosMs by positionMsFlow.collectAsStateWithLifecycle()
    LiquidScrubberBar(
        positionMs = scrubberPosMs,
        durationMs = durationMs,
        isPlaying = isPlaying,
        onSeek = onSeek,
        modifier = modifier
    )
}
