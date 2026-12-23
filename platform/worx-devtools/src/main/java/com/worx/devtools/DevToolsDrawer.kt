package com.worx.devtools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.worx.contracts.EngineErrorDto
import java.util.Locale

private val QUALITY_OPTIONS = listOf(
    null to "Auto",
    0 to "0",
    1 to "1",
    2 to "2",
)

/**
 * On-device DevTools drawer displaying active Git SHA, `engine_api_version`, live FPS /
 * `DrawCommand` / thermal overlay toggle, quality override (`Auto / 0 / 1 / 2`),
 * ring-buffered `EngineError` viewer + Copy Report button, and EncryptedSharedPreferences PAT input.
 */
@Composable
fun DevToolsDrawer(
    gitSha: String,
    engineApiVersion: Int,
    worxPlatformVer: String,
    overlayEnabled: Boolean,
    metrics: PerformanceMetricsSnapshot,
    errors: List<EngineErrorDto>,
    updateStatusText: String = "",
    isUpdateAvailable: Boolean = false,
    isDownloadingUpdate: Boolean = false,
    onToggleOverlay: (Boolean) -> Unit,
    onQualityOverrideSelected: (Int?) -> Unit,
    onCheckForUpdate: (runtimePat: String?) -> Unit,
    onDownloadUpdate: () -> Unit = {},
    onFormatReport: () -> String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val tokenStore = remember(context) { EncryptedTokenStore(context) }
    var patInput by remember { mutableStateOf(tokenStore.readPat().orEmpty()) }
    var copiedNotice by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "DevTools Drawer" },
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 5.dp,
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "DevTools",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            Text(
                text = "SHA: ${gitSha.take(7)}  ·  engine_api_version: $engineApiVersion  ·  platform: $worxPlatformVer",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "FPS / DrawCommand / Thermal Overlay",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "%.1f fps · %d cmds · thermal %.2f",
                            metrics.fps,
                            metrics.drawCommandCount,
                            metrics.thermalHeadroom,
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = overlayEnabled,
                    onCheckedChange = onToggleOverlay,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Effect Quality Override", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QUALITY_OPTIONS.forEach { (value, label) ->
                        FilterChip(
                            selected = metrics.qualityOverride == value,
                            onClick = { onQualityOverrideSelected(value) },
                            label = { Text(label) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "GitHub Dev Release (${GitHubReleaseUpdater.DEFAULT_RELEASE_TAG})",
                    style = MaterialTheme.typography.labelMedium,
                )
                OutlinedTextField(
                    value = patInput,
                    onValueChange = { patInput = it },
                    label = { Text("Optional read-only PAT (encrypted)") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { tokenStore.savePat(patInput) }) {
                        Text("Save PAT")
                    }
                    OutlinedButton(
                        onClick = {
                            patInput = ""
                            tokenStore.clearPat()
                        },
                    ) {
                        Text("Clear")
                    }
                    Button(onClick = { onCheckForUpdate(patInput.ifBlank { null }) }) {
                        Text("Check Update")
                    }
                    if (isUpdateAvailable) {
                        Button(
                            onClick = onDownloadUpdate,
                            enabled = !isDownloadingUpdate,
                        ) {
                            Text(if (isDownloadingUpdate) "Downloading…" else "Download & Install")
                        }
                    }
                }
                if (updateStatusText.isNotBlank()) {
                    Text(
                        text = updateStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(10.dp),
                    )
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "EngineError Ring (${errors.size}/${DiagnosticRingBuffer.DEFAULT_CAPACITY})",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    OutlinedButton(
                        onClick = {
                            val report = onFormatReport()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("LinoWorx Diagnostics", report))
                            copiedNotice = true
                        },
                    ) {
                        Text(if (copiedNotice) "Copied" else "Copy Report")
                    }
                }
                if (errors.isEmpty()) {
                    Text(
                        text = "No EngineErrors recorded.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    errors.takeLast(8).forEach { err ->
                        Text(
                            text = "${err.code}: ${err.message}",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}
