// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** What [LinesLogger] keeps: the tests that look for a secret in the lines must see all that is logged. Without Docker. */
class LinesLoggerTest {
    @Test
    fun `a logged Throwable leaves the class and the message of it and of its causes in the lines`() {
        val logger = LinesLogger()
        val cause = IllegalArgumentException("inner detail")

        logger.log(System.Logger.Level.WARNING, "An order failed", IllegalStateException("outer detail", cause))

        assertEquals(
            listOf(
                "WARNING An order failed | java.lang.IllegalStateException: outer detail" +
                    " | java.lang.IllegalArgumentException: inner detail",
            ),
            logger.lines.toList(),
        )
    }
}
