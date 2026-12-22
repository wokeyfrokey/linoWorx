package com.worx.input

import android.view.KeyEvent
import com.worx.contracts.StudioMode
import com.worx.contracts.ToolId

/**
 * Pure JVM descriptor of a physical keyboard shortcut event.
 */
data class KeyShortcutEvent(
    val keyChar: Char = '\u0000',
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
    val isEscape: Boolean = false,
    val isF5: Boolean = false,
)

/**
 * Semantic action emitted by [DexShortcutRouter].
 */
sealed interface ShortcutCommand {
    data class SwitchMode(val mode: StudioMode) : ShortcutCommand
    data class SelectTool(val tool: ToolId, val targetMode: StudioMode? = null) : ShortcutCommand
    data object Group : ShortcutCommand
    data object Duplicate : ShortcutCommand
    data object Undo : ShortcutCommand
    data object Redo : ShortcutCommand
    data object ExportBundle : ShortcutCommand
    data object OpenCommandPalette : ShortcutCommand
    data object TogglePresentStrip : ShortcutCommand
    data object Escape : ShortcutCommand
}

/**
 * Maps Samsung DeX / physical keyboard shortcuts to studio commands.
 * Strictly returns `null` whenever [isEditorFocused] is `true` so typing inside
 * `sora-editor` never hijacks keys.
 */
class DexShortcutRouter {

    /**
     * Pure JVM shortcut resolver.
     */
    fun route(event: KeyShortcutEvent, isEditorFocused: Boolean): ShortcutCommand? {
        if (isEditorFocused) return null

        if (event.isEscape) return ShortcutCommand.Escape
        if (event.isF5) return ShortcutCommand.TogglePresentStrip

        val upper = event.keyChar.uppercaseChar()

        if (event.ctrl && !event.alt) {
            return when {
                upper == 'G' && !event.shift -> ShortcutCommand.Group
                upper == 'D' && !event.shift -> ShortcutCommand.Duplicate
                upper == 'Z' && event.shift -> ShortcutCommand.Redo
                upper == 'Z' && !event.shift -> ShortcutCommand.Undo
                upper == 'E' && !event.shift -> ShortcutCommand.ExportBundle
                upper == 'K' && !event.shift -> ShortcutCommand.OpenCommandPalette
                else -> null
            }
        }

        if (event.ctrl || event.alt) return null

        return when (upper) {
            '1' -> ShortcutCommand.SwitchMode(StudioMode.VECTOR)
            '2' -> ShortcutCommand.SwitchMode(StudioMode.LAYOUT)
            '3' -> ShortcutCommand.SwitchMode(StudioMode.CODE)
            '4' -> ShortcutCommand.SwitchMode(StudioMode.AUDIT)
            '5' -> ShortcutCommand.SwitchMode(StudioMode.EXPORT)

            'V' -> ShortcutCommand.SelectTool(ToolId.SELECT, targetMode = null)
            'A' -> ShortcutCommand.SelectTool(ToolId.NODE, targetMode = StudioMode.VECTOR)
            'P' -> ShortcutCommand.SelectTool(ToolId.PEN, targetMode = StudioMode.VECTOR)
            'W' -> ShortcutCommand.SelectTool(ToolId.WIDTH_SPLINE, targetMode = StudioMode.VECTOR)
            'T' -> ShortcutCommand.SelectTool(ToolId.TEXT, targetMode = StudioMode.LAYOUT)
            'F' -> ShortcutCommand.SelectTool(ToolId.FRAME, targetMode = StudioMode.LAYOUT)
            'M' -> ShortcutCommand.SelectTool(ToolId.MEASURE, targetMode = StudioMode.AUDIT)
            'R' -> ShortcutCommand.SelectTool(ToolId.REDLINE, targetMode = StudioMode.AUDIT)
            else -> null
        }
    }

    /**
     * Thin Android [KeyEvent] adapter handling `ACTION_DOWN` presses only.
     */
    fun handleKeyEvent(event: KeyEvent, isEditorFocused: Boolean): ShortcutCommand? {
        if (event.action != KeyEvent.ACTION_DOWN) return null
        if (isEditorFocused) return null

        val mappedChar = when (event.keyCode) {
            KeyEvent.KEYCODE_1 -> '1'
            KeyEvent.KEYCODE_2 -> '2'
            KeyEvent.KEYCODE_3 -> '3'
            KeyEvent.KEYCODE_4 -> '4'
            KeyEvent.KEYCODE_5 -> '5'
            KeyEvent.KEYCODE_V -> 'V'
            KeyEvent.KEYCODE_A -> 'A'
            KeyEvent.KEYCODE_P -> 'P'
            KeyEvent.KEYCODE_W -> 'W'
            KeyEvent.KEYCODE_T -> 'T'
            KeyEvent.KEYCODE_F -> 'F'
            KeyEvent.KEYCODE_M -> 'M'
            KeyEvent.KEYCODE_R -> 'R'
            KeyEvent.KEYCODE_G -> 'G'
            KeyEvent.KEYCODE_D -> 'D'
            KeyEvent.KEYCODE_Z -> 'Z'
            KeyEvent.KEYCODE_E -> 'E'
            KeyEvent.KEYCODE_K -> 'K'
            else -> event.unicodeChar.toChar()
        }

        val shortcutEvent = KeyShortcutEvent(
            keyChar = mappedChar,
            ctrl = event.isCtrlPressed,
            shift = event.isShiftPressed,
            alt = event.isAltPressed,
            isEscape = event.keyCode == KeyEvent.KEYCODE_ESCAPE,
            isF5 = event.keyCode == KeyEvent.KEYCODE_F5,
        )
        return route(shortcutEvent, isEditorFocused = false)
    }
}
