package com.worx.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.worx.contracts.PlaygroundQuest
import com.worx.contracts.StudioEvent
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.io.InputStream
import kotlin.math.abs

const val PLAYGROUND_ASSET_NAME = "onboarding_playground.worx"
const val PLAYGROUND_SCRATCH_FILE = "playground_session.worx"

/**
 * Pure JVM evaluator deriving playground quest completion from real [StudioEvent] emissions.
 */
class PlaygroundQuestEvaluator(
    initialCompleted: Set<PlaygroundQuest> = emptySet(),
) {
    private val _completed = initialCompleted.toMutableSet()
    private var initialZoom: Float? = null
    private var zoomChanged = false
    private var undoTriggered = false

    val completedQuests: Set<PlaygroundQuest> get() = _completed.toSet()

    /**
     * Returns the newly completed [PlaygroundQuest], or `null` if no new quest unlocked.
     */
    fun onEvent(event: StudioEvent): PlaygroundQuest? {
        return when (event) {
            is StudioEvent.CameraChanged -> {
                val base = initialZoom
                if (base == null) {
                    initialZoom = event.camera.zoom
                } else if (abs(event.camera.zoom - base) >= 0.05f) {
                    zoomChanged = true
                }
                maybeUnlockZoomAndUndo()
            }
            is StudioEvent.UndoExecuted -> {
                undoTriggered = true
                maybeUnlockZoomAndUndo()
            }
            is StudioEvent.WidthStopCommitted -> unlock(PlaygroundQuest.WIDTH_SPLINE_EDIT)
            is StudioEvent.LayoutTokenSnapped -> unlock(PlaygroundQuest.LAYOUT_TOKEN_SNAP)
            is StudioEvent.CssAppliedValid -> unlock(PlaygroundQuest.CSS_TOKEN_EDIT)
            is StudioEvent.AnnotationAdded -> unlock(PlaygroundQuest.REDLINE_PIN)
            else -> null
        }
    }

    private fun maybeUnlockZoomAndUndo(): PlaygroundQuest? {
        return if (zoomChanged && undoTriggered) {
            unlock(PlaygroundQuest.ZOOM_AND_UNDO)
        } else {
            null
        }
    }

    private fun unlock(quest: PlaygroundQuest): PlaygroundQuest? {
        return if (_completed.add(quest)) quest else null
    }
}

/**
 * Always copies `onboarding_playground.worx` into scratch cache storage so user exploration
 * never pollutes `Documents/WorxSuite/` or triggers spurious autosave checkpoints.
 */
fun copyPlaygroundToScratch(
    assetStreamProvider: () -> InputStream,
    cacheDir: File,
): File {
    if (!cacheDir.exists()) cacheDir.mkdirs()
    val scratchFile = File(cacheDir, PLAYGROUND_SCRATCH_FILE)
    assetStreamProvider().use { input ->
        scratchFile.outputStream().use { output ->
            input.copyTo(output)
        }
    }
    return scratchFile
}

private val QUEST_ORDER = listOf(
    PlaygroundQuest.ZOOM_AND_UNDO to "1. Pinch-zoom & 2-finger Undo",
    PlaygroundQuest.WIDTH_SPLINE_EDIT to "2. Edit Width Spline stop (W)",
    PlaygroundQuest.LAYOUT_TOKEN_SNAP to "3. Snap padding to CSS token",
    PlaygroundQuest.CSS_TOKEN_EDIT to "4. Edit live CSS token",
    PlaygroundQuest.REDLINE_PIN to "5. Drop 1 Redline pin (Audit)",
)

@Composable
fun PlaygroundQuestHud(
    events: Flow<StudioEvent>,
    completedQuests: Set<PlaygroundQuest>,
    onQuestCompleted: (PlaygroundQuest) -> Unit,
    onCreateBlankFile: () -> Unit,
    onKeepPlaying: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val evaluator = remember(completedQuests.isEmpty()) {
        PlaygroundQuestEvaluator(completedQuests)
    }

    LaunchedEffect(events) {
        events.collect { event ->
            val unlocked = evaluator.onEvent(event)
            if (unlocked != null) {
                onQuestCompleted(unlocked)
            }
        }
    }

    val allDone = completedQuests.containsAll(PlaygroundQuest.entries)
    var collapsed by rememberSaveable { mutableStateOf(false) }

    Surface(
        modifier = modifier.semantics { contentDescription = "Playground 5-step checklist" },
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 5.dp,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { collapsed = !collapsed }
                    .semantics { contentDescription = if (collapsed) "Expand playground checklist" else "Collapse playground checklist" }
                    .padding(end = 4.dp),
            ) {
                Text(
                    text = "Playground (${completedQuests.size}/5)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (collapsed) "▸" else "▾",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!collapsed) {
                QUEST_ORDER.forEach { (quest, label) ->
                    val done = quest in completedQuests
                    Text(
                        text = if (done) "[x] $label" else "[ ] $label",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (done) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            if (allDone && !collapsed) {
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = onCreateBlankFile) {
                        Text("Create Blank File")
                    }
                    OutlinedButton(onClick = onKeepPlaying) {
                        Text("Keep Playing")
                    }
                }
            }
        }
    }
}
