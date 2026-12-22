package com.worx.opencode

import com.worx.contracts.BundleExportResultDto
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

sealed interface BundleExportOutcome {
    data class DirectoryExport(
        val bundleId: String,
        val directory: File,
        val writtenFiles: List<File>,
        val revision: Long,
    ) : BundleExportOutcome

    data class ZipExport(
        val bundleId: String,
        val zipFile: File,
        val entryNames: List<String>,
        val revision: Long,
    ) : BundleExportOutcome
}

/**
 * Exports an OpenCode Handoff Bundle to a target directory, falling back cleanly to a
 * deterministic `.zip` archive when the target directory is unavailable or unwritable.
 */
object BundleExporter {

    fun export(
        bundle: BundleExportResultDto,
        targetDir: File?,
        fallbackZipDir: File,
        forceZip: Boolean = false,
    ): BundleExportOutcome {
        val sortedEntries = bundle.files.entries.sortedBy { it.key }

        if (!forceZip && targetDir != null && ensureWritableDir(targetDir)) {
            val written = writeToDirectory(targetDir, sortedEntries)
            if (written != null) {
                return BundleExportOutcome.DirectoryExport(
                    bundleId = bundle.bundleId,
                    directory = targetDir,
                    writtenFiles = written,
                    revision = bundle.revision,
                )
            }
        }

        val zipFile = writeFallbackZip(bundle.bundleId, sortedEntries, fallbackZipDir)
        return BundleExportOutcome.ZipExport(
            bundleId = bundle.bundleId,
            zipFile = zipFile,
            entryNames = sortedEntries.map { normalizeEntryName(it.key) },
            revision = bundle.revision,
        )
    }

    internal fun normalizeEntryName(rawPath: String): String {
        val normalized = rawPath.replace('\\', '/').trimStart('/')
        return normalized
            .split('/')
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .joinToString("/")
    }

    private fun ensureWritableDir(dir: File): Boolean {
        if (dir.exists()) {
            return dir.isDirectory && dir.canWrite()
        }
        return runCatching { dir.mkdirs() }.getOrDefault(false) && dir.canWrite()
    }

    private fun writeToDirectory(
        targetDir: File,
        entries: List<Map.Entry<String, String>>,
    ): List<File>? {
        val written = mutableListOf<File>()
        return try {
            val canonicalRoot = targetDir.canonicalFile
            for ((rawPath, content) in entries) {
                val relPath = normalizeEntryName(rawPath)
                if (relPath.isEmpty()) continue
                val destFile = File(canonicalRoot, relPath).canonicalFile
                if (!destFile.path.startsWith(canonicalRoot.path + File.separator)) {
                    continue
                }
                destFile.parentFile?.let { parent ->
                    if (!parent.exists()) parent.mkdirs()
                }
                destFile.writeText(content, Charsets.UTF_8)
                written.add(destFile)
            }
            written
        } catch (_: Exception) {
            null
        }
    }

    private fun writeFallbackZip(
        bundleId: String,
        entries: List<Map.Entry<String, String>>,
        fallbackZipDir: File,
    ): File {
        if (!fallbackZipDir.exists()) {
            fallbackZipDir.mkdirs()
        }
        val safeId = bundleId.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "bundle" }
        val zipFile = File(fallbackZipDir, "$safeId.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            for ((rawPath, content) in entries) {
                val entryName = normalizeEntryName(rawPath)
                if (entryName.isEmpty()) continue
                val entry = ZipEntry(entryName)
                zos.putNextEntry(entry)
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return zipFile
    }
}
