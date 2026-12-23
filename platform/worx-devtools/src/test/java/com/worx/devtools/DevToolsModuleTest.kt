package com.worx.devtools

import com.worx.contracts.EngineErrorDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class DevToolsModuleTest {

    @Test
    fun ringBufferEnforcesCapOf100AndEvictsOldest() {
        val buffer = DiagnosticRingBuffer(capacity = 100)
        for (i in 1..125) {
            buffer.record(
                EngineErrorDto(
                    code = "E$i",
                    message = "err $i",
                    nodeId = i.toLong(),
                    line = null,
                    column = null,
                    timestampMs = 1000L + i,
                ),
            )
        }
        assertEquals(100, buffer.size())
        val snap = buffer.snapshot()
        assertEquals("E26", snap.first().code)
        assertEquals("E125", snap.last().code)
    }

    @Test
    fun verifySha256MatchesExpectedHexCaseInsensitively() {
        val payload = "linoworx-dev-apk".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(payload)
            .joinToString("") { "%02x".format(it) }

        assertTrue(GitHubReleaseUpdater.verifySha256(payload, digest))
        assertTrue(GitHubReleaseUpdater.verifySha256(payload, digest.uppercase()))
        assertFalse(GitHubReleaseUpdater.verifySha256(payload, "0".repeat(64)))
        assertFalse(GitHubReleaseUpdater.verifySha256(payload, "short"))
    }

    @Test
    fun parsesVersionJsonAndComparesVersionsCorrectly() {
        val json = """
            {
              "versionCode": 42,
              "commitSha": "abcdef1234567890",
              "shortSha": "abcdef1",
              "sha256": "${"a".repeat(64)}",
              "apkName": "linoworx-arm64.apk"
            }
        """.trimIndent()

        val parsed = GitHubReleaseUpdater.parseVersionJson(json)
        assertNotNull(parsed)
        assertEquals(42, parsed!!.versionCode)
        assertEquals("abcdef1", parsed.shortSha)
        assertEquals("linoworx-arm64.apk", parsed.apkName)

        assertTrue(GitHubReleaseUpdater.isUpdateAvailable(41, "1111111", parsed))
        assertTrue(GitHubReleaseUpdater.isUpdateAvailable(42, "1111111", parsed))
        assertFalse(GitHubReleaseUpdater.isUpdateAvailable(42, "abcdef1", parsed))
        assertFalse(GitHubReleaseUpdater.isUpdateAvailable(43, "9999999", parsed))
        assertNull(GitHubReleaseUpdater.parseVersionJson("{}"))
    }

    @Test
    fun findAssetApiUrlPairsVersionJsonAssetAcrossNestedUploader() {
        val releaseJson = """
            {"tag_name":"linoworx-dev-latest","assets":[
              {"url":"https://api.github.com/repos/o/r/releases/assets/101","id":101,"node_id":"RA_1",
               "name":"linoworx-arm64.apk","label":"","uploader":{"login":"github-actions[bot]",
               "id":15368,"url":"https://api.github.com/users/github-actions[bot]","type":"Bot"},
               "content_type":"application/vnd.android.package-archive","state":"uploaded","size":64011680,
               "download_count":0,"browser_download_url":"https://github.com/o/r/releases/download/t/linoworx-arm64.apk"},
              {"url":"https://api.github.com/repos/o/r/releases/assets/102","id":102,"node_id":"RA_2",
               "name":"version.json","label":null,"uploader":{"login":"github-actions[bot]",
               "id":15368,"url":"https://api.github.com/users/github-actions[bot]","type":"Bot"},
               "content_type":"application/json","state":"uploaded","size":222,
               "download_count":0,"browser_download_url":"https://github.com/o/r/releases/download/t/version.json"}
            ]}
        """.trimIndent()

        assertEquals(
            "https://api.github.com/repos/o/r/releases/assets/102",
            GitHubReleaseUpdater.findAssetApiUrl(releaseJson, "version.json"),
        )
        assertEquals(
            "https://api.github.com/repos/o/r/releases/assets/101",
            GitHubReleaseUpdater.findAssetApiUrl(releaseJson, "linoworx-arm64.apk"),
        )
        assertNull(GitHubReleaseUpdater.findAssetApiUrl(releaseJson, "missing.txt"))
    }

    @Test
    fun prepareInstallIntentMetadataVerifiesStagedFileChecksum() {
        val file = File.createTempFile("linoworx-ota", ".apk")
        try {
            file.writeBytes("apk-bytes".toByteArray(Charsets.UTF_8))
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("apk-bytes".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }

            val verified = GitHubReleaseUpdater.prepareInstallIntentMetadata(file, digest.uppercase())
            assertTrue(verified.checksumVerified)
            assertEquals(file.length(), verified.sizeBytes)

            val mismatched = GitHubReleaseUpdater.prepareInstallIntentMetadata(file, "0".repeat(64))
            assertFalse(mismatched.checksumVerified)
        } finally {
            file.delete()
        }
    }

    @Test
    fun formatDiagnosticReportIsDeterministic() {
        val buffer = DiagnosticRingBuffer()
        buffer.record(
            EngineErrorDto(
                code = "CSS_PARSE",
                message = "unexpected token",
                nodeId = 7L,
                line = 12,
                column = 4,
                timestampMs = 5555L,
            ),
        )
        val metrics = PerformanceMetricsSnapshot(
            fps = 89.5f,
            drawCommandCount = 142,
            thermalHeadroom = 0.42f,
            activeEffectQuality = 2,
            qualityOverride = null,
            revision = 19L,
        )
        val r1 = buffer.formatDiagnosticReport("abcdef1234", 1, "0.1.0", metrics)
        val r2 = buffer.formatDiagnosticReport("abcdef1234", 1, "0.1.0", metrics)
        assertEquals(r1, r2)
        assertTrue(r1.contains("engine_api_version=1"))
        assertTrue(r1.contains("fps=89.5 draw_commands=142 thermal_headroom=0.42 quality=Auto(2)"))
        assertTrue(r1.contains("[5555] CSS_PARSE node=7 line=12:4 - unexpected token"))
    }
}
