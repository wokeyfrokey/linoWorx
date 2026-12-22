package com.worx.opencode

import com.worx.contracts.BundleExportResultDto
import com.worx.contracts.McpWriteRequest
import com.worx.contracts.McpWriteResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipInputStream

class OpenCodeModuleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exportWritesDirectoryWhenWritable() {
        val targetDir = tempFolder.newFolder("bridge_out")
        val fallbackDir = tempFolder.newFolder("zip_fallback")
        val bundle = BundleExportResultDto(
            bundleId = "bundle-001",
            files = mapOf(
                "handoff_prompt.md" to "# Prompt",
                "tokens/spec.css" to ":root { --accent: #112233; }",
            ),
            revision = 12L,
        )

        val outcome = BundleExporter.export(bundle, targetDir, fallbackDir)
        assertTrue(outcome is BundleExportOutcome.DirectoryExport)
        val dirOutcome = outcome as BundleExportOutcome.DirectoryExport
        assertEquals(2, dirOutcome.writtenFiles.size)
        assertEquals("# Prompt", File(targetDir, "handoff_prompt.md").readText())
        assertEquals(
            ":root { --accent: #112233; }",
            File(targetDir, "tokens/spec.css").readText(),
        )
    }

    @Test
    fun exportFallsBackToDeterministicZipWhenDirectoryUnavailable() {
        val fileNotDir = tempFolder.newFile("occupied_path")
        val fallbackDir = tempFolder.newFolder("zip_fallback")
        val bundle = BundleExportResultDto(
            bundleId = "bundle-zip",
            files = mapOf(
                "scene.json" to "{}",
                "diff.json" to """{"deltas":[]}""",
                "handoff_prompt.md" to "Review",
            ),
            revision = 7L,
        )

        val outcome = BundleExporter.export(bundle, fileNotDir, fallbackDir)
        assertTrue(outcome is BundleExportOutcome.ZipExport)
        val zipOutcome = outcome as BundleExportOutcome.ZipExport
        assertTrue(zipOutcome.zipFile.exists())
        assertEquals(
            listOf("diff.json", "handoff_prompt.md", "scene.json"),
            zipOutcome.entryNames,
        )

        val zipEntries = mutableMapOf<String, String>()
        ZipInputStream(zipOutcome.zipFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                zipEntries[entry.name] = zis.bufferedReader(Charsets.UTF_8).readText()
                entry = zis.nextEntry
            }
        }
        assertEquals(3, zipEntries.size)
        assertEquals("""{"deltas":[]}""", zipEntries["diff.json"])
    }

    @Test
    fun computeDownsampledSizeRespectsCapabilityCaps() {
        val within = ScreenshotImporter.computeDownsampledSize(1920, 1080, capPx = 4096)
        assertEquals(1, within.inSampleSize)
        assertEquals(1920, within.targetWidth)
        assertEquals(1080, within.targetHeight)

        val floorCap = ScreenshotImporter.computeDownsampledSize(10000, 5000, capPx = 4096)
        assertEquals(4, floorCap.inSampleSize)
        assertTrue(floorCap.targetWidth <= 4096)
        assertTrue(floorCap.targetHeight <= 4096)

        val midCap = ScreenshotImporter.computeDownsampledSize(10000, 5000, capPx = 6144)
        assertEquals(2, midCap.inSampleSize)
        assertEquals(5000, midCap.targetWidth)
        assertEquals(2500, midCap.targetHeight)

        val flagshipCap = ScreenshotImporter.computeDownsampledSize(10000, 5000, capPx = 8192)
        assertEquals(2, flagshipCap.inSampleSize)
        assertEquals(5000, flagshipCap.targetWidth)

        val invalid = ScreenshotImporter.computeDownsampledSize(0, -10, capPx = 4096)
        assertEquals(0, invalid.targetWidth)
        assertEquals(0, invalid.targetHeight)
    }

    @Test
    fun mcpEndpointValidatesBaseRevAndReturnsConflictDiff() {
        var currentRev = 42L
        val conflictDiff = """{"revision":42,"deltas":[{"node":"btn-1"}]}"""
        val endpoint = McpLiveEndpoint(
            pairingToken = "secret-pair",
            currentRevisionProvider = { currentRev },
            conflictDiffProvider = { conflictDiff },
            onWriteAccepted = { req ->
                currentRev += 1
                McpWriteResponse(
                    accepted = true,
                    currentRev = currentRev,
                    diffJson = null,
                    message = "Applied ${req.toolName}",
                )
            },
        )

        val badToken = endpoint.handleWriteRequest(
            request = McpWriteRequest("linoworx_patch_css", 42L, "{}", "CSS"),
            tokenHeader = "wrong-token",
        )
        assertFalse(badToken.accepted)
        assertNull(badToken.diffJson)

        val conflict = endpoint.handleWriteRequest(
            request = McpWriteRequest("linoworx_patch_css", 40L, "{}", "Stale CSS"),
            tokenHeader = "secret-pair",
        )
        assertFalse(conflict.accepted)
        assertEquals(42L, conflict.currentRev)
        assertEquals(conflictDiff, conflict.diffJson)

        val ok = endpoint.handleWriteRequest(
            request = McpWriteRequest("linoworx_patch_css", 42L, "{}", "Fresh CSS"),
            tokenHeader = "secret-pair",
        )
        assertTrue(ok.accepted)
        assertEquals(43L, ok.currentRev)
        assertNotNull(ok.message)
    }
}
