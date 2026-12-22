// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlin.reflect.KType

// RED skeleton: bodies are TODO until the implementation commit.

internal interface ValueCodec<T> {
    fun encode(value: T): ByteArray

    fun decode(bytes: ByteArray): T
}

internal class UnreadableValueException(
    cause: Throwable? = null,
) : Exception(MESSAGE, cause) {
    companion object {
        const val MESSAGE: String = "Unreadable value bytes"

        fun of(
            cause: Throwable,
            bytes: ByteArray,
        ): UnreadableValueException = TODO()
    }
}

internal fun <T> valueCodecFor(type: KType): ValueCodec<T> = TODO()
