package com.worx.ui.theme

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild

/**
 * Thermal headroom ceiling above which live backdrop blur degrades to [WorxTokens.surfaceGlassFallback].
 */
const val THERMAL_BLUR_MAX_HEADROOM: Float = 0.85f

/**
 * Minimum Android SDK level required for RenderEffect-backed intra-window blur.
 */
const val MIN_BLUR_SDK_INT: Int = 31

/**
 * Pure JVM helper computing concentric inner corner radius: `max(minRadius, outer - padding)`.
 */
fun concentricInnerRadiusDp(
    outerDp: Float,
    paddingDp: Float,
    minRadiusDp: Float = 0f,
): Float {
    val safeOuter = if (outerDp.isFinite()) outerDp else 0f
    val safePadding = if (paddingDp.isFinite()) paddingDp else 0f
    val safeMin = if (minRadiusDp.isFinite() && minRadiusDp >= 0f) minRadiusDp else 0f
    return (safeOuter - safePadding).coerceAtLeast(safeMin)
}

/**
 * Concentric corner radius helper for Compose [Dp] tokens (`outer - padding`, clamped to `minRadius`).
 */
fun concentricInnerRadius(
    outer: Dp,
    padding: Dp,
    minRadius: Dp = 0.dp,
): Dp = concentricInnerRadiusDp(outer.value, padding.value, minRadius.value).dp

/**
 * Determines whether a [WorxGlassSurface] should activate live Haze backdrop blur
 * or degrade cleanly to an opaque translucent scrim + specular hairline rim.
 */
fun shouldUseBackdropBlur(
    sdkInt: Int,
    thermalHeadroom: Float,
    hasHazeState: Boolean,
): Boolean {
    if (!hasHazeState) return false
    if (sdkInt < MIN_BLUR_SDK_INT) return false
    if (!thermalHeadroom.isFinite()) return false
    return thermalHeadroom <= THERMAL_BLUR_MAX_HEADROOM
}

/**
 * Worx Suite glassmorphic design tokens mirroring the self-hosted `:root` CSS palette.
 */
@Immutable
data class WorxTokens(
    val isDark: Boolean,
    val surfaceCanvas: Color,
    val surfaceGlass: Color,
    val surfaceGlassFallback: Color,
    val surfaceElevated: Color,
    val rimSpecular: Color,
    val rimSpecularBottom: Color,
    val hairlineDivider: Color,
    val accentPrimary: Color,
    val contentPrimary: Color,
    val contentSecondary: Color,
    val contentMuted: Color,
    val statusSuccess: Color,
    val statusWarning: Color,
    val statusError: Color,
    val radiusShell: Dp = RADIUS_SHELL,
    val radiusInner: Dp = RADIUS_INNER,
    val minTapTarget: Dp = MIN_TAP_TARGET,
) {
    companion object {
        val RADIUS_SHELL: Dp = 22.dp
        val RADIUS_INNER: Dp = 14.dp
        val MIN_TAP_TARGET: Dp = 44.dp
    }
}

val LightGlassTokens = WorxTokens(
    isDark = false,
    surfaceCanvas = Color(0xFFF4F5F7),
    surfaceGlass = Color(0xB8FFFFFF),
    surfaceGlassFallback = Color(0xF0FAFBFC),
    surfaceElevated = Color(0xE8FFFFFF),
    rimSpecular = Color(0xD9FFFFFF),
    rimSpecularBottom = Color(0x1F0F172A),
    hairlineDivider = Color(0x140F172A),
    accentPrimary = Color(0xFF0A84FF),
    contentPrimary = Color(0xFF0F172A),
    contentSecondary = Color(0xFF475569),
    contentMuted = Color(0xFF64748B),
    statusSuccess = Color(0xFF16A34A),
    statusWarning = Color(0xFFD97706),
    statusError = Color(0xFFDC2626),
)

val DarkGlassTokens = WorxTokens(
    isDark = true,
    surfaceCanvas = Color(0xFF121417),
    surfaceGlass = Color(0xBD1A1D22),
    surfaceGlassFallback = Color(0xF0181B20),
    surfaceElevated = Color(0xEB22262D),
    rimSpecular = Color(0x24FFFFFF),
    rimSpecularBottom = Color(0x0DFFFFFF),
    hairlineDivider = Color(0x14FFFFFF),
    accentPrimary = Color(0xFF3898FF),
    contentPrimary = Color(0xFFF1F5F9),
    contentSecondary = Color(0xFFAAB4C3),
    contentMuted = Color(0xFF7B8798),
    statusSuccess = Color(0xFF22C55E),
    statusWarning = Color(0xFFF59E0B),
    statusError = Color(0xFFEF4444),
)

val LocalWorxTokens = staticCompositionLocalOf<WorxTokens> { DarkGlassTokens }

@Composable
fun WorxTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val tokens = if (darkTheme) DarkGlassTokens else LightGlassTokens
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = tokens.accentPrimary,
            background = tokens.surfaceCanvas,
            surface = tokens.surfaceGlassFallback,
            surfaceVariant = tokens.surfaceElevated,
            onBackground = tokens.contentPrimary,
            onSurface = tokens.contentPrimary,
            onSurfaceVariant = tokens.contentSecondary,
            outline = tokens.hairlineDivider,
            error = tokens.statusError,
        )
    } else {
        lightColorScheme(
            primary = tokens.accentPrimary,
            background = tokens.surfaceCanvas,
            surface = tokens.surfaceGlassFallback,
            surfaceVariant = tokens.surfaceElevated,
            onBackground = tokens.contentPrimary,
            onSurface = tokens.contentPrimary,
            onSurfaceVariant = tokens.contentSecondary,
            outline = tokens.hairlineDivider,
            error = tokens.statusError,
        )
    }

    CompositionLocalProvider(LocalWorxTokens provides tokens) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}

/**
 * Single-layer translucent glass container framed by a `1.dp` overhead-lit specular hairline rim.
 * Uses Haze 1.1.1 backdrop blur when API >= 31, thermal headroom <= 0.85f, and [hazeState] is provided;
 * otherwise falls back cleanly to [WorxTokens.surfaceGlassFallback].
 */
@Composable
fun WorxGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
    hazeState: HazeState? = null,
    thermalHeadroom: Float = 0f,
    sdkInt: Int = Build.VERSION.SDK_INT,
    blurRadius: Dp = 18.dp,
    borderWidth: Dp = 1.dp,
    tintColor: Color? = null,
    fallbackColor: Color? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = LocalWorxTokens.current
    val resolvedTint = tintColor ?: tokens.surfaceGlass
    val resolvedFallback = fallbackColor ?: tokens.surfaceGlassFallback
    val useBlur = shouldUseBackdropBlur(
        sdkInt = sdkInt,
        thermalHeadroom = thermalHeadroom,
        hasHazeState = hazeState != null,
    )

    val rimBrush = Brush.verticalGradient(
        colors = listOf(tokens.rimSpecular, tokens.rimSpecularBottom),
    )

    val surfaceModifier = if (useBlur && hazeState != null) {
        val style = HazeStyle(
            backgroundColor = tokens.surfaceCanvas,
            tint = HazeTint(color = resolvedTint),
            blurRadius = blurRadius,
        )
        modifier
            .clip(shape)
            .hazeChild(state = hazeState, style = style)
            .border(width = borderWidth, brush = rimBrush, shape = shape)
    } else {
        modifier
            .clip(shape)
            .background(color = resolvedFallback, shape = shape)
            .border(width = borderWidth, brush = rimBrush, shape = shape)
    }

    Box(modifier = surfaceModifier, content = content)
}
