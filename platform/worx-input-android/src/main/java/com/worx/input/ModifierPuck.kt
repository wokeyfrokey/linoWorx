package com.worx.input

import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import kotlin.math.roundToInt

/**
 * Individual modifier slot rendered inside [ModifierPuck].
 */
enum class ModifierKey(val label: String, val a11yLabel: String) {
    SHIFT("Shift", "Shift modifier"),
    ALT("Alt", "Alt modifier"),
    NO_SNAP("No-Snap", "Disable snapping modifier"),
}

/**
 * Pure JVM state machine implementing press-and-hold momentary activation
 * and double-tap lock toggling for [ModifierPuck].
 */
class ModifierPuckStateMachine(
    private val doubleTapTimeoutMs: Long = 300L,
) {
    private val lastTapUpTimeMs = LongArray(ModifierKey.entries.size) { Long.MIN_VALUE }

    fun onPressDown(current: ModifierState, key: ModifierKey, eventTimeMs: Long): ModifierState =
        when (key) {
            ModifierKey.SHIFT -> current.copy(shift = true)
            ModifierKey.ALT -> current.copy(alt = true)
            ModifierKey.NO_SNAP -> current.copy(noSnap = true)
        }

    fun onRelease(current: ModifierState, key: ModifierKey, eventTimeMs: Long, canceled: Boolean = false): ModifierState {
        val cleared = when (key) {
            ModifierKey.SHIFT -> current.copy(shift = false)
            ModifierKey.ALT -> current.copy(alt = false)
            ModifierKey.NO_SNAP -> current.copy(noSnap = false)
        }
        if (canceled) return cleared

        val idx = key.ordinal
        val prev = lastTapUpTimeMs[idx]
        return if (prev != Long.MIN_VALUE && (eventTimeMs - prev) in 0L..doubleTapTimeoutMs) {
            lastTapUpTimeMs[idx] = Long.MIN_VALUE
            toggleLock(cleared, key)
        } else {
            lastTapUpTimeMs[idx] = eventTimeMs
            cleared
        }
    }

    fun toggleLock(current: ModifierState, key: ModifierKey): ModifierState = when (key) {
        ModifierKey.SHIFT -> current.copy(shiftLocked = !current.shiftLocked)
        ModifierKey.ALT -> current.copy(altLocked = !current.altLocked)
        ModifierKey.NO_SNAP -> current.copy(noSnapLocked = !current.noSnapLocked)
    }
}

/**
 * Mirrorable thumb-edge floating modifier cluster (`Shift`, `Alt`, `No-Snap`).
 *
 * - Supports press-and-hold momentary activation OR double-tap lock.
 * - Automatically aligns opposite the writing hand ([Handedness.RIGHT] -> left thumb edge).
 * - Applies [ViewCompat.setSystemGestureExclusionRects] strictly to the puck's active handle rect.
 * - Provides full accessibility semantics (`contentDescription`, `stateDescription`, `toggleableState`).
 */
