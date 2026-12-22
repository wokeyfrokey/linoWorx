package com.worx.editor

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure helper adjusting a numeric literal inside [text]`[start..end]` while preserving any trailing
 * CSS unit (such as `px`, `dp`, `%`, `rem`, `em`). Clamps the adjusted value to `[min, max]`.
 *
 * Returns [text] unchanged if the span is out of bounds or does not start with a valid number.
 */
fun adjustNumericSpan(
    text: String,
    start: Int,
    end: Int,
    delta: Float,
    min: Float,
    max: Float,
): String {
    if (start < 0 || end > text.length || start >= end) return text
    val span = text.substring(start, end)
    var numEnd = 0
    if (numEnd < span.length && (span[numEnd] == '-' || span[numEnd] == '+')) {
        numEnd++
    }
    var seenDot = false
    while (numEnd < span.length) {
        val ch = span[numEnd]
        if (ch.isDigit()) {
            numEnd++
        } else if (ch == '.' && !seenDot) {
            seenDot = true
            numEnd++
        } else {
            break
        }
    }
    if (numEnd == 0 || (numEnd == 1 && (span[0] == '-' || span[0] == '+' || span[0] == '.'))) {
        return text
    }

    val currentValue = span.substring(0, numEnd).toFloatOrNull() ?: return text
    val unit = span.substring(numEnd)
    val safeMin = minOf(min, max)
    val safeMax = maxOf(min, max)
    val nextValue = (currentValue + delta).coerceIn(safeMin, safeMax)
    val formatted = formatCompactDecimal(nextValue)

    return buildString(text.length + 8) {
        append(text, 0, start)
        append(formatted)
        append(unit)
        append(text, end, text.length)
    }
}

/**
 * Formats an opacity/alpha scalar clamped to `0..1` with up to 2 decimal places.
 */
fun formatAlphaSpan(value: Float): String {
    val clamped = if (value.isFinite()) value.coerceIn(0f, 1f) else 1f
    val rounded = (clamped * 100f).roundToInt() / 100f
    return formatCompactDecimal(rounded)
}

/**
 * Formats RGB(A) byte channels (`0..255`) into an uppercase CSS hex string (`#RRGGBB` or `#RRGGBBAA`).
 */
fun formatHexColor(
    red: Int,
    green: Int,
    blue: Int,
    alpha: Int = 255,
): String {
    val r = red.coerceIn(0, 255)
    val g = green.coerceIn(0, 255)
    val b = blue.coerceIn(0, 255)
    val a = alpha.coerceIn(0, 255)
    return if (a == 255) {
        String.format(Locale.US, "#%02X%02X%02X", r, g, b)
    } else {
        String.format(Locale.US, "#%02X%02X%02X%02X", r, g, b, a)
    }
}

private fun formatCompactDecimal(value: Float): String {
    val rounded = (value * 100f).roundToInt() / 100f
    if (abs(rounded - rounded.roundToInt()) < 0.001f) {
        return rounded.roundToInt().toString()
    }
    return String.format(Locale.US, "%.2f", rounded)
        .trimEnd('0')
        .trimEnd('.')
}

/**
 * Lightweight S-Pen / finger horizontal drag scrubber for adjusting CSS spacing, radius, opacity,
 * or color-channel values inline without typing.
 */
@Composable
fun InlineCssScrubber(
    label: String,
    valueText: String,
    onDelta: (Float) -> Unit,
    modifier: Modifier = Modifier,
    step: Float = 1f,
    pixelsPerStep: Float = 12f,
) {
    Surface(
        modifier = modifier.pointerInput(step, pixelsPerStep, onDelta) {
            var accumulatedPx = 0f
            detectHorizontalDragGestures(
                onDragStart = { accumulatedPx = 0f },
                onDragEnd = { accumulatedPx = 0f },
                onDragCancel = { accumulatedPx = 0f },
                onHorizontalDrag = { change, dragAmount ->
                    change.consume()
                    accumulatedPx += dragAmount
                    val safePx = pixelsPerStep.coerceAtLeast(1f)
                    val steps = (accumulatedPx / safePx).toInt()
                    if (steps != 0) {
                        accumulatedPx -= steps * safePx
                        onDelta(steps * step)
                    }
                },
            )
        },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        tonalElevation = 4.dp,
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = { onDelta(-step) },
                modifier = Modifier.heightIn(min = 32.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(text = "−", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = valueText,
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
            )
            TextButton(
                onClick = { onDelta(step) },
                modifier = Modifier.heightIn(min = 32.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(text = "+", fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
