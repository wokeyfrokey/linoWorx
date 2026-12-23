package com.worx.linoworx.state

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import com.worx.contracts.CameraStateDto
import com.worx.contracts.StudioMode
import com.worx.contracts.ToolId
import com.worx.input.AuditToolController
import com.worx.input.CodeToolController
import com.worx.input.ExportToolController
import com.worx.input.InputActionCallback
import com.worx.input.InputGestureRouter
import com.worx.input.LayoutToolController
import com.worx.input.ModifierState
import com.worx.input.ToolControllerListener
import com.worx.input.ToolControllerRegistry
import com.worx.input.VectorToolController
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Production glue binding the canvas [View]'s raw [MotionEvent] stream to [InputGestureRouter]
 * (pan / pinch / stylus strokes / multi-finger shortcuts) and translating every semantic router
 * callback into [LinoWorxViewModel] calls — the sole state path into the engine.
 *
 * Coordinates: the router and tool controllers speak view-pixel space; every point is converted
 * through the shared camera into world space before touching the engine, matching
 * `StudioCanvasView.onDraw`'s translate → scale → rotate transform.
 */
class StudioCanvasInputBridge(
    private val viewModel: LinoWorxViewModel,
) : View.OnTouchListener {

    private val strokePoints = ArrayList<Triple<Float, Float, Float>>(MAX_STROKE_POINTS)

    /** Shared listener collecting the live stylus stroke geometry for engine commits. */
    private val captureListener = object : ToolControllerListener {
        override fun onDown(
            mode: StudioMode,
            tool: ToolId,
            x: Float,
            y: Float,
            pressure: Float,
            tiltRad: Float,
            stylusButtonLatched: Boolean,
        ) {
            strokePoints.clear()
            strokePoints.add(Triple(x, y, pressure))
        }

        override fun onMove(
            mode: StudioMode,
            tool: ToolId,
            x: Float,
            y: Float,
            pressure: Float,
            tiltRad: Float,
            stylusButtonLatched: Boolean,
        ) {
            if (strokePoints.size < MAX_STROKE_POINTS) {
                strokePoints.add(Triple(x, y, pressure))
            }
        }

        override fun onUp(
            mode: StudioMode,
            tool: ToolId,
            x: Float,
            y: Float,
            pressure: Float,
            tiltRad: Float,
            stylusButtonLatched: Boolean,
        ) {
            if (strokePoints.size < MAX_STROKE_POINTS) {
                strokePoints.add(Triple(x, y, pressure))
            }
        }

        override fun onCancel(mode: StudioMode) {
            strokePoints.clear()
        }
    }

    val router = InputGestureRouter(
        callback = object : InputActionCallback {
            override fun getCurrentCamera(): CameraStateDto = viewModel.uiState.value.camera

            override fun onCameraChanged(camera: CameraStateDto) {
                viewModel.userAdjustCamera(camera)
            }

            override fun onCameraSnapBack(restoredCamera: CameraStateDto) {
                viewModel.userAdjustCamera(restoredCamera)
            }

            override fun onUndo() = viewModel.undo()

            override fun onRedo() = viewModel.redo()

            override fun onFitRequested() {
                viewModel.requestFitToContent()
            }

            override fun onQuickMenu(x: Float, y: Float) {
                viewModel.setCommandPaletteVisible(true)
            }

            override fun onCommandPalette() {
                viewModel.setCommandPaletteVisible(true)
            }

            override fun onZenToggle() {
                viewModel.toggleZenMode()
            }

            override fun onActiveStrokeStart(
                mode: StudioMode,
                tool: ToolId,
                x: Float,
                y: Float,
                stylusButtonLatched: Boolean,
            ) {
                viewModel.onStylusDown()
            }

            override fun onActiveStrokeEnd(mode: StudioMode, tool: ToolId, canceled: Boolean) {
                if (canceled) strokePoints.clear()
                viewModel.onStylusUp()
            }

            override fun onStylusCommit(
                mode: StudioMode,
                tool: ToolId,
                x: Float,
                y: Float,
                pressure: Float,
                tiltRad: Float,
                modifiers: ModifierState,
                stylusButtonLatched: Boolean,
            ) {
                val camera = viewModel.uiState.value.camera
                if (strokePoints.isEmpty()) {
                    val world = screenToWorld(x, y, camera)
                    viewModel.handleCanvasTap(world.first, world.second)
                } else {
                    viewModel.commitStylusStroke(
                        mode = mode,
                        tool = tool,
                        worldPoints = strokePoints.map { point ->
                            val world = screenToWorld(point.first, point.second, camera)
                            Triple(world.first, world.second, point.third)
                        },
                        stylusButtonLatched = stylusButtonLatched,
                    )
                }
            }
        },
        controllers = ToolControllerRegistry(
            listOf(
                VectorToolController(captureListener),
                LayoutToolController(captureListener),
                CodeToolController(captureListener),
                AuditToolController(captureListener),
                ExportToolController(captureListener),
            ),
        ),
    )

    private var downTimeMs = 0L
    private var downX = 0f
    private var downY = 0f
    private var multiPointerSeen = false

    /**
     * Feeds every canvas event to the router (stylus ink, hover, 1-finger pan, 2-finger
     * pinch/rotate, multi-finger shortcuts) and additionally resolves plain single-finger taps
     * into engine hit-test selection — the router consumes fingers for pan without tap callbacks.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(view: View, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downTimeMs = event.eventTime
                downX = event.x
                downY = event.y
                multiPointerSeen = false
            }

            MotionEvent.ACTION_POINTER_DOWN -> multiPointerSeen = true
        }

        router.handleMotionEvent(view, event)

        val isFingerTap = event.actionMasked == MotionEvent.ACTION_UP &&
            !multiPointerSeen &&
            event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER &&
            !router.isPalmRejected(event.eventTime) &&
            event.eventTime - downTimeMs <= TAP_TIMEOUT_MS &&
            hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()) <= TAP_SLOP_PX
        if (isFingerTap) {
            val world = screenToWorld(event.x, event.y, viewModel.uiState.value.camera)
            viewModel.handleCanvasTap(world.first, world.second)
        }

        if (event.actionMasked == MotionEvent.ACTION_UP) {
            view.performClick()
        }
        return true
    }

    /** Inverse of `StudioCanvasView.onDraw`'s translate → scale → rotate canvas transform. */
    private fun screenToWorld(screenX: Float, screenY: Float, camera: CameraStateDto): Pair<Float, Float> {
        val zoom = if (camera.zoom.isFinite() && camera.zoom > 0f) camera.zoom else 1f
        var x = (screenX - camera.panX) / zoom
        var y = (screenY - camera.panY) / zoom
        val rotation = camera.rotationDeg
        if (rotation != 0f && rotation.isFinite()) {
            val rad = Math.toRadians(-rotation.toDouble())
            val cosine = cos(rad).toFloat()
            val sine = sin(rad).toFloat()
            val rotatedX = x * cosine - y * sine
            val rotatedY = x * sine + y * cosine
            x = rotatedX
            y = rotatedY
        }
        return x to y
    }

    private companion object {
        const val MAX_STROKE_POINTS = 2048
        const val TAP_TIMEOUT_MS = 260L
        const val TAP_SLOP_PX = 14f
    }
}
