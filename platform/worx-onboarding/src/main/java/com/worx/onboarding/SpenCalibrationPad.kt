package com.worx.onboarding

import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.worx.contracts.OnboardingState
import com.worx.contracts.PressureCurve
import kotlin.math.sqrt

data class PressureCalibrationResult(
    val pressureMin: Float,
    val pressureMax: Float,
    val strokeCount: Int,
)

/**
 * Pure JVM helper computing clamped `pressureMin` / `pressureMax` from active stylus
 * `AXIS_PRESSURE` samples (handles Android drivers reporting slightly outside 0.0..1.0).
 */
object PressureCalibrator {
    private const val MIN_RANGE = 0.05f

    fun computeFromStrokes(strokes: List<List<Float>>): PressureCalibrationResult {
        val samples = strokes.flatten().filter { it.isFinite() && it >= 0f }
        if (samples.isEmpty()) {
            return PressureCalibrationResult(
                pressureMin = 0.05f,
                pressureMax = 0.95f,
                strokeCount = 0,
            )
        }
        val rawMin = samples.minOrNull()?.coerceIn(0f, 0.9f) ?: 0.05f
        val rawMax = samples.maxOrNull()?.coerceIn(rawMin + MIN_RANGE, 1.5f) ?: 0.95f
        return PressureCalibrationResult(
            pressureMin = rawMin,
            pressureMax = rawMax,
            strokeCount = strokes.count { it.isNotEmpty() },
        )
    }

    fun curveSamples(
        min: Float,
        max: Float,
        curve: PressureCurve,
        steps: Int = 16,
    ): List<Float> {
        val state = OnboardingState(
            pressureMin = min,
            pressureMax = max,
            pressureCurve = curve,
        )
        return (0..steps).map { idx ->
            val raw = min + (max - min) * (idx.toFloat() / steps.toFloat())
            when (curve) {
                PressureCurve.SOFT -> sqrt(state.calibratePressure(raw).coerceIn(0f, 1f))
                else -> state.calibratePressure(raw)
            }
        }
    }
}

private val STROKE_LABELS = listOf("1. Light line", "2. Medium line", "3. Firm press")

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SpenCalibrationPad(
    pressureMin: Float,
    pressureMax: Float,
    pressureCurve: PressureCurve,
    onCalibrationChanged: (min: Float, max: Float, curve: PressureCurve) -> Unit,
    modifier: Modifier = Modifier,
) {
    val recordedStrokes = remember { mutableStateListOf<List<Float>>() }
    var currentStroke by remember { mutableStateOf<MutableList<Float>?>(null) }

    val nextPrompt = if (recordedStrokes.size < 3) {
        "Draw ${STROKE_LABELS[recordedStrokes.size]}"
    } else {
        "Calibrated (${"%.2f".format(pressureMin)} – ${"%.2f".format(pressureMax)})"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "S-Pen Pressure (${recordedStrokes.size.coerceAtMost(3)}/3): $nextPrompt",
                style = MaterialTheme.typography.labelMedium,
            )
            OutlinedButton(
                onClick = {
                    recordedStrokes.clear()
                    currentStroke = null
                    onCalibrationChanged(0.05f, 0.95f, pressureCurve)
                },
            ) {
                Text("Reset")
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                )
                .semantics { contentDescription = "S-Pen 3-stroke pressure calibration pad" }
                .pointerInteropFilter { event ->
                    val pressure = event.getAxisValue(MotionEvent.AXIS_PRESSURE)
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            currentStroke = mutableListOf(pressure)
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            currentStroke?.add(pressure)
                            true
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            currentStroke?.let { finished ->
                                if (finished.isNotEmpty() && recordedStrokes.size < 3) {
                                    recordedStrokes.add(finished.toList())
                                    val result = PressureCalibrator.computeFromStrokes(recordedStrokes)
                                    onCalibrationChanged(
                                        result.pressureMin,
                                        result.pressureMax,
                                        pressureCurve,
                                    )
                                }
                            }
                            currentStroke = null
                            true
                        }
                        else -> false
                    }
                },
        ) {
            val samples = PressureCalibrator.curveSamples(
                min = pressureMin,
                max = pressureMax,
                curve = pressureCurve,
                steps = 20,
            )
            if (samples.size >= 2) {
                val path = Path()
                samples.forEachIndexed { idx, value ->
                    val x = (idx.toFloat() / (samples.size - 1)) * size.width
                    val y = size.height - (value.coerceIn(0f, 1f) * (size.height - 16f) + 8f)
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(
                    path = path,
                    color = Color(0xFF1565C0),
                    style = Stroke(width = 4f),
                )
                drawLine(
                    color = Color.Gray.copy(alpha = 0.35f),
                    start = Offset(0f, size.height - 8f),
                    end = Offset(size.width, 8f),
                    strokeWidth = 1.5f,
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(PressureCurve.SOFT, PressureCurve.LINEAR, PressureCurve.FIRM).forEach { curve ->
                FilterChip(
                    selected = pressureCurve == curve,
                    onClick = { onCalibrationChanged(pressureMin, pressureMax, curve) },
                    label = { Text(curve.name.lowercase().replaceFirstChar { it.uppercase() }) },
                )
            }
        }
    }
}
