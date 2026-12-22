// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.awaitOrCloseLate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** A client that connects after the deadline must be closed (`CompletableFuture.cancel` does not stop GLIDE). */
class LateCloseTest {
    private val deadline = Duration.ofMillis(1)

    @Test
    fun `a client that arrives in time is returned and not closed`() {
        val closed = AtomicInteger()
        val future = CompletableFuture.completedFuture("client")

        val client = awaitOrCloseLate(future, Duration.ofSeconds(30), { closed.incrementAndGet() })

        assertEquals("client", client)
        assertEquals(0, closed.get())
    }

    @Test
    fun `a client that arrives after the deadline is closed exactly once and the caller gets the timeout`() {
        val closed = mutableListOf<String>()
        val future = CompletableFuture<String>()

        assertThrows<TimeoutException> { awaitOrCloseLate(future, deadline, { closed += it }) }
        assertTrue(closed.isEmpty(), "nothing to close yet")
        future.complete("late-client")

        assertEquals(listOf("late-client"), closed)
        future.complete("again") // a second completion is ignored by the future: still once
        assertEquals(1, closed.size)
    }

    @Test
    fun `closing the late client never throws and never logs a value`() {
        val logger = CapturingLogger()
        val future = CompletableFuture<String>()
        assertThrows<TimeoutException> {
            awaitOrCloseLate(future, deadline, { throw IllegalStateException("password=SECRET-VALUE") }, logger)
        }

        future.complete("late-client") // would throw here if the handler let the failure out

        assertTrue(logger.messages.any { it.startsWith("WARNING") }, "the failure is logged: ${logger.messages}")
        assertFalse(logger.text().contains("SECRET-VALUE"), logger.text())
        assertFalse(logger.text().contains("late-client"), logger.text())
    }

    @Test
    fun `a future that fails is not closed and the failure reaches the caller`() {
        val closed = AtomicInteger()
        val failure = IllegalStateException("boom")
        val future = CompletableFuture<String>().apply { completeExceptionally(failure) }

        val thrown = assertThrows<ExecutionException> { awaitOrCloseLate(future, Duration.ofSeconds(30), { closed.incrementAndGet() }) }

        assertSame(failure, thrown.cause)
        assertEquals(0, closed.get())
    }

    @Test
    fun `an interrupted wait closes a client that arrives later`() {
        val closed = AtomicInteger()
        val future = CompletableFuture<String>()
        Thread.currentThread().interrupt()
        try {
            assertThrows<InterruptedException> { awaitOrCloseLate(future, Duration.ofSeconds(30), { closed.incrementAndGet() }) }
        } finally {
            Thread.interrupted() // clear the flag for the other tests
        }

        future.complete("late-client")

        assertEquals(1, closed.get())
    }
}
