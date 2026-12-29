// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Keeps `docs/performance.md` in step with the code it compares with. The document shows the code written by hand in a
 * `kotlin` block: `HandWrittenCache.kt` from the KDoc of `internal class HandWrittenCache`, if it has one (with any
 * annotation between them), or else from the line of the declaration, to the end of the file.
 */
class DocumentedCodeTest {
    // Tests run in the module directory.
    private fun performance(): String {
        val file = File("../docs/performance.md")
        assertTrue(file.isFile, "docs/performance.md does not exist")
        return file.readText()
    }

    private fun handWrittenCode(): String {
        val files = File("src/comparison/kotlin").walkTopDown().filter { it.name == "HandWrittenCache.kt" }.toList()
        assertEquals(1, files.size, "files named HandWrittenCache.kt")
        val lines = files.single().readLines()
        var start = lines.indexOfFirst { it.startsWith("internal class HandWrittenCache") }
        assertTrue(start >= 0, "no line starts with 'internal class HandWrittenCache'")
        while (start > 0 && lines[start - 1].startsWith("@")) start--
        if (start > 0 && lines[start - 1].trimEnd().endsWith("*/")) {
            do {
                start--
            } while (start > 0 && !lines[start].startsWith("/*"))
        }
        return lines.drop(start).joinToString("\n").trimEnd()
    }

    @Test
    fun `the performance page shows the code written by hand as it is`() {
        val code = handWrittenCode()
        val shown = BLOCK.findAll(performance()).map { it.groupValues[1].trimEnd() }.toList()

        assertTrue(code in shown, "no kotlin block of docs/performance.md is the code of HandWrittenCache.kt:\n$code")
    }

    @Test
    fun `the performance page has the place where the program writes the results`() {
        val document = performance()

        assertDoesNotThrow<String> { withResults(document, "results") }
    }

    @Test
    fun `More pages of the README links to the performance page`() {
        val readme = File("../README.md").readText()
        val morePages = readme.substringAfter("\n## More pages\n", "").substringBefore("\n## ")

        assertTrue("](docs/performance.md)" in morePages, "no link to docs/performance.md under 'More pages'")
    }

    private companion object {
        val BLOCK = Regex("""(?m)^```kotlin\n([\s\S]*?)^```$""")
    }
}
