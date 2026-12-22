package com.worx.render

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class ColorLensMode {
    NONE,
    PROTANOPIA,
    DEUTERANOPIA,
    TRITANOPIA,
    GRAYSCALE,
}

enum class WcagContrastLevel {
    AAA,
    AA,
    AA_LARGE,
    FAIL,
}

/**
 * Provides cached 4x5 `ColorMatrixColorFilter` proof lenses and pure-JVM WCAG 2.1 contrast math.
 */
object ColorLensFilter {
    private val filterCache = arrayOfNulls<ColorMatrixColorFilter>(ColorLensMode.entries.size)

    /**
     * Returns a cached [ColorMatrixColorFilter] for [mode], or `null` for [ColorLensMode.NONE].
     */
    fun getFilter(mode: ColorLensMode): ColorMatrixColorFilter? {
        if (mode == ColorLensMode.NONE) return null
        val index = mode.ordinal
        filterCache[index]?.let { return it }
        val filter = ColorMatrixColorFilter(ColorMatrix(colorMatrixValues(mode)))
        filterCache[index] = filter
        return filter
    }

    /**
     * Pure-JVM 4x5 color matrix values for each accessibility proof lens.
     */
    fun colorMatrixValues(mode: ColorLensMode): FloatArray = when (mode) {
        ColorLensMode.NONE -> floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )

        ColorLensMode.PROTANOPIA -> floatArrayOf(
            0.567f, 0.433f, 0.000f, 0f, 0f,
            0.558f, 0.442f, 0.000f, 0f, 0f,
            0.000f, 0.242f, 0.758f, 0f, 0f,
            0.000f, 0.000f, 0.000f, 1f, 0f,
        )

        ColorLensMode.DEUTERANOPIA -> floatArrayOf(
            0.625f, 0.375f, 0.000f, 0f, 0f,
            0.700f, 0.300f, 0.000f, 0f, 0f,
            0.000f, 0.300f, 0.700f, 0f, 0f,
            0.000f, 0.000f, 0.000f, 1f, 0f,
        )

        ColorLensMode.TRITANOPIA -> floatArrayOf(
            0.950f, 0.050f, 0.000f, 0f, 0f,
            0.000f, 0.433f, 0.567f, 0f, 0f,
            0.000f, 0.475f, 0.525f, 0f, 0f,
            0.000f, 0.000f, 0.000f, 1f, 0f,
        )

        ColorLensMode.GRAYSCALE -> floatArrayOf(
            0.2126f, 0.7152f, 0.0722f, 0f, 0f,
            0.2126f, 0.7152f, 0.0722f, 0f, 0f,
            0.2126f, 0.7152f, 0.0722f, 0f, 0f,
            0.0000f, 0.0000f, 0.0000f, 1f, 0f,
        )
    }

    /**
     * Computes WCAG 2.1 relative luminance (`0.0..1.0`) for an sRGB ARGB color integer.
     */
    fun relativeLuminance(argb: Int): Double {
        val r = linearizeChannel((argb ushr 16) and 0xFF)
        val g = linearizeChannel((argb ushr 8) and 0xFF)
        val b = linearizeChannel(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /**
     * Computes the WCAG 2.1 contrast ratio (`1.0..21.0`) between [fgArgb] and [bgArgb].
     * Semi-transparent foreground colors are alpha-composited over [bgArgb] before scoring.
     */
    fun wcagContrastRatio(fgArgb: Int, bgArgb: Int): Float {
        val compositedFg = compositeOver(fgArgb, bgArgb)
        val lumFg = relativeLuminance(compositedFg)
        val lumBg = relativeLuminance(bgArgb)
        val lighter = max(lumFg, lumBg)
        val darker = min(lumFg, lumBg)
        return ((lighter + 0.05) / (darker + 0.05)).toFloat()
    }

    fun evaluateWcag(contrastRatio: Float, isLargeText: Boolean = false): WcagContrastLevel {
        if (!contrastRatio.isFinite()) return WcagContrastLevel.FAIL
        return if (isLargeText) {
            when {
                contrastRatio >= 4.5f -> WcagContrastLevel.AAA
                contrastRatio >= 3.0f -> WcagContrastLevel.AA
                else -> WcagContrastLevel.FAIL
            }
        } else {
            when {
                contrastRatio >= 7.0f -> WcagContrastLevel.AAA
                contrastRatio >= 4.5f -> WcagContrastLevel.AA
                contrastRatio >= 3.0f -> WcagContrastLevel.AA_LARGE
                else -> WcagContrastLevel.FAIL
            }
        }
    }

    private fun linearizeChannel(channelByte: Int): Double {
        val c = (channelByte and 0xFF) / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun compositeOver(fgArgb: Int, bgArgb: Int): Int {
        val alpha = ((fgArgb ushr 24) and 0xFF) / 255.0
        if (alpha >= 0.9999) return fgArgb
        val invAlpha = 1.0 - alpha

        val fr = (fgArgb ushr 16) and 0xFF
        val fg = (fgArgb ushr 8) and 0xFF
        val fb = fgArgb and 0xFF

        val br = (bgArgb ushr 16) and 0xFF
        val bg = (bgArgb ushr 8) and 0xFF
        val bb = bgArgb and 0xFF

        val r = (fr * alpha + br * invAlpha).toInt().coerceIn(0, 255)
        val g = (fg * alpha + bg * invAlpha).toInt().coerceIn(0, 255)
        val b = (fb * alpha + bb * invAlpha).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
