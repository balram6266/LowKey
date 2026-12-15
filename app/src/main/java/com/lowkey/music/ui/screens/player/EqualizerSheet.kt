package com.lowkey.music.ui.screens.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.lowkey.music.domain.model.DolbyAtmosMode
import com.lowkey.music.domain.model.EqState
import com.lowkey.music.domain.model.EqualizerPreset
import com.lowkey.music.player.dsp.SpatializerStatus
import com.lowkey.music.ui.theme.LocalDynamicPalette
import com.lowkey.music.ui.theme.LowKeyColors
import com.lowkey.music.ui.theme.LowKeyTextStyles
import com.lowkey.music.ui.theme.liquidGlass
import com.lowkey.music.ui.theme.liquidGlassPill
import com.lowkey.music.ui.theme.tactileClickable
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * Audiophile 10-Band Equalizer, Bass Boost, & Dolby Atmos Sheet with independent On/Off toggles.
 */
@Composable
fun EqualizerSheet(
    eqState: EqState,
    spatializerStatus: SpatializerStatus = SpatializerStatus(),
    onDismiss: () -> Unit,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectPreset: (EqualizerPreset) -> Unit,
    onUpdateBand: (Int, Float) -> Unit,
    onToggleBassBoost: (Boolean) -> Unit,
    onSetBassBoost: (Float) -> Unit,
    onToggleDolbyAtmos: (Boolean) -> Unit,
    onSelectAtmosMode: (DolbyAtmosMode) -> Unit
) {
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            EqualizerAndEffectsContent(
                eqState = eqState,
                spatializerStatus = spatializerStatus,
                onToggleEqEnabled = onToggleEqEnabled,
                onSelectPreset = onSelectPreset,
                onUpdateBand = onUpdateBand,
                onToggleBassBoost = onToggleBassBoost,
                onSetBassBoost = onSetBassBoost,
                onToggleDolbyAtmos = onToggleDolbyAtmos,
                onSelectAtmosMode = onSelectAtmosMode
            )
        }
    }
}

