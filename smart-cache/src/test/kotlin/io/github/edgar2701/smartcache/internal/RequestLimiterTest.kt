// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.models.exceptions.RequestException
import glide.api.models.exceptions.TimeoutException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The limit of requests in flight: a turn lasts as long as GLIDE counts the request, which is until the future it
 * returned completes; cancelling the caller does not end it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RequestLimiterTest {
    private class Gate : OutageGate {
        override var isDown = false
        val reasons = mutableListOf<String>()

        override fun noAnswer(reason: String) {
            reasons += reason
            isDown = true
        }
    }

    /** The futures GLIDE would have returned, one per request sent. */
    private class Sent {
        val futures = mutableListOf<CompletableFuture<String>>()

        fun request(): CompletableFuture<String> = CompletableFuture<String>().also { futures += it }
    }

    private fun TestScope.call(
        limiter: RequestLimiter,
        sent: Sent,
    ): Deferred<Result<String>> = backgroundScope.async { runCatching { limiter.send(sent::request).await() } }

    private fun Result<String>.reason(): String? = (exceptionOrNull() as? L2StoreException)?.reason

    @Test
    fun `no more than the limit of requests are uncompleted, and they are served in order`() =
        runTest {
            val limiter = RequestLimiter(2)
            val sent = Sent()
            val calls = List(5) { call(limiter, sent) }
            runCurrent()
            assertEquals(2, sent.futures.size)

            sent.futures[0].complete("a")
            runCurrent()

            assertEquals(3, sent.futures.size)
            assertEquals("a", calls[0].await().getOrThrow())
            assertFalse(calls[2].isCompleted)
        }

    @Test
    fun `cancelling a caller neither cancels its request nor gives its turn to another`() =
        runTest {
            val limiter = RequestLimiter(1)
            val sent = Sent()
            val first = call(limiter, sent)
            call(limiter, sent)
            runCurrent()

            first.cancel()
            runCurrent()

            assertFalse(sent.futures.single().isDone, "GLIDE still counts the request")
            sent.futures[0].completeExceptionally(RequestException("x"))
            runCurrent()
            assertEquals(2, sent.futures.size)
        }

    @Test
    fun `a caller cancelled while it waits keeps its request in line, and it is sent in its turn`() =
        runTest {
            val limiter = RequestLimiter(1)
            val sent = Sent()
            call(limiter, sent)
            val waiting = call(limiter, sent)
            call(limiter, sent)
            runCurrent()

            waiting.cancel()
            sent.futures[0].complete("a")
            runCurrent()
            assertEquals(2, sent.futures.size, "the request of the cancelled caller is sent")
            sent.futures[1].complete("b")
            runCurrent()

            assertEquals(3, sent.futures.size)
        }

    @Test
    fun `whoever completes a request sends the next one, without any caller running`() =
        runTest {
            val limiter = RequestLimiter(1)
            val sent = Sent()
            repeat(3) { call(limiter, sent) }
            runCurrent()

            // No runCurrent from here on: the dispatcher of the callers is busy.
            sent.futures[0].complete("a")
            assertEquals(2, sent.futures.size)
            sent.futures[1].complete("b")
            assertEquals(3, sent.futures.size)
        }

    @Test
    fun `a long line of requests that are complete on return does not overflow the stack`() =
        runTest {
            val limiter = RequestLimiter(1)
            val first = CompletableFuture<String>()
            var sentAtOnce = 0
            val head = backgroundScope.async { limiter.send({ first }).await() }
            val rest =
                List(100_000) {
                    backgroundScope.async { limiter.send({ CompletableFuture.completedFuture("v").also { sentAtOnce++ } }).await() }
                }
            runCurrent()

            first.complete("a")
            runCurrent()

            assertEquals(100_000, sentAtOnce)
            assertEquals("a", head.await())
            assertEquals("v", rest.last().await())
        }

    @Test
    fun `a request that cannot be sent gives its turn back`() =
        runTest {
            val limiter = RequestLimiter(1)

            val failed = runCatching { limiter.send<String>({ throw IllegalStateException("closed") }) }

            assertTrue(failed.exceptionOrNull() is IllegalStateException)
            val sent = Sent()
            call(limiter, sent)
            runCurrent()
            assertEquals(1, sent.futures.size)
        }

    @Test
    fun `a request with no answer tells the gate before the next in line, which then does not call Valkey`() =
        runTest {
            val gate = Gate()
            val limiter = RequestLimiter(1).also { it.gate = gate }
            val sent = Sent()
            val calls = List(100) { call(limiter, sent) }
            runCurrent()

            sent.futures[0].completeExceptionally(TimeoutException("t"))
            runCurrent()

            assertEquals(1, sent.futures.size, "nobody else was sent")
            assertEquals(listOf("TimeoutException"), gate.reasons)
            calls.drop(1).forEach {
                val failure = it.await().exceptionOrNull() as L2StoreException
                assertTrue(failure.unavailable && failure.refusedByOutage, "the key of a delete stays pending")
            }
        }

    @Test
    fun `a refused order does not tell the gate`() =
        runTest {
            val gate = Gate()
            val limiter = RequestLimiter(1).also { it.gate = gate }
            val sent = Sent()
            call(limiter, sent)
            call(limiter, sent)
            runCurrent()

            sent.futures[0].completeExceptionally(RequestException("WRONGTYPE"))
            runCurrent()

            assertEquals(emptyList<String>(), gate.reasons)
            assertEquals(2, sent.futures.size)
        }

    @Test
    fun `during an outage a request that did not wait is sent`() =
        runTest {
            val limiter = RequestLimiter(1).also { it.gate = Gate().apply { isDown = true } }
            val sent = Sent()

            call(limiter, sent)
            runCurrent()

            assertEquals(1, sent.futures.size)
        }

    @Test
    fun `the traffic of the recovery does not wait behind the others, during an outage too`() =
        runTest {
            val gate = Gate()
            val limiter = RequestLimiter(1).also { it.gate = gate }
            val sent = Sent()
            call(limiter, sent)
            call(limiter, sent)
            gate.isDown = true

            val recovery = backgroundScope.async(RecoveryTraffic) { limiter.send(sent::request).await() }
            runCurrent()

            assertEquals(2, sent.futures.size)
            sent.futures[1].complete("PONG")
            assertEquals("PONG", recovery.await())
        }

    @Test
    fun `a request of the recovery with no answer tells the gate before the write waiting behind it, which is not sent`() =
        runTest {
            val gate = Gate()
            val limiter = RequestLimiter().also { it.gate = gate }
            val sent = Sent()
            backgroundScope.async(RecoveryTraffic) { runCatching { limiter.send("a", sent::request).await() } }
            runCurrent()
            val behind = backgroundScope.async { runCatching { limiter.send("a", sent::request).await() } }
            runCurrent()
            assertEquals(1, sent.futures.size, "the write waits behind the one of the recovery")

            sent.futures[0].completeExceptionally(TimeoutException("t"))
            runCurrent()

            assertEquals(listOf("TimeoutException"), gate.reasons, "the outage mode is told")
            assertEquals(1, sent.futures.size, "the waiting write is not sent, so it has no timeout of its own to wait")
            val failure = behind.await().exceptionOrNull() as L2StoreException
            assertTrue(failure.unavailable && failure.refusedByOutage, "its key stays pending")
        }

    @Test
    fun `after close, those that wait end without being sent`() =
        runTest {
            val limiter = RequestLimiter(1)
            val sent = Sent()
            val calls = List(50) { call(limiter, sent) }
            runCurrent()

            limiter.close()
            runCurrent()

            assertTrue(calls.drop(1).all { it.isCompleted }, "they do not wait for the requests in flight")

            assertEquals(1, sent.futures.size)
            calls.drop(1).forEach { assertEquals("ClosingException", it.await().reason()) }
            val late = runCatching { withContext(RecoveryTraffic) { limiter.send(sent::request) } }
            assertEquals("ClosingException", (late.exceptionOrNull() as L2StoreException).reason)
        }

    /**
     * A limit of two with both turns taken and `SET` in line; the thread that serves it stops inside it, before it is
     * sent. [meanwhile] runs then, and the answer is the order in which the requests of the line were sent.
     */
    private fun sentWhileOneIsBeingSent(meanwhile: (RequestLimiter, CompletableFuture<String>, (String) -> Unit) -> Unit): List<String> {
        val limiter = RequestLimiter(2)
        val first = CompletableFuture<String>()
        val second = CompletableFuture<String>()
        val sent = CopyOnWriteArrayList<String>()
        val inside = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val note: (String) -> Unit = { sent += it }
        runBlocking {
            limiter.send { first }
            limiter.send { second }
            limiter.send {
                inside.countDown()
                goOn.await(10, TimeUnit.SECONDS)
                note("SET")
                CompletableFuture<String>()
            }
        }
        val server = thread { first.complete("") }
        assertTrue(inside.await(10, TimeUnit.SECONDS))
        try {
            meanwhile(limiter, second, note)
        } finally {
            goOn.countDown()
            server.join(10_000)
        }
        return sent.toList()
    }

    @Test
    fun `a request in line is not sent before the one ahead of it, whoever frees the turn`() {
        val order =
            sentWhileOneIsBeingSent { limiter, second, note ->
                runBlocking {
                    limiter.send {
                        note("DEL")
                        CompletableFuture<String>()
                    }
                }
                thread { second.complete("") }.join(10_000)
            }

        assertEquals(listOf("SET", "DEL"), order)
    }

    @Test
    fun `a new request is not sent before one that is leaving the line`() {
        val order =
            sentWhileOneIsBeingSent { limiter, second, note ->
                thread { second.complete("") }.join(10_000)
                runBlocking {
                    limiter.send {
                        note("DEL")
                        CompletableFuture<String>()
                    }
                }
            }

        assertEquals(listOf("SET", "DEL"), order)
    }

    @Test
    fun `what follows a rejected request does not run before the rest of the line is sent`() =
        runTest {
            val limiter = RequestLimiter(1)
            val first = CompletableFuture<String>()
            var secondSent = false
            var sentWhenItFollowed: Boolean? = null
            limiter.send { first }
            val rejected = limiter.send<String> { CompletableFuture.failedFuture(RequestException("rejected")) }
            rejected.whenComplete { _, _ -> sentWhenItFollowed = secondSent }
            limiter.send {
                secondSent = true
                CompletableFuture<String>()
            }

            first.complete("")

            assertEquals(true, sentWhenItFollowed)
        }

    @Test
    fun `a write waits for the uncompleted write of its key, and nothing else does`() =
        runTest {
            val limiter = RequestLimiter()
            val sent = mutableListOf<String>()
            val set = CompletableFuture<String>()
            limiter.send("a") { set.also { sent += "SET a" } }
            limiter.send("a") { CompletableFuture.completedFuture("").also { sent += "DEL a" } }
            limiter.send("b") { CompletableFuture.completedFuture("").also { sent += "DEL b" } }
            limiter.send { CompletableFuture.completedFuture("").also { sent += "GET a" } }
            val recovery = async(RecoveryTraffic) { limiter.send("a") { CompletableFuture.completedFuture("").also { sent += "R a" } } }
            runCurrent()
            assertEquals(listOf("SET a", "DEL b", "GET a"), sent)
            assertTrue(recovery.isCompleted)

            set.complete("")

            assertEquals(listOf("SET a", "DEL b", "GET a", "DEL a", "R a"), sent)
        }

    @Test
    fun `close fails the writes that wait behind another of their key`() =
        runTest {
            val limiter = RequestLimiter()
            val sent = Sent()
            limiter.send("a", sent::request)
            val behind = limiter.send("a", sent::request)

            limiter.close()

            assertTrue(behind.isCompletedExceptionally)
            sent.futures.single().complete("")
            assertEquals(1, sent.futures.size)
        }
}
