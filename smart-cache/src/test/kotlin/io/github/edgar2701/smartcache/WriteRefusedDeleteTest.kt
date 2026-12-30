// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.DefaultSmartCachesAsync
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.time.Duration
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * `write` and `writeAll` of `remote` and `tiered` return the result of a completed block when Valkey refuses to delete a
 * key; `put` and `invalidate` still throw (PLAN §3.1).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Timeout(120)
internal class WriteRefusedDeleteTest {
    private val store = InMemoryL2Store().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }

    private fun TestScope.modes(l2: InMemoryL2Store = store): List<SmartCaches> =
        listOf(remoteCaches(l2), tieredCaches(l2, InMemoryBusHub().bus()))

    private fun SmartCaches.strings(name: String = "c") = cache<String, String>(name, source = { "source" }) { ttl = 10.minutes }

    /** A store that refuses the `DEL` of the keys of Valkey that [refused] matches. */
    private fun refusing(refused: (String) -> Boolean) =
        InMemoryL2Store().apply {
            hook = { op, key -> if (op == L2Op.DELETE && refused(key)) throw InMemoryL2Store.rejected() }
        }

    @Test
    fun `a refused delete after a completed block, with one key, returns the result`() =
        runTest {
            for (caches in modes()) {
                caches.use {
                    var runs = 0
                    val result = it.strings().write(KEY) { RESULT.also { runs++ } }

                    assertEquals(RESULT, result)
                    assertEquals(1, runs)
                }
            }
        }

    @Test
    fun `refused deletes after a completed block, with several keys, all or only some, return the result`() =
        runTest {
            val keys = listOf(KEY, OTHER_KEY, THIRD_KEY)
            val refusedSets = listOf(keys, listOf(KEY), listOf(OTHER_KEY), listOf(THIRD_KEY), listOf(OTHER_KEY, THIRD_KEY))
            for (refused in refusedSets) {
                val l2 = refusing { key -> refused.any(key::endsWith) }
                for (caches in modes(l2)) {
                    caches.use {
                        var runs = 0
                        val from = l2.events.size
                        val result = it.strings().write(KEY, OTHER_KEY, THIRD_KEY) { RESULT.also { runs++ } }

                        assertEquals(RESULT, result, "refused: $refused")
                        assertEquals(1, runs)
                        assertEquals(
                            keys.map { key -> "DEL app:c:$key" },
                            l2.events.drop(from).filter { event -> event.startsWith("DEL") },
                            "every key was ordered",
                        )
                    }
                }
            }
        }

    @Test
    fun `a null result of a completed block is returned`() =
        runTest {
            for (caches in modes()) {
                caches.use {
                    var runs = 0
                    val cache = it.strings()
                    val one = cache.write(KEY) { null.also { runs++ } }
                    val several = cache.write(KEY, OTHER_KEY) { null.also { runs++ } }

                    assertNull(one)
                    assertNull(several)
                    assertEquals(2, runs)
                }
            }
        }

    @Test
    fun `a nested write on another cache that Valkey refuses does not cut the outer block`() =
        runTest {
            val refusals = listOf<(String) -> Boolean>({ ":inner:" in it }, { true })
            for (refused in refusals) {
                val l2 = refusing(refused)
                for (caches in modes(l2)) {
                    caches.use {
                        val outer = it.strings("outer")
                        val inner = it.strings("inner")
                        var finished = false
                        val from = l2.events.size

                        val result =
                            outer.write(KEY) {
                                val nested = inner.write(OTHER_KEY) { "inner-result" }
                                finished = true
                                "$nested and $RESULT"
                            }

                        assertEquals("inner-result and $RESULT", result)
                        assertTrue(finished)
                        assertEquals(
                            listOf("DEL app:inner:$OTHER_KEY", "DEL app:outer:$KEY"),
                            l2.events.drop(from).filter { event -> event.startsWith("DEL") },
                        )
                    }
                }
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the refusal is reported when write returns normally`(mode: RefusedMode) =
        runTest {
            EventsScene(this, mode).use { scene ->
                scene.env.refusals = 1

                val result = scene.users.write(1) { RESULT }
                step(1.seconds)

                assertEquals(RESULT, result)
                assertEquals(listOf(Changes(refused = 1, waiting = 1, reason = REFUSAL)), scene.events)
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `with the limit of tracked keys full, a refused write returns the result`(mode: RefusedMode) =
        runTest {
            EventsScene(this, mode, wrapStore = ::FillerStore, wrapBus = ::FillerBus).use { scene ->
                scene.fill()
                step(1.seconds)
                scene.newEvents()
                scene.env.refusals = Int.MAX_VALUE

                val one = scene.users.write(1) { RESULT }
                val several = scene.users.write(2, 3) { RESULT }
                step(2.seconds)

                assertEquals(RESULT, one)
                assertEquals(RESULT, several)
                val counted = total(scene.newEvents())
                assertEquals(3L to 3L, counted.refused to counted.untracked, "$counted")
            }
        }

    @Test
    fun `a block that fails or is cancelled keeps its own error, with the refusal suppressed`() =
        runTest {
            for (caches in modes()) {
                caches.use {
                    val cache = it.strings()
                    for (thrown in listOf(IllegalStateException("block"), CancellationException("block"))) {
                        val error = runCatching { cache.write(KEY) { throw thrown } }.exceptionOrNull()

                        assertSame(thrown.javaClass, error?.javaClass)
                        assertEquals(listOf(SmartCacheException::class.java), thrown.suppressed.map { s -> s.javaClass })
                    }
                }
            }
        }

    @Test
    fun `put and invalidate throw a plain SmartCacheException`() =
        runTest {
            store.failAll(L2Op.SET, InMemoryL2Store.rejected())
            for (caches in modes()) {
                caches.use {
                    val invalidated = runCatching { it.strings().invalidate(KEY) }.exceptionOrNull()
                    val put = runCatching { it.strings("d").put(KEY, RESULT) }.exceptionOrNull()

                    assertEquals(SmartCacheException::class.java, invalidated?.javaClass)
                    assertEquals(SmartCacheException::class.java, put?.javaClass)
                }
            }
        }

    @Test
    fun `a delete with no answer is not a failure of write`() =
        runTest {
            store.failAll(L2Op.DELETE)
            for (caches in modes()) {
                caches.use { assertEquals(RESULT, it.strings().write(KEY) { RESULT }) }
            }
        }

    @Test
    fun `the Java futures of write and writeAll complete with the result of the block, also null`() =
        runTest {
            for (instance in modes()) {
                DefaultSmartCachesAsync(instance, StandardTestDispatcher(testScheduler)).use { facade ->
                    val cache =
                        facade.cache(
                            "c",
                            String::class.java,
                            String::class.java,
                            { CompletableFuture.completedFuture("source") },
                            CacheOptions.ttl(Duration.ofMinutes(10)),
                        )
                    var runs = 0
                    val block = { CompletableFuture.completedFuture(RESULT).also { runs++ } }
                    val nothing = { CompletableFuture.completedFuture<String?>(null).also { runs++ } }
                    val keys = listOf(KEY, OTHER_KEY)
                    val results = listOf(cache.write(KEY, block), cache.writeAll(keys, block))
                    val nulls = listOf(cache.write(KEY, nothing), cache.writeAll(keys, nothing))
                    runCurrent()

                    for (future in results) assertEquals(RESULT, future.join())
                    for (future in nulls) assertNull(future.join())
                    assertEquals(4, runs)
                }
            }
        }

    private companion object {
        const val KEY = "key-4711"
        const val OTHER_KEY = "key-4712"
        const val THIRD_KEY = "key-4713"
        const val RESULT = "result-4711"
    }
}
