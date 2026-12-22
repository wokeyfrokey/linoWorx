package com.worx.contracts

enum class MentalModelPreset {
    FIGMA_LAYOUT,
    ILLUSTRATOR_VECTOR,
    AFFINITY_HYBRID,
    CODE_FIRST,
}

enum class Handedness {
    RIGHT,
    LEFT,
}

enum class PressureCurve {
    SOFT,
    LINEAR,
    FIRM,
    CUSTOM,
}

enum class PlaygroundQuest {
    ZOOM_AND_UNDO,
    WIDTH_SPLINE_EDIT,
    LAYOUT_TOKEN_SNAP,
    CSS_TOKEN_EDIT,
    REDLINE_PIN,
}

/**
 * Persisted onboarding state; `onboardingVersion` is intentionally independent from Rust `schema_version`.
 */
data class OnboardingState(
    val onboardingVersion: Int = CURRENT_ONBOARDING_VERSION,
    val firstRunCompleted: Boolean = false,
    val preset: MentalModelPreset = MentalModelPreset.FIGMA_LAYOUT,
    val handedness: Handedness = Handedness.RIGHT,
    val pressureMin: Float = 0.05f,
    val pressureMax: Float = 0.95f,
    val pressureCurve: PressureCurve = PressureCurve.LINEAR,
    val defaultTargetStack: String = "compose",
    val completedQuests: Set<PlaygroundQuest> = emptySet(),
    val seenTips: Set<String> = emptySet(),
    val tipsEnabled: Boolean = true,
    val fingerDrawFallback: Boolean = false,
    val hapticsEnabled: Boolean = true,
) {
    fun calibratePressure(rawPressure: Float): Float {
        if (!rawPressure.isFinite()) return 0f
        val range = (pressureMax - pressureMin).coerceAtLeast(0.05f)
        val normalized = ((rawPressure - pressureMin) / range).coerceIn(0f, 1f)
        return when (pressureCurve) {
            PressureCurve.SOFT -> kotlin.math.sqrt(normalized)
            PressureCurve.LINEAR, PressureCurve.CUSTOM -> normalized
            PressureCurve.FIRM -> normalized * normalized
        }
    }

    companion object {
        const val CURRENT_ONBOARDING_VERSION: Int = 1
    }
}
