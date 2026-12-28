// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import glide.api.models.exceptions.RequestException
import io.github.edgar2701.smartcache.internal.classifyGlideError
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Task 10.5, point 2 (§3.2): a notice that gets no answer while the instance is in normal mode enters outage mode and
 * leaves its key pending. A refused notice is only logged (§3.1).
 */
class UnansweredNoticeTest {
    internal enum class Notified { INVALIDATE, PUT, WRITE }

    private class Env(
        scope: TestScope,
    ) {
        val l2 = InMemoryL2Store()
        val hub = InMemoryBusHub(l2.events)
        val logger = CapturingLogger()
        val caches = scope.tieredCaches(l2, hub.bus(), logger = logger)
        val users =
            caches.cache<Long, UserDto>("users", source = CountingSource()::invoke) {
                ttl = 10.minutes
            }

        suspend fun change(change: Notified) {
            when (change) {
                Notified.INVALIDATE -> users.invalidate(1)
                Notified.PUT -> users.put(1, UserDto("1", "VALUE-SECRET"))
                Notified.WRITE -> users.write(1) {}
            }
        }

        /** Neither a key, nor a value (of the `put` or of the source), nor the text of a notice. */
        fun assertNoSecretLogged() {
            for (secret in listOf("app:users", "VALUE-SECRET", "name-1", "\nusers\n")) {
                assertFalse(logger.text().contains(secret), "'$secret' in the log: ${logger.text()}")
            }
        }

        val warnings: List<String> get() = logger.messages.filter { it.startsWith("WARNING") }
    }

    private suspend fun TestScope.entersOutageAndPends(
        env: Env,
        change: Notified,
        failure: Throwable,
    ) {
        env.users.get(1)
        env.hub.publishFailure = failure

        env.change(change)

        assertTrue(env.caches.isInOutage(), "a notice without an answer did not enter outage mode: ${env.warnings}")
        assertEquals(1, env.caches.pendingCount(), "its key is pending")
        assertEquals(1, env.warnings.size, "only the line of the outage mode: ${env.warnings}")
        env.assertNoSecretLogged()

        env.hub.publishFailure = null
        val from = env.l2.events.size
        advanceTimeBy(5.seconds)
        runCurrent()

        assertFalse(env.caches.isInOutage())
        assertEquals(0, env.caches.pendingCount())
        val recovery = env.l2.events.drop(from)
        assertTrue("DEL app:users:1" in recovery && "PUBLISH app:inv" in recovery, "the notice goes out again: $recovery")
        env.assertNoSecretLogged()
    }

    @ParameterizedTest
    @EnumSource(Notified::class)
    internal fun `a notice that gets no answer enters outage mode and leaves its key pending`(change: Notified) =
        runTest {
            val env = Env(this)
            env.caches.use { entersOutageAndPends(env, change, InMemoryL2Store.unavailable()) }
        }

    @Test
    fun `a RequestException that the cluster classifies as no answer is treated the same`() =
        runTest {
            val env = Env(this)
            val failure = classifyGlideError(RequestException("x"), cluster = true) { false }
            env.caches.use { entersOutageAndPends(env, Notified.INVALIDATE, failure) }
        }

    @ParameterizedTest
    @EnumSource(Notified::class)
    internal fun `a refused notice is logged, the operation succeeds and the instance stays in normal mode`(change: Notified) =
        runTest {
            val env = Env(this)
            env.caches.use {
                env.hub.publishFailure = InMemoryL2Store.rejected()

                env.change(change)

                assertFalse(env.caches.isInOutage())
                assertEquals(0, env.caches.pendingCount())
                assertEquals(1, env.warnings.size, env.warnings.toString())
                assertTrue("RequestException" in env.warnings.single(), env.warnings.single())
            }
        }
}
