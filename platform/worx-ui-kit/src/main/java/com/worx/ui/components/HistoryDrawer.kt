package com.worx.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.CallSplit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.worx.contracts.HistoryRowDto
import com.worx.contracts.HistorySourceDto
import com.worx.ui.theme.LocalWorxTokens
import kotlin.math.roundToInt

/**
 * Default bounded session undo/history depth per v0.1.0 baseline.
 */
const val MAX_SESSION_HISTORY_STEPS: Int = 200

data class NamedSnapshotItem(
    val id: String,
    val name: String,
    val timestampMs: Long,
)

/**
 * 200-step visual history scrubber (strictly editing history, never a document animation timeline),
 * with `Cycle Future` branch recovery, named snapshots list, and `OpenCodeMcp` source badges.
 */
@Composable
fun HistoryDrawer(
    entries: List<HistoryRowDto>,
    snapshots: List<NamedSnapshotItem>,
    onScrubTo: (Long?) -> Unit,
    onCycleFuture: () -> Unit,
    onSaveSnapshot: () -> Unit,
    onRestoreSnapshot: (NamedSnapshotItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalWorxTokens.current
    val currentIndex = entries.indexOfFirst { it.isCurrent }.let { if (it < 0) entries.lastIndex else it }
    val currentEntry = entries.getOrNull(currentIndex)
    val canCycleFuture = (currentEntry?.branchCount ?: 0) > 1
    val visibleEntries = if (entries.size > MAX_SESSION_HISTORY_STEPS) {
        entries.takeLast(MAX_SESSION_HISTORY_STEPS)
    } else {
        entries
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = Icons.Rounded.History,
                contentDescription = null,
                tint = tokens.accentPrimary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "History (${visibleEntries.size}/$MAX_SESSION_HISTORY_STEPS)",
                color = tokens.contentPrimary,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            // Cycle Future branch button
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        if (canCycleFuture) tokens.accentPrimary.copy(alpha = 0.2f) else tokens.hairlineDivider,
                    )
                    .clickable(enabled = canCycleFuture, onClick = onCycleFuture)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CallSplit,
                    contentDescription = "Cycle Future branch",
                    tint = if (canCycleFuture) tokens.accentPrimary else tokens.contentMuted,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = if (canCycleFuture) {
                        "Cycle Future (${(currentEntry?.activeBranchIndex ?: 0) + 1}/${currentEntry?.branchCount ?: 1})"
                    } else {
                        "Cycle Future"
                    },
                    color = if (canCycleFuture) tokens.accentPrimary else tokens.contentMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        // Visual scrubber + diamond markers for OpenCode MCP writes
        if (visibleEntries.isNotEmpty()) {
            val maxIndex = (visibleEntries.size - 1).coerceAtLeast(1)
            val sliderValue = visibleEntries.indexOfFirst { it.isCurrent }
                .let { if (it < 0) visibleEntries.lastIndex else it }
                .toFloat()

            Column {
                Slider(
                    value = sliderValue,
                    valueRange = 0f..maxIndex.toFloat(),
                    steps = (visibleEntries.size - 2).coerceAtLeast(0),
                    enabled = visibleEntries.size > 1,
                    onValueChange = { raw ->
                        val targetIdx = raw.roundToInt().coerceIn(0, visibleEntries.lastIndex)
                        onScrubTo(visibleEntries[targetIdx].id)
                    },
                )
                // Tiny diamond tick strip marking OpenCode MCP batches & Imports
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp)
                        .padding(horizontal = 10.dp),
                ) {
                    val count = visibleEntries.size
                    visibleEntries.forEachIndexed { idx, row ->
                        if (row.source == HistorySourceDto.OPENCODE_MCP || row.source == HistorySourceDto.IMPORT) {
                            val x = if (count <= 1) size.width / 2f else (idx.toFloat() / (count - 1)) * size.width
                            val cy = size.height / 2f
                            val r = 4f
                            val path = Path().apply {
                                moveTo(x, cy - r)
                                lineTo(x + r, cy)
                                lineTo(x, cy + r)
                                lineTo(x - r, cy)
                                close()
                            }
                            drawPath(
                                path = path,
                                color = if (row.source == HistorySourceDto.OPENCODE_MCP) {
                                    tokens.accentPrimary
                                } else {
                                    tokens.statusWarning
                                },
                            )
                        }
                    }
                    // Baseline rail
                    drawLine(
                        color = tokens.hairlineDivider,
                        start = Offset(0f, size.height / 2f),
                        end = Offset(size.width, size.height / 2f),
                        strokeWidth = 1f,
                    )
                }
            }
        } else {
            Text(
                text = "No history entries yet",
                color = tokens.contentMuted,
                fontSize = 12.sp,
            )
        }

        HorizontalDivider(color = tokens.hairlineDivider)

        // Entry list
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
        ) {
            items(
                items = visibleEntries.asReversed(),
                key = { it.id },
            ) { row ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (row.isCurrent) tokens.accentPrimary.copy(alpha = 0.18f) else Color.Transparent,
                        )
                        .clickable { onScrubTo(row.id) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = row.label,
                        color = when {
                            row.isCurrent -> tokens.contentPrimary
                            row.isOnActiveBranch -> tokens.contentSecondary
                            else -> tokens.contentMuted
                        },
                        fontSize = 12.sp,
                        fontWeight = if (row.isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (row.source != HistorySourceDto.USER) {
                        val badgeLabel = when (row.source) {
                            HistorySourceDto.OPENCODE_MCP -> "OpenCodeMcp"
                            HistorySourceDto.IMPORT -> "Import"
                            HistorySourceDto.USER -> ""
                        }
                        val badgeColor = when (row.source) {
                            HistorySourceDto.OPENCODE_MCP -> tokens.accentPrimary
                            HistorySourceDto.IMPORT -> tokens.statusWarning
                            HistorySourceDto.USER -> tokens.contentMuted
                        }
                        Box(
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(badgeColor.copy(alpha = 0.16f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = badgeLabel,
                                color = badgeColor,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (row.branchCount > 1) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${row.branchCount}b",
                            color = tokens.contentMuted,
                            fontSize = 10.sp,
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = tokens.hairlineDivider)

        // Named Snapshots section
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Snapshots (${snapshots.size})",
                color = tokens.contentSecondary,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(tokens.hairlineDivider)
                    .clickable(onClick = onSaveSnapshot)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.BookmarkAdd,
                    contentDescription = "Save Snapshot",
                    tint = tokens.accentPrimary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "Save Snapshot",
                    color = tokens.contentPrimary,
                    fontSize = 11.sp,
                )
            }
        }

        if (snapshots.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                snapshots.forEach { snap ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(tokens.hairlineDivider.copy(alpha = 0.5f))
                            .clickable { onRestoreSnapshot(snap) }
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = snap.name,
                            color = tokens.contentPrimary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "Restore",
                            color = tokens.accentPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}
