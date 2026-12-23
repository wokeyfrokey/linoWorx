package com.worx.input

import android.os.Build
import android.view.MotionEvent
import android.view.View
import com.worx.contracts.CameraStateDto
import com.worx.contracts.ModeRegistry
import com.worx.contracts.StudioMode
import com.worx.contracts.ToolId
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Vendor-neutral stylus and multi-touch gesture router with:
 * 1. 3-layer palm rejection funnel:
 *    - Layer 1: Proximity hover lock + 300 ms grace window after `HOVER_EXIT` / `UP`.
 *    - Layer 2: `ACTION_CANCEL` aborts strokes & cancels front buffer; API 33+ `FLAG_CANCELED`
 *      on `ACTION_POINTER_UP` drops only the canceled palm pointer without ruining pinch/zoom.
 *    - Layer 3: 100 ms camera snap-back forgiveness restoring pre-palm camera snapshot when stylus lands.
 * 2. `BUTTON_STYLUS_PRIMARY` contact latching on `ACTION_DOWN` (survives hover Air Command flicker).
 * 3. Touch gesture map: 1-finger pan, 2-finger pinch/zoom/rotate, 2-finger tap undo (+ hold repeat),
 *    3-finger tap redo (+ hold repeat), 3-finger swipe-down quick menu, 3-finger swipe-up Command Palette,
 *    4-finger tap Zen toggle, and optional `fingerDrawFallback`.
 */
