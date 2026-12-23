package com.lowkey.music.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.lowkey.music.data.local.prefs.LocalProfilePhoto
import com.lowkey.music.domain.model.AudioStreamFormatInfo
import com.lowkey.music.domain.model.DownloadProgress
import com.lowkey.music.domain.model.DownloadStatus
import com.lowkey.music.domain.model.Track
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LocalReducedMotion
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.LowKeyTextStyles
import com.lowkey.music.ui.theme.artworkGlow
import com.lowkey.music.ui.theme.liquidGlass
import com.lowkey.music.ui.theme.liquidGlassPill
import com.lowkey.music.ui.theme.tactileClickable
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun BespokeArtwork(
    artworkUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    glowColor: Color? = null,
    hiRes: Boolean = false
) {
    val shape = RoundedCornerShape(cornerRadius)
    val resolvedUrl = remember(artworkUrl, hiRes) {
        if (!hiRes || artworkUrl.isNullOrBlank()) artworkUrl
        else artworkUrl
            .replace(Regex("""=w\d+-h\d+[^&\s]*"""), "=w1440-h1440-l95-rj")
            .replace(Regex("""=s\d+[^&\s]*"""), "=s1440")
            .replace("/mqdefault.jpg", "/sddefault.jpg")
            .replace("/hqdefault.jpg", "/sddefault.jpg")
    }

    val baseModifier = if (glowColor != null) {
        modifier.artworkGlow(glowColor = glowColor, cornerRadius = cornerRadius, alpha = 0.52f)
    } else {
        modifier
    }

    Box(
        modifier = baseModifier
            .clip(shape)
            .background(LowKeyColors.ElevatedSlate),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = LowKeyColors.InkMuted,
            modifier = Modifier.size(28.dp)
        )
        if (!resolvedUrl.isNullOrBlank()) {
            AsyncImage(
                model = resolvedUrl,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                filterQuality = androidx.compose.ui.graphics.FilterQuality.High,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun UserProfileAvatar(
    localPhoto: LocalProfilePhoto,
    remoteAvatarUrl: String?,
    displayName: String?,
    accentColor: Color,
    size: Dp = 58.dp,
    showEditBadge: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val localFile = remember(localPhoto.path, localPhoto.updatedAtMs) {
        localPhoto.path?.let { java.io.File(it) }?.takeIf { it.exists() && it.length() > 0L }
    }
    val monogram = remember(displayName) {
        displayName?.trim()?.firstOrNull()?.uppercaseChar()?.toString() ?: "L"
    }

    Box(
        modifier = modifier
            .size(size)
            .let { if (onClick != null) it.tactileClickable(onClick = onClick) else it }
    ) {
        when {
            localFile != null -> {
                val request = remember(localFile.absolutePath, localPhoto.updatedAtMs) {
                    ImageRequest.Builder(context)
                        .data(localFile)
                        .memoryCacheKey("profile_avatar_${localPhoto.updatedAtMs}")
                        .diskCacheKey("profile_avatar_${localPhoto.updatedAtMs}")
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = displayName ?: "Profile photo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(size)
                        .clip(CircleShape)
                        .border(1.5.dp, accentColor.copy(alpha = 0.72f), CircleShape)
                )
            }
            !remoteAvatarUrl.isNullOrBlank() -> {
                BespokeArtwork(
                    artworkUrl = remoteAvatarUrl,
                    contentDescription = displayName,
                    cornerRadius = size / 2f,
                    modifier = Modifier
                        .size(size)
                        .border(1.2.dp, accentColor.copy(alpha = 0.45f), CircleShape)
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .size(size)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.22f))
                        .border(1.2.dp, accentColor.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = monogram,
                        style = if (size >= 40.dp) {
                            MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        } else {
                            MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                        },
                        color = LowKeyColors.InkPrimary
                    )
                }
            }
        }

        if (showEditBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(LowKeyColors.Obsidian)
                    .border(1.dp, accentColor, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "Edit profile photo",
                    tint = accentColor,
                    modifier = Modifier.size(12.dp)
                )
            }
        }
    }
}

