package com.worx.input

import com.worx.contracts.ModeRegistry
import com.worx.contracts.StudioMode
import com.worx.contracts.ToolId
import java.util.EnumMap

/**
 * Lightweight per-mode strategy receiving routed stylus (or fallback finger-draw) events.
 * Implementations avoid blocking Rust FFI calls on [onHover] and [onMove].
 */
interface ToolController {
    val mode: StudioMode
    val secondaryButtonAction: StylusButtonAction

    fun onHover(
        x: Float,
        y: Float,
        distance: Float,
        tool: ToolId,
        modifiers: ModifierState,
        stylusButtonDown: Boolean,
    )

    fun onDown(
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        tool: ToolId,
        modifiers: ModifierState,
        stylusButtonLatched: Boolean,
    )

    fun onMove(
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        tool: ToolId,
        modifiers: ModifierState,
        stylusButtonLatched: Boolean,
    )

    fun onUp(
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        tool: ToolId,
        modifiers: ModifierState,
        stylusButtonLatched: Boolean,
    )

    fun onCancel()
}

/**
 * Optional low-allocation listener notified of controller state transitions.
 */
interface ToolControllerListener {
    fun onHover(
        mode: StudioMode,
        tool: ToolId,
        x: Float,
        y: Float,
        distance: Float,
        stylusButtonDown: Boolean,
    ) {}

    fun onDown(
        mode: StudioMode,
        tool: ToolId,
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        stylusButtonLatched: Boolean,
    ) {}

    fun onMove(
        mode: StudioMode,
        tool: ToolId,
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        stylusButtonLatched: Boolean,
    ) {}

    fun onUp(
        mode: StudioMode,
        tool: ToolId,
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        stylusButtonLatched: Boolean,
    ) {}

    fun onCancel(mode: StudioMode) {}
}

/**
 * Shared lightweight base controller storing primitive stroke state with zero allocations
 * during hover and move events.
 */
abstract class BaseToolController(
    final override val mode: StudioMode,
    private val listener: ToolControllerListener? = null,
) : ToolController {

    final override val secondaryButtonAction: StylusButtonAction = StylusButtonAction.forMode(mode)

    val allowsCanvasDragByDefault: Boolean
        get() = ModeRegistry[mode]?.allowsCanvasDrag ?: false

    var isStrokeActive: Boolean = false
        protected set
    var activeTool: ToolId = ModeRegistry[mode]?.defaultTool ?: ToolId.SELECT
        protected set
    var downX: Float = 0f
        protected set
    var downY: Float = 0f
        protected set
    var lastX: Float = 0f
        protected set
    var lastY: Float = 0f
        protected set
    var lastPressure: Float = 0f
        protected set
    var lastTiltRad: Float = 0f
        protected set
    var lastHoverDistance: Float = 0f
        protected set
    var latchedStylusButton: Boolean = false
        protected set
    var completedStrokeCount: Int = 0
        protected set
    var canceledStrokeCount: Int = 0
        protected set

    override fun onHover(
        x: Float,
        y: Float,
        distance: Float,
        tool: ToolId,
        modifiers: ModifierState,
        stylusButtonDown: Boolean,
    ) {
        activeTool = tool
        lastX = x
        lastY = y
        lastHoverDistance = distance
        listener?.onHover(mode, tool, x, y, distance, stylusButtonDown)
    }

    override fun onDown(
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        tool: ToolId,
        modifiers: ModifierState,
        stylusButtonLatched: Boolean,
    ) {
        isStrokeActive = true
        activeTool = tool
        downX = x
        downY = y
        lastX = x
        lastY = y
        lastPressure = pressure
        lastTiltRad = tiltRad
        latchedStylusButton = stylusButtonLatched
        listener?.onDown(mode, tool, x, y, pressure, tiltRad, stylusButtonLatched)
    }

    override fun onMove(
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        tool: ToolId,
        modifiers: ModifierState,
        stylusButtonLatched: Boolean,
    ) {
        if (!isStrokeActive) return
        lastX = x
        lastY = y
        lastPressure = pressure
        lastTiltRad = tiltRad
        listener?.onMove(mode, tool, x, y, pressure, tiltRad, stylusButtonLatched)
    }

    override fun onUp(
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        tool: ToolId,
        modifiers: ModifierState,
        stylusButtonLatched: Boolean,
    ) {
        if (!isStrokeActive) return
        lastX = x
        lastY = y
        lastPressure = pressure
        lastTiltRad = tiltRad
        isStrokeActive = false
        latchedStylusButton = false
        completedStrokeCount += 1
        listener?.onUp(mode, tool, x, y, pressure, tiltRad, stylusButtonLatched)
    }

    override fun onCancel() {
        if (isStrokeActive) {
            canceledStrokeCount += 1
        }
        isStrokeActive = false
        latchedStylusButton = false
        listener?.onCancel(mode)
    }
}

/** Handles Vector mode interactions (`SELECT`, `NODE`, `PEN`, `WIDTH_SPLINE`, `SHAPE`). */
class VectorToolController(
    listener: ToolControllerListener? = null,
) : BaseToolController(StudioMode.VECTOR, listener)

/** Handles Layout mode interactions (`SELECT`, `FRAME`, `TEXT`, `COMPONENT_SLOT`). */
class LayoutToolController(
    listener: ToolControllerListener? = null,
) : BaseToolController(StudioMode.LAYOUT, listener)

/**
 * Handles Code / CSS mode interactions (`SELECT`, `PICK_ELEMENT`, `TEXT`, `FRAME`).
 * Direct canvas drag is locked by default (`allowsCanvasDrag == false`) to prevent
 * accidental 2 px nudges when tapping elements to inspect CSS rules.
 */
class CodeToolController(
    listener: ToolControllerListener? = null,
    var unlockDrag: Boolean = false,
) : BaseToolController(StudioMode.CODE, listener) {

    override fun onMove(
        x: Float,
        y: Float,
        pressure: Float,
        tiltRad: Float,
        tool: ToolId,
        modifiers: ModifierState,
        stylusButtonLatched: Boolean,
    ) {
        if (!unlockDrag && !allowsCanvasDragByDefault) {
            // Track position silently without committing drag mutations.
            lastX = x
            lastY = y
            lastPressure = pressure
            lastTiltRad = tiltRad
            return
        }
        super.onMove(x, y, pressure, tiltRad, tool, modifiers, stylusButtonLatched)
    }
}

/** Handles Audit mode interactions (`SELECT`, `MEASURE`, `REDLINE`, `PIN_NOTE`). */
class AuditToolController(
    listener: ToolControllerListener? = null,
) : BaseToolController(StudioMode.AUDIT, listener)

/** Handles Export mode interactions (`SLICE`, `SELECT`). Scene artwork stays read-only. */
class ExportToolController(
    listener: ToolControllerListener? = null,
) : BaseToolController(StudioMode.EXPORT, listener)

/**
 * Declarative registry mapping each [StudioMode] to its dedicated [ToolController].
 */
class ToolControllerRegistry(
    controllers: List<ToolController> = listOf(
        VectorToolController(),
        LayoutToolController(),
        CodeToolController(),
        AuditToolController(),
        ExportToolController(),
    ),
) {
    private val map = EnumMap<StudioMode, ToolController>(StudioMode::class.java)

    init {
        for (controller in controllers) {
            map[controller.mode] = controller
        }
    }

    fun get(mode: StudioMode): ToolController =
        map[mode] ?: error("No ToolController registered for mode $mode")

    fun cancelAll() {
        for (controller in map.values) {
            controller.onCancel()
        }
    }
}
