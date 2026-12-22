package com.worx.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.NavigateBefore
import androidx.compose.material.icons.automirrored.rounded.NavigateNext
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.worx.contracts.CameraStateDto
import com.worx.contracts.RectDto
import com.worx.contracts.StoryboardCaptionDto
import com.worx.ui.theme.LocalWorxTokens
import com.worx.ui.theme.WorxGlassSurface
import com.worx.ui.theme.WorxTokens
import dev.chrisbanes.haze.HazeState

/**
 * Lightweight artboard entry displayed inside [CanvasMinimap] and [PresentStripOverlay].
 */
data class MinimapArtboard(
    val nodeId: Long,
    val name: String,
    val bounds: RectDto,
    val readyForOpenCode: Boolean = false,
    val changedSinceReady: Boolean = false,
)

/**
 * Named camera bookmark mapped to `Alt+1..9`.
 */
data class CameraBookmark(
    val slot: Int,
    val label: String,
    val camera: CameraStateDto,
)

/**
 * Clamps bookmark slots strictly to `1..9` (`Alt+1..9`).
 */
fun clampBookmarkSlot(slot: Int): Int = slot.coerceIn(1, 9)

/**
 * Maps a world-space rectangle into minimap canvas coordinates.
 */
fun projectToMinimap(
    worldBounds: RectDto,
    target: RectDto,
    mapWidth: Float,
    mapHeight: Float,
): RectDto {
    if (worldBounds.width <= 0f || worldBounds.height <= 0f || mapWidth <= 0f || mapHeight <= 0f) {
        return RectDto(0f, 0f, 0f, 0f)
    }
    val sx = mapWidth / worldBounds.width
    val sy = mapHeight / worldBounds.height
    return RectDto(
        x = (target.x - worldBounds.x) * sx,
        y = (target.y - worldBounds.y) * sy,
        width = (target.width * sx).coerceAtLeast(2f),
        height = (target.height * sy).coerceAtLeast(2f),
    )
}

/**
 * Collapsible corner overview radar plotting artboards and the current viewport rectangle.
 */
@Composable
fun CanvasMinimap(
    artboards: List<MinimapArtboard>,
    worldBounds: RectDto,
    viewportWorld: RectDto,
    collapsed: Boolean,
    onToggleCollapsed: () -> Unit,
    onJumpToWorldPoint: (Float, Float) -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    thermalHeadroom: Float = 0f,
) {
    val tokens = LocalWorxTokens.current

    WorxGlassSurface(
        hazeState = hazeState,
        thermalHeadroom = thermalHeadroom,
        shape = RoundedCornerShape(WorxTokens.RADIUS_INNER),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.clickable(onClick = onToggleCollapsed),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Map,
                    contentDescription = "Canvas Minimap",
                    tint = tokens.accentPrimary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = "Map",
                    color = tokens.contentPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
                Icon(
                    imageVector = if (collapsed) Icons.Rounded.UnfoldMore else Icons.Rounded.UnfoldLess,
                    contentDescription = if (collapsed) "Expand minimap" else "Collapse minimap",
                    tint = tokens.contentMuted,
                    modifier = Modifier.size(14.dp),
                )
            }

            if (!collapsed) {
                Spacer(modifier = Modifier.height(6.dp))
                Canvas(
                    modifier = Modifier
                        .size(width = 160.dp, height = 100.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(tokens.surfaceCanvas.copy(alpha = 0.85f))
                        .pointerInput(worldBounds) {
                            detectTapGestures { offset ->
                                val wx = worldBounds.x + (offset.x / size.width) * worldBounds.width
                                val wy = worldBounds.y + (offset.y / size.height) * worldBounds.height
                                onJumpToWorldPoint(wx, wy)
                            }
                        },
                ) {
                    artboards.forEach { board ->
                        val rect = projectToMinimap(worldBounds, board.bounds, size.width, size.height)
                        val fillColor = when {
                            board.changedSinceReady -> tokens.statusWarning.copy(alpha = 0.45f)
                            board.readyForOpenCode -> tokens.statusSuccess.copy(alpha = 0.45f)
                            else -> tokens.contentSecondary.copy(alpha = 0.35f)
                        }
                        drawRect(
                            color = fillColor,
                            topLeft = Offset(rect.x, rect.y),
                            size = Size(rect.width, rect.height),
                        )
                    }

                    val vp = projectToMinimap(worldBounds, viewportWorld, size.width, size.height)
                    drawRect(
                        color = tokens.accentPrimary,
                        topLeft = Offset(vp.x, vp.y),
                        size = Size(vp.width, vp.height),
                        style = Stroke(width = 2f),
                    )
                }
            }
        }
    }
}

/**
 * Compact jump-chip bar for named Camera Bookmarks (`Alt+1..9`).
 */
