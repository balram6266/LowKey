package com.lowkey.music.ui.theme

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lowkey.music.domain.model.AppTheme

/**
 * Shared real-time backdrop layer captured from the underlying scrollable UI so floating
 * Liquid Glass capsules (Bottom Navigation Bar & Mini-Player) blur live content behind them.
 */
@Stable
class LiquidGlassBackdropState(
    val graphicsLayer: GraphicsLayer
) {
    var sourceOriginInRoot by mutableStateOf(Offset.Zero)
}

@Composable
fun rememberLiquidGlassBackdropState(): LiquidGlassBackdropState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { LiquidGlassBackdropState(layer) }
}

/**
 * Marks the background subtree whose rendered pixels are sampled in real time by floating glass pills.
 */
fun Modifier.liquidGlassBackdropSource(
    state: LiquidGlassBackdropState,
    enabled: Boolean = true
): Modifier =
    if (!enabled) this
    else this
        .onGloballyPositioned { coords ->
            val pos = coords.positionInRoot()
            if (state.sourceOriginInRoot != pos) {
                state.sourceOriginInRoot = pos
            }
        }
        .drawWithContent {
            state.graphicsLayer.record {
                this@drawWithContent.drawContent()
            }
            drawLayer(state.graphicsLayer)
        }

/**
 * iOS 26 Apple Music Liquid Glass floating container with true real-time backdrop blur (RenderEffect),
 * translucent tinted glass surface, luminous diagonal sheen, and specular white bevel borders.
 */
@Composable
fun RealTimeLiquidGlassBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(32.dp),
    tintColor: Color = LowKeyColors.GlassTintDark,
    tintAlpha: Float = 0.44f,
    blurRadiusDp: Dp = 26.dp,
    specularTopAlpha: Float = 0.68f,
    shadowElevation: Dp = 22.dp,
    ambientGlowColor: Color = Color.Black,
    content: @Composable BoxScope.() -> Unit
) {
    val backdropState = LocalBackdropBlurState.current
    val isLiquidGlass = LocalIsLiquidGlassEnabled.current
    val activeTheme = LocalActiveTheme.current
    val blurMultiplier = LocalGlassBlurIntensity.current
    val density = LocalDensity.current.density
    var containerOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    if (!isLiquidGlass) {
        val opaqueFill = if (activeTheme == AppTheme.GTA_VI) {
            ViceNeonColors.DuskSurface
        } else {
            LowKeyColors.OpaqueDarkSurface
        }
        val opaqueBorder = if (activeTheme == AppTheme.GTA_VI) {
            ViceNeonColors.RimMagenta
        } else {
            LowKeyColors.OpaqueDarkBorder
        }
        Box(
            modifier = modifier
                .clip(shape)
                .background(opaqueFill, shape)
                .drawWithCache {
                    val strokePx = 1.dp.toPx()
                    val outline = shape.createOutline(size, layoutDirection, this)
                    onDrawBehind {
                        drawOutline(
                            outline = outline,
                            color = opaqueBorder,
                            style = Stroke(width = strokePx)
                        )
                    }
                }
        ) {
            content()
        }
        return
    }

    val blurEffect = remember(blurRadiusDp, blurMultiplier, density) {
        val radiusPx = (blurRadiusDp.value * density * blurMultiplier.coerceIn(0.35f, 1.5f)).coerceAtLeast(1f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            RenderEffect
                .createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                .asComposeRenderEffect()
        } else null
    }

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                val pos = coords.positionInRoot()
                if (containerOriginInRoot != pos) {
                    containerOriginInRoot = pos
                }
            }
            .shadow(
                elevation = shadowElevation,
                shape = shape,
                ambientColor = ambientGlowColor.copy(alpha = 0.34f),
                spotColor = Color.Black.copy(alpha = 0.65f),
                clip = false
            )
            .clip(shape)
    ) {
        // Real-time GPU backdrop blur of content scrolling behind this floating pill
        if (backdropState != null && blurEffect != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        renderEffect = blurEffect
                    }
                    .drawBehind {
                        val relX = containerOriginInRoot.x - backdropState.sourceOriginInRoot.x
                        val relY = containerOriginInRoot.y - backdropState.sourceOriginInRoot.y
                        translate(left = -relX, top = -relY) {
                            drawLayer(backdropState.graphicsLayer)
                        }
                    }
            )
        }

        // Translucent tinted glass overlay + specular light border
        val effectiveTint = if (activeTheme == AppTheme.GTA_VI) ViceNeonColors.DuskSurface else tintColor
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(effectiveTint.copy(alpha = tintAlpha.coerceIn(0.22f, 0.78f)))
                .drawWithCache {
                    val strokePx = 0.9.dp.toPx().coerceAtLeast(1.2f)
                    val sheenBrush = Brush.linearGradient(
                        colors = if (activeTheme == AppTheme.GTA_VI) {
                            listOf(
                                ViceNeonColors.SunsetMagenta.copy(alpha = 0.22f),
                                ViceNeonColors.MiamiCoral.copy(alpha = 0.08f),
                                Color.Transparent,
                                ViceNeonColors.PalmCyan.copy(alpha = 0.16f)
                            )
                        } else {
                            listOf(
                                Color.White.copy(alpha = 0.22f),
                                Color.White.copy(alpha = 0.06f),
                                Color.White.copy(alpha = 0.02f),
                                Color.White.copy(alpha = 0.14f)
                            )
                        },
                        start = Offset.Zero,
                        end = Offset(size.width, size.height)
                    )
                    val rimBrush = Brush.linearGradient(
                        colors = if (activeTheme == AppTheme.GTA_VI) {
                            listOf(
                                ViceNeonColors.SunsetMagenta.copy(alpha = specularTopAlpha),
                                ViceNeonColors.MiamiCoral.copy(alpha = 0.28f),
                                ViceNeonColors.PalmCyan.copy(alpha = 0.24f),
                                ViceNeonColors.PalmCyan.copy(alpha = specularTopAlpha * 0.72f)
                            )
                        } else {
                            listOf(
                                Color.White.copy(alpha = specularTopAlpha),
                                Color.White.copy(alpha = 0.18f),
                                Color.White.copy(alpha = 0.09f),
                                Color.White.copy(alpha = specularTopAlpha * 0.56f)
                            )
                        },
                        start = Offset.Zero,
                        end = Offset(size.width, size.height)
                    )
                    val outline = shape.createOutline(size, layoutDirection, this)
                    onDrawBehind {
                        drawOutline(outline = outline, brush = sheenBrush)
                        drawOutline(
                            outline = outline,
                            brush = rimBrush,
                            style = Stroke(width = strokePx)
                        )
                    }
                }
        )

        content()
    }
}

