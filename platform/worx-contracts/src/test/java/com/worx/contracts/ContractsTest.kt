package com.worx.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContractsTest {

    @Test
    fun modeRegistryCoversAllFiveModes() {
        assertEquals(StudioMode.entries.toSet(), ModeRegistry.keys)
        assertTrue(ModeRegistry.getValue(StudioMode.VECTOR).allowsCanvasDrag)
        assertTrue(ModeRegistry.getValue(StudioMode.LAYOUT).allowsCanvasDrag)
        assertFalse(ModeRegistry.getValue(StudioMode.CODE).allowsCanvasDrag)
        assertTrue(ModeRegistry.getValue(StudioMode.CODE).autoDockCssEditor)
        assertFalse(ModeRegistry.getValue(StudioMode.AUDIT).allowsCanvasDrag)
        assertFalse(ModeRegistry.getValue(StudioMode.EXPORT).allowsCanvasDrag)
    }

    @Test
    fun deviceCapabilityProfileScalesFromFloorToFlagship() {
        val gib = 1024L * 1024L * 1024L
        val baseline = DeviceCapabilityProfile.fromMetrics(
            totalRamBytes = 8L * gib,
            peakRefreshHz = 90f,
            supportsWideColorP3 = false,
            sdkInt = 35,
            hasArrSupport = true,
        )
        assertEquals(4096, baseline.underlayCapPx)
        assertTrue(baseline.targetFrameWorkBudgetMs <= 8.0f)
        assertTrue(baseline.supportsArr)
        assertTrue(baseline.supportsFlagCanceled)

        val flagship = DeviceCapabilityProfile.fromMetrics(
            totalRamBytes = 16L * gib,
            peakRefreshHz = 144f,
            supportsWideColorP3 = true,
            sdkInt = 36,
            hasArrSupport = true,
        )
        assertEquals(8192, flagship.underlayCapPx)
        assertTrue(flagship.targetFrameWorkBudgetMs < baseline.targetFrameWorkBudgetMs)
        assertTrue(flagship.renderNodeBudget > baseline.renderNodeBudget)

        val api28 = DeviceCapabilityProfile.fromMetrics(
            totalRamBytes = 4L * gib,
            peakRefreshHz = 60f,
            supportsWideColorP3 = false,
            sdkInt = 28,
        )
        assertFalse(api28.supportsAdvancedBlendModes)
        assertFalse(api28.supportsAdpf)
        assertFalse(api28.supportsBackdropBlur)
    }

    @Test
    fun pressureCalibrationClampsOutOfRangeValues() {
        val state = OnboardingState(pressureMin = 0.1f, pressureMax = 0.9f, pressureCurve = PressureCurve.LINEAR)
        assertEquals(0f, state.calibratePressure(-0.5f), 0.0001f)
        assertEquals(1f, state.calibratePressure(1.4f), 0.0001f)
        assertEquals(0.5f, state.calibratePressure(0.5f), 0.0001f)
        assertEquals(0f, state.calibratePressure(Float.NaN), 0.0001f)
    }
}
