package com.worx.render

import com.worx.contracts.BinaryPathDto
import com.worx.contracts.BlendModeDto
import com.worx.contracts.PathVerb
import android.graphics.PorterDuff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderAndroidTest {

    @Test
    fun decodePathOpsDecodesAllVerbsInOrder() {
        val dto = BinaryPathDto(
            nodeId = 42L,
            geomRev = 3L,
            verbs = byteArrayOf(
                PathVerb.MOVE_TO,
                PathVerb.LINE_TO,
                PathVerb.QUAD_TO,
                PathVerb.CUBIC_TO,
                PathVerb.CLOSE,
            ),
            coords = floatArrayOf(
                1f, 2f,
                10f, 20f,
                30f, 40f, 50f, 60f,
                70f, 80f, 90f, 100f, 110f, 120f,
            ),
        )
        val recorded = mutableListOf<String>()
        val ok = BinaryPathCache.decodePathOps(
            dto,
            object : BinaryPathCache.PathOpConsumer {
                override fun moveTo(x: Float, y: Float) {
                    recorded += "M($x,$y)"
                }

                override fun lineTo(x: Float, y: Float) {
                    recorded += "L($x,$y)"
                }

                override fun quadTo(cx: Float, cy: Float, x: Float, y: Float) {
                    recorded += "Q($cx,$cy,$x,$y)"
                }

                override fun cubicTo(
                    c1x: Float,
                    c1y: Float,
                    c2x: Float,
                    c2y: Float,
                    x: Float,
                    y: Float,
                ) {
                    recorded += "C($c1x,$c1y,$c2x,$c2y,$x,$y)"
                }

                override fun close() {
                    recorded += "Z"
                }
            },
        )

        assertTrue(ok)
        assertEquals(
            listOf(
                "M(1.0,2.0)",
                "L(10.0,20.0)",
                "Q(30.0,40.0,50.0,60.0)",
                "C(70.0,80.0,90.0,100.0,110.0,120.0)",
                "Z",
            ),
            recorded,
        )
    }

    @Test
    fun decodePathOpsRejectsTruncatedAndUnknownPayloads() {
        val noop = object : BinaryPathCache.PathOpConsumer {
            override fun moveTo(x: Float, y: Float) = Unit
            override fun lineTo(x: Float, y: Float) = Unit
            override fun quadTo(cx: Float, cy: Float, x: Float, y: Float) = Unit
            override fun cubicTo(
                c1x: Float,
                c1y: Float,
                c2x: Float,
                c2y: Float,
                x: Float,
                y: Float,
            ) = Unit

            override fun close() = Unit
        }

        val truncatedCubic = BinaryPathDto(
            nodeId = 1L,
            geomRev = 1L,
            verbs = byteArrayOf(PathVerb.CUBIC_TO),
            coords = floatArrayOf(1f, 2f, 3f, 4f),
        )
        assertFalse(BinaryPathCache.decodePathOps(truncatedCubic, noop))

        val unknownVerb = BinaryPathDto(
            nodeId = 2L,
            geomRev = 1L,
            verbs = byteArrayOf(99.toByte()),
            coords = floatArrayOf(),
        )
        assertFalse(BinaryPathCache.decodePathOps(unknownVerb, noop))
    }

    @Test
    fun geomRevCacheHitAndMissLogic() {
        assertTrue(BinaryPathCache.needsDecode(cachedGeomRev = null, incomingGeomRev = 1L))
        assertFalse(BinaryPathCache.needsDecode(cachedGeomRev = 5L, incomingGeomRev = 5L))
        assertTrue(BinaryPathCache.needsDecode(cachedGeomRev = 5L, incomingGeomRev = 6L))
    }

    @Test
    fun thermalPollingEnforcesTenSecondMinimumInterval() {
        assertTrue(FrameRateCoordinator.shouldPollThermal(nowMs = 0L, lastPollMs = -1L))
        assertFalse(FrameRateCoordinator.shouldPollThermal(nowMs = 5_000L, lastPollMs = 1_000L))
        assertFalse(FrameRateCoordinator.shouldPollThermal(nowMs = 10_999L, lastPollMs = 1_000L))
        assertTrue(FrameRateCoordinator.shouldPollThermal(nowMs = 11_000L, lastPollMs = 1_000L))
        // Custom intervals below 10_000 ms are clamped up to MIN_THERMAL_POLL_INTERVAL_MS.
        assertFalse(
            FrameRateCoordinator.shouldPollThermal(
                nowMs = 6_000L,
                lastPollMs = 1_000L,
                minIntervalMs = 2_000L,
            ),
        )
        // Clock moving backwards does not trigger a poll.
        assertFalse(FrameRateCoordinator.shouldPollThermal(nowMs = 500L, lastPollMs = 1_000L))
    }

    @Test
    fun effectiveQualityStepsDownAndHonorsOverride() {
        assertEquals(2, FrameRateCoordinator.computeEffectiveQuality(2, 0.50f, override = null))
        assertEquals(2, FrameRateCoordinator.computeEffectiveQuality(2, 0.85f, override = null))
        assertEquals(1, FrameRateCoordinator.computeEffectiveQuality(2, 0.86f, override = null))
        assertEquals(0, FrameRateCoordinator.computeEffectiveQuality(2, 0.95f, override = null))
        assertEquals(0, FrameRateCoordinator.computeEffectiveQuality(1, 0.90f, override = null))
        // User override beats thermal step-down and clamps into 0..2.
        assertEquals(2, FrameRateCoordinator.computeEffectiveQuality(2, 0.99f, override = 2))
        assertEquals(0, FrameRateCoordinator.computeEffectiveQuality(2, 0.10f, override = 0))
        assertEquals(2, FrameRateCoordinator.computeEffectiveQuality(1, 0.99f, override = 9))
        assertEquals(0, FrameRateCoordinator.computeEffectiveQuality(2, 0.10f, override = -3))
    }

    @Test
    fun arrGuardMatchesApi35Threshold() {
        assertFalse(FrameRateCoordinator.hasArrSupport(display = null, sdkInt = 28))
        assertFalse(FrameRateCoordinator.hasArrSupport(display = null, sdkInt = 34))
        assertTrue(FrameRateCoordinator.hasArrSupport(display = null, sdkInt = 35))
        assertTrue(FrameRateCoordinator.hasArrSupport(display = null, sdkInt = 36))
    }

    @Test
    fun wcagContrastAndMatricesValidateCorrectly() {
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        val blackOnWhite = ColorLensFilter.wcagContrastRatio(black, white)
        assertEquals(21.0f, blackOnWhite, 0.01f)
        assertEquals(WcagContrastLevel.AAA, ColorLensFilter.evaluateWcag(blackOnWhite))

        val whiteOnWhite = ColorLensFilter.wcagContrastRatio(white, white)
        assertEquals(1.0f, whiteOnWhite, 0.001f)
        assertEquals(WcagContrastLevel.FAIL, ColorLensFilter.evaluateWcag(whiteOnWhite))

        // Mid-gray (#767676) on white passes AA (~4.54:1); lighter gray (#949494) fails normal AA.
        val aaGray = 0xFF767676.toInt()
        val aaRatio = ColorLensFilter.wcagContrastRatio(aaGray, white)
        assertEquals(WcagContrastLevel.AA, ColorLensFilter.evaluateWcag(aaRatio))

        val failGray = 0xFF999999.toInt()
        val failRatio = ColorLensFilter.wcagContrastRatio(failGray, white)
        assertEquals(WcagContrastLevel.FAIL, ColorLensFilter.evaluateWcag(failRatio))
        assertEquals(WcagContrastLevel.AA, ColorLensFilter.evaluateWcag(3.1f, isLargeText = true))
        assertEquals(WcagContrastLevel.AA_LARGE, ColorLensFilter.evaluateWcag(3.1f, isLargeText = false))

        for (mode in ColorLensMode.entries) {
            val matrix = ColorLensFilter.colorMatrixValues(mode)
            assertEquals(20, matrix.size)
            assertEquals(1f, matrix[18], 0.0001f) // Alpha scale stays 1.0.
        }
    }

    @Test
    fun referenceUnderlayClampsSplitCurtainAndGuardsDifferenceBlend() {
        assertEquals(0f, ReferenceUnderlayLayer.clampSplitRatio(-0.4f), 0.0001f)
        assertEquals(1f, ReferenceUnderlayLayer.clampSplitRatio(1.8f), 0.0001f)
        assertEquals(0f, ReferenceUnderlayLayer.clampSplitRatio(Float.NaN), 0.0001f)
        assertEquals(0f, ReferenceUnderlayLayer.clampSplitRatio(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(0.35f, ReferenceUnderlayLayer.clampSplitRatio(0.35f), 0.0001f)

        assertEquals(500f, ReferenceUnderlayLayer.computeSplitCurtainX(1000f, 0.5f), 0.001f)
        assertEquals(1000f, ReferenceUnderlayLayer.computeSplitCurtainX(1000f, 2.0f), 0.001f)
        assertEquals(0f, ReferenceUnderlayLayer.computeSplitCurtainX(1000f, -1.0f), 0.001f)

        assertEquals(0f, ReferenceUnderlayLayer.clampOpacity(-0.2f), 0.0001f)
        assertEquals(1f, ReferenceUnderlayLayer.clampOpacity(1.2f), 0.0001f)
        assertEquals(0f, ReferenceUnderlayLayer.clampOpacity(Float.NaN), 0.0001f)

        assertEquals(
            DifferenceBlendStrategy.DISABLED,
            ReferenceUnderlayLayer.resolveDifferenceStrategy(enabled = false, sdkInt = 35),
        )
        assertEquals(
            DifferenceBlendStrategy.FALLBACK_ALPHA_OVERLAY,
            ReferenceUnderlayLayer.resolveDifferenceStrategy(enabled = true, sdkInt = 28),
        )
        assertEquals(
            DifferenceBlendStrategy.BLEND_MODE_DIFFERENCE,
            ReferenceUnderlayLayer.resolveDifferenceStrategy(enabled = true, sdkInt = 29),
        )

        // Zoomed-out dot grid doubles step so dots stay >= 12 px apart on screen.
        assertEquals(16f, ReferenceUnderlayLayer.computeEffectiveGridStep(16f, zoom = 1f), 0.001f)
        assertEquals(64f, ReferenceUnderlayLayer.computeEffectiveGridStep(16f, zoom = 0.25f), 0.001f)
    }

    @Test
    fun profilerSelectsPeakSupportedRefreshRateAndFallbackBlendModes() {
        val peak = DeviceCapabilityProfiler.extractPeakRefreshHz(
            modeRefreshRates = listOf(60f, 90f, 120f, Float.NaN, 10f),
            fallbackHz = 60f,
        )
        assertEquals(120f, peak, 0.001f)

        val fallback = DeviceCapabilityProfiler.extractPeakRefreshHz(
            modeRefreshRates = emptyList(),
            fallbackHz = 90f,
        )
        assertEquals(90f, fallback, 0.001f)

        assertEquals(PorterDuff.Mode.MULTIPLY, StudioCanvasView.mapPorterDuffFallback(BlendModeDto.MULTIPLY))
        assertEquals(PorterDuff.Mode.SCREEN, StudioCanvasView.mapPorterDuffFallback(BlendModeDto.SCREEN))
        assertEquals(PorterDuff.Mode.SRC_OVER, StudioCanvasView.mapPorterDuffFallback(BlendModeDto.COLOR_DODGE))
        assertEquals(PorterDuff.Mode.SRC_OVER, StudioCanvasView.mapPorterDuffFallback(BlendModeDto.DIFFERENCE))
        assertEquals(PorterDuff.Mode.SRC_OVER, StudioCanvasView.mapPorterDuffFallback(BlendModeDto.LUMINOSITY))
    }
}