/**
 * Unified iOS 26 Apple Music Liquid Glass surface modifier for cards, rows, and sheets:
 * - Translucent tinted glass body over the dynamic ambient mesh
 * - Luminous diagonal glass refraction sheen
 * - Crisp specular white/light bevel rim
 */
fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(26.dp),
    tintColor: Color = LowKeyColors.GlassTintDark,
    tintAlpha: Float = 0.34f,
    sheenAlpha: Float = 0.22f,
    specularTopAlpha: Float = 0.66f,
    borderWidth: Dp = 0.85.dp,
    shadowElevation: Dp = 14.dp,
    ambientGlowColor: Color = Color.White
): Modifier = composed {
    val isLiquidGlass = LocalIsLiquidGlassEnabled.current
    val activeTheme = LocalActiveTheme.current
    val blurMultiplier = LocalGlassBlurIntensity.current

    if (!isLiquidGlass) {
        val opaqueBg = when {
            activeTheme == AppTheme.GTA_VI && tintColor != LowKeyColors.GlassTintDark && tintColor != Color.White ->
                tintColor.copy(alpha = 0.26f)
            activeTheme == AppTheme.GTA_VI -> ViceNeonColors.DuskSurface
            tintColor != LowKeyColors.GlassTintDark && tintColor != Color.White && tintColor != LowKeyColors.Obsidian ->
                tintColor.copy(alpha = 0.24f)
            else -> LowKeyColors.OpaqueDarkSurface
        }
        val baseOpaqueSurface = if (activeTheme == AppTheme.GTA_VI) {
            ViceNeonColors.DuskSurface
        } else {
            LowKeyColors.OpaqueDarkSurface
        }
        val borderColor = if (activeTheme == AppTheme.GTA_VI) {
            ViceNeonColors.RimMagenta
        } else {
            LowKeyColors.OpaqueDarkBorder
        }
        return@composed this
            .clip(shape)
            .background(baseOpaqueSurface, shape)
            .background(opaqueBg, shape)
            .drawWithCache {
                val strokePx = borderWidth.toPx().coerceAtLeast(1.0f)
                val outline = shape.createOutline(size, layoutDirection, this)
                onDrawWithContent {
                    drawContent()
                    drawOutline(
                        outline = outline,
                        color = borderColor,
                        style = Stroke(width = strokePx)
                    )
                }
            }
    }

    val resolvedTintColor = if (activeTheme == AppTheme.GTA_VI && tintColor == LowKeyColors.GlassTintDark) {
        ViceNeonColors.DuskSurface
    } else tintColor
    val resolvedTintAlpha = tintAlpha.coerceIn(0.16f, 0.78f)
    val mistAlpha = 0.10f * blurMultiplier.coerceIn(0.45f, 1.35f)
    val resolvedSheen = sheenAlpha * (0.82f + 0.18f * blurMultiplier)

    this
        .let { mod ->
            if (shadowElevation > 0.dp) {
                mod.shadow(
                    elevation = shadowElevation,
                    shape = shape,
                    ambientColor = ambientGlowColor.copy(alpha = 0.24f),
                    spotColor = Color.Black.copy(alpha = 0.55f),
                    clip = false
                )
            } else mod
        }
        .clip(shape)
        .background(resolvedTintColor.copy(alpha = resolvedTintAlpha), shape)
        .drawWithCache {
            val strokePx = borderWidth.toPx().coerceAtLeast(1.1f)
            val glowStrokePx = strokePx * 2.4f

            val luminousMist = Brush.linearGradient(
                colors = if (activeTheme == AppTheme.GTA_VI) {
                    listOf(
                        ViceNeonColors.SunsetMagenta.copy(alpha = mistAlpha + resolvedSheen * 0.55f),
                        ViceNeonColors.MiamiCoral.copy(alpha = mistAlpha * 0.55f),
                        Color.Transparent,
                        ViceNeonColors.PalmCyan.copy(alpha = mistAlpha + resolvedSheen * 0.40f)
                    )
                } else {
                    listOf(
                        Color.White.copy(alpha = mistAlpha + resolvedSheen * 0.62f),
                        Color.White.copy(alpha = mistAlpha * 0.60f),
                        Color.White.copy(alpha = mistAlpha * 0.30f),
                        Color.White.copy(alpha = mistAlpha + resolvedSheen * 0.34f)
                    )
                },
                start = Offset.Zero,
                end = Offset(size.width, size.height)
            )

            val specularRim = Brush.linearGradient(
                colors = if (activeTheme == AppTheme.GTA_VI) {
                    listOf(
                        ViceNeonColors.SunsetMagenta.copy(alpha = specularTopAlpha * 0.78f),
                        ViceNeonColors.MiamiCoral.copy(alpha = specularTopAlpha * 0.32f),
                        ViceNeonColors.PalmCyan.copy(alpha = 0.18f),
                        ViceNeonColors.PalmCyan.copy(alpha = specularTopAlpha * 0.72f)
                    )
                } else {
                    listOf(
                        Color.White.copy(alpha = specularTopAlpha),
                        Color.White.copy(alpha = specularTopAlpha * 0.24f),
                        Color.White.copy(alpha = 0.10f),
                        Color.White.copy(alpha = specularTopAlpha * 0.62f)
                    )
                },
                start = Offset.Zero,
                end = Offset(size.width, size.height)
            )

            val softRimHalo = Brush.linearGradient(
                colors = if (activeTheme == AppTheme.GTA_VI) {
                    listOf(
                        ViceNeonColors.SunsetMagenta.copy(alpha = specularTopAlpha * 0.22f),
                        Color.Transparent,
                        ViceNeonColors.PalmCyan.copy(alpha = specularTopAlpha * 0.18f)
                    )
                } else {
                    listOf(
                        Color.White.copy(alpha = specularTopAlpha * 0.22f),
                        Color.Transparent,
                        Color.White.copy(alpha = specularTopAlpha * 0.16f)
                    )
                },
                start = Offset.Zero,
                end = Offset(size.width, size.height)
            )

            val outline = shape.createOutline(size, layoutDirection, this)

            onDrawWithContent {
                drawOutline(outline = outline, brush = luminousMist)
                drawContent()
                drawOutline(
                    outline = outline,
                    brush = softRimHalo,
                    style = Stroke(width = glowStrokePx)
                )
                drawOutline(
                    outline = outline,
                    brush = specularRim,
                    style = Stroke(width = strokePx)
                )
            }
        }
}

