package com.worx.linoworx

import com.worx.contracts.BooleanOpDto
import com.worx.contracts.BundleExportResultDto
import com.worx.contracts.CameraStateDto
import com.worx.contracts.CssApplyResultDto
import com.worx.contracts.CssDiagnosticDto
import com.worx.contracts.CssDiagnosticSeverity
import com.worx.contracts.DrawCommandDto
import com.worx.contracts.EngineErrorDto
import com.worx.contracts.EngineGateway
import com.worx.contracts.EngineInfoDto
import com.worx.contracts.FrameRenderParamsDto
import com.worx.contracts.HistoryRowDto
import com.worx.contracts.HistorySourceDto
import com.worx.contracts.HitTestResultDto
import com.worx.contracts.IconPackManifestDto
import com.worx.contracts.LayerRowDto
import com.worx.contracts.McpPatchResultDto
import com.worx.contracts.RectDto
import com.worx.contracts.SnapGuideDto
import com.worx.contracts.StudioMode
import com.worx.contracts.TokenBlastRadiusDto
import com.worx.contracts.ToolId
import com.worx.contracts.WidthStopDto
import com.worx.linoworx.state.LinoWorxViewModel
import com.worx.linoworx.state.StudioScreen
import com.worx.linoworx.state.isRedlineKindIcon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * End-to-end user-session coverage through [LinoWorxViewModel] against an in-memory scene engine:
 * launch fit → ink creation → CSS accept/reject → redline pin delete/undo → zoom & center
 * controls → mode parity → .worx save/load round-trip → bundle export handoff.
 */
