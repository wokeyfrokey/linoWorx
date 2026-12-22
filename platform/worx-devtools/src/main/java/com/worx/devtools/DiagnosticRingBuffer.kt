package com.worx.devtools

import com.worx.contracts.EngineErrorDto
import java.util.ArrayDeque
import java.util.Locale

data class PerformanceMetricsSnapshot(
    val fps: Float = 0f,
    val drawCommandCount: Int = 0,
    val thermalHeadroom: Float = 0f,
    val activeEffectQuality: Int = 2,
    val qualityOverride: Int? = null,
    val revision: Long = 0L,
)

/**
 * Thread-safe bounded ring buffer retaining the most recent [capacity] (default 100)
 * [EngineErrorDto] entries and formatting deterministic diagnostic reports.
 */
class DiagnosticRingBuffer(
    val capacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(capacity > 0) { "capacity must be > 0" }
    }

    private val lock = Any()
    private val entries = ArrayDeque<EngineErrorDto>(capacity)

    fun record(error: EngineErrorDto) {
        synchronized(lock) {
            if (entries.size >= capacity) {
                entries.removeFirst()
            }
            entries.addLast(error)
        }
    }

    fun recordAll(errors: List<EngineErrorDto>) {
        synchronized(lock) {
            for (err in errors) {
                if (entries.size >= capacity) {
                    entries.removeFirst()
                }
                entries.addLast(err)
            }
        }
    }

    fun snapshot(): List<EngineErrorDto> = synchronized(lock) {
        entries.toList()
    }

    fun size(): Int = synchronized(lock) {
        entries.size
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun formatDiagnosticReport(
        gitSha: String,
        engineApiVersion: Int,
        worxPlatformVer: String,
        metrics: PerformanceMetricsSnapshot,
    ): String {
        val errors = snapshot()
        val qualityLabel = metrics.qualityOverride?.toString() ?: "Auto(${metrics.activeEffectQuality})"
        return buildString {
            appendLine("=== LinoWorx Diagnostic Report ===")
            appendLine("worx_platform_ver=$worxPlatformVer")
            appendLine("engine_api_version=$engineApiVersion")
            appendLine("git_sha=$gitSha")
            appendLine("revision=${metrics.revision}")
            appendLine(
                String.format(
                    Locale.US,
                    "fps=%.1f draw_commands=%d thermal_headroom=%.2f quality=%s",
                    metrics.fps,
                    metrics.drawCommandCount,
                    metrics.thermalHeadroom,
                    qualityLabel,
                ),
            )
            appendLine("errors_count=${errors.size} (cap=$capacity)")
            if (errors.isEmpty()) {
                appendLine("(no errors recorded)")
            } else {
                errors.forEach { err ->
                    val loc = buildString {
                        if (err.nodeId != null) append(" node=${err.nodeId}")
                        if (err.line != null) append(" line=${err.line}")
                        if (err.column != null) append(":${err.column}")
                    }
                    appendLine("[${err.timestampMs}] ${err.code}$loc - ${err.message}")
                }
            }
        }.trimEnd()
    }

    companion object {
        const val DEFAULT_CAPACITY = 100
    }
}
