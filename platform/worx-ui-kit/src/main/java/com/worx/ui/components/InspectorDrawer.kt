package com.worx.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.worx.contracts.AnnotationDto
import com.worx.contracts.BooleanOpDto
import com.worx.contracts.InspectorSection
import com.worx.contracts.ModeRegistry
import com.worx.contracts.StudioMode
import com.worx.ui.theme.LocalWorxTokens

enum class InspectorDrawerTab(val label: String) {
    LAYERS("Layers"),
    INSPECT("Inspect"),
    BRIDGE("Bridge"),
}

data class BoxModelSummary(
    val display: String = "flex",
    val direction: String = "row",
    val gap: String = "0px",
    val paddingTop: String = "0",
    val paddingRight: String = "0",
    val paddingBottom: String = "0",
    val paddingLeft: String = "0",
    val marginTop: String = "0",
    val marginRight: String = "0",
    val marginBottom: String = "0",
    val marginLeft: String = "0",
)

data class AppearanceRowItem(
    val label: String,
    val value: String,
    val tokenName: String? = null,
    val isOverridden: Boolean = false,
)

data class SlicePresetOption(
    val id: String,
    val label: String,
    val format: String,
    val scaleLabel: String,
)

data class InspectorSummaryState(
    val selectedNodeName: String? = null,
    val cssClass: String? = null,
    val tokens: List<String> = emptyList(),
    val inheritedTokens: List<String> = emptyList(),
    val boxModel: BoxModelSummary = BoxModelSummary(),
    val appearanceRows: List<AppearanceRowItem> = emptyList(),
    val widthStopCount: Int = 0,
    val geometrySummary: String = "—",
    val sizingSummary: String = "Hug / Hug",
    val textStyleSummary: String = "—",
    val underlayOpacity: Float = 0.5f,
    val redlines: List<AnnotationDto> = emptyList(),
    val diffDeltaCount: Int = 0,
    val slicePresets: List<SlicePresetOption> = DEFAULT_SLICE_PRESETS,
    val readyForOpenCode: Boolean = false,
) {
    companion object {
        val DEFAULT_SLICE_PRESETS = listOf(
            SlicePresetOption("svg_clean", "Vector SVG", "SVG", "1x"),
            SlicePresetOption("png_2x", "Preview PNG", "PNG", "2x"),
            SlicePresetOption("css_tokens", "CSS Sheet", "CSS", "—"),
        )
    }
}

/**
 * Tabbed right drawer (`Layers / Inspect / Bridge`).
 * The `Inspect` tab renders strictly the sections declared in [ModeRegistry] for [activeMode].
 */
@Composable
fun InspectorDrawer(
    activeTab: InspectorDrawerTab,
    onTabSelected: (InspectorDrawerTab) -> Unit,
    activeMode: StudioMode,
    summary: InspectorSummaryState,
    onJumpToCssClass: (String) -> Unit = {},
    onTokenClick: (String) -> Unit = {},
    onBooleanOp: (BooleanOpDto) -> Unit = {},
    onUnderlayOpacityChange: (Float) -> Unit = {},
    onResolveRedline: (Long, Boolean) -> Unit = { _, _ -> },
    onExportSlice: (SlicePresetOption) -> Unit = {},
    onExportBundle: () -> Unit = {},
    onToggleReadyForOpenCode: (Boolean) -> Unit = {},
    layersContent: @Composable () -> Unit = {},
    bridgeContent: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val tokens = LocalWorxTokens.current

    Column(modifier = modifier.fillMaxSize()) {
        // Tab bar
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            InspectorDrawerTab.entries.forEach { tab ->
                val isSelected = tab == activeTab
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isSelected) tokens.accentPrimary.copy(alpha = 0.22f) else Color.Transparent,
                        )
                        .clickable { onTabSelected(tab) }
                        .padding(vertical = 7.dp),
                ) {
                    Text(
                        text = tab.label,
                        color = if (isSelected) tokens.accentPrimary else tokens.contentSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
        HorizontalDivider(color = tokens.hairlineDivider)

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when (activeTab) {
                InspectorDrawerTab.LAYERS -> layersContent()
                InspectorDrawerTab.INSPECT -> InspectorSectionsBody(
                    activeMode = activeMode,
                    summary = summary,
                    onJumpToCssClass = onJumpToCssClass,
                    onTokenClick = onTokenClick,
                    onBooleanOp = onBooleanOp,
                    onUnderlayOpacityChange = onUnderlayOpacityChange,
                    onResolveRedline = onResolveRedline,
                    onExportSlice = onExportSlice,
                    onExportBundle = onExportBundle,
                    onToggleReadyForOpenCode = onToggleReadyForOpenCode,
                )
                InspectorDrawerTab.BRIDGE -> bridgeContent()
            }
        }
    }
}

