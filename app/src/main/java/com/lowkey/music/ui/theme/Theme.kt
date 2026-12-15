package com.lowkey.music.ui.theme

import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.lowkey.music.domain.model.AppTheme

val LocalDynamicPalette = staticCompositionLocalOf { DynamicTrackPalette.Default }
val LocalGlassBlurIntensity = staticCompositionLocalOf { 1.0f }
val LocalBackdropBlurState = staticCompositionLocalOf<LiquidGlassBackdropState?> { null }
val LocalPureAmoledMode = staticCompositionLocalOf { false }
val LocalIsDarkModeEnabled = staticCompositionLocalOf { false }
val LocalIsLiquidGlassEnabled = staticCompositionLocalOf { true }
val LocalActiveTheme = staticCompositionLocalOf { AppTheme.LIQUID_GLASS }
val LocalReducedMotion = staticCompositionLocalOf { false }

private val LowKeyAppleLiquidGlassColorScheme = darkColorScheme(
    primary = LowKeyColors.CrimsonGlow,
    onPrimary = LowKeyColors.InkPrimary,
    secondary = LowKeyColors.OpusTeal,
    onSecondary = LowKeyColors.VoidBlack,
    tertiary = LowKeyColors.HiResGold,
    background = LowKeyColors.VoidBlack,
    onBackground = LowKeyColors.InkPrimary,
    surface = LowKeyColors.Obsidian,
    onSurface = LowKeyColors.InkPrimary,
    surfaceVariant = LowKeyColors.ElevatedSlate,
    onSurfaceVariant = LowKeyColors.InkSecondary,
    outline = LowKeyColors.DividerHairline,
    outlineVariant = LowKeyColors.SpecularSoft
)

private val LowKeyOpaqueDarkColorScheme = darkColorScheme(
    primary = LowKeyColors.CrimsonGlow,
    onPrimary = LowKeyColors.InkPrimary,
    secondary = LowKeyColors.OpusTeal,
    onSecondary = LowKeyColors.PureAmoledBlack,
    tertiary = LowKeyColors.HiResGold,
    background = LowKeyColors.PureAmoledBlack,
    onBackground = LowKeyColors.InkPrimary,
    surface = LowKeyColors.OpaqueDarkSurface,
    onSurface = LowKeyColors.InkPrimary,
    surfaceVariant = LowKeyColors.OpaqueDarkElevated,
    onSurfaceVariant = LowKeyColors.InkSecondary,
    outline = LowKeyColors.OpaqueDarkBorder,
    outlineVariant = LowKeyColors.OpaqueDarkBorder
)

val LowKeyGtaViColorScheme = darkColorScheme(
    primary = ViceNeonColors.SunsetMagenta,
    onPrimary = Color.White,
    secondary = ViceNeonColors.MiamiCoral,
    onSecondary = ViceNeonColors.TwilightBase,
    tertiary = ViceNeonColors.PalmCyan,
    onTertiary = ViceNeonColors.TwilightBase,
    background = ViceNeonColors.TwilightBase,
    onBackground = LowKeyColors.InkPrimary,
    surface = ViceNeonColors.DuskSurface,
    onSurface = LowKeyColors.InkPrimary,
    surfaceVariant = ViceNeonColors.DuskElevated,
    onSurfaceVariant = LowKeyColors.InkSecondary,
    outline = ViceNeonColors.RimMagenta,
    outlineVariant = ViceNeonColors.RimCyan
)

private val GtaViTypography: Typography = LowKeyTypography.copy(
    displayLarge = LowKeyTypography.displayLarge.copy(
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.8).sp
    ),
    displayMedium = LowKeyTypography.displayMedium.copy(
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.5).sp
    ),
    labelSmall = LowKeyTypography.labelSmall.copy(
        letterSpacing = 1.6.sp
    )
)

object ViceGradientTokens {
    val SunsetHorizon = Brush.linearGradient(
        colors = listOf(
            ViceNeonColors.SunsetMagenta,
            ViceNeonColors.MiamiCoral,
            ViceNeonColors.PalmCyan
        )
    )
    val DuskCardRim = Brush.linearGradient(
        colors = listOf(
            ViceNeonColors.SunsetMagenta.copy(alpha = 0.55f),
            ViceNeonColors.MiamiCoral.copy(alpha = 0.28f),
            ViceNeonColors.PalmCyan.copy(alpha = 0.55f)
        )
    )
}

@Composable
fun LowKeyTheme(
    dynamicPalette: DynamicTrackPalette = DynamicTrackPalette.Default,
    glassBlurIntensity: Float = 1.0f,
    pureAmoledMode: Boolean = false,
    isDarkModeEnabled: Boolean = pureAmoledMode,
    isLiquidGlassEnabled: Boolean = !isDarkModeEnabled,
    activeTheme: AppTheme = AppTheme.LIQUID_GLASS,
    backdropBlurState: LiquidGlassBackdropState? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val isReducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        }.getOrDefault(false)
    }

    val effectiveDarkMode = isDarkModeEnabled
    val effectiveLiquidGlass = !isDarkModeEnabled && isLiquidGlassEnabled
    val effectivePalette = if (activeTheme == AppTheme.GTA_VI) {
        DynamicTrackPalette.ViceNeon
    } else {
        dynamicPalette
    }
    val colorScheme = when {
        activeTheme == AppTheme.GTA_VI -> LowKeyGtaViColorScheme
        effectiveDarkMode -> LowKeyOpaqueDarkColorScheme
        else -> LowKeyAppleLiquidGlassColorScheme
    }
    val typography = if (activeTheme == AppTheme.GTA_VI) GtaViTypography else LowKeyTypography

    CompositionLocalProvider(
        LocalDynamicPalette provides effectivePalette,
        LocalGlassBlurIntensity provides glassBlurIntensity.coerceIn(0.25f, 1.5f),
        LocalPureAmoledMode provides effectiveDarkMode,
        LocalIsDarkModeEnabled provides effectiveDarkMode,
        LocalIsLiquidGlassEnabled provides effectiveLiquidGlass,
        LocalActiveTheme provides activeTheme,
        LocalReducedMotion provides isReducedMotion,
        LocalBackdropBlurState provides if (effectiveLiquidGlass) backdropBlurState else null
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content
        )
    }
}
