// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.DefaultSmartCachesAsync
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CompletableFuture
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes

/**
 * What `write` throws when the deletion of one key is refused and that of another fails with something that is not a
 * refusal (PLAN §3.1). With a completed block, the first such failure, with the others suppressed. With a failed or
 * cancelled block, its own error, as before.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Timeout(120)
internal class WriteRefusedFailureTest {
    /** No constructor that coroutines could copy it with, so the caller gets this very instance. */
    private class OrderError(
        val id: Int,
    ) : Error("order $id")

    private class DropFailure(
        val id: Int,
    ) : RuntimeException("drop $id")

    /** How the `DEL` of one key ends: refused, or with the [Error] of that number (the same number, the same one). */
    internal data class Failing(
        val error: Int?,
    )

    internal data class Case(
        val mode: RefusedMode,
        val keys: List<Failing>,
    ) {
        override fun toString() = "$mode ${keys.map { it.error?.let { id -> "error$id" } ?: "refused" }}"
    }

    private fun TestScope.instance(
        mode: RefusedMode,
        l2: InMemoryL2Store,
        checkpoints: Checkpoints = Checkpoints.NONE,
    ): SmartCaches =
        if (mode == RefusedMode.TIERED) {
            tieredCaches(l2, InMemoryBusHub().bus(), checkpoints = checkpoints)
        } else {
            remoteCaches(l2, checkpoints = checkpoints)
        }

    private fun SmartCaches.strings() = cache<String, String>("c", source = { "source" }) { ttl = 10.minutes }

    /** A store whose `DEL` of the key `kN` ends as `keys[N - 1]` says, and the errors it throws, by number. */
    private fun failing(keys: List<Failing>): Pair<InMemoryL2Store, Map<Int, OrderError>> {
        val errors = keys.mapNotNull { it.error }.distinct().associateWith(::OrderError)
        val l2 = InMemoryL2Store()
        l2.hook = { op, key ->
            if (op == L2Op.DELETE) {
                val failing = keys[key.substringAfterLast(":k").toInt() - 1]
                throw failing.error?.let(errors::getValue) ?: InMemoryL2Store.rejected()
            }
        }
        return l2 to errors
    }

    private suspend fun <R> SmartCache<String, String>.writeKeys(
        count: Int,
        block: suspend () -> R,
    ): R = write("k1", *(2..count).map { "k$it" }.toTypedArray(), block = block)

    /** [root] and all that is suppressed in it, at any depth; fails if one appears twice, which covers a cycle. */
    private fun suppressedTree(root: Throwable): List<Throwable> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        val found = mutableListOf<Throwable>()

        fun visit(failure: Throwable) {
            assertTrue(seen.add(failure), "$failure appears twice or in a cycle, under $root")
            found += failure
            failure.suppressed.forEach(::visit)
        }
        visit(root)
        return found
    }

    private fun describe(failure: Throwable): String = "${failure.javaClass.simpleName}: ${failure.message}"

    /** [failure] with the shape of its suppressed ones. */
    private fun nested(failure: Throwable): String =
        describe(failure) + failure.suppressed.joinToString(prefix = "[", postfix = "]") { nested(it) }

    private fun expected(failing: Failing): String = failing.error?.let { "OrderError: order $it" } ?: REFUSED

    /** With a completed block: the first `Error` of [case], with every other failure once, directly suppressed. */
    private fun assertThrownError(
        case: Case,
        errors: Map<Int, OrderError>,
        thrown: Throwable?,
    ) {
        val first = case.keys.first { it.error != null }.error!!
        assertSame(errors.getValue(first), thrown, "$case threw $thrown")
        val others = case.keys.filter { it.error == null }.map(::expected) + errors.values.filter { it !== thrown }.map(::describe)
        assertEquals(others.sorted(), thrown!!.suppressed.map(::describe).sorted(), "$case")
        assertEquals(1 + others.size, suppressedTree(thrown).size, "$case: ${nested(thrown)}")
    }

    @ParameterizedTest
    @MethodSource("refusedBeforeAnError")
    internal fun `with a completed block an Error of a later key is thrown, not lost behind a refusal`(case: Case) =
        runTest {
            val (l2, errors) = failing(case.keys)
            instance(case.mode, l2).use { caches ->
                val thrown = runCatching { caches.strings().writeKeys(case.keys.size) { "result" } }.exceptionOrNull()

                assertThrownError(case, errors, thrown)
            }
        }

    @ParameterizedTest
    @MethodSource("errorFirst")
    internal fun `with a completed block the first Error is thrown with the other failures suppressed`(case: Case) =
        runTest {
            val (l2, errors) = failing(case.keys)
            instance(case.mode, l2).use { caches ->
                val thrown = runCatching { caches.strings().writeKeys(case.keys.size) { "result" } }.exceptionOrNull()

                assertThrownError(case, errors, thrown)
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `with a completed block a failure that is not an Error nor a refusal is thrown too`(mode: RefusedMode) =
        runTest {
            val l2 = InMemoryL2Store().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }
            val drop = DropFailure(1)
            val checkpoints = Checkpoints(beforeInvalidate = { if (it == "k2") throw drop })
            instance(mode, l2, checkpoints).use { caches ->
                val thrown = runCatching { caches.strings().writeKeys(2) { "result" } }.exceptionOrNull()

                assertSame(drop, thrown, "threw $thrown")
                assertEquals(listOf(REFUSED), thrown!!.suppressed.map(::describe))
                assertEquals(2, suppressedTree(thrown).size, nested(thrown))
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the Java future of writeAll fails with the Error of a later key`(mode: RefusedMode) =
        runTest {
            val (l2, errors) = failing(listOf(Failing(null), Failing(1)))
            DefaultSmartCachesAsync(instance(mode, l2), StandardTestDispatcher(testScheduler)).use { facade ->
                val cache =
                    facade.cache(
                        "c",
                        String::class.java,
                        String::class.java,
                        { CompletableFuture.completedFuture("source") },
                        CacheOptions.ttl(Duration.ofMinutes(10)),
                    )
                val future = cache.writeAll(listOf("k1", "k2")) { CompletableFuture.completedFuture("result") }
                runCurrent()

                val cause = runCatching { future.join() }.exceptionOrNull()?.cause

                assertSame(errors.getValue(1), cause, "threw $cause")
                assertEquals(listOf(REFUSED), cause!!.suppressed.map(::describe))
            }
        }

    /** The error of the block has one suppressed failure, that of the first key, with the others under it. */
    private fun assertKeptAsBefore(
        case: Case,
        block: Throwable,
    ) {
        val rest = case.keys.drop(1).joinToString(prefix = "[", postfix = "]") { "${expected(it)}[]" }
        assertEquals(listOf("${expected(case.keys.first())}$rest"), block.suppressed.map(::nested), "$case")
    }

    @ParameterizedTest
    @MethodSource("failedBlockCases")
    internal fun `a block that fails or is cancelled keeps its error and the same suppressed failures`(case: Case) =
        runTest {
            for (block in listOf(UnsupportedOperationException("block"), CancellationException("block"))) {
                val (l2, _) = failing(case.keys)
                instance(case.mode, l2).use { caches ->
                    val thrown = runCatching { caches.strings().writeKeys(case.keys.size) { throw block } }.exceptionOrNull()

                    assertEquals(block.javaClass, thrown?.javaClass, "$case threw $thrown")
                    assertKeptAsBefore(case, block)
                }
            }
        }

    @ParameterizedTest
    @MethodSource("failedBlockCases")
    internal fun `a caller cancelled while its block runs keeps the same suppressed failures`(case: Case) =
        runTest {
            val (l2, _) = failing(case.keys)
            instance(case.mode, l2).use { caches ->
                val cache = caches.strings()
                var cancellation: CancellationException? = null
                var returned = false
                val caller =
                    launch {
                        cache.writeKeys(case.keys.size) {
                            try {
                                awaitCancellation()
                            } catch (cancelled: CancellationException) {
                                cancellation = cancelled
                                throw cancelled
                            }
                        }
                        returned = true
                    }
                runCurrent()

                caller.cancelAndJoin()

                assertTrue(!returned)
                assertKeptAsBefore(case, cancellation!!)
            }
        }

    internal companion object {
        private val MODES = listOf(RefusedMode.REMOTE, RefusedMode.TIERED)
        private const val REFUSED = "SmartCacheException: Deleting the value from Valkey failed: RequestException"
        private val R = Failing(null)
        private val E1 = Failing(1)
        private val E2 = Failing(2)

        private fun cases(vararg keys: List<Failing>): List<Case> = MODES.flatMap { mode -> keys.map { Case(mode, it) } }

        @JvmStatic
        fun refusedBeforeAnError(): List<Case> = cases(listOf(R, E1), listOf(R, R, E1), listOf(R, E1, E2), listOf(R, E1, E1))

        @JvmStatic
        fun errorFirst(): List<Case> = cases(listOf(E1), listOf(E1, R), listOf(E1, E2), listOf(E1, R, E2), listOf(E1, E1))

        @JvmStatic
        fun failedBlockCases(): List<Case> = cases(listOf(R), listOf(E1), listOf(R, E1), listOf(E1, R), listOf(R, R), listOf(R, E1, E2))
    }
}