@Composable
fun ModifierPuck(
    state: ModifierState,
    onStateChange: (ModifierState) -> Unit,
    handedness: Handedness = Handedness.RIGHT,
    modifier: Modifier = Modifier,
    doubleTapTimeoutMs: Long = 300L,
    enabled: Boolean = true,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val densityPx = density.density
    val latestState by rememberUpdatedState(state)
    val latestOnChange by rememberUpdatedState(onStateChange)
    val stateMachine = remember(doubleTapTimeoutMs) { ModifierPuckStateMachine(doubleTapTimeoutMs) }

    val exclusionRect = remember { Rect() }
    val exclusionList = remember { ArrayList<Rect>(1) }
    var lastBoundsValid by remember { mutableStateOf(false) }
    val viewLocation = remember { IntArray(2) }

    val textPaint = remember(densityPx) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12f * densityPx
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            color = Color.WHITE
        }
    }
    val fontMetrics = remember { Paint.FontMetrics() }

    val containerPaddingPx = with(density) { 6.dp.roundToPx() }
    val buttonWidthPx = with(density) { 74.dp.roundToPx() }
    val buttonHeightPx = with(density) { 44.dp.roundToPx() }
    val buttonGapPx = with(density) { 6.dp.roundToPx() }
    val outerRadiusPx = with(density) { 18.dp.toPx() }
    val innerRadiusPx = with(density) { 12.dp.toPx() }
    val rimStrokePx = with(density) { 1.dp.toPx() }
    val lockDotRadiusPx = with(density) { 3.dp.toPx() }
    val lockDotInsetPx = with(density) { 8.dp.toPx() }

    DisposableEffect(view) {
        onDispose {
            ViewCompat.setSystemGestureExclusionRects(view, emptyList())
        }
    }

    val containerLabel = if (handedness == Handedness.RIGHT) {
        "Modifier puck, left thumb edge"
    } else {
        "Modifier puck, right thumb edge"
    }

    Layout(
        modifier = modifier
            .onGloballyPositioned { coordinates ->
                val windowBounds = coordinates.boundsInWindow()
                view.getLocationInWindow(viewLocation)
                val left = (windowBounds.left - viewLocation[0]).roundToInt()
                val top = (windowBounds.top - viewLocation[1]).roundToInt()
                val right = (windowBounds.right - viewLocation[0]).roundToInt()
                val bottom = (windowBounds.bottom - viewLocation[1]).roundToInt()
                exclusionRect.set(left, top, right, bottom)
                exclusionList.clear()
                exclusionList.add(exclusionRect)
                lastBoundsValid = right > left && bottom > top
                if (lastBoundsValid && enabled) {
                    ViewCompat.setSystemGestureExclusionRects(view, exclusionList)
                } else {
                    ViewCompat.setSystemGestureExclusionRects(view, emptyList())
                }
            }
            .semantics {
                contentDescription = containerLabel
            }
            .drawBehind {
                // Glassmorphic dark translucent container + 1 dp specular hairline rim
                drawRoundRect(
                    color = androidx.compose.ui.graphics.Color(0xCC181B22),
                    cornerRadius = CornerRadius(outerRadiusPx, outerRadiusPx),
                )
                drawRoundRect(
                    color = androidx.compose.ui.graphics.Color(0x33FFFFFF),
                    cornerRadius = CornerRadius(outerRadiusPx, outerRadiusPx),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = rimStrokePx),
                )
            },
        content = {
            val keys = ModifierKey.entries
            for (key in keys) {
                val isMomentary = when (key) {
                    ModifierKey.SHIFT -> state.shift
                    ModifierKey.ALT -> state.alt
                    ModifierKey.NO_SNAP -> state.noSnap
                }
                val isLocked = when (key) {
                    ModifierKey.SHIFT -> state.shiftLocked
                    ModifierKey.ALT -> state.altLocked
                    ModifierKey.NO_SNAP -> state.noSnapLocked
                }
                val isActive = isMomentary || isLocked
                val statusText = when {
                    isLocked -> "Locked"
                    isMomentary -> "Active"
                    else -> "Off"
                }

                ModifierKeyButton(
                    key = key,
                    isActive = isActive,
                    isLocked = isLocked,
                    statusText = statusText,
                    enabled = enabled,
                    innerRadiusPx = innerRadiusPx,
                    rimStrokePx = rimStrokePx,
                    lockDotRadiusPx = lockDotRadiusPx,
                    lockDotInsetPx = lockDotInsetPx,
                    handedness = handedness,
                    textPaint = textPaint,
                    fontMetrics = fontMetrics,
                    onPressDown = { timeMs ->
                        latestOnChange(stateMachine.onPressDown(latestState, key, timeMs))
                    },
                    onRelease = { timeMs, canceled ->
                        latestOnChange(stateMachine.onRelease(latestState, key, timeMs, canceled))
                    },
                    onToggleLock = {
                        latestOnChange(stateMachine.toggleLock(latestState, key))
                    },
                )
            }
        },
    ) { measurables, constraints ->
        val childConstraints = Constraints.fixed(buttonWidthPx, buttonHeightPx)
        val placeables = measurables.map { it.measure(childConstraints) }
        val totalWidth = (buttonWidthPx + containerPaddingPx * 2).coerceAtLeast(constraints.minWidth)
        val totalHeight = (
            containerPaddingPx * 2 +
                placeables.size * buttonHeightPx +
                (placeables.size - 1).coerceAtLeast(0) * buttonGapPx
            ).coerceAtLeast(constraints.minHeight)

        layout(totalWidth, totalHeight) {
            var y = containerPaddingPx
            for (placeable in placeables) {
                placeable.placeRelative(containerPaddingPx, y)
                y += buttonHeightPx + buttonGapPx
            }
        }
    }
}

