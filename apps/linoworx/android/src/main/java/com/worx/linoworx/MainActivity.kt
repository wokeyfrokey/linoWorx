package com.worx.linoworx

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.worx.contracts.ColorSpaceDto
import com.worx.contracts.DeviceCapabilityProfile
import com.worx.contracts.Handedness
import com.worx.contracts.StudioMode
import com.worx.devtools.DevToolsDrawer
import com.worx.editor.CssEditorHandle
import com.worx.editor.CssSheetEditor
import com.worx.editor.CssSymbolBar
import com.worx.input.DexShortcutRouter
import com.worx.input.ModifierPuck
import com.worx.input.ShortcutCommand
import com.worx.linoworx.state.LinoWorxUiState
import com.worx.linoworx.state.LinoWorxViewModel
import com.worx.linoworx.state.StudioCanvasInputBridge
import com.worx.linoworx.state.StudioScreen
import com.worx.linoworx.state.createDefaultEngineGateway
import com.worx.linoworx.ui.HomeGalleryScreen
import com.worx.onboarding.ContextualTipHost
import com.worx.onboarding.FirstRunSetupSheet
import com.worx.onboarding.OnboardingRepository
import com.worx.onboarding.PLAYGROUND_ASSET_NAME
import com.worx.onboarding.PlaygroundQuestHud
import com.worx.onboarding.copyPlaygroundToScratch
import com.worx.onboarding.onboardingDataStore
import com.worx.opencode.OpenCodeBridgeDrawer
import com.worx.render.DeviceCapabilityProfiler
import com.worx.render.FrameRateCoordinator
import com.worx.render.StudioCanvasView
import com.worx.storage.OpenDocIntentContract
import com.worx.storage.ProjectDocumentManager
import com.worx.ui.components.AssetShelfDrawer
import com.worx.ui.components.CommandPalette
import com.worx.ui.components.FloatingToolbar
import com.worx.ui.components.HistoryDrawer
import com.worx.ui.components.InspectorDrawer
import com.worx.ui.components.IsolationBreadcrumbChip
import com.worx.ui.components.LayerTreePanel
import com.worx.ui.components.ModeSwitcher
import com.worx.ui.components.PreviousModeReturnPill
import com.worx.ui.components.buildDefaultCommands
import com.worx.ui.scaffold.StudioScaffold
import com.worx.ui.theme.WorxGlassSurface
import com.worx.ui.theme.WorxTheme
import com.worx.ui.theme.WorxTokens
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch
import java.io.File

/**
 * Edge-to-edge host activity for `com.worx.linoworx`.
 *
 * Strictly delegates all engine calls through [LinoWorxViewModel] and contains zero direct
 * `uniffi.*` or `com.worx.linoworx.bridge.*` imports.
 */
class MainActivity : ComponentActivity() {

    private lateinit var capabilityProfile: DeviceCapabilityProfile
    private lateinit var frameRateCoordinator: FrameRateCoordinator
    private lateinit var viewModel: LinoWorxViewModel
    private lateinit var onboardingRepository: OnboardingRepository

