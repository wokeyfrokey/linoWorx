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
import com.worx.contracts.WidthStopDto
import com.worx.linoworx.state.LinoWorxViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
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
        assertEquals(StudioMode.VECTOR, vm.uiState.value.previousMode)
        assertTrue("Expected CSS dock auto-expanded in CODE mode", vm.uiState.value.isCssDockExpanded)
    }

    @Test
    fun `mcp writes queue while stylus is down and apply as review banner on stylus up`() {
        val fakeEngine = RecordingEngineGateway(initialRevision = 5L)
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
    ) : EngineGateway {
        val appliedCssSheets = mutableListOf<String>()
        val mcpBatches = mutableListOf<String>()

        override fun getEngineInfo(): EngineInfoDto = EngineInfoDto(
            worxPlatformVer = "0.1.0",
            engineApiVersion = 1,
            containerVersion = 1,
            schemaVersion = 1,
            supportedTargetStacks = listOf("compose"),
            capabilities = listOf("vector", "layout", "style"),
        )

        override fun currentRevision(): Long = rev
        override fun createNode(name: String, kindJson: String, parentId: Long?, bounds: RectDto): Long = ++rev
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
        ): Long = ++rev

        override fun resolveAnnotation(nodeId: Long, resolved: Boolean, summary: String?) { rev++ }
        override fun importBundle(manifestJson: String, sceneJson: String, specCss: String): Long = ++rev
        override fun exportOpenCodeBundle(targetStack: String, mode: String): BundleExportResultDto =
            BundleExportResultDto("b", emptyMap(), rev)

        override fun hitTest(x: Float, y: Float, mode: StudioMode, zoom: Float, isolationRoot: Long?): HitTestResultDto? = null
        override fun snapCandidates(bounds: RectDto, mode: StudioMode, zoom: Float, disabled: Boolean): List<SnapGuideDto> = emptyList()
        override fun renderFrame(params: FrameRenderParamsDto): List<DrawCommandDto> = emptyList()
        override fun listLayerRows(mode: StudioMode): List<LayerRowDto> = emptyList()
        override fun listHistoryRows(): List<HistoryRowDto> = emptyList()
        override fun undo(): String? = null
        override fun redo(): String? = null
        override fun cycleFuture(): Long? = null
        override fun scrubHistory(targetId: Long?) = Unit

        override fun applyMcpBatch(baseRev: Long, opsJson: String, label: String): McpPatchResultDto {
            mcpBatches.add(label)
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
