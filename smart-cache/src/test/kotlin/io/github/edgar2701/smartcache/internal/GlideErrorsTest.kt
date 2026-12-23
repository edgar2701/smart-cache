// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.models.exceptions.CircuitBreakerException
import glide.api.models.exceptions.ClosingException
import glide.api.models.exceptions.ConnectionException
import glide.api.models.exceptions.ExecAbortException
import glide.api.models.exceptions.RequestException
import glide.api.models.exceptions.TimeoutException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Brief: a connection error or a timeout enters outage mode, a data or permission error does not, by the type of
 * GLIDE's exception and never by its message. In cluster a `RequestException` is also what a cluster that is down
 * gives (measured), so there the TCP check of the seeds decides.
 */
class GlideErrorsTest {
    private val noSeedCheck: suspend () -> Boolean = { throw AssertionError("the seeds must not be checked") }

    @Test
    fun `timeouts and connection errors are unavailable, standalone or cluster`() =
        runTest {
            for (error in listOf(TimeoutException("t"), ConnectionException("c"), ClosingException("x"), CircuitBreakerException("b"))) {
                for (cluster in listOf(false, true)) {
                    val classified = classifyGlideError(error, cluster, noSeedCheck)
                    assertTrue(classified.unavailable, "$error, cluster=$cluster")
                    assertEquals(error.javaClass.simpleName, classified.reason)
                }
            }
        }

    @Test
    fun `a RequestException in standalone is a refused order, without checking the seeds`() =
        runTest {
            val classified = classifyGlideError(RequestException("WRONGTYPE key=app:users:1"), cluster = false, noSeedCheck)

            assertFalse(classified.unavailable)
            assertEquals("RequestException", classified.reason)
            assertFalse(classified.message!!.contains("app:users"))
        }

    @Test
    fun `a RequestException in cluster is unavailable only if no seed answers`() =
        runTest {
            assertTrue(classifyGlideError(RequestException("x"), cluster = true) { false }.unavailable)
            assertFalse(classifyGlideError(RequestException("x"), cluster = true) { true }.unavailable)
        }

    /** The error GLIDE throws by itself, at the limit of requests in flight: it never reached Valkey. */
    private fun thrownBy(
        className: String,
        method: String,
    ) = RequestException("x").apply { stackTrace = arrayOf(StackTraceElement(className, method, null, -1)) }

    @Test
    fun `a RequestException of GLIDE's own limit of requests is not a refused order`() =
        runTest {
            val origins =
                listOf(
                    thrownBy("glide.internal.AsyncRegistry", "enforceInflightLimit"),
                    thrownBy("glide.internal.GlideNativeBridge", "executeCommandAsync"),
                )
            for (error in origins) {
                for (cluster in listOf(false, true)) {
                    assertTrue(classifyGlideError(error, cluster, noSeedCheck).unavailable, "${error.stackTrace[0]}, cluster=$cluster")
                }
            }
            val answered = thrownBy("glide.internal.AsyncRegistry", "completeCallbackWithErrorCode")
            assertFalse(classifyGlideError(answered, cluster = false, noSeedCheck).unavailable)
        }

    @Test
    fun `wrapped errors are unwrapped, and anything else is a refused order that keeps only its class name`() =
        runTest {
            assertTrue(classifyGlideError(ExecutionException(TimeoutException("t")), cluster = false, noSeedCheck).unavailable)
            assertFalse(classifyGlideError(ExecAbortException("e"), cluster = false, noSeedCheck).unavailable)
            val other = classifyGlideError(IllegalStateException("password=hunter2"), cluster = false, noSeedCheck)
            assertFalse(other.unavailable)
            assertEquals("IllegalStateException", other.reason)
            assertFalse(other.message!!.contains("hunter2"))
            assertEquals(null, other.cause)
        }

    @Test
    fun `a future cancelled by someone else becomes an L2StoreException, not a cancellation of the caller`() =
        runTest {
            val future = CompletableFuture<String>()
            future.cancel(true)

            val thrown = runCatching { awaitGlide(future, cluster = false, noSeedCheck) }.exceptionOrNull()

            assertTrue(thrown is L2StoreException, "got $thrown")
            assertTrue((thrown as L2StoreException).unavailable)
        }

    @Test
    fun `a caller that is cancelled gets its own cancellation`() =
        runTest {
            val future = CompletableFuture<String>()
            var thrown: Throwable? = null
            val job = launch { thrown = runCatching { awaitGlide(future, cluster = false, noSeedCheck) }.exceptionOrNull() }
            runCurrent()
            job.cancel()
            job.join()

            assertTrue(thrown is CancellationException && thrown !is L2StoreException, "got $thrown")
        }

    @Test
    fun `a GLIDE failure of the future is classified`() =
        runTest {
            val future = CompletableFuture<String>()
            future.completeExceptionally(RequestException("NOPERM"))

            val thrown = runCatching { awaitGlide(future, cluster = true) { false } }.exceptionOrNull()

            assertTrue(thrown is L2StoreException && thrown.unavailable, "got $thrown")
        }

    @Test
    fun `simultaneous checks of the seeds share one probe`() =
        runTest {
            val connects = AtomicInteger()
            val check =
                SeedCheck(
                    addresses = { listOf(InetSocketAddress.createUnresolved("a", 1), InetSocketAddress.createUnresolved("b", 1)) },
                    answers = {
                        connects.incrementAndGet()
                        false
                    },
                    dispatcher = StandardTestDispatcher(testScheduler),
                )

            val results = List(5) { async(start = CoroutineStart.UNDISPATCHED) { check.anyAnswers() } }.awaitAll()

            assertEquals(List(5) { false }, results)
            assertEquals(2, connects.get(), "one probe of the two addresses for the five callers")
            check.anyAnswers()
            assertEquals(4, connects.get(), "a later failure probes again")
        }

    @Test
    fun `the cluster counts as up when any seed answers, and the check stops there`() =
        runTest {
            val tried = mutableListOf<String>()
            val check =
                SeedCheck(
                    addresses = { listOf("a", "b", "c").map { InetSocketAddress.createUnresolved(it, 1) } },
                    answers = {
                        tried += it.hostString
                        it.hostString == "b"
                    },
                    dispatcher = StandardTestDispatcher(testScheduler),
                )

            assertTrue(check.anyAnswers())
            assertEquals(listOf("a", "b"), tried)
        }

    @Test
    fun `a host that does not resolve counts as down`() =
        runTest {
            val check =
                SeedCheck(
                    addresses = { throw UnknownHostException("valkey.internal") },
                    answers = { true },
                    dispatcher = StandardTestDispatcher(testScheduler),
                )

            assertFalse(check.anyAnswers())
        }
}