@Composable
private fun ModifierKeyButton(
    key: ModifierKey,
    isActive: Boolean,
    isLocked: Boolean,
    statusText: String,
    enabled: Boolean,
    innerRadiusPx: Float,
    rimStrokePx: Float,
    lockDotRadiusPx: Float,
    lockDotInsetPx: Float,
    handedness: Handedness,
    textPaint: Paint,
    fontMetrics: Paint.FontMetrics,
    onPressDown: (Long) -> Unit,
    onRelease: (Long, Boolean) -> Unit,
    onToggleLock: () -> Unit,
) {
    val bgColor = when {
        !enabled -> androidx.compose.ui.graphics.Color(0x332A2F3B)
        isLocked -> androidx.compose.ui.graphics.Color(0xE63B82F6)
        isActive -> androidx.compose.ui.graphics.Color(0xB34E9BFF)
        else -> androidx.compose.ui.graphics.Color(0x4DFFFFFF)
    }
    val borderColor = if (isActive) {
        androidx.compose.ui.graphics.Color(0xB3FFFFFF)
    } else {
        androidx.compose.ui.graphics.Color(0x2EFFFFFF)
    }

    Layout(
        modifier = Modifier
            .semantics {
                contentDescription = key.a11yLabel
                stateDescription = statusText
                role = Role.Switch
                toggleableState = if (isActive) ToggleableState.On else ToggleableState.Off
                onClick(label = "Toggle ${key.label} lock") {
                    if (enabled) {
                        onToggleLock()
                        true
                    } else {
                        false
                    }
                }
            }
            .pointerInput(key, enabled) {
                if (!enabled) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        val downEvent = awaitPointerEvent()
                        val downChange = downEvent.changes.firstOrNull { !it.previousPressed && it.pressed }
                            ?: continue
                        downChange.consume()
                        onPressDown(downChange.uptimeMillis)

                        var pointerId = downChange.id
                        var released = false
                        while (!released) {
                            val nextEvent = awaitPointerEvent()
                            val change = nextEvent.changes.firstOrNull { it.id == pointerId }
                            if (change == null) {
                                onRelease(downChange.uptimeMillis, true)
                                released = true
                            } else if (!change.pressed) {
                                change.consume()
                                onRelease(change.uptimeMillis, false)
                                released = true
                            } else if (change.isConsumed) {
                                onRelease(change.uptimeMillis, true)
                                released = true
                            }
                        }
                    }
                }
            }
            .drawBehind {
                drawRoundRect(
                    color = bgColor,
                    topLeft = Offset.Zero,
                    size = Size(size.width, size.height),
                    cornerRadius = CornerRadius(innerRadiusPx, innerRadiusPx),
                )
                drawRoundRect(
                    color = borderColor,
                    topLeft = Offset.Zero,
                    size = Size(size.width, size.height),
                    cornerRadius = CornerRadius(innerRadiusPx, innerRadiusPx),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = rimStrokePx),
                )
                if (isLocked) {
                    val dotX = if (handedness == Handedness.RIGHT) {
                        size.width - lockDotInsetPx
                    } else {
                        lockDotInsetPx
                    }
                    drawCircle(
                        color = androidx.compose.ui.graphics.Color.White,
                        radius = lockDotRadiusPx,
                        center = Offset(dotX, lockDotInsetPx),
                    )
                }
                textPaint.color = if (enabled) Color.WHITE else Color.argb(140, 255, 255, 255)
                textPaint.getFontMetrics(fontMetrics)
                val centerY = size.height * 0.5f - (fontMetrics.ascent + fontMetrics.descent) * 0.5f
                drawContext.canvas.nativeCanvas.drawText(
                    key.label,
                    size.width * 0.5f,
                    centerY,
                    textPaint,
                )
            },
        content = {},
    ) { _, constraints ->
        layout(constraints.maxWidth, constraints.maxHeight) {}
    }
}
