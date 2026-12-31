// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.CapturingLogger
import io.github.edgar2701.smartcache.InMemoryL2Store
import io.github.edgar2701.smartcache.RecordingListener
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.startedCall
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The rules of [OutageMode] on their own, and the recovery of a cluster client that cannot connect. */
class OutageModeTest {
    @Test
    fun `notePending refuses once the recovery switched to normal mode, and keeps nothing`() =
        runTest {
            val l2 = InMemoryL2Store()
            val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
            val mode =
                OutageMode(scope, l2, null, "app:", { cache, key -> "$cache\n$key" }, { emptyList() }, Checkpoints.NONE, CapturingLogger())

            assertFalse(mode.notePending("users", "0"), "not down yet: nothing is noted")
            mode.enter("TimeoutException")
            assertTrue(mode.notePending("users", "1"))
            advanceTimeBy(5.seconds)
            runCurrent()

            assertFalse(mode.isDown)
            assertTrue(l2.events.contains("DEL app:users:1"), l2.events.toString())
            assertFalse(mode.notePending("users", "2"), "back in normal mode: the caller must go to Valkey")
            assertEquals(0, mode.pendingCount)
            scope.cancel()
        }

    /** Not an `OutOfMemoryError`: one that escapes ends the test JVM instead of failing its test. */
    private class NoThread : Error("SECRET-DISPATCH")

    @Test
    fun `the start of an outage is reported also when the probe cannot be launched, which still throws`() =
        runTest {
            val listener = RecordingListener()
            val events = EventDelivery(listener, StandardTestDispatcher(testScheduler), CapturingLogger())
            val noThreads =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ): Unit = throw NoThread()
                }
            val scope = CoroutineScope(SupervisorJob() + noThreads + CoroutineExceptionHandler { _, _ -> })
            val mode =
                OutageMode(
                    scope,
                    InMemoryL2Store(),
                    null,
                    "app:",
                    { cache, key -> "$cache\n$key" },
                    { emptyList() },
                    Checkpoints.NONE,
                    CapturingLogger(),
                    events = events,
                )

            val thrown = runCatching { mode.enter("TimeoutException") }.exceptionOrNull()
            runCurrent()

            assertTrue(thrown is NoThread, "the exception goes on as today: $thrown")
            assertTrue(mode.isDown)
            assertEquals(listOf(startedCall("TimeoutException")), listener.calls)
            events.close(Duration.ZERO)
            scope.cancel()
        }

    @Test
    fun `on recovery a cluster client that cannot connect while a seed answers keeps its refusal`() =
        runTest {
            val seeds =
                SeedCheck({ listOf(InetSocketAddress.createUnresolved("seed", 1)) }, { true }, StandardTestDispatcher(testScheduler))
            val connection =
                GlideConnection(ValkeyConfig.host("seed").withCluster(true), null, seeds, null) {
                    throw L2StoreException("ClosingException", unavailable = false)
                }

            val thrown = runCatching { connection.ensureClient() }.exceptionOrNull()

            assertTrue(thrown is L2StoreException && !thrown.unavailable, "got $thrown")
        }

    @Test
    fun `on recovery a cluster client is not created while no seed answers`() =
        runTest {
            var created = 0
            val seeds =
                SeedCheck({ listOf(InetSocketAddress.createUnresolved("seed", 1)) }, { false }, StandardTestDispatcher(testScheduler))
            val connection =
                GlideConnection(ValkeyConfig.host("seed").withCluster(true), null, seeds, null) {
                    created++
                    throw AssertionError("must not connect")
                }

            val thrown = runCatching { connection.ensureClient() }.exceptionOrNull()

            assertTrue(thrown is L2StoreException && thrown.unavailable, "got $thrown")
            assertEquals(0, created)
        }
}
