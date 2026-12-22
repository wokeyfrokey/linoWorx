package com.worx.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Single action item rendered in [CssSymbolBar].
 *
 * [cursorOffset] specifies how many characters backward from the end of [insertText]
 * to place the caret after insertion (e.g., `-1` places caret inside `var(--|)`).
 */
data class CssSymbolAction(
    val label: String,
    val insertText: String,
    val cursorOffset: Int = 0,
    val isSnippet: Boolean = false,
)

/**
 * Expands short CSS editor snippet triggers into full property or token lines.
 */
fun expandSnippet(trigger: String): String? =
    when (trigger.trim()) {
        "tok" -> "--token-name: value;"
        "fx" -> "display: flex; flex-direction: row; gap: var(--space-md);"
        else -> null
    }

/**
 * Default CSS symbol, unit, and snippet buttons tailored for tablet touch & S-Pen input.
 */
val DefaultCssSymbols: List<CssSymbolAction> = listOf(
    CssSymbolAction(label = "--", insertText = "--"),
    CssSymbolAction(label = ": ", insertText = ": "),
    CssSymbolAction(label = ";", insertText = ";"),
    CssSymbolAction(label = "{ }", insertText = "{ }", cursorOffset = -2),
    CssSymbolAction(label = "var(--)", insertText = "var(--)", cursorOffset = -1),
    CssSymbolAction(label = "calc()", insertText = "calc()", cursorOffset = -1),
    CssSymbolAction(label = "#", insertText = "#"),
    CssSymbolAction(label = ".", insertText = "."),
    CssSymbolAction(label = "px", insertText = "px"),
    CssSymbolAction(label = "dp", insertText = "dp"),
    CssSymbolAction(label = "%", insertText = "%"),
    CssSymbolAction(label = "flex", insertText = "flex"),
    CssSymbolAction(label = "grid", insertText = "grid"),
    CssSymbolAction(label = "tok", insertText = "tok", isSnippet = true),
    CssSymbolAction(label = "fx", insertText = "fx", isSnippet = true),
)

/**
 * Touch-friendly CSS accessory bar docked above the soft keyboard or bottom editor edge.
 * Provides single-tap access to high-friction CSS symbols, units, snippet triggers,
 * cursor arrows, and undo/redo actions.
 */
@Composable
fun CssSymbolBar(
    onInsertText: (text: String, cursorOffset: Int) -> Unit,
    onMoveCursor: (delta: Int) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    modifier: Modifier = Modifier,
    symbols: List<CssSymbolAction> = DefaultCssSymbols,
    onSnippetExpand: (trigger: String) -> Unit = { trigger ->
        expandSnippet(trigger)?.let { onInsertText(it, 0) }
    },
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp,
    ) {
        androidx.compose.foundation.layout.Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                symbols.forEach { action ->
                    SymbolBarChip(
                        label = action.label,
                        isEmphasized = action.isSnippet,
                        onClick = {
                            if (action.isSnippet) {
                                onSnippetExpand(action.insertText)
                            } else {
                                onInsertText(action.insertText, action.cursorOffset)
                            }
                        },
                    )
                }
                SymbolBarChip(
                    label = "◀",
                    onClick = { onMoveCursor(-1) },
                )
                SymbolBarChip(
                    label = "▶",
                    onClick = { onMoveCursor(1) },
                )
                SymbolBarChip(
                    label = "Undo",
                    onClick = onUndo,
                )
                SymbolBarChip(
                    label = "Redo",
                    onClick = onRedo,
                )
            }
        }
    }
}

@Composable
private fun SymbolBarChip(
    label: String,
    onClick: () -> Unit,
    isEmphasized: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isEmphasized) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        },
        tonalElevation = if (isEmphasized) 1.dp else 0.dp,
    ) {
        TextButton(
            onClick = onClick,
            modifier = Modifier.heightIn(min = 38.dp),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(
                text = label,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                fontWeight = if (isEmphasized) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isEmphasized) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
            )
        }
    }
}
