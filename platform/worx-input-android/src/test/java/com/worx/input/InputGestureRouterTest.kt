package com.worx.input

import com.worx.contracts.CameraStateDto
import com.worx.contracts.StudioMode
import com.worx.contracts.ToolId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InputGestureRouterTest {

    private class RecordingCallback(initialCamera: CameraStateDto = CameraStateDto()) : InputActionCallback {
        var camera: CameraStateDto = initialCamera
        val cameraUpdates = mutableListOf<CameraStateDto>()
        val snapBacks = mutableListOf<CameraStateDto>()
        var undoCount = 0
        var redoCount = 0
        var fitCount = 0
        var quickMenuCalls = mutableListOf<Pair<Float, Float>>()
        var commandPaletteCount = 0
        var zenToggleCount = 0
        var cancelFrontBufferCount = 0
        val strokesStarted = mutableListOf<Triple<StudioMode, ToolId, Boolean>>()
        val strokesEnded = mutableListOf<Triple<StudioMode, ToolId, Boolean>>()
        val commits = mutableListOf<CommitRecord>()
        var hoverUpdates = 0
        var hoverClears = 0

        data class CommitRecord(
            val mode: StudioMode,
            val tool: ToolId,
            val x: Float,
            val y: Float,
            val pressure: Float,
            val stylusButtonLatched: Boolean,
        )

        override fun getCurrentCamera(): CameraStateDto = camera

        override fun onCameraChanged(camera: CameraStateDto) {
            this.camera = camera
            cameraUpdates.add(camera)
        }

        override fun onCameraSnapBack(restoredCamera: CameraStateDto) {
            snapBacks.add(restoredCamera)
        }

        override fun onUndo() {
            undoCount += 1
        }

        override fun onRedo() {
            redoCount += 1
        }

        override fun onFitRequested() {
            fitCount += 1
        }

        override fun onQuickMenu(x: Float, y: Float) {
            quickMenuCalls.add(x to y)
        }

        override fun onCommandPalette() {
            commandPaletteCount += 1
        }

        override fun onZenToggle() {
            zenToggleCount += 1
        }

        override fun onActiveStrokeStart(
            mode: StudioMode,
            tool: ToolId,
            x: Float,
            y: Float,
            stylusButtonLatched: Boolean,
        ) {
            strokesStarted.add(Triple(mode, tool, stylusButtonLatched))
        }

        override fun onActiveStrokeEnd(mode: StudioMode, tool: ToolId, canceled: Boolean) {
            strokesEnded.add(Triple(mode, tool, canceled))
        }

        override fun onHoverPreviewUpdate(
            x: Float,
            y: Float,
            tool: ToolId,
            mode: StudioMode,
            stylusButtonDown: Boolean,
        ) {
            hoverUpdates += 1
        }

        override fun onHoverPreviewClear() {
            hoverClears += 1
        }

        override fun onCancelFrontBuffer() {
            cancelFrontBufferCount += 1
        }

        override fun onStylusCommit(
            mode: StudioMode,
            tool: ToolId,
            x: Float,
            y: Float,
            pressure: Float,
            tiltRad: Float,
            modifiers: ModifierState,
            stylusButtonLatched: Boolean,
        ) {
            commits.add(CommitRecord(mode, tool, x, y, pressure, stylusButtonLatched))
        }
    }

    private fun stylusEvent(
        action: RawInputAction,
        x: Float,
        y: Float,
        timeMs: Long,
        pressure: Float = 0.5f,
        buttonState: Int = 0,
    ) = GestureEvent(
        action = action,
        toolType = PointerToolType.STYLUS,
        pointers = listOf(PointerSample(id = 0, x = x, y = y, pressure = pressure, toolType = PointerToolType.STYLUS)),
        buttonState = buttonState,
        eventTimeMs = timeMs,
    )

    private fun fingerEvent(
        action: RawInputAction,
        pointers: List<PointerSample>,
        timeMs: Long,
        actionIndex: Int = 0,
        isFlagCanceled: Boolean = false,
    ) = GestureEvent(
        action = action,
        toolType = PointerToolType.FINGER,
        pointers = pointers,
        actionIndex = actionIndex,
        isFlagCanceled = isFlagCanceled,
        eventTimeMs = timeMs,
    )

    private fun fp(id: Int, x: Float, y: Float) =
        PointerSample(id = id, x = x, y = y, toolType = PointerToolType.FINGER)

    @Test
    fun twoFingerDoubleTapRequestsFitInsteadOfSecondUndo() {
        val cb = RecordingCallback()
        val router = InputGestureRouter(cb)

        // First 2-finger tap (no host view): Undo fires immediately, tap window opens.
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 300f, 300f)), 5000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 300f, 300f), fp(2, 360f, 300f)), 5010L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 300f, 300f), fp(2, 360f, 300f)), 5050L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 300f, 300f)), 5060L))
        assertEquals(1, cb.undoCount)
        assertEquals(0, cb.fitCount)

        // Second 2-finger tap within the double window: Fit requested, no extra Undo.
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 305f, 300f)), 5150L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 305f, 300f), fp(2, 365f, 300f)), 5160L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 305f, 300f), fp(2, 365f, 300f)), 5190L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 305f, 300f)), 5200L))
        assertEquals(1, cb.undoCount)
        assertEquals(1, cb.fitCount)

        // A third isolated tap (window expired) undoes again rather than fitting.
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 300f, 300f)), 6000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 300f, 300f), fp(2, 360f, 300f)), 6010L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 300f, 300f), fp(2, 360f, 300f)), 6050L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 300f, 300f)), 6060L))
        assertEquals(2, cb.undoCount)
        assertEquals(1, cb.fitCount)
    }

    @Test
    fun palmRejectedDuringHoverAndGraceWindow_thenAcceptedAfterExpiry() {
        val cb = RecordingCallback()
        val router = InputGestureRouter(cb)

        // Stylus enters hover at t=1000
        router.routeEvent(stylusEvent(RawInputAction.HOVER_ENTER, 100f, 100f, 1000L))
        assertTrue(router.stylusInProximity)

        // Finger touch while hovering is ignored
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 200f, 200f)), 1010L))
        router.routeEvent(fingerEvent(RawInputAction.MOVE, listOf(fp(1, 260f, 260f)), 1020L))
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 260f, 260f)), 1030L))
        assertTrue(cb.cameraUpdates.isEmpty())

        // Stylus exits hover at t=1100 -> grace window runs through t=1400
        router.routeEvent(stylusEvent(RawInputAction.HOVER_EXIT, 100f, 100f, 1100L))
        assertFalse(router.stylusInProximity)
        assertTrue(router.isPalmRejected(1399L))
        assertTrue(router.isPalmRejected(1400L))

        // Finger touch inside 300 ms grace window is ignored
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(2, 200f, 200f)), 1250L))
        router.routeEvent(fingerEvent(RawInputAction.MOVE, listOf(fp(2, 250f, 250f)), 1350L))
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(2, 250f, 250f)), 1390L))
        assertTrue(cb.cameraUpdates.isEmpty())

        // Finger touch after 300 ms grace window expires is accepted and pans camera
        assertFalse(router.isPalmRejected(1401L))
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(3, 200f, 200f)), 1405L))
        router.routeEvent(fingerEvent(RawInputAction.MOVE, listOf(fp(3, 240f, 230f)), 1420L))
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(3, 240f, 230f)), 1435L))
        assertEquals(1, cb.cameraUpdates.size)
        assertEquals(40f, cb.camera.panX, 0.01f)
        assertEquals(30f, cb.camera.panY, 0.01f)
    }

    @Test
    fun actionCancelAbortsStrokeCancelsFrontBufferAndClearsSideButtonLatch() {
        val cb = RecordingCallback()
        val router = InputGestureRouter(cb)

        router.routeEvent(
            stylusEvent(
                action = RawInputAction.DOWN,
                x = 10f,
                y = 20f,
                timeMs = 100L,
                buttonState = GestureEvent.BUTTON_STYLUS_PRIMARY_BIT,
            ),
        )
        assertTrue(router.isStylusStrokeActive)
        assertTrue(router.isStylusButtonLatched)

        router.routeEvent(stylusEvent(RawInputAction.CANCEL, 12f, 22f, 115L))
        assertFalse(router.isStylusStrokeActive)
        assertFalse(router.isStylusButtonLatched)
        assertEquals(1, cb.cancelFrontBufferCount)
        assertEquals(1, cb.strokesEnded.size)
        assertTrue(cb.strokesEnded[0].third) // canceled = true
        assertTrue(cb.commits.isEmpty())
    }

    @Test
    fun flagCanceledOnPointerUpDropsOnlyCanceledPalmPointer() {
        val cb = RecordingCallback()
        val router = InputGestureRouter(cb)

        // Two legitimate fingers + one accidental palm touch (id=99)
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 2000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 100f, 100f), fp(2, 200f, 100f)), 2010L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_DOWN,
                listOf(fp(1, 100f, 100f), fp(2, 200f, 100f), fp(99, 500f, 500f)),
                2020L,
                actionIndex = 2,
            ),
        )

        // OS cancels ONLY palm pointer (id=99, index=2) via API 33+ FLAG_CANCELED
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_UP,
                listOf(fp(1, 100f, 100f), fp(2, 200f, 100f), fp(99, 500f, 500f)),
                2030L,
                actionIndex = 2,
                isFlagCanceled = true,
            ),
        )

        // Remaining 2 fingers still cleanly pinch-zoom!
        router.routeEvent(
            fingerEvent(RawInputAction.MOVE, listOf(fp(1, 50f, 100f), fp(2, 250f, 100f)), 2050L),
        )
        assertEquals(2.0f, cb.camera.zoom, 0.01f)

        // Lifting cleanly must NOT trigger accidental undo/redo because a pointer was canceled
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 50f, 100f), fp(2, 250f, 100f)), 2070L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 50f, 100f)), 2080L))
        assertEquals(0, cb.undoCount)
        assertEquals(0, cb.redoCount)
    }

    @Test
    fun cameraSnapBackRestoresSnapshotWhenStylusLandsWithin100msOfFingerPan() {
        val initial = CameraStateDto(panX = 12f, panY = 34f, zoom = 1.5f, rotationDeg = 10f)
        val cb = RecordingCallback(initial)
        val router = InputGestureRouter(cb)

        // Accidental palm starts panning at t=5000
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 5000L))
        router.routeEvent(fingerEvent(RawInputAction.MOVE, listOf(fp(1, 160f, 180f)), 5025L))
        assertEquals(72f, cb.camera.panX, 0.01f)
        assertEquals(114f, cb.camera.panY, 0.01f)

        // Stylus lands at t=5080 (80 ms later <= 100 ms snap-back window)
        router.routeEvent(stylusEvent(RawInputAction.DOWN, 300f, 300f, 5080L))
        assertEquals(1, cb.snapBacks.size)
        assertEquals(initial, cb.snapBacks[0])
        assertEquals(initial, cb.camera)
        assertTrue(router.isStylusStrokeActive)
    }

    @Test
    fun cameraSnapBackDoesNotTriggerPast100msWindow() {
        val initial = CameraStateDto(panX = 12f, panY = 34f, zoom = 1.0f, rotationDeg = 0f)
        val cb = RecordingCallback(initial)
        val router = InputGestureRouter(cb)

        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 5000L))
        router.routeEvent(fingerEvent(RawInputAction.MOVE, listOf(fp(1, 150f, 134f)), 5040L))
        // Stylus arrives 140 ms later (> 100 ms)
        router.routeEvent(stylusEvent(RawInputAction.DOWN, 300f, 300f, 5140L))

        assertTrue(cb.snapBacks.isEmpty())
        assertEquals(62f, cb.camera.panX, 0.01f)
        assertEquals(68f, cb.camera.panY, 0.01f)
    }

    @Test
    fun stylusPrimaryButtonLatchedOnDownSurvivesMidStrokeFlicker() {
        val cb = RecordingCallback()
        val router = InputGestureRouter(cb)

        // Down with side button pressed
        router.routeEvent(
            stylusEvent(
                action = RawInputAction.DOWN,
                x = 10f,
                y = 10f,
                timeMs = 100L,
                buttonState = GestureEvent.BUTTON_STYLUS_PRIMARY_BIT,
            ),
        )
        assertTrue(router.isStylusButtonLatched)

        // Mid-stroke button state flickers to 0 (One UI Air Command quirk)
        router.routeEvent(stylusEvent(RawInputAction.MOVE, 20f, 25f, 110L, buttonState = 0))
        assertTrue(router.isStylusButtonLatched)

        // Up with buttonState = 0 must still commit with latched = true, then clear latch
        router.routeEvent(stylusEvent(RawInputAction.UP, 30f, 40f, 120L, pressure = 1.8f, buttonState = 0))
        assertEquals(1, cb.commits.size)
        assertTrue(cb.commits[0].stylusButtonLatched)
        assertEquals(1.0f, cb.commits[0].pressure, 0.001f) // pressure clamped to 0..1
        assertFalse(router.isStylusButtonLatched)
    }

    @Test
    fun touchGestureMap_panPinchZoomUndoRedoQuickMenuPaletteZenAndFallback() {
        val cb = RecordingCallback()
        val router = InputGestureRouter(cb)

        // 1-finger pan
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 1000L))
        router.routeEvent(fingerEvent(RawInputAction.MOVE, listOf(fp(1, 125f, 145f)), 1020L))
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 125f, 145f)), 1040L))
        assertEquals(25f, cb.camera.panX, 0.01f)
        assertEquals(45f, cb.camera.panY, 0.01f)

        // 2-finger pinch/zoom (span doubles from 100 -> 200)
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 2000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 100f, 100f), fp(2, 200f, 100f)), 2010L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.MOVE, listOf(fp(1, 50f, 100f), fp(2, 250f, 100f)), 2040L),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 50f, 100f), fp(2, 250f, 100f)), 2060L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 50f, 100f)), 2070L))
        assertEquals(2.0f, cb.camera.zoom, 0.01f)

        // 2-finger tap undo
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 3000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 100f, 100f), fp(2, 160f, 100f)), 3010L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 100f, 100f), fp(2, 160f, 100f)), 3060L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 100f, 100f)), 3080L))
        assertEquals(1, cb.undoCount)

        // 3-finger tap redo
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 4000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 100f, 100f), fp(2, 150f, 100f)), 4005L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_DOWN,
                listOf(fp(1, 100f, 100f), fp(2, 150f, 100f), fp(3, 200f, 100f)),
                4010L,
                actionIndex = 2,
            ),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_UP,
                listOf(fp(1, 100f, 100f), fp(2, 150f, 100f), fp(3, 200f, 100f)),
                4050L,
                actionIndex = 2,
            ),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 100f, 100f), fp(2, 150f, 100f)), 4060L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 100f, 100f)), 4070L))
        assertEquals(1, cb.redoCount)

        // 3-finger swipe-down quick menu
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 5000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 100f, 100f), fp(2, 150f, 100f)), 5005L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_DOWN,
                listOf(fp(1, 100f, 100f), fp(2, 150f, 100f), fp(3, 200f, 100f)),
                5010L,
                actionIndex = 2,
            ),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.MOVE,
                listOf(fp(1, 100f, 220f), fp(2, 150f, 220f), fp(3, 200f, 220f)),
                5050L,
            ),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_UP,
                listOf(fp(1, 100f, 220f), fp(2, 150f, 220f), fp(3, 200f, 220f)),
                5060L,
                actionIndex = 2,
            ),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 100f, 220f), fp(2, 150f, 220f)), 5070L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 100f, 220f)), 5080L))
        assertEquals(1, cb.quickMenuCalls.size)
        assertEquals(1, cb.redoCount) // must NOT fire redo tap after swipe

        // 3-finger swipe-up Command Palette
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 300f)), 6000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 100f, 300f), fp(2, 150f, 300f)), 6005L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_DOWN,
                listOf(fp(1, 100f, 300f), fp(2, 150f, 300f), fp(3, 200f, 300f)),
                6010L,
                actionIndex = 2,
            ),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.MOVE,
                listOf(fp(1, 100f, 180f), fp(2, 150f, 180f), fp(3, 200f, 180f)),
                6050L,
            ),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_UP,
                listOf(fp(1, 100f, 180f), fp(2, 150f, 180f), fp(3, 200f, 180f)),
                6060L,
                actionIndex = 2,
            ),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 100f, 180f), fp(2, 150f, 180f)), 6070L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 100f, 180f)), 6080L))
        assertEquals(1, cb.commandPaletteCount)

        // 4-finger tap Zen toggle
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 7000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 100f, 100f), fp(2, 140f, 100f)), 7005L, actionIndex = 1),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_DOWN,
                listOf(fp(1, 100f, 100f), fp(2, 140f, 100f), fp(3, 180f, 100f)),
                7010L,
                actionIndex = 2,
            ),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_DOWN,
                listOf(fp(1, 100f, 100f), fp(2, 140f, 100f), fp(3, 180f, 100f), fp(4, 220f, 100f)),
                7015L,
                actionIndex = 3,
            ),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_UP,
                listOf(fp(1, 100f, 100f), fp(2, 140f, 100f), fp(3, 180f, 100f), fp(4, 220f, 100f)),
                7040L,
                actionIndex = 3,
            ),
        )
        router.routeEvent(
            fingerEvent(
                RawInputAction.POINTER_UP,
                listOf(fp(1, 100f, 100f), fp(2, 140f, 100f), fp(3, 180f, 100f)),
                7050L,
                actionIndex = 2,
            ),
        )
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_UP, listOf(fp(1, 100f, 100f), fp(2, 140f, 100f)), 7060L, actionIndex = 1),
        )
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 100f, 100f)), 7070L))
        assertEquals(1, cb.zenToggleCount)

        // Optional fingerDrawFallback routes 1-finger draw to ToolController instead of panning
        router.fingerDrawFallback = true
        val camBefore = cb.camera
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 10f, 10f)), 8000L))
        router.routeEvent(fingerEvent(RawInputAction.MOVE, listOf(fp(1, 50f, 60f)), 8020L))
        router.routeEvent(fingerEvent(RawInputAction.UP, listOf(fp(1, 50f, 60f)), 8040L))
        assertEquals(camBefore, cb.camera)
        assertEquals(1, cb.commits.size)
        assertEquals(1, cb.strokesStarted.size)
    }

    @Test
    fun dexShortcutRouterSuppressesShortcutsWhenEditorFocused() {
        val router = DexShortcutRouter()

        // Active when canvas focused
        assertEquals(ShortcutCommand.SwitchMode(StudioMode.VECTOR), router.route(KeyShortcutEvent('1'), false))
        assertEquals(ShortcutCommand.SwitchMode(StudioMode.LAYOUT), router.route(KeyShortcutEvent('2'), false))
        assertEquals(ShortcutCommand.SwitchMode(StudioMode.CODE), router.route(KeyShortcutEvent('3'), false))
        assertEquals(ShortcutCommand.SwitchMode(StudioMode.AUDIT), router.route(KeyShortcutEvent('4'), false))
        assertEquals(ShortcutCommand.SwitchMode(StudioMode.EXPORT), router.route(KeyShortcutEvent('5'), false))
        assertEquals(ShortcutCommand.SelectTool(ToolId.PEN, StudioMode.VECTOR), router.route(KeyShortcutEvent('p'), false))
        assertEquals(ShortcutCommand.SelectTool(ToolId.REDLINE, StudioMode.AUDIT), router.route(KeyShortcutEvent('R'), false))
        assertEquals(ShortcutCommand.Group, router.route(KeyShortcutEvent('G', ctrl = true), false))
        assertEquals(ShortcutCommand.Duplicate, router.route(KeyShortcutEvent('D', ctrl = true), false))
        assertEquals(ShortcutCommand.Undo, router.route(KeyShortcutEvent('Z', ctrl = true), false))
        assertEquals(ShortcutCommand.Redo, router.route(KeyShortcutEvent('Z', ctrl = true, shift = true), false))
        assertEquals(ShortcutCommand.ExportBundle, router.route(KeyShortcutEvent('E', ctrl = true), false))
        assertEquals(ShortcutCommand.OpenCommandPalette, router.route(KeyShortcutEvent('K', ctrl = true), false))
        assertEquals(ShortcutCommand.TogglePresentStrip, router.route(KeyShortcutEvent(isF5 = true), false))
        assertEquals(ShortcutCommand.Escape, router.route(KeyShortcutEvent(isEscape = true), false))

        // Strictly disabled while sora-editor holds text focus
        assertNull(router.route(KeyShortcutEvent('1'), true))
        assertNull(router.route(KeyShortcutEvent('5'), true))
        assertNull(router.route(KeyShortcutEvent('v'), true))
        assertNull(router.route(KeyShortcutEvent('p'), true))
        assertNull(router.route(KeyShortcutEvent('r'), true))
        assertNull(router.route(KeyShortcutEvent('Z', ctrl = true), true))
        assertNull(router.route(KeyShortcutEvent('Z', ctrl = true, shift = true), true))
        assertNull(router.route(KeyShortcutEvent('E', ctrl = true), true))
        assertNull(router.route(KeyShortcutEvent('K', ctrl = true), true))
        assertNull(router.route(KeyShortcutEvent(isF5 = true), true))
        assertNull(router.route(KeyShortcutEvent(isEscape = true), true))
    }

    @Test
    fun modifierPuckStateMachineSupportsMomentaryHoldAndDoubleTapLock() {
        val sm = ModifierPuckStateMachine(doubleTapTimeoutMs = 300L)
        var s = ModifierState.NONE

        // Momentary press-and-hold
        s = sm.onPressDown(s, ModifierKey.SHIFT, 100L)
        assertTrue(s.isShiftActive)
        assertFalse(s.shiftLocked)
        s = sm.onRelease(s, ModifierKey.SHIFT, 200L)
        assertFalse(s.isShiftActive)

        // Second quick tap within 300 ms locks Shift
        s = sm.onPressDown(s, ModifierKey.SHIFT, 320L)
        s = sm.onRelease(s, ModifierKey.SHIFT, 380L)
        assertTrue(s.shiftLocked)
        assertTrue(s.isShiftActive)

        // Another double-tap unlocks Shift
        s = sm.onPressDown(s, ModifierKey.SHIFT, 1000L)
        s = sm.onRelease(s, ModifierKey.SHIFT, 1050L)
        s = sm.onPressDown(s, ModifierKey.SHIFT, 1120L)
        s = sm.onRelease(s, ModifierKey.SHIFT, 1160L)
        assertFalse(s.shiftLocked)
        assertFalse(s.isShiftActive)
    }

    @Test
    fun twoFingerHoldRepeatAndModeSwitchCleanupWork() {
        val cb = RecordingCallback()
        val router = InputGestureRouter(cb)

        // Hold 2 fingers still past initial delay + interval
        router.routeEvent(fingerEvent(RawInputAction.DOWN, listOf(fp(1, 100f, 100f)), 1000L))
        router.routeEvent(
            fingerEvent(RawInputAction.POINTER_DOWN, listOf(fp(1, 100f, 100f), fp(2, 160f, 100f)), 1010L, actionIndex = 1),
        )
        assertFalse(router.checkHoldRepeat(1200L))
        assertTrue(router.checkHoldRepeat(1460L))
        assertFalse(router.checkHoldRepeat(1550L))
        assertTrue(router.checkHoldRepeat(1690L))
        assertEquals(2, cb.undoCount)

        // Mode switch mid-stroke cancels active stylus stroke & front buffer
        router.routeEvent(stylusEvent(RawInputAction.DOWN, 10f, 10f, 2000L, buttonState = GestureEvent.BUTTON_STYLUS_PRIMARY_BIT))
        assertTrue(router.isStylusStrokeActive)
        router.activeMode = StudioMode.LAYOUT
        assertFalse(router.isStylusStrokeActive)
        assertFalse(router.isStylusButtonLatched)
        assertEquals(1, cb.cancelFrontBufferCount)
        assertNotNull(ToolControllerRegistry().get(StudioMode.LAYOUT))
    }
}
