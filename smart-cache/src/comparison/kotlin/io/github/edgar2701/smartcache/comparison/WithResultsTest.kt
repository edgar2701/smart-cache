// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

private const val BEGIN = "<!-- results:begin -->"
private const val END = "<!-- results:end -->"

class WithResultsTest {
    private fun document(results: String) = "# Title\n\nBefore.\n\n$BEGIN\n$results\n$END\n\nAfter.\n"

    @Test
    fun `what is between the markers is replaced and the rest is kept`() {
        assertEquals(document("| a |\n| - |\n| 1 |"), withResults(document("old\n\nlines"), "| a |\n| - |\n| 1 |"))
    }

    @Test
    fun `markers with nothing between them get the results`() {
        assertEquals(document("new"), withResults("# Title\n\nBefore.\n\n$BEGIN\n$END\n\nAfter.\n", "new"))
    }

    @Test
    fun `writing the same results again changes nothing`() {
        val once = withResults(document("old"), "new")

        assertEquals(once, withResults(once, "new"))
    }

    @Test
    fun `the results are written literally`() {
        val results = "cost \$1 \\ \$0 \\n"

        assertEquals(document(results), withResults(document("old"), results))
    }

    @Test
    fun `a marker quoted inside a line is not the marker`() {
        val intro = "The program writes between `$BEGIN` and `$END`.\n"

        assertEquals(intro + document("new"), withResults(intro + document("old"), "new"))
    }

    @Test
    fun `a missing marker is an error`() {
        for (document in listOf("no markers\n", "$BEGIN\nold\n", "old\n$END\n", "")) {
            assertThrows(IllegalStateException::class.java, { withResults(document, "new") }, document)
        }
    }

    @Test
    fun `markers in the wrong order are an error`() {
        assertThrows(IllegalStateException::class.java) { withResults("$END\nold\n$BEGIN\n", "new") }
    }
}
