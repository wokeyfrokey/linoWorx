package com.worx.ui

import com.worx.contracts.IconAssetDto
import com.worx.contracts.LayerRowDto
import com.worx.contracts.RectDto
import com.worx.contracts.StudioMode
import com.worx.ui.assets.acceptsIconDropMimeTypes
import com.worx.ui.assets.computeAtlasCellRects
import com.worx.ui.components.CommandCategory
import com.worx.ui.components.CommandItem
import com.worx.ui.components.IconKindFilter
import com.worx.ui.components.LayerFilter
import com.worx.ui.components.buildDefaultCommands
import com.worx.ui.components.clampBookmarkSlot
import com.worx.ui.components.filterCommands
import com.worx.ui.components.filterIcons
import com.worx.ui.components.filterLayerRows
import com.worx.ui.components.projectToMinimap
import com.worx.ui.motion.WorxMotion
import com.worx.ui.scaffold.CssDockPlacement
import com.worx.ui.scaffold.RightDrawerLayout
import com.worx.ui.scaffold.resolveCssDockPlacement
import com.worx.ui.scaffold.resolveRightDrawerLayout
import com.worx.ui.theme.concentricInnerRadius
import com.worx.ui.theme.concentricInnerRadiusDp
import com.worx.ui.theme.shouldUseBackdropBlur
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiKitTest {

    // -------------------------------------------------------------------------
    // WorxTokens: concentricInnerRadius & backdrop blur guard
    // -------------------------------------------------------------------------

    @Test
    fun concentricInnerRadius_computesAndClamps() {
        assertEquals(14.dp, concentricInnerRadius(22.dp, 8.dp))
        assertEquals(0.dp, concentricInnerRadius(8.dp, 20.dp))
        assertEquals(4.dp, concentricInnerRadius(8.dp, 20.dp, minRadius = 4.dp))
        assertEquals(0f, concentricInnerRadiusDp(Float.NaN, 8f), 0.0001f)
        assertEquals(12.5f, concentricInnerRadiusDp(20.5f, 8f), 0.0001f)
    }

    @Test
    fun shouldUseBackdropBlur_respectsApiLevelThermalAndHazeState() {
        // API 28-30 always fall back to opaque scrim.
        assertFalse(shouldUseBackdropBlur(sdkInt = 28, thermalHeadroom = 0.2f, hasHazeState = true))
        assertFalse(shouldUseBackdropBlur(sdkInt = 29, thermalHeadroom = 0.2f, hasHazeState = true))
        assertFalse(shouldUseBackdropBlur(sdkInt = 30, thermalHeadroom = 0.2f, hasHazeState = true))

        // API 31+ enables blur when thermal headroom <= 0.85 and HazeState present.
        assertTrue(shouldUseBackdropBlur(sdkInt = 31, thermalHeadroom = 0.5f, hasHazeState = true))
        assertTrue(shouldUseBackdropBlur(sdkInt = 35, thermalHeadroom = 0.85f, hasHazeState = true))

        // Thermal headroom > 0.85 or non-finite disables blur.
        assertFalse(shouldUseBackdropBlur(sdkInt = 35, thermalHeadroom = 0.86f, hasHazeState = true))
        assertFalse(shouldUseBackdropBlur(sdkInt = 35, thermalHeadroom = Float.NaN, hasHazeState = true))

        // Missing HazeState disables blur.
        assertFalse(shouldUseBackdropBlur(sdkInt = 35, thermalHeadroom = 0.2f, hasHazeState = false))
    }

    // -------------------------------------------------------------------------
    // WorxMotion: reduced motion
    // -------------------------------------------------------------------------

    @Test
    fun worxMotion_reducedMotionHelper() {
        assertTrue(WorxMotion.isReducedMotion(0f))
        assertTrue(WorxMotion.isReducedMotion(-1f))
        assertTrue(WorxMotion.isReducedMotion(Float.NaN))
        assertFalse(WorxMotion.isReducedMotion(1f))
        assertFalse(WorxMotion.isReducedMotion(0.5f))
    }

    // -------------------------------------------------------------------------
    // StudioScaffold: width & height adaptive dock placement
    // -------------------------------------------------------------------------

    @Test
    fun studioScaffold_cssDockPlacementRespondsToCompactHeight() {
        // Hidden outside CODE when collapsed
        assertEquals(
            CssDockPlacement.HIDDEN,
            resolveCssDockPlacement(isHeightCompact = false, isCssDockExpanded = false, mode = StudioMode.LAYOUT),
        )
        // Bottom slot when height is not compact
        assertEquals(
            CssDockPlacement.BOTTOM,
            resolveCssDockPlacement(isHeightCompact = false, isCssDockExpanded = true, mode = StudioMode.LAYOUT),
        )
        assertEquals(
            CssDockPlacement.BOTTOM,
            resolveCssDockPlacement(isHeightCompact = false, isCssDockExpanded = false, mode = StudioMode.CODE),
        )
        // Swings to side rail when height is COMPACT
        assertEquals(
            CssDockPlacement.SIDE_RAIL,
            resolveCssDockPlacement(isHeightCompact = true, isCssDockExpanded = false, mode = StudioMode.CODE),
        )
        assertEquals(
            CssDockPlacement.SIDE_RAIL,
            resolveCssDockPlacement(isHeightCompact = true, isCssDockExpanded = true, mode = StudioMode.VECTOR),
        )
        // Zen mode hides dock completely
        assertEquals(
            CssDockPlacement.HIDDEN,
            resolveCssDockPlacement(isHeightCompact = false, isCssDockExpanded = true, mode = StudioMode.CODE, zenMode = true),
        )
    }

    @Test
    fun studioScaffold_rightDrawerDualRailInWideDeX() {
        assertEquals(
            RightDrawerLayout.DUAL_RAIL_PINNED,
            resolveRightDrawerLayout(isWidthExpanded = true, isDrawerOpen = true, dualRailPinnedRequested = true),
        )
        assertEquals(
            RightDrawerLayout.SINGLE_TABBED,
            resolveRightDrawerLayout(isWidthExpanded = false, isDrawerOpen = true, dualRailPinnedRequested = true),
        )
        assertEquals(
            RightDrawerLayout.HIDDEN,
            resolveRightDrawerLayout(isWidthExpanded = true, isDrawerOpen = true, dualRailPinnedRequested = true, zenMode = true),
        )
    }

    // -------------------------------------------------------------------------
    // LayerTreePanel: filtering logic
    // -------------------------------------------------------------------------

    private fun sampleLayerRows(): List<LayerRowDto> = listOf(
        LayerRowDto(1, 0, true, true, "artboard", "HomeScreen", ".screen", true, false, false, true, false, null),
        LayerRowDto(2, 1, false, false, "frame", "HeaderCard", ".card-header", true, false, false, false, true, "modified"),
        LayerRowDto(3, 1, false, false, "vector", "SparkleIcon", null, true, false, false, false, false, "added"),
        LayerRowDto(4, 1, false, false, "text", "HeroTitle", ".title-lg", true, false, false, false, false, null),
        LayerRowDto(5, 1, false, false, "path", "AvatarMask", null, false, true, true, false, false, null),
        LayerRowDto(6, 1, false, false, "redline", "GapPin #1", null, true, false, false, false, false, "modified"),
    )

    @Test
    fun layerTreePanel_filtersAllCategoriesAndSearch() {
        val rows = sampleLayerRows()
        assertEquals(6, filterLayerRows(rows, LayerFilter.ALL).size)
        assertEquals(listOf(1L, 2L), filterLayerRows(rows, LayerFilter.FRAMES).map { it.nodeId })
        assertEquals(listOf(3L, 5L), filterLayerRows(rows, LayerFilter.VECTORS).map { it.nodeId })
        assertEquals(listOf(4L), filterLayerRows(rows, LayerFilter.TEXT).map { it.nodeId })
        assertEquals(listOf(1L, 5L), filterLayerRows(rows, LayerFilter.MASKED).map { it.nodeId })
        assertEquals(listOf(6L), filterLayerRows(rows, LayerFilter.REDLINES).map { it.nodeId })
        assertEquals(listOf(2L, 3L, 6L), filterLayerRows(rows, LayerFilter.MODIFIED).map { it.nodeId })
        assertEquals(listOf(2L), filterLayerRows(rows, LayerFilter.ALL, ".card-header").map { it.nodeId })
        assertEquals(emptyList<Long>(), filterLayerRows(rows, LayerFilter.TEXT, "nonexistent").map { it.nodeId })
    }

    // -------------------------------------------------------------------------
    // CommandPalette: deterministic search filtering
    // -------------------------------------------------------------------------

    @Test
    fun commandPalette_deterministicSearchAndRanking() {
        val commands = listOf(
            CommandItem("a", "Export OpenCode Handoff Bundle", CommandCategory.ACTION, "Ctrl+E"),
            CommandItem("b", "Export", CommandCategory.MODE, "5"),
            CommandItem("c", "Re-export Assets", CommandCategory.ACTION),
            CommandItem("d", "Vector", CommandCategory.TOOL, "V", keywords = listOf("path", "curve")),
            CommandItem("e", "Save Project", CommandCategory.ACTION, "Ctrl+S", keywords = listOf("export")),
        )

        val ranked = filterCommands(commands, "export")
        assertEquals(listOf("b", "a", "c", "e"), ranked.map { it.id })

        // Repeated calls yield identical ordering.
        assertEquals(ranked, filterCommands(commands.reversed(), "export"))

        // Default command registry contains all 5 modes plus custom icons.
        val sampleIcon = IconAssetDto(
            id = "custom/star",
            name = "star-glyph",
            kind = "glyph",
            tintable = true,
            viewBox = floatArrayOf(0f, 0f, 24f, 24f),
            tags = listOf("favorite", "sparkle"),
            svgPath = "packs/custom/star.svg",
        )
        val defaults = buildDefaultCommands(listOf(sampleIcon))
        assertTrue(defaults.any { it.id == "mode:VECTOR" })
        assertTrue(defaults.any { it.id == "mode:EXPORT" })
        assertTrue(filterCommands(defaults, "sparkle").any { it.id == "icon:custom/star" })
        assertEquals(listOf(sampleIcon), filterIcons(listOf(sampleIcon), "fav", IconKindFilter.GLYPH))
        assertTrue(filterIcons(listOf(sampleIcon), "", IconKindFilter.LOGO).isEmpty())
    }

    // -------------------------------------------------------------------------
    // IconAtlasSlicer & IconDropTarget helpers
    // -------------------------------------------------------------------------

    @Test
    fun iconAtlasSlicer_gridCellRectMath() {
        // Simple 2x2 sheet with no gutter/margin
        val simple = computeAtlasCellRects(sheetWidth = 48, sheetHeight = 48, rows = 2, cols = 2)
        assertEquals(4, simple.size)
        assertEquals(0, simple[0].left)
        assertEquals(0, simple[0].top)
        assertEquals(24, simple[0].width)
        assertEquals(24, simple[0].height)
        assertEquals(24, simple[3].left)
        assertEquals(24, simple[3].top)

        // Sheet with 4px margin and 2px gutter: (58 - 8 - 2) / 2 = 24px cell
        val padded = computeAtlasCellRects(
            sheetWidth = 58,
            sheetHeight = 58,
            rows = 2,
            cols = 2,
            gutterPx = 2,
            marginPx = 4,
        )
        assertEquals(4, padded.size)
        assertEquals(4, padded[0].left)
        assertEquals(4, padded[0].top)
        assertEquals(24, padded[0].width)
        assertEquals(30, padded[1].left)
        assertEquals(30, padded[2].top)

        // Degenerate inputs return empty list safely.
        assertTrue(computeAtlasCellRects(0, 48, 2, 2).isEmpty())
        assertTrue(computeAtlasCellRects(48, 48, 0, 2).isEmpty())
        assertTrue(computeAtlasCellRects(10, 10, 4, 4, gutterPx = 8, marginPx = 4).isEmpty())

        assertTrue(acceptsIconDropMimeTypes(listOf("image/svg+xml")))
        assertTrue(acceptsIconDropMimeTypes(listOf("image/png")))
        assertFalse(acceptsIconDropMimeTypes(listOf("text/plain")))
    }

    // -------------------------------------------------------------------------
    // CanvasMinimap helpers
    // -------------------------------------------------------------------------

    @Test
    fun canvasMinimap_projectionAndBookmarkClamp() {
        assertEquals(1, clampBookmarkSlot(0))
        assertEquals(5, clampBookmarkSlot(5))
        assertEquals(9, clampBookmarkSlot(12))

        val projected = projectToMinimap(
            worldBounds = RectDto(0f, 0f, 1000f, 500f),
            target = RectDto(250f, 125f, 500f, 250f),
            mapWidth = 200f,
            mapHeight = 100f,
        )
        assertEquals(50f, projected.x, 0.01f)
        assertEquals(25f, projected.y, 0.01f)
        assertEquals(100f, projected.width, 0.01f)
        assertEquals(50f, projected.height, 0.01f)
    }
}
