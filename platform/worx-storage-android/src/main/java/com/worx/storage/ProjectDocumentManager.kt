package com.worx.storage

import android.content.Intent
import com.worx.contracts.EngineGateway
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Atomically writes [bytes] to [target] via a sibling `.tmp` file, flushing and calling `fsync`
 * before renaming over [target]. Cleans up the `.tmp` file if anything fails so no stale temp
 * files remain on disk.
 */
fun writeAtomicBytes(target: File, bytes: ByteArray) {
    val parentDir = target.parentFile
    if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
        throw IOException("Failed to create parent directory: ${parentDir.absolutePath}")
    }

    val tmpFile = File(parentDir ?: File("."), "${target.name}${WorxSuiteHubPaths.TMP_SUFFIX}")
    var moved = false
    try {
        FileOutputStream(tmpFile).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }

        val tmpPath = tmpFile.toPath()
        val targetPath = target.toPath()
        try {
            Files.move(
                tmpPath,
                targetPath,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                tmpPath,
                targetPath,
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
        moved = true
    } finally {
        if (!moved && tmpFile.exists()) {
            tmpFile.delete()
        }
    }
}

/**
 * Metadata describing a checkpoint inside a `.worx` archive's `history/` directory.
 */
data class VersionCheckpoint(
    val id: String,
    val label: String? = null,
    val createdAtMs: Long,
    val isManual: Boolean,
    val revision: Long,
)

/**
 * Read-only Version History browser state. While [checkpoint] is non-null, [isReadOnly] is `true`
 * and live master saves/overwrites are blocked until [ProjectDocumentManager.returnToLive] is called.
 */
data class HistoryPreviewState(
    val checkpoint: VersionCheckpoint? = null,
    val isReadOnly: Boolean = checkpoint != null,
) {
    init {
        require(isReadOnly == (checkpoint != null)) {
            "HistoryPreviewState must be read-only if and only if a checkpoint is being previewed"
        }
    }
}

/**
 * Result of an explicit master save or export operation.
 */
sealed interface SaveResult {
    data class Saved(
        val targetPath: String,
        val revision: Long,
        val timestampMs: Long,
    ) : SaveResult

    data class BlockedReadOnly(
        val checkpointId: String,
        val message: String,
    ) : SaveResult

    data class Failed(
        val targetPath: String,
        val message: String,
        val cause: Throwable? = null,
    ) : SaveResult
}

/**
 * Cross-suite `com.worx.action.OPEN_DOC` handoff payload.
 */
data class OpenDocRequest(
    val documentUri: String,
    val focusNodeId: Long? = null,
    val sourceApp: String? = null,
)

/**
 * Builder/parser for the cross-suite `com.worx.action.OPEN_DOC` handoff contract.
 * Exposes pure map encoding/decoding for JVM unit testing alongside Android [Intent] helpers.
 */
object OpenDocIntentContract {
    const val ACTION_OPEN_DOC = "com.worx.action.OPEN_DOC"
    const val EXTRA_DOCUMENT_URI = "document_uri"
    const val EXTRA_FOCUS_NODE_ID = "focus_node_id"
    const val EXTRA_SOURCE_APP = "source_app"

    fun toExtrasMap(request: OpenDocRequest): Map<String, String> {
        require(request.documentUri.isNotBlank()) { "documentUri must not be blank" }
        val extras = LinkedHashMap<String, String>()
        extras[EXTRA_DOCUMENT_URI] = request.documentUri
        if (request.focusNodeId != null) {
            extras[EXTRA_FOCUS_NODE_ID] = request.focusNodeId.toString()
        }
        if (!request.sourceApp.isNullOrBlank()) {
            extras[EXTRA_SOURCE_APP] = request.sourceApp
        }
        return extras
    }

    fun fromExtrasMap(action: String?, extras: Map<String, String>): OpenDocRequest? {
        if (action != ACTION_OPEN_DOC) return null
        val uri = extras[EXTRA_DOCUMENT_URI]?.takeIf { it.isNotBlank() } ?: return null
        val focusNodeId = extras[EXTRA_FOCUS_NODE_ID]?.toLongOrNull()
        val sourceApp = extras[EXTRA_SOURCE_APP]?.takeIf { it.isNotBlank() }
        return OpenDocRequest(
            documentUri = uri,
            focusNodeId = focusNodeId,
            sourceApp = sourceApp,
        )
    }

    fun buildIntent(request: OpenDocRequest): Intent {
        val extras = toExtrasMap(request)
        return Intent(ACTION_OPEN_DOC).apply {
            extras.forEach { (key, value) -> putExtra(key, value) }
        }
    }

