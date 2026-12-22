package com.worx.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.worx.contracts.IconAssetDto
import com.worx.contracts.IconPackManifestDto
import com.worx.ui.assets.DroppedAssetBatch
import com.worx.ui.assets.iconDropTarget
import com.worx.ui.theme.LocalWorxTokens
import java.util.Locale

enum class IconKindFilter(val label: String) {
    ALL("All"),
    GLYPH("Glyph"),
    LOGO("Logo"),
}

/**
 * Pure JVM-testable search and kind filter for Asset Shelf icons.
 */
fun filterIcons(
    icons: List<IconAssetDto>,
    query: String = "",
    kindFilter: IconKindFilter = IconKindFilter.ALL,
): List<IconAssetDto> {
    val q = query.trim().lowercase(Locale.ROOT)
    return icons.filter { icon ->
        val matchesKind = when (kindFilter) {
            IconKindFilter.ALL -> true
            IconKindFilter.GLYPH -> icon.kind.equals("glyph", ignoreCase = true)
            IconKindFilter.LOGO -> icon.kind.equals("logo", ignoreCase = true)
        }
        val matchesQuery = if (q.isEmpty()) {
            true
        } else {
            icon.name.lowercase(Locale.ROOT).contains(q) ||
                icon.tags.any { it.lowercase(Locale.ROOT).contains(q) }
        }
        matchesKind && matchesQuery
    }
}

/**
 * Searchable icon/logo Asset Shelf supporting cross-app `.svg`/`.png` drag-and-drop,
 * pack filtering, Glyph/Logo toggle, PNG sprite atlas slice trigger, and "Add Selection as Icon".
 */
@Composable
fun AssetShelfDrawer(
    packs: List<IconPackManifestDto>,
    onIconSelected: (IconAssetDto) -> Unit,
    onAssetsDropped: (DroppedAssetBatch) -> Unit,
    onBrowseFiles: () -> Unit,
    onSaveSelectionAsIcon: () -> Unit,
    onOpenAtlasSlicer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalWorxTokens.current
    var selectedPackId by remember { mutableStateOf<String?>(null) }
    var kindFilter by remember { mutableStateOf(IconKindFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var isDropHovered by remember { mutableStateOf(false) }

    val availableIcons = remember(packs, selectedPackId) {
        if (selectedPackId == null) {
            packs.flatMap { it.icons }
        } else {
            packs.firstOrNull { it.packId == selectedPackId }?.icons.orEmpty()
        }
    }
    val visibleIcons = remember(availableIcons, searchQuery, kindFilter) {
        filterIcons(availableIcons, searchQuery, kindFilter)
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxSize()
            .iconDropTarget(
                onHoverChanged = { isDropHovered = it },
                onAssetsDropped = onAssetsDropped,
            )
            .padding(12.dp),
    ) {
        // Header + actions
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Asset Shelf",
                color = tokens.contentPrimary,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(tokens.hairlineDivider)
                    .clickable(onClick = onOpenAtlasSlicer)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GridView,
                        contentDescription = "Slice Grid Atlas",
                        tint = tokens.contentSecondary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text("Slice", color = tokens.contentSecondary, fontSize = 10.sp)
                }
            }
            Spacer(modifier = Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(tokens.accentPrimary.copy(alpha = 0.16f))
                    .clickable(onClick = onSaveSelectionAsIcon)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Save selection as icon",
                        tint = tokens.accentPrimary,
                        modifier = Modifier.size(13.dp),
                    )
                    Text("Save Sel", color = tokens.accentPrimary, fontSize = 10.sp)
                }
            }
        }

        // Drag-and-drop drop zone
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(
                    if (isDropHovered) tokens.accentPrimary.copy(alpha = 0.18f) else tokens.hairlineDivider.copy(alpha = 0.5f),
                )
                .border(
                    width = 1.dp,
                    color = if (isDropHovered) tokens.accentPrimary else tokens.hairlineDivider,
                    shape = RoundedCornerShape(10.dp),
                )
                .clickable(onClick = onBrowseFiles)
                .padding(vertical = 10.dp, horizontal = 8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.UploadFile,
                contentDescription = null,
                tint = if (isDropHovered) tokens.accentPrimary else tokens.contentSecondary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (isDropHovered) "Drop SVG / PNG to ingest" else "Drop .svg / .png or tap to browse",
                color = if (isDropHovered) tokens.accentPrimary else tokens.contentSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        // Search input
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
                modifier = Modifier.size(15.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (searchQuery.isEmpty()) {
                    Text("Search icons or tags", color = tokens.contentMuted, fontSize = 12.sp)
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
        }

        // Pack & Kind filter chips
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            IconKindFilter.entries.forEach { kind ->
                val selected = kind == kindFilter
                FilterPill(
                    label = kind.label,
                    selected = selected,
                    onClick = { kindFilter = kind },
                )
            }
            if (packs.size > 1) {
                FilterPill(
                    label = "All Packs",
                    selected = selectedPackId == null,
                    onClick = { selectedPackId = null },
                )
                packs.forEach { pack ->
                    FilterPill(
                        label = pack.displayName,
                        selected = selectedPackId == pack.packId,
                        onClick = { selectedPackId = pack.packId },
                    )
                }
            }
        }

        // Icon Grid
        if (visibleIcons.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                Text(
                    text = "No matching icons",
                    color = tokens.contentMuted,
                    fontSize = 12.sp,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 68.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                items(items = visibleIcons, key = { it.id }) { icon ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(tokens.hairlineDivider.copy(alpha = 0.55f))
                            .clickable { onIconSelected(icon) }
                            .padding(6.dp),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (icon.tintable) tokens.accentPrimary.copy(alpha = 0.14f) else tokens.surfaceElevated,
                                ),
                        ) {
                            Text(
                                text = icon.name.take(2).uppercase(Locale.ROOT),
                                color = if (icon.tintable) tokens.accentPrimary else tokens.contentPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = icon.name,
                            color = tokens.contentSecondary,
                            fontSize = 9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = LocalWorxTokens.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (selected) tokens.accentPrimary.copy(alpha = 0.22f) else tokens.hairlineDivider,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = if (selected) tokens.accentPrimary else tokens.contentSecondary,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
