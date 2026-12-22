// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

/** PLAN §3: the notice published on `prefix:inv`, UTF-8 `originId \n cache \n key`. */
internal class InvalidationMessage(
    val originId: String,
    val cache: String,
    val key: String,
) {
    fun encode(): String = TODO()

    companion object {
        fun parse(text: String): InvalidationMessage? = TODO()
    }
}
