// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.File

// AT-OS02 everySourceFileHasSpdxHeader. Each .kt, .java and .kts of the repo declares SPDX-License-Identifier: Apache-2.0 in its first lines.

/**
 * Versioned source files (.kt, .java, .kts), by relative path, with their text. git ls-files is used:
 * an unversioned file in the working tree is not part of the repo and must not make the test fail.
 */
internal fun sourceFilesOfRepo(): Map<String, String> {
    val root = repoRoot()
    val process = ProcessBuilder("git", "ls-files").directory(root).redirectErrorStream(true).start()
    val paths = process.inputStream.bufferedReader().readLines()
    check(process.waitFor() == 0) { "git ls-files failed in ${root.path}: $paths" }
    return paths
        .filter { it.endsWith(".kt") || it.endsWith(".java") || it.endsWith(".kts") }
        .map { File(root, it) }
        .filter { it.isFile }
        .associate { file -> file.relativeTo(root).path to file.readText() }
}

@Tag("AT-OS02")
class AtOs02SpdxTest {

    @Test
    fun everySourceFileHasSpdxHeader() {
        val files = sourceFilesOfRepo()
        // Guard: with no files read, the check would pass empty and would prove nothing.
        assertTrue(files.size >= 10, "only ${files.size} source files were read")
        assertEquals(emptyList<String>(), SourceHeaderRules.missingHeader(files))
    }

    // NEG: a file without the header, and another with the header outside the first lines, are reported.
    @Test
    fun everySourceFileHasSpdxHeader_neg() {
        val problems = SourceHeaderRules.missingHeader(
            mapOf(
                "a/Without.kt" to "package a\n",
                "b/Late.kt" to (List(10) { "// filler" }.joinToString("\n") + "\n// SPDX-License-Identifier: Apache-2.0\n"),
                "c/Good.kt" to "// SPDX-License-Identifier: Apache-2.0\npackage c\n",
            ),
        )
        assertEquals(
            listOf(
                "a/Without.kt: the SPDX Apache-2.0 header is missing from the first lines",
                "b/Late.kt: the SPDX Apache-2.0 header is missing from the first lines",
            ),
            problems,
        )
    }
}
