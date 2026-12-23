package com.worx.linoworx

import com.worx.contracts.BooleanOpDto
import com.worx.contracts.BundleExportResultDto
import com.worx.contracts.CameraStateDto
import com.worx.contracts.CssApplyResultDto
import com.worx.contracts.DrawCommandDto
import com.worx.contracts.EngineErrorDto
import com.worx.contracts.EngineGateway
import com.worx.contracts.EngineInfoDto
import com.worx.contracts.FrameRenderParamsDto
import com.worx.contracts.HistoryRowDto
import com.worx.contracts.HitTestResultDto
import com.worx.contracts.IconPackManifestDto
import com.worx.contracts.LayerRowDto
import com.worx.contracts.McpPatchResultDto
import com.worx.contracts.McpWriteRequest
import com.worx.contracts.RectDto
import com.worx.contracts.SnapGuideDto
import com.worx.contracts.StudioMode
import com.worx.contracts.TokenBlastRadiusDto
import com.worx.contracts.ToolId
import com.worx.contracts.WidthStopDto
import com.worx.linoworx.state.LinoWorxViewModel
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

class LinoWorxViewModelTest {

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        testScope.cancel()
    }

    @Test
    fun `switchMode aborts live gesture flushes pending CSS and preserves camera`() {
        val fakeEngine = RecordingEngineGateway()
        var abortCount = 0
        val vm = LinoWorxViewModel(
            engine = fakeEngine,
            onAbortLiveGesture = { abortCount++ },
            coroutineScopeOverride = testScope,
        )

        val expectedCamera = CameraStateDto(panX = 120f, panY = -45f, zoom = 2.5f, rotationDeg = 15f)
        vm.updateCamera(expectedCamera)
        vm.onStylusDown()
        vm.onCssTextChanged(":root { --accent: #FF3B30; }")

        vm.switchMode(StudioMode.CODE)

        assertEquals("Expected live gesture abort on mode switch", 1, abortCount)
        assertEquals("Expected pending CSS to flush on mode switch", 1, fakeEngine.appliedCssSheets.size)
        assertEquals(":root { --accent: #FF3B30; }", fakeEngine.appliedCssSheets.first())
        assertEquals("Expected shared camera preserved across mode switch", expectedCamera, vm.uiState.value.camera)
        assertEquals(StudioMode.CODE, vm.uiState.value.activeMode)
        assertNull("Manual mode taps must not populate the return pill", vm.uiState.value.previousMode)
        assertTrue("Expected CSS dock auto-expanded in CODE mode", vm.uiState.value.isCssDockExpanded)
    }

    @Test
    fun `manual switch out of CODE collapses a dock left open from an inspector jump`() {
        val vm = LinoWorxViewModel(
            engine = RecordingEngineGateway(),
            coroutineScopeOverride = testScope,
        )
        vm.switchMode(StudioMode.LAYOUT)
        vm.setCssDockExpanded(true)
        assertTrue(vm.uiState.value.isCssDockExpanded)

        vm.switchMode(StudioMode.VECTOR)

        assertFalse("Stale CSS dock must not haunt other modes", vm.uiState.value.isCssDockExpanded)
    }

    @Test
    fun `inspector css jump records return pill and return clears it`() {
        val vm = LinoWorxViewModel(
            engine = RecordingEngineGateway(),
            coroutineScopeOverride = testScope,
        )
        vm.switchMode(StudioMode.LAYOUT)

        vm.jumpToCodeForCss()

        assertEquals(StudioMode.CODE, vm.uiState.value.activeMode)
        assertEquals(StudioMode.LAYOUT, vm.uiState.value.previousMode)
        assertTrue(vm.uiState.value.isCssDockExpanded)

        vm.returnToPreviousMode()

        assertEquals(StudioMode.LAYOUT, vm.uiState.value.activeMode)
        assertNull("Return pill clears after use", vm.uiState.value.previousMode)
    }

    @Test
    fun `viewport measurement fits artboard bounds centered before any user gesture`() {
        val artboard = RectDto(0f, 0f, 1200f, 800f)
        val commands = listOf(
            DrawCommandDto.PushClip(
                nodeId = 1L,
                bounds = artboard,
                cornerRadii = FloatArray(8),
                path = null,
                isMask = false,
            ),
        )
        val vm = LinoWorxViewModel(
            engine = RecordingEngineGateway(renderCommands = commands),
            coroutineScopeOverride = testScope,
        )

        vm.onViewportMeasured(2400, 1600)

        assertEquals(RectDto(0f, 0f, 2400f, 1600f), vm.uiState.value.viewport)
        val camera = vm.uiState.value.camera
        val expectedZoom = (2f * (1f - 0.12f))
        assertEquals(expectedZoom, camera.zoom, 0.001f)
        assertEquals(1200f - expectedZoom * 600f, camera.panX, 0.01f)
        assertEquals(800f - expectedZoom * 400f, camera.panY, 0.01f)
    }

    @Test
    fun `user camera gestures suppress later automatic fits`() {
        val commands = listOf(
            DrawCommandDto.PushClip(1L, RectDto(0f, 0f, 1200f, 800f), FloatArray(8), null, false),
        )
        val vm = LinoWorxViewModel(
            engine = RecordingEngineGateway(renderCommands = commands),
            coroutineScopeOverride = testScope,
        )
        val manual = CameraStateDto(panX = -300f, panY = -120f, zoom = 0.8f)
        vm.userAdjustCamera(manual)

        vm.onViewportMeasured(2400, 1600)

        assertEquals("Fitted camera must not override a user pan/zoom", manual, vm.uiState.value.camera)
    }

    @Test
    fun `pen stylus commit creates ink path node bound to css class`() {
        val fakeEngine = RecordingEngineGateway()
        val vm = LinoWorxViewModel(
            engine = fakeEngine,
            coroutineScopeOverride = testScope,
        )
        val points = listOf(
            Triple(10f, 20f, 0.5f),
            Triple(14f, 26f, 0.7f),
            Triple(20f, 30f, 0.9f),
        )

        vm.commitStylusStroke(StudioMode.VECTOR, ToolId.PEN, points)

        assertEquals(1, fakeEngine.createdNodes.size)
        val (name, kindJson, _, bounds) = fakeEngine.createdNodes.single()
        assertEquals("Ink Stroke", name)
        assertTrue(kindJson.contains("\"type\":\"Path\""))
        assertTrue(kindJson.contains("width_stops"))
        assertEquals(RectDto(10f, 20f, 10f, 10f), bounds)
        assertTrue(fakeEngine.mcpOps.any { it.contains("set_css_class") && it.contains("\"ink\"") })
    }

    @Test
    fun `audit redline commit stores stroke via annotation api`() {
        val fakeEngine = RecordingEngineGateway()
        val vm = LinoWorxViewModel(
            engine = fakeEngine,
            coroutineScopeOverride = testScope,
        )
        val points = listOf(
            Triple(5f, 5f, 0.4f),
            Triple(15f, 9f, 0.6f),
            Triple(25f, 5f, 0.8f),
        )

        vm.commitStylusStroke(StudioMode.AUDIT, ToolId.REDLINE, points)

        val annotation = fakeEngine.annotations.single()
        assertEquals("redline", annotation.first)
        assertEquals(points, annotation.second)
    }

    @Test
    fun `select tool stylus tap resolves through engine hit test`() {
        val fakeEngine = RecordingEngineGateway(
            hitResult = HitTestResultDto(nodeId = 77L, hitKindMask = 1, anchorIndex = null, widthStopIndex = null, distance = 0f),
        )
        val vm = LinoWorxViewModel(
            engine = fakeEngine,
            coroutineScopeOverride = testScope,
        )

        vm.handleCanvasTap(310.5f, 220.25f)

        assertEquals(setOf(77L), vm.uiState.value.selectedNodeIds)
        assertEquals(listOf(Triple(310.5f, 220.25f, StudioMode.VECTOR)), fakeEngine.hitTests)
    }

    @Test
    fun `mcp writes queue while stylus is down and apply as review banner on stylus up`() {
        val fakeEngine = RecordingEngineGateway(5L)
        val vm = LinoWorxViewModel(
            engine = fakeEngine,
            coroutineScopeOverride = testScope,
        )

        vm.onStylusDown()
        val deferred = vm.enqueueOrApplyMcpWrite(
            McpWriteRequest(
                toolName = "linoworx_patch_css",
                baseRev = 5L,
                payloadJson = "[]",
                label = "Apply card spacing",
            ),
        )

        assertNull("MCP write should be queued while stylus is down", deferred)
        assertEquals(1, vm.uiState.value.pendingMcpCount)
        assertEquals(0, fakeEngine.mcpBatches.size)

        vm.onStylusUp()

        assertEquals(0, vm.uiState.value.pendingMcpCount)
        assertEquals(1, fakeEngine.mcpBatches.size)
        assertNotNull("Expected non-blocking review banner after MCP apply", vm.uiState.value.mcpReviewBanner)
        assertEquals("Apply card spacing", vm.uiState.value.mcpReviewBanner?.summary)
        assertEquals(6L, vm.uiState.value.revision)
    }

    private class RecordingEngineGateway(
        private var rev: Long = 1L,
        private val renderCommands: List<DrawCommandDto> = emptyList(),
        private val hitResult: HitTestResultDto? = null,
    ) : EngineGateway {
        val appliedCssSheets = mutableListOf<String>()
        val mcpBatches = mutableListOf<String>()
        val mcpOps = mutableListOf<String>()
        val createdNodes = mutableListOf<CreatedNode>()
        val annotations = mutableListOf<Pair<String, List<Triple<Float, Float, Float>>>>()
        val hitTests = mutableListOf<Triple<Float, Float, StudioMode>>()

        data class CreatedNode(
            val name: String,
            val kindJson: String,
            val parentId: Long?,
            val bounds: RectDto,
        )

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
            createdNodes.add(CreatedNode(name, kindJson, parentId, bounds))
            return ++rev
        }
        override fun deleteNode(nodeId: Long) { rev++ }
        override fun reparentNode(nodeId: Long, newParentId: Long?, newIndex: Int) { rev++ }

        override fun applyCssSheet(css: String): CssApplyResultDto {
            appliedCssSheets.add(css)
            rev++
            return CssApplyResultDto(accepted = true, revision = rev, diagnostics = emptyList())
        }

        override fun tokenBlastRadius(tokenName: String): TokenBlastRadiusDto =
            TokenBlastRadiusDto(tokenName, emptyList(), 0)

        override fun setWidthStop(nodeId: Long, stop: WidthStopDto, coalesceKey: Long?) { rev++ }
        override fun booleanOp(nodeA: Long, nodeB: Long, op: BooleanOpDto): Long = ++rev
        override fun applyTransformBatch(updates: List<Pair<Long, RectDto>>, coalesceKey: Long?) { rev++ }
        override fun addAnnotation(
            targetNodeId: Long?,
            bounds: RectDto,
            category: String,
            note: String,
            strokePoints: List<Triple<Float, Float, Float>>,
        ): Long {
            annotations.add(category to strokePoints)
            return ++rev
        }

        override fun resolveAnnotation(nodeId: Long, resolved: Boolean, summary: String?) { rev++ }
        override fun importBundle(manifestJson: String, sceneJson: String, specCss: String): Long = ++rev
        override fun exportOpenCodeBundle(targetStack: String, mode: String): BundleExportResultDto =
            BundleExportResultDto("b", emptyMap(), rev)

        override fun hitTest(x: Float, y: Float, mode: StudioMode, zoom: Float, isolationRoot: Long?): HitTestResultDto? {
            hitTests.add(Triple(x, y, mode))
            return hitResult
        }

        override fun snapCandidates(bounds: RectDto, mode: StudioMode, zoom: Float, disabled: Boolean): List<SnapGuideDto> = emptyList()
        override fun renderFrame(params: FrameRenderParamsDto): List<DrawCommandDto> = renderCommands
        override fun listLayerRows(mode: StudioMode): List<LayerRowDto> = emptyList()
        override fun listHistoryRows(): List<HistoryRowDto> = emptyList()
        override fun undo(): String? = null
        override fun redo(): String? = null
        override fun cycleFuture(): Long? = null
        override fun scrubHistory(targetId: Long?) = Unit

        override fun applyMcpBatch(baseRev: Long, opsJson: String, label: String): McpPatchResultDto {
            mcpBatches.add(label)
            mcpOps.add(opsJson)
            return if (baseRev == rev) {
                rev++
                McpPatchResultDto(applied = true, currentRevision = rev, conflictDiffJson = null, summary = label)
            } else {
                McpPatchResultDto(applied = false, currentRevision = rev, conflictDiffJson = "{}", summary = "conflict")
            }
        }

        override fun ingestIconSvg(svgContent: String, packId: String, iconName: String): IconPackManifestDto =
            IconPackManifestDto(1, packId, packId, "svg", emptyList())

        override fun saveWorx(targetPath: String): Boolean = true
        override fun loadWorx(sourcePath: String): Boolean = true
        override fun exportSvg(rootNodeId: Long?): String = "<svg/>"
        override fun recentErrors(): List<EngineErrorDto> = emptyList()
    }
}
