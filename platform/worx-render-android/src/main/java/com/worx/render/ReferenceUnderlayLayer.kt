package com.worx.render

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.floor

/**
 * Pure-JVM snapshot of locked screenshot underlay rendering configuration.
 */
data class ReferenceUnderlayState(
    val visible: Boolean = false,
    val opacity: Float = 0.5f,
    val gridEnabled: Boolean = false,
    val gridSpacingPx: Float = 16f,
    val splitCurtainEnabled: Boolean = false,
    val splitRatio: Float = 0.5f,
    val differenceModeEnabled: Boolean = false,
)

enum class DifferenceBlendStrategy {
    DISABLED,
    BLEND_MODE_DIFFERENCE,
    FALLBACK_ALPHA_OVERLAY,
}

/**
 * Locked translucent screenshot underlay, zoom-scaled dot/pixel grid, Split-Curtain wipe,
 * and API 29+ `BlendMode.DIFFERENCE` guard (with API 28 alpha-overlay fallback).
 * Pre-allocates all drawing primitives so `onDraw()` performs zero allocations.
 */
class ReferenceUnderlayLayer {
    var state: ReferenceUnderlayState = ReferenceUnderlayState()
        private set

    private var underlayBitmap: Bitmap? = null

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val fallbackDiffXfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_OVER)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DEFAULT_GRID_COLOR
        strokeWidth = 1.5f
        style = Paint.Style.FILL
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DEFAULT_DIVIDER_COLOR
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val dividerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = DEFAULT_DIVIDER_HALO_COLOR
        strokeWidth = 7f
        style = Paint.Style.STROKE
    }
    private val dstRect = RectF()
    private val clipRect = RectF()

    fun setBitmap(bitmap: Bitmap?) {
        underlayBitmap = bitmap
    }

    fun hasBitmap(): Boolean = underlayBitmap?.let { !it.isRecycled } == true

    fun updateState(
        visible: Boolean = state.visible,
        opacity: Float = state.opacity,
        gridEnabled: Boolean = state.gridEnabled,
        gridSpacingPx: Float = state.gridSpacingPx,
        splitCurtainEnabled: Boolean = state.splitCurtainEnabled,
        splitRatio: Float = state.splitRatio,
        differenceModeEnabled: Boolean = state.differenceModeEnabled,
    ) {
        val safeSpacing = if (gridSpacingPx.isFinite() && gridSpacingPx > 0f) {
            gridSpacingPx
        } else {
            state.gridSpacingPx
        }
        state = ReferenceUnderlayState(
            visible = visible,
            opacity = clampOpacity(opacity),
            gridEnabled = gridEnabled,
            gridSpacingPx = safeSpacing,
            splitCurtainEnabled = splitCurtainEnabled,
            splitRatio = clampSplitRatio(splitRatio),
            differenceModeEnabled = differenceModeEnabled,
        )
    }

    fun setOpacity(opacity: Float) = updateState(opacity = opacity)

    fun setSplitRatio(ratio: Float) = updateState(splitRatio = ratio)

    fun setGridEnabled(enabled: Boolean) = updateState(gridEnabled = enabled)

    fun setSplitCurtainEnabled(enabled: Boolean) = updateState(splitCurtainEnabled = enabled)

    fun setDifferenceModeEnabled(enabled: Boolean) = updateState(differenceModeEnabled = enabled)

    fun clear() {
        underlayBitmap = null
        state = ReferenceUnderlayState()
    }

    /**
     * Draws the locked underlay bitmap inside [targetBounds], optionally clipped to the left side
     * of the Split-Curtain divider. Returns early with zero allocations when hidden.
     */
    fun drawUnderlay(
        canvas: Canvas,
        viewportWidthPx: Float,
        targetLeft: Float,
        targetTop: Float,
        targetRight: Float,
        targetBottom: Float,
    ) {
        val current = state
        val bmp = underlayBitmap
        if (!current.visible || bmp == null || bmp.isRecycled) return

        val strategy = resolveDifferenceStrategy(current.differenceModeEnabled, Build.VERSION.SDK_INT)
        configurePaintForStrategy(strategy, current.opacity)

        dstRect.set(targetLeft, targetTop, targetRight, targetBottom)
        if (current.splitCurtainEnabled) {
            val splitX = computeSplitCurtainX(viewportWidthPx, current.splitRatio)
            val saveCount = canvas.save()
            canvas.clipRect(0f, 0f, splitX, canvas.height.toFloat())
            canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
            canvas.restoreToCount(saveCount)
        } else {
            canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        }
    }

    /**
     * Draws the underlay bitmap in world coordinates already transformed by the canvas camera.
     * Split-Curtain clipping is evaluated in screen space using [viewportWidthPx] / [viewportHeightPx].
     */
    fun drawUnderlayInWorld(
        canvas: Canvas,
        targetLeft: Float,
        targetTop: Float,
        targetRight: Float,
        targetBottom: Float,
        screenSplitX: Float? = null,
    ) {
        val current = state
        val bmp = underlayBitmap
        if (!current.visible || bmp == null || bmp.isRecycled) return

        val strategy = resolveDifferenceStrategy(current.differenceModeEnabled, Build.VERSION.SDK_INT)
        configurePaintForStrategy(strategy, current.opacity)
        dstRect.set(targetLeft, targetTop, targetRight, targetBottom)

        if (screenSplitX != null && current.splitCurtainEnabled) {
            val saveCount = canvas.save()
            clipRect.set(targetLeft, targetTop, screenSplitX.coerceAtLeast(targetLeft), targetBottom)
            if (!clipRect.isEmpty) {
                canvas.clipRect(clipRect)
                canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
            }
            canvas.restoreToCount(saveCount)
        } else {
            canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        }
    }

    /**
     * Draws a zoom-scaled dot/pixel grid across the visible viewport rectangle.
     */
    fun drawGrid(
        canvas: Canvas,
        viewportLeft: Float,
        viewportTop: Float,
        viewportRight: Float,
        viewportBottom: Float,
        zoom: Float,
    ) {
        val current = state
        if (!current.gridEnabled) return
        val step = computeEffectiveGridStep(current.gridSpacingPx, zoom)
        if (step <= 0f || !step.isFinite()) return

        val startX = floor(viewportLeft / step) * step
        val startY = floor(viewportTop / step) * step
        val radius = (1.5f / zoom.coerceAtLeast(MIN_SAFE_ZOOM)).coerceIn(0.4f, 4f)

        var y = startY
        while (y <= viewportBottom) {
            var x = startX
            while (x <= viewportRight) {
                canvas.drawCircle(x, y, radius, gridPaint)
                x += step
            }
            y += step
        }
    }

    /**
     * Draws the frosted Split-Curtain vertical bar in screen space.
     */
    fun drawSplitCurtainDivider(
        canvas: Canvas,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
    ) {
        val current = state
        if (!current.splitCurtainEnabled) return
        val splitX = computeSplitCurtainX(viewportWidthPx, current.splitRatio)
        canvas.drawLine(splitX, 0f, splitX, viewportHeightPx, dividerHaloPaint)
        canvas.drawLine(splitX, 0f, splitX, viewportHeightPx, dividerPaint)
    }

    private fun configurePaintForStrategy(strategy: DifferenceBlendStrategy, opacity: Float) {
        when (strategy) {
            DifferenceBlendStrategy.BLEND_MODE_DIFFERENCE -> {
                bitmapPaint.alpha = 255
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    BlendApi29.setBlendMode(bitmapPaint, BlendMode.DIFFERENCE)
                }
            }

            DifferenceBlendStrategy.FALLBACK_ALPHA_OVERLAY -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    BlendApi29.setBlendMode(bitmapPaint, null)
                }
                bitmapPaint.xfermode = fallbackDiffXfermode
                bitmapPaint.alpha = ((opacity * FALLBACK_DIFF_ALPHA_SCALE).coerceIn(0f, 1f) * 255f).toInt()
            }

            DifferenceBlendStrategy.DISABLED -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    BlendApi29.setBlendMode(bitmapPaint, null)
                }
                bitmapPaint.xfermode = null
                bitmapPaint.alpha = (clampOpacity(opacity) * 255f).toInt()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object BlendApi29 {
        fun setBlendMode(paint: Paint, mode: BlendMode?) {
            paint.blendMode = mode
        }
    }

    companion object {
        private const val MIN_SCREEN_GRID_PX = 12f
        private const val MIN_SAFE_ZOOM = 0.05f
        private const val FALLBACK_DIFF_ALPHA_SCALE = 0.6f
        private const val DEFAULT_GRID_COLOR = 0x558899AA
        private const val DEFAULT_DIVIDER_COLOR = 0xEEFFFFFF.toInt()
        private const val DEFAULT_DIVIDER_HALO_COLOR = 0x550F172A

        fun clampOpacity(opacity: Float): Float =
            if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 0f

        fun clampSplitRatio(ratio: Float): Float =
            if (ratio.isFinite()) ratio.coerceIn(0f, 1f) else 0f

        fun computeSplitCurtainX(viewportWidthPx: Float, splitRatio: Float): Float {
            if (!viewportWidthPx.isFinite() || viewportWidthPx <= 0f) return 0f
            return viewportWidthPx * clampSplitRatio(splitRatio)
        }

        /**
         * Scales grid spacing by powers of 2 when zoomed out so on-screen dots stay legible.
         */
        fun computeEffectiveGridStep(baseSpacingPx: Float, zoom: Float): Float {
            if (!baseSpacingPx.isFinite() || baseSpacingPx <= 0f) return 0f
            val safeZoom = if (zoom.isFinite() && zoom >= MIN_SAFE_ZOOM) zoom else MIN_SAFE_ZOOM
            var step = baseSpacingPx
            var iterations = 0
            while (step * safeZoom < MIN_SCREEN_GRID_PX && iterations < 12) {
                step *= 2f
                iterations++
            }
            return step
        }

        /**
         * Guards `BlendMode.DIFFERENCE` to API 29+ and returns an alpha-overlay fallback on API 28.
         */
        fun resolveDifferenceStrategy(
            enabled: Boolean,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): DifferenceBlendStrategy = when {
            !enabled -> DifferenceBlendStrategy.DISABLED
            sdkInt >= Build.VERSION_CODES.Q -> DifferenceBlendStrategy.BLEND_MODE_DIFFERENCE
            else -> DifferenceBlendStrategy.FALLBACK_ALPHA_OVERLAY
        }
    }
}
