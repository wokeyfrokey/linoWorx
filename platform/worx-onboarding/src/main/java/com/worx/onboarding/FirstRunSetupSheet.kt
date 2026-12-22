package com.worx.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.worx.contracts.Handedness
import com.worx.contracts.MentalModelPreset
import com.worx.contracts.OnboardingState
import com.worx.contracts.PressureCurve

private val PRESET_LABELS = listOf(
    MentalModelPreset.FIGMA_LAYOUT to "Figma / UI Layout",
    MentalModelPreset.ILLUSTRATOR_VECTOR to "Illustrator / Vector",
    MentalModelPreset.AFFINITY_HYBRID to "Affinity / Hybrid",
    MentalModelPreset.CODE_FIRST to "Code / OpenCode",
)

private val STACK_OPTIONS = listOf("compose", "qml", "godot", "web")

/**
 * Single-sheet skippable first-run setup covering prior-tool preset, handedness mirror,
 * 3-stroke S-Pen pressure calibration, target stack, optional SAF bridge link, and collapsible
 * Samsung Air Command tip.
 */
@Composable
fun FirstRunSetupSheet(
    state: OnboardingState,
    onPresetSelected: (MentalModelPreset) -> Unit,
    onHandednessSelected: (Handedness) -> Unit,
    onPressureCalibrationChanged: (min: Float, max: Float, curve: PressureCurve) -> Unit,
    onTargetStackSelected: (String) -> Unit,
    onLinkBridgeFolder: () -> Unit,
    onStartDesigning: () -> Unit,
    onSkipSetup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showAirCommandTip by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "First Run Setup Sheet" },
        shape = RoundedCornerShape(20.dp),
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier
                .padding(20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Welcome to LinoWorx",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Quick setup (~15s). Every choice has a safe default and can be skipped.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text("What feels most familiar?", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PRESET_LABELS.forEach { (preset, label) ->
                    FilterChip(
                        selected = state.preset == preset,
                        onClick = { onPresetSelected(preset) },
                        label = { Text(label) },
                    )
                }
            }

            Text("Writing Hand (mirrors toolbar & modifier puck)", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = state.handedness == Handedness.RIGHT,
                    onClick = { onHandednessSelected(Handedness.RIGHT) },
                    label = { Text("Right-Handed") },
                )
                FilterChip(
                    selected = state.handedness == Handedness.LEFT,
                    onClick = { onHandednessSelected(Handedness.LEFT) },
                    label = { Text("Left-Handed") },
                )
            }

            SpenCalibrationPad(
                pressureMin = state.pressureMin,
                pressureMax = state.pressureMax,
                pressureCurve = state.pressureCurve,
                onCalibrationChanged = onPressureCalibrationChanged,
            )

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showAirCommandTip = !showAirCommandTip },
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = if (showAirCommandTip) {
                            "Samsung S-Pen Air Command tip (hide)"
                        } else {
                            "Samsung S-Pen Air Command tip (tap to view)"
                        },
                        style = MaterialTheme.typography.labelMedium,
                    )
                    if (showAirCommandTip) {
                        Text(
                            text = "One UI intercepts the side button while hovering for Air Command. " +
                                "Hold the side button while touching glass to trigger studio modifiers directly.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }

            Text("OpenCode Target Stack", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                STACK_OPTIONS.forEach { stack ->
                    FilterChip(
                        selected = state.defaultTargetStack == stack,
                        onClick = { onTargetStackSelected(stack) },
                        label = { Text(stack) },
                    )
                }
            }

            OutlinedButton(
                onClick = onLinkBridgeFolder,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Link Bridge Folder (Offline only — link later)")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onSkipSetup,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Skip Setup")
                }
                Button(
                    onClick = onStartDesigning,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Start Designing")
                }
            }
        }
    }
}
