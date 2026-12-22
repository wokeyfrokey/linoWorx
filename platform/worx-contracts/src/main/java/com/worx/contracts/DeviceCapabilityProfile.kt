package com.worx.contracts

/**
 * Runtime hardware capability profile replacing hardcoded device checks (`Build.MODEL`).
 * Scales dynamically from baseline floor (Tab S10 FE+ 90 Hz / 8 GB) to 120-144 Hz+ flagships.
 */
data class DeviceCapabilityProfile(
    val totalRamBytes: Long,
    val peakRefreshHz: Float,
    val supportsWideColorP3: Boolean,
    val sdkInt: Int,
    val underlayCapPx: Int,
    val renderNodeBudget: Int,
    val exportWorkerCount: Int,
    val targetFrameWorkBudgetMs: Float,
    val defaultEffectQuality: Int,
    val supportsArr: Boolean,
    val supportsAdpf: Boolean,
    val supportsAdvancedBlendModes: Boolean,
    val supportsFlagCanceled: Boolean,
    val supportsBackdropBlur: Boolean,
) {
    companion object {
        private const val GIB = 1024L * 1024L * 1024L

        fun fromMetrics(
            totalRamBytes: Long,
            peakRefreshHz: Float,
            supportsWideColorP3: Boolean,
            sdkInt: Int,
            hasArrSupport: Boolean = sdkInt >= 35,
        ): DeviceCapabilityProfile {
            val safeHz = if (peakRefreshHz.isFinite() && peakRefreshHz >= 30f) peakRefreshHz else 60f
            val underlayCapPx = when {
                totalRamBytes >= 14L * GIB -> 8192
                totalRamBytes >= 10L * GIB -> 6144
                else -> 4096
            }
            val renderNodeBudget = when {
                totalRamBytes >= 14L * GIB -> 96
                totalRamBytes >= 10L * GIB -> 64
                else -> 36
            }
            val exportWorkerCount = when {
                totalRamBytes >= 12L * GIB -> 2
                else -> 1
            }
            // Reserve headroom so 90 Hz baseline targets <= 8 ms and 120/144 Hz target tighter budgets.
            val rawDeadlineMs = 1000f / safeHz
            val workBudgetMs = (rawDeadlineMs * 0.72f).coerceAtMost(8.0f)

            return DeviceCapabilityProfile(
                totalRamBytes = totalRamBytes,
                peakRefreshHz = safeHz,
                supportsWideColorP3 = supportsWideColorP3,
                sdkInt = sdkInt,
                underlayCapPx = underlayCapPx,
                renderNodeBudget = renderNodeBudget,
                exportWorkerCount = exportWorkerCount,
                targetFrameWorkBudgetMs = workBudgetMs,
                defaultEffectQuality = if (sdkInt >= 31 && totalRamBytes >= 8L * GIB) 2 else 1,
                supportsArr = sdkInt >= 35 && hasArrSupport,
                supportsAdpf = sdkInt >= 31,
                supportsAdvancedBlendModes = sdkInt >= 29,
                supportsFlagCanceled = sdkInt >= 33,
                supportsBackdropBlur = sdkInt >= 31,
            )
        }
    }
}
