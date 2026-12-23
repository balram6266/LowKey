package com.lowkey.music.ui.screens.player

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AllInclusive
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.lowkey.music.domain.model.Track
import com.lowkey.music.ui.components.BespokeArtwork
import com.lowkey.music.ui.components.PlayingEqualizerBars
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.liquidGlass
import com.lowkey.music.ui.theme.tactileClickable

@Composable
fun QueueView(
    queue: List<Track>,
    currentIndex: Int,
    isPlaying: Boolean,
    onJumpToIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (Int) -> Unit,
    infiniteRadioEnabled: Boolean = true,
    isFetchingRadio: Boolean = false,
    modifier: Modifier = Modifier
) {
    val palette = LocalDynamicPalette.current
    var draggingIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Up Next",
                style = MaterialTheme.typography.headlineMedium,
                color = LowKeyColors.InkPrimary
            )
            Text(
                text = "${queue.size} track${if (queue.size == 1) "" else "s"} • Long-press to reorder",
                style = MaterialTheme.typography.bodyMedium,
                color = LowKeyColors.InkSecondary
            )
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(
                items = queue,
                key = { idx, t -> "${idx}_${t.id}" },
                contentType = { _, _ -> "queue_item" }
            ) { index, track ->
                val isCurrent = index == currentIndex
                val isDragging = index == draggingIndex

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDragging) 10f else 0f)
                        .graphicsLayer {
                            if (isDragging) {
                                translationY = dragOffsetY
                                scaleX = 1.02f
                                scaleY = 1.02f
                            }
                        }
                        .liquidGlass(
                            shape = RoundedCornerShape(18.dp),
                            tintColor = if (isCurrent) palette.primaryGlow else LowKeyColors.GlassTintDark,
                            tintAlpha = if (isDragging) 0.80f else if (isCurrent) 0.34f else 0.46f,
                            shadowElevation = if (isDragging) 20.dp else 4.dp
                        )
                        .pointerInput(index, queue.size) {
                            val rowHeightPx = 72.dp.toPx()
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    draggingIndex = index
                                    dragOffsetY = 0f
                                },
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    dragOffsetY += dragAmount.y
                                    if (dragOffsetY > rowHeightPx * 0.7f && draggingIndex < queue.lastIndex) {
                                        val next = draggingIndex + 1
                                        onMoveItem(draggingIndex, next)
                                        draggingIndex = next
                                        dragOffsetY -= rowHeightPx
                                    } else if (dragOffsetY < -rowHeightPx * 0.7f && draggingIndex > 0) {
                                        val prev = draggingIndex - 1
                                        onMoveItem(draggingIndex, prev)
                                        draggingIndex = prev
                                        dragOffsetY += rowHeightPx
                                    }
                                },
                                onDragEnd = {
                                    draggingIndex = -1
                                    dragOffsetY = 0f
                                },
                                onDragCancel = {
                                    draggingIndex = -1
                                    dragOffsetY = 0f
                                }
                            )
                        }
                        .tactileClickable(pressedScale = 0.98f) { onJumpToIndex(index) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DragHandle,
                        contentDescription = "Reorder",
                        tint = LowKeyColors.InkTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    BespokeArtwork(
                        artworkUrl = track.artworkUrl,
                        contentDescription = track.title,
                        cornerRadius = 10.dp,
                        modifier = Modifier.size(46.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (isCurrent) palette.tertiaryAccent else LowKeyColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = track.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = LowKeyColors.InkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isCurrent) {
                        PlayingEqualizerBars(
                            isPlaying = isPlaying,
                            color = if (isPlaying) palette.tertiaryAccent else LowKeyColors.InkSecondary,
                            modifier = Modifier
                                .padding(horizontal = 6.dp)
                                .size(width = 18.dp, height = 16.dp)
                        )
                    } else {
                        IconButton(
                            onClick = { onRemoveItem(index) },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Remove from queue",
                                tint = LowKeyColors.InkTertiary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            if (infiniteRadioEnabled) {
                item(key = "infinite_radio_footer", contentType = "footer") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp, horizontal = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isFetchingRadio) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = LowKeyColors.OpusTeal
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Queueing more taste-matched songs…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.OpusTeal
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.AllInclusive,
                                contentDescription = null,
                                tint = LowKeyColors.OpusTeal,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(7.dp))
                            Text(
                                text = "Infinite Radio on • Auto-plays continuously",
                                style = MaterialTheme.typography.bodyMedium,
                                color = LowKeyColors.InkSecondary
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }
    }
}
