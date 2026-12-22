// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

/**
 * PLAN §3: the notice that one `tiered` instance publishes on `prefix:inv` after it writes or deletes [key] of the
 * cache [cache] in L2. On the wire it is UTF-8 `originId \n cache \n key`. Neither the origin nor the cache name can
 * hold a newline (the origin is a UUID, the name matches `[A-Za-z0-9_.-]{1,64}`), but the key can: [parse] splits the
 * text in three parts at most, and everything after the second newline is the key.
 *
 * It holds a key: it must never reach a log or an exception.
 */
internal class InvalidationMessage(
    /** The `originId` of the [io.github.edgar2701.smartcache.SmartCaches] that published it. */
    val originId: String,
    val cache: String,
    /** The text of the key, as the cache encodes it (without the `prefix:cache:` of L2). */
    val key: String,
) {
    fun encode(): String = "$originId$SEPARATOR$cache$SEPARATOR$key"

    companion object {
        private const val SEPARATOR = '\n'

        /** The message in [text], or `null` when it is malformed: fewer than three parts, or an empty one. */
        fun parse(text: String): InvalidationMessage? {
            val parts = text.split(SEPARATOR, limit = 3)
            if (parts.size != 3 || parts.any { it.isEmpty() }) return null
            return InvalidationMessage(parts[0], parts[1], parts[2])
        }
    }
}