@Composable
fun AudiophileQualityBadge(
    formatInfo: AudioStreamFormatInfo,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val accent = if (formatInfo.isHiRes) LowKeyColors.HiResGold else LowKeyColors.OpusTeal
    val tierShort = when (formatInfo.qualityTier) {
        com.lowkey.music.domain.model.AudioQualityTier.LOW -> "SAVER"
        com.lowkey.music.domain.model.AudioQualityTier.HIGH -> "HIGH"
        com.lowkey.music.domain.model.AudioQualityTier.STUDIO_256 -> "STUDIO"
        com.lowkey.music.domain.model.AudioQualityTier.MAXIMUM -> "ULTRA"
    }
    Row(
        modifier = modifier
            .liquidGlassPill(
                isSelected = true,
                accentColor = accent
            )
            .let { if (onClick != null) it.tactileClickable(onClick = onClick) else it }
            .padding(horizontal = 11.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.HighQuality,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = if (formatInfo.isOffline) "OFFLINE" else tierShort,
            style = LowKeyTextStyles.TabularBadge,
            color = accent
        )
        Text(
            text = "•",
            style = LowKeyTextStyles.TabularBadge,
            color = LowKeyColors.InkSecondary
        )
        Text(
            text = formatInfo.badgeLabel,
            style = LowKeyTextStyles.TabularBadge,
            color = LowKeyColors.InkPrimary.copy(alpha = 0.92f)
        )
        Text(
            text = "•",
            style = LowKeyTextStyles.TabularBadge,
            color = LowKeyColors.InkSecondary
        )
        Text(
            text = formatInfo.detailReadout,
            style = LowKeyTextStyles.TabularBadge,
            color = LowKeyColors.InkPrimary.copy(alpha = 0.88f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (formatInfo.isEnhanced) {
            Text(
                text = "•",
                style = LowKeyTextStyles.TabularBadge,
                color = LowKeyColors.InkSecondary
            )
            Text(
                text = "DSP",
                style = LowKeyTextStyles.TabularBadge,
                color = LowKeyColors.HiResGold
            )
        }
    }
}

@Composable
fun LiquidScrubberBar(
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalDynamicPalette.current
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var barWidthPx by remember { mutableFloatStateOf(1f) }

    val actualFraction = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val displayFraction = if (isDragging) dragFraction else actualFraction

    val trackHeight by animateDpAsState(
        targetValue = if (isDragging) 7.dp else 3.5.dp,
        animationSpec = spring(dampingRatio = 0.72f),
        label = "scrubberHeight"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
                .onSizeChanged { barWidthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(durationMs) {
                    detectTapGestures { offset ->
                        if (durationMs > 0L) {
                            val fraction = (offset.x / barWidthPx).coerceIn(0f, 1f)
                            onSeek((fraction * durationMs).toLong())
                        }
                    }
                }
                .pointerInput(durationMs) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            dragFraction = (offset.x / barWidthPx).coerceIn(0f, 1f)
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            dragFraction = (change.position.x / barWidthPx).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            if (durationMs > 0L) {
                                onSeek((dragFraction * durationMs).toLong())
                            }
                            isDragging = false
                        },
                        onDragCancel = { isDragging = false }
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight + 10.dp)
            ) {
                val centerY = size.height / 2f
                val h = trackHeight.toPx()
                val activeW = (size.width * displayFraction).coerceIn(0f, size.width)

                // Unplayed subtle slim track
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.18f),
                    topLeft = Offset(0f, centerY - h / 2f),
                    size = Size(size.width, h),
                    cornerRadius = CornerRadius(h / 2f, h / 2f)
                )

                // Played segment: clean slim glowing bar
                if (activeW > 1f) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            listOf(palette.tertiaryAccent, Color.White)
                        ),
                        topLeft = Offset(0f, centerY - h / 2f),
                        size = Size(activeW, h),
                        cornerRadius = CornerRadius(h / 2f, h / 2f)
                    )

                    val thumbRadius = if (isDragging) 6.5.dp.toPx() else 4.dp.toPx()
                    drawCircle(
                        color = Color.White,
                        radius = thumbRadius,
                        center = Offset(activeW, centerY)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        val displayedPos = if (isDragging) (dragFraction * durationMs).toLong() else positionMs
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = formatTimeMs(displayedPos),
                style = LowKeyTextStyles.TabularTimer,
                color = LowKeyColors.InkSecondary
            )
            Text(
                text = "-${formatTimeMs((durationMs - displayedPos).coerceAtLeast(0L))}",
                style = LowKeyTextStyles.TabularTimer,
                color = LowKeyColors.InkTertiary
            )
        }
    }
}

