package com.worx.linoworx.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.worx.contracts.BooleanOpDto
import com.worx.contracts.BridgeConnectionStatus
import com.worx.contracts.CameraStateDto
import com.worx.contracts.ColorSpaceDto
import com.worx.contracts.CssDiagnosticDto
import com.worx.contracts.DrawCommandDto
import com.worx.contracts.EngineErrorDto
import com.worx.contracts.EngineGateway
import com.worx.contracts.EngineInfoDto
import com.worx.contracts.FrameRenderParamsDto
import com.worx.contracts.Handedness
import com.worx.contracts.HistoryRowDto
import com.worx.contracts.IconPackManifestDto
import com.worx.contracts.LayerRowDto
import com.worx.contracts.McpPatchResultDto
import com.worx.contracts.McpWriteRequest
import com.worx.contracts.MentalModelPreset
import com.worx.contracts.ModeRegistry
import com.worx.contracts.OnboardingState
import com.worx.contracts.PlaygroundQuest
import com.worx.contracts.PressureCurve
import com.worx.contracts.RectDto
import com.worx.contracts.StudioEvent
import com.worx.contracts.StudioMode
import com.worx.contracts.TokenBlastRadiusDto
import com.worx.contracts.ToolId
import com.worx.contracts.WidthStopDto
import com.worx.devtools.DiagnosticRingBuffer
import com.worx.devtools.GitHubReleaseUpdater
import com.worx.devtools.PerformanceMetricsSnapshot
import com.worx.devtools.ReleaseVersionInfo
import com.worx.editor.CssDebounceController
import com.worx.input.ModifierState
import com.worx.opencode.McpReviewBannerState
import com.worx.render.FrameRateCoordinator
import com.worx.ui.components.InspectorDrawerTab
import com.worx.ui.components.InspectorSummaryState
import com.worx.ui.components.NamedSnapshotItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.ArrayDeque

/** Keep in sync with `InputGestureRouter`'s MIN/MAX zoom so a fitted camera stays gesture-reachable. */
private const val MIN_CAMERA_ZOOM = 0.1f
private const val MAX_CAMERA_ZOOM = 32f

/** Which full-screen surface the shell shows: the project gallery or the canvas studio. */
enum class StudioScreen {
    HOME,
    STUDIO,
}

/** One `.worx` file entry rendered by the Home gallery grid. */
data class ProjectSummary(
    val name: String,
    val path: String,
    val lastModifiedMs: Long,
    val sizeBytes: Long,
)

/** Stylus strokes with at most this many captured points behave as taps (selection), not ink. */
private const val STROKE_TAP_MAX_POINTS = 4

/** Lifetime of the action-feedback notice banner. */
private const val NOTICE_TTL_MS = 4500L

/** Horizontal spacing between stacked artboards in world pixels. */
private const val ARTBOARD_GAP_PX = 80f

/** Kind-token match mirroring `LayerFilter.REDLINES` semantics (kept local: no ui-kit dep). */
internal fun isRedlineKindIcon(kindIcon: String): Boolean {
    val normalized = kindIcon.lowercase()
    return listOf("redline", "annotation", "pin", "note").any { normalized.contains(it) }
}

/**
 * Immutable UI state snapshot driving LinoWorx Compose chrome and `StudioCanvasView`.
 */
data class LinoWorxUiState(
    val engineInfo: EngineInfoDto = EngineInfoDto(
        worxPlatformVer = "0.1.0",
        engineApiVersion = 1,
        containerVersion = 1,
        schemaVersion = 1,
        supportedTargetStacks = listOf("compose", "qml", "godot", "web"),
        capabilities = listOf("vector", "layout", "style", "redline_audit"),
    ),
    val revision: Long = 0L,
    val activeMode: StudioMode = StudioMode.VECTOR,
    val previousMode: StudioMode? = null,
    val activeTool: ToolId = ToolId.SELECT,
    val selectedNodeIds: Set<Long> = emptySet(),
    val isolationRootId: Long? = null,
    val isolationBreadcrumb: List<String> = emptyList(),
    val camera: CameraStateDto = CameraStateDto(),
    val viewport: RectDto = RectDto(0f, 0f, 1920f, 1200f),
    val drawCommands: List<DrawCommandDto> = emptyList(),
    val layerRows: List<LayerRowDto> = emptyList(),
    val historyRows: List<HistoryRowDto> = emptyList(),
    val snapshots: List<NamedSnapshotItem> = emptyList(),
    val cssText: String = DEFAULT_STARTER_CSS,
    val cssDiagnostics: List<CssDiagnosticDto> = emptyList(),
    val tokenBlastRadius: TokenBlastRadiusDto? = null,
    val selectedCssClass: String? = null,
    val onboardingState: OnboardingState = OnboardingState(),
    val showPlaygroundHud: Boolean = false,
    val activeTipKey: String? = null,
    val isZenMode: Boolean = false,
    val isCommandPaletteVisible: Boolean = false,
    val isRightDrawerOpen: Boolean = true,
    val isCssDockExpanded: Boolean = false,
    val isBridgeDrawerOpen: Boolean = false,
    val isDevToolsOpen: Boolean = false,
    val isAssetShelfOpen: Boolean = false,
    val isHistoryDrawerOpen: Boolean = false,
    val isEditorFocused: Boolean = false,
    val isStylusDown: Boolean = false,
    val isDrawingActive: Boolean = false,
    val activeDrawerTab: InspectorDrawerTab = InspectorDrawerTab.INSPECT,
    val modifierState: ModifierState = ModifierState(),
    val bridgeStatus: BridgeConnectionStatus = BridgeConnectionStatus.OFFLINE,
    val selectedTargetStack: String = "compose",
    val diffPreview: String = "",
    val handoffPromptPreview: String = "",
    val mcpReviewBanner: McpReviewBannerState? = null,
    val pendingMcpCount: Int = 0,
    val colorSpace: ColorSpaceDto = ColorSpaceDto.SRGB,
    val effectQuality: Int = 2,
    val qualityOverride: Int? = null,
    val thermalHeadroom: Float = 0f,
    val metricsOverlayEnabled: Boolean = false,
    val metrics: PerformanceMetricsSnapshot = PerformanceMetricsSnapshot(),
    val recentErrors: List<EngineErrorDto> = emptyList(),
    val iconPacks: List<IconPackManifestDto> = emptyList(),
    val readyForOpenCode: Boolean = false,
    val underlayOpacity: Float = 0.5f,
    val updateStatusText: String = "",
    val isUpdateAvailable: Boolean = false,
    val isDownloadingUpdate: Boolean = false,
    val noticeText: String? = null,
    val screen: StudioScreen = StudioScreen.HOME,
    val recentProjects: List<ProjectSummary> = emptyList(),
    val activeDocumentPath: String? = null,
    val isDirty: Boolean = false,
) {
    fun toInspectorSummary(): InspectorSummaryState {
        val selectedRow = selectedNodeIds.firstOrNull()?.let { id ->
            layerRows.firstOrNull { it.nodeId == id }
        }
        return InspectorSummaryState(
            selectedNodeName = selectedRow?.name,
            cssClass = selectedRow?.cssClassChip ?: selectedCssClass,
            underlayOpacity = underlayOpacity,
            readyForOpenCode = readyForOpenCode,
            diffDeltaCount = if (diffPreview.isBlank()) 0 else 1,
        )
    }

    companion object {
        val DEFAULT_STARTER_CSS: String = """
            :root {
              --accent: #0A84FF;
              --space-lg: 24px;
            }
            .ink {
              stroke: #4DA3FF;
              stroke-width: 3px;
            }
            .shape {
              background-color: #3898FF;
            }
            .frame {
              background-color: #1B2029;
              stroke: #4A5568;
              stroke-width: 2px;
            }
            .text {
              color: #F3F4F6;
            }
        """.trimIndent()
    }
}

