// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.DefaultSmartCachesAsync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/** A future of `invalidate` or `put` cancelled at once still orders its change (PLAN §3.2). */
@OptIn(ExperimentalCoroutinesApi::class)
class FacadeCancelBeforeStartTest {
    private val options = CacheOptions.ttl(Duration.ofMinutes(10))

    /** Runs [block] while every thread of `Dispatchers.Default` is busy: nothing dispatched in it starts before it ends. */
    private fun withDefaultDispatcherBusy(block: () -> Unit) {
        // The parallelism of Dispatchers.Default.
        val threads = maxOf(2, Runtime.getRuntime().availableProcessors())
        val busy = CountDownLatch(threads)
        val release = CountDownLatch(1)
        try {
            repeat(threads) {
                Dispatchers.Default.asExecutor().execute {
                    busy.countDown()
                    release.await()
                }
            }
            assertTrue(busy.await(GUARD_SECONDS, TimeUnit.SECONDS), "every thread is busy")
            block()
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `an invalidate cancelled before it starts still deletes from Valkey`() {
        val store = InMemoryL2Store()
        val deleted = CountDownLatch(1)
        JavaFixtures.countDownOnDelete(store, deleted)
        JavaFixtures.remote(store).use { caches ->
            val cache =
                caches.cache("c", String::class.java, String::class.java, { CompletableFuture.completedFuture("v") }, options)
            withDefaultDispatcherBusy { assertTrue(cache.invalidate("k").cancel(true)) }
            assertTrue(deleted.await(GUARD_SECONDS, TimeUnit.SECONDS), "the DEL was ordered")
        }
    }

    /** The Java view of these caches, on the scheduler of `runTest`: nothing starts until the test says so. */
    private fun TestScope.facade(caches: SmartCaches) = DefaultSmartCachesAsync(caches, StandardTestDispatcher(testScheduler))

    private fun DefaultSmartCachesAsync.stringCache(cacheOptions: CacheOptions = options) =
        cache("c", String::class.java, String::class.java, { CompletableFuture.completedFuture("source") }, cacheOptions)

    private fun <T> CompletableFuture<T>.cancelAtOnce() {
        assertTrue(cancel(true))
        assertTrue(isCancelled, "the caller sees the cancellation")
    }

    private fun TestScope.valueOf(cache: SmartCacheAsync<String, String>): String? {
        val future = cache.get("k")
        runCurrent()
        assertTrue(future.isDone)
        return future.getNow(null)
    }

    @Test
    fun `local - invalidate and put cancelled before they start are applied`() =
        runTest {
            facade(localCaches()).use { caches ->
                val cache = caches.stringCache()

                cache.put("k", "put").cancelAtOnce()
                runCurrent()
                assertEquals("put", valueOf(cache))

                cache.invalidate("k").cancelAtOnce()
                runCurrent()
                assertEquals("source", valueOf(cache))
            }
        }

    @Test
    fun `remote - invalidate and put cancelled before they start reach Valkey`() =
        runTest {
            val store = InMemoryL2Store()
            facade(remoteCaches(store)).use { caches ->
                val cache = caches.stringCache()

                cache.put("k", "put").cancelAtOnce()
                runCurrent()
                assertEquals("put", store.peek("app:c:k")?.decodeToString())

                cache.invalidate("k").cancelAtOnce()
                runCurrent()
                assertNull(store.peek("app:c:k"))
            }
        }

    @Test
    fun `tiered - invalidate and put cancelled before they start reach Valkey and are published`() =
        runTest {
            val store = InMemoryL2Store()
            val hub = InMemoryBusHub()
            facade(tieredCaches(store, hub.bus())).use { caches ->
                val cache = caches.stringCache()

                cache.put("k", "put").cancelAtOnce()
                runCurrent()
                assertEquals("put", store.peek("app:c:k")?.decodeToString())
                assertEquals(1, hub.published.size)

                cache.invalidate("k").cancelAtOnce()
                runCurrent()
                assertNull(store.peek("app:c:k"))
                assertEquals(2, hub.published.size)
            }
        }

    @Test
    fun `remote in outage - invalidate and put cancelled before they start are noted as pending`() =
        runTest { cancelledDuringOutage { store -> remoteCaches(store, startDown = "TimeoutException") } }

    @Test
    fun `tiered in outage - invalidate and put cancelled before they start are noted as pending`() =
        runTest { cancelledDuringOutage { store -> tieredCaches(store, InMemoryBusHub().bus(), startDown = "TimeoutException") } }

    /** Only `runCurrent`: the probe, 5 s later, would end the outage. */
    private fun TestScope.cancelledDuringOutage(create: (InMemoryL2Store) -> SmartCaches) {
        val store = InMemoryL2Store()
        val instance = create(store)
        facade(instance).use { caches ->
            val cache = caches.stringCache(options.withOutageTtl(Duration.ofMinutes(1)))

            cache.put("k", "put").cancelAtOnce()
            runCurrent()
            assertEquals(1, instance.pendingCount())
            assertEquals("put", valueOf(cache), "kept in memory for outageTtl")

            cache.invalidate("other").cancelAtOnce()
            cache.invalidate("k").cancelAtOnce()
            runCurrent()
            assertEquals(2, instance.pendingCount())
            assertEquals("source", valueOf(cache))
        }
    }

    @Test
    fun `a refused invalidate cancelled before it starts logs one warning`() =
        runTest { refusedAfterCancel(L2Op.DELETE) { it.invalidate(SECRET_KEY) } }

    @Test
    fun `a refused put cancelled before it starts logs one warning`() =
        runTest { refusedAfterCancel(L2Op.SET) { it.put(SECRET_KEY, SECRET_VALUE) } }

    /** The store refuses at once: the order is over before anyone awaits it. */
    private fun TestScope.refusedAfterCancel(
        op: L2Op,
        order: (SmartCacheAsync<String, String>) -> CompletableFuture<Void?>,
    ) {
        val store = InMemoryL2Store()
        store.failAll(op, InMemoryL2Store.rejected())
        val logger = CapturingLogger()
        facade(remoteCaches(store, logger = logger)).use { caches ->
            val cache = caches.stringCache()

            // While the caller waits, the failure is its own and is not logged: the only line is the one of the key left
            // undeleted, whose deletion is retried (task 10.4.1).
            val awaited = order(cache)
            runCurrent()
            assertTrue(awaited.isCompletedExceptionally)
            val retried = logger.messages.single()
            assertTrue(retried.startsWith("WARNING ") && "RequestException" in retried, retried)

            order(cache).cancelAtOnce()
            runCurrent()

            assertEquals(2, logger.messages.size, logger.text())
            val warning = logger.messages.last()
            assertTrue("had stopped waiting" in warning, warning)
            assertTrue(warning.startsWith("WARNING "), warning)
            assertTrue("RequestException" in warning, warning)
            assertFalse(SECRET_KEY in logger.text() || SECRET_VALUE in logger.text(), warning)
        }
    }

    @Test
    fun `a write cancelled before it starts never calls its block`() =
        runTest {
            val store = InMemoryL2Store()
            facade(remoteCaches(store)).use { caches ->
                val cache = caches.stringCache()
                var calls = 0
                val block =
                    Supplier {
                        calls++
                        CompletableFuture.completedFuture("saved")
                    }

                cache.write("k", block).cancelAtOnce()
                cache.writeAll(listOf("k"), block).cancelAtOnce()
                runCurrent()

                assertEquals(0, calls)
                assertEquals(emptyList<String>(), store.events.toList())
            }
        }

    private companion object {
        const val SECRET_KEY = "key-4711"
        const val SECRET_VALUE = "value-4711"

        const val GUARD_SECONDS = 10L
    }
}
