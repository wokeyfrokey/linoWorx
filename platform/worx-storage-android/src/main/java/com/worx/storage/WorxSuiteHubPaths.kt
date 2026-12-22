package com.worx.storage

import java.io.File

/**
 * Relative path constants and traversal-safe resolver for the shared SAF workspace hub
 * (`Documents/WorxSuite/`).
 */
object WorxSuiteHubPaths {
    const val ROOT_FOLDER = "Documents/WorxSuite"

    const val SHARED_DEVICE_STYLUS = "shared/device_stylus.json"
    const val SHARED_TOKENS_DIR = "shared/tokens"
    const val SHARED_FONTS_DIR = "shared/fonts"
    const val SHARED_ICONS_INBOX_DIR = "shared/icons/inbox"
    const val PROJECTS_DIR = "projects"
    const val OPENCODE_BRIDGE_DIR = "opencode_bridge"

    const val WORX_EXTENSION = ".worx"
    const val RECOVERY_SUFFIX = ".recovery"
    const val TMP_SUFFIX = ".tmp"

    /**
     * Normalizes a hub-relative path using forward slashes and rejects any attempt
     * to escape the hub root (`..`, absolute paths, drive prefixes, or null bytes).
     */
    fun normalize(relativePath: String): String {
        require(!relativePath.contains('\u0000')) { "Path must not contain null bytes: $relativePath" }
        val unified = relativePath.replace('\\', '/').trim()
        require(unified.isNotEmpty()) { "Relative path must not be blank" }
        require(!unified.startsWith('/')) { "Absolute paths are not allowed: $relativePath" }
        require(!WINDOWS_DRIVE_PREFIX.containsMatchIn(unified)) {
            "Drive-prefixed paths are not allowed: $relativePath"
        }

        val normalizedSegments = mutableListOf<String>()
        for (rawSegment in unified.split('/')) {
            when {
                rawSegment.isEmpty() || rawSegment == "." -> continue
                rawSegment == ".." -> {
                    throw IllegalArgumentException("Path traversal ('..') is not allowed: $relativePath")
                }
                else -> normalizedSegments.add(rawSegment)
            }
        }

        require(normalizedSegments.isNotEmpty()) { "Relative path resolved to empty: $relativePath" }
        return normalizedSegments.joinToString("/")
    }

    /**
     * Resolves a hub-relative path against [ROOT_FOLDER] after strict normalization.
     */
    fun resolve(relativePath: String): String {
        val clean = normalize(relativePath)
        return "$ROOT_FOLDER/$clean"
    }

    /**
     * Resolves a hub-relative path under a concrete [hubRoot] directory, verifying
     * that the canonical path cannot escape [hubRoot].
     */
    fun resolveFile(hubRoot: File, relativePath: String): File {
        val clean = normalize(relativePath)
        val rootCanonical = hubRoot.canonicalFile
        val targetCanonical = File(rootCanonical, clean).canonicalFile
        val rootPrefix = if (rootCanonical.path.endsWith(File.separator)) {
            rootCanonical.path
        } else {
            rootCanonical.path + File.separator
        }
        require(targetCanonical.path == rootCanonical.path || targetCanonical.path.startsWith(rootPrefix)) {
            "Resolved path escapes hub root: $relativePath"
        }
        return targetCanonical
    }

    /**
     * Returns the crash-recovery working copy path (`<doc>.worx.recovery`) for a document path.
     */
    fun recoveryPathFor(docPath: String): String {
        val clean = docPath.trim()
        require(clean.isNotEmpty()) { "Document path must not be blank" }
        return when {
            clean.endsWith("$WORX_EXTENSION$RECOVERY_SUFFIX") -> clean
            clean.endsWith(WORX_EXTENSION) -> "$clean$RECOVERY_SUFFIX"
            else -> "$clean$WORX_EXTENSION$RECOVERY_SUFFIX"
        }
    }

    private val WINDOWS_DRIVE_PREFIX = Regex("^[A-Za-z]:")
}
