package com.worx.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

object ContextualTips {
    const val TIP_WIDTH_ALT = "tip_width_alt"
    const val TIP_ISOLATION = "tip_isolation"
    const val TIP_CSS_SAFE_FAIL = "tip_css_safe_fail"
    const val TIP_REDLINE_MODE = "tip_redline_mode"
    const val TIP_DEX_KEYS = "tip_dex_keys"
    const val TIP_MCP_BATCH = "tip_mcp_batch"
    const val TIP_UNDO_GESTURE = "tip_undo_gesture"

    /**
     * Formats a 1-line contextual tip, swapping touch gesture strings (`2-finger tap`) for
     * concise keyboard shortcuts (`Ctrl+Z`) when a hardware keyboard / Samsung DeX is attached.
     */
    fun formatTipText(tipKey: String, hardwareKeyboardConnected: Boolean): String {
        val raw = when (tipKey) {
            TIP_WIDTH_ALT -> "Hold Alt on the thumb puck to flare just one side of the stroke."
            TIP_ISOLATION -> "Isolation Mode active — tap outside or press Esc to exit."
            TIP_CSS_SAFE_FAIL -> "Syntax error paused updates — your last valid canvas is still safe."
            TIP_REDLINE_MODE -> "Switch to Redline (R) to circle artifacts and generate numbered pins."
            TIP_DEX_KEYS -> "DeX keyboard detected — touch tips switched to shortcuts (Ctrl+Z, V/A/P/W)."
            TIP_MCP_BATCH -> "OpenCode edited your sheet as one Undo step — tap Inspect Diff or Undo."
            TIP_UNDO_GESTURE -> "Use 2-finger tap to undo your last canvas action."
            else -> return ""
        }
        return applyDexReplacements(raw, hardwareKeyboardConnected)
    }

    fun applyDexReplacements(text: String, hardwareKeyboardConnected: Boolean): String {
        if (!hardwareKeyboardConnected) return text
        return text
            .replace("2-finger tap", "Ctrl+Z")
            .replace("Hold Alt on the thumb puck", "Hold Alt")
            .replace("tap outside or press Esc", "press Esc")
            .replace("tap Inspect Diff or Undo", "click Inspect Diff or press Ctrl+Z")
    }
}

/**
 * Non-modal 1-line contextual tip host with `Got it` and `Disable tips` controls.
 */
@Composable
fun ContextualTipHost(
    activeTipKey: String?,
    tipsEnabled: Boolean,
    seenTips: Set<String>,
    hardwareKeyboardConnected: Boolean,
    onDismissTip: (String) -> Unit,
    onDisableTips: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!tipsEnabled || activeTipKey == null || activeTipKey in seenTips) {
        return
    }
    val message = ContextualTips.formatTipText(activeTipKey, hardwareKeyboardConnected)
    if (message.isEmpty()) return

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Contextual Tip: $message" },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        tonalElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { onDismissTip(activeTipKey) }) {
                Text("Got it")
            }
            TextButton(onClick = onDisableTips) {
                Text("Disable tips")
            }
        }
    }
}