    fun parseIntent(intent: Intent?): OpenDocRequest? {
        if (intent == null) return null
        val extras = LinkedHashMap<String, String>()
        intent.getStringExtra(EXTRA_DOCUMENT_URI)?.let { extras[EXTRA_DOCUMENT_URI] = it }
        intent.getStringExtra(EXTRA_FOCUS_NODE_ID)?.let { extras[EXTRA_FOCUS_NODE_ID] = it }
        intent.getStringExtra(EXTRA_SOURCE_APP)?.let { extras[EXTRA_SOURCE_APP] = it }
        return fromExtrasMap(intent.action, extras)
    }
}

/**
 * Coordinates the 3-layer save safety model for `.worx` documents:
 * 1. Atomic crash-recovery working copy (`<doc>.worx.recovery`) with 3 s idle debounce & `onPause()`.
 * 2. Read-only Version History preview guarding live master saves.
 * 3. Explicit Save vs Export boundary helpers.
 */
class ProjectDocumentManager(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    var isDirty: Boolean = false
        private set

    var lastMutationAtMs: Long? = null
        private set

    var lastRecoveryAtMs: Long? = null
        private set

    var lastSavedAtMs: Long? = null
        private set

    var lastSavedRevision: Long = 0L
        private set

    var historyPreviewState: HistoryPreviewState = HistoryPreviewState()
        private set

    /** Marks the active document dirty for Layer 1 idle recovery debounce tracking. */
    fun markDirty(nowMs: Long = clock()) {
        isDirty = true
        lastMutationAtMs = nowMs
    }

    /** Returns `true` when dirty and at least [IDLE_RECOVERY_DEBOUNCE_MS] has elapsed since last edit. */
    fun shouldWriteRecovery(nowMs: Long = clock()): Boolean {
        if (!isDirty) return false
        val lastEdit = lastMutationAtMs ?: return false
        if (historyPreviewState.isReadOnly) return false
        return (nowMs - lastEdit) >= IDLE_RECOVERY_DEBOUNCE_MS
    }

    /**
     * Resolves the recovery file sibling (`<doc>.worx.recovery`) for [docFile].
     */
    fun recoveryFileFor(docFile: File): File =
        File(WorxSuiteHubPaths.recoveryPathFor(docFile.path))

    /**
     * Layer 1: Writes an atomic crash-recovery working copy (`<doc>.worx.recovery`).
     */
    fun writeRecoveryCopy(
        docFile: File,
        snapshotBytes: ByteArray,
        nowMs: Long = clock(),
    ): SaveResult {
        val recoveryFile = recoveryFileFor(docFile)
        return try {
            writeAtomicBytes(recoveryFile, snapshotBytes)
            lastRecoveryAtMs = nowMs
            SaveResult.Saved(
                targetPath = recoveryFile.path,
                revision = lastSavedRevision,
                timestampMs = nowMs,
            )
        } catch (t: Throwable) {
            SaveResult.Failed(
                targetPath = recoveryFile.path,
                message = t.message ?: "Failed to write recovery copy",
                cause = t,
            )
        }
    }

    /**
     * Immediate `onPause()` safety hook: commits an atomic `.worx.recovery` snapshot when dirty.
     * Returns `null` if no recovery write was needed (clean document or read-only preview).
     */
    fun onPause(
        docFile: File,
        snapshotBytes: ByteArray,
        nowMs: Long = clock(),
    ): SaveResult? {
        if (!isDirty || historyPreviewState.isReadOnly) return null
        return writeRecoveryCopy(docFile, snapshotBytes, nowMs)
    }

    /**
     * Layer 2: Enters read-only preview mode for an older [checkpoint], blocking live overwrites.
     */
    fun enterHistoryPreview(checkpoint: VersionCheckpoint): HistoryPreviewState {
        historyPreviewState = HistoryPreviewState(checkpoint = checkpoint, isReadOnly = true)
        return historyPreviewState
    }

    /**
     * Layer 2: Exits read-only Version History preview and resumes editing the live document.
     */
    fun returnToLive(): HistoryPreviewState {
        historyPreviewState = HistoryPreviewState(checkpoint = null, isReadOnly = false)
        return historyPreviewState
    }

    /**
     * Layer 2: Restores the previewed checkpoint as a separate explicit copy without overwriting
     * the live master document.
     */
    fun restoreCopy(
        destinationFile: File,
        checkpointBytes: ByteArray,
        revision: Long = historyPreviewState.checkpoint?.revision ?: lastSavedRevision,
        nowMs: Long = clock(),
    ): SaveResult {
        return try {
            writeAtomicBytes(destinationFile, checkpointBytes)
            SaveResult.Saved(
                targetPath = destinationFile.path,
                revision = revision,
                timestampMs = nowMs,
            )
        } catch (t: Throwable) {
            SaveResult.Failed(
                targetPath = destinationFile.path,
                message = t.message ?: "Failed to restore checkpoint copy",
                cause = t,
            )
        }
    }

    /**
     * Rotates unnamed auto-checkpoints to keep the newest [maxAuto], preserving all manual
     * checkpoints permanently.
     */
    fun rotateAutoCheckpoints(
        checkpoints: List<VersionCheckpoint>,
        maxAuto: Int = MAX_AUTO_CHECKPOINTS,
    ): List<VersionCheckpoint> {
        val manual = checkpoints.filter { it.isManual }
        val auto = checkpoints
            .filterNot { it.isManual }
            .sortedByDescending { it.createdAtMs }
            .take(maxAuto.coerceAtLeast(0))
        return (manual + auto).sortedByDescending { it.createdAtMs }
    }

    /**
     * Layer 3: Explicit master save. Blocked while previewing a read-only Version History snapshot.
     * Writes atomically, updates saved metadata, clears dirty state, and removes any stale recovery file.
     */
    fun saveMaster(
        targetDocFile: File,
        bytes: ByteArray,
        revision: Long,
        nowMs: Long = clock(),
    ): SaveResult {
        val previewCheckpoint = historyPreviewState.checkpoint
        if (historyPreviewState.isReadOnly && previewCheckpoint != null) {
            return SaveResult.BlockedReadOnly(
                checkpointId = previewCheckpoint.id,
                message = "Cannot overwrite master while viewing read-only snapshot '${previewCheckpoint.id}'",
            )
        }

        return try {
            writeAtomicBytes(targetDocFile, bytes)
            val recoveryFile = recoveryFileFor(targetDocFile)
            if (recoveryFile.exists()) {
                recoveryFile.delete()
            }
            isDirty = false
            lastMutationAtMs = null
            lastSavedAtMs = nowMs
            lastSavedRevision = revision
            SaveResult.Saved(
                targetPath = targetDocFile.path,
                revision = revision,
                timestampMs = nowMs,
            )
        } catch (t: Throwable) {
            SaveResult.Failed(
                targetPath = targetDocFile.path,
                message = t.message ?: "Failed to save master document",
                cause = t,
            )
        }
    }

    /**
     * Layer 3: Explicit master save delegating serialization to [EngineGateway.saveWorx].
     * Respects the same read-only Version History guard.
     */
    fun saveMasterViaGateway(
        gateway: EngineGateway,
        targetPath: String,
        nowMs: Long = clock(),
    ): SaveResult {
        val previewCheckpoint = historyPreviewState.checkpoint
        if (historyPreviewState.isReadOnly && previewCheckpoint != null) {
            return SaveResult.BlockedReadOnly(
                checkpointId = previewCheckpoint.id,
                message = "Cannot overwrite master while viewing read-only snapshot '${previewCheckpoint.id}'",
            )
        }

        return if (gateway.saveWorx(targetPath)) {
            val rev = gateway.currentRevision()
            isDirty = false
            lastMutationAtMs = null
            lastSavedAtMs = nowMs
            lastSavedRevision = rev
            SaveResult.Saved(
                targetPath = targetPath,
                revision = rev,
                timestampMs = nowMs,
            )
        } else {
            SaveResult.Failed(
                targetPath = targetPath,
                message = "Engine failed to save .worx master document",
            )
        }
    }

    /**
     * Layer 3: Explicit export copy helper. Writes [bytes] to [exportTargetFile] without altering
     * the working master's dirty flag, saved revision, or recovery copy.
     */
    fun exportCopy(
        exportTargetFile: File,
        bytes: ByteArray,
        revision: Long = lastSavedRevision,
        nowMs: Long = clock(),
    ): SaveResult {
        return try {
            writeAtomicBytes(exportTargetFile, bytes)
            SaveResult.Saved(
                targetPath = exportTargetFile.path,
                revision = revision,
                timestampMs = nowMs,
            )
        } catch (t: Throwable) {
            SaveResult.Failed(
                targetPath = exportTargetFile.path,
                message = t.message ?: "Failed to export copy",
                cause = t,
            )
        }
    }

    companion object {
        const val IDLE_RECOVERY_DEBOUNCE_MS: Long = 3_000L
        const val AUTO_CHECKPOINT_INTERVAL_MS: Long = 20L * 60L * 1000L
        const val MAX_AUTO_CHECKPOINTS: Int = 30
    }
}
