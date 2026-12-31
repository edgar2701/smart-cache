// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

private const val DASHES = "-----"
private const val WHITE_SPACE = " \t\u000C"
private val MARKER = Regex("$DASHES(BEGIN|END) ([^-]+)$DASHES")
private val BASE64 = (('A'..'Z') + ('a'..'z') + ('0'..'9') + '+' + '/' + '=').toSet()

/**
 * The labels of the blocks of [pem], or `null` if it is not well formed. It is strict because GLIDE quotes a damaged
 * line, which can hold a private key, in its log and in its exception.
 */
internal fun pemLabelsOf(pem: ByteArray): List<String>? {
    val labels = mutableListOf<String>()
    var open: String? = null
    for (line in pem.toString(Charsets.ISO_8859_1).lineSequence()) {
        if (DASHES in line) {
            val (kind, label) = MARKER.matchEntire(line.trimEnd { it in WHITE_SPACE })?.destructured ?: return null
            if (kind == "BEGIN") {
                if (open != null) return null
                open = label
            } else {
                if (open != label) return null
                labels += label
                open = null
            }
        } else if (open != null && !line.all { it in BASE64 || it in WHITE_SPACE }) {
            return null
        }
    }
    return labels.takeIf { open == null }
}
