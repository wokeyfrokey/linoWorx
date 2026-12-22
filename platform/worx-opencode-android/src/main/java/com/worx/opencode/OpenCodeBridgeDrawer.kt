package com.worx.opencode

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.worx.contracts.BridgeConnectionStatus

val DEFAULT_TARGET_STACKS = listOf("compose", "qml", "godot", "web")

data class McpReviewBannerState(
    val summary: String,
    val revision: Long,
    val diffJson: String? = null,
)

/**
 * OpenCode Bridge drawer (`Ctrl+E`) displaying connection status, target stack selector,
 * diff preview, `handoff_prompt.md` preview, export action, and non-blocking MCP review banner.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OpenCodeBridgeDrawer(
    connectionStatus: BridgeConnectionStatus,
    currentRevision: Long,
    selectedStack: String,
    diffPreview: String,
    handoffPromptPreview: String,
    versionLabel: String = "worx-bridge v1",
    reviewBanner: McpReviewBannerState? = null,
    onStackSelected: (String) -> Unit,
    onExportBundle: () -> Unit,
    onInspectDiff: () -> Unit,
    onUndoMcpBatch: () -> Unit,
    onOpenDevTools: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "OpenCode Bridge Drawer" },
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "OpenCode Bridge (Ctrl+E)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = versionLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .combinedClickable(
                                onClick = {},
                                onLongClick = onOpenDevTools,
                            )
                            .semantics {
                                contentDescription = "Bridge version badge. Long press for DevTools"
                            },
                    )
                }
                ConnectionBadge(status = connectionStatus, revision = currentRevision)
            }

            if (reviewBanner != null) {
                McpReviewBanner(
                    banner = reviewBanner,
                    onInspectDiff = onInspectDiff,
                    onUndo = onUndoMcpBatch,
                )
            }

            Text(
                text = "Target Stack",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DEFAULT_TARGET_STACKS.forEach { stack ->
                    FilterChip(
                        selected = selectedStack == stack,
                        onClick = { onStackSelected(stack) },
                        label = { Text(stack) },
                    )
                }
            }

            PreviewCard(
                title = "diff.json Preview",
                body = diffPreview.ifBlank { "No pending deltas." },
            )

            PreviewCard(
                title = "handoff_prompt.md Preview",
                body = handoffPromptPreview.ifBlank { "Export a bundle to generate handoff prompt." },
            )

            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onExportBundle,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Export Handoff Bundle (Ctrl+E)")
            }
        }
    }
}

@Composable
private fun ConnectionBadge(status: BridgeConnectionStatus, revision: Long) {
    val (label, tint) = when (status) {
        BridgeConnectionStatus.CONNECTED_ADB -> "MCP ADB · rev $revision" to Color(0xFF1B8A5A)
        BridgeConnectionStatus.CONNECTED_LAN -> "MCP LAN · rev $revision" to Color(0xFF1565C0)
        BridgeConnectionStatus.CONNECTING -> "Connecting…" to Color(0xFFB26A00)
        BridgeConnectionStatus.ERROR -> "Bridge Error" to Color(0xFFB3261E)
        BridgeConnectionStatus.OFFLINE -> "Offline · rev $revision" to Color(0xFF5F6368)
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = tint.copy(alpha = 0.16f),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun McpReviewBanner(
    banner: McpReviewBannerState,
    onInspectDiff: () -> Unit,
    onUndo: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "OpenCode updated rev ${banner.revision}: ${banner.summary}",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onInspectDiff) {
                    Text("Inspect Diff")
                }
                OutlinedButton(onClick = onUndo) {
                    Text("Undo")
                }
            }
        }
    }
}

@Composable
private fun PreviewCard(title: String, body: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                shape = RoundedCornerShape(10.dp),
            )
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
