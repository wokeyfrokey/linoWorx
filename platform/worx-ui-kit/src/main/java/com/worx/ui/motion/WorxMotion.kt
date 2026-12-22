package com.worx.ui.motion

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Shared interface-chrome spring presets for Worx Suite.
 * Strictly for shell transitions (drawers, pills, focus fades) — never document animation timelines.
 */
object WorxMotion {
    private const val STIFFNESS_MEDIUM_HIGH: Float = 3000f

    /** Crisp, zero-overshoot settle for drawers, sheets & utility panels. */
    fun <T> structural(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )

    /** Fast sliding indicator for ModeSwitcher tabs & active tool highlights. */
    fun <T> indicator(): SpringSpec<T> = spring(
        dampingRatio = 0.85f,
        stiffness = STIFFNESS_MEDIUM_HIGH,
    )

    /** Subtle tactile press / release bounce for floating glass pills & icons. */
    fun <T> tactile(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioLowBouncy,
        stiffness = Spring.StiffnessHigh,
    )

    /** Ultra-light opacity / color transitions (chrome fade while stylus draws). */
    fun <T> quietFade(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    /**
     * Returns true when system animator duration scale requests reduced motion (`<= 0f` or non-finite).
     */
    fun isReducedMotion(animatorDurationScale: Float): Boolean =
        !animatorDurationScale.isFinite() || animatorDurationScale <= 0f

    /**
     * Reads Android's `Settings.Global.ANIMATOR_DURATION_SCALE`, defaulting to `1f` when unset.
     */
    fun readAnimatorDurationScale(context: Context): Float =
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        } catch (_: SecurityException) {
            1f
        }

    /**
     * Replaces animated springs with an instant [snap] transition when reduced motion is active.
     */
    fun <T> specOrSnap(reducedMotion: Boolean, spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> =
        if (reducedMotion) snap() else spec
}

/**
 * Draw-phase alpha modifier avoiding recomposition during continuous spring fades.
 */
fun Modifier.worxAlpha(alphaProvider: () -> Float): Modifier =
    graphicsLayer {
        alpha = alphaProvider().coerceIn(0f, 1f)
    }

/**
 * Draw-phase uniform scale modifier for tactile press micro-interactions.
 */
fun Modifier.worxScale(scaleProvider: () -> Float): Modifier =
    graphicsLayer {
        val s = scaleProvider()
        scaleX = s
        scaleY = s
    }

/**
 * Draw-phase translation modifier for sliding indicators and auto-receding edge tuck.
 */
fun Modifier.worxTranslate(
    xPxProvider: () -> Float,
    yPxProvider: () -> Float = { 0f },
): Modifier =
    graphicsLayer {
        translationX = xPxProvider()
        translationY = yPxProvider()
    }
