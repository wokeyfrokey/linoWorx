package com.worx.linoworx

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.verify.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Automated architecture boundary enforcement across the `platform` modules and `apps/linoworx/android`.
 */
class ArchitectureTest {

    private val repoRoot: File by lazy {
        val cwd = File(".").canonicalFile
        generateSequence(cwd) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "platform").isDirectory }
            ?: error("Unable to locate monorepo root from $cwd")
    }

    private fun mainSourcePath(relativePath: String): String =
        File(repoRoot, relativePath).canonicalPath

    @Test
    fun `bridge package depends on nothing internal`() {
        val bridgeScope = Konsist.scopeFromExternalDirectory(
            mainSourcePath("apps/linoworx/android/src/main/java/com/worx/linoworx/bridge"),
        )
        assertTrue("Expected generated bridge source files", bridgeScope.files.isNotEmpty())
        bridgeScope.files.assertFalse { file ->
            file.imports.any { imp ->
                val name = imp.name
                name.startsWith("com.worx.") && !name.startsWith("com.worx.linoworx.bridge.")
            }
        }
    }

    @Test
    fun `platform modules never import uniffi or linoworx bridge`() {
        val platformDir = File(repoRoot, "platform")
        val platformMainDirs = platformDir.listFiles()
            ?.filter { it.isDirectory }
            ?.map { File(it, "src/main/java") }
            ?.filter { it.isDirectory }
            ?: emptyList()

        assertTrue("Expected platform/*/src/main/java directories", platformMainDirs.isNotEmpty())
        platformMainDirs.forEach { dir ->
            val scope = Konsist.scopeFromExternalDirectory(dir.canonicalPath)
            assertTrue("Expected Kotlin files in ${dir.path}", scope.files.isNotEmpty())
            scope.files.assertFalse { file ->
                file.imports.any { imp ->
                    imp.name.startsWith("uniffi.") ||
                        imp.name.startsWith("com.worx.linoworx.bridge.") ||
                        imp.name == "com.worx.linoworx.bridge"
                }
            }
        }
    }

    @Test
    fun `app shell outside state and bridge never imports uniffi or bridge`() {
        val appScope = Konsist.scopeFromExternalDirectory(
            mainSourcePath("apps/linoworx/android/src/main/java"),
        )
        val uiAndHostFiles = appScope.files.filterNot { file ->
            val pkg = file.packagee?.name.orEmpty()
            pkg == "com.worx.linoworx.state" ||
                pkg.startsWith("com.worx.linoworx.state.") ||
                pkg == "com.worx.linoworx.bridge" ||
                pkg.startsWith("com.worx.linoworx.bridge.")
        }
        assertTrue("Expected non-state/bridge app source files", uiAndHostFiles.isNotEmpty())
        uiAndHostFiles.assertFalse { file ->
            file.imports.any { imp ->
                imp.name.startsWith("uniffi.") ||
                    imp.name.startsWith("com.worx.linoworx.bridge.") ||
                    imp.name == "com.worx.linoworx.bridge"
            }
        }
    }

    @Test
    fun `worx contracts module stays pure Kotlin without android or uniffi imports`() {
        val contractsScope = Konsist.scopeFromExternalDirectory(
            mainSourcePath("platform/worx-contracts/src/main/java"),
        )
        assertTrue("Expected contracts files", contractsScope.files.isNotEmpty())
        contractsScope.files.assertFalse { file ->
            file.imports.any { imp ->
                imp.name.startsWith("android.") ||
                    imp.name.startsWith("androidx.") ||
                    imp.name.startsWith("uniffi.")
            }
        }
    }

    @Test
    fun `no hardcoded Build MODEL checks in production code`() {
        val roots = mutableListOf<File>()
        File(repoRoot, "platform").listFiles()
            ?.filter { it.isDirectory }
            ?.map { File(it, "src/main/java") }
            ?.filter { it.isDirectory }
            ?.let { roots.addAll(it) }
        File(repoRoot, "apps/linoworx/android/src/main/java")
            .takeIf { it.isDirectory }
            ?.let { roots.add(it) }

        val offenders = mutableListOf<String>()
        roots.forEach { root ->
            root.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    file.readLines().forEachIndexed { index, rawLine ->
                        val trimmed = rawLine.trim()
                        // Ignore KDoc, block comments, and single-line comments.
                        val isComment = trimmed.startsWith("//") ||
                            trimmed.startsWith("/*") ||
                            trimmed.startsWith("*") ||
                            trimmed.startsWith("*/")
                        if (!isComment) {
                            val codeOnly = rawLine.substringBefore("//")
                            if (codeOnly.contains("Build.MODEL")) {
                                offenders.add("${file.relativeTo(repoRoot)}:${index + 1}")
                            }
                        }
                    }
                }
        }
        assertTrue("Found forbidden Build.MODEL usage: $offenders", offenders.isEmpty())
    }
}