/**
 * Floating translucent Liquid Glass pill for Play buttons, mood tags, filter chips, and active capsules.
 */
fun Modifier.liquidGlassPill(
    isSelected: Boolean = false,
    accentColor: Color = LowKeyColors.CrimsonGlow,
    shape: Shape = RoundedCornerShape(50)
): Modifier = liquidGlass(
    shape = shape,
    tintColor = if (isSelected) accentColor else Color.White,
    tintAlpha = if (isSelected) 0.32f else 0.16f,
    sheenAlpha = if (isSelected) 0.26f else 0.20f,
    specularTopAlpha = if (isSelected) 0.78f else 0.60f,
    borderWidth = 0.85.dp,
    shadowElevation = if (isSelected) 10.dp else 3.dp,
    ambientGlowColor = if (isSelected) accentColor else Color.White
)

/**
 * Frosted circular glass action button used in the Now Playing player and top bars.
 */
fun Modifier.frostedCircularButton(
    isActive: Boolean = false,
    accentColor: Color = Color.White
): Modifier = liquidGlass(
    shape = CircleShape,
    tintColor = if (isActive) accentColor else Color.White,
    tintAlpha = if (isActive) 0.30f else 0.15f,
    sheenAlpha = 0.24f,
    specularTopAlpha = 0.68f,
    borderWidth = 0.85.dp,
    shadowElevation = if (isActive) 10.dp else 4.dp,
    ambientGlowColor = if (isActive) accentColor else Color.White
)

