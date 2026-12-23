package com.worx.input

import com.worx.contracts.CameraStateDto
import com.worx.contracts.StudioMode
import com.worx.contracts.ToolId

/**
 * Pure JVM representation of an Android `MotionEvent` action so gesture routing
 * can be unit-tested without Robolectric or device hardware.
 */
enum class RawInputAction {
    DOWN,
    MOVE,
    UP,
    CANCEL,
    POINTER_DOWN,
    POINTER_UP,
    HOVER_ENTER,
    HOVER_MOVE,
    HOVER_EXIT,
}

/**
 * Vendor-neutral pointer tool classifications mapped from `MotionEvent.getToolType()`.
 */
enum class PointerToolType {
    STYLUS,
    FINGER,
    MOUSE,
    UNKNOWN,
}

/**
 * Handedness preference used to mirror thumb-side controls and anti-occlusion loupe offsets.
 */
enum class Handedness {
    RIGHT,
    LEFT,
}

/**
 * Immutable snapshot of one pointer in a gesture event.
 */
data class PointerSample(
    val id: Int,
    val x: Float,
    val y: Float,
    val pressure: Float = 1f,
    val tiltRad: Float = 0f,
    val distance: Float = 0f,
    val toolType: PointerToolType = PointerToolType.UNKNOWN,
)

/**
 * Pure JVM snapshot of an input event delivered to [InputGestureRouter.routeEvent].
 */
data class GestureEvent(
    val action: RawInputAction,
    val toolType: PointerToolType,
    val pointers: List<PointerSample>,
    val buttonState: Int = 0,
    val isFlagCanceled: Boolean = false,
    val eventTimeMs: Long = 0L,
    val actionIndex: Int = 0,
) {
    /** True when Android's `BUTTON_STYLUS_PRIMARY` bit is set in [buttonState]. */
    val isStylusPrimaryDown: Boolean
        get() = (buttonState and BUTTON_STYLUS_PRIMARY_BIT) != 0

    /** True when Android's `BUTTON_STYLUS_SECONDARY` bit is set in [buttonState]. */
    val isStylusSecondaryDown: Boolean
        get() = (buttonState and BUTTON_STYLUS_SECONDARY_BIT) != 0

    companion object {
        /** Matches `android.view.MotionEvent.BUTTON_STYLUS_PRIMARY` without Android imports. */
        const val BUTTON_STYLUS_PRIMARY_BIT: Int = 1 shl 5

        /** Matches `android.view.MotionEvent.BUTTON_STYLUS_SECONDARY` without Android imports. */
        const val BUTTON_STYLUS_SECONDARY_BIT: Int = 1 shl 6
    }
}

/**
 * State of the thumb-edge [ModifierPuck] (`Shift`, `Alt`, `No-Snap`).
 * Each modifier supports both momentary press-and-hold and double-tap lock.
 */
data class ModifierState(
    val shift: Boolean = false,
    val alt: Boolean = false,
    val noSnap: Boolean = false,
    val shiftLocked: Boolean = false,
    val altLocked: Boolean = false,
    val noSnapLocked: Boolean = false,
) {
    val isShiftActive: Boolean get() = shift || shiftLocked
    val isAltActive: Boolean get() = alt || altLocked
    val isNoSnapActive: Boolean get() = noSnap || noSnapLocked
    val hasAnyActive: Boolean get() = isShiftActive || isAltActive || isNoSnapActive

    companion object {
        val NONE = ModifierState()
    }
}

/**
 * Mode-aware semantic action bound to the latched `BUTTON_STYLUS_PRIMARY` side button.
 */
enum class StylusButtonAction {
    NONE,
    BREAK_HANDLE_OR_ASYMMETRIC_WIDTH,
    DUPLICATE_OR_SINGLE_CORNER,
    JUMP_TO_CSS_BLOCK,
    ERASER_REDLINE,
    SNAP_SLICE_TO_BOUNDS;

    companion object {
        fun forMode(mode: StudioMode): StylusButtonAction = when (mode) {
            StudioMode.VECTOR -> BREAK_HANDLE_OR_ASYMMETRIC_WIDTH
            StudioMode.LAYOUT -> DUPLICATE_OR_SINGLE_CORNER
            StudioMode.CODE -> JUMP_TO_CSS_BLOCK
            StudioMode.AUDIT -> ERASER_REDLINE
            StudioMode.EXPORT -> SNAP_SLICE_TO_BOUNDS
        }
    }
}

/**
 * Output callbacks emitted by [InputGestureRouter] to the host shell and canvas renderer.
 * All methods default to no-ops so callers and tests only override what they need.
 */
interface InputActionCallback {
    fun getCurrentCamera(): CameraStateDto = CameraStateDto()
    fun onCameraChanged(camera: CameraStateDto) {}
    fun onCameraSnapBack(restoredCamera: CameraStateDto) {}
    fun onUndo() {}
    fun onRedo() {}
    /** 2-finger double-tap: reframe/fly the camera back to the artboard. */
    fun onFitRequested() {}
    fun onQuickMenu(x: Float, y: Float) {}
    fun onCommandPalette() {}
    fun onZenToggle() {}
    fun onActiveStrokeStart(
        mode: StudioMode,
        tool: ToolId,
        x: Float,
        y: Float,
        stylusButtonLatched: Boolean,
    ) {}
    fun onActiveStrokeEnd(
        mode: StudioMode,
        tool: ToolId,
        canceled: Boolean,
    ) {}
    fun onHoverPreviewUpdate(
        x: Float,
        y: Float,
        tool: ToolId,
        mode: StudioMode,
        stylusButtonDown: Boolean,
    ) {}
    fun onHoverPreviewClear() {}
    fun onCancelFrontBuffer() {}
    fun onStylusCommit(
        mode: StudioMode,
        tool: ToolId,
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        modifiers: ModifierState,
        stylusButtonLatched: Boolean,
    ) {}
}
