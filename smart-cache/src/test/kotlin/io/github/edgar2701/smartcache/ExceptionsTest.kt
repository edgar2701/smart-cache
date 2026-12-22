// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ExceptionsTest {
    @Test
    fun `SmartCacheException keeps its message and cause`() {
        val cause = IllegalStateException("root")

        val exception = SmartCacheException("cache failed", cause)

        assertEquals("cache failed", exception.message)
        assertSame(cause, exception.cause)
        assertNull(SmartCacheException("no cause").cause)
    }

    @Test
    fun `LoadTimeoutException is a SmartCacheException`() {
        val exception: SmartCacheException = LoadTimeoutException("load timed out")

        assertEquals("load timed out", exception.message)
    }
}