/**
 * Sole state coordinator bridging [EngineGateway] (via [LinoWorxEngineAdapter]) to Worx platform
 * UI modules, `CssDebounceController`, `DiagnosticRingBuffer`, and `FrameRateCoordinator`.
 */
class LinoWorxViewModel(
    val engine: EngineGateway = createDefaultEngineGateway(),
    val diagnosticRingBuffer: DiagnosticRingBuffer = DiagnosticRingBuffer(),
    private val frameRateCoordinator: FrameRateCoordinator? = null,
    private val onAbortLiveGesture: (() -> Unit)? = null,
    coroutineScopeOverride: CoroutineScope? = null,
) : ViewModel() {

    private val workScope: CoroutineScope = coroutineScopeOverride ?: viewModelScope

    private val _events = MutableSharedFlow<StudioEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<StudioEvent> = _events.asSharedFlow()

    private val pendingMcpQueue = ArrayDeque<McpWriteRequest>()

    private val _uiState = MutableStateFlow(LinoWorxUiState())
    val uiState: StateFlow<LinoWorxUiState> = _uiState.asStateFlow()

    /** True once a real canvas gesture moved the camera; suppresses further automatic fit passes. */
    private var cameraIsUserAdjusted: Boolean = false

    /** Invalidates the running [showNotice] auto-clear job when a newer notice arrives. */
    private var noticeSerial: Int = 0

    /** Saved pristine empty scene (set by [captureBlankTemplate]); enables true "New Project" resets. */
    private var blankTemplatePath: String? = null

    /** Last projects directory reported by the shell, for post-mutation gallery refreshes. */
    private var projectsDirPath: String? = null

    /** Cached `linoworx-dev-latest` discovery results consumed by [downloadAndStageUpdate]. */
    private var pendingReleaseMeta: String? = null
    private var pendingRemote: ReleaseVersionInfo? = null
    private var pendingPat: String? = null

    val cssDebounceController: CssDebounceController = CssDebounceController(
        scope = workScope,
        initialText = LinoWorxUiState.DEFAULT_STARTER_CSS,
        onApply = { css ->
            val result = engine.applyCssSheet(css)
            _uiState.update { state ->
                state.copy(
                    revision = result.revision,
                    cssDiagnostics = result.diagnostics,
                    isDirty = true,
                )
            }
            if (result.diagnostics.isEmpty() && result.accepted) {
                emitEvent(StudioEvent.CssAppliedValid(result.revision))
            } else if (result.diagnostics.isNotEmpty()) {
                emitEvent(StudioEvent.CssSyntaxError(result.diagnostics))
            }
            refreshSceneState()
            result
        },
    )

    init {
        val info = runCatching { engine.getEngineInfo() }.getOrElse { _uiState.value.engineInfo }
        _uiState.update { it.copy(engineInfo = info, revision = engine.currentRevision()) }
        refreshSceneState()
    }

    /**
     * Switches workspace mode following the locked cleanup sequence:
     * 1. Abort live gesture / front-buffer preview.
     * 2. Flush any pending CSS debounce edit immediately.
     * 3. Translate selection & default tool cleanly for the target mode.
     * 4. Preserve the shared camera verbatim.
     */
    fun switchMode(targetMode: StudioMode) {
        val current = _uiState.value
        if (current.activeMode == targetMode) return

        // 1. Abort live gesture / front-buffer preview.
        onAbortLiveGesture?.invoke()

        // 2. Flush pending CSS debounce edits before changing lenses.
        cssDebounceController.flushNow()

        // 3. Translate tool & selection cleanly for target mode while keeping valid node IDs.
        val spec = ModeRegistry[targetMode]
        val nextTool = spec?.defaultTool ?: ToolId.SELECT
        val liveNodeIds = engine.listLayerRows(targetMode).map { it.nodeId }.toSet()
        val preservedSelection = if (liveNodeIds.isEmpty()) {
            current.selectedNodeIds
        } else {
            current.selectedNodeIds.intersect(liveNodeIds)
        }

        // 4. Preserve camera verbatim; the return pill is reserved for inspector CSS jumps only and a
        //    manual mode tap collapses a CSS dock left open from a previous jump.
        _uiState.update { state ->
            state.copy(
                previousMode = null,
                activeMode = targetMode,
                activeTool = nextTool,
                selectedNodeIds = preservedSelection,
                isStylusDown = false,
                isDrawingActive = false,
                isCssDockExpanded = spec?.autoDockCssEditor == true,
                camera = current.camera,
            )
        }
        refreshSceneState()
        emitEvent(StudioEvent.ModeSwitched(from = current.activeMode, to = targetMode))
    }

    fun returnToPreviousMode() {
        _uiState.value.previousMode?.let { switchMode(it) }
    }

    fun selectTool(tool: ToolId, targetMode: StudioMode? = null) {
        if (targetMode != null && targetMode != _uiState.value.activeMode) {
            switchMode(targetMode)
        }
        _uiState.update { it.copy(activeTool = tool) }
    }

    fun updateCamera(camera: CameraStateDto) {
        _uiState.update { it.copy(camera = camera) }
        emitEvent(StudioEvent.CameraChanged(camera))
    }

    fun updateViewport(viewport: RectDto) {
        if (viewport == _uiState.value.viewport) return
        _uiState.update { it.copy(viewport = viewport) }
        refreshRenderFrame()
    }

    /**
     * Camera change originating from a real canvas gesture (via `InputGestureRouter` callbacks).
     * Marks the camera user-owned so automatic fitting stops overriding it, then applies it.
     */
    fun userAdjustCamera(camera: CameraStateDto) {
        cameraIsUserAdjusted = true
        updateCamera(camera)
    }

    /**
     * Reports the measured canvas size in physical view pixels so engine-side viewport culling
     * matches the renderer. While the camera has never been user-adjusted (and after every
     * document (re)load) the content is re-fitted into the safe viewport.
     */
    fun onViewportMeasured(widthPx: Int, heightPx: Int) {
        if (widthPx <= 0 || heightPx <= 0) return
        updateViewport(RectDto(0f, 0f, widthPx.toFloat(), heightPx.toFloat()))
        if (!cameraIsUserAdjusted) {
            fitCameraToContent()
        }
    }

    /**
     * Frames all currently rendered content (union of artboard/path bounds from the draw frame)
     * centered in the viewport with a [marginFraction] breathing gap.
     * Returns `false` when no finite content bounds are available yet.
     */
    fun fitCameraToContent(marginFraction: Float = 0.12f): Boolean {
        val state = _uiState.value
        val bounds = contentBoundsFromCommands(state.drawCommands) ?: return false
        val vw = state.viewport.width
        val vh = state.viewport.height
        if (vw <= 0f || vh <= 0f || bounds.width <= 0f || bounds.height <= 0f) return false
        val zoom = ((vw / bounds.width).coerceAtMost(vh / bounds.height) * (1f - marginFraction))
            .coerceIn(MIN_CAMERA_ZOOM, MAX_CAMERA_ZOOM)
        updateCamera(
            CameraStateDto(
                panX = vw / 2f - zoom * (bounds.x + bounds.width / 2f),
                panY = vh / 2f - zoom * (bounds.y + bounds.height / 2f),
                zoom = zoom,
                rotationDeg = 0f,
            ),
        )
        return true
    }

    /** AABB union of every positioned/bounded command in the submitted frame. */
    private fun contentBoundsFromCommands(commands: List<DrawCommandDto>): RectDto? {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE

        fun accept(x: Float, y: Float) {
            if (!x.isFinite() || !y.isFinite()) return
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }

        fun acceptRect(rect: RectDto) {
            accept(rect.x, rect.y)
            accept(rect.x + rect.width, rect.y + rect.height)
        }

        fun acceptPathCoords(coords: FloatArray) {
            var i = 0
            while (i + 1 < coords.size) {
                accept(coords[i], coords[i + 1])
                i += 2
            }
        }

        for (command in commands) {
            when (command) {
                is DrawCommandDto.PushClip -> acceptRect(command.bounds)
                is DrawCommandDto.PushLayerEffect -> acceptRect(command.bounds)
                is DrawCommandDto.DrawText -> acceptRect(command.bounds)
                is DrawCommandDto.FillPath -> acceptPathCoords(command.path.coords)
                is DrawCommandDto.StrokePath -> acceptPathCoords(command.path.coords)
                else -> Unit
            }
        }
        if (minX > maxX || minY > maxY) return null
        return RectDto(minX, minY, maxX - minX, maxY - minY)
    }

    /**
     * Resolves a canvas tap at world coordinates through the engine spatial index and syncs
     * the selection (empty set clears it).
     */
    fun handleCanvasTap(worldX: Float, worldY: Float) {
        val state = _uiState.value
        val hit = engine.hitTest(
            x = worldX,
            y = worldY,
            mode = state.activeMode,
            zoom = state.camera.zoom,
            isolationRoot = state.isolationRootId,
        )
        selectNode(hit?.nodeId)
    }

    /** Button/gesture entry for “Fit Artboard” (top-bar pill, menu, 2-finger double-tap). */
    fun requestFitToContent(): Boolean = fitCameraToContent()

    /**
     * Snaps the camera to [targetZoom] around the viewport center (rotation-independent at the
     * center point), used by the zoom pill menu (`100%`, `200%`).
     */
    fun setZoomPreset(targetZoom: Float) {
        val state = _uiState.value
        if (!targetZoom.isFinite() || targetZoom <= 0f) return
        val zoom = targetZoom.coerceIn(MIN_CAMERA_ZOOM, MAX_CAMERA_ZOOM)
        val cx = state.viewport.width / 2f
        val cy = state.viewport.height / 2f
        val current = state.camera
        val currentZoom = if (current.zoom.isFinite() && current.zoom > 0f) current.zoom else 1f
        updateCamera(
            current.copy(
                panX = cx - zoom * (cx - current.panX) / currentZoom,
                panY = cy - zoom * (cy - current.panY) / currentZoom,
                zoom = zoom,
            ),
        )
    }

    /** Pans (zoom unchanged) so the selection's world AABB centers in the viewport. */
    fun centerSelection() {
        val state = _uiState.value
        if (state.selectedNodeIds.isEmpty()) return
        val bounds = selectionBoundsWorld() ?: return
        if (bounds.width <= 0f || bounds.height <= 0f) return
        val camera = state.camera
        updateCamera(
            camera.copy(
                panX = state.viewport.width / 2f - camera.zoom * (bounds.x + bounds.width / 2f),
                panY = state.viewport.height / 2f - camera.zoom * (bounds.y + bounds.height / 2f),
            ),
        )
    }

    /** World-space AABB of everything drawn for the current selection, or null when unknown. */
    fun selectionBoundsWorld(): RectDto? {
        val state = _uiState.value
        if (state.selectedNodeIds.isEmpty()) return null
        return contentBoundsFromCommands(
            state.drawCommands.filter { commandNodeId(it) in state.selectedNodeIds },
        )
    }

    /** `nodeId` carried by any positioned draw command variant; -1 for structural pops. */
    private fun commandNodeId(command: DrawCommandDto): Long = when (command) {
        is DrawCommandDto.PushClip -> command.nodeId
        is DrawCommandDto.PushLayerEffect -> command.nodeId
        is DrawCommandDto.FillPath -> command.nodeId
        is DrawCommandDto.StrokePath -> command.nodeId
        is DrawCommandDto.DrawText -> command.nodeId
        is DrawCommandDto.DrawPinBadge -> command.nodeId
        else -> -1L
    }

    /**
     * Deletes [nodeIds] through the engine (single undoable step per node, replayable via
     * [undo]) and surfaces a "Deleted … · Undo" notice. Root/isolation ids are skipped.
     */
    fun deleteNodes(nodeIds: Collection<Long>) {
        val state = _uiState.value
        val targets = nodeIds.filter { it > 0L && it != state.isolationRootId }.distinct()
        if (targets.isEmpty()) return
        targets.forEach { engine.deleteNode(it) }
        _uiState.update {
            it.copy(
                revision = engine.currentRevision(),
                isDirty = true,
                selectedNodeIds = it.selectedNodeIds - targets.toSet(),
            )
        }
        refreshSceneState()
        showNotice(if (targets.size == 1) "Deleted 1 layer · tap Undo to restore" else "Deleted ${targets.size} layers · tap Undo to restore")
    }

    fun deleteSelected() = deleteNodes(_uiState.value.selectedNodeIds)

    /** Deletes every redline/annotation node currently listed by the engine for the mode. */
    fun clearAllRedlines() {
        val ids = engine.listLayerRows(_uiState.value.activeMode)
            .filter { isRedlineKindIcon(it.kindIcon) }
            .map { it.nodeId }
        if (ids.isEmpty()) {
            showNotice("No redlines to clear")
            return
        }
        deleteNodes(ids)
    }

    /** Ephemeral action-feedback banner; auto-clears after a few seconds. */
    fun showNotice(text: String) {
        _uiState.update { it.copy(noticeText = text) }
        noticeSerial += 1
        val serial = noticeSerial
        workScope.launch {
            kotlinx.coroutines.delay(NOTICE_TTL_MS)
            if (noticeSerial == serial) {
                _uiState.update { if (it.noticeText == text) it.copy(noticeText = null) else it }
            }
        }
    }

    fun dismissNotice() {
        noticeSerial += 1
        _uiState.update { it.copy(noticeText = null) }
    }

    // ---------------------------------------------------------------- projects & gallery

    /**
     * Captures the pristine empty engine scene as a reusable blank template (call once right
     * after startup, before the user creates anything). Subsequent `createNewProject` calls
     * load this file instead of mutating the still-populated live scene.
     */
    fun captureBlankTemplate(blankPath: String) {
        engine.applyCssSheet(LinoWorxUiState.DEFAULT_STARTER_CSS)
        if (engine.saveWorx(blankPath)) {
            blankTemplatePath = blankPath
        }
    }

    /** Creates a fresh document containing one visible artboard and enters the studio. */
    fun createNewProject(documentPath: String?, widthPx: Float = 1280f, heightPx: Float = 800f): Long? {
        blankTemplatePath?.let { engine.loadWorx(it) }
        engine.applyCssSheet(LinoWorxUiState.DEFAULT_STARTER_CSS)
        // Re-sync before addArtboard so it counts the reset document, not the previous one.
        refreshSceneState()
        val artboardId = addArtboard(widthPx, heightPx, recordNotice = false)
        var clean = false
        if (documentPath != null && engine.saveWorx(documentPath)) {
            _uiState.update { it.copy(activeDocumentPath = documentPath, isDirty = false) }
            clean = true
        }
        refreshSceneState()
        cameraIsUserAdjusted = false
        fitCameraToContent()
        selectNode(artboardId)
        goStudio()
        showNotice(
            if (clean) {
                "New project · Artboard ${widthPx.toInt()}×${heightPx.toInt()}"
            } else {
                "New artboard ${widthPx.toInt()}×${heightPx.toInt()} (unsaved)"
            },
        )
        return artboardId
    }

    /**
     * Adds another artboard to the live scene, offset right of every existing one so nothing
     * stacks invisibly. Returns the new node id.
     */
    fun addArtboard(widthPx: Float, heightPx: Float, recordNotice: Boolean = true): Long? {
        val existingArtboards = _uiState.value.layerRows.count { it.kindIcon.equals("artboard", ignoreCase = true) }
        val x = existingArtboards * (widthPx + ARTBOARD_GAP_PX)
        val id = engine.createNode(
            name = "Artboard ${existingArtboards + 1}",
            kindJson = """{"type":"Artboard","display_scale":1.0,"background_argb":4294967295}""",
            parentId = null,
            bounds = RectDto(x, 0f, widthPx, heightPx),
        )
        _uiState.update { it.copy(revision = engine.currentRevision(), isDirty = true) }
        refreshSceneState()
        selectNode(id)
        if (recordNotice) {
            showNotice("Added Artboard ${widthPx.toInt()}×${heightPx.toInt()}")
        }
        return id
    }

    /**
     * Creates a typed child layer (frame/shape/text) inside the first artboard, bound to a
     * visible starter class from [LinoWorxUiState.DEFAULT_STARTER_CSS].
     */
    fun addLayer(kind: String): Long? {
        val rows = _uiState.value.layerRows
        val parentArtboard = rows.firstOrNull { it.kindIcon.equals("artboard", ignoreCase = true) }?.nodeId
        val siblings = rows.count { it.nodeId != parentArtboard }
        val offset = 40f + (siblings % 6) * 28f
        val bounds = RectDto(offset, offset, 200f, 140f)
        val (name, kindJson, cssClass) = when (kind.lowercase()) {
            "frame" -> Triple("Frame ${siblings + 1}", """{"type":"Frame","is_slot":false}""", "frame")
            "text" -> Triple(
                "Text ${siblings + 1}",
                """{"type":"Text","text":"Hello LinoWorx","font_size":24.0}""",
                "text",
            )
            else -> Triple(
                "Shape ${siblings + 1}",
                """{"type":"Shape","shape_type":"Rectangle","corner_radii":[12.0,12.0,12.0,12.0]}""",
                "shape",
            )
        }
        val id = engine.createNode(name, kindJson, parentArtboard, bounds)
        engine.applyMcpBatch(
            baseRev = engine.currentRevision(),
            opsJson = """[{"op":"set_css_class","node_id":$id,"css_class":"$cssClass"}]""",
            label = "Bind .$cssClass class",
        )
        _uiState.update { it.copy(revision = engine.currentRevision(), isDirty = true) }
        refreshSceneState()
        selectNode(id)
        showNotice("Added ${name} · tap Undo to remove")
        return id
    }

    /** Opens a saved `.worx` document and enters the studio. */
    fun openProject(path: String): Boolean {
        val opened = loadWorx(path)
        if (!opened) {
            showNotice("Could not open ${File(path).name}")
        }
        return opened
    }

    /** Autosaves the active document (when known) and returns to the Home gallery. */
    fun goHome() {
        flushCssDebounce()
        val state = _uiState.value
        val path = state.activeDocumentPath
        if (state.isDirty && path != null && engine.saveWorx(path)) {
            _uiState.update { it.copy(isDirty = false) }
        }
        projectsDirPath?.let { refreshRecentProjects(it) }
        _uiState.update { it.copy(screen = StudioScreen.HOME) }
    }

    fun goStudio() {
        _uiState.update { it.copy(screen = StudioScreen.STUDIO) }
    }

    /** Rebuilds [LinoWorxUiState.recentProjects] from the projects directory (newest first). */
    fun refreshRecentProjects(projectsDirPath: String) {
        this.projectsDirPath = projectsDirPath
        val entries = File(projectsDirPath)
            .listFiles { file ->
                file.isFile && file.extension.equals("worx", ignoreCase = true) &&
                    !file.name.contains(".recovery") && !file.name.equals("blank_session.worx", ignoreCase = true)
            }
            ?.sortedByDescending { it.lastModified() }
            ?.map { ProjectSummary(it.nameWithoutExtension, it.absolutePath, it.lastModified(), it.length()) }
            .orEmpty()
        _uiState.update { it.copy(recentProjects = entries) }
    }

    fun deleteProject(path: String) {
        val file = File(path)
        val deleted = file.delete()
        File("$path.recovery").delete()
        if (_uiState.value.activeDocumentPath == path) {
            _uiState.update { it.copy(activeDocumentPath = null) }
        }
        showNotice(if (deleted) "Deleted ${file.nameWithoutExtension}" else "Could not delete ${file.name}")
        projectsDirPath?.let { refreshRecentProjects(it) }
    }

    fun renameProject(path: String, rawNewName: String) {
        val clean = rawNewName.trim().replace(Regex("""[\\/:*?"<>|]+"""), "_").ifBlank { "Untitled" }
        val target = File(File(path).parentFile, "$clean.worx")
        if (target.exists() || !File(path).renameTo(target)) {
            showNotice(if (target.exists()) "A project named \"$clean\" already exists" else "Rename failed")
            return
        }
        if (_uiState.value.activeDocumentPath == path) {
            _uiState.update { it.copy(activeDocumentPath = target.absolutePath) }
        }
        File("$path.recovery").renameTo(File("${target.absolutePath}.recovery"))
        showNotice("Renamed to ${target.nameWithoutExtension}")
        projectsDirPath?.let { refreshRecentProjects(it) }
    }

    fun duplicateProject(path: String): String? {
        val source = File(path)
        var candidate = File(source.parentFile, "${source.nameWithoutExtension} copy.worx")
        var counter = 2
        while (candidate.exists()) {
            candidate = File(source.parentFile, "${source.nameWithoutExtension} copy $counter.worx")
            counter += 1
        }
        return runCatching {
            candidate.writeBytes(source.readBytes())
            projectsDirPath?.let { refreshRecentProjects(it) }
            showNotice("Duplicated to ${candidate.nameWithoutExtension}")
            candidate.absolutePath
        }.getOrElse {
            showNotice("Duplicate failed: ${it.message}")
            null
        }
    }

    /**
     * Commits a finished stylus stroke (world-space points `Triple(x, y, pressure)`) into the
     * engine using the active mode/tool semantics:
     * - Audit/redline tools become undoable annotation strokes (`AnnotationAdded` drives the
     *   playground quest).
     * - Vector + Pen creates a variable-width `Path` node bound to the `.ink` CSS class.
     * - Short select-tool strokes fall back to tap selection.
     */
    fun commitStylusStroke(
        mode: StudioMode,
        tool: ToolId,
        worldPoints: List<Triple<Float, Float, Float>>,
        stylusButtonLatched: Boolean = false,
    ) {
        val pts = worldPoints
            .filter { it.first.isFinite() && it.second.isFinite() }
            .map { Triple(it.first, it.second, it.third.coerceIn(0f, 1f)) }
        if (pts.isEmpty()) return

        val minX = pts.minOf { it.first }
        val minY = pts.minOf { it.second }
        val maxX = pts.maxOf { it.first }
        val maxY = pts.maxOf { it.second }
        val bounds = RectDto(minX, minY, (maxX - minX).coerceAtLeast(0.5f), (maxY - minY).coerceAtLeast(0.5f))
        val state = _uiState.value

        val isRedline = mode == StudioMode.AUDIT ||
            tool == ToolId.REDLINE ||
            tool == ToolId.PIN_NOTE ||
            tool == ToolId.MEASURE
        when {
            isRedline -> {
                val id = engine.addAnnotation(
                    targetNodeId = state.isolationRootId,
                    bounds = bounds,
                    category = "redline",
                    note = if (stylusButtonLatched) "eraser-redline" else "",
                    strokePoints = pts,
                )
                _uiState.update { it.copy(revision = engine.currentRevision(), isDirty = true) }
                emitEvent(StudioEvent.AnnotationAdded(id, 0))
            }

            mode == StudioMode.VECTOR && tool == ToolId.PEN -> {
                val id = engine.createNode(
                    name = "Ink Stroke",
                    kindJson = buildInkPathJson(pts),
                    parentId = state.isolationRootId,
                    bounds = bounds,
                )
                engine.applyMcpBatch(
                    baseRev = engine.currentRevision(),
                    opsJson = """[{"op":"set_css_class","node_id":$id,"css_class":"ink"}]""",
                    label = "Bind .ink class",
                )
                _uiState.update {
                    it.copy(revision = engine.currentRevision(), isDirty = true)
                }
            }

            pts.size <= STROKE_TAP_MAX_POINTS -> handleCanvasTap(pts.first().first, pts.first().second)
            else -> Unit
        }
        refreshSceneState()
    }

    /** Serializes `NodeKind::Path` JSON (serde `tag = "type"`) with pressure-driven width stops. */
    private fun buildInkPathJson(pts: List<Triple<Float, Float, Float>>): String {
        val anchors = pts.joinToString(",") { p ->
            """{"x":${jsonNum(p.first)},"y":${jsonNum(p.second)}}"""
        }
        val stops = if (pts.size >= 2) {
            pts.mapIndexed { index, p ->
                val t = jsonNum(index.toFloat() / (pts.size - 1))
                val width = jsonNum(1.2f + 2.8f * p.third)
                """{"t":$t,"left_width":$width,"right_width":$width}"""
            }.joinToString(",")
        } else {
            ""
        }
        return """{"type":"Path","anchors":[$anchors],"closed":false,"width_stops":[$stops],""" +
            """"stroke_cap":"Round","stroke_join":"Round"}"""
    }

    private fun jsonNum(value: Float): String = ((value * 100f).toInt() / 100f).toString()

    /**
     * Inspector jump into the live CSS sheet: records a returnable mode pill, switches to Code,
     * and expands the dock. Manual [switchMode] taps clear the pill again.
     */
    fun jumpToCodeForCss() {
        val from = _uiState.value.activeMode
        if (from != StudioMode.CODE) {
            switchMode(StudioMode.CODE)
            _uiState.update { it.copy(previousMode = from) }
        }
        _uiState.update { it.copy(isCssDockExpanded = true) }
    }

    fun selectNode(nodeId: Long?) {
        val next = if (nodeId == null) emptySet() else setOf(nodeId)
        val cssClass = nodeId?.let { id ->
            _uiState.value.layerRows.firstOrNull { it.nodeId == id }?.cssClassChip
        }
        _uiState.update { it.copy(selectedNodeIds = next, selectedCssClass = cssClass) }
    }

    fun enterIsolation(nodeId: Long, breadcrumb: List<String>) {
        _uiState.update {
            it.copy(
                isolationRootId = nodeId,
                isolationBreadcrumb = breadcrumb,
            )
        }
        refreshRenderFrame()
        emitEvent(StudioEvent.IsolationEntered(nodeId))
    }

    fun exitIsolation() {
        if (_uiState.value.isolationRootId == null) return
        _uiState.update {
            it.copy(
                isolationRootId = null,
                isolationBreadcrumb = emptyList(),
            )
        }
        refreshRenderFrame()
        emitEvent(StudioEvent.IsolationExited)
    }

    fun onCssTextChanged(newText: String) {
        _uiState.update { it.copy(cssText = newText) }
        cssDebounceController.onTextChanged(newText)
    }

    fun flushCssDebounce() {
        cssDebounceController.flushNow()
    }

    fun inspectTokenBlastRadius(tokenName: String) {
        val radius = engine.tokenBlastRadius(tokenName)
        _uiState.update { it.copy(tokenBlastRadius = radius) }
    }

    fun onStylusDown() {
        _uiState.update { it.copy(isStylusDown = true, isDrawingActive = true) }
    }

    fun onStylusUp() {
        _uiState.update { it.copy(isStylusDown = false, isDrawingActive = false) }
        drainPendingMcpQueue()
    }

    /**
     * Submits an incoming MCP write request.
     * - While the stylus is down (`ACTION_MOVE`), queues the write so active strokes are never interrupted.
     * - On `ACTION_UP` (or immediately when stylus is idle), applies it as a single undoable batch
     *   and surfaces a non-blocking [McpReviewBannerState].
     */
    fun enqueueOrApplyMcpWrite(request: McpWriteRequest): McpPatchResultDto? {
        if (_uiState.value.isStylusDown) {
            pendingMcpQueue.addLast(request)
            _uiState.update { it.copy(pendingMcpCount = pendingMcpQueue.size) }
            return null
        }
        return applyMcpRequestNow(request)
    }

    private fun drainPendingMcpQueue() {
        while (pendingMcpQueue.isNotEmpty() && !_uiState.value.isStylusDown) {
            val next = pendingMcpQueue.removeFirst()
            applyMcpRequestNow(next)
        }
        _uiState.update { it.copy(pendingMcpCount = pendingMcpQueue.size) }
    }

    private fun applyMcpRequestNow(request: McpWriteRequest): McpPatchResultDto {
        val result = engine.applyMcpBatch(
            baseRev = request.baseRev,
            opsJson = request.payloadJson,
            label = request.label,
        )
        if (result.applied) {
            _uiState.update { state ->
                state.copy(
                    revision = result.currentRevision,
                    mcpReviewBanner = McpReviewBannerState(
                        summary = result.summary,
                        revision = result.currentRevision,
                        diffJson = result.conflictDiffJson,
                    ),
                    isDirty = true,
                )
            }
            refreshSceneState()
            emitEvent(StudioEvent.McpBatchApplied(result.currentRevision, result.summary))
        } else {
            _uiState.update { state ->
                state.copy(
                    revision = result.currentRevision,
                    diffPreview = result.conflictDiffJson.orEmpty(),
                )
            }
            emitEvent(StudioEvent.McpConflictDetected(request.baseRev, result.currentRevision))
        }
        return result
    }

    fun dismissMcpBanner() {
        _uiState.update { it.copy(mcpReviewBanner = null) }
    }

    fun undo() {
        val label = engine.undo()
        refreshSceneState()
        emitEvent(StudioEvent.UndoExecuted(label))
    }

    fun redo() {
        val label = engine.redo()
        refreshSceneState()
        emitEvent(StudioEvent.RedoExecuted(label))
    }

    fun cycleFuture() {
        engine.cycleFuture()
        refreshSceneState()
    }

    fun scrubHistory(targetId: Long?) {
        engine.scrubHistory(targetId)
        refreshSceneState()
    }

    fun setWidthStop(nodeId: Long, stop: WidthStopDto, coalesceKey: Long? = null) {
        engine.setWidthStop(nodeId, stop, coalesceKey)
        refreshSceneState()
        emitEvent(StudioEvent.WidthStopCommitted(nodeId, stop))
    }

    fun applyBooleanOp(op: BooleanOpDto) {
        val ids = _uiState.value.selectedNodeIds.toList()
        if (ids.size < 2) return
        engine.booleanOp(ids[0], ids[1], op)
        refreshSceneState()
    }

    fun exportOpenCodeBundle() {
        val state = _uiState.value
        val result = engine.exportOpenCodeBundle(
            targetStack = state.selectedTargetStack,
            mode = state.activeMode.name.lowercase(),
        )
        _uiState.update {
            it.copy(
                revision = result.revision,
                diffPreview = result.files["diff.json"].orEmpty(),
                handoffPromptPreview = result.files["handoff_prompt.md"].orEmpty(),
                isBridgeDrawerOpen = true,
            )
        }
    }

    fun saveWorx(targetPath: String): Boolean {
        cssDebounceController.flushNow()
        val ok = engine.saveWorx(targetPath)
        if (ok) {
            _uiState.update { it.copy(activeDocumentPath = targetPath, isDirty = false) }
        }
        return ok
    }

    fun loadWorx(sourcePath: String): Boolean {
        val ok = engine.loadWorx(sourcePath)
        if (ok) {
            _uiState.update {
                it.copy(activeDocumentPath = sourcePath, isDirty = false, screen = StudioScreen.STUDIO)
            }
            refreshSceneState()
            cameraIsUserAdjusted = false
            fitCameraToContent()
        }
        return ok
    }

    fun toggleZenMode() = _uiState.update { it.copy(isZenMode = !it.isZenMode) }
    fun setCommandPaletteVisible(visible: Boolean) = _uiState.update { it.copy(isCommandPaletteVisible = visible) }
    fun setEditorFocused(focused: Boolean) = _uiState.update { it.copy(isEditorFocused = focused) }
    fun setActiveDrawerTab(tab: InspectorDrawerTab) = _uiState.update { it.copy(activeDrawerTab = tab, isRightDrawerOpen = true) }
    fun setRightDrawerOpen(open: Boolean) = _uiState.update { it.copy(isRightDrawerOpen = open) }
    fun setBridgeDrawerOpen(open: Boolean) = _uiState.update { it.copy(isBridgeDrawerOpen = open) }
    fun setDevToolsOpen(open: Boolean) = _uiState.update { it.copy(isDevToolsOpen = open) }
    fun setAssetShelfOpen(open: Boolean) = _uiState.update { it.copy(isAssetShelfOpen = open) }
    fun setHistoryDrawerOpen(open: Boolean) = _uiState.update { it.copy(isHistoryDrawerOpen = open) }
    fun setCssDockExpanded(expanded: Boolean) = _uiState.update { it.copy(isCssDockExpanded = expanded) }
    fun setModifierState(state: ModifierState) = _uiState.update { it.copy(modifierState = state) }
    fun setTargetStack(stack: String) = _uiState.update { it.copy(selectedTargetStack = stack) }
    fun setUnderlayOpacity(opacity: Float) = _uiState.update { it.copy(underlayOpacity = opacity.coerceIn(0f, 1f)) }
    fun setReadyForOpenCode(ready: Boolean) = _uiState.update { it.copy(readyForOpenCode = ready) }
    fun setMetricsOverlayEnabled(enabled: Boolean) = _uiState.update { it.copy(metricsOverlayEnabled = enabled) }
    fun setColorSpace(colorSpace: ColorSpaceDto) = _uiState.update { it.copy(colorSpace = colorSpace) }
    fun setUpdateStatusText(text: String) = _uiState.update { it.copy(updateStatusText = text) }

    /**
     * Queries the rolling `linoworx-dev-latest` GitHub Release (REST API; repo is private,
     * so a read-only runtime PAT is required). Caches the raw release metadata + PAT so
     * [downloadAndStageUpdate] can fetch the APK asset without a second discovery round-trip.
     */
    fun checkForUpdate(runtimePat: String?, currentVersionCode: Int, currentShortSha: String) {
        setUpdateStatusText("Checking GitHub…")
        _uiState.update { it.copy(isUpdateAvailable = false) }
        workScope.launch {
            val releaseMeta = GitHubReleaseUpdater.fetchReleaseMeta(runtimePat = runtimePat?.ifBlank { null })
            val remote = releaseMeta
                ?.let { GitHubReleaseUpdater.fetchVersionJsonAsset(it, runtimePat?.ifBlank { null }) }
                ?.let { GitHubReleaseUpdater.parseVersionJson(it) }
            if (remote != null && GitHubReleaseUpdater.isUpdateAvailable(currentVersionCode, currentShortSha, remote)) {
                pendingReleaseMeta = releaseMeta
                pendingRemote = remote
                pendingPat = runtimePat?.ifBlank { null }
                _uiState.update {
                    it.copy(
                        isUpdateAvailable = true,
                        updateStatusText =
                            "Update available: #${remote.versionCode} (${remote.shortSha}) — tap Download & Install",
                    )
                }
            } else {
                pendingReleaseMeta = null
                pendingRemote = null
                setUpdateStatusText(
                    when {
                        remote == null && runtimePat.isNullOrBlank() ->
                            "Update check failed: repo is private, add a read-only PAT"
                        remote == null -> "Update check failed: network or GitHub error"
                        else -> "Up to date: #$currentVersionCode ($currentShortSha)"
                    },
                )
            }
        }
    }

    /**
     * Downloads the release APK into [cacheDirRoot]/updates, verifies its SHA-256 against the
     * `version.json` digest, and returns the staged file ready for a FileProvider install
     * hand-off. `null` means failure (the status text carries the reason).
     */
    suspend fun downloadAndStageUpdate(cacheDirRoot: File): File? {
        val remote = pendingRemote ?: return null
        val releaseMeta = pendingReleaseMeta ?: return null
        if (_uiState.value.isDownloadingUpdate) return null
        _uiState.update {
            it.copy(isDownloadingUpdate = true, updateStatusText = "Downloading #${remote.versionCode}…")
        }
        val dir = File(cacheDirRoot, "updates").apply { mkdirs() }
        val target = File(dir, remote.apkName)
        val ok = GitHubReleaseUpdater.downloadAsset(
            releaseMetaJson = releaseMeta,
            assetName = remote.apkName,
            targetFile = target,
            runtimePat = pendingPat,
            onProgress = { done, total ->
                val label = if (total != null && total > 0) {
                    "Downloading #${remote.versionCode}… ${(done * 100 / total).coerceIn(0, 100)}%"
                } else {
                    "Downloading #${remote.versionCode}… ${done / (1024 * 1024)} MB"
                }
                _uiState.update { it.copy(updateStatusText = label) }
            },
        )
        if (!ok) {
            _uiState.update {
                it.copy(isDownloadingUpdate = false, updateStatusText = "Download failed: network or GitHub error")
            }
            return null
        }
        val metadata = GitHubReleaseUpdater.prepareInstallIntentMetadata(target, remote.sha256)
        return if (metadata.checksumVerified) {
            _uiState.update {
                it.copy(
                    isDownloadingUpdate = false,
                    isUpdateAvailable = false,
                    updateStatusText = "Checksum verified — opening installer",
                )
            }
            target
        } else {
            target.delete()
            _uiState.update {
                it.copy(isDownloadingUpdate = false, updateStatusText = "Aborted: APK checksum mismatch")
            }
            null
        }
    }


    fun setQualityOverride(override: Int?) {
        frameRateCoordinator?.qualityOverride = override
        val effective = frameRateCoordinator?.effectiveQuality() ?: (override ?: _uiState.value.effectQuality)
        _uiState.update {
            it.copy(
                qualityOverride = override,
                effectQuality = effective,
                metrics = it.metrics.copy(
                    qualityOverride = override,
                    activeEffectQuality = effective,
                ),
            )
        }
        refreshRenderFrame()
    }

    fun updateThermalHeadroom(headroom: Float) {
        cssDebounceController.updateThermalHeadroom(headroom)
        val effective = frameRateCoordinator?.effectiveQuality() ?: _uiState.value.effectQuality
        _uiState.update {
            it.copy(
                thermalHeadroom = headroom,
                effectQuality = effective,
                metrics = it.metrics.copy(
                    thermalHeadroom = headroom,
                    activeEffectQuality = effective,
                ),
            )
        }
    }

    fun updateOnboardingState(transform: (OnboardingState) -> OnboardingState) {
        _uiState.update { it.copy(onboardingState = transform(it.onboardingState)) }
    }

    fun setPreset(preset: MentalModelPreset) = updateOnboardingState { it.copy(preset = preset) }
    fun setHandedness(handedness: Handedness) = updateOnboardingState { it.copy(handedness = handedness) }
    fun setPressureCalibration(min: Float, max: Float, curve: PressureCurve) =
        updateOnboardingState { it.copy(pressureMin = min, pressureMax = max, pressureCurve = curve) }

    fun completeFirstRun() = updateOnboardingState { it.copy(firstRunCompleted = true) }
    fun markQuestCompleted(quest: PlaygroundQuest) =
        updateOnboardingState { it.copy(completedQuests = it.completedQuests + quest) }
    fun dismissTip(tipKey: String) =
        updateOnboardingState { it.copy(seenTips = it.seenTips + tipKey) }
    fun disableTips() = updateOnboardingState { it.copy(tipsEnabled = false) }
    fun setShowPlaygroundHud(show: Boolean) = _uiState.update { it.copy(showPlaygroundHud = show) }

    fun recordEngineError(error: EngineErrorDto) {
        diagnosticRingBuffer.record(error)
        _uiState.update { it.copy(recentErrors = diagnosticRingBuffer.snapshot()) }
        emitEvent(StudioEvent.EngineErrorRecorded(error))
    }

    fun formatDiagnosticReport(gitSha: String): String {
        val state = _uiState.value
        return diagnosticRingBuffer.formatDiagnosticReport(
            gitSha = gitSha,
            engineApiVersion = state.engineInfo.engineApiVersion,
            worxPlatformVer = state.engineInfo.worxPlatformVer,
            metrics = state.metrics,
        )
    }

    fun refreshSceneState() {
        val state = _uiState.value
        val layers = engine.listLayerRows(state.activeMode)
        val history = engine.listHistoryRows()
        val errors = engine.recentErrors()
        if (errors.isNotEmpty()) {
            diagnosticRingBuffer.recordAll(errors)
        }
        val commands = engine.renderFrame(
            FrameRenderParamsDto(
                viewport = state.viewport,
                zoom = state.camera.zoom,
                mode = state.activeMode,
                effectQuality = state.effectQuality,
                colorSpace = state.colorSpace,
                isolationRoot = state.isolationRootId,
                includeAnnotations = state.activeMode == StudioMode.AUDIT,
                includeSlices = state.activeMode == StudioMode.EXPORT,
            ),
        )
        val rev = engine.currentRevision()
        _uiState.update {
            it.copy(
                revision = rev,
                layerRows = layers,
                historyRows = history,
                drawCommands = commands,
                recentErrors = diagnosticRingBuffer.snapshot(),
                metrics = it.metrics.copy(
                    drawCommandCount = commands.size,
                    revision = rev,
                ),
            )
        }
    }

    private fun refreshRenderFrame() {
        val state = _uiState.value
        val commands = engine.renderFrame(
            FrameRenderParamsDto(
                viewport = state.viewport,
                zoom = state.camera.zoom,
                mode = state.activeMode,
                effectQuality = state.effectQuality,
                colorSpace = state.colorSpace,
                isolationRoot = state.isolationRootId,
                includeAnnotations = state.activeMode == StudioMode.AUDIT,
                includeSlices = state.activeMode == StudioMode.EXPORT,
            ),
        )
        _uiState.update {
            it.copy(
                drawCommands = commands,
                metrics = it.metrics.copy(drawCommandCount = commands.size),
            )
        }
    }

    private fun emitEvent(event: StudioEvent) {
        _events.tryEmit(event)
    }
}
