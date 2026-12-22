package com.worx.contracts

/**
 * Five focused LinoWorx workspace lenses over one shared Rust scene graph.
 */
enum class StudioMode {
    VECTOR,
    LAYOUT,
    CODE,
    AUDIT,
    EXPORT,
}

enum class ToolId {
    SELECT,
    NODE,
    PEN,
    WIDTH_SPLINE,
    SHAPE,
    FRAME,
    TEXT,
    COMPONENT_SLOT,
    PICK_ELEMENT,
    MEASURE,
    REDLINE,
    PIN_NOTE,
    SLICE,
}

enum class InspectorSection {
    VECTOR_GEOMETRY,
    WIDTH_PROFILE,
    BOOLEANS,
    CSS_CLASS_CHIP,
    TAFFY_BOX_MODEL,
    SIZING,
    APPEARANCE,
    TEXT_STYLE,
    CSS_INHERITANCE,
    TOKEN_SWATCHES,
    UNDERLAY_CONTROLS,
    REDLINE_LIST,
    DIFF_DELTAS,
    SLICE_PRESETS,
    BUNDLE_EXPORT,
}

data class ModeSpec(
    val mode: StudioMode,
    val label: String,
    val shortcutKey: Char,
    val tools: List<ToolId>,
    val defaultTool: ToolId,
    val inspectorSections: List<InspectorSection>,
    val allowsCanvasDrag: Boolean,
    val autoDockCssEditor: Boolean = false,
)

object HitMask {
    const val NODES: Int = 1 shl 0
    const val PATH_BODIES: Int = 1 shl 1
    const val ANCHORS: Int = 1 shl 2
    const val LAYOUT_HANDLES: Int = 1 shl 3
    const val ANNOTATIONS: Int = 1 shl 4
    const val SLICES: Int = 1 shl 5
}

val ModeRegistry: Map<StudioMode, ModeSpec> = mapOf(
    StudioMode.VECTOR to ModeSpec(
        mode = StudioMode.VECTOR,
        label = "Vector",
        shortcutKey = '1',
        tools = listOf(ToolId.SELECT, ToolId.NODE, ToolId.PEN, ToolId.WIDTH_SPLINE, ToolId.SHAPE),
        defaultTool = ToolId.SELECT,
        inspectorSections = listOf(
            InspectorSection.VECTOR_GEOMETRY,
            InspectorSection.WIDTH_PROFILE,
            InspectorSection.BOOLEANS,
            InspectorSection.APPEARANCE,
        ),
        allowsCanvasDrag = true,
    ),
    StudioMode.LAYOUT to ModeSpec(
        mode = StudioMode.LAYOUT,
        label = "Layout",
        shortcutKey = '2',
        tools = listOf(ToolId.SELECT, ToolId.FRAME, ToolId.TEXT, ToolId.COMPONENT_SLOT),
        defaultTool = ToolId.SELECT,
        inspectorSections = listOf(
            InspectorSection.CSS_CLASS_CHIP,
            InspectorSection.TAFFY_BOX_MODEL,
            InspectorSection.SIZING,
            InspectorSection.APPEARANCE,
            InspectorSection.TEXT_STYLE,
        ),
        allowsCanvasDrag = true,
    ),
    StudioMode.CODE to ModeSpec(
        mode = StudioMode.CODE,
        label = "Code",
        shortcutKey = '3',
        tools = listOf(ToolId.SELECT, ToolId.PICK_ELEMENT, ToolId.TEXT, ToolId.FRAME),
        defaultTool = ToolId.PICK_ELEMENT,
        inspectorSections = listOf(
            InspectorSection.CSS_INHERITANCE,
            InspectorSection.TOKEN_SWATCHES,
        ),
        allowsCanvasDrag = false,
        autoDockCssEditor = true,
    ),
    StudioMode.AUDIT to ModeSpec(
        mode = StudioMode.AUDIT,
        label = "Audit",
        shortcutKey = '4',
        tools = listOf(ToolId.SELECT, ToolId.MEASURE, ToolId.REDLINE, ToolId.PIN_NOTE),
        defaultTool = ToolId.REDLINE,
        inspectorSections = listOf(
            InspectorSection.UNDERLAY_CONTROLS,
            InspectorSection.REDLINE_LIST,
            InspectorSection.DIFF_DELTAS,
        ),
        allowsCanvasDrag = false,
    ),
    StudioMode.EXPORT to ModeSpec(
        mode = StudioMode.EXPORT,
        label = "Export",
        shortcutKey = '5',
        tools = listOf(ToolId.SLICE, ToolId.SELECT),
        defaultTool = ToolId.SLICE,
        inspectorSections = listOf(
            InspectorSection.SLICE_PRESETS,
            InspectorSection.BUNDLE_EXPORT,
        ),
        allowsCanvasDrag = false,
    ),
)
