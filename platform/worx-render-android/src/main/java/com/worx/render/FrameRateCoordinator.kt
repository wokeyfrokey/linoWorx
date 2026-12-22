package com.worx.render

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.Window
import androidx.annotation.RequiresApi
import com.worx.contracts.DeviceCapabilityProfile
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Consolidates Android refresh-rate APIs (Compose vote state, API 35 ARR, API 30-34 Surface
 * fallback), API 31+ ADPF hint sessions, and single-threaded thermal quality step-down.
 */
class FrameRateCoordinator(
    private val profile: DeviceCapabilityProfile,
    private val powerManager: PowerManager? = null,
    private val performanceHintManager: Any? = null,
    private val onHighRateVoteChanged: ((Boolean) -> Unit)? = null,
    private val onEffectiveQualityChanged: ((Int) -> Unit)? = null,
) {
    /** Compose `Modifier.preferredFrameRate` vote state observed by the UI shell. */
    @Volatile
    var isHighRateRequested: Boolean = false
        private set

    /** Optional user override from DevTools (`0`, `1`, or `2`); `null` uses thermal scaling. */
    @Volatile
    var qualityOverride: Int? = null
        set(value) {
            val normalized = value?.coerceIn(MIN_QUALITY, MAX_QUALITY)
            if (field != normalized) {
                field = normalized
                notifyQualityIfChanged()
            }
        }

    @Volatile
    var lastThermalHeadroom: Float = 0f
        private set

    @Volatile
    private var lastThermalPollMs: Long = NEVER_POLLED_MS

    @Volatile
    private var lastNotifiedQuality: Int = profile.defaultEffectQuality.coerceIn(MIN_QUALITY, MAX_QUALITY)

    private val thermalPollInFlight = AtomicBoolean(false)
    private val thermalExecutorRef = AtomicReference<ExecutorService?>(null)
    private var adpfSession: AdpfSessionHandle? = null

    /**
     * Updates the high-refresh vote and propagates it to the active View (API 35+ ARR)
     * or Surface (API 30-34 fallback).
     */
    fun setHighRateRequested(
        requested: Boolean,
        view: View? = null,
        surface: Surface? = null,
    ) {
        val changed = isHighRateRequested != requested
        isHighRateRequested = requested
        if (changed) {
            onHighRateVoteChanged?.invoke(requested)
        }
        view?.let { applyViewFrameRate(it, requested) }
        surface?.let { applySurfaceFrameRate(it, requested, view?.display) }
    }

    /**
     * Applies API 35+ ARR frame-rate category voting on [view] when supported.
     */
    fun applyViewFrameRate(view: View, highRate: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            hasArrSupport(view.display, Build.VERSION.SDK_INT)
        ) {
            ArrApi35.setRequestedFrameRate(view, highRate)
        }
    }

    /**
     * Feeds fling/scroll velocity (px/s) on API 35+ ARR displays. Resets every frame per Android API.
     */
    fun updateContentVelocity(view: View, velocityPxPerSec: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
            hasArrSupport(view.display, Build.VERSION.SDK_INT) &&
            velocityPxPerSec.isFinite()
        ) {
            ArrApi35.setFrameContentVelocity(view, velocityPxPerSec)
        }
    }

    /**
     * Keeps ARR balanced power savings enabled/disabled on API 35+ windows.
     */
    fun applyPowerSavingsBalanced(window: Window, enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ArrApi35.setPowerSavingsBalanced(window, enabled)
        }
    }

    /**
     * API 30-34 fallback requesting peak display Hz from `display.supportedModes` during gestures.
     */
    fun applySurfaceFrameRate(surface: Surface, highRate: Boolean, display: Display? = null) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        if (hasArrSupport(display, Build.VERSION.SDK_INT)) return
        SurfaceFrameRateApi30.apply(surface, if (highRate) profile.peakRefreshHz else 0f)
    }

    /**
     * Creates a null-checked ADPF `PerformanceHintManager.Session` on API 31+.
     * Returns `true` if a session is active.
     */
    fun beginHintSession(
        threadIds: IntArray,
        targetWorkDurationNanos: Long = (profile.targetFrameWorkBudgetMs * 1_000_000f).toLong(),
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !profile.supportsAdpf) return false
        if (threadIds.isEmpty() || targetWorkDurationNanos <= 0L) return false
        closeHintSession()
        val manager = performanceHintManager as? PerformanceHintManager ?: return false
        val session = AdpfApi31.createSession(manager, threadIds, targetWorkDurationNanos) ?: return false
        adpfSession = session
        return true
    }

    fun reportWorkDuration(actualWorkDurationNanos: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || actualWorkDurationNanos <= 0L) return
        adpfSession?.let { AdpfApi31.reportActualWorkDuration(it, actualWorkDurationNanos) }
    }

    fun updateTargetWorkDuration(targetWorkDurationNanos: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || targetWorkDurationNanos <= 0L) return
        adpfSession?.let { AdpfApi31.updateTargetWorkDuration(it, targetWorkDurationNanos) }
    }

    fun closeHintSession() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            adpfSession?.let { AdpfApi31.close(it) }
        }
        adpfSession = null
    }

    /**
     * Schedules a single-threaded `PowerManager.getThermalHeadroom(0)` poll when at least
     * [MIN_THERMAL_POLL_INTERVAL_MS] (10 s) has elapsed since the previous poll.
     */
    fun pollThermalIfDue(nowMs: Long = SystemClock.elapsedRealtime()) {
        val pm = powerManager ?: return
        if (!shouldPollThermal(nowMs, lastThermalPollMs)) return
        if (!thermalPollInFlight.compareAndSet(false, true)) return

        lastThermalPollMs = nowMs
        val executor = getOrCreateThermalExecutor()
        try {
            executor.execute {
                try {
                    val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        ThermalApi30.getHeadroom(pm)
                    } else {
                        0f
                    }
                    if (headroom.isFinite() && headroom >= 0f) {
                        lastThermalHeadroom = headroom
                        notifyQualityIfChanged()
                    }
                } finally {
                    thermalPollInFlight.set(false)
                }
            }
        } catch (_: RuntimeException) {
            thermalPollInFlight.set(false)
        }
    }

    fun effectiveQuality(): Int = computeEffectiveQuality(
        baseQuality = profile.defaultEffectQuality,
        thermalHeadroom = lastThermalHeadroom,
        override = qualityOverride,
    )

    fun release() {
        closeHintSession()
        thermalExecutorRef.getAndSet(null)?.shutdownNow()
        thermalPollInFlight.set(false)
    }

    private fun notifyQualityIfChanged() {
        val current = effectiveQuality()
        if (current != lastNotifiedQuality) {
            lastNotifiedQuality = current
            onEffectiveQualityChanged?.invoke(current)
        }
    }

    private fun getOrCreateThermalExecutor(): ExecutorService {
        thermalExecutorRef.get()?.let { if (!it.isShutdown) return it }
        val created = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "worx-thermal-poll").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
        return if (thermalExecutorRef.compareAndSet(null, created)) {
            created
        } else {
            created.shutdownNow()
            thermalExecutorRef.get() ?: created
        }
    }

    private class AdpfSessionHandle(val rawSession: Any)

    @RequiresApi(Build.VERSION_CODES.R)
    private object SurfaceFrameRateApi30 {
        fun apply(surface: Surface, frameRateHz: Float) {
            val compatibility = if (frameRateHz > 0f) {
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
            } else {
                Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
            }
            surface.setFrameRate(frameRateHz, compatibility)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private object ThermalApi30 {
        fun getHeadroom(powerManager: PowerManager): Float = powerManager.getThermalHeadroom(0)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private object AdpfApi31 {
        fun createSession(
            manager: PerformanceHintManager,
            threadIds: IntArray,
            targetWorkDurationNanos: Long,
        ): AdpfSessionHandle? = try {
            manager.createHintSession(threadIds, targetWorkDurationNanos)?.let {
                AdpfSessionHandle(it)
            }
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

        fun reportActualWorkDuration(handle: AdpfSessionHandle, actualDurationNanos: Long) {
            (handle.rawSession as? PerformanceHintManager.Session)
                ?.reportActualWorkDuration(actualDurationNanos)
        }

        fun updateTargetWorkDuration(handle: AdpfSessionHandle, targetDurationNanos: Long) {
            (handle.rawSession as? PerformanceHintManager.Session)
                ?.updateTargetWorkDuration(targetDurationNanos)
        }

        fun close(handle: AdpfSessionHandle) {
            (handle.rawSession as? PerformanceHintManager.Session)?.close()
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private object ArrApi35 {
        fun setRequestedFrameRate(view: View, highRate: Boolean) {
            val vote = if (highRate) {
                View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
            } else {
                View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
            }
            view.setRequestedFrameRate(vote)
        }

        fun setFrameContentVelocity(view: View, velocityPxPerSec: Float) {
            view.setFrameContentVelocity(velocityPxPerSec)
        }

        fun setPowerSavingsBalanced(window: Window, enabled: Boolean) {
            window.setFrameRatePowerSavingsBalanced(enabled)
        }
    }

    companion object {
        const val MIN_THERMAL_POLL_INTERVAL_MS: Long = 10_000L
        const val THERMAL_WARN_THRESHOLD: Float = 0.85f
        const val THERMAL_CRITICAL_THRESHOLD: Float = 0.95f
        const val MIN_QUALITY: Int = 0
        const val MAX_QUALITY: Int = 2
        private const val NEVER_POLLED_MS: Long = -1L

        /**
         * Creates a coordinator wired to the device's `PowerManager` and API 31+
         * `PerformanceHintManager` system services.
         */
        fun fromContext(
            context: Context,
            profile: DeviceCapabilityProfile,
            onHighRateVoteChanged: ((Boolean) -> Unit)? = null,
            onEffectiveQualityChanged: ((Int) -> Unit)? = null,
        ): FrameRateCoordinator {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val hintManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(Context.PERFORMANCE_HINT_SERVICE)
            } else {
                null
            }
            return FrameRateCoordinator(
                profile = profile,
                powerManager = powerManager,
                performanceHintManager = hintManager,
                onHighRateVoteChanged = onHighRateVoteChanged,
                onEffectiveQualityChanged = onEffectiveQualityChanged,
            )
        }

        /**
         * Checks Adaptive Refresh Rate (ARR) support on API 35+, invoking `Display.hasArrSupport()`
         * via reflection when running on API 35 QPR1 / API 36+ builds.
         */
        fun hasArrSupport(
            display: Display? = null,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): Boolean {
            if (sdkInt < Build.VERSION_CODES.VANILLA_ICE_CREAM) return false
            if (display != null) {
                try {
                    val method = display.javaClass.getMethod("hasArrSupport")
                    val result = method.invoke(display)
                    if (result is Boolean) return result
                } catch (_: ReflectiveOperationException) {
                    // Base API 35 builds expose View.setRequestedFrameRate without Display.hasArrSupport().
                } catch (_: SecurityException) {
                    // Fall back to SDK version guard.
                }
            }
            return true
        }

        /**
         * Returns `true` when thermal headroom should be polled based on a minimum 10 s interval.
         */
        fun shouldPollThermal(
            nowMs: Long,
            lastPollMs: Long,
            minIntervalMs: Long = MIN_THERMAL_POLL_INTERVAL_MS,
        ): Boolean {
            if (lastPollMs < 0L) return true
            if (nowMs < lastPollMs) return false
            val interval = minIntervalMs.coerceAtLeast(MIN_THERMAL_POLL_INTERVAL_MS)
            return (nowMs - lastPollMs) >= interval
        }

        /**
         * Steps effective render quality (`2 -> 1 -> 0`) under elevated thermal headroom unless
         * a user [override] is active.
         */
        fun computeEffectiveQuality(
            baseQuality: Int,
            thermalHeadroom: Float,
            override: Int?,
        ): Int {
            if (override != null) return override.coerceIn(MIN_QUALITY, MAX_QUALITY)
            val base = baseQuality.coerceIn(MIN_QUALITY, MAX_QUALITY)
            if (!thermalHeadroom.isFinite() || thermalHeadroom < 0f) return base
            return when {
                thermalHeadroom >= THERMAL_CRITICAL_THRESHOLD -> (base - 2).coerceAtLeast(MIN_QUALITY)
                thermalHeadroom > THERMAL_WARN_THRESHOLD -> (base - 1).coerceAtLeast(MIN_QUALITY)
                else -> base
            }
        }
    }
}
