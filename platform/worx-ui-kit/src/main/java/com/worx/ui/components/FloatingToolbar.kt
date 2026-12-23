package com.worx.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesomeMotion
import androidx.compose.material.icons.rounded.Colorize
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.NearMe
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.worx.contracts.Handedness
import com.worx.contracts.ModeRegistry
import com.worx.contracts.StudioMode
import com.worx.contracts.ToolId
import com.worx.ui.motion.WorxMotion
import com.worx.ui.theme.LocalWorxTokens
import com.worx.ui.theme.WorxGlassSurface
import com.worx.ui.theme.WorxTokens
import com.worx.ui.theme.concentricInnerRadius
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.delay

/**
 * Ghost opacity applied to floating chrome while an active stylus stroke is underway.
 */
const val DRAWING_RECEDED_ALPHA: Float = 0.25f

/** How long the active-tool announcement pill stays visible after a switch. */
private const val TOOL_PILL_TTL_MS = 1100L

fun toolDisplayName(tool: ToolId): String = when (tool) {
    ToolId.SELECT -> "Select"
    ToolId.NODE -> "Node"
    ToolId.PEN -> "Pen"
    ToolId.WIDTH_SPLINE -> "Width Spline"
    ToolId.SHAPE -> "Shape"
    ToolId.FRAME -> "Frame"
    ToolId.TEXT -> "Text"
    ToolId.COMPONENT_SLOT -> "Component Slot"
    ToolId.PICK_ELEMENT -> "Pick Element"
    ToolId.MEASURE -> "Measure"
    ToolId.REDLINE -> "Redline"
    ToolId.PIN_NOTE -> "Pin Note"
    ToolId.SLICE -> "Slice"
}

fun toolShortcutChar(tool: ToolId): Char? = when (tool) {
    ToolId.SELECT -> 'V'
    ToolId.NODE -> 'A'
    ToolId.PEN -> 'P'
    ToolId.WIDTH_SPLINE -> 'W'
    ToolId.SHAPE -> null
    ToolId.FRAME -> 'F'
    ToolId.TEXT -> 'T'
    ToolId.COMPONENT_SLOT -> null
    ToolId.PICK_ELEMENT -> 'I'
    ToolId.MEASURE -> 'M'
    ToolId.REDLINE -> 'R'
    ToolId.PIN_NOTE -> null
    ToolId.SLICE -> 'S'
}

private fun toolIconVector(tool: ToolId): ImageVector = when (tool) {
    ToolId.SELECT -> Icons.Rounded.NearMe
    ToolId.NODE -> Icons.Rounded.Gesture
    ToolId.PEN -> Icons.Rounded.Draw
    ToolId.WIDTH_SPLINE -> Icons.Rounded.AutoAwesomeMotion
    ToolId.SHAPE -> Icons.Rounded.Category
    ToolId.FRAME -> Icons.Rounded.CropFree
    ToolId.TEXT -> Icons.Rounded.TextFields
    ToolId.COMPONENT_SLOT -> Icons.Rounded.Widgets
    ToolId.PICK_ELEMENT -> Icons.Rounded.Colorize
    ToolId.MEASURE -> Icons.Rounded.Straighten
    ToolId.REDLINE -> Icons.Rounded.Edit
    ToolId.PIN_NOTE -> Icons.Rounded.PushPin
    ToolId.SLICE -> Icons.Rounded.ContentCut
}

/**
 * Mirrorable floating tool pill driven strictly by [ModeRegistry].
 * Auto-recedes to `0.25f` alpha while drawing, animated purely in the draw phase via
 * `Modifier.graphicsLayer` lambda so recompositions are avoided during strokes.
 */
@Composable
fun FloatingToolbar(
    activeMode: StudioMode,
    activeTool: ToolId,
    onToolSelected: (ToolId) -> Unit,
    modifier: Modifier = Modifier,
    handedness: Handedness = Handedness.RIGHT,
    isDrawingActive: Boolean = false,
    hazeState: HazeState? = null,
    thermalHeadroom: Float = 0f,
) {
    val context = LocalContext.current
    val reducedMotion = WorxMotion.isReducedMotion(WorxMotion.readAnimatorDurationScale(context))
    val tools = ModeRegistry[activeMode]?.tools ?: emptyList()

    val recededAlpha by animateFloatAsState(
        targetValue = if (isDrawingActive) DRAWING_RECEDED_ALPHA else 1f,
        animationSpec = WorxMotion.specOrSnap(reducedMotion, WorxMotion.quietFade()),
        label = "toolbar_recede_alpha",
    )
    // Tuck subtly toward the nearest edge when receding while drawing.
    val edgeTuckPx by animateFloatAsState(
        targetValue = if (isDrawingActive) {
            if (handedness == Handedness.RIGHT) -8f else 8f
        } else {
            0f
        },
        animationSpec = WorxMotion.specOrSnap(reducedMotion, WorxMotion.quietFade()),
        label = "toolbar_edge_tuck",
    )

    val outerPadding = 6.dp
    val buttonRadius = concentricInnerRadius(WorxTokens.RADIUS_SHELL, outerPadding)
    val tokens = LocalWorxTokens.current

    // Announce the active tool briefly whenever it changes (gesture/button agnostic).
    var pillLabel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(activeTool) {
        pillLabel = toolDisplayName(activeTool)
        delay(TOOL_PILL_TTL_MS)
        pillLabel = null
    }

    WorxGlassSurface(
        hazeState = hazeState,
        thermalHeadroom = thermalHeadroom,
        shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
        modifier = modifier.graphicsLayer {
            alpha = recededAlpha
            translationX = edgeTuckPx
        },
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(outerPadding),
        ) {
            // Fading pill announces the newly active tool so icon switches stay legible.
            AnimatedVisibility(visible = pillLabel != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(tokens.accentPrimary.copy(alpha = 0.22f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = pillLabel.orEmpty(),
                        color = tokens.accentPrimary,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
            tools.forEach { tool ->
                ToolbarButton(
                    tool = tool,
                    isSelected = tool == activeTool,
                    cornerRadius = buttonRadius,
                    reducedMotion = reducedMotion,
                    onClick = { onToolSelected(tool) },
                )
            }
        }
    }
}

@Composable
private fun ToolbarButton(
    tool: ToolId,
    isSelected: Boolean,
    cornerRadius: androidx.compose.ui.unit.Dp,
    reducedMotion: Boolean,
    onClick: () -> Unit,
) {
    val tokens = LocalWorxTokens.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = WorxMotion.specOrSnap(reducedMotion, WorxMotion.tactile()),
        label = "tool_press_scale",
    )
    val label = toolDisplayName(tool)
    val shortcut = toolShortcutChar(tool)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(WorxTokens.MIN_TAP_TARGET)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(cornerRadius))
            .background(
                if (isSelected) tokens.accentPrimary.copy(alpha = 0.22f) else Color.Transparent,
            )
            .semantics {
                selected = isSelected
                contentDescription = if (shortcut != null) "$label ($shortcut)" else label
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            ),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = toolIconVector(tool),
                contentDescription = null,
                tint = if (isSelected) tokens.accentPrimary else tokens.contentSecondary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                color = if (isSelected) tokens.accentPrimary else tokens.contentMuted,
                fontSize = 7.sp,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}
