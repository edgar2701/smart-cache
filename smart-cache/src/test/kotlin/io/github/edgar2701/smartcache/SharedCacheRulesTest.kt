// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Task 12.3.1: rules that the cache of `local` and the one of `remote` and `tiered` share and that no other test fixes
 * for one of them: the messages of their errors, what a closed instance does with a key, and which failure of `write`
 * carries which.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedCacheRulesTest {
    private enum class Kind { LOCAL, REMOTE }

    private fun TestScope.open(
        kind: Kind,
        checkpoints: Checkpoints = Checkpoints.NONE,
    ): SmartCaches =
        when (kind) {
            Kind.LOCAL -> localCaches(checkpoints)
            Kind.REMOTE -> remoteCaches(InMemoryL2Store(), checkpoints = checkpoints)
        }

    private fun SmartCaches.strings(source: suspend (Long) -> String? = { "v" }): SmartCache<Long, String> =
        cache("users", source = source) {
            ttl = 10.minutes
            loadTimeout = 5.seconds
        }

    @Test
    fun `the error of a load that times out says so`() {
        for (kind in Kind.entries) {
            runTest {
                open(kind).use { caches ->
                    val users = caches.strings { awaitCancellation() }

                    val waiter = async { runCatching { users.get(1) }.exceptionOrNull() }
                    runCurrent()
                    advanceTimeBy(5.seconds)
                    runCurrent()

                    val error = waiter.await()
                    assertTrue(error is LoadTimeoutException, "$kind: $error")
                    assertEquals("The load did not finish within loadTimeout", error?.message, "$kind")
                }
            }
        }
    }

    @Test
    fun `a CancellationException of the source reaches a remote waiter wrapped, with its own message`() =
        runTest {
            open(Kind.REMOTE).use { caches ->
                val cancellation = CancellationException("of the source")
                val users = caches.strings { throw cancellation }

                val error = runCatching { users.get(1) }.exceptionOrNull()

                assertEquals(SmartCacheException::class.java, error?.javaClass, "$error")
                assertEquals("The source of truth threw a CancellationException while the load was active", error?.message)
                assertSame(cancellation, error?.cause)
            }
        }

    @Test
    fun `after close every operation says that SmartCaches is closed, without calling the key function`() {
        for (kind in Kind.entries) {
            runTest {
                val caches = open(kind)
                var keys = 0
                val users =
                    caches.cache<Long, String>("users", key = { "$it".also { keys++ } }, source = { "v" }) { ttl = 1.minutes }
                caches.close()

                val errors =
                    listOf(
                        runCatching { users.get(1) }.exceptionOrNull(),
                        runCatching { users.put(1, "x") }.exceptionOrNull(),
                        runCatching { users.invalidate(1) }.exceptionOrNull(),
                        runCatching { users.write(1) { } }.exceptionOrNull(),
                    )

                for (error in errors) {
                    assertEquals(IllegalStateException::class.java, error?.javaClass, "$kind: $error")
                    assertEquals("SmartCaches is closed", error?.message, "$kind")
                }
                assertEquals(0, keys, "$kind: the key function ran")
            }
        }
    }

    @Test
    fun `a waiter of a load cancelled by close is told that SmartCaches is closed`() {
        for (kind in Kind.entries) {
            runTest {
                val caches = open(kind)
                val users = caches.strings { awaitCancellation() }
                val waiter = async { runCatching { users.get(1) }.exceptionOrNull() }
                runCurrent()

                caches.close()
                runCurrent()

                val error = waiter.await()
                assertEquals(IllegalStateException::class.java, error?.javaClass, "$kind: $error")
                assertEquals("SmartCaches is closed", error?.message, "$kind")
            }
        }
    }

    @Test
    fun `a remote cache rejects an empty key in every operation, without calling the source`() =
        runTest {
            val l2 = InMemoryL2Store()
            remoteCaches(l2).use { caches ->
                var calls = 0
                val users =
                    caches.cache<String, String>("users", source = { "v".also { calls++ } }) { ttl = 1.minutes }
                var ran = false

                val errors =
                    listOf(
                        runCatching { users.get("") }.exceptionOrNull(),
                        runCatching { users.put("", "v") }.exceptionOrNull(),
                        runCatching { users.invalidate("") }.exceptionOrNull(),
                        runCatching { users.write("") { ran = true } }.exceptionOrNull(),
                    )

                for (error in errors) {
                    assertEquals(IllegalArgumentException::class.java, error?.javaClass, "$error")
                    assertEquals("A key cannot be converted to an empty text", error?.message)
                }
                assertEquals(0, calls)
                assertEquals(false, ran)
                assertEquals(emptyList<String>(), l2.events.toList())
            }
        }

    @Test
    fun `write throws the failure of the first key, with that of the next one suppressed`() {
        for (kind in Kind.entries) {
            runTest {
                val failures = mapOf("1" to IllegalArgumentException("first"), "2" to IllegalArgumentException("second"))
                open(kind, Checkpoints(beforeInvalidate = { key -> throw failures.getValue(key) })).use { caches ->
                    val users = caches.strings()

                    val error = runCatching { users.write(1, 2) { "saved" } }.exceptionOrNull()

                    assertSame(failures.getValue("1"), error, "$kind")
                    assertEquals(listOf<Throwable>(failures.getValue("2")), error?.suppressed?.toList(), "$kind")
                }
            }
        }
    }

    @Test
    fun `write does not suppress a failure in itself when two keys fail with the same one`() {
        for (kind in Kind.entries) {
            runTest {
                val failure = IllegalArgumentException("both")
                open(kind, Checkpoints(beforeInvalidate = { throw failure })).use { caches ->
                    val users = caches.strings()

                    val error = runCatching { users.write(1, 2) { "saved" } }.exceptionOrNull()

                    assertSame(failure, error, "$kind")
                    assertEquals(emptyList<Throwable>(), failure.suppressed.toList(), "$kind")
                }
            }
        }
    }

    @Test
    fun `write does not suppress a failure in itself when the block and the invalidation fail with the same one`() {
        for (kind in Kind.entries) {
            runTest {
                val failure = IllegalArgumentException("both")
                open(kind, Checkpoints(beforeInvalidate = { throw failure })).use { caches ->
                    val users = caches.strings()

                    val error = runCatching { users.write(1) { throw failure } }.exceptionOrNull()

                    assertSame(failure, error, "$kind")
                    assertEquals(emptyList<Throwable>(), failure.suppressed.toList(), "$kind")
                }
            }
        }
    }
}