/**
 * Mode-driven inspector content body usable inside both single-tabbed drawers and dual-rail DeX panels.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InspectorSectionsBody(
    activeMode: StudioMode,
    summary: InspectorSummaryState,
    onJumpToCssClass: (String) -> Unit = {},
    onTokenClick: (String) -> Unit = {},
    onBooleanOp: (BooleanOpDto) -> Unit = {},
    onUnderlayOpacityChange: (Float) -> Unit = {},
    onResolveRedline: (Long, Boolean) -> Unit = { _, _ -> },
    onExportSlice: (SlicePresetOption) -> Unit = {},
    onExportBundle: () -> Unit = {},
    onToggleReadyForOpenCode: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val tokens = LocalWorxTokens.current
    val sections = ModeRegistry[activeMode]?.inspectorSections ?: emptyList()

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
    ) {
        if (summary.selectedNodeName != null) {
            Text(
                text = summary.selectedNodeName,
                color = tokens.contentPrimary,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            HorizontalDivider(color = tokens.hairlineDivider)
        }

        sections.forEach { section ->
            when (section) {
                InspectorSection.CSS_CLASS_CHIP -> {
                    SectionCard(title = "Class & Binding") {
                        val cssClass = summary.cssClass
                        if (!cssClass.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(tokens.accentPrimary.copy(alpha = 0.16f))
                                    .clickable { onJumpToCssClass(cssClass) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = cssClass,
                                    color = tokens.accentPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        } else {
                            Text("Unclassed node", color = tokens.contentMuted, fontSize = 12.sp)
                        }
                    }
                }

                InspectorSection.CSS_INHERITANCE -> {
                    SectionCard(title = "CSS Inheritance") {
                        if (summary.inheritedTokens.isEmpty()) {
                            Text("No inherited :root tokens", color = tokens.contentMuted, fontSize = 11.sp)
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                summary.inheritedTokens.forEach { token ->
                                    TokenBadge(label = token, onClick = { onTokenClick(token) })
                                }
                            }
                        }
                    }
                }

                InspectorSection.TOKEN_SWATCHES -> {
                    SectionCard(title = "Token Swatches") {
                        if (summary.tokens.isEmpty()) {
                            Text("No active tokens", color = tokens.contentMuted, fontSize = 11.sp)
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                summary.tokens.forEach { token ->
                                    TokenBadge(label = token, onClick = { onTokenClick(token) })
                                }
                            }
                        }
                    }
                }

                InspectorSection.TAFFY_BOX_MODEL -> {
                    SectionCard(title = "Layout Box (${summary.boxModel.display})") {
                        BoxModelDiagram(summary.boxModel)
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Dir: ${summary.boxModel.direction}", color = tokens.contentSecondary, fontSize = 11.sp)
                            Text("Gap: ${summary.boxModel.gap}", color = tokens.contentSecondary, fontSize = 11.sp)
                        }
                    }
                }

                InspectorSection.SIZING -> {
                    SectionCard(title = "Sizing") {
                        Text(summary.sizingSummary, color = tokens.contentPrimary, fontSize = 12.sp)
                    }
                }

                InspectorSection.APPEARANCE -> {
                    SectionCard(title = "Appearance") {
                        if (summary.appearanceRows.isEmpty()) {
                            Text("No fills, strokes, or effects", color = tokens.contentMuted, fontSize = 11.sp)
                        } else {
                            summary.appearanceRows.forEach { item ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                ) {
                                    Text(
                                        text = item.label,
                                        color = tokens.contentSecondary,
                                        fontSize = 11.sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (!item.tokenName.isNullOrBlank()) {
                                        TokenBadge(
                                            label = item.tokenName,
                                            onClick = { onTokenClick(item.tokenName) },
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                    }
                                    if (item.isOverridden) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(tokens.statusWarning),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                    }
                                    Text(
                                        text = item.value,
                                        color = tokens.contentPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }
                }

                InspectorSection.VECTOR_GEOMETRY -> {
                    SectionCard(title = "Vector Geometry") {
                        Text(summary.geometrySummary, color = tokens.contentPrimary, fontSize = 12.sp)
                    }
                }

                InspectorSection.WIDTH_PROFILE -> {
                    SectionCard(title = "Width Spline") {
                        Text(
                            text = "${summary.widthStopCount} stops",
                            color = tokens.contentPrimary,
                            fontSize = 12.sp,
                        )
                    }
                }

                InspectorSection.BOOLEANS -> {
                    SectionCard(title = "Boolean Ops") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            BooleanOpDto.entries.forEach { op ->
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(tokens.hairlineDivider)
                                        .clickable { onBooleanOp(op) }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                ) {
                                    Text(
                                        text = op.name.lowercase().replaceFirstChar { it.uppercase() },
                                        color = tokens.contentPrimary,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                        }
                    }
                }

                InspectorSection.TEXT_STYLE -> {
                    SectionCard(title = "Text Style") {
                        Text(summary.textStyleSummary, color = tokens.contentPrimary, fontSize = 12.sp)
                    }
                }

                InspectorSection.UNDERLAY_CONTROLS -> {
                    SectionCard(title = "Underlay & Audit") {
                        Text(
                            text = "Opacity ${(summary.underlayOpacity * 100).toInt()}%",
                            color = tokens.contentSecondary,
                            fontSize = 11.sp,
                        )
                        Slider(
                            value = summary.underlayOpacity.coerceIn(0f, 1f),
                            onValueChange = onUnderlayOpacityChange,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (summary.readyForOpenCode) {
                                        tokens.statusSuccess.copy(alpha = 0.16f)
                                    } else {
                                        tokens.hairlineDivider
                                    },
                                )
                                .clickable { onToggleReadyForOpenCode(!summary.readyForOpenCode) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = "Ready for OpenCode",
                                color = if (summary.readyForOpenCode) tokens.statusSuccess else tokens.contentPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = if (summary.readyForOpenCode) "ON" else "OFF",
                                color = if (summary.readyForOpenCode) tokens.statusSuccess else tokens.contentMuted,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                InspectorSection.REDLINE_LIST -> {
                    SectionCard(title = "Redlines (${summary.redlines.size})") {
                        if (summary.redlines.isEmpty()) {
                            Text("No pins on selection", color = tokens.contentMuted, fontSize = 11.sp)
                        } else {
                            summary.redlines.forEach { pin ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                ) {
                                    Text(
                                        text = "#${pin.pinNumber} ${pin.category}",
                                        color = if (pin.resolved) tokens.statusSuccess else tokens.statusWarning,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(tokens.hairlineDivider)
                                            .clickable { onResolveRedline(pin.nodeId, !pin.resolved) }
                                            .padding(horizontal = 6.dp, vertical = 3.dp),
                                    ) {
                                        Text(
                                            text = if (pin.resolved) "Reopen" else "Resolve",
                                            color = tokens.contentPrimary,
                                            fontSize = 10.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                InspectorSection.DIFF_DELTAS -> {
                    SectionCard(title = "Diff Deltas") {
                        Text(
                            text = "${summary.diffDeltaCount} pending change(s) vs baseline",
                            color = tokens.contentPrimary,
                            fontSize = 12.sp,
                        )
                    }
                }

                InspectorSection.SLICE_PRESETS -> {
                    SectionCard(title = "Slice Presets") {
                        summary.slicePresets.forEach { preset ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(tokens.hairlineDivider)
                                    .clickable { onExportSlice(preset) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = preset.label,
                                    color = tokens.contentPrimary,
                                    fontSize = 11.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${preset.format} · ${preset.scaleLabel}",
                                    color = tokens.accentPrimary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                InspectorSection.BUNDLE_EXPORT -> {
                    SectionCard(title = "OpenCode Bundle") {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(tokens.accentPrimary)
                                .clickable(onClick = onExportBundle)
                                .padding(vertical = 8.dp),
                        ) {
                            Text(
                                text = "Export Handoff Bundle",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit,
) {
    val tokens = LocalWorxTokens.current
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(tokens.hairlineDivider.copy(alpha = 0.6f))
            .padding(10.dp),
    ) {
        Text(
            text = title,
            color = tokens.contentSecondary,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
        )
        content()
    }
}

@Composable
private fun TokenBadge(label: String, onClick: () -> Unit) {
    val tokens = LocalWorxTokens.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(5.dp))
            .background(tokens.accentPrimary.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            color = tokens.accentPrimary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun BoxModelDiagram(box: BoxModelSummary) {
    val tokens = LocalWorxTokens.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, tokens.hairlineDivider, RoundedCornerShape(8.dp))
            .padding(vertical = 4.dp, horizontal = 8.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("M ${box.marginTop}", color = tokens.contentMuted, fontSize = 9.sp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(box.marginLeft, color = tokens.contentMuted, fontSize = 9.sp)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .border(1.dp, tokens.accentPrimary.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("P ${box.paddingTop}", color = tokens.accentPrimary, fontSize = 9.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(box.paddingLeft, color = tokens.accentPrimary, fontSize = 9.sp)
                            Text("Box", color = tokens.contentPrimary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text(box.paddingRight, color = tokens.accentPrimary, fontSize = 9.sp)
                        }
                        Text(box.paddingBottom, color = tokens.accentPrimary, fontSize = 9.sp)
                    }
                }
                Text(box.marginRight, color = tokens.contentMuted, fontSize = 9.sp)
            }
            Text(box.marginBottom, color = tokens.contentMuted, fontSize = 9.sp)
        }
    }
}
