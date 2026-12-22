package com.worx.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.worx.contracts.ModeRegistry
import com.worx.contracts.StudioMode
import com.worx.ui.motion.WorxMotion
import com.worx.ui.theme.LocalWorxTokens
import com.worx.ui.theme.WorxGlassSurface
import com.worx.ui.theme.WorxTokens
import com.worx.ui.theme.concentricInnerRadius
import dev.chrisbanes.haze.HazeState

/**
 * Top-center pill switcher driven by [ModeRegistry] (`Vector | Layout | Code | Audit | Export`).
 */
@Composable
fun ModeSwitcher(
    activeMode: StudioMode,
    onModeSelected: (StudioMode) -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    thermalHeadroom: Float = 0f,
    modes: List<StudioMode> = StudioMode.entries,
) {
    val tokens = LocalWorxTokens.current
    val context = LocalContext.current
    val reducedMotion = WorxMotion.isReducedMotion(WorxMotion.readAnimatorDurationScale(context))
    val pillPadding = 4.dp
    val segmentWidth = 76.dp
    val segmentHeight = 36.dp
    val innerRadius = concentricInnerRadius(WorxTokens.RADIUS_SHELL, pillPadding)
    val selectedIndex = modes.indexOf(activeMode).coerceAtLeast(0)

    val indicatorOffset by animateDpAsState(
        targetValue = segmentWidth * selectedIndex,
        animationSpec = WorxMotion.specOrSnap(reducedMotion, WorxMotion.indicator()),
        label = "mode_indicator_offset",
    )

    WorxGlassSurface(
        hazeState = hazeState,
        thermalHeadroom = thermalHeadroom,
        shape = RoundedCornerShape(WorxTokens.RADIUS_SHELL),
        modifier = modifier,
    ) {
        Box(modifier = Modifier.padding(pillPadding)) {
            // Sliding translucent highlight pill
            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(segmentWidth)
                    .height(segmentHeight)
                    .clip(RoundedCornerShape(innerRadius))
                    .background(tokens.accentPrimary.copy(alpha = 0.22f)),
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                modes.forEach { mode ->
                    val spec = ModeRegistry[mode]
                    val label = spec?.label ?: mode.name
                    val isSelected = mode == activeMode
                    val textColor by animateColorAsState(
                        targetValue = if (isSelected) tokens.accentPrimary else tokens.contentSecondary,
                        animationSpec = WorxMotion.specOrSnap(reducedMotion, WorxMotion.quietFade()),
                        label = "mode_label_color",
                    )

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .width(segmentWidth)
                            .height(segmentHeight)
                            .clip(RoundedCornerShape(innerRadius))
                            .semantics {
                                selected = isSelected
                                contentDescription = "$label mode (shortcut ${spec?.shortcutKey ?: ""})"
                            }
                            .clickable(role = Role.Tab) { onModeSelected(mode) },
                    ) {
                        Text(
                            text = label,
                            color = textColor,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Isolation Mode breadcrumb chip showing nested parent path (`Home > Card > BuyBtn`) and exit trigger.
 */
@Composable
fun IsolationBreadcrumbChip(
    path: List<String>,
    onCrumbClick: (Int) -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    thermalHeadroom: Float = 0f,
) {
    if (path.isEmpty()) return
    val tokens = LocalWorxTokens.current

    WorxGlassSurface(
        hazeState = hazeState,
        thermalHeadroom = thermalHeadroom,
        shape = RoundedCornerShape(WorxTokens.RADIUS_INNER),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(
                text = "Isolation",
                color = tokens.accentPrimary,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.width(6.dp))

            path.forEachIndexed { index, segment ->
                val isLeaf = index == path.lastIndex
                Text(
                    text = segment,
                    color = if (isLeaf) tokens.contentPrimary else tokens.contentSecondary,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (isLeaf) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onCrumbClick(index) }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
                if (!isLeaf) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = tokens.contentMuted,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(6.dp))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(24.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Transparent)
                    .clickable(role = Role.Button, onClick = onExit),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Exit Isolation Mode",
                    tint = tokens.contentSecondary,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

/**
 * One-tap return pill (`← Back to <Mode>`) displayed after hopping across workspace modes.
 */
@Composable
fun PreviousModeReturnPill(
    previousMode: StudioMode?,
    onReturn: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    thermalHeadroom: Float = 0f,
) {
    if (previousMode == null) return
    val tokens = LocalWorxTokens.current
    val label = ModeRegistry[previousMode]?.label ?: previousMode.name

    WorxGlassSurface(
        hazeState = hazeState,
        thermalHeadroom = thermalHeadroom,
        shape = RoundedCornerShape(WorxTokens.RADIUS_INNER),
        modifier = modifier.clickable(role = Role.Button, onClick = onReturn),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = null,
                tint = tokens.accentPrimary,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = "Back to $label",
                color = tokens.contentPrimary,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}