class LinoWorxEndToEndTest {

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        testScope.cancel()
    }

    private fun newViewModel(): Pair<LinoWorxViewModel, InMemorySceneGateway> {
        val gateway = InMemorySceneGateway()
        return LinoWorxViewModel(engine = gateway, coroutineScopeOverride = testScope) to gateway
    }

    private fun newViewModel(gateway: InMemorySceneGateway): Pair<LinoWorxViewModel, InMemorySceneGateway> =
        LinoWorxViewModel(engine = gateway, coroutineScopeOverride = testScope) to gateway

    @Test
    fun `complete session - fit, ink, css, redline delete undo, zoom, modes, save round trip`() {
        val (vm, gateway) = newViewModel()

        // 1. Launch framing: artboard (1200x800) fits into 2560x1600 view with 12% margin.
        vm.onViewportMeasured(2560, 1600)
        val expectedZoom = (1600f / 800f).coerceAtMost(2560f / 1200f) * 0.88f
        val fitted = vm.uiState.value.camera
        assertEquals(expectedZoom, fitted.zoom, 0.001f)
        assertEquals(1280f - expectedZoom * 600f, fitted.panX, 0.01f)
        assertEquals(800f - expectedZoom * 400f, fitted.panY, 0.01f)
        assertEquals(RectDto(0f, 0f, 2560f, 1600f), vm.uiState.value.viewport)

        // 2. Vector pen stroke creates an ink node visible in the frame + layers, bound to .ink.
        val revBefore = vm.uiState.value.revision
        vm.commitStylusStroke(
            StudioMode.VECTOR,
            ToolId.PEN,
            listOf(Triple(100f, 120f, 0.4f), Triple(140f, 180f, 0.8f), Triple(190f, 160f, 0.6f)),
        )
        val inkNode = gateway.nodes.values.single { it.name == "Ink Stroke" }
        assertTrue(inkNode.id > 0L)
        assertEquals("ink", inkNode.cssClass)
        assertFalse(inkNode.deleted)
        assertTrue("revision advanced after creation", vm.uiState.value.revision > revBefore)
        assertTrue(
            "ink node rendered",
            vm.uiState.value.drawCommands.any { commandBoundsFor(it) == inkNode.bounds && commandId(it) == inkNode.id },
        )
        assertTrue(vm.uiState.value.layerRows.any { it.nodeId == inkNode.id })

        // 3. Valid CSS applies; broken CSS reports diagnostics while the canvas keeps rendering.
        val commandsBeforeBadCss = vm.uiState.value.drawCommands
        vm.onCssTextChanged(":root { --accent: #FF8800; }")
        vm.flushCssDebounce()
        assertTrue(vm.uiState.value.cssDiagnostics.isEmpty())
        vm.onCssTextChanged(".card { padding: 12")
        vm.flushCssDebounce()
        assertTrue("broken CSS must surface at least one diagnostic", vm.uiState.value.cssDiagnostics.isNotEmpty())
        assertEquals("canvas keeps last valid frame", commandsBeforeBadCss, vm.uiState.value.drawCommands)
        assertTrue("last valid CSS state retained", gateway.appliedCss.contains(":root { --accent: #FF8800; }"))

        // 4. Redline pin lifecycle: create in AUDIT, delete via button parity action, undo restores.
        vm.switchMode(StudioMode.AUDIT)
        vm.commitStylusStroke(
            StudioMode.AUDIT,
            ToolId.REDLINE,
            listOf(Triple(40f, 40f, 0.5f), Triple(90f, 70f, 0.5f), Triple(130f, 50f, 0.5f)),
        )
        val pinRow = vm.uiState.value.layerRows.single { isRedlineKindIcon(it.kindIcon) }
        assertTrue(vm.uiState.value.isDirty)

        vm.deleteNodes(listOf(pinRow.nodeId))
        assertFalse("pin removed from layer rows", vm.uiState.value.layerRows.any { it.nodeId == pinRow.nodeId })
        assertNotNull("delete shows an undo notice", vm.uiState.value.noticeText)

        vm.undo()
        assertTrue("undo restores the pin", vm.uiState.value.layerRows.any { it.nodeId == pinRow.nodeId })
        assertTrue(
            "restored pin renders a badge",
            vm.uiState.value.drawCommands.any { it is DrawCommandDto.DrawPinBadge && it.nodeId == pinRow.nodeId },
        )

        // 5. Tap-select through engine hit test, then explicit canvas controls.
        vm.handleCanvasTap(inkNode.bounds.x + 1f, inkNode.bounds.y + 1f)
        assertEquals(setOf(inkNode.id), vm.uiState.value.selectedNodeIds)

        vm.setZoomPreset(1f)
        assertEquals(1f, vm.uiState.value.camera.zoom, 0.001f)

        vm.centerSelection()
        val centered = vm.uiState.value.camera
        assertEquals(1f, centered.zoom, 0.001f)
        assertEquals(
            1280f - centered.zoom * (inkNode.bounds.x + inkNode.bounds.width / 2f),
            centered.panX,
            0.01f,
        )
        assertEquals(
            800f - centered.zoom * (inkNode.bounds.y + inkNode.bounds.height / 2f),
            centered.panY,
            0.01f,
        )

        // 6. Fit pill reframes the artboard; a user gesture locks out automatic fits.
        assertTrue(vm.requestFitToContent())
        assertEquals(expectedZoom, vm.uiState.value.camera.zoom, 0.001f)
        val manual = CameraStateDto(panX = -120f, panY = -60f, zoom = 0.5f)
        vm.userAdjustCamera(manual)
        vm.onViewportMeasured(2560, 1440)
        assertEquals("auto-fit must not override user camera", manual, vm.uiState.value.camera)

        // 7. All modes share the camera verbatim; CSS dock only auto-opens in CODE; no ghost pills.
        listOf(StudioMode.VECTOR, StudioMode.LAYOUT, StudioMode.AUDIT, StudioMode.EXPORT).forEach { mode ->
            vm.switchMode(mode)
            assertEquals("camera shared across modes", manual, vm.uiState.value.camera)
            assertFalse("no ghost CSS dock in ${mode.name}", vm.uiState.value.isCssDockExpanded)
            assertNull("manual switches never leave a return pill", vm.uiState.value.previousMode)
        }
        vm.switchMode(StudioMode.CODE)
        assertTrue("CODE auto-docks CSS", vm.uiState.value.isCssDockExpanded)
        assertEquals(manual, vm.uiState.value.camera)

        // 8. Inspector jump sets the return pill; back restores it.
        vm.switchMode(StudioMode.LAYOUT)
        vm.jumpToCodeForCss()
        assertEquals(StudioMode.LAYOUT, vm.uiState.value.previousMode)
        vm.returnToPreviousMode()
        assertEquals(StudioMode.LAYOUT, vm.uiState.value.activeMode)
        assertNull(vm.uiState.value.previousMode)

        // 9. .worx save/load round-trip preserves the scene and re-fits (overriding user camera).
        val shapeCount = gateway.nodes.values.count { !it.deleted }
        vm.saveWorx("/tmp/session.worx")
        vm.deleteNodes(vm.uiState.value.layerRows.filter { it.nodeId != 1L }.map { it.nodeId })
        assertTrue(vm.uiState.value.layerRows.none { it.nodeId == inkNode.id })
        assertTrue(vm.loadWorx("/tmp/session.worx"))
        assertEquals(shapeCount, gateway.nodes.values.count { !it.deleted })
        assertEquals("/tmp/session.worx", vm.uiState.value.activeDocumentPath)
        assertFalse("loaded doc is clean", vm.uiState.value.isDirty)
        val refitZoom = (1440f / 800f).coerceAtMost(2560f / 1200f) * 0.88f
        assertEquals("re-fit on load overrides user camera", refitZoom, vm.uiState.value.camera.zoom, 0.001f)

        // 10. Bundle export fills the handoff preview and opens the bridge drawer.
        vm.exportOpenCodeBundle()
        assertTrue(vm.uiState.value.handoffPromptPreview.contains("handoff"))
        assertTrue(vm.uiState.value.isBridgeDrawerOpen)
        assertEquals("<svg></svg>", gateway.exportSvg(null))
    }

    @Test
    fun `clearAllRedlines removes every pin in one pass and undo restores at least one`() {
        val (vm, gateway) = newViewModel()
        vm.switchMode(StudioMode.AUDIT)
        val stroke = listOf(Triple(10f, 10f, 0.5f), Triple(30f, 26f, 0.5f), Triple(52f, 12f, 0.5f))
        vm.commitStylusStroke(StudioMode.AUDIT, ToolId.REDLINE, stroke)
        vm.commitStylusStroke(
            StudioMode.AUDIT,
            ToolId.REDLINE,
            stroke.map { Triple(it.first + 100f, it.second, it.third) },
        )
        assertEquals(2, vm.uiState.value.layerRows.count { isRedlineKindIcon(it.kindIcon) })

        vm.clearAllRedlines()

        assertEquals(0, gateway.nodes.values.count { !it.deleted && isRedlineKindIcon(it.kindIcon) })
        assertNotNull(vm.uiState.value.noticeText)
        vm.undo()
        assertTrue("undo restores at least one pin", vm.uiState.value.layerRows.any { isRedlineKindIcon(it.kindIcon) })
    }

    @Test
    fun `deleteNodes skips isolation root and clears removed ids from selection`() {
        val (vm, gateway) = newViewModel()
        val shape = gateway.createNode("Card", """{"type":"Rect"}""", null, RectDto(10f, 10f, 200f, 80f))
        vm.refreshSceneState()
        vm.selectNode(shape)
        vm.enterIsolation(1L, listOf("Playground"))

        vm.deleteNodes(listOf(shape, 1L, -5L))

        assertFalse("isolation root survives", gateway.nodes.getValue(1L).deleted)
        assertTrue("real node deleted", gateway.nodes.getValue(shape).deleted)
        assertEquals(emptySet<Long>(), vm.uiState.value.selectedNodeIds)
    }

    @Test
    fun `setZoomPreset clamps into router parity bounds`() {
        val (vm, _) = newViewModel()
        vm.onViewportMeasured(2560, 1600)

        vm.setZoomPreset(0.01f)
        assertEquals(0.1f, vm.uiState.value.camera.zoom, 0.0001f)
        vm.setZoomPreset(999f)
        assertEquals(32f, vm.uiState.value.camera.zoom, 0.0001f)
        vm.setZoomPreset(Float.NaN)
        assertEquals(32f, vm.uiState.value.camera.zoom, 0.0001f)
    }

    @Test
    fun `home gallery lifecycle - start on home, create spawns visible artboard, manage files`() {
        val projectsDir = java.nio.file.Files.createTempDirectory("linoworx-gallery").toFile()
        val gateway = InMemorySceneGateway(withPlayground = false)
        val vm = LinoWorxViewModel(engine = gateway, coroutineScopeOverride = testScope)

        // 1. Fresh launch lands on the Home gallery, not an empty canvas void.
        assertEquals(StudioScreen.HOME, vm.uiState.value.screen)
        assertTrue(vm.uiState.value.recentProjects.isEmpty())

        // 2. Capturing a blank template lets subsequent New Projects reset to a pristine scene.
        vm.captureBlankTemplate(File(projectsDir, "blank_session.worx").absolutePath)

        // 3. Creating a project spawns a visible artboard, auto-fits, and drops into the studio.
        val docPath = File(projectsDir, "Project 1.worx").absolutePath
        val artboardId = vm.createNewProject(docPath, widthPx = 1280f, heightPx = 800f)
        assertNotNull("artboard node created", artboardId)
        assertEquals(StudioScreen.STUDIO, vm.uiState.value.screen)
        assertEquals(setOf(artboardId), vm.uiState.value.selectedNodeIds)
        assertEquals("layers list is no longer empty", 1, vm.uiState.value.layerRows.size)
        assertEquals("artboard", vm.uiState.value.layerRows.single().kindIcon)
        assertEquals("saved to disk", docPath, vm.uiState.value.activeDocumentPath)
        assertFalse("saved project starts clean", vm.uiState.value.isDirty)
        assertTrue("artboard is centered by auto-fit", vm.uiState.value.camera.zoom > 0f)
        assertTrue("a document file now exists", File(docPath).exists())

        // 4. The gallery lists the just-saved project (blank template excluded).
        vm.refreshRecentProjects(projectsDir.absolutePath)
        assertEquals(listOf("Project 1"), vm.uiState.value.recentProjects.map { it.name })

        // 5. addLayer / addArtboard grow the layer tree and render new nodes.
        val revBeforeAdd = vm.uiState.value.revision
        val shapeId = vm.addLayer("shape")
        assertNotNull(shapeId)
        assertEquals(2, vm.uiState.value.layerRows.size)
        assertTrue("shape renders after creation", vm.uiState.value.drawCommands.any { commandId(it) == shapeId })
        assertTrue(vm.uiState.value.revision > revBeforeAdd)

        val secondArtboard = vm.addArtboard(1280f, 800f)
        assertNotNull(secondArtboard)
        assertEquals(3, vm.uiState.value.layerRows.size)
        // The second artboard is offset so it does not stack directly over the first.
        val secondBounds = gateway.nodes.getValue(secondArtboard!!).bounds
        assertTrue("artboards are offset, not overlapping", secondBounds.x > 0f)

        // 6. Frame and Text layer kinds map to engine kinds with bound CSS classes.
        val frameId = vm.addLayer("frame")
        val textId = vm.addLayer("text")
        assertEquals("frame", gateway.nodes.getValue(frameId!!).kindIcon)
        assertEquals("text", gateway.nodes.getValue(textId!!).kindIcon)
        assertEquals("text", gateway.nodes.getValue(textId).cssClass)

        // 7. goHome autosaves the active document and returns to the gallery.
        assertTrue("pending edits are dirty before home", vm.uiState.value.isDirty)
        vm.goHome()
        assertEquals(StudioScreen.HOME, vm.uiState.value.screen)
        assertFalse("autosave clears dirty", vm.uiState.value.isDirty)

        // 8. File management: duplicate, rename, delete all reflect in the gallery list.
        val duplicatePath = vm.duplicateProject(docPath)
        assertNotNull(duplicatePath)
        assertTrue(File(duplicatePath!!).exists())
        assertEquals(2, vm.uiState.value.recentProjects.size)

        vm.renameProject(docPath, "Logo Sheet")
        assertTrue(File(projectsDir, "Logo Sheet.worx").exists())
        assertFalse("old name removed after rename", File(docPath).exists())

        vm.deleteProject(duplicatePath)
        assertFalse("duplicate removed from disk", File(duplicatePath).exists())
        assertEquals(listOf("Logo Sheet"), vm.uiState.value.recentProjects.map { it.name })

        // 9. Reopening the saved project returns to the studio with its layers intact.
        val reopenPath = File(projectsDir, "Logo Sheet.worx").absolutePath
        assertTrue(vm.openProject(reopenPath))
        assertEquals(StudioScreen.STUDIO, vm.uiState.value.screen)
        assertTrue("reopened doc has layers", vm.uiState.value.layerRows.isNotEmpty())

        projectsDir.deleteRecursively()
    }

    private fun commandBoundsFor(command: DrawCommandDto): RectDto? = when (command) {
        is DrawCommandDto.PushClip -> command.bounds
        is DrawCommandDto.DrawText -> command.bounds
        is DrawCommandDto.PushLayerEffect -> command.bounds
        else -> null
    }

    private fun commandId(command: DrawCommandDto): Long = when (command) {
        is DrawCommandDto.PushClip -> command.nodeId
        else -> -1L
    }

    /** Minimal scene engine: live nodes, snapshot undo/redo, structural CSS validation, .worx journal. */
    private class InMemorySceneGateway(withPlayground: Boolean = true) : EngineGateway {
        data class SceneNode(
            val id: Long,
            val name: String,
            val kindIcon: String,
            var bounds: RectDto,
            var cssClass: String? = null,
            var deleted: Boolean = false,
        )

        private var nextId = 2L
        private var rev = 1L
        val appliedCss = mutableListOf<String>()
        val nodes = linkedMapOf<Long, SceneNode>()
        private val history = ArrayDeque<Map<Long, SceneNode>>()
        private var historyPointer = -1
        private val savedDocuments = mutableMapOf<String, List<SceneNode>>()

        init {
            if (withPlayground) {
                nodes[1L] = SceneNode(1L, "Playground Artboard", "artboard", RectDto(0f, 0f, 1200f, 800f))
            }
            pushHistory()
        }

        private fun snapshot(): Map<Long, SceneNode> =
            nodes.values.map { it.copy() }.associateBy { it.id }

        private fun pushHistory() {
            while (history.size - 1 > historyPointer) history.removeLast()
            history.addLast(snapshot())
            historyPointer = history.lastIndex
        }

        private fun allocate(node: SceneNode): Long {
            nodes[node.id] = node
            nextId += 1
            rev += 1
            pushHistory()
            return node.id
        }

        override fun getEngineInfo(): EngineInfoDto = EngineInfoDto(
            worxPlatformVer = "0.1.0",
            engineApiVersion = 1,
            containerVersion = 1,
            schemaVersion = 1,
            supportedTargetStacks = listOf("compose"),
            capabilities = listOf("vector", "layout", "style"),
        )

        override fun currentRevision(): Long = rev

        override fun createNode(name: String, kindJson: String, parentId: Long?, bounds: RectDto): Long {
            val kind = when {
                kindJson.contains("\"Artboard\"") -> "artboard"
                kindJson.contains("\"Frame\"") -> "frame"
                kindJson.contains("\"Text\"") -> "text"
                kindJson.contains("\"Path\"") -> "path"
                kindJson.contains("\"Shape\"") -> "shape"
                else -> "shape"
            }
            return allocate(SceneNode(nextId, name, kind, bounds))
        }

        override fun deleteNode(nodeId: Long) {
            val node = nodes[nodeId] ?: return
            if (node.deleted) return
            node.deleted = true
            rev += 1
            pushHistory()
        }

        override fun reparentNode(nodeId: Long, newParentId: Long?, newIndex: Int) {
            rev += 1
            pushHistory()
        }

        override fun applyCssSheet(css: String): CssApplyResultDto {
            val balanced = css.count { it == '{' } == css.count { it == '}' }
            return if (balanced) {
                appliedCss.add(css)
                rev += 1
                pushHistory()
                CssApplyResultDto(accepted = true, revision = rev, diagnostics = emptyList())
            } else {
                CssApplyResultDto(
                    accepted = false,
                    revision = rev,
                    diagnostics = listOf(
                        CssDiagnosticDto(1, 1, "unclosed block or invalid declaration", CssDiagnosticSeverity.ERROR),
                    ),
                )
            }
        }

        override fun tokenBlastRadius(tokenName: String): TokenBlastRadiusDto =
            TokenBlastRadiusDto(tokenName, emptyList(), 0)

        override fun setWidthStop(nodeId: Long, stop: WidthStopDto, coalesceKey: Long?) { rev += 1 }

        override fun booleanOp(nodeA: Long, nodeB: Long, op: BooleanOpDto): Long =
            createNode("Boolean", """{"type":"Path"}""", null, nodes.getValue(nodeA).bounds)

        override fun applyTransformBatch(updates: List<Pair<Long, RectDto>>, coalesceKey: Long?) {
            updates.forEach { (id, bounds) -> nodes[id]?.bounds = bounds }
            rev += 1
            pushHistory()
        }

        override fun addAnnotation(
            targetNodeId: Long?,
            bounds: RectDto,
            category: String,
            note: String,
            strokePoints: List<Triple<Float, Float, Float>>,
        ): Long {
            val pinNumber = nodes.values.count { !it.deleted && it.kindIcon == "RedlineNote" } + 1
            return allocate(SceneNode(nextId, "Pin #$pinNumber", "RedlineNote", bounds))
        }

        override fun resolveAnnotation(nodeId: Long, resolved: Boolean, summary: String?) { rev += 1 }

        override fun importBundle(manifestJson: String, sceneJson: String, specCss: String): Long {
            rev += 1
            return rev
        }

        override fun exportOpenCodeBundle(targetStack: String, mode: String): BundleExportResultDto =
            BundleExportResultDto(
                bundleId = "e2e-bundle",
                files = mapOf(
                    "manifest.json" to "{\"bundleId\":\"e2e-bundle\"}",
                    "spec.css" to appliedCss.lastOrNull().orEmpty(),
                    "scene.json" to "{\"nodes\":${nodes.values.count { !it.deleted }}}",
                    "diff.json" to "{}",
                    "handoff_prompt.md" to "Implement this LinoWorx handoff bundle for target stack $targetStack.",
                ),
                revision = rev,
            )

        override fun hitTest(
            x: Float,
            y: Float,
            mode: StudioMode,
            zoom: Float,
            isolationRoot: Long?,
        ): HitTestResultDto? {
            val hit = nodes.values.lastOrNull { node ->
                !node.deleted &&
                    node.id != isolationRoot &&
                    x in node.bounds.x..(node.bounds.x + node.bounds.width) &&
                    y in node.bounds.y..(node.bounds.y + node.bounds.height)
            } ?: return null
            return HitTestResultDto(hit.id, 1, null, null, 0f)
        }

        override fun snapCandidates(bounds: RectDto, mode: StudioMode, zoom: Float, disabled: Boolean): List<SnapGuideDto> =
            emptyList()

        override fun renderFrame(params: FrameRenderParamsDto): List<DrawCommandDto> {
            val live = nodes.values.filter { !it.deleted }
            val clips = live.map { node ->
                DrawCommandDto.PushClip(node.id, node.bounds, FloatArray(8), null, isMask = false) as DrawCommandDto
            }
            val badges = live.filter { it.kindIcon == "RedlineNote" }
                .mapIndexed { index, node -> DrawCommandDto.DrawPinBadge(node.id, index + 1, node.bounds.x, node.bounds.y, resolved = false) }
            return clips + badges
        }

        override fun listLayerRows(mode: StudioMode): List<LayerRowDto> =
            nodes.values.filter { !it.deleted }.map { node ->
                LayerRowDto(
                    nodeId = node.id,
                    depth = 1,
                    isExpanded = true,
                    hasChildren = false,
                    kindIcon = node.kindIcon,
                    name = node.name,
                    cssClassChip = node.cssClass,
                    visible = true,
                    locked = false,
                    isMask = false,
                    hasMask = false,
                    hasEffects = false,
                    modifiedStatus = null,
                )
            }

        override fun listHistoryRows(): List<HistoryRowDto> =
            history.mapIndexed { index, _ ->
                HistoryRowDto(
                    id = index.toLong(),
                    label = "history $index",
                    source = HistorySourceDto.USER,
                    timestampMs = 0L,
                    isCurrent = index == historyPointer,
                    isOnActiveBranch = true,
                    branchCount = 1,
                    activeBranchIndex = 0,
                )
            }

        override fun undo(): String? {
            if (historyPointer <= 0) return null
            historyPointer -= 1
            restore(historyPointer)
            return "history $historyPointer"
        }

        override fun redo(): String? {
            if (historyPointer >= history.lastIndex) return null
            historyPointer += 1
            restore(historyPointer)
            return "history $historyPointer"
        }

        private fun restore(index: Int) {
            val target = history[index]
            nodes.clear()
            target.values.forEach { nodes[it.id] = it.copy() }
            nextId = (nodes.keys.maxOrNull() ?: 0L) + 1
            rev += 1
        }

        override fun cycleFuture(): Long? = null

        override fun scrubHistory(targetId: Long?) {
            if (targetId != null && targetId in history.indices) {
                historyPointer = targetId.toInt()
                restore(historyPointer)
            }
        }

        override fun applyMcpBatch(baseRev: Long, opsJson: String, label: String): McpPatchResultDto {
            if (baseRev != rev) {
                return McpPatchResultDto(applied = false, currentRevision = rev, conflictDiffJson = "{}", summary = "conflict")
            }
            Regex(""""node_id":(\d+)[^\]]*?"css_class":"([^"]+)"""")
                .findAll(opsJson)
                .forEach { match ->
                    nodes[match.groupValues[1].toLong()]?.cssClass = match.groupValues[2]
                }
            rev += 1
            pushHistory()
            return McpPatchResultDto(applied = true, currentRevision = rev, conflictDiffJson = null, summary = label)
        }

        override fun ingestIconSvg(svgContent: String, packId: String, iconName: String): IconPackManifestDto =
            IconPackManifestDto(1, packId, packId, "svg", emptyList())

        override fun saveWorx(targetPath: String): Boolean {
            savedDocuments[targetPath] = nodes.values.filter { !it.deleted }.map { it.copy() }
            // Mirror the container to disk so gallery file ops (rename/duplicate/delete) are real.
            runCatching {
                val file = File(targetPath)
                file.parentFile?.mkdirs()
                file.writeText(
                    buildString {
                        savedDocuments.getValue(targetPath).forEach { node ->
                            appendLine("${node.id}|${node.name}|${node.kindIcon}|${node.bounds.x},${node.bounds.y},${node.bounds.width},${node.bounds.height}")
                        }
                    },
                )
            }
            return true
        }

        override fun loadWorx(sourcePath: String): Boolean {
            val saved = savedDocuments[sourcePath]
                ?: runCatching {
                    File(sourcePath).takeIf { it.exists() }?.readLines()?.mapNotNull { line ->
                        val parts = line.split('|')
                        if (parts.size < 4) return@mapNotNull null
                        val rect = parts[3].split(',').map { it.toFloat() }
                        SceneNode(parts[0].toLong(), parts[1], parts[2], RectDto(rect[0], rect[1], rect[2], rect[3]))
                    }
                }.getOrNull()
                ?: return false
            nodes.clear()
            saved.forEach { nodes[it.id] = it.copy() }
            nextId = (nodes.keys.maxOrNull() ?: 0L) + 1
            rev += 1
            pushHistory()
            return true
        }

        override fun exportSvg(rootNodeId: Long?): String = "<svg></svg>"

        override fun recentErrors(): List<EngineErrorDto> = emptyList()
    }
}
