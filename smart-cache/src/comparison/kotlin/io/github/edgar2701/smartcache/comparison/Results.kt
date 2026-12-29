// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

private const val BEGIN = "<!-- results:begin -->"
private const val END = "<!-- results:end -->"

/** [document] with what is between the two marker lines replaced by [results]. */
internal fun withResults(
    document: String,
    results: String,
): String {
    val lines = document.split("\n")
    val begin = lines.indexOf(BEGIN)
    val end = lines.indexOf(END)
    check(begin >= 0 && end > begin) { "the document needs the lines '$BEGIN' and, after it, '$END'" }
    return (lines.subList(0, begin + 1) + results + lines.subList(end, lines.size)).joinToString("\n")
}
