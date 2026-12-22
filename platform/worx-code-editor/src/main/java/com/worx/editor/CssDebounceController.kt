package com.worx.editor

import com.worx.contracts.CssApplyResultDto
import com.worx.contracts.CssDiagnosticDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coroutine- and clock-injectable CSS edit debouncer.
 *
 * Uses a 120 ms normal debounce window that widens to 220 ms when thermal headroom exceeds 0.85,
 * exposes [flushNow] for immediate commits during mode switching, and preserves [lastValidText]
 * whenever [onApply] rejects a stylesheet due to syntax errors.
 */
class CssDebounceController(
    private val scope: CoroutineScope,
    initialText: String = "",
    private val onApply: (String) -> CssApplyResultDto,
    private val timeSourceMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _pendingText = MutableStateFlow<String?>(null)
    val pendingTextState: StateFlow<String?> = _pendingText.asStateFlow()
    val pendingText: String?
        get() = _pendingText.value

    private val _lastValidText = MutableStateFlow(initialText)
    val lastValidTextState: StateFlow<String> = _lastValidText.asStateFlow()
    val lastValidText: String
        get() = _lastValidText.value

    private val _diagnostics = MutableStateFlow<List<CssDiagnosticDto>>(emptyList())
    val diagnosticsState: StateFlow<List<CssDiagnosticDto>> = _diagnostics.asStateFlow()
    val diagnostics: List<CssDiagnosticDto>
        get() = _diagnostics.value

    private val _thermalHeadroom = MutableStateFlow(0f)
    val thermalHeadroomState: StateFlow<Float> = _thermalHeadroom.asStateFlow()
    val thermalHeadroom: Float
        get() = _thermalHeadroom.value

    @Volatile
    private var lastAppliedTimestampMs: Long = 0L

    private var debounceJob: Job? = null

    /**
     * Active debounce window in milliseconds based on current [thermalHeadroom].
     */
    fun currentDebounceDelayMs(): Long =
        if (_thermalHeadroom.value > THERMAL_THROTTLE_THRESHOLD) {
            THROTTLED_DEBOUNCE_MS
        } else {
            NORMAL_DEBOUNCE_MS
        }

    /**
     * Updates the current device thermal headroom ratio (from ADPF).
     * Values above [THERMAL_THROTTLE_THRESHOLD] widen the debounce window to [THROTTLED_DEBOUNCE_MS].
     */
    fun updateThermalHeadroom(headroom: Float) {
        val sanitized = if (headroom.isFinite()) headroom.coerceAtLeast(0f) else 0f
        _thermalHeadroom.value = sanitized
    }

    /**
     * Schedules [text] to be applied after [currentDebounceDelayMs].
     * Cancels any previously scheduled uncommitted edit.
     */
    fun onTextChanged(text: String) {
        _pendingText.value = text
        debounceJob?.cancel()
        val delayMs = currentDebounceDelayMs()
        debounceJob = scope.launch {
            delay(delayMs)
            commitPending()
        }
    }

    /**
     * Immediately applies any pending text without waiting for the debounce timer.
     * Intended for workspace mode switches or explicit save/export triggers.
     */
    fun flushNow(): CssApplyResultDto? {
        debounceJob?.cancel()
        debounceJob = null
        return commitPending()
    }

    /**
     * Replaces the known-valid baseline text (for example when loading a new document)
     * and cancels any stale pending edit.
     */
    fun reset(validText: String) {
        debounceJob?.cancel()
        debounceJob = null
        _pendingText.value = null
        _lastValidText.value = validText
        _diagnostics.value = emptyList()
    }

    /**
     * Cancels any pending scheduled debounce coroutine without applying changes.
     */
    fun cancel() {
        debounceJob?.cancel()
        debounceJob = null
    }

    fun lastAppliedAtMs(): Long = lastAppliedTimestampMs

    private fun commitPending(): CssApplyResultDto? {
        val text = _pendingText.value ?: return null
        _pendingText.value = null
        val result = onApply(text)
        lastAppliedTimestampMs = timeSourceMs()
        _diagnostics.value = result.diagnostics
        if (result.accepted) {
            _lastValidText.value = text
        }
        return result
    }

    companion object {
        const val NORMAL_DEBOUNCE_MS: Long = 120L
        const val THROTTLED_DEBOUNCE_MS: Long = 220L
        const val THERMAL_THROTTLE_THRESHOLD: Float = 0.85f
    }
}
