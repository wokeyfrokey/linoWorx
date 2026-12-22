package com.worx.render

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Window
import android.view.WindowManager
import com.worx.contracts.DeviceCapabilityProfile

/**
 * Runtime hardware capability profiler backed solely by Android framework metrics.
 * Scales dynamically without `Build.MODEL` checks, fixed refresh rates, or fixed RAM caps.
 */
object DeviceCapabilityProfiler {
    private const val MIN_VALID_REFRESH_HZ = 30f
    private const val FALLBACK_REFRESH_HZ = 60f

    fun profile(context: Context): DeviceCapabilityProfile {
        val totalRamBytes = probeTotalRamBytes(context)
        val display = resolveDisplay(context)
        val supportedRates = display?.supportedModes?.map { it.refreshRate } ?: emptyList()
        val idleFallback = display?.refreshRate ?: FALLBACK_REFRESH_HZ
        val peakRefreshHz = extractPeakRefreshHz(supportedRates, idleFallback)
        val supportsWideColorP3 = display?.isWideColorGamut == true
        val sdkInt = Build.VERSION.SDK_INT
        val hasArrSupport = FrameRateCoordinator.hasArrSupport(display, sdkInt)

        return DeviceCapabilityProfile.fromMetrics(
            totalRamBytes = totalRamBytes,
            peakRefreshHz = peakRefreshHz,
            supportsWideColorP3 = supportsWideColorP3,
            sdkInt = sdkInt,
            hasArrSupport = hasArrSupport,
        )
    }

    /**
     * Enables `DISPLAY_P3` wide-color mode on the window only when the display supports it.
     */
    fun applyWindowColorMode(window: Window, profile: DeviceCapabilityProfile) {
        window.colorMode = if (profile.supportsWideColorP3) {
            ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
        } else {
            ActivityInfo.COLOR_MODE_DEFAULT
        }
    }

    /**
     * Selects peak refresh rate from `display.supportedModes` rather than idle `display.refreshRate`.
     */
    internal fun extractPeakRefreshHz(
        modeRefreshRates: List<Float>,
        fallbackHz: Float = FALLBACK_REFRESH_HZ,
    ): Float {
        var maxRate = Float.NaN
        for (rate in modeRefreshRates) {
            if (rate.isFinite() && rate >= MIN_VALID_REFRESH_HZ) {
                if (!maxRate.isFinite() || rate > maxRate) {
                    maxRate = rate
                }
            }
        }
        if (maxRate.isFinite()) return maxRate
        return if (fallbackHz.isFinite() && fallbackHz >= MIN_VALID_REFRESH_HZ) {
            fallbackHz
        } else {
            FALLBACK_REFRESH_HZ
        }
    }

    private fun probeTotalRamBytes(context: Context): Long {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 0L
        val info = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(info)
        return info.totalMem
    }

    private fun resolveDisplay(context: Context): Display? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                context.display?.let { return it }
            } catch (_: UnsupportedOperationException) {
                // Application contexts are not associated with a display; fall back below.
            }
        }
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.let { return it }
        @Suppress("DEPRECATION")
        return (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay
    }
}