class InputGestureRouter(
    private val callback: InputActionCallback,
    private val controllers: ToolControllerRegistry = ToolControllerRegistry(),
    private val graceWindowMs: Long = PROXIMITY_GRACE_WINDOW_MS,
    private val snapBackWindowMs: Long = CAMERA_SNAPBACK_WINDOW_MS,
    private val multiTapMaxDurationMs: Long = MULTI_TAP_MAX_DURATION_MS,
    private val multiTapMaxSlopPx: Float = MULTI_TAP_MAX_SLOP_PX,
    private val swipeMinDistancePx: Float = SWIPE_MIN_DISTANCE_PX,
    private val holdRepeatInitialDelayMs: Long = HOLD_REPEAT_INITIAL_DELAY_MS,
    private val holdRepeatIntervalMs: Long = HOLD_REPEAT_INTERVAL_MS,
) {
    /** Active workspace lens; changing mode aborts in-flight gestures and clears the front buffer. */
    var activeMode: StudioMode = StudioMode.VECTOR
        set(value) {
            if (field != value) {
                abortInFlightOnModeSwitch()
                field = value
                activeTool = ModeRegistry[value]?.defaultTool ?: ToolId.SELECT
            }
        }

    var activeTool: ToolId = ToolId.SELECT
    var modifiers: ModifierState = ModifierState.NONE
    var fingerDrawFallback: Boolean = false

    /** Optional front-buffer renderer hooked for direct low-latency stroke/hover cancellation. */
    var frontBufferController: FrontBufferInkController? = null

    var stylusInProximity: Boolean = false
        private set

    var lastStylusActiveTimeMs: Long = Long.MIN_VALUE
        private set

    var isStylusStrokeActive: Boolean = false
        private set

    var isStylusButtonLatched: Boolean = false
        private set

    // --- Layer 3: camera snap-back state ---
    private var hasCameraSnapshot: Boolean = false
    private var fingerGestureStartTimeMs: Long = Long.MIN_VALUE
    private var cameraSnapshotAtFingerDown: CameraStateDto = CameraStateDto()
    private var fingerGestureMovedCamera: Boolean = false

    // --- Finger gesture tracking (pre-allocated arrays for low GC churn) ---
    private var fingerGestureActive: Boolean = false
    private var fingerDrawActive: Boolean = false
    private var maxFingerCount: Int = 0
    private var gestureExceededTapSlop: Boolean = false
    private var swipeTriggered: Boolean = false
    private var anyPointerCanceled: Boolean = false
    private var lastHoldRepeatMs: Long = Long.MIN_VALUE

    private var activePointerCount: Int = 0
    private val pointerIds = IntArray(MAX_POINTERS)
    private val pointerXs = FloatArray(MAX_POINTERS)
    private val pointerYs = FloatArray(MAX_POINTERS)
    private val pointerDownXs = FloatArray(MAX_POINTERS)
    private val pointerDownYs = FloatArray(MAX_POINTERS)

    // Pre-allocated scratch buffers for Android MotionEvent conversion
    private val tempPointerList = ArrayList<PointerSample>(MAX_POINTERS)

    // Cached previous centroid/span/angle for pinch-zoom-rotate delta computation
    private var prevCentroidX: Float = 0f
    private var prevCentroidY: Float = 0f
    private var prevSpan: Float = 0f
    private var prevAngleRad: Float = 0f
    private var hasPrevTransform: Boolean = false

    // Reusable stylus-only hover/move state
    private var currentStylusX: Float = 0f
    private var currentStylusY: Float = 0f
    private var currentStylusPressure: Float = 0f
    private var currentStylusTiltRad: Float = 0f

    /** View captured from [handleMotionEvent]; enables timer-based 2-finger double-tap debouncing. */
    private var hostView: View? = null
    private var twoTapPendingMs = Long.MIN_VALUE
    private val pendingTwoTapUndo = Runnable {
        if (twoTapPendingMs != Long.MIN_VALUE) {
            twoTapPendingMs = Long.MIN_VALUE
            callback.onUndo()
        }
    }

    /** Clears any debounced two-finger-tap Undo (used before mode resets or programmatic cancels). */
    fun cancelPendingTwoTapUndo() {
        if (twoTapPendingMs == Long.MIN_VALUE) return
        twoTapPendingMs = Long.MIN_VALUE
        hostView?.removeCallbacks(pendingTwoTapUndo)
    }

    /**
     * Thin Android [MotionEvent] adapter calling `view.requestUnbufferedDispatch(event)` on
     * stylus `ACTION_DOWN` and avoiding heap allocations on steady-state hover/move events.
     */
    fun handleMotionEvent(view: View, event: MotionEvent): Boolean {
        hostView = view
        val maskedAction = event.actionMasked
        val actionIndex = event.actionIndex
        val rawToolType = if (actionIndex in 0 until event.pointerCount) {
            event.getToolType(actionIndex)
        } else {
            event.getToolType(0)
        }
        val toolType = mapToolType(rawToolType)
        val eventTimeMs = event.eventTime
        val buttonState = event.buttonState

        if (maskedAction == MotionEvent.ACTION_DOWN && toolType == PointerToolType.STYLUS) {
            view.requestUnbufferedDispatch(event)
        }

        val action = mapAction(maskedAction) ?: return false

        // Zero-allocation fast path for stylus hover events (zero blocking Rust FFI calls).
        if (toolType == PointerToolType.STYLUS &&
            (action == RawInputAction.HOVER_ENTER ||
                action == RawInputAction.HOVER_MOVE ||
                action == RawInputAction.HOVER_EXIT)
        ) {
            val x = event.getX(0)
            val y = event.getY(0)
            val distance = event.getAxisValue(MotionEvent.AXIS_DISTANCE, 0)
            routeStylusHoverFast(action, x, y, distance, buttonState, eventTimeMs)
            return true
        }

        // Zero-allocation fast path for single-pointer stylus strokes.
        if (toolType == PointerToolType.STYLUS && event.pointerCount == 1 &&
            (action == RawInputAction.DOWN ||
                action == RawInputAction.MOVE ||
                action == RawInputAction.UP ||
                action == RawInputAction.CANCEL)
        ) {
            val x = event.getX(0)
            val y = event.getY(0)
            val pressure = clampPressure(event.getAxisValue(MotionEvent.AXIS_PRESSURE, 0))
            val tilt = event.getAxisValue(MotionEvent.AXIS_TILT, 0)
            val isPrimaryButton = (buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY) != 0
            routeStylusMotionFast(action, x, y, pressure, tilt, isPrimaryButton, eventTimeMs, event)
            return true
        }

        val isFlagCanceled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            action == RawInputAction.POINTER_UP &&
            (event.flags and MotionEvent.FLAG_CANCELED) == MotionEvent.FLAG_CANCELED

        // Reuse scratch list when routing multi-touch or fallback events.
        tempPointerList.clear()
        val count = event.pointerCount.coerceAtMost(MAX_POINTERS)
        for (i in 0 until count) {
            tempPointerList.add(
                PointerSample(
                    id = event.getPointerId(i),
                    x = event.getX(i),
                    y = event.getY(i),
                    pressure = clampPressure(event.getAxisValue(MotionEvent.AXIS_PRESSURE, i)),
                    tiltRad = event.getAxisValue(MotionEvent.AXIS_TILT, i),
                    distance = event.getAxisValue(MotionEvent.AXIS_DISTANCE, i),
                    toolType = mapToolType(event.getToolType(i)),
                ),
            )
        }

        val gestureEvent = GestureEvent(
            action = action,
            toolType = toolType,
            pointers = tempPointerList,
            buttonState = buttonState,
            isFlagCanceled = isFlagCanceled,
            eventTimeMs = eventTimeMs,
            actionIndex = actionIndex,
        )
        return routeEvent(gestureEvent)
    }

    /**
     * Pure JVM state-machine entry point for synthetic or adapted [GestureEvent] inputs.
     * Returns `true` if the event was consumed (including intentionally suppressed palm touches).
     */
    fun routeEvent(event: GestureEvent): Boolean {
        val action = event.action
        val primary = if (event.pointers.isNotEmpty()) event.pointers[0] else null

        if (event.toolType == PointerToolType.STYLUS || isStylusEventByPointer(event)) {
            return when (action) {
                RawInputAction.HOVER_ENTER,
                RawInputAction.HOVER_MOVE,
                RawInputAction.HOVER_EXIT,
                -> {
                    if (primary != null) {
                        routeStylusHoverFast(
                            action = action,
                            x = primary.x,
                            y = primary.y,
                            distance = primary.distance,
                            buttonState = event.buttonState,
                            eventTimeMs = event.eventTimeMs,
                        )
                    }
                    true
                }

                RawInputAction.DOWN,
                RawInputAction.MOVE,
                RawInputAction.UP,
                RawInputAction.CANCEL,
                -> {
                    val x = primary?.x ?: currentStylusX
                    val y = primary?.y ?: currentStylusY
                    val pressure = clampPressure(primary?.pressure ?: currentStylusPressure)
                    val tilt = primary?.tiltRad ?: currentStylusTiltRad
                    routeStylusMotionFast(
                        action = action,
                        x = x,
                        y = y,
                        pressure = pressure,
                        tiltRad = tilt,
                        isPrimaryButton = event.isStylusPrimaryDown,
                        eventTimeMs = event.eventTimeMs,
                        rawMotionEvent = null,
                    )
                    true
                }

                RawInputAction.POINTER_DOWN,
                RawInputAction.POINTER_UP,
                -> true
            }
        }

        if (event.toolType == PointerToolType.FINGER) {
            return handleFingerEvent(event)
        }

        return false
    }

    /**
     * Evaluates hold-repeat for stationary 2-finger Undo or 3-finger Redo gestures.
     * Returns `true` if a repeated undo/redo callback was fired.
     */
    fun checkHoldRepeat(currentTimeMs: Long): Boolean {
        if (!fingerGestureActive || fingerDrawActive || gestureExceededTapSlop || swipeTriggered || anyPointerCanceled) {
            return false
        }
        if (activePointerCount != 2 && activePointerCount != 3) {
            return false
        }
        val elapsed = currentTimeMs - fingerGestureStartTimeMs
        if (elapsed < holdRepeatInitialDelayMs) return false
        if (lastHoldRepeatMs != Long.MIN_VALUE && (currentTimeMs - lastHoldRepeatMs) < holdRepeatIntervalMs) {
            return false
        }
        lastHoldRepeatMs = currentTimeMs
        if (activePointerCount == 2) {
            callback.onUndo()
        } else {
            callback.onRedo()
        }
        return true
    }

    /**
     * Layer 1 check: returns true while stylus is hovering/active or within [graceWindowMs]
     * after the last stylus hover exit or lift.
     */
    fun isPalmRejected(eventTimeMs: Long): Boolean {
        if (stylusInProximity || isStylusStrokeActive) return true
        if (lastStylusActiveTimeMs == Long.MIN_VALUE) return false
        val deltaMs = eventTimeMs - lastStylusActiveTimeMs
        return deltaMs in 0L..graceWindowMs
    }

    private fun routeStylusHoverFast(
        action: RawInputAction,
        x: Float,
        y: Float,
        distance: Float,
        buttonState: Int,
        eventTimeMs: Long,
    ) {
        currentStylusX = x
        currentStylusY = y
        lastStylusActiveTimeMs = eventTimeMs

        when (action) {
            RawInputAction.HOVER_ENTER,
            RawInputAction.HOVER_MOVE,
            -> {
                stylusInProximity = true
                val primaryDown = (buttonState and GestureEvent.BUTTON_STYLUS_PRIMARY_BIT) != 0
                val controller = controllers.get(activeMode)
                controller.onHover(x, y, distance, activeTool, modifiers, primaryDown)
                callback.onHoverPreviewUpdate(x, y, activeTool, activeMode, primaryDown)
                frontBufferController?.onHover(
                    x = x,
                    y = y,
                    tool = activeTool,
                    mode = activeMode,
                )
            }

            RawInputAction.HOVER_EXIT -> {
                stylusInProximity = false
                callback.onHoverPreviewClear()
            }

            else -> Unit
        }
    }

    private fun routeStylusMotionFast(
        action: RawInputAction,
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        isPrimaryButton: Boolean,
        eventTimeMs: Long,
        rawMotionEvent: MotionEvent?,
    ) {
        currentStylusX = x
        currentStylusY = y
        currentStylusPressure = pressure
        currentStylusTiltRad = tiltRad
        val controller = controllers.get(activeMode)

        when (action) {
            RawInputAction.DOWN -> {
                // Layer 3: 100 ms camera snap-back forgiveness if an accidental palm touch started right before.
                if (hasCameraSnapshot) {
                    val deltaMs = eventTimeMs - fingerGestureStartTimeMs
                    if (deltaMs in 0L..snapBackWindowMs) {
                        val restored = cameraSnapshotAtFingerDown
                        resetFingerGestureState()
                        hasCameraSnapshot = false
                        if (fingerGestureMovedCamera || callback.getCurrentCamera() != restored) {
                            callback.onCameraSnapBack(restored)
                            callback.onCameraChanged(restored)
                        }
                        fingerGestureMovedCamera = false
                    } else {
                        hasCameraSnapshot = false
                        fingerGestureMovedCamera = false
                    }
                } else if (fingerGestureActive) {
                    // Stylus touchdown cancels any in-progress finger pan even past snap-back window.
                    resetFingerGestureState()
                }

                stylusInProximity = true
                lastStylusActiveTimeMs = eventTimeMs
                isStylusStrokeActive = true
                // Latch BUTTON_STYLUS_PRIMARY on ACTION_DOWN so hover Air Command flicker cannot flip mid-stroke.
                isStylusButtonLatched = isPrimaryButton

                callback.onActiveStrokeStart(activeMode, activeTool, x, y, isStylusButtonLatched)
                controller.onDown(x, y, pressure, tiltRad, activeTool, modifiers, isStylusButtonLatched)
                frontBufferController?.beginStroke(x, y, pressure, activeTool, activeMode)
                if (rawMotionEvent != null) {
                    frontBufferController?.recordMotionEvent(rawMotionEvent)
                }
            }

            RawInputAction.MOVE -> {
                stylusInProximity = true
                lastStylusActiveTimeMs = eventTimeMs
                if (!isStylusStrokeActive) return
                // Intentionally keep isStylusButtonLatched untouched even if button state flickers to 0.
                controller.onMove(x, y, pressure, tiltRad, activeTool, modifiers, isStylusButtonLatched)
                if (rawMotionEvent != null) {
                    frontBufferController?.recordMotionEvent(rawMotionEvent)
                }
                frontBufferController?.appendStrokePoint(x, y, pressure, rawMotionEvent)
            }

            RawInputAction.UP -> {
                lastStylusActiveTimeMs = eventTimeMs
                stylusInProximity = false
                if (!isStylusStrokeActive) return
                val latchedAtUp = isStylusButtonLatched
                controller.onUp(x, y, pressure, tiltRad, activeTool, modifiers, latchedAtUp)
                callback.onStylusCommit(activeMode, activeTool, x, y, pressure, tiltRad, modifiers, latchedAtUp)
                callback.onActiveStrokeEnd(activeMode, activeTool, canceled = false)
                frontBufferController?.commitStroke()
                isStylusStrokeActive = false
                isStylusButtonLatched = false
            }

            RawInputAction.CANCEL -> {
                // Layer 2: OS ACTION_CANCEL aborts active stroke, wipes front buffer, clears side-button latch.
                lastStylusActiveTimeMs = eventTimeMs
                stylusInProximity = false
                if (isStylusStrokeActive) {
                    controller.onCancel()
                    callback.onActiveStrokeEnd(activeMode, activeTool, canceled = true)
                }
                isStylusStrokeActive = false
                isStylusButtonLatched = false
                frontBufferController?.cancel()
                callback.onCancelFrontBuffer()
                callback.onHoverPreviewClear()
            }

            else -> Unit
        }
    }

    private fun handleFingerEvent(event: GestureEvent): Boolean {
        val action = event.action

        // Always allow OS CANCEL to clear stuck finger gestures even during palm rejection.
        if (action == RawInputAction.CANCEL) {
            if (fingerDrawActive) {
                controllers.get(activeMode).onCancel()
                callback.onActiveStrokeEnd(activeMode, activeTool, canceled = true)
                frontBufferController?.cancel()
                callback.onCancelFrontBuffer()
            }
            resetFingerGestureState()
            hasCameraSnapshot = false
            fingerGestureMovedCamera = false
            return true
        }

        // Layer 1: Ignore finger input during stylus proximity / active stroke / 300 ms grace window.
        if (isPalmRejected(event.eventTimeMs)) {
            return true
        }

        when (action) {
            RawInputAction.DOWN -> {
                val p = event.pointers.firstOrNull() ?: return true
                resetFingerGestureState()
                fingerGestureActive = true
                fingerGestureStartTimeMs = event.eventTimeMs
                cameraSnapshotAtFingerDown = callback.getCurrentCamera()
                hasCameraSnapshot = true
                fingerGestureMovedCamera = false
                recordPointerDown(p)
                maxFingerCount = 1

                if (fingerDrawFallback) {
                    fingerDrawActive = true
                    val controller = controllers.get(activeMode)
                    callback.onActiveStrokeStart(activeMode, activeTool, p.x, p.y, stylusButtonLatched = false)
                    controller.onDown(p.x, p.y, p.pressure, p.tiltRad, activeTool, modifiers, stylusButtonLatched = false)
                    frontBufferController?.beginStroke(p.x, p.y, p.pressure, activeTool, activeMode)
                } else {
                    updateTransformSnapshot()
                }
            }

            RawInputAction.POINTER_DOWN -> {
                if (!fingerGestureActive) return true
                val added = if (event.actionIndex in event.pointers.indices) {
                    event.pointers[event.actionIndex]
                } else {
                    event.pointers.lastOrNull()
                }
                if (added != null) {
                    recordPointerDown(added)
                }
                // Sync any other active pointers.
                for (i in event.pointers.indices) {
                    syncPointer(event.pointers[i])
                }
                if (activePointerCount > maxFingerCount) {
                    maxFingerCount = activePointerCount
                }
                // If 2+ fingers touch while fingerDrawFallback was drawing, abort the 1-finger stroke and switch to navigation.
                if (fingerDrawActive && activePointerCount >= 2) {
                    controllers.get(activeMode).onCancel()
                    callback.onActiveStrokeEnd(activeMode, activeTool, canceled = true)
                    frontBufferController?.cancel()
                    callback.onCancelFrontBuffer()
                    fingerDrawActive = false
                }
                updateTransformSnapshot()
            }

            RawInputAction.MOVE -> {
                if (!fingerGestureActive) return true
                for (i in event.pointers.indices) {
                    syncPointer(event.pointers[i])
                }
                if (fingerDrawActive) {
                    val p = event.pointers.firstOrNull() ?: return true
                    controllers.get(activeMode).onMove(
                        p.x, p.y, p.pressure, p.tiltRad, activeTool, modifiers, stylusButtonLatched = false,
                    )
                    frontBufferController?.appendStrokePoint(p.x, p.y, p.pressure, null)
                    return true
                }

                // Track tap slop for multi-finger taps.
                if (!gestureExceededTapSlop) {
                    for (i in 0 until activePointerCount) {
                        val moved = hypot(pointerXs[i] - pointerDownXs[i], pointerYs[i] - pointerDownYs[i])
                        if (moved > multiTapMaxSlopPx) {
                            gestureExceededTapSlop = true
                            break
                        }
                    }
                }

                when (activePointerCount) {
                    1 -> handleOneFingerPan()
                    2 -> handleTwoFingerPinchZoomRotate()
                    3 -> handleThreeFingerSwipe()
                    else -> updateTransformSnapshot()
                }
            }

            RawInputAction.POINTER_UP -> {
                if (!fingerGestureActive) return true
                val upIndex = event.actionIndex.coerceIn(0, (event.pointers.size - 1).coerceAtLeast(0))
                val liftedId = event.pointers.getOrNull(upIndex)?.id

                // Layer 2 (API 33+): FLAG_CANCELED drops ONLY the canceled palm pointer without ruining pinch/zoom.
                if (event.isFlagCanceled) {
                    anyPointerCanceled = true
                    if (liftedId != null) {
                        removePointerById(liftedId)
                    } else if (activePointerCount > 0) {
                        removePointerAt(activePointerCount - 1)
                    }
                    // Recalculate transform anchor for the remaining legitimate pointers cleanly.
                    updateTransformSnapshot()
                    return true
                }

                if (liftedId != null) {
                    removePointerById(liftedId)
                }
                updateTransformSnapshot()
            }

            RawInputAction.UP -> {
                if (!fingerGestureActive) return true
                if (fingerDrawActive) {
                    val p = event.pointers.firstOrNull()
                    val upX = p?.x ?: if (activePointerCount > 0) pointerXs[0] else 0f
                    val upY = p?.y ?: if (activePointerCount > 0) pointerYs[0] else 0f
                    val upPressure = clampPressure(p?.pressure ?: 1f)
                    val upTilt = p?.tiltRad ?: 0f
                    controllers.get(activeMode).onUp(
                        upX, upY, upPressure, upTilt, activeTool, modifiers, stylusButtonLatched = false,
                    )
                    callback.onStylusCommit(
                        activeMode, activeTool, upX, upY, upPressure, upTilt, modifiers, stylusButtonLatched = false,
                    )
                    callback.onActiveStrokeEnd(activeMode, activeTool, canceled = false)
                    frontBufferController?.commitStroke()
                    fingerDrawActive = false
                } else {
                    val durationMs = event.eventTimeMs - fingerGestureStartTimeMs
                    val isTapCandidate = !gestureExceededTapSlop &&
                        !swipeTriggered &&
                        !anyPointerCanceled &&
                        lastHoldRepeatMs == Long.MIN_VALUE &&
                        durationMs in 0L..multiTapMaxDurationMs
                    if (isTapCandidate) {
                        when (maxFingerCount) {
                            2 -> {
                                val view = hostView
                                val isDoubleTap = twoTapPendingMs != Long.MIN_VALUE &&
                                    event.eventTimeMs - twoTapPendingMs <= TWO_TAP_FIT_WINDOW_MS
                                if (isDoubleTap) {
                                    // Second tap of a double: cancel the debounced Undo and Fit instead.
                                    view?.removeCallbacks(pendingTwoTapUndo)
                                    twoTapPendingMs = Long.MIN_VALUE
                                    callback.onFitRequested()
                                } else if (view != null) {
                                    // First tap: defer Undo slightly so a quick second tap can become Fit.
                                    twoTapPendingMs = event.eventTimeMs
                                    view.postDelayed(pendingTwoTapUndo, TWO_TAP_FIT_WINDOW_MS)
                                } else {
                                    twoTapPendingMs = event.eventTimeMs
                                    callback.onUndo()
                                }
                            }
                            3 -> callback.onRedo()
                            4 -> callback.onZenToggle()
                        }
                    }
                }
                // Keep hasCameraSnapshot alive briefly so a quick palm lift followed by stylus touchdown within 100 ms snaps back.
                resetFingerGestureState()
            }

            else -> Unit
        }
        return true
    }

    private fun handleOneFingerPan() {
        if (activePointerCount < 1) return
        val cx = pointerXs[0]
        val cy = pointerYs[0]
        if (!hasPrevTransform) {
            prevCentroidX = cx
            prevCentroidY = cy
            hasPrevTransform = true
            return
        }
        val dx = cx - prevCentroidX
        val dy = cy - prevCentroidY
        prevCentroidX = cx
        prevCentroidY = cy
        if (dx == 0f && dy == 0f) return
        val current = callback.getCurrentCamera()
        val updated = current.copy(panX = current.panX + dx, panY = current.panY + dy)
        fingerGestureMovedCamera = true
        callback.onCameraChanged(updated)
    }

    private fun handleTwoFingerPinchZoomRotate() {
        if (activePointerCount < 2) return
        val x0 = pointerXs[0]
        val y0 = pointerYs[0]
        val x1 = pointerXs[1]
        val y1 = pointerYs[1]
        val cx = (x0 + x1) * 0.5f
        val cy = (y0 + y1) * 0.5f
        val span = hypot(x1 - x0, y1 - y0)
        val angleRad = atan2(y1 - y0, x1 - x0)

        if (!hasPrevTransform || prevSpan <= MIN_SPAN_EPS) {
            prevCentroidX = cx
            prevCentroidY = cy
            prevSpan = span
            prevAngleRad = angleRad
            hasPrevTransform = true
            return
        }

        val panDx = cx - prevCentroidX
        val panDy = cy - prevCentroidY
        val scaleFactor = if (span > MIN_SPAN_EPS) span / prevSpan else 1f
        var deltaAngleDeg = Math.toDegrees((angleRad - prevAngleRad).toDouble()).toFloat()
        if (deltaAngleDeg > 180f) deltaAngleDeg -= 360f
        if (deltaAngleDeg < -180f) deltaAngleDeg += 360f

        prevCentroidX = cx
        prevCentroidY = cy
        prevSpan = span
        prevAngleRad = angleRad

        val current = callback.getCurrentCamera()
        val newZoom = (current.zoom * scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val newRotation = normalizeAngleDeg(current.rotationDeg + deltaAngleDeg)
        val updated = current.copy(
            panX = current.panX + panDx,
            panY = current.panY + panDy,
            zoom = newZoom,
            rotationDeg = newRotation,
        )
        fingerGestureMovedCamera = true
        callback.onCameraChanged(updated)
    }

    private fun handleThreeFingerSwipe() {
        if (swipeTriggered || activePointerCount < 3) return
        var sumStartX = 0f
        var sumStartY = 0f
        var sumCurX = 0f
        var sumCurY = 0f
        for (i in 0 until 3) {
            sumStartX += pointerDownXs[i]
            sumStartY += pointerDownYs[i]
            sumCurX += pointerXs[i]
            sumCurY += pointerYs[i]
        }
        val avgDx = (sumCurX - sumStartX) / 3f
        val avgDy = (sumCurY - sumStartY) / 3f
        if (abs(avgDy) >= swipeMinDistancePx && abs(avgDy) > abs(avgDx)) {
            swipeTriggered = true
            if (avgDy > 0f) {
                callback.onQuickMenu(sumCurX / 3f, sumCurY / 3f)
            } else {
                callback.onCommandPalette()
            }
        }
    }

    private fun recordPointerDown(sample: PointerSample) {
        val existingIdx = findPointerIndex(sample.id)
        if (existingIdx >= 0) {
            pointerXs[existingIdx] = sample.x
            pointerYs[existingIdx] = sample.y
            return
        }
        if (activePointerCount >= MAX_POINTERS) return
        val idx = activePointerCount++
        pointerIds[idx] = sample.id
        pointerXs[idx] = sample.x
        pointerYs[idx] = sample.y
        pointerDownXs[idx] = sample.x
        pointerDownYs[idx] = sample.y
    }

    private fun syncPointer(sample: PointerSample) {
        val idx = findPointerIndex(sample.id)
        if (idx >= 0) {
            pointerXs[idx] = sample.x
            pointerYs[idx] = sample.y
        }
    }

    private fun findPointerIndex(id: Int): Int {
        for (i in 0 until activePointerCount) {
            if (pointerIds[i] == id) return i
        }
        return -1
    }

    private fun removePointerById(id: Int) {
        val idx = findPointerIndex(id)
        if (idx >= 0) removePointerAt(idx)
    }

    private fun removePointerAt(idx: Int) {
        val last = activePointerCount - 1
        for (i in idx until last) {
            pointerIds[i] = pointerIds[i + 1]
            pointerXs[i] = pointerXs[i + 1]
            pointerYs[i] = pointerYs[i + 1]
            pointerDownXs[i] = pointerDownXs[i + 1]
            pointerDownYs[i] = pointerDownYs[i + 1]
        }
        activePointerCount = last.coerceAtLeast(0)
    }

    private fun updateTransformSnapshot() {
        when {
            activePointerCount == 1 -> {
                prevCentroidX = pointerXs[0]
                prevCentroidY = pointerYs[0]
                prevSpan = 0f
                prevAngleRad = 0f
                hasPrevTransform = true
            }

            activePointerCount >= 2 -> {
                prevCentroidX = (pointerXs[0] + pointerXs[1]) * 0.5f
                prevCentroidY = (pointerYs[0] + pointerYs[1]) * 0.5f
                prevSpan = hypot(pointerXs[1] - pointerXs[0], pointerYs[1] - pointerYs[0])
                prevAngleRad = atan2(pointerYs[1] - pointerYs[0], pointerXs[1] - pointerXs[0])
                hasPrevTransform = true
            }

            else -> {
                hasPrevTransform = false
            }
        }
    }

    private fun abortInFlightOnModeSwitch() {
        if (isStylusStrokeActive || fingerDrawActive) {
            controllers.get(activeMode).onCancel()
            callback.onActiveStrokeEnd(activeMode, activeTool, canceled = true)
        }
        isStylusStrokeActive = false
        isStylusButtonLatched = false
        frontBufferController?.cancel()
        callback.onCancelFrontBuffer()
        callback.onHoverPreviewClear()
        resetFingerGestureState()
    }

    private fun resetFingerGestureState() {
        fingerGestureActive = false
        fingerDrawActive = false
        activePointerCount = 0
        maxFingerCount = 0
        gestureExceededTapSlop = false
        swipeTriggered = false
        anyPointerCanceled = false
        lastHoldRepeatMs = Long.MIN_VALUE
        hasPrevTransform = false
    }

    private fun isStylusEventByPointer(event: GestureEvent): Boolean {
        val idx = event.actionIndex
        return if (idx in event.pointers.indices) {
            event.pointers[idx].toolType == PointerToolType.STYLUS
        } else {
            false
        }
    }

    private fun mapAction(maskedAction: Int): RawInputAction? = when (maskedAction) {
        MotionEvent.ACTION_DOWN -> RawInputAction.DOWN
        MotionEvent.ACTION_MOVE -> RawInputAction.MOVE
        MotionEvent.ACTION_UP -> RawInputAction.UP
        MotionEvent.ACTION_CANCEL -> RawInputAction.CANCEL
        MotionEvent.ACTION_POINTER_DOWN -> RawInputAction.POINTER_DOWN
        MotionEvent.ACTION_POINTER_UP -> RawInputAction.POINTER_UP
        MotionEvent.ACTION_HOVER_ENTER -> RawInputAction.HOVER_ENTER
        MotionEvent.ACTION_HOVER_MOVE -> RawInputAction.HOVER_MOVE
        MotionEvent.ACTION_HOVER_EXIT -> RawInputAction.HOVER_EXIT
        else -> null
    }

    private fun mapToolType(toolType: Int): PointerToolType = when (toolType) {
        MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER -> PointerToolType.STYLUS
        MotionEvent.TOOL_TYPE_FINGER -> PointerToolType.FINGER
        MotionEvent.TOOL_TYPE_MOUSE -> PointerToolType.MOUSE
        else -> PointerToolType.UNKNOWN
    }

    private fun clampPressure(pressure: Float): Float =
        if (pressure.isFinite()) pressure.coerceIn(0f, 1f) else 0f

    private fun normalizeAngleDeg(angle: Float): Float {
        var normalized = angle % 360f
        if (normalized > 180f) normalized -= 360f
        if (normalized < -180f) normalized += 360f
        return normalized
    }

    companion object {
        const val PROXIMITY_GRACE_WINDOW_MS: Long = 300L
        const val CAMERA_SNAPBACK_WINDOW_MS: Long = 100L
        const val MULTI_TAP_MAX_DURATION_MS: Long = 260L
        const val MULTI_TAP_MAX_SLOP_PX: Float = 28f
        const val SWIPE_MIN_DISTANCE_PX: Float = 80f
        const val HOLD_REPEAT_INITIAL_DELAY_MS: Long = 450L
        const val HOLD_REPEAT_INTERVAL_MS: Long = 220L
        const val TWO_TAP_FIT_WINDOW_MS: Long = 320L
        const val MIN_ZOOM: Float = 0.1f
        const val MAX_ZOOM: Float = 32f
        private const val MIN_SPAN_EPS: Float = 1e-3f
        private const val MAX_POINTERS: Int = 10
    }
}