/**
 * Liquid Glass panel with cached Android 12+ RenderEffect internal optical diffusion.
 */
@Composable
fun LiquidGlassPanel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    tintColor: Color = LowKeyColors.GlassTintDark,
    tintAlpha: Float = 0.34f,
    blurRadiusDp: Dp = 20.dp,
    ambientGlowColor: Color = Color.White,
    content: @Composable BoxScope.() -> Unit
) {
    val isLiquidGlass = LocalIsLiquidGlassEnabled.current
    val blurMultiplier = LocalGlassBlurIntensity.current
    val density = LocalDensity.current.density
    val cachedBlur = remember(blurRadiusDp, blurMultiplier, density, isLiquidGlass) {
        if (!isLiquidGlass) return@remember null
        val radiusPx = blurRadiusDp.value * density * blurMultiplier
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && radiusPx > 1f) {
            RenderEffect
                .createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                .asComposeRenderEffect()
        } else null
    }

    Box(
        modifier = modifier.liquidGlass(
            shape = shape,
            tintColor = tintColor,
            tintAlpha = tintAlpha,
            ambientGlowColor = ambientGlowColor
        )
    ) {
        if (cachedBlur != null) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { renderEffect = cachedBlur }
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.14f),
                                Color.White.copy(alpha = 0.04f),
                                Color.Transparent
                            )
                        )
                    )
            )
        }
        content()
    }
}

/**
 * Diffused ambient glow halo rendered directly behind album artwork matching its dominant hue.
 */
fun Modifier.artworkGlow(
    glowColor: Color,
    cornerRadius: Dp = 24.dp,
    alpha: Float = 0.55f,
    spreadFactor: Float = 1.24f
): Modifier = this.drawWithCache {
    val radiusPx = cornerRadius.toPx()
    val glowBrush = Brush.radialGradient(
        colors = listOf(
            glowColor.copy(alpha = alpha),
            glowColor.copy(alpha = alpha * 0.35f),
            Color.Transparent
        ),
        center = Offset(size.width / 2f, size.height * 0.55f),
        radius = (maxOf(size.width, size.height) * spreadFactor) / 1.4f
    )
    onDrawBehind {
        val padX = size.width * (spreadFactor - 1f) * 0.5f
        val padY = size.height * (spreadFactor - 1f) * 0.5f
        drawRoundRect(
            brush = glowBrush,
            topLeft = Offset(-padX, -padY * 0.5f),
            size = Size(size.width + padX * 2f, size.height + padY * 2f),
            cornerRadius = CornerRadius(radiusPx * 1.6f, radiusPx * 1.6f)
        )
    }
}

/**
 * Spring-physics tactile scale-down feedback without generic Material gray ripples.
 */
fun Modifier.tactileClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.95f,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = 0.62f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "tactileScale"
    )
    val pressAlpha by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.86f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "tactileAlpha"
    )

    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            alpha = pressAlpha
        }
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick
        )
}