@Composable
fun TrackRowItem(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    downloadProgress: DownloadProgress? = null,
    isDownloaded: Boolean = track.isDownloaded,
    showDeleteWhenDownloaded: Boolean = false,
    onDownloadClick: (() -> Unit)? = null,
    onArtistClick: ((Track) -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null
) {
    val palette = LocalDynamicPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (isCurrent) {
                    Modifier.liquidGlass(
                        shape = RoundedCornerShape(16.dp),
                        tintColor = palette.primaryGlow,
                        tintAlpha = 0.24f,
                        shadowElevation = 0.dp
                    )
                } else Modifier
            )
            .tactileClickable(pressedScale = 0.98f, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(contentAlignment = Alignment.Center) {
            BespokeArtwork(
                artworkUrl = track.artworkUrl,
                contentDescription = track.title,
                cornerRadius = 12.dp,
                modifier = Modifier.size(52.dp)
            )
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.50f)),
                    contentAlignment = Alignment.Center
                ) {
                    PlayingEqualizerBars(
                        isPlaying = isPlaying,
                        color = if (isPlaying) palette.tertiaryAccent else LowKeyColors.InkPrimary,
                        modifier = Modifier.size(width = 18.dp, height = 18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(13.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) palette.tertiaryAccent else LowKeyColors.InkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = buildString {
                        append(track.artist)
                        if (!track.album.isNullOrBlank()) {
                            append(" • ")
                            append(track.album)
                        }
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (onArtistClick != null) LowKeyColors.InkSecondary.copy(alpha = 0.92f) else LowKeyColors.InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .let { mod ->
                            if (onArtistClick != null) {
                                mod.tactileClickable(pressedScale = 0.96f) { onArtistClick(track) }
                            } else mod
                        }
                )
            }
        }

        if (track.durationMs > 0L) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = formatTimeMs(track.durationMs),
                style = LowKeyTextStyles.TabularTimer,
                color = LowKeyColors.InkTertiary
            )
        }

        if (onDownloadClick != null) {
            val isDownloading = downloadProgress?.status == DownloadStatus.DOWNLOADING
            val isDone = isDownloaded || track.isDownloaded || downloadProgress?.status == DownloadStatus.COMPLETED
            if (isDownloading) {
                val pct = ((downloadProgress?.progress ?: 0f) * 100f).toInt().coerceIn(0, 100)
                Row(
                    modifier = Modifier
                        .tactileClickable(onClick = onDownloadClick)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CircularProgressIndicator(
                        progress = { downloadProgress?.progress ?: 0f },
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = LowKeyColors.OpusTeal
                    )
                    Text(
                        text = "$pct%",
                        style = LowKeyTextStyles.TabularBadge,
                        color = LowKeyColors.OpusTeal
                    )
                }
            } else {
                IconButton(
                    onClick = onDownloadClick,
                    modifier = Modifier.size(34.dp)
                ) {
                    when {
                        isDone && showDeleteWhenDownloaded -> {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Delete downloaded song",
                                tint = LowKeyColors.CrimsonGlow,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        isDone -> {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Downloaded",
                                tint = LowKeyColors.OpusTeal,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        downloadProgress?.status == DownloadStatus.FAILED -> {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = "Download failed — tap to retry",
                                tint = LowKeyColors.CrimsonGlow,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        else -> {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = "Download track",
                                tint = LowKeyColors.InkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        } else if (isDownloaded || track.isDownloaded || downloadProgress?.status == DownloadStatus.COMPLETED) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Downloaded",
                tint = LowKeyColors.OpusTeal,
                modifier = Modifier
                    .padding(horizontal = 6.dp)
                    .size(16.dp)
            )
        }

        if (onMoreClick != null) {
            IconButton(
                onClick = onMoreClick,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Track options",
                    tint = LowKeyColors.InkSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun DeleteDownloadDialog(
    title: String,
    message: String,
    confirmLabel: String = "Delete",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = RoundedCornerShape(24.dp),
                    tintColor = LowKeyColors.Obsidian,
                    tintAlpha = 0.92f
                )
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = LowKeyColors.InkPrimary
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = LowKeyColors.InkSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Box(
                    modifier = Modifier
                        .liquidGlassPill()
                        .tactileClickable(onClick = onDismiss)
                        .padding(horizontal = 16.dp, vertical = 9.dp)
                ) {
                    Text("Cancel", style = MaterialTheme.typography.labelLarge, color = LowKeyColors.InkSecondary)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .liquidGlassPill(isSelected = true, accentColor = LowKeyColors.CrimsonGlow)
                        .tactileClickable { onConfirm() }
                        .padding(horizontal = 18.dp, vertical = 9.dp)
                ) {
                    Text(confirmLabel, style = MaterialTheme.typography.labelLarge, color = LowKeyColors.InkPrimary)
                }
            }
        }
    }
}

fun formatTimeMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

/**
 * Apple Music / Spotify-style 3-bar animated playing indicator.
 * Respects reduced-motion setting and settles cleanly when paused.
 */
@Composable
fun PlayingEqualizerBars(
    isPlaying: Boolean,
    color: Color,
    modifier: Modifier = Modifier
) {
    val reducedMotion = LocalReducedMotion.current
    val shouldAnimate = isPlaying && !reducedMotion
    val h1: Float
    val h2: Float
    val h3: Float
    if (shouldAnimate) {
        val transition = rememberInfiniteTransition(label = "eqBars")
        val a by transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(
                animation = tween(420, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "eqBar1"
        )
        val b by transition.animateFloat(
            initialValue = 0.90f,
            targetValue = 0.28f,
            animationSpec = infiniteRepeatable(
                animation = tween(520, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "eqBar2"
        )
        val c by transition.animateFloat(
            initialValue = 0.40f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(380, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "eqBar3"
        )
        h1 = a; h2 = b; h3 = c
    } else {
        h1 = if (isPlaying) 0.55f else 0.28f
        h2 = if (isPlaying) 0.90f else 0.36f
        h3 = if (isPlaying) 0.65f else 0.24f
    }

    Canvas(modifier = modifier) {
        val barWidth = size.width * 0.22f
        val gap = (size.width - barWidth * 3f) / 2f
        val corner = CornerRadius(barWidth / 2f, barWidth / 2f)
        val heights = floatArrayOf(h1, h2, h3)
        for (i in 0..2) {
            val barH = (size.height * heights[i]).coerceAtLeast(barWidth)
            val left = i * (barWidth + gap)
            drawRoundRect(
                color = color,
                topLeft = Offset(left, size.height - barH),
                size = Size(barWidth, barH),
                cornerRadius = corner
            )
        }
    }
}

/**
 * Lightweight GPU-friendly shimmer block for loading skeletons.
 */
@Composable
fun GlassShimmerBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp
) {
    val reducedMotion = LocalReducedMotion.current
    val baseColor = Color.White.copy(alpha = 0.06f)
    val highlightColor = Color.White.copy(alpha = 0.14f)
    val shift = if (!reducedMotion) {
        val transition = rememberInfiniteTransition(label = "shimmer")
        val p by transition.animateFloat(
            initialValue = -0.5f,
            targetValue = 1.5f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_150, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "shimmerShift"
        )
        p
    } else 0.4f

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(
                Brush.linearGradient(
                    colors = listOf(baseColor, highlightColor, baseColor),
                    start = Offset(shift * 420f - 180f, 0f),
                    end = Offset(shift * 420f + 180f, 220f)
                )
            )
    )
}
