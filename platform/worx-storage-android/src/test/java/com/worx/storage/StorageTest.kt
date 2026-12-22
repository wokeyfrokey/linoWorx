package com.worx.storage

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun worxSuiteHubPaths_exposesExpectedLayoutAndRejectsTraversal() {
        assertEquals("Documents/WorxSuite", WorxSuiteHubPaths.ROOT_FOLDER)
        assertEquals("Documents/WorxSuite/shared/device_stylus.json", WorxSuiteHubPaths.resolve(WorxSuiteHubPaths.SHARED_DEVICE_STYLUS))
        assertEquals("Documents/WorxSuite/shared/tokens", WorxSuiteHubPaths.resolve(WorxSuiteHubPaths.SHARED_TOKENS_DIR))
        assertEquals("Documents/WorxSuite/shared/fonts", WorxSuiteHubPaths.resolve(WorxSuiteHubPaths.SHARED_FONTS_DIR))
        assertEquals("Documents/WorxSuite/shared/icons/inbox", WorxSuiteHubPaths.resolve(WorxSuiteHubPaths.SHARED_ICONS_INBOX_DIR))
        assertEquals("Documents/WorxSuite/projects", WorxSuiteHubPaths.resolve(WorxSuiteHubPaths.PROJECTS_DIR))
        assertEquals("Documents/WorxSuite/opencode_bridge", WorxSuiteHubPaths.resolve(WorxSuiteHubPaths.OPENCODE_BRIDGE_DIR))

        assertEquals("projects/demo.worx", WorxSuiteHubPaths.normalize("projects\\./demo.worx"))

        val rejectedPaths = listOf(
            "../secret.txt",
            "projects/../../outside.worx",
            "shared/tokens/..",
            "/etc/passwd",
            "C:\\Windows\\System32",
            "",
            "   ",
            "projects/bad\u0000name.worx",
        )
        for (badPath in rejectedPaths) {
            var threw = false
            try {
                WorxSuiteHubPaths.normalize(badPath)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException for path: '$badPath'", threw)
        }

        val hubRoot = tempFolder.newFolder("WorxSuite")
        val resolved = WorxSuiteHubPaths.resolveFile(hubRoot, "projects/card.worx")
        assertTrue(resolved.canonicalPath.startsWith(hubRoot.canonicalPath + File.separator))
        assertEquals("card.worx", resolved.name)

        assertEquals("demo.worx.recovery", WorxSuiteHubPaths.recoveryPathFor("demo.worx"))
        assertEquals("demo.worx.recovery", WorxSuiteHubPaths.recoveryPathFor("demo"))
        assertEquals("demo.worx.recovery", WorxSuiteHubPaths.recoveryPathFor("demo.worx.recovery"))
    }

    @Test
    fun writeAtomicBytes_writesCleanlyAndLeavesNoTmpFiles() {
        val dir = tempFolder.newFolder("atomic")
        val target = File(dir, "sample.worx.recovery")

        val initialBytes = "initial-snapshot-v1".toByteArray()
        writeAtomicBytes(target, initialBytes)
        assertTrue(target.exists())
        assertArrayEquals(initialBytes, target.readBytes())
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        val updatedBytes = "updated-snapshot-v2".toByteArray()
        writeAtomicBytes(target, updatedBytes)
        assertArrayEquals(updatedBytes, target.readBytes())
        val remainingFiles = dir.listFiles().orEmpty().map { it.name }
        assertEquals(listOf("sample.worx.recovery"), remainingFiles)
    }

    @Test
    fun projectDocumentManager_readOnlyHistoryBlocksSaveMasterUntilReturnToLive() {
        var fakeNow = 10_000L
        val manager = ProjectDocumentManager(clock = { fakeNow })
        val dir = tempFolder.newFolder("docs")
        val masterFile = File(dir, "hero.worx")
        val exportFile = File(dir, "hero_export.svg")
        val restoredCopyFile = File(dir, "hero_restored.worx")

        // Initial live save succeeds.
        val firstSave = manager.saveMaster(masterFile, "live-v1".toByteArray(), revision = 1L)
        assertTrue(firstSave is SaveResult.Saved)
        assertEquals("live-v1", masterFile.readText())
        assertEquals(1L, manager.lastSavedRevision)

        // Dirty tracking + 3_000 ms idle debounce + onPause() Layer 1 recovery.
        manager.markDirty(nowMs = 10_000L)
        assertFalse(manager.shouldWriteRecovery(nowMs = 12_999L))
        assertTrue(manager.shouldWriteRecovery(nowMs = 13_000L))
        val pauseResult = manager.onPause(masterFile, "recovery-v2".toByteArray(), nowMs = 11_000L)
        assertTrue(pauseResult is SaveResult.Saved)
        val recoveryFile = manager.recoveryFileFor(masterFile)
        assertTrue(recoveryFile.exists())
        assertEquals("recovery-v2", recoveryFile.readText())
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        // Enter Layer 2 read-only Version History preview.
        val checkpoint = VersionCheckpoint(
            id = "chk-01",
            label = "Before Card Refactor",
            createdAtMs = 9_000L,
            isManual = true,
            revision = 1L,
        )
        val previewState = manager.enterHistoryPreview(checkpoint)
        assertTrue(previewState.isReadOnly)
        assertEquals(checkpoint, previewState.checkpoint)

        // Live saveMaster MUST be blocked while read-only.
        val blocked = manager.saveMaster(masterFile, "should-not-write".toByteArray(), revision = 2L)
        assertTrue(blocked is SaveResult.BlockedReadOnly)
        assertEquals("live-v1", masterFile.readText())
        assertEquals(1L, manager.lastSavedRevision)
        assertNull(manager.onPause(masterFile, "blocked-recovery".toByteArray(), nowMs = 15_000L))

        // Explicit restoreCopy & exportCopy remain allowed without altering live master or dirty state.
        val restored = manager.restoreCopy(restoredCopyFile, "restored-v1".toByteArray())
        assertTrue(restored is SaveResult.Saved)
        assertEquals("restored-v1", restoredCopyFile.readText())

        val exported = manager.exportCopy(exportFile, "<svg/>".toByteArray())
        assertTrue(exported is SaveResult.Saved)
        assertEquals("<svg/>", exportFile.readText())
        assertTrue(manager.isDirty)
        assertEquals("live-v1", masterFile.readText())

        // Return to live re-enables saveMaster and clears stale recovery copy.
        val liveState = manager.returnToLive()
        assertFalse(liveState.isReadOnly)
        assertNull(liveState.checkpoint)

        fakeNow = 20_000L
        val resumedSave = manager.saveMaster(masterFile, "live-v2".toByteArray(), revision = 2L)
        assertTrue(resumedSave is SaveResult.Saved)
        assertEquals("live-v2", masterFile.readText())
        assertEquals(2L, manager.lastSavedRevision)
        assertFalse(manager.isDirty)
        assertFalse(recoveryFile.exists())
    }

    @Test
    fun rotateAutoCheckpoints_preservesManualAndCapsAuto() {
        val manager = ProjectDocumentManager()
        val manual = VersionCheckpoint("m-1", "Milestone", createdAtMs = 1L, isManual = true, revision = 1L)
        val autos = (1..35).map { idx ->
            VersionCheckpoint("a-$idx", null, createdAtMs = idx.toLong() * 100L, isManual = false, revision = idx.toLong())
        }

        val retained = manager.rotateAutoCheckpoints(autos + manual)
        assertEquals(31, retained.size)
        assertTrue(retained.contains(manual))
        assertTrue(retained.any { it.id == "a-35" })
        assertFalse(retained.any { it.id == "a-5" })
    }

    @Test
    fun openDocIntentContract_roundTrip() {
        val request = OpenDocRequest(
            documentUri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FWorxSuite/projects/app.worx",
            focusNodeId = 42L,
            sourceApp = "com.worx.linoworx",
        )
        val extras = OpenDocIntentContract.toExtrasMap(request)
        val parsed = OpenDocIntentContract.fromExtrasMap(OpenDocIntentContract.ACTION_OPEN_DOC, extras)
        assertEquals(request, parsed)

        val minimal = OpenDocRequest(documentUri = "content://worx/projects/min.worx")
        val parsedMinimal = OpenDocIntentContract.fromExtrasMap(
            OpenDocIntentContract.ACTION_OPEN_DOC,
            OpenDocIntentContract.toExtrasMap(minimal),
        )
        assertEquals(minimal, parsedMinimal)

        assertNull(OpenDocIntentContract.fromExtrasMap("com.other.ACTION", extras))
        assertNull(OpenDocIntentContract.fromExtrasMap(OpenDocIntentContract.ACTION_OPEN_DOC, emptyMap()))
    }

    @Test
    fun storagePreferencesStore_persistsValues() = runTest {
        val file = File(tempFolder.newFolder("ds"), "worx_storage.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { file },
        )
        val store = StoragePreferencesStore(dataStore)

        val initial = store.preferences.first()
        assertNull(initial.lastActiveDocPath)
        assertNull(initial.lastSafTreeUri)
        assertTrue(initial.autoRestoreEnabled)
        assertEquals(0L, initial.lastOpenedAtMs)

        store.updateLastActiveDoc("projects/demo.worx", openedAtMs = 123_456L)
        store.updateLastSafTreeUri("content://tree/WorxSuite")
        store.setAutoRestoreEnabled(false)

        val updated = store.preferences.first()
        assertEquals("projects/demo.worx", updated.lastActiveDocPath)
        assertEquals("content://tree/WorxSuite", updated.lastSafTreeUri)
        assertFalse(updated.autoRestoreEnabled)
        assertEquals(123_456L, updated.lastOpenedAtMs)

        store.clearLastActiveDoc()
        val cleared = store.preferences.first()
        assertNull(cleared.lastActiveDocPath)
        assertEquals(0L, cleared.lastOpenedAtMs)
        assertNotNull(cleared.lastSafTreeUri)
    }
}
