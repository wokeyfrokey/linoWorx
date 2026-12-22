package com.worx.input

import android.graphics.Canvas
import android.os.Build
import android.view.MotionEvent
import android.view.SurfaceView
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.input.motionprediction.MotionEventPredictor
import com.worx.contracts.SnapGuideDto
import com.worx.contracts.StudioMode
import com.worx.contracts.ToolId

/**
 * Wraps [CanvasFrontBufferedRenderer] (API 29+) and [MotionEventPredictor] for
 * zero-FFI-stall hover previews, live redline strokes, rubber-band lines, and
 * clean cancellation on mode switch or `ACTION_CANCEL`.
 */
class FrontBufferInkController(
    private val renderer: OverlayReticleRenderer = OverlayReticleRenderer(),
) {
    private val stateLock = Any()

    private var frontBufferedRenderer: CanvasFrontBufferedRenderer<Int>? = null
    private var motionPredictor: MotionEventPredictor? = null
    private var attached: Boolean = false

    // Shared primitive frame state guarded by stateLock (no per-hover allocations).
    private var mode: StudioMode = StudioMode.VECTOR
    private var tool: ToolId = ToolId.SELECT
    var handedness: Handedness = Handedness.RIGHT

    private var hasHover: Boolean = false
    private var hoverX: Float = 0f
    private var hoverY: Float = 0f
    private var hasAnchor: Boolean = false
    private var anchorX: Float = 0f
    private var anchorY: Float = 0f
    private var hasControl: Boolean = false
    private var controlX: Float = 0f
    private var controlY: Float = 0f
    private var hasSnap: Boolean = false
    private var snapX: Float = 0f
    private var snapY: Float = 0f
    private var pillLabel: String? = null
    private var showLoupe: Boolean = false
    private var snapGuides: List<SnapGuideDto> = emptyList()

    // Pre-allocated stroke buffers
    private val strokeXs = FloatArray(MAX_STROKE_POINTS)
    private val strokeYs = FloatArray(MAX_STROKE_POINTS)
    private val strokePressures = FloatArray(MAX_STROKE_POINTS)
    private var strokeCount: Int = 0
    private var strokeActive: Boolean = false
    private var hasPredicted: Boolean = false
    private var predictedX: Float = 0f
    private var predictedY: Float = 0f

    private val renderCallback = object : CanvasFrontBufferedRenderer.Callback<Int> {
        override fun onDrawFrontBufferedLayer(
            canvas: Canvas,
            bufferWidth: Int,
            bufferHeight: Int,
            param: Int,
        ) {
            drawCurrentFrame(canvas, bufferWidth, bufferHeight)
        }

        override fun onDrawMultiBufferedLayer(
            canvas: Canvas,
            bufferWidth: Int,
            bufferHeight: Int,
            params: Collection<Int>,
        ) {
            // Transient overlays live strictly in the front buffer; multi-buffered layer
            // stays owned by the main canvas renderer.
        }
    }

    /**
     * Attaches to a [SurfaceView]. On API 28 (`minSdk`) front-buffered rendering is skipped
     * cleanly while motion state remains valid.
     */
    fun attach(surfaceView: SurfaceView) {
        release()
        motionPredictor = MotionEventPredictor.newInstance(surfaceView)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            frontBufferedRenderer = CanvasFrontBufferedRenderer(surfaceView, renderCallback)
        }
        attached = true
    }

    /** Records an incoming [MotionEvent] for prediction on subsequent moves. */
    fun recordMotionEvent(event: MotionEvent) {
        motionPredictor?.record(event)
    }

    /**
     * Updates hover preview cue directly inside the front buffer with zero Rust FFI calls.
     */
    fun onHover(
        x: Float,
        y: Float,
        tool: ToolId,
        mode: StudioMode,
        hasAnchor: Boolean = false,
        anchorX: Float = 0f,
        anchorY: Float = 0f,
        hasControl: Boolean = false,
        controlX: Float = 0f,
        controlY: Float = 0f,
        hasSnap: Boolean = false,
        snapX: Float = 0f,
        snapY: Float = 0f,
        pillLabel: String? = null,
        showLoupe: Boolean = false,
    ) {
        synchronized(stateLock) {
            this.hasHover = true
            this.hoverX = x
            this.hoverY = y
            this.tool = tool
            this.mode = mode
            this.hasAnchor = hasAnchor
            this.anchorX = anchorX
            this.anchorY = anchorY
            this.hasControl = hasControl
            this.controlX = controlX
            this.controlY = controlY
            this.hasSnap = hasSnap
            this.snapX = snapX
            this.snapY = snapY
            this.pillLabel = pillLabel
            this.showLoupe = showLoupe
        }
        requestFrontBufferDraw()
    }

    /** Sets cached snap guides (from last Rust layout/selection snapshot) without blocking hover. */
    fun updateSnapGuides(guides: List<SnapGuideDto>) {
        synchronized(stateLock) {
            this.snapGuides = guides
        }
    }

    /** Starts a live stroke (e.g., redline loop or freehand sketch preview). */
    fun beginStroke(x: Float, y: Float, pressure: Float, tool: ToolId, mode: StudioMode) {
        synchronized(stateLock) {
            this.tool = tool
            this.mode = mode
            this.strokeActive = true
            this.strokeCount = 1
            this.strokeXs[0] = x
            this.strokeYs[0] = y
            this.strokePressures[0] = pressure.coerceIn(0f, 1f)
            this.hasPredicted = false
            this.showLoupe = true
        }
        requestFrontBufferDraw()
    }

    /** Appends a stroke point and optionally draws a predicted tip tail from [MotionEventPredictor]. */
    fun appendStrokePoint(x: Float, y: Float, pressure: Float, event: MotionEvent?) {
        var predX = 0f
        var predY = 0f
        var predValid = false

        val predictor = motionPredictor
        if (event != null && predictor != null) {
            val predicted = predictor.predict()
            if (predicted != null) {
                try {
                    if (predicted.pointerCount > 0) {
                        predX = predicted.getX(0)
                        predY = predicted.getY(0)
                        predValid = predX.isFinite() && predY.isFinite()
                    }
                } finally {
                    predicted.recycle()
                }
            }
        }

        synchronized(stateLock) {
            if (!strokeActive) return
            if (strokeCount < MAX_STROKE_POINTS) {
                val idx = strokeCount++
                strokeXs[idx] = x
                strokeYs[idx] = y
                strokePressures[idx] = pressure.coerceIn(0f, 1f)
            }
            this.hoverX = x
            this.hoverY = y
            this.hasPredicted = predValid
            this.predictedX = predX
            this.predictedY = predY
        }
        requestFrontBufferDraw()
    }

    /** Commits and clears the transient front-buffer overlay on stylus `ACTION_UP`. */
    fun commitStroke() {
        synchronized(stateLock) {
            strokeActive = false
            strokeCount = 0
            hasPredicted = false
            showLoupe = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            frontBufferedRenderer?.commit()
            frontBufferedRenderer?.clear()
        }
    }

    /** Immediately wipes all transient previews and cancels pending front-buffer draws. */
    fun cancel() {
        synchronized(stateLock) {
            hasHover = false
            hasAnchor = false
            hasControl = false
            hasSnap = false
            pillLabel = null
            showLoupe = false
            strokeActive = false
            strokeCount = 0
            hasPredicted = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            frontBufferedRenderer?.cancel()
            frontBufferedRenderer?.clear()
        }
    }

    /** Releases native front-buffer resources. Safe to call repeatedly. */
    fun release() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            frontBufferedRenderer?.cancel()
            frontBufferedRenderer?.release(cancelPending = true)
        }
        frontBufferedRenderer = null
        motionPredictor = null
        attached = false
    }

    private fun requestFrontBufferDraw() {
        if (!attached) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            frontBufferedRenderer?.renderFrontBufferedLayer(FRAME_TOKEN)
        }
    }

    private fun drawCurrentFrame(canvas: Canvas, bufferWidth: Int, bufferHeight: Int) {
        synchronized(stateLock) {
            if (snapGuides.isNotEmpty()) {
                renderer.drawSnapRulers(canvas, snapGuides)
            }
            if (strokeActive && strokeCount > 0) {
                renderer.drawLiveStroke(
                    canvas = canvas,
                    xs = strokeXs,
                    ys = strokeYs,
                    pressures = strokePressures,
                    count = strokeCount,
                    hasPredicted = hasPredicted,
                    predictedX = predictedX,
                    predictedY = predictedY,
                    isRedline = mode == StudioMode.AUDIT || tool == ToolId.REDLINE,
                )
            }
            if (hasHover) {
                renderer.drawHoverPreview(
                    canvas = canvas,
                    viewportWidth = bufferWidth,
                    viewportHeight = bufferHeight,
                    tipX = hoverX,
                    tipY = hoverY,
                    mode = mode,
                    tool = tool,
                    handedness = handedness,
                    hasAnchor = hasAnchor,
                    anchorX = anchorX,
                    anchorY = anchorY,
                    hasControl = hasControl,
                    controlX = controlX,
                    controlY = controlY,
                    hasSnap = hasSnap,
                    snapX = snapX,
                    snapY = snapY,
                    pillLabel = pillLabel,
                    showLoupe = showLoupe,
                )
            }
        }
    }

    companion object {
        const val MAX_STROKE_POINTS: Int = 1024
        private const val FRAME_TOKEN: Int = 1
    }
}