@Composable
fun EqualizerAndEffectsContent(
    eqState: EqState,
    spatializerStatus: SpatializerStatus = SpatializerStatus(),
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectPreset: (EqualizerPreset) -> Unit,
    onUpdateBand: (Int, Float) -> Unit,
    onToggleBassBoost: (Boolean) -> Unit,
    onSetBassBoost: (Float) -> Unit,
    onToggleDolbyAtmos: (Boolean) -> Unit,
    onSelectAtmosMode: (DolbyAtmosMode) -> Unit
) {
    val palette = LocalDynamicPalette.current

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // 1. 10-Band Equalizer Section with Separate Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "10-Band Equalizer",
                    style = MaterialTheme.typography.headlineMedium,
                    color = LowKeyColors.InkPrimary
                )
                Text(
                    text = "DynamicsProcessing • 31Hz – 16kHz",
                    style = MaterialTheme.typography.bodyMedium,
                    color = LowKeyColors.InkSecondary
                )
            }
            Switch(
                checked = eqState.equalizerEnabled,
                onCheckedChange = onToggleEqEnabled,
                colors = SwitchDefaults.colors(checkedTrackColor = palette.tertiaryAccent)
            )
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 2.dp)
        ) {
            items(EqualizerPreset.entries, key = { it.name }) { preset ->
                val isSelected = eqState.preset == preset && eqState.equalizerEnabled
                Box(
                    modifier = Modifier
                        .liquidGlassPill(isSelected = isSelected, accentColor = palette.tertiaryAccent)
                        .tactileClickable { onSelectPreset(preset) }
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = preset.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary
                    )
                }
            }
        }

        CurvedFrequencyResponseGraph(
            bandsDb = eqState.bandsDb,
            enabled = eqState.equalizerEnabled,
            accentColor = palette.tertiaryAccent,
            secondaryGlow = palette.primaryGlow,
            onBandChanged = onUpdateBand
        )

        // 2. Separate Bass Boost Card with Toggle + Dial
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = RoundedCornerShape(22.dp),
                    tintColor = if (eqState.bassBoostEnabled) palette.primaryGlow else LowKeyColors.GlassTintDark,
                    tintAlpha = if (eqState.bassBoostEnabled) 0.28f else 0.48f
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Bass Boost", style = MaterialTheme.typography.titleLarge, color = LowKeyColors.InkPrimary)
                    Text("Deep sub-harmonic hardware boost", style = MaterialTheme.typography.bodyMedium, color = LowKeyColors.InkSecondary)
                }
                Switch(
                    checked = eqState.bassBoostEnabled,
                    onCheckedChange = onToggleBassBoost,
                    colors = SwitchDefaults.colors(checkedTrackColor = palette.tertiaryAccent)
                )
            }

            BassBoostDialCard(
                strength = eqState.bassBoostStrength,
                enabled = eqState.bassBoostEnabled,
                accentColor = palette.tertiaryAccent,
                onStrengthChanged = onSetBassBoost,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 3. Separate Dolby Atmos Spatial Card with Toggle + Mode Selector
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(
                    shape = RoundedCornerShape(22.dp),
                    tintColor = if (eqState.dolbyAtmosEnabled) LowKeyColors.OpusTeal else LowKeyColors.GlassTintDark,
                    tintAlpha = if (eqState.dolbyAtmosEnabled) 0.24f else 0.48f
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                        imageVector = Icons.Rounded.SurroundSound,
                        contentDescription = null,
                        tint = if (eqState.dolbyAtmosEnabled) LowKeyColors.OpusTeal else LowKeyColors.InkSecondary,
                        modifier = Modifier.size(26.dp)
                    )
                    Column {
                        Text("Dolby Atmos", style = MaterialTheme.typography.titleLarge, color = LowKeyColors.InkPrimary)
                        Text(
                            text = if (eqState.dolbyAtmosEnabled) {
                                spatializerStatus.engineLabel
                            } else {
                                "Binaural 3D Spatial + Multi-Band DSP (Online & Offline)"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = LowKeyColors.InkSecondary
                        )
                    }
                }
                Switch(
                    checked = eqState.dolbyAtmosEnabled,
                    onCheckedChange = onToggleDolbyAtmos,
                    colors = SwitchDefaults.colors(checkedTrackColor = LowKeyColors.OpusTeal)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DolbyAtmosMode.entries.forEach { atmosMode ->
                    val selected = eqState.dolbyAtmosEnabled && eqState.atmosMode == atmosMode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .liquidGlassPill(isSelected = selected, accentColor = LowKeyColors.OpusTeal)
                            .tactileClickable { onSelectAtmosMode(atmosMode) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = atmosMode.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) LowKeyColors.InkPrimary else LowKeyColors.InkSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CurvedFrequencyResponseGraph(
    bandsDb: List<Float>,
    enabled: Boolean,
    accentColor: Color,
    secondaryGlow: Color,
    onBandChanged: (Int, Float) -> Unit
) {
    var activeDragBand by remember { mutableIntStateOf(-1) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlass(shape = RoundedCornerShape(24.dp), tintAlpha = 0.56f)
            .padding(horizontal = 14.dp, vertical = 16.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(bandsDb) {
                        fun mapPointerToBandAndDb(pos: Offset): Pair<Int, Float> {
                            val padX = 18.dp.toPx()
                            val padY = 14.dp.toPx()
                            val usableW = (size.width - padX * 2f).coerceAtLeast(1f)
                            val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                            val bandFloat = ((pos.x - padX) / usableW) * 9f
                            val idx = bandFloat.roundToInt().coerceIn(0, 9)
                            val normY = ((pos.y - padY) / usableH).coerceIn(0f, 1f)
                            val db = 12f - normY * 24f
                            return idx to db
                        }

                        detectTapGestures { offset ->
                            val (idx, db) = mapPointerToBandAndDb(offset)
                            onBandChanged(idx, db)
                        }
                    }
                    .pointerInput(bandsDb) {
                        fun mapYToDb(y: Float): Float {
                            val padY = 14.dp.toPx()
                            val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                            val normY = ((y - padY) / usableH).coerceIn(0f, 1f)
                            return 12f - normY * 24f
                        }

                        detectDragGestures(
                            onDragStart = { offset ->
                                val padX = 18.dp.toPx()
                                val usableW = (size.width - padX * 2f).coerceAtLeast(1f)
                                activeDragBand = (((offset.x - padX) / usableW) * 9f).roundToInt().coerceIn(0, 9)
                                onBandChanged(activeDragBand, mapYToDb(offset.y))
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                if (activeDragBand in 0..9) {
                                    onBandChanged(activeDragBand, mapYToDb(change.position.y))
                                }
                            },
                            onDragEnd = { activeDragBand = -1 },
                            onDragCancel = { activeDragBand = -1 }
                        )
                    }
            ) {
                val padX = 18.dp.toPx()
                val padY = 14.dp.toPx()
                val usableW = (size.width - padX * 2f).coerceAtLeast(1f)
                val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                val zeroY = padY + usableH * 0.5f

                if (bandsDb.isEmpty()) return@Canvas

                listOf(0f, 0.25f, 0.5f, 0.75f, 1f).forEach { frac ->
                    val y = padY + usableH * frac
                    drawLine(
                        color = if (frac == 0.5f) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.07f),
                        start = Offset(padX, y),
                        end = Offset(size.width - padX, y),
                        strokeWidth = if (frac == 0.5f) 1.5f else 1f
                    )
                }

                val points = bandsDb.mapIndexed { idx, db ->
                    val x = padX + (idx / 9f) * usableW
                    val norm = ((12f - db.coerceIn(-12f, 12f)) / 24f)
                    val y = padY + norm * usableH
                    Offset(x, y)
                }

                points.forEach { pt ->
                    drawLine(
                        color = Color.White.copy(alpha = 0.06f),
                        start = Offset(pt.x, padY),
                        end = Offset(pt.x, size.height - padY),
                        strokeWidth = 1f
                    )
                }

                val curvePath = Path().apply {
                    moveTo(points.first().x, points.first().y)
                    for (i in 0 until points.lastIndex) {
                        val p0 = points[i]
                        val p1 = points[i + 1]
                        val midX = (p0.x + p1.x) * 0.5f
                        cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                    }
                }

                val fillPath = Path().apply {
                    addPath(curvePath)
                    lineTo(points.last().x, zeroY)
                    lineTo(points.first().x, zeroY)
                    close()
                }

                val curveColor = if (enabled) accentColor else LowKeyColors.InkMuted
                val glowColor = if (enabled) secondaryGlow else LowKeyColors.InkMuted

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            curveColor.copy(alpha = 0.36f),
                            glowColor.copy(alpha = 0.14f),
                            Color.Transparent
                        )
                    )
                )

                drawPath(
                    path = curvePath,
                    color = curveColor.copy(alpha = 0.32f),
                    style = Stroke(width = 9.dp.toPx(), cap = StrokeCap.Round)
                )

                drawPath(
                    path = curvePath,
                    brush = Brush.horizontalGradient(listOf(curveColor, Color.White.copy(alpha = 0.92f), curveColor)),
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                )

                points.forEachIndexed { idx, pt ->
                    val isDraggingThis = idx == activeDragBand
                    drawCircle(
                        color = curveColor.copy(alpha = if (isDraggingThis) 0.45f else 0.25f),
                        radius = if (isDraggingThis) 13.dp.toPx() else 8.dp.toPx(),
                        center = pt
                    )
                    drawCircle(
                        color = Color.White,
                        radius = if (isDraggingThis) 6.dp.toPx() else 4.2.dp.toPx(),
                        center = pt
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            EqualizerPreset.BAND_LABELS.forEachIndexed { idx, label ->
                val db = bandsDb.getOrElse(idx) { 0f }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (db >= 0f) "+${db.roundToInt()}" else "${db.roundToInt()}",
                        style = LowKeyTextStyles.TabularBadge,
                        color = if (idx == activeDragBand) accentColor else LowKeyColors.InkSecondary
                    )
                    Text(
                        text = label,
                        style = LowKeyTextStyles.TabularBadge,
                        color = LowKeyColors.InkTertiary
                    )
                }
            }
        }
    }
}

