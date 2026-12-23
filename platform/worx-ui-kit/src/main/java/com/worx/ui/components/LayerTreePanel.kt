package com.worx.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Polyline
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.worx.contracts.LayerRowDto
import com.worx.contracts.StudioMode
import com.worx.ui.theme.LocalWorxTokens
import java.util.Locale

enum class LayerFilter(val label: String) {
    ALL("All"),
    FRAMES("Frames"),
    VECTORS("Vectors"),
    TEXT("Text"),
    MASKED("Masked"),
    REDLINES("Redlines"),
    MODIFIED("Modified"),
}

private val FRAME_KINDS = setOf("frame", "artboard", "section", "group", "page", "component")
private val VECTOR_KINDS = setOf("vector", "path", "shape", "pen", "icon", "spline", "curve", "boolean")
private val TEXT_KINDS = setOf("text", "type", "label", "heading")
private val REDLINE_KINDS = setOf("redline", "annotation", "pin", "note")

private fun matchesAnyKind(kindIcon: String, tokens: Set<String>): Boolean {
    val normalized = kindIcon.lowercase(Locale.ROOT)
    return tokens.any { normalized.contains(it) }
}

/**
 * Pure JVM-testable filtering helper for [LayerTreePanel].
 */
fun filterLayerRows(
    rows: List<LayerRowDto>,
    filter: LayerFilter,
    searchQuery: String = "",
): List<LayerRowDto> {
    val normalizedQuery = searchQuery.trim().lowercase(Locale.ROOT)
    return rows.filter { row ->
        val matchesFilter = when (filter) {
            LayerFilter.ALL -> true
            LayerFilter.FRAMES -> matchesAnyKind(row.kindIcon, FRAME_KINDS)
            LayerFilter.VECTORS -> matchesAnyKind(row.kindIcon, VECTOR_KINDS)
            LayerFilter.TEXT -> matchesAnyKind(row.kindIcon, TEXT_KINDS)
            LayerFilter.MASKED -> row.isMask || row.hasMask
            LayerFilter.REDLINES -> matchesAnyKind(row.kindIcon, REDLINE_KINDS)
            LayerFilter.MODIFIED -> !row.modifiedStatus.isNullOrBlank()
        }
        val matchesSearch = if (normalizedQuery.isEmpty()) {
            true
        } else {
            row.name.lowercase(Locale.ROOT).contains(normalizedQuery) ||
                (row.cssClassChip?.lowercase(Locale.ROOT)?.contains(normalizedQuery) == true)
        }
        matchesFilter && matchesSearch
    }
}

private fun layerKindIcon(kindIcon: String): ImageVector = when {
    matchesAnyKind(kindIcon, REDLINE_KINDS) -> Icons.Rounded.PushPin
    matchesAnyKind(kindIcon, TEXT_KINDS) -> Icons.Rounded.TextFields
    matchesAnyKind(kindIcon, VECTOR_KINDS) -> Icons.Rounded.Polyline
    else -> Icons.Rounded.CropSquare
}

/**
 * Flat-virtualized `LazyColumn` rendering Rust-flattened [LayerRowDto] lists smoothly at 90/120 Hz.
 */
