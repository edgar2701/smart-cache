// SPDX-License-Identifier: Apache-2.0
package smartcache.buildlogic

// License header of the sources (AT-OS02). Pure function: the test passes it the text of each
// .kt, .java or .kts file of the repo.

object SourceHeaderRules {

    private const val SPDX_LINE = "SPDX-License-Identifier: Apache-2.0"
    private const val HEADER_LINES = 3

    /** Files without the SPDX Apache-2.0 header in their first [HEADER_LINES] lines, sorted by path. */
    fun missingHeader(files: Map<String, String>): List<String> =
        files.entries.sortedBy { it.key }
            .filterNot { (_, text) -> text.lines().take(HEADER_LINES).any { it.contains(SPDX_LINE) } }
            .map { (path, _) -> "$path: the SPDX Apache-2.0 header is missing from the first lines" }
}