@Composable
fun CameraBookmarksBar(
    bookmarks: List<CameraBookmark>,
    onSelectBookmark: (CameraBookmark) -> Unit,
    onAddBookmark: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    thermalHeadroom: Float = 0f,
) {
    val tokens = LocalWorxTokens.current

    WorxGlassSurface(
        hazeState = hazeState,
        thermalHeadroom = thermalHeadroom,
        shape = RoundedCornerShape(WorxTokens.RADIUS_INNER),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            bookmarks.sortedBy { clampBookmarkSlot(it.slot) }.forEach { bookmark ->
                val slot = clampBookmarkSlot(bookmark.slot)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(tokens.hairlineDivider)
                        .clickable { onSelectBookmark(bookmark) }
                        .padding(horizontal = 7.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "Alt+$slot",
                        color = tokens.accentPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = bookmark.label,
                        color = tokens.contentPrimary,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
            }

            if (bookmarks.size < 9) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(tokens.accentPrimary.copy(alpha = 0.14f))
                        .clickable(onClick = onAddBookmark),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BookmarkAdd,
                        contentDescription = "Add camera bookmark",
                        tint = tokens.accentPrimary,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }
}

/**
 * Static Storyboard Caption footer card tucked beneath an artboard (outside SVG export bounds).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StoryboardCaptionFooter(
    caption: StoryboardCaptionDto,
    onEditClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    thermalHeadroom: Float = 0f,
) {
    val tokens = LocalWorxTokens.current

    WorxGlassSurface(
        hazeState = hazeState,
        thermalHeadroom = thermalHeadroom,
        shape = RoundedCornerShape(WorxTokens.RADIUS_INNER),
        modifier = modifier
            .widthIn(min = 240.dp, max = 420.dp)
            .let { if (onEditClick != null) it.clickable(onClick = onEditClick) else it },
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = caption.title,
                    color = tokens.contentPrimary,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (caption.route.isNotBlank()) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = caption.route,
                        color = tokens.accentPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            if (caption.userIntent.isNotBlank()) {
                Text(
                    text = caption.userIntent,
                    color = tokens.contentSecondary,
                    fontSize = 11.sp,
                )
            }
            if (caption.requiredStates.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    caption.requiredStates.forEach { stateLabel ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(tokens.hairlineDivider)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = stateLabel,
                                color = tokens.contentSecondary,
                                fontSize = 10.sp,
                            )
                        }
                    }
                }
            }
            if (caption.notes.isNotBlank()) {
                Text(
                    text = caption.notes,
                    color = tokens.contentMuted,
                    fontSize = 10.sp,
                )
            }
        }
    }
}

/**
 * Full-screen static `Present Strip` (`F5`) overlay flipping through ordered storyboard artboards.
 * Strictly static inspection — zero animation timelines, easing curves, or playback clocks.
 */
@Composable
fun PresentStripOverlay(
    visible: Boolean,
    artboards: List<MinimapArtboard>,
    captionsByNodeId: Map<Long, StoryboardCaptionDto>,
    currentIndex: Int,
    onIndexChange: (Int) -> Unit,
    onDismiss: () -> Unit,
    renderBoardContent: @Composable (MinimapArtboard) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    val tokens = LocalWorxTokens.current
    val safeIndex = if (artboards.isEmpty()) 0 else currentIndex.coerceIn(0, artboards.lastIndex)
    val board = artboards.getOrNull(safeIndex)
    var cumulativeDrag by remember(safeIndex) { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
            .pointerInput(artboards.size, safeIndex) {
                detectHorizontalDragGestures(
                    onDragStart = { cumulativeDrag = 0f },
                    onHorizontalDrag = { _, dragAmount -> cumulativeDrag += dragAmount },
                    onDragEnd = {
                        if (cumulativeDrag < -80f && safeIndex < artboards.lastIndex) {
                            onIndexChange(safeIndex + 1)
                        } else if (cumulativeDrag > 80f && safeIndex > 0) {
                            onIndexChange(safeIndex - 1)
                        }
                        cumulativeDrag = 0f
                    },
                )
            },
    ) {
        // Static board viewport
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 60.dp, bottom = 110.dp, start = 48.dp, end = 48.dp),
        ) {
            if (board != null) {
                renderBoardContent(board)
            } else {
                Text(
                    text = "No artboards in storyboard strip",
                    color = tokens.contentMuted,
                    fontSize = 14.sp,
                )
            }
        }

        // Top bar with slide counter (`01 / 04`) & Close
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Text(
                text = if (board != null) {
                    val number = (safeIndex + 1).toString().padStart(2, '0')
                    val total = artboards.size.toString().padStart(2, '0')
                    "$number / $total · ${board.name}"
                } else {
                    "Present Strip (F5)"
                },
                color = tokens.contentPrimary,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(tokens.hairlineDivider)
                    .clickable(onClick = onDismiss),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Exit Present Strip",
                    tint = tokens.contentPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        // Bottom caption & Prev / Next controls
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 20.dp, start = 20.dp, end = 20.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(WorxTokens.MIN_TAP_TARGET)
                    .clip(RoundedCornerShape(22.dp))
                    .background(if (safeIndex > 0) tokens.hairlineDivider else Color.Transparent)
                    .clickable(enabled = safeIndex > 0) { onIndexChange(safeIndex - 1) },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.NavigateBefore,
                    contentDescription = "Previous board",
                    tint = if (safeIndex > 0) tokens.contentPrimary else tokens.contentMuted,
                )
            }

            val caption = board?.let { captionsByNodeId[it.nodeId] }
            if (caption != null) {
                StoryboardCaptionFooter(caption = caption)
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(WorxTokens.MIN_TAP_TARGET)
                    .clip(RoundedCornerShape(22.dp))
                    .background(if (safeIndex < artboards.lastIndex) tokens.hairlineDivider else Color.Transparent)
                    .clickable(enabled = safeIndex < artboards.lastIndex) { onIndexChange(safeIndex + 1) },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.NavigateNext,
                    contentDescription = "Next board",
                    tint = if (safeIndex < artboards.lastIndex) tokens.contentPrimary else tokens.contentMuted,
                )
            }
        }
    }
}