@Composable
fun LayerTreePanel(
    rows: List<LayerRowDto>,
    selectedNodeIds: Set<Long>,
    activeMode: StudioMode,
    onSelectNode: (Long) -> Unit,
    onToggleExpand: (Long) -> Unit,
    onToggleVisible: (Long, Boolean) -> Unit,
    onToggleLocked: (Long, Boolean) -> Unit,
    onReorder: (nodeId: Long, targetIndex: Int) -> Unit,
    onDeleteNode: (Long) -> Unit = {},
    onClearRedlines: () -> Unit = {},
    onAddArtboard: () -> Unit = {},
    onAddLayer: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val tokens = LocalWorxTokens.current
    var activeFilter by remember { mutableStateOf(LayerFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var addMenuOpen by remember { mutableStateOf(false) }
    val hasActiveFilter = activeFilter != LayerFilter.ALL || searchQuery.isNotBlank()

    val filtered = remember(rows, activeFilter, searchQuery) {
        filterLayerRows(rows, activeFilter, searchQuery)
    }
    val redlinePinned = remember(filtered, activeMode) {
        if (activeMode == StudioMode.AUDIT) {
            filtered.filter { matchesAnyKind(it.kindIcon, REDLINE_KINDS) }
        } else {
            emptyList()
        }
    }
    val mainRows = remember(filtered, redlinePinned, activeMode) {
        if (activeMode == StudioMode.AUDIT && redlinePinned.isNotEmpty()) {
            val pinnedIds = redlinePinned.map { it.nodeId }.toSet()
            filtered.filterNot { it.nodeId in pinnedIds }
        } else {
            filtered
        }
    }

    Column(modifier = modifier.fillMaxSize().padding(10.dp)) {
        // Search box
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(tokens.hairlineDivider)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = tokens.contentMuted,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text(
                        text = "Filter layers or .class",
                        color = tokens.contentMuted,
                        fontSize = 12.sp,
                    )
                }
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(color = tokens.contentPrimary, fontSize = 12.sp),
                    cursorBrush = SolidColor(tokens.accentPrimary),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // Create-menu: artboards and typed layers, mirroring canvas tools with buttons.
            Box {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "Add artboard or layer",
                    tint = tokens.accentPrimary,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(tokens.accentPrimary.copy(alpha = 0.16f))
                        .clickable(onClick = { addMenuOpen = true })
                        .padding(2.dp),
                )
                DropdownMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Artboard") },
                        onClick = {
                            addMenuOpen = false
                            onAddArtboard()
                        },
                    )
                    listOf("Frame", "Shape", "Text").forEach { kind ->
                        DropdownMenuItem(
                            text = { Text(kind) },
                            onClick = {
                                addMenuOpen = false
                                onAddLayer(kind.lowercase())
                            },
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Filter chips
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            LayerFilter.entries.forEach { filter ->
                val selected = filter == activeFilter
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (selected) tokens.accentPrimary.copy(alpha = 0.22f) else tokens.hairlineDivider,
                        )
                        .clickable { activeFilter = filter }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = filter.label,
                        color = if (selected) tokens.accentPrimary else tokens.contentSecondary,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = tokens.hairlineDivider)

        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (redlinePinned.isNotEmpty()) {
                item(key = "header_redlines") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp, start = 4.dp, end = 4.dp),
                    ) {
                        Text(
                            text = "Redlines (${redlinePinned.size})",
                            color = tokens.statusWarning,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "Clear All",
                            color = tokens.statusError,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onClearRedlines)
                                .semantics { contentDescription = "Clear all redlines" }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                itemsIndexed(
                    items = redlinePinned,
                    key = { _, row -> "pin_${row.nodeId}" },
                ) { index, row ->
                    SwipeToDeleteRow(nodeId = row.nodeId, onDelete = onDeleteNode) {
                        LayerRowItem(
                            row = row,
                            isSelected = row.nodeId in selectedNodeIds,
                            canMoveUp = index > 0,
                            canMoveDown = index < redlinePinned.lastIndex,
                            onSelect = { onSelectNode(row.nodeId) },
                            onToggleExpand = { onToggleExpand(row.nodeId) },
                            onToggleVisible = { onToggleVisible(row.nodeId, !row.visible) },
                            onToggleLocked = { onToggleLocked(row.nodeId, !row.locked) },
                            onMoveUp = { onReorder(row.nodeId, (index - 1).coerceAtLeast(0)) },
                            onMoveDown = { onReorder(row.nodeId, (index + 1).coerceAtMost(redlinePinned.lastIndex)) },
                            onDelete = { onDeleteNode(row.nodeId) },
                        )
                    }
                }
                item(key = "divider_redlines") {
                    HorizontalDivider(
                        color = tokens.hairlineDivider,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }

            if (mainRows.isEmpty() && redlinePinned.isEmpty()) {
                item(key = "empty_layers") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                    ) {
                        Text(
                            text = if (hasActiveFilter) "No matching layers" else "Nothing here yet",
                            color = tokens.contentMuted,
                            fontSize = 12.sp,
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        if (hasActiveFilter) {
                            OutlinedButton(
                                onClick = {
                                    activeFilter = LayerFilter.ALL
                                    searchQuery = ""
                                },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                    horizontal = 12.dp,
                                    vertical = 4.dp,
                                ),
                            ) {
                                Text("Reset Filter", fontSize = 12.sp)
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                        Button(
                            onClick = onAddArtboard,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tokens.accentPrimary,
                                contentColor = tokens.surfaceCanvas,
                            ),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                                horizontal = 14.dp,
                                vertical = 6.dp,
                            ),
                        ) {
                            Text("+ New Artboard", fontSize = 12.sp)
                        }
                    }
                }
            } else {
                itemsIndexed(
                    items = mainRows,
                    key = { _, row -> row.nodeId },
                ) { index, row ->
                    SwipeToDeleteRow(nodeId = row.nodeId, onDelete = onDeleteNode) {
                        LayerRowItem(
                            row = row,
                            isSelected = row.nodeId in selectedNodeIds,
                            canMoveUp = index > 0,
                            canMoveDown = index < mainRows.lastIndex,
                            onSelect = { onSelectNode(row.nodeId) },
                            onToggleExpand = { onToggleExpand(row.nodeId) },
                            onToggleVisible = { onToggleVisible(row.nodeId, !row.visible) },
                            onToggleLocked = { onToggleLocked(row.nodeId, !row.locked) },
                            onMoveUp = { onReorder(row.nodeId, (index - 1).coerceAtLeast(0)) },
                            onMoveDown = { onReorder(row.nodeId, (index + 1).coerceAtMost(mainRows.lastIndex)) },
                            onDelete = { onDeleteNode(row.nodeId) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * End-to-start swipe deletes the row (visual snap-back; the engine refresh removes it).
 * Button parity is kept: the same row also shows an explicit Trash icon when selected.
 */
@Composable
private fun SwipeToDeleteRow(
    nodeId: Long,
    onDelete: (Long) -> Unit,
    content: @Composable () -> Unit,
) {
    val tokens = LocalWorxTokens.current
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) {
                onDelete(nodeId)
            }
            // Never stay dismissed: the refreshed Rust layer list decides removal, so a
            // rejected delete (e.g. isolation root) snaps the row back into place.
            false
        },
    )
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            Box(
                contentAlignment = Alignment.CenterEnd,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(tokens.statusError.copy(alpha = 0.28f))
                    .padding(end = 16.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = null,
                    tint = tokens.statusError,
                    modifier = Modifier.size(18.dp),
                )
            }
        },
    ) {
        content()
    }
}

@Composable
private fun LayerRowItem(
    row: LayerRowDto,
    isSelected: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onSelect: () -> Unit,
    onToggleExpand: () -> Unit,
    onToggleVisible: () -> Unit,
    onToggleLocked: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    val tokens = LocalWorxTokens.current
    val indent = (row.depth.coerceIn(0, 8) * 12).dp
    val modifiedColor = when (row.modifiedStatus?.lowercase(Locale.ROOT)) {
        "added" -> tokens.statusSuccess
        "removed" -> tokens.statusError
        "modified", "changed" -> tokens.statusWarning
        else -> if (!row.modifiedStatus.isNullOrBlank()) tokens.statusWarning else null
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (isSelected) tokens.accentPrimary.copy(alpha = 0.18f) else Color.Transparent,
            )
            .clickable(onClick = onSelect)
            .padding(start = indent + 4.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
    ) {
        if (row.hasChildren) {
            Icon(
                imageVector = if (row.isExpanded) Icons.Rounded.ExpandMore else Icons.Rounded.ChevronRight,
                contentDescription = if (row.isExpanded) "Collapse" else "Expand",
                tint = tokens.contentMuted,
                modifier = Modifier
                    .size(16.dp)
                    .clickable(onClick = onToggleExpand),
            )
        } else {
            Spacer(modifier = Modifier.width(16.dp))
        }

        // Layer kind icon with diagonal red mask slash when mask is hidden (Affinity cue).
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(18.dp),
        ) {
            Icon(
                imageVector = layerKindIcon(row.kindIcon),
                contentDescription = row.kindIcon,
                tint = when {
                    row.isMask -> tokens.statusSuccess
                    isSelected -> tokens.accentPrimary
                    !row.visible -> tokens.contentMuted
                    else -> tokens.contentSecondary
                },
                modifier = Modifier.size(14.dp),
            )
            if (row.isMask && !row.visible) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawLine(
                        color = tokens.statusError,
                        start = Offset(2f, size.height - 2f),
                        end = Offset(size.width - 2f, 2f),
                        strokeWidth = 2f,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(6.dp))

        Text(
            text = row.name,
            color = if (row.visible) tokens.contentPrimary else tokens.contentMuted,
            fontSize = 12.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )

        if (!row.cssClassChip.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .padding(horizontal = 3.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(tokens.accentPrimary.copy(alpha = 0.14f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                Text(
                    text = row.cssClassChip!!,
                    color = tokens.accentPrimary,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 96.dp),
                )
            }
        }

        if (row.hasMask) {
            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(tokens.statusSuccess),
            )
        }

        if (row.hasEffects) {
            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(tokens.accentPrimary.copy(alpha = 0.7f)),
            )
        }

        if (modifiedColor != null) {
            Box(
                modifier = Modifier
                    .padding(horizontal = 2.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(modifiedColor),
            )
        }

        Icon(
            imageVector = if (row.visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
            contentDescription = if (row.visible) "Hide layer" else "Show layer",
            tint = if (row.visible) tokens.contentSecondary else tokens.contentMuted,
            modifier = Modifier
                .size(18.dp)
                .clickable(onClick = onToggleVisible)
                .padding(1.dp),
        )
        Spacer(modifier = Modifier.width(2.dp))
        Icon(
            imageVector = if (row.locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
            contentDescription = if (row.locked) "Unlock layer" else "Lock layer",
            tint = if (row.locked) tokens.statusWarning else tokens.contentMuted,
            modifier = Modifier
                .size(18.dp)
                .clickable(onClick = onToggleLocked)
                .padding(1.dp),
        )

        if (isSelected) {
            if (canMoveUp) {
                Icon(
                    imageVector = Icons.Rounded.ArrowUpward,
                    contentDescription = "Move layer up",
                    tint = tokens.contentSecondary,
                    modifier = Modifier.size(16.dp).clickable(onClick = onMoveUp),
                )
            }
            if (canMoveDown) {
                Icon(
                    imageVector = Icons.Rounded.ArrowDownward,
                    contentDescription = "Move layer down",
                    tint = tokens.contentSecondary,
                    modifier = Modifier.size(16.dp).clickable(onClick = onMoveDown),
                )
            }
            Spacer(modifier = Modifier.width(2.dp))
            Icon(
                imageVector = Icons.Rounded.Delete,
                contentDescription = "Delete ${row.name}",
                tint = tokens.statusError,
                modifier = Modifier
                    .size(18.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDelete)
                    .padding(1.dp),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.DragHandle,
                contentDescription = "Reorder handle",
                tint = tokens.contentMuted.copy(alpha = 0.6f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
