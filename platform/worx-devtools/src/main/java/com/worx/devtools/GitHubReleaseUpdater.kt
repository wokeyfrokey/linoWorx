package com.worx.devtools

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ReleaseVersionInfo(
    val versionCode: Int,
    val commitSha: String,
    val shortSha: String,
    val sha256: String,
    val apkName: String,
    val downloadUrl: String? = null,
)

data class PackageInstallMetadata(
    val apkFile: File,
    val sizeBytes: Long,
    val expectedSha256: String,
    val checksumVerified: Boolean,
    val sessionMode: String = "MODE_FULL_INSTALL",
)

/**
 * Parses rolling `linoworx-dev-latest` `version.json`, compares versionCode/shortSha,
 * verifies SHA-256 checksums, and prepares `PackageInstaller` metadata.
 * Reads optional PAT strictly at runtime (zero hardcoded tokens).
 */
object GitHubReleaseUpdater {

    const val DEFAULT_RELEASE_TAG = "linoworx-dev-latest"

    fun parseVersionJson(json: String): ReleaseVersionInfo? {
        val versionCode = extractInt(json, "versionCode") ?: return null
        val commitSha = extractString(json, "commitSha") ?: return null
        val shortSha = extractString(json, "shortSha") ?: commitSha.take(7)
        val sha256 = extractString(json, "sha256") ?: return null
        val apkName = extractString(json, "apkName") ?: "linoworx-arm64.apk"
        val downloadUrl = extractString(json, "downloadUrl")
        return ReleaseVersionInfo(
            versionCode = versionCode,
            commitSha = commitSha,
            shortSha = shortSha,
            sha256 = sha256.lowercase(),
            apkName = apkName,
            downloadUrl = downloadUrl,
        )
    }

    fun isUpdateAvailable(
        currentVersionCode: Int,
        currentShortSha: String,
        remote: ReleaseVersionInfo,
    ): Boolean {
        if (remote.versionCode > currentVersionCode) return true
        val normCurrent = currentShortSha.trim().lowercase()
        val normRemote = remote.shortSha.trim().lowercase()
        return remote.versionCode == currentVersionCode &&
            normCurrent.isNotEmpty() &&
            normRemote.isNotEmpty() &&
            normCurrent != normRemote
    }

    fun verifySha256(bytes: ByteArray, expectedHex: String): Boolean {
        val cleanExpected = expectedHex.trim().lowercase()
        if (cleanExpected.length != 64) return false
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val actualHex = digest.toHexString()
        return actualHex == cleanExpected
    }

    fun verifySha256(file: File, expectedHex: String): Boolean {
        val cleanExpected = expectedHex.trim().lowercase()
        if (cleanExpected.length != 64 || !file.exists() || !file.isFile) return false
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                md.update(buf, 0, read)
            }
        }
        return md.digest().toHexString() == cleanExpected
    }

    fun prepareInstallIntentMetadata(
        apkFile: File,
        expectedSha256: String,
    ): PackageInstallMetadata {
        val verified = verifySha256(apkFile, expectedSha256)
        return PackageInstallMetadata(
            apkFile = apkFile,
            sizeBytes = if (apkFile.exists()) apkFile.length() else 0L,
            expectedSha256 = expectedSha256.trim().lowercase(),
            checksumVerified = verified,
        )
    }

    suspend fun fetchLatestVersionJson(
        owner: String,
        repo: String,
        tag: String = DEFAULT_RELEASE_TAG,
        runtimePat: String? = null,
    ): String? = withContext(Dispatchers.IO) {
        val url = "https://github.com/$owner/$repo/releases/download/$tag/version.json"
        runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("Accept", "application/json")
                if (!runtimePat.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $runtimePat")
                }
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun extractString(json: String, key: String): String? {
        val regex = Regex(""""$key"\s*:\s*"([^"]*)"""")
        return regex.find(json)?.groupValues?.getOrNull(1)
    }

    private fun extractInt(json: String, key: String): Int? {
        val regex = Regex(""""$key"\s*:\s*(-?\d+)""")
        return regex.find(json)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    private fun ByteArray.toHexString(): String {
        val hex = "0123456789abcdef"
        val out = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }
}

/**
 * Runtime PAT storage backed by Android `EncryptedSharedPreferences`.
 * No tokens are ever hardcoded or checked into source control.
 */
class EncryptedTokenStore(context: Context) {
    private val prefs: SharedPreferences? = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrNull()

    fun readPat(): String? = prefs?.getString(KEY_GITHUB_PAT, null)?.takeIf { it.isNotBlank() }

    fun savePat(token: String) {
        val trimmed = token.trim()
        prefs?.edit()?.apply {
            if (trimmed.isEmpty()) remove(KEY_GITHUB_PAT) else putString(KEY_GITHUB_PAT, trimmed)
            apply()
        }
    }

    fun clearPat() {
        prefs?.edit()?.remove(KEY_GITHUB_PAT)?.apply()
    }

    companion object {
        private const val PREFS_NAME = "worx_devtools_secrets"
        private const val KEY_GITHUB_PAT = "github_pat"
    }
}
