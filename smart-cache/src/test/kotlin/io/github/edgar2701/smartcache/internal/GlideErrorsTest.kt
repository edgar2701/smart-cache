// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.models.exceptions.CircuitBreakerException
import glide.api.models.exceptions.ClosingException
import glide.api.models.exceptions.ConnectionException
import glide.api.models.exceptions.ExecAbortException
import glide.api.models.exceptions.RequestException
import glide.api.models.exceptions.TimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * A connection error or a timeout enters outage mode, a data or permission error does not, by the type of
 * GLIDE's exception and never by its message. In cluster a `RequestException` is also what a cluster that is down
 * gives (measured), so there the TCP check of the seeds decides.
 */
@OptIn(ExperimentalCoroutinesApi::class)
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

    @Test
    fun `a caller of the check of the seeds that is cancelled does not cancel it for the others`() =
        runTest {
            val seedScheduler = TestCoroutineScheduler()
            val connects = AtomicInteger()
            val check =
                SeedCheck(
                    addresses = { listOf(InetSocketAddress.createUnresolved("a", 1)) },
                    answers = {
                        connects.incrementAndGet()
                        true
                    },
                    // Its own scheduler: the check stays in flight until the test runs it.
                    dispatcher = StandardTestDispatcher(seedScheduler),
                )
            var thrown: Throwable? = null
            val cancelled =
                launch(start = CoroutineStart.UNDISPATCHED) { thrown = runCatching { check.anyAnswers() }.exceptionOrNull() }
            val other = async(start = CoroutineStart.UNDISPATCHED) { check.anyAnswers() }

            cancelled.cancel()
            runCurrent()
            assertTrue(cancelled.isCompleted, "the cancelled caller does not wait for the check")
            assertTrue(thrown is CancellationException, "got $thrown")
            assertTrue(other.isActive, "the other caller still waits")
            seedScheduler.runCurrent()

            assertTrue(other.await(), "the check went on")
            assertEquals(1, connects.get())
        }

    /** A [ClusterCheck] over doubles, on the test's scheduler, that keeps its checks of the seeds and its probes. */
    private class Checked(
        scope: TestScope,
        seeds: suspend () -> Boolean = { false },
        probe: suspend (key: String?) -> Unit = {},
    ) {
        var seedChecks = 0

        /** The key of each probe, in the order they were made; null is the `PING` of an order without a key. */
        val probed = mutableListOf<String?>()
        val check =
            ClusterCheck(
                seedsAnswer = {
                    seedChecks++
                    seeds()
                },
                probe = { key ->
                    probed += key
                    probe(key)
                },
                timeoutMillis = PROBE_TIMEOUT,
                dispatcher = StandardTestDispatcher(scope.testScheduler),
            )
    }

    @Test
    fun `a cluster with a seed that answers is up, and no probe is made`() =
        runTest {
            val cluster = Checked(this, seeds = { true })

            assertTrue(cluster.check.answers(KEY))
            assertTrue(cluster.check.answers(null))
            assertEquals(2, cluster.seedChecks)
            assertEquals(emptyList<String?>(), cluster.probed)
        }

    @Test
    fun `with no seed answering, a probe of the key of the order that answers means the cluster is up`() =
        runTest {
            val cluster = Checked(this)

            assertTrue(cluster.check.answers(KEY), "the probe answered")
            assertTrue(cluster.check.answers(null), "the probe of an order without a key answered")
            assertEquals(listOf(KEY, null), cluster.probed)
        }

    @Test
    fun `with no seed answering, a probe that fails means the cluster is down, whatever it throws`() =
        runTest {
            val cancelledByGlide = CompletableFuture<String>().apply { cancel(true) }
            val failures: List<Pair<String, suspend () -> Unit>> =
                listOf(
                    "RequestException" to { throw RequestException("connection in recovery") },
                    "ClosingException" to { throw ClosingException("closed") },
                    "a failed future" to {
                        CompletableFuture<String>().apply { completeExceptionally(TimeoutException("t")) }.await()
                    },
                    "no client" to { throw IllegalStateException("no client") },
                    "CancellationException" to { throw CancellationException("cancelled") },
                    "a future that GLIDE cancelled" to { cancelledByGlide.await() },
                )
            for ((name, failure) in failures) {
                for (key in listOf(KEY, null)) {
                    val cluster = Checked(this, probe = { failure() })

                    val answer = runCatching { cluster.check.answers(key) }

                    assertEquals(Result.success(false), answer, "$name, key=$key")
                    assertEquals(listOf(key), cluster.probed, "$name: the probe was made")
                    assertFalse(cluster.check.answers(key), "$name, again")
                    assertEquals(listOf(key, key), cluster.probed, "$name: a later call probes again")
                }
            }
        }

    @Test
    fun `with no seed answering, a probe that does not end means the cluster is down after the timeout`() =
        runTest {
            val cluster = Checked(this, probe = { awaitCancellation() })

            assertFalse(cluster.check.answers(KEY))
            assertEquals(PROBE_TIMEOUT, currentTime)

            assertFalse(cluster.check.answers(null), "an order without a key, too")
            assertEquals(2 * PROBE_TIMEOUT, currentTime)
            assertEquals(listOf(KEY, null), cluster.probed)
        }

    @Test
    fun `orders that fail together share the TCP check of the seeds and each makes its own probe`() =
        runTest {
            val connects = AtomicInteger()
            val seeds =
                SeedCheck(
                    addresses = { listOf(InetSocketAddress.createUnresolved("a", 1)) },
                    answers = {
                        connects.incrementAndGet()
                        false
                    },
                    dispatcher = StandardTestDispatcher(testScheduler),
                )
            val reply = CompletableDeferred<Unit>()
            val cluster = Checked(this, seeds = seeds::anyAnswers, probe = { reply.await() })
            val keys = listOf("app:users:1", "app:users:2", "app:users:3", "app:users:1", null)

            val orders = keys.map { async { cluster.check.answers(it) } }
            runCurrent()

            assertEquals(1, connects.get(), "one check of the seeds for the five orders")
            assertEquals(keys.groupingBy { it }.eachCount(), cluster.probed.groupingBy { it }.eachCount(), "one probe per order")
            reply.complete(Unit)
            assertEquals(List(5) { true }, orders.awaitAll())
        }

    @Test
    fun `one slot answering while another fails at the same time gives each order its own answer`() =
        runTest {
            // Whichever starts first, the answer of one slot says nothing about the other.
            for (keys in listOf(listOf(KEY, DOWN_KEY), listOf(DOWN_KEY, KEY))) {
                val reply = CompletableDeferred<Unit>()
                val cluster =
                    Checked(this, probe = { key ->
                        reply.await()
                        if (key == DOWN_KEY) throw RequestException("CLUSTERDOWN")
                    })

                val orders = keys.map { key -> async { key to cluster.check.answers(key) } }
                runCurrent()
                reply.complete(Unit)

                assertEquals(mapOf(KEY to true, DOWN_KEY to false), orders.awaitAll().toMap(), "started as $keys")
                assertEquals(keys, cluster.probed)
            }
        }

    @Test
    fun `an order does not wait for the probe of another slot that does not end`() =
        runTest {
            val cluster = Checked(this, probe = { key -> if (key == DOWN_KEY) awaitCancellation() })

            val silent = async { cluster.check.answers(DOWN_KEY) }
            runCurrent()
            assertTrue(cluster.check.answers(KEY), "its own slot answers")
            assertEquals(0L, currentTime, "without waiting for the timeout of the other")
            assertTrue(silent.isActive)

            assertFalse(silent.await())
            assertEquals(PROBE_TIMEOUT, currentTime)
        }

    @Test
    fun `an answer older than the order says nothing about it, also for the same key`() =
        runTest {
            val replies = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
            var next = 0
            val cluster = Checked(this, probe = { replies[next++].await() })

            val first = async { cluster.check.answers(KEY) }
            runCurrent()
            val second = async { cluster.check.answers(KEY) }
            runCurrent()

            assertEquals(listOf(KEY, KEY), cluster.probed, "the second order makes its own probe")
            replies[0].complete(Unit)
            assertTrue(first.await())
            assertTrue(second.isActive, "the answer to the first one is not its answer")
            replies[1].completeExceptionally(RequestException("CLUSTERDOWN"))
            assertFalse(second.await())
        }

    @Test
    fun `a caller that is cancelled gets its cancellation, during the check of the seeds or during the probe`() =
        runTest {
            for (duringProbe in listOf(false, true)) {
                val reply = CompletableDeferred<Unit>()
                val cluster =
                    Checked(
                        this,
                        seeds = {
                            if (!duringProbe) reply.await()
                            false
                        },
                        probe = { if (duringProbe) reply.await() },
                    )
                val start = currentTime
                var result: Result<Boolean>? = null
                val cancelled = launch { result = runCatching { cluster.check.answers(KEY) } }
                val other = async { cluster.check.answers(DOWN_KEY) }
                runCurrent()

                cancelled.cancel()
                runCurrent()

                assertTrue(cancelled.isCompleted, "the cancelled caller does not wait, duringProbe=$duringProbe")
                val thrown = result?.exceptionOrNull()
                assertTrue(thrown is CancellationException, "got $result, duringProbe=$duringProbe")
                assertTrue(other.isActive, "the other caller still waits")
                reply.complete(Unit)
                assertTrue(other.await(), "its check went on")
                assertEquals(start, currentTime, "nothing waited for the timeout")
            }
        }

    @Test
    fun `a caller cancelled while a refused order is being probed gets its cancellation, not a classification`() =
        runTest {
            val cluster = Checked(this, probe = { awaitCancellation() })
            val future = CompletableFuture<String>().apply { completeExceptionally(RequestException("x")) }
            var thrown: Throwable? = null
            val job =
                launch {
                    thrown = runCatching { awaitGlide(future, cluster = true) { cluster.check.answers(KEY) } }.exceptionOrNull()
                }
            runCurrent()
            assertEquals(listOf<String?>(KEY), cluster.probed)

            job.cancel()
            job.join()

            assertTrue(thrown is CancellationException && thrown !is L2StoreException, "got $thrown")
            assertEquals(0L, currentTime)
        }

    @Test
    fun `in cluster a RequestException with no seed answering is a refused order when the probe answers`() =
        runTest {
            val cluster = Checked(this)

            val classified = classifyGlideError(RequestException("x"), cluster = true) { cluster.check.answers(KEY) }

            assertFalse(classified.unavailable)
            assertEquals("RequestException", classified.reason)
            assertEquals(listOf<String?>(KEY), cluster.probed)
        }

    @Test
    fun `in cluster a RequestException is unavailable when the probe fails or does not end`() =
        runTest {
            val failing = Checked(this, probe = { throw RequestException("connection in recovery") })
            val silent = Checked(this, probe = { awaitCancellation() })

            assertTrue(classifyGlideError(RequestException("x"), cluster = true) { failing.check.answers(KEY) }.unavailable)
            assertEquals(listOf<String?>(KEY), failing.probed)
            assertEquals(0L, currentTime)
            assertTrue(classifyGlideError(RequestException("x"), cluster = true) { silent.check.answers(KEY) }.unavailable)
            assertEquals(listOf<String?>(KEY), silent.probed)
            assertEquals(PROBE_TIMEOUT, currentTime)
        }

    @Test
    fun `orders refused together are each probed on their own key, and only those of the slot that fails are unavailable`() =
        runTest {
            val cluster = Checked(this, probe = { key -> if (key == DOWN_KEY) throw RequestException("CLUSTERDOWN") })
            val keys = listOf(KEY, DOWN_KEY, KEY, DOWN_KEY)

            val orders =
                keys.map { key -> async { classifyGlideError(RequestException("x"), cluster = true) { cluster.check.answers(key) } } }

            assertEquals(listOf(false, true, false, true), orders.awaitAll().map { it.unavailable })
            assertEquals(keys, cluster.probed)
        }

    /** The cluster slot of [key], as Valkey computes it: CRC16 (XMODEM) of its hash tag, or of all of it, modulo 16384. */
    private fun slotOf(key: String): Int {
        val open = key.indexOf('{')
        val close = if (open < 0) -1 else key.indexOf('}', open + 1)
        val hashed = if (close > open + 1) key.substring(open + 1, close) else key
        var crc = 0
        for (byte in hashed.toByteArray(Charsets.UTF_8)) {
            crc = crc xor ((byte.toInt() and 0xFF) shl 8)
            repeat(8) { crc = (if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1) and 0xFFFF }
        }
        return crc % 16384
    }

    /** [sameSlotKey] of [key], checked: it starts with [key], so an ACL on its prefix covers it, differs and shares its slot. */
    private fun auxiliaryOf(key: String): String {
        val auxiliary = checkNotNull(sameSlotKey(key)) { "no auxiliary key for $key" }
        assertTrue(auxiliary.startsWith(key), "$auxiliary does not start with $key")
        assertNotEquals(key, auxiliary, "the auxiliary key is another key")
        assertEquals(slotOf(key), slotOf(auxiliary), "slot of $auxiliary and of $key")
        return auxiliary
    }

    @Test
    fun `the auxiliary key of a key without braces tags it with the whole key`() {
        // Known values, so that the slot computation of this test is checked too.
        assertEquals(12739, slotOf("123456789"))
        assertEquals(12182, slotOf("foo"))
        for (key in listOf("app:users:1", "k", "app:users:a b", "app:users:ñandú-€-𝄞", "app:users:*?[x]\\")) {
            assertEquals("$key{$key}", auxiliaryOf(key))
        }
    }

    @Test
    fun `the auxiliary key of a key with a hash tag adds a suffix without braces`() {
        val keys =
            listOf(
                "app:users:{42}",
                "app:{tenant}:users:1",
                "{a}",
                "a{b}c{d}e",
                "a{{b}}",
                "a}b{c}",
                "a{b}{}",
                "a{b}{",
                "{ñ}:€",
            )
        for (key in keys) {
            val suffix = auxiliaryOf(key).removePrefix(key)
            assertFalse('{' in suffix || '}' in suffix, "the suffix of $key is plain: $suffix")
        }
    }

    @Test
    fun `a key with a brace and no hash tag has no auxiliary key`() {
        val keys =
            listOf("a{b", "a}b", "{", "}", "{}", "a{}b", "a{}{b}", "{}{a}", "}{", "a}b{c", "app:users:{", "app:users:}", "ñ{€")
        for (key in keys) assertNull(sameSlotKey(key), key)
    }

    @Test
    fun `every short key with braces either has an auxiliary key in its slot or has no hash tag`() {
        val alphabet = listOf("a", "b", "{", "}", "é")
        var keys = listOf("")
        repeat(5) {
            keys = keys.flatMap { key -> alphabet.map { key + it } }
            for (key in keys) {
                val open = key.indexOf('{')
                val tagged = open >= 0 && key.indexOf('}', open + 1) > open + 1
                val braces = '{' in key || '}' in key
                if (braces && !tagged) assertNull(sameSlotKey(key), key) else auxiliaryOf(key)
            }
        }
    }

    private companion object {
        const val PROBE_TIMEOUT = 1_000L
        const val KEY = "app:users:1"
        const val DOWN_KEY = "app:users:2"
    }
}
