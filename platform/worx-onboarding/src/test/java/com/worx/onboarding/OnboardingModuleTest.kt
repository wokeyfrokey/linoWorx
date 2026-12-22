package com.worx.onboarding

import com.worx.contracts.CameraStateDto
import com.worx.contracts.OnboardingState
import com.worx.contracts.PlaygroundQuest
import com.worx.contracts.PressureCurve
import com.worx.contracts.StudioEvent
import com.worx.contracts.WidthStopDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingModuleTest {

    @Test
    fun questEvaluatorProgressesFromRealStudioEvents() {
        val evaluator = PlaygroundQuestEvaluator()

        // Establish baseline zoom; no unlock yet.
        assertNull(evaluator.onEvent(StudioEvent.CameraChanged(CameraStateDto(zoom = 1.0f))))
        // Undo without zoom delta does not unlock ZOOM_AND_UNDO yet.
        assertNull(evaluator.onEvent(StudioEvent.UndoExecuted("noop")))
        // Zoom delta now completes ZOOM_AND_UNDO.
        assertEquals(
            PlaygroundQuest.ZOOM_AND_UNDO,
            evaluator.onEvent(StudioEvent.CameraChanged(CameraStateDto(zoom = 1.5f))),
        )
        // Duplicate event does not re-emit completed quest.
        assertNull(evaluator.onEvent(StudioEvent.UndoExecuted("again")))

        assertEquals(
            PlaygroundQuest.WIDTH_SPLINE_EDIT,
            evaluator.onEvent(StudioEvent.WidthStopCommitted(1L, WidthStopDto(0.5, 4f, 4f))),
        )
        assertEquals(
            PlaygroundQuest.LAYOUT_TOKEN_SNAP,
            evaluator.onEvent(StudioEvent.LayoutTokenSnapped(2L, "--space-lg", 16f)),
        )
        assertEquals(
            PlaygroundQuest.CSS_TOKEN_EDIT,
            evaluator.onEvent(StudioEvent.CssAppliedValid(revision = 5L)),
        )
        assertEquals(
            PlaygroundQuest.REDLINE_PIN,
            evaluator.onEvent(StudioEvent.AnnotationAdded(nodeId = 9L, pinNumber = 1)),
        )
        assertEquals(PlaygroundQuest.entries.toSet(), evaluator.completedQuests)
    }

    @Test
    fun dexTipFormattingSwapsTouchLabelsToKeyboardShortcuts() {
        val touchText = ContextualTips.formatTipText(
            ContextualTips.TIP_UNDO_GESTURE,
            hardwareKeyboardConnected = false,
        )
        val dexText = ContextualTips.formatTipText(
            ContextualTips.TIP_UNDO_GESTURE,
            hardwareKeyboardConnected = true,
        )
        assertTrue(touchText.contains("2-finger tap"))
        assertTrue(dexText.contains("Ctrl+Z"))
        assertTrue(!dexText.contains("2-finger tap"))

        val widthDex = ContextualTips.formatTipText(
            ContextualTips.TIP_WIDTH_ALT,
            hardwareKeyboardConnected = true,
        )
        assertTrue(!widthDex.contains("thumb puck"))
        assertTrue(widthDex.contains("Hold Alt"))
    }

    @Test
    fun pressureCalibratorClampsOutOfRangeValuesAndCurvePreviewWorks() {
        val result = PressureCalibrator.computeFromStrokes(
            listOf(
                listOf(0.08f, 0.15f),
                listOf(0.45f, 0.52f),
                listOf(0.88f, 1.12f),
            ),
        )
        assertEquals(3, result.strokeCount)
        assertEquals(0.08f, result.pressureMin, 0.001f)
        assertEquals(1.12f, result.pressureMax, 0.001f)

        val curve = PressureCalibrator.curveSamples(
            min = result.pressureMin,
            max = result.pressureMax,
            curve = PressureCurve.LINEAR,
            steps = 8,
        )
        assertEquals(9, curve.size)
        assertEquals(0f, curve.first(), 0.001f)
        assertEquals(1f, curve.last(), 0.001f)
        assertEquals(1, OnboardingState.CURRENT_ONBOARDING_VERSION)
    }
}
