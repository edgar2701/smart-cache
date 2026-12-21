// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AssertThrowsSuspendTest {
    @Test
    fun `returns the exception the block throws`() =
        runTest {
            val failure = IllegalStateException("boom")

            val thrown =
                assertThrowsSuspend<IllegalStateException> {
                    delay(1)
                    throw failure
                }

            assertSame(failure, thrown)
        }

    @Test
    fun `accepts a subclass of the expected type`() =
        runTest {
            val thrown = assertThrowsSuspend<RuntimeException> { throw LoadTimeoutException("timed out") }

            assertTrue(thrown is LoadTimeoutException)
        }

    @Test
    fun `fails when nothing is thrown`() =
        runTest {
            val error = runCatching { assertThrowsSuspend<IllegalStateException> { } }.exceptionOrNull()

            assertTrue(error is AssertionError)
            assertEquals("expected IllegalStateException, but nothing was thrown", error?.message)
        }

    @Test
    fun `fails when the exception is of another type`() =
        runTest {
            val error =
                runCatching {
                    assertThrowsSuspend<IllegalStateException> { throw IllegalArgumentException("other") }
                }.exceptionOrNull()

            assertTrue(error is AssertionError)
            assertTrue(error?.cause is IllegalArgumentException)
        }

    @Test
    fun `propagates a cancellation that is not the expected type`() =
        runTest {
            val error =
                runCatching {
                    assertThrowsSuspend<IllegalArgumentException> { throw CancellationException("cancelled") }
                }.exceptionOrNull()

            assertTrue(error is CancellationException)
        }
}
