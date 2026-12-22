// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** PLAN §3: the message is UTF-8 `originId \n cache \n key`, split in three parts at most (the key can hold `\n`). */
class InvalidationMessageTest {
    @Test
    fun `encodes as origin, cache and key separated by newlines`() {
        assertEquals("o-1\nusers\n42", InvalidationMessage("o-1", "users", "42").encode())
    }

    @Test
    fun `parses three parts and keeps the newlines of the key`() {
        val parsed = InvalidationMessage.parse("o-1\nusers\na\nb\n")!!

        assertEquals("o-1", parsed.originId)
        assertEquals("users", parsed.cache)
        assertEquals("a\nb\n", parsed.key)
    }

    @Test
    fun `a round trip gives the same parts`() {
        val message = InvalidationMessage("9f0c", "orders", "acme:7\nx")
        val back = InvalidationMessage.parse(message.encode())!!

        assertEquals(message.originId, back.originId)
        assertEquals(message.cache, back.cache)
        assertEquals(message.key, back.key)
    }

    @Test
    fun `a message with fewer than three parts or an empty part is malformed`() {
        for (text in listOf("", "garbage", "o\nusers", "\nusers\n1", "o\n\n1", "o\nusers\n")) {
            assertNull(InvalidationMessage.parse(text), "'$text' must be malformed")
        }
    }
}
