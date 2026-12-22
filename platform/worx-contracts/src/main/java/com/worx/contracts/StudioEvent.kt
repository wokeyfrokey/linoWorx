package com.worx.contracts

/**
 * Real engine and shell events observed by Onboarding Playground quests, DevTools, and contextual tips.
 */
sealed interface StudioEvent {
    data class CameraChanged(val camera: CameraStateDto) : StudioEvent
    data class ModeSwitched(val from: StudioMode, val to: StudioMode) : StudioEvent
    data class WidthStopCommitted(val nodeId: Long, val stop: WidthStopDto) : StudioEvent
    data class LayoutTokenSnapped(val nodeId: Long, val tokenName: String, val valuePx: Float) : StudioEvent
    data class CssAppliedValid(val revision: Long) : StudioEvent
    data class CssSyntaxError(val diagnostics: List<CssDiagnosticDto>) : StudioEvent
    data class UndoExecuted(val label: String?) : StudioEvent
    data class RedoExecuted(val label: String?) : StudioEvent
    data class AnnotationAdded(val nodeId: Long, val pinNumber: Int) : StudioEvent
    data class IsolationEntered(val nodeId: Long) : StudioEvent
    data object IsolationExited : StudioEvent
    data class ScreenshotImported(val widthPx: Int, val heightPx: Int) : StudioEvent
    data class IconPackIngested(val packId: String, val count: Int) : StudioEvent
    data class McpBatchApplied(val revision: Long, val summary: String) : StudioEvent
    data class McpConflictDetected(val expectedRev: Long, val currentRev: Long) : StudioEvent
    data class EngineErrorRecorded(val error: EngineErrorDto) : StudioEvent
}
