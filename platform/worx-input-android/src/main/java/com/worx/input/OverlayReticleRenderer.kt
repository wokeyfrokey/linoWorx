package com.worx.input

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.worx.contracts.SnapGuideDto
import com.worx.contracts.StudioMode
import com.worx.contracts.ToolId
import kotlin.math.hypot

/**
 * Zero-allocation overlay renderer for live front-buffer feedback:
 * - Anti-occlusion offset loupe (~48 dp away from writing hand)
 * - Magnetic snap rulers & token gap pills
 * - Hover rubber-band curve preview
 * - Pressure-weighted live redline strokes
 *
 * All [Paint], [Path], and [RectF] instances are pre-allocated up front.
 */
class OverlayReticleRenderer(
    density: Float = 1f,
) {
    private val safeDensity: Float = if (density.isFinite() && density > 0f) density else 1f

    val loupeOffsetPx: Float = LOUPE_OFFSET_DP * safeDensity
    val loupeRadiusPx: Float = LOUPE_RADIUS_DP * safeDensity
    private val pillPaddingH: Float = 8f * safeDensity
    private val pillHeight: Float = 20f * safeDensity
    private val pillCornerRadius: Float = 10f * safeDensity
    private val crosshairHalfLen: Float = 10f * safeDensity

    private val loupeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(228, 22, 24, 30)
    }

    private val loupeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * safeDensity
        color = Color.argb(215, 255, 255, 255)
    }

    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * safeDensity
        color = Color.argb(230, 120, 198, 255)
    }

    private val hoverRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * safeDensity
        color = Color.argb(190, 86, 174, 255)
    }

    private val snapRulerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * safeDensity
        color = Color.argb(210, 255, 92, 138)
        pathEffect = DashPathEffect(floatArrayOf(5f * safeDensity, 4f * safeDensity), 0f)
    }

    private val rubberBandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * safeDensity
        color = Color.argb(180, 110, 185, 255)
        pathEffect = DashPathEffect(floatArrayOf(6f * safeDensity, 5f * safeDensity), 0f)
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(235, 34, 38, 48)
    }

    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * safeDensity
        color = Color.argb(110, 255, 255, 255)
    }

    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * safeDensity
        textAlign = Paint.Align.CENTER
    }

    private val redlineStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(235, 255, 69, 96)
    }

    private val scratchPath = Path()
    private val scratchRect = RectF()
    private val fontMetrics = Paint.FontMetrics()
    private val loupeOut = FloatArray(2)

    /**
     * Computes the anti-occlusion loupe center (~48 dp away from the writing hand)
     * clamped inside viewport bounds.
     */
    fun computeLoupeCenter(
        tipX: Float,
        tipY: Float,
        handedness: Handedness,
        viewportWidth: Float,
        viewportHeight: Float,
        outCenter: FloatArray,
    ) {
        val dirX = if (handedness == Handedness.RIGHT) -1f else 1f
        val rawX = tipX + dirX * loupeOffsetPx
        val rawY = tipY - loupeOffsetPx
        val margin = loupeRadiusPx + 8f * safeDensity
        outCenter[0] = if (viewportWidth > margin * 2f) {
            rawX.coerceIn(margin, viewportWidth - margin)
        } else {
            rawX
        }
        outCenter[1] = if (viewportHeight > margin * 2f) {
            rawY.coerceIn(margin, viewportHeight - margin)
        } else {
            rawY
        }
    }

    /**
     * Draws hover cue, optional rubber-band preview curve, optional snap guides, and
     * anti-occlusion reticle loupe.
     */
    fun drawHoverPreview(
        canvas: Canvas,
        viewportWidth: Int,
        viewportHeight: Int,
        tipX: Float,
        tipY: Float,
        mode: StudioMode,
        tool: ToolId,
        handedness: Handedness,
        hasAnchor: Boolean,
        anchorX: Float,
        anchorY: Float,
        hasControl: Boolean,
        controlX: Float,
        controlY: Float,
        hasSnap: Boolean,
        snapX: Float,
        snapY: Float,
        pillLabel: String?,
        showLoupe: Boolean,
    ) {
        if (hasAnchor) {
            scratchPath.reset()
            scratchPath.moveTo(anchorX, anchorY)
            if (hasControl) {
                scratchPath.quadTo(controlX, controlY, tipX, tipY)
            } else {
                scratchPath.lineTo(tipX, tipY)
            }
            canvas.drawPath(scratchPath, rubberBandPaint)

            // Magnetic close-path cue when hovering near the anchor.
            if (hypot(tipX - anchorX, tipY - anchorY) <= CLOSE_SNAP_RADIUS_DP * safeDensity) {
                canvas.drawCircle(anchorX, anchorY, 10f * safeDensity, hoverRingPaint)
            }
        }

        val cueX = if (hasSnap) snapX else tipX
        val cueY = if (hasSnap) snapY else tipY

        if (tool == ToolId.REDLINE || mode == StudioMode.AUDIT) {
            canvas.drawLine(cueX - crosshairHalfLen, cueY, cueX + crosshairHalfLen, cueY, crosshairPaint)
            canvas.drawLine(cueX, cueY - crosshairHalfLen, cueX, cueY + crosshairHalfLen, crosshairPaint)
        } else {
            canvas.drawCircle(cueX, cueY, 7f * safeDensity, hoverRingPaint)
        }

        if (showLoupe) {
            drawOffsetLoupe(
                canvas = canvas,
                tipX = cueX,
                tipY = cueY,
                handedness = handedness,
                viewportWidth = viewportWidth.toFloat(),
                viewportHeight = viewportHeight.toFloat(),
                label = pillLabel,
            )
        } else if (!pillLabel.isNullOrEmpty()) {
            drawTokenGapPill(canvas, cueX, cueY - 22f * safeDensity, pillLabel)
        }
    }

    /**
     * Paints the anti-occlusion offset loupe ring, crosshair, and optional dimension pill.
     */
    fun drawOffsetLoupe(
        canvas: Canvas,
        tipX: Float,
        tipY: Float,
        handedness: Handedness,
        viewportWidth: Float,
        viewportHeight: Float,
        label: String?,
    ) {
        computeLoupeCenter(tipX, tipY, handedness, viewportWidth, viewportHeight, loupeOut)
        val cx = loupeOut[0]
        val cy = loupeOut[1]

        canvas.drawCircle(cx, cy, loupeRadiusPx, loupeFillPaint)
        canvas.drawCircle(cx, cy, loupeRadiusPx, loupeStrokePaint)
        canvas.drawLine(cx - crosshairHalfLen, cy, cx + crosshairHalfLen, cy, crosshairPaint)
        canvas.drawLine(cx, cy - crosshairHalfLen, cx, cy + crosshairHalfLen, crosshairPaint)

        if (!label.isNullOrEmpty()) {
            drawTokenGapPill(canvas, cx, cy + loupeRadiusPx + 14f * safeDensity, label)
        }
    }

    /**
     * Paints magnetic snap rulers and their source labels (e.g., `--space-md · 16px`).
     */
    fun drawSnapRulers(canvas: Canvas, guides: List<SnapGuideDto>) {
        for (i in guides.indices) {
            val guide = guides[i]
            if (guide.isVertical) {
                canvas.drawLine(guide.position, guide.start, guide.position, guide.end, snapRulerPaint)
                if (guide.sourceLabel.isNotEmpty()) {
                    drawTokenGapPill(canvas, guide.position, (guide.start + guide.end) * 0.5f, guide.sourceLabel)
                }
            } else {
                canvas.drawLine(guide.start, guide.position, guide.end, guide.position, snapRulerPaint)
                if (guide.sourceLabel.isNotEmpty()) {
                    drawTokenGapPill(canvas, (guide.start + guide.end) * 0.5f, guide.position - 14f * safeDensity, guide.sourceLabel)
                }
            }
        }
    }

    /**
     * Paints a rounded pill badge for token gap or coordinate readouts.
     */
    fun drawTokenGapPill(canvas: Canvas, centerX: Float, centerY: Float, text: String) {
        val textWidth = pillTextPaint.measureText(text)
        val halfW = (textWidth * 0.5f) + pillPaddingH
        val halfH = pillHeight * 0.5f
        scratchRect.set(centerX - halfW, centerY - halfH, centerX + halfW, centerY + halfH)
        canvas.drawRoundRect(scratchRect, pillCornerRadius, pillCornerRadius, pillBgPaint)
        canvas.drawRoundRect(scratchRect, pillCornerRadius, pillCornerRadius, pillBorderPaint)
        pillTextPaint.getFontMetrics(fontMetrics)
        val baseline = centerY - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
        canvas.drawText(text, centerX, baseline, pillTextPaint)
    }

    /**
     * Draws a live pressure-weighted stroke directly from pre-allocated primitive arrays.
     */
    fun drawLiveStroke(
        canvas: Canvas,
        xs: FloatArray,
        ys: FloatArray,
        pressures: FloatArray,
        count: Int,
        hasPredicted: Boolean,
        predictedX: Float,
        predictedY: Float,
        isRedline: Boolean,
    ) {
        if (count <= 0) return
        val baseWidth = if (isRedline) 2.5f * safeDensity else 2.0f * safeDensity
        val maxExtraWidth = if (isRedline) 3.5f * safeDensity else 2.5f * safeDensity
        redlineStrokePaint.color = if (isRedline) {
            Color.argb(235, 255, 69, 96)
        } else {
            Color.argb(225, 78, 168, 255)
        }

        if (count == 1) {
            val p = pressures[0].coerceIn(0f, 1f)
            redlineStrokePaint.strokeWidth = baseWidth + maxExtraWidth * p
            canvas.drawPoint(xs[0], ys[0], redlineStrokePaint)
        } else {
            for (i in 1 until count) {
                val p = pressures[i].coerceIn(0f, 1f)
                redlineStrokePaint.strokeWidth = baseWidth + maxExtraWidth * p
                canvas.drawLine(xs[i - 1], ys[i - 1], xs[i], ys[i], redlineStrokePaint)
            }
        }

        if (hasPredicted) {
            val lastIdx = count - 1
            val p = pressures[lastIdx].coerceIn(0f, 1f)
            redlineStrokePaint.strokeWidth = baseWidth + maxExtraWidth * p
            canvas.drawLine(xs[lastIdx], ys[lastIdx], predictedX, predictedY, redlineStrokePaint)
        }
    }

    companion object {
        const val LOUPE_OFFSET_DP: Float = 48f
        const val LOUPE_RADIUS_DP: Float = 26f
        private const val CLOSE_SNAP_RADIUS_DP: Float = 14f
    }
}
