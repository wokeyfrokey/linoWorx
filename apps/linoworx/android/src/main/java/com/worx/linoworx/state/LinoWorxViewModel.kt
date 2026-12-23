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
import java.util.ArrayDeque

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

        // 4. Preserve camera verbatim across mode switches.
        _uiState.update { state ->
            state.copy(
                previousMode = current.activeMode,
                activeMode = targetMode,
                activeTool = nextTool,
                selectedNodeIds = preservedSelection,
                isStylusDown = false,
                isDrawingActive = false,
                isCssDockExpanded = if (spec?.autoDockCssEditor == true) true else state.isCssDockExpanded,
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
            _uiState.update { it.copy(activeDocumentPath = sourcePath, isDirty = false) }
            refreshSceneState()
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
     * so a read-only runtime PAT is required) and reports the outcome via [setUpdateStatusText].
     */
    fun checkForUpdate(runtimePat: String?, currentVersionCode: Int, currentShortSha: String) {
        setUpdateStatusText("Checking GitHub…")
        workScope.launch {
            val remote = GitHubReleaseUpdater
                .fetchLatestVersionJson(runtimePat = runtimePat?.ifBlank { null })
                ?.let { GitHubReleaseUpdater.parseVersionJson(it) }
            setUpdateStatusText(
                when {
                    remote == null && runtimePat.isNullOrBlank() ->
                        "Update check failed: repo is private, add a read-only PAT"
                    remote == null -> "Update check failed: network or GitHub error"
                    GitHubReleaseUpdater.isUpdateAvailable(currentVersionCode, currentShortSha, remote) ->
                        "Update available: #${remote.versionCode} (${remote.shortSha})"
                    else -> "Up to date: #$currentVersionCode ($currentShortSha)"
                },
            )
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