@Composable
private fun BassBoostDialCard(
    strength: Float,
    enabled: Boolean,
    accentColor: Color,
    onStrengthChanged: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .height(92.dp)
            .liquidGlass(shape = RoundedCornerShape(18.dp), tintAlpha = 0.36f, shadowElevation = 0.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Boost Intensity",
                style = MaterialTheme.typography.titleSmall,
                color = LowKeyColors.InkSecondary
            )
            Text(
                text = "${(strength * 100f).roundToInt()}%",
                style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                color = if (enabled) accentColor else LowKeyColors.InkTertiary
            )
        }

        Canvas(
            modifier = Modifier
                .size(68.dp)
                .pointerInput(Unit) {
                    fun angleFromOffset(offset: Offset): Float {
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val deg = Math.toDegrees(atan2((offset.y - cy).toDouble(), (offset.x - cx).toDouble())).toFloat()
                        val normalized = ((deg - 135f + 360f) % 360f)
                        return (normalized / 270f).coerceIn(0f, 1f)
                    }
                    detectDragGestures { change, _ ->
                        change.consume()
                        onStrengthChanged(angleFromOffset(change.position))
                    }
                }
        ) {
            val stroke = 7.dp.toPx()
            val arcSize = Size(size.width - stroke, size.height - stroke)
            val topLeft = Offset(stroke / 2f, stroke / 2f)

            drawArc(
                color = Color.White.copy(alpha = 0.14f),
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
            drawArc(
                color = if (enabled) accentColor else LowKeyColors.InkMuted,
                startAngle = 135f,
                sweepAngle = 270f * strength.coerceIn(0f, 1f),
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = stroke, cap = StrokeCap.Round)
            )
        }
    }
}