    private val shortcutRouter = DexShortcutRouter()
    private val documentManager = ProjectDocumentManager()
    private var canvasViewRef: StudioCanvasView? = null

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && ::viewModel.isInitialized) {
            importWorxUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        capabilityProfile = DeviceCapabilityProfiler.profile(this)
        // DISPLAY_P3 opt-in strictly gated on runtime hardware capability.
        DeviceCapabilityProfiler.applyWindowColorMode(window, capabilityProfile)

        frameRateCoordinator = FrameRateCoordinator.fromContext(
            context = this,
            profile = capabilityProfile,
            onEffectiveQualityChanged = { quality ->
                if (::viewModel.isInitialized) {
                    viewModel.updateThermalHeadroom(frameRateCoordinator.lastThermalHeadroom)
                    canvasViewRef?.effectQuality = quality
                }
            },
        )

        val gateway = createDefaultEngineGateway { error ->
            if (::viewModel.isInitialized) {
                viewModel.recordEngineError(error)
            }
        }

        viewModel = LinoWorxViewModel(
            engine = gateway,
            frameRateCoordinator = frameRateCoordinator,
            onAbortLiveGesture = {
                canvasViewRef?.invalidate()
            },
        )
        viewModel.setColorSpace(
            if (capabilityProfile.supportsWideColorP3) ColorSpaceDto.DISPLAY_P3 else ColorSpaceDto.SRGB,
        )

        // Snapshot the pristine empty scene once so "New Project" can truly reset later.
        runCatching {
            val blankFile = File(filesDir, "blank_session.worx")
            viewModel.captureBlankTemplate(blankFile.absolutePath)
        }

        onboardingRepository = OnboardingRepository(onboardingDataStore)
        handleIncomingIntent(intent)

        setContent {
            val uiState by viewModel.uiState.collectAsState()
            val persistedOnboarding by onboardingRepository.stateFlow.collectAsState(initial = uiState.onboardingState)
            val scope = rememberCoroutineScope()

            LaunchedEffect(persistedOnboarding) {
                viewModel.updateOnboardingState { persistedOnboarding }
            }

            WorxTheme(darkTheme = true) {
                if (uiState.screen == StudioScreen.HOME) {
                    HomeGalleryScreen(
                        recentProjects = uiState.recentProjects,
                        onNewProject = { widthPx, heightPx ->
                            viewModel.createNewProject(
                                documentPath = File(projectsDir(), nextProjectName()).absolutePath,
                                widthPx = widthPx.toFloat(),
                                heightPx = heightPx.toFloat(),
                            )
                        },
                        onImportWorx = { importLauncher.launch(arrayOf("*/*")) },
                        onOpenProject = { path -> viewModel.openProject(path) },
                        onOpenPlayground = {
                            runCatching {
                                val scratch = copyPlaygroundToScratch(
                                    assetStreamProvider = { assets.open(PLAYGROUND_ASSET_NAME) },
                                    cacheDir = cacheDir,
                                )
                                viewModel.loadWorx(scratch.absolutePath)
                                viewModel.setShowPlaygroundHud(true)
                            }
                        },
                        onDeleteProject = { viewModel.deleteProject(it) },
                        onDuplicateProject = { viewModel.duplicateProject(it) },
                        onRenameProject = { path, newName -> viewModel.renameProject(path, newName) },
                        onRefresh = { viewModel.refreshRecentProjects(projectsDir().absolutePath) },
                    )
                } else {
                BackHandler { viewModel.goHome() }
                LinoWorxStudioHost(
                    uiState = uiState,
                    viewModel = viewModel,
                    capabilityProfile = capabilityProfile,
                    frameRateCoordinator = frameRateCoordinator,
                    onCanvasCreated = { canvas -> canvasViewRef = canvas },
                    onSaveFirstRun = {
                        scope.launch {
                            val current = viewModel.uiState.value.onboardingState
                            onboardingRepository.markFirstRunCompleted(
                                preset = current.preset,
                                handedness = current.handedness,
                                targetStack = current.defaultTargetStack,
                            )
                            viewModel.completeFirstRun()
                        }
                    },
                    onOpenPlayground = {
                        runCatching {
                            val scratch = copyPlaygroundToScratch(
                                assetStreamProvider = { assets.open(PLAYGROUND_ASSET_NAME) },
                                cacheDir = cacheDir,
                            )
                            viewModel.loadWorx(scratch.absolutePath)
                            viewModel.setShowPlaygroundHud(true)
                        }
                    },
                    onQuestCompleted = { quest ->
                        viewModel.markQuestCompleted(quest)
                        scope.launch { onboardingRepository.markQuestCompleted(quest) }
                    },
                    onDismissTip = { tipKey ->
                        viewModel.dismissTip(tipKey)
                        scope.launch { onboardingRepository.markTipSeen(tipKey) }
                    },
                    onDisableTips = {
                        viewModel.disableTips()
                        scope.launch { onboardingRepository.setTipsEnabled(false) }
                    },
                )
                }
            }
        }
    }

    /** Persistent app-private gallery directory holding user `.worx` documents. */
    private fun projectsDir(): File = File(filesDir, "projects").apply { mkdirs() }

    private fun nextProjectName(): String {
        val dir = projectsDir()
        var index = 1
        while (File(dir, "Project $index.worx").exists()) index += 1
        return "Project $index"
    }

    /** Copies a SAF-selected `.worx` into the projects dir and opens it in the studio. */
    private fun importWorxUri(uri: Uri) {
        val displayName = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
        val base = (displayName ?: "Imported project")
            .substringBeforeLast('.')
            .replace(Regex("""[\\/:*?"<>|]+"""), "_")
            .ifBlank { "Imported project" }
        var target = File(projectsDir(), "$base.worx")
        var counter = 2
        while (target.exists()) {
            target = File(projectsDir(), "$base copy $counter.worx")
            counter += 1
        }
        val imported = runCatching {
            contentResolver.openInputStream(uri)?.use { input -> target.writeBytes(input.readBytes()) } ?: error("empty stream")
            true
        }.getOrElse {
            viewModel.showNotice("Import failed: ${it.message}")
            return
        }
        if (imported) {
            viewModel.openProject(target.absolutePath)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val request = OpenDocIntentContract.parseIntent(intent) ?: return
        viewModel.loadWorx(request.documentUri)
        request.focusNodeId?.let { nodeId ->
            viewModel.selectNode(nodeId)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val isEditorFocused = if (::viewModel.isInitialized) {
            viewModel.uiState.value.isEditorFocused
        } else {
            false
        }
        val command = shortcutRouter.handleKeyEvent(event, isEditorFocused = isEditorFocused)
        if (command != null && ::viewModel.isInitialized) {
            executeShortcut(command)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun executeShortcut(command: ShortcutCommand) {
        when (command) {
            is ShortcutCommand.SwitchMode -> viewModel.switchMode(command.mode)
            is ShortcutCommand.SelectTool -> viewModel.selectTool(command.tool, command.targetMode)
            ShortcutCommand.Undo -> viewModel.undo()
            ShortcutCommand.Redo -> viewModel.redo()
            ShortcutCommand.ExportBundle -> viewModel.exportOpenCodeBundle()
            ShortcutCommand.OpenCommandPalette -> viewModel.setCommandPaletteVisible(true)
            ShortcutCommand.TogglePresentStrip -> viewModel.toggleZenMode()
            ShortcutCommand.Group -> Unit
            ShortcutCommand.Duplicate -> Unit
            ShortcutCommand.Escape -> when {
                viewModel.uiState.value.isCommandPaletteVisible -> viewModel.setCommandPaletteVisible(false)
                viewModel.uiState.value.isolationRootId != null -> viewModel.exitIsolation()
                viewModel.uiState.value.isDevToolsOpen -> viewModel.setDevToolsOpen(false)
                viewModel.uiState.value.isBridgeDrawerOpen -> viewModel.setBridgeDrawerOpen(false)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (::viewModel.isInitialized) {
            viewModel.flushCssDebounce()
            val state = viewModel.uiState.value
            val docPath = state.activeDocumentPath
                ?: File(filesDir, "active_session.worx").absolutePath
            val recoveryFile = documentManager.recoveryFileFor(File(docPath))
            // Atomic checkpoint recovery via engine save into sibling .worx.recovery path.
            runCatching {
                val tmp = File(recoveryFile.parentFile ?: filesDir, "${recoveryFile.name}.tmp")
                if (viewModel.saveWorx(tmp.absolutePath) && tmp.exists()) {
                    documentManager.writeRecoveryCopy(File(docPath), tmp.readBytes())
                    tmp.delete()
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        canvasViewRef?.onTrimMemory(level)
    }

    override fun onDestroy() {
        frameRateCoordinator.release()
        canvasViewRef?.release()
        canvasViewRef = null
        super.onDestroy()
    }
}

@Composable
private fun LinoWorxStudioHost(
    uiState: LinoWorxUiState,
    viewModel: LinoWorxViewModel,
    capabilityProfile: DeviceCapabilityProfile,
    frameRateCoordinator: FrameRateCoordinator,
    onCanvasCreated: (StudioCanvasView) -> Unit,
    onSaveFirstRun: () -> Unit,
    onOpenPlayground: () -> Unit,
    onQuestCompleted: (com.worx.contracts.PlaygroundQuest) -> Unit,
    onDismissTip: (String) -> Unit,
    onDisableTips: () -> Unit,
) {
    val hazeState = remember { HazeState() }
    val hostContext = LocalContext.current
    val cssEditorHandle = remember { CssEditorHandle() }
    val inputBridge = remember(viewModel) { StudioCanvasInputBridge(viewModel) }
    val updateScope = rememberCoroutineScope()
    var showClearRedlinesDialog by remember { mutableStateOf(false) }
    val commands = remember(uiState.iconPacks) {
        buildDefaultCommands(uiState.iconPacks.flatMap { it.icons })
    }
    val hardwareKeyboardConnected = uiState.isEditorFocused

    LaunchedEffect(uiState.activeMode) {
        inputBridge.router.activeMode = uiState.activeMode
    }
    LaunchedEffect(uiState.activeTool) {
        inputBridge.router.activeTool = uiState.activeTool
    }
    LaunchedEffect(uiState.modifierState) {
        inputBridge.router.modifiers = uiState.modifierState
    }

    val inputHandedness = if (uiState.onboardingState.handedness == Handedness.LEFT) {
        com.worx.input.Handedness.LEFT
    } else {
        com.worx.input.Handedness.RIGHT
    }

    StudioScaffold(
        activeMode = uiState.activeMode,
        hazeState = hazeState,
        handedness = uiState.onboardingState.handedness,
        thermalHeadroom = uiState.thermalHeadroom,
        isZenMode = uiState.isZenMode,
        isRightDrawerOpen = uiState.isRightDrawerOpen,
        isCssDockExpanded = uiState.isCssDockExpanded,
        isBridgeDrawerOpen = uiState.isBridgeDrawerOpen,
        topBar = {
            WorxGlassSurface(
                hazeState = hazeState,
                thermalHeadroom = uiState.thermalHeadroom,
                shape = RoundedCornerShape(WorxTokens.RADIUS_INNER),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    val branchHistory = uiState.historyRows.filter { it.isOnActiveBranch }
                    val currentHistoryIndex = branchHistory.indexOfFirst { it.isCurrent }
                    val canUndo = currentHistoryIndex > 0 ||
                        (currentHistoryIndex < 0 && branchHistory.isNotEmpty())
                    val canRedo = currentHistoryIndex >= 0 && currentHistoryIndex < branchHistory.lastIndex
                    TextButton(onClick = { viewModel.goHome() }) {
                        Text("⌂ Home", fontSize = 12.sp)
                    }
                    PreviousModeReturnPill(
                        previousMode = uiState.previousMode,
                        onReturn = { viewModel.returnToPreviousMode() },
                        hazeState = hazeState,
                        thermalHeadroom = uiState.thermalHeadroom,
                    )
                    TextButton(
                        onClick = { viewModel.undo() },
                        enabled = canUndo,
                        modifier = Modifier.semantics { contentDescription = "Undo" },
                    ) {
                        Text("↩︎", fontSize = 14.sp)
                    }
                    TextButton(
                        onClick = { viewModel.redo() },
                        enabled = canRedo,
                        modifier = Modifier.semantics { contentDescription = "Redo" },
                    ) {
                        Text("↪︎", fontSize = 14.sp)
                    }
                    var zoomMenuOpen by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { zoomMenuOpen = true }) {
                            Text("Fit · ${(uiState.camera.zoom * 100).toInt()}%")
                        }
                        DropdownMenu(expanded = zoomMenuOpen, onDismissRequest = { zoomMenuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Fit Artboard") },
                                onClick = {
                                    zoomMenuOpen = false
                                    viewModel.requestFitToContent()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("100%") },
                                onClick = {
                                    zoomMenuOpen = false
                                    viewModel.setZoomPreset(1f)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("200%") },
                                onClick = {
                                    zoomMenuOpen = false
                                    viewModel.setZoomPreset(2f)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Center Selection") },
                                onClick = {
                                    zoomMenuOpen = false
                                    viewModel.centerSelection()
                                },
                            )
                        }
                    }
                }
            }
        },
        topBarTrailing = {
            WorxGlassSurface(
                hazeState = hazeState,
                thermalHeadroom = uiState.thermalHeadroom,
                shape = RoundedCornerShape(WorxTokens.RADIUS_INNER),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                ) {
                    TextButton(onClick = { viewModel.setCommandPaletteVisible(true) }) {
                        Text("Palette", fontSize = 12.sp)
                    }
                    TextButton(onClick = { viewModel.setAssetShelfOpen(!uiState.isAssetShelfOpen) }) {
                        Text("Assets", fontSize = 12.sp)
                    }
                    TextButton(onClick = { viewModel.setHistoryDrawerOpen(!uiState.isHistoryDrawerOpen) }) {
                        Text("History", fontSize = 12.sp)
                    }
                    TextButton(onClick = { viewModel.setDevToolsOpen(!uiState.isDevToolsOpen) }) {
                        Text("DevTools", fontSize = 12.sp)
                    }
                }
            }
        },
        modeSwitcher = {
            ModeSwitcher(
                activeMode = uiState.activeMode,
                onModeSelected = { viewModel.switchMode(it) },
                hazeState = hazeState,
                thermalHeadroom = uiState.thermalHeadroom,
            )
        },
        breadcrumb = if (uiState.isolationRootId != null) {
            {
                IsolationBreadcrumbChip(
                    path = uiState.isolationBreadcrumb,
                    onCrumbClick = { },
                    onExit = { viewModel.exitIsolation() },
                    hazeState = hazeState,
                    thermalHeadroom = uiState.thermalHeadroom,
                )
            }
        } else {
            null
        },
        floatingToolbar = {
            FloatingToolbar(
                activeMode = uiState.activeMode,
                activeTool = uiState.activeTool,
                onToolSelected = { viewModel.selectTool(it) },
                handedness = uiState.onboardingState.handedness,
                isDrawingActive = uiState.isDrawingActive,
                hazeState = hazeState,
                thermalHeadroom = uiState.thermalHeadroom,
            )
        },
        rightDrawerContent = {
            InspectorDrawer(
                activeTab = uiState.activeDrawerTab,
                onTabSelected = { viewModel.setActiveDrawerTab(it) },
                activeMode = uiState.activeMode,
                summary = uiState.toInspectorSummary(),
                onJumpToCssClass = { cssClass ->
                    viewModel.jumpToCodeForCss()
                    cssEditorHandle.jumpToCssClass(cssClass)
                },
                onTokenClick = { token -> viewModel.inspectTokenBlastRadius(token) },
                onBooleanOp = { op -> viewModel.applyBooleanOp(op) },
                onUnderlayOpacityChange = { opacity -> viewModel.setUnderlayOpacity(opacity) },
                onExportBundle = { viewModel.exportOpenCodeBundle() },
                onToggleReadyForOpenCode = { ready -> viewModel.setReadyForOpenCode(ready) },
                layersContent = {
                    LayerTreePanel(
                        rows = uiState.layerRows,
                        selectedNodeIds = uiState.selectedNodeIds,
                        activeMode = uiState.activeMode,
                        onSelectNode = { id -> viewModel.selectNode(id) },
                        onToggleExpand = { },
                        onToggleVisible = { _, _ -> },
                        onToggleLocked = { _, _ -> },
                        onReorder = { _, _ -> },
                        onDeleteNode = { id -> viewModel.deleteNodes(listOf(id)) },
                        onClearRedlines = { showClearRedlinesDialog = true },
                        onAddArtboard = { viewModel.addArtboard(1280f, 800f) },
                        onAddLayer = { kind -> viewModel.addLayer(kind) },
                    )
                },
                bridgeContent = {
                    OpenCodeBridgeDrawer(
                        connectionStatus = uiState.bridgeStatus,
                        currentRevision = uiState.revision,
                        selectedStack = uiState.selectedTargetStack,
                        diffPreview = uiState.diffPreview,
                        handoffPromptPreview = uiState.handoffPromptPreview,
                        reviewBanner = uiState.mcpReviewBanner,
                        onStackSelected = { stack -> viewModel.setTargetStack(stack) },
                        onExportBundle = { viewModel.exportOpenCodeBundle() },
                        onInspectDiff = { viewModel.setBridgeDrawerOpen(true) },
                        onUndoMcpBatch = {
                            viewModel.undo()
                            viewModel.dismissMcpBanner()
                        },
                        onOpenDevTools = { viewModel.setDevToolsOpen(true) },
                    )
                },
            )
        },
        cssEditorContent = { _ ->
            Column(modifier = Modifier.fillMaxSize()) {
                CssSheetEditor(
                    text = uiState.cssText,
                    onTextChanged = { viewModel.onCssTextChanged(it) },
                    handle = cssEditorHandle,
                    diagnostics = uiState.cssDiagnostics,
                    selectedCssClass = uiState.selectedCssClass,
                    tokenBlastRadius = uiState.tokenBlastRadius,
                    onFocusChanged = { focused -> viewModel.setEditorFocused(focused) },
                    modifier = Modifier.weight(1f),
                )
                CssSymbolBar(
                    onInsertText = { text, offset -> cssEditorHandle.insertText(text, offset) },
                    onMoveCursor = { delta -> cssEditorHandle.moveCursor(delta) },
                    onUndo = { cssEditorHandle.undo() },
                    onRedo = { cssEditorHandle.redo() },
                )
            }
        },
        bridgeDrawerContent = {
            OpenCodeBridgeDrawer(
                connectionStatus = uiState.bridgeStatus,
                currentRevision = uiState.revision,
                selectedStack = uiState.selectedTargetStack,
                diffPreview = uiState.diffPreview,
                handoffPromptPreview = uiState.handoffPromptPreview,
                reviewBanner = uiState.mcpReviewBanner,
                onStackSelected = { stack -> viewModel.setTargetStack(stack) },
                onExportBundle = { viewModel.exportOpenCodeBundle() },
                onInspectDiff = { viewModel.setBridgeDrawerOpen(true) },
                onUndoMcpBatch = {
                    viewModel.undo()
                    viewModel.dismissMcpBanner()
                },
                onOpenDevTools = { viewModel.setDevToolsOpen(true) },
            )
        },
        modifierPuck = {
            ModifierPuck(
                state = uiState.modifierState,
                onStateChange = { viewModel.setModifierState(it) },
                handedness = inputHandedness,
            )
        },
        overlays = {
            if (uiState.isHistoryDrawerOpen) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(top = 72.dp, end = 300.dp),
                ) {
                    WorxGlassSurface(
                        hazeState = hazeState,
                        thermalHeadroom = uiState.thermalHeadroom,
                        shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
                    ) {
                        HistoryDrawer(
                            entries = uiState.historyRows,
                            snapshots = uiState.snapshots,
                            onScrubTo = { targetId -> viewModel.scrubHistory(targetId) },
                            onCycleFuture = { viewModel.cycleFuture() },
                            onSaveSnapshot = { },
                            onRestoreSnapshot = { },
                        )
                    }
                }
            }

            if (uiState.isAssetShelfOpen) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(top = 72.dp, start = 84.dp),
                ) {
                    WorxGlassSurface(
                        hazeState = hazeState,
                        thermalHeadroom = uiState.thermalHeadroom,
                        shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
                    ) {
                        AssetShelfDrawer(
                            packs = uiState.iconPacks,
                            onIconSelected = { },
                            onAssetsDropped = { },
                            onBrowseFiles = { },
                            onSaveSelectionAsIcon = { },
                            onOpenAtlasSlicer = { },
                        )
                    }
                }
            }

            if (uiState.isDevToolsOpen) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp),
                ) {
                    DevToolsDrawer(
                        gitSha = BuildConfig.GIT_SHA,
                        engineApiVersion = uiState.engineInfo.engineApiVersion,
                        worxPlatformVer = uiState.engineInfo.worxPlatformVer,
                        overlayEnabled = uiState.metricsOverlayEnabled,
                        metrics = uiState.metrics,
                        errors = uiState.recentErrors,
                        updateStatusText = uiState.updateStatusText,
                        isUpdateAvailable = uiState.isUpdateAvailable,
                        isDownloadingUpdate = uiState.isDownloadingUpdate,
                        onToggleOverlay = { viewModel.setMetricsOverlayEnabled(it) },
                        onQualityOverrideSelected = { viewModel.setQualityOverride(it) },
                        onCheckForUpdate = { pat ->
                            val longCode = PackageInfoCompat.getLongVersionCode(
                                hostContext.packageManager.getPackageInfo(hostContext.packageName, 0),
                            )
                            viewModel.checkForUpdate(pat, longCode.toInt(), BuildConfig.GIT_SHA.take(7))
                        },
                        onDownloadUpdate = {
                            updateScope.launch {
                                val staged = viewModel.downloadAndStageUpdate(hostContext.cacheDir)
                                if (staged != null) {
                                    launchApkInstall(hostContext, staged)
                                }
                            }
                        },
                        onFormatReport = { viewModel.formatDiagnosticReport(BuildConfig.GIT_SHA) },
                    )
                }
            }

            if (uiState.showPlaygroundHud) {
                PlaygroundQuestHud(
                    events = viewModel.events,
                    completedQuests = uiState.onboardingState.completedQuests,
                    onQuestCompleted = onQuestCompleted,
                    onCreateBlankFile = { viewModel.setShowPlaygroundHud(false) },
                    onKeepPlaying = { viewModel.setShowPlaygroundHud(false) },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 84.dp, top = 72.dp),
                )
            }

            // On-canvas floating action bar above the selection (button parity for gestures).
            val selectionBounds = if (uiState.selectedNodeIds.isNotEmpty()) {
                viewModel.selectionBoundsWorld()
            } else {
                null
            }
            if (selectionBounds != null && selectionBounds.width > 0f) {
                val cam = uiState.camera
                val anchorX = cam.panX + cam.zoom * (selectionBounds.x + selectionBounds.width / 2f)
                val anchorY = (cam.panY + cam.zoom * selectionBounds.y - 40f).coerceAtLeast(60f)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(x = anchorX.dp, y = anchorY.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "${uiState.selectedNodeIds.size} selected",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                        TextButton(onClick = { viewModel.centerSelection() }) {
                            Text("Center", fontSize = 11.sp)
                        }
                        TextButton(onClick = { viewModel.deleteSelected() }) {
                            Text("Delete", color = MaterialTheme.colorScheme.error, fontSize = 11.sp)
                        }
                    }
                }
            }

            // Action-feedback banner (delete confirmations with one-tap Undo).
            uiState.noticeText?.let { notice ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    tonalElevation = 6.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 88.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    ) {
                        Text(notice, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { viewModel.undo(); viewModel.dismissNotice() }) {
                            Text("Undo")
                        }
                    }
                }
            }

            if (showClearRedlinesDialog) {
                AlertDialog(
                    onDismissRequest = { showClearRedlinesDialog = false },
                    title = { Text("Clear all redlines?") },
                    text = { Text("Every annotation pin in this document will be deleted. This can be undone once from History.") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                showClearRedlinesDialog = false
                                viewModel.clearAllRedlines()
                            },
                        ) {
                            Text("Clear All", color = MaterialTheme.colorScheme.error)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showClearRedlinesDialog = false }) { Text("Cancel") }
                    },
                )
            }

            ContextualTipHost(
                activeTipKey = uiState.activeTipKey,
                tipsEnabled = uiState.onboardingState.tipsEnabled,
                seenTips = uiState.onboardingState.seenTips,
                hardwareKeyboardConnected = hardwareKeyboardConnected,
                onDismissTip = onDismissTip,
                onDisableTips = onDisableTips,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
            )

            CommandPalette(
                visible = uiState.isCommandPaletteVisible,
                commands = commands,
                onCommandSelected = { item ->
                    viewModel.setCommandPaletteVisible(false)
                    when {
                        item.id.startsWith("mode:") -> {
                            runCatching { StudioMode.valueOf(item.id.removePrefix("mode:")) }
                                .getOrNull()
                                ?.let { viewModel.switchMode(it) }
                        }
                        item.id == "action:undo" -> viewModel.undo()
                        item.id == "action:redo" -> viewModel.redo()
                        item.id == "action:export_bundle" -> viewModel.exportOpenCodeBundle()
                        item.id == "action:zen_canvas" -> viewModel.toggleZenMode()
                        item.id == "action:cycle_future" -> viewModel.cycleFuture()
                    }
                },
                onDismiss = { viewModel.setCommandPaletteVisible(false) },
                hazeState = hazeState,
                thermalHeadroom = uiState.thermalHeadroom,
            )

            if (!uiState.onboardingState.firstRunCompleted) {
                Surface(
                    color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                    ) {
                        FirstRunSetupSheet(
                            state = uiState.onboardingState,
                            onPresetSelected = { viewModel.setPreset(it) },
                            onHandednessSelected = { viewModel.setHandedness(it) },
                            onPressureCalibrationChanged = { min, max, curve ->
                                viewModel.setPressureCalibration(min, max, curve)
                            },
                            onTargetStackSelected = { viewModel.setTargetStack(it) },
                            onLinkBridgeFolder = { },
                            onStartDesigning = {
                                onSaveFirstRun()
                                onOpenPlayground()
                            },
                            onSkipSetup = onSaveFirstRun,
                        )
                    }
                }
            }
        },
        canvasContent = {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    StudioCanvasView(context).apply {
                        setCapabilityProfile(capabilityProfile)
                        attachFrameRateCoordinator(frameRateCoordinator)
                        setOnTouchListener(inputBridge)
                        addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
                            viewModel.onViewportMeasured(right - left, bottom - top)
                        }
                        onCanvasCreated(this)
                    }
                },
                update = { view ->
                    view.submitFrame(
                        commands = uiState.drawCommands,
                        camera = uiState.camera,
                        effectQuality = uiState.effectQuality,
                        sceneRevision = uiState.revision,
                    )
                },
            )
        },
    )
}

/**
 * Hands a checksum-verified staged APK to the system installer via a FileProvider URI
 * (cache files are private; `ACTION_VIEW` + grant flag is the required cross-app contract).
 * If the user has not allowed "install unknown apps" for LinoWorx, the system surfaces the
 * corresponding permission settings screen instead of throwing.
 */
private fun launchApkInstall(context: Context, apkFile: File) {
    val installIntent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile),
            "application/vnd.android.package-archive",
        )
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(installIntent) }.onFailure {
        val settingsIntent = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = android.net.Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(settingsIntent) }
    }
}
