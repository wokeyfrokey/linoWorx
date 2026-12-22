package com.worx.onboarding

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.worx.contracts.Handedness
import com.worx.contracts.MentalModelPreset
import com.worx.contracts.OnboardingState
import com.worx.contracts.PlaygroundQuest
import com.worx.contracts.PressureCurve
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.onboardingDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "worx_onboarding",
)

/**
 * Persists [OnboardingState] in Jetpack `DataStore<Preferences>`.
 * Keeps `onboardingVersion` intentionally independent from Rust `schema_version`.
 */
class OnboardingRepository(
    private val dataStore: DataStore<Preferences>,
) {
    val stateFlow: Flow<OnboardingState> = dataStore.data.map { prefs ->
        OnboardingState(
            onboardingVersion = prefs[KEY_ONBOARDING_VERSION]
                ?: OnboardingState.CURRENT_ONBOARDING_VERSION,
            firstRunCompleted = prefs[KEY_FIRST_RUN_COMPLETED] ?: false,
            preset = prefs[KEY_PRESET]
                ?.let { raw -> runCatching { MentalModelPreset.valueOf(raw) }.getOrNull() }
                ?: MentalModelPreset.FIGMA_LAYOUT,
            handedness = prefs[KEY_HANDEDNESS]
                ?.let { raw -> runCatching { Handedness.valueOf(raw) }.getOrNull() }
                ?: Handedness.RIGHT,
            pressureMin = prefs[KEY_PRESSURE_MIN] ?: 0.05f,
            pressureMax = prefs[KEY_PRESSURE_MAX] ?: 0.95f,
            pressureCurve = prefs[KEY_PRESSURE_CURVE]
                ?.let { raw -> runCatching { PressureCurve.valueOf(raw) }.getOrNull() }
                ?: PressureCurve.LINEAR,
            defaultTargetStack = prefs[KEY_TARGET_STACK] ?: "compose",
            completedQuests = prefs[KEY_COMPLETED_QUESTS]
                ?.mapNotNull { raw -> runCatching { PlaygroundQuest.valueOf(raw) }.getOrNull() }
                ?.toSet()
                ?: emptySet(),
            seenTips = prefs[KEY_SEEN_TIPS] ?: emptySet(),
            tipsEnabled = prefs[KEY_TIPS_ENABLED] ?: true,
            fingerDrawFallback = prefs[KEY_FINGER_DRAW_FALLBACK] ?: false,
            hapticsEnabled = prefs[KEY_HAPTICS_ENABLED] ?: true,
        )
    }

    suspend fun saveState(state: OnboardingState) {
        dataStore.edit { prefs ->
            prefs[KEY_ONBOARDING_VERSION] = state.onboardingVersion
            prefs[KEY_FIRST_RUN_COMPLETED] = state.firstRunCompleted
            prefs[KEY_PRESET] = state.preset.name
            prefs[KEY_HANDEDNESS] = state.handedness.name
            prefs[KEY_PRESSURE_MIN] = state.pressureMin
            prefs[KEY_PRESSURE_MAX] = state.pressureMax
            prefs[KEY_PRESSURE_CURVE] = state.pressureCurve.name
            prefs[KEY_TARGET_STACK] = state.defaultTargetStack
            prefs[KEY_COMPLETED_QUESTS] = state.completedQuests.map { it.name }.toSet()
            prefs[KEY_SEEN_TIPS] = state.seenTips
            prefs[KEY_TIPS_ENABLED] = state.tipsEnabled
            prefs[KEY_FINGER_DRAW_FALLBACK] = state.fingerDrawFallback
            prefs[KEY_HAPTICS_ENABLED] = state.hapticsEnabled
        }
    }

    suspend fun markFirstRunCompleted(
        preset: MentalModelPreset,
        handedness: Handedness,
        targetStack: String,
    ) {
        dataStore.edit { prefs ->
            prefs[KEY_FIRST_RUN_COMPLETED] = true
            prefs[KEY_ONBOARDING_VERSION] = OnboardingState.CURRENT_ONBOARDING_VERSION
            prefs[KEY_PRESET] = preset.name
            prefs[KEY_HANDEDNESS] = handedness.name
            prefs[KEY_TARGET_STACK] = targetStack
        }
    }

    suspend fun setHandedness(handedness: Handedness) {
        dataStore.edit { prefs ->
            prefs[KEY_HANDEDNESS] = handedness.name
        }
    }

    suspend fun setPressureCalibration(min: Float, max: Float, curve: PressureCurve) {
        dataStore.edit { prefs ->
            prefs[KEY_PRESSURE_MIN] = min
            prefs[KEY_PRESSURE_MAX] = max
            prefs[KEY_PRESSURE_CURVE] = curve.name
        }
    }

    suspend fun markQuestCompleted(quest: PlaygroundQuest) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_COMPLETED_QUESTS] ?: emptySet()
            prefs[KEY_COMPLETED_QUESTS] = current + quest.name
        }
    }

    suspend fun resetPlaygroundQuests() {
        dataStore.edit { prefs ->
            prefs[KEY_COMPLETED_QUESTS] = emptySet()
        }
    }

    suspend fun markTipSeen(tipKey: String) {
        dataStore.edit { prefs ->
            val current = prefs[KEY_SEEN_TIPS] ?: emptySet()
            prefs[KEY_SEEN_TIPS] = current + tipKey
        }
    }

    suspend fun setTipsEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_TIPS_ENABLED] = enabled
        }
    }

    companion object {
        private val KEY_ONBOARDING_VERSION = intPreferencesKey("onboarding_version")
        private val KEY_FIRST_RUN_COMPLETED = booleanPreferencesKey("first_run_completed")
        private val KEY_PRESET = stringPreferencesKey("preset")
        private val KEY_HANDEDNESS = stringPreferencesKey("handedness")
        private val KEY_PRESSURE_MIN = floatPreferencesKey("pressure_min")
        private val KEY_PRESSURE_MAX = floatPreferencesKey("pressure_max")
        private val KEY_PRESSURE_CURVE = stringPreferencesKey("pressure_curve")
        private val KEY_TARGET_STACK = stringPreferencesKey("default_target_stack")
        private val KEY_COMPLETED_QUESTS = stringSetPreferencesKey("completed_quests")
        private val KEY_SEEN_TIPS = stringSetPreferencesKey("seen_tips")
        private val KEY_TIPS_ENABLED = booleanPreferencesKey("tips_enabled")
        private val KEY_FINGER_DRAW_FALLBACK = booleanPreferencesKey("finger_draw_fallback")
        private val KEY_HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
    }
}
