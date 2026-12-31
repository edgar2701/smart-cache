// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.EventDelivery
import io.github.edgar2701.smartcache.internal.OutageMode
import io.github.edgar2701.smartcache.internal.RecoveryStep
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** §3.2 "Events" and §8: what a [SmartCacheListener] is told about the outages. */
@Timeout(120)
internal class OutageListenerTest {
    private val opened = CopyOnWriteArrayList<SmartCaches>()

    /**
     * [runTest] that closes what it opened also when [body] fails: the probe of an instance left in outage mode would
     * keep the virtual time of `runTest` running for ever, and the test would hang instead of failing.
     */
    private fun scenario(body: suspend TestScope.() -> Unit) =
        runTest {
            try {
                body()
            } finally {
                opened.forEach { it.close() }
            }
        }

    private class ListenerFailure(
        message: String,
    ) : RuntimeException(message)

    private class ListenerError(
        message: String,
    ) : Error(message)

    private fun TestScope.open(
        env: RefusedEnv,
        mode: RefusedMode,
        listener: SmartCacheListener,
        checkpoints: Checkpoints = Checkpoints.NONE,
        startDown: String? = null,
        realEvents: Boolean = false,
    ): SmartCaches {
        val runtime = testRuntime(checkpoints, env.logger, listener, realEvents)
        val caches =
            if (mode == RefusedMode.TIERED) {
                tieredCaches(env.l2, env.hub.bus(), startDown = startDown, runtime = runtime)
            } else {
                remoteCaches(env.l2, startDown = startDown, runtime = runtime)
            }
        opened += caches
        return caches
    }

    /** Valkey stops answering with [reason], and a `get` of [key], which nothing holds, finds out. */
    private suspend fun TestScope.goDown(
        env: RefusedEnv,
        users: SmartCache<Long, UserDto>,
        key: Long,
        reason: String = "TimeoutException",
    ) {
        L2Op.values().forEach { env.l2.failAll(it, InMemoryL2Store.unavailable(reason)) }
        users.get(key)
        runCurrent()
    }

    private fun TestScope.comeBack(env: RefusedEnv) {
        env.l2.recover()
        step(5.seconds)
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `an outage at startup is reported with atStartup and the class name`(mode: RefusedMode) =
        scenario {
            val env = RefusedEnv()
            env.l2.goDown()
            val listener = RecordingListener()

            val caches = open(env, mode, listener, startDown = "ConnectionException")
            runCurrent()

            assertEquals(listOf(startedCall("ConnectionException", atStartup = true)), listener.calls)
            caches.close()
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the event of an outage at startup arrives without the application doing anything`(mode: RefusedMode) =
        scenario {
            val env = RefusedEnv()
            env.l2.goDown()
            val listener = RecordingListener()

            val caches = open(env, mode, listener, startDown = "ConnectionException", realEvents = true)

            listener.await()
            assertEquals(listOf(startedCall("ConnectionException", atStartup = true)), listener.calls)
            caches.close()
        }

    @Test
    fun `remote and tiered with a listener report an outage at startup when nothing listens`() {
        val opens =
            listOf<(ValkeyConfig, SmartCacheListener) -> SmartCaches>(
                { config, listener -> SmartCaches.remote(config, "app", listener) },
                { config, listener -> SmartCaches.tiered(config, "app", listener) },
            )
        for (open in opens) {
            val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val config =
                ValkeyConfig
                    .host("127.0.0.1")
                    .withPort(port)
                    .withPassword("SECRET-PASSWORD")
                    .withTls(false)
            val reasons = CopyOnWriteArrayList<String>()
            val listener = RecordingListener(started = { reasons += it.reason })

            open(config, listener).use {
                listener.await()
                assertTrue(listener.calls.single().startsWith("started atStartup=true"), listener.calls.toString())
                assertFalse("SECRET-PASSWORD" in reasons.single(), reasons.single())
                assertTrue(Regex("[A-Za-z0-9_]+").matches(reasons.single()), "a class name: ${reasons.single()}")
            }
        }
    }

    @Test
    fun `remote and tiered with a listener reject a prefix that does not match the pattern`() {
        val config = ValkeyConfig.host("127.0.0.1").withPort(1).withTls(false)
        val listener = RecordingListener()

        assertThrows<IllegalArgumentException> { SmartCaches.remote(config, "a:b", listener) }
        assertThrows<IllegalArgumentException> { SmartCaches.tiered(config, "a:b", listener) }
        assertEquals(emptyList<String>(), listener.calls)
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a later outage is reported once with the reason of the log, and its end once after the recovery`(mode: RefusedMode) =
        scenario {
            val env = RefusedEnv()
            val caches = AtomicReference<SmartCaches>()
            val downAtEnd = CopyOnWriteArrayList<Boolean>()
            val listener = RecordingListener(ended = { downAtEnd += caches.get().isInOutage() })
            caches.set(open(env, mode, listener))
            val users = caches.get().users(env, mode)
            users.get(1)
            runCurrent()
            assertEquals(emptyList<String>(), listener.calls, "no outage, no event")

            goDown(env, users, 2, "ClosingException")

            assertEquals(listOf(startedCall("ClosingException")), listener.calls)
            assertTrue(env.warnings().any { "ClosingException" in it }, env.logger.text())
            step(30.seconds)
            assertEquals(1, listener.calls.size, "failed probes report nothing")

            comeBack(env)

            assertEquals(listOf(startedCall("ClosingException"), ENDED), listener.calls)
            assertEquals(listOf(false), downAtEnd, "the instance is in normal mode when the end arrives")
            step(30.seconds)
            assertEquals(2, listener.calls.size)
            caches.get().close()
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the end is not reported while the recovery is under way`(mode: RefusedMode) =
        scenario {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val atSteps = CopyOnWriteArrayList<List<String>>()
            val checkpoints =
                Checkpoints(
                    beforeRecoveryStep = { step: RecoveryStep ->
                        // Virtual time: whatever was dispatched before this point runs now, the events included.
                        delay(1.milliseconds)
                        atSteps += listOf("$step") + listener.calls
                    },
                )
            val caches = open(env, mode, listener, checkpoints)
            val users = caches.users(env, mode)
            goDown(env, users, 1)

            comeBack(env)
            step(1.seconds)

            assertEquals(RecoveryStep.values().size, atSteps.size)
            assertTrue(atSteps.none { ENDED in it }, atSteps.toString())
            assertEquals(listOf(startedCall("TimeoutException"), ENDED), listener.calls)
            caches.close()
        }

    @Test
    fun `a recovery that fails halfway reports neither an end nor another start`() =
        scenario {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val caches = open(env, RefusedMode.TIERED, listener)
            val users = caches.users(env)
            goDown(env, users, 1)
            users.invalidate(2)

            env.l2.stopFailing(L2Op.PROBE)
            step(5.seconds)
            step(5.seconds)

            assertTrue(caches.isInOutage(), "the DEL of the recovery gets no answer")
            assertEquals(listOf(startedCall("TimeoutException")), listener.calls)
            comeBack(env)
            assertEquals(listOf(startedCall("TimeoutException"), ENDED), listener.calls)
            caches.close()
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `start and end alternate over two outages`(mode: RefusedMode) =
        scenario {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val caches = open(env, mode, listener)
            val users = caches.users(env, mode)

            goDown(env, users, 1, "TimeoutException")
            comeBack(env)
            goDown(env, users, 2, "ConnectionException")
            comeBack(env)

            assertEquals(
                listOf(startedCall("TimeoutException"), ENDED, startedCall("ConnectionException"), ENDED),
                listener.calls,
            )
            caches.close()
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `many operations that fail in one outage report a single start`(mode: RefusedMode) =
        scenario {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val caches = open(env, mode, listener)
            val users = caches.users(env, mode)
            val gate = Gate()
            env.l2.hook = { op, _ -> if (op == L2Op.GET) gate.release.await() }
            env.l2.goDown()
            val gets = List(5) { key -> async { runCatching { users.get(key.toLong()) } } }
            runCurrent()
            assertEquals(5, env.l2.gets, "five reads are waiting for Valkey")

            gate.release.complete(Unit)
            assertTrue(gets.awaitAll().all { it.isSuccess })
            users.put(9, UserDto("9", "x"))
            users.invalidate(10)
            step(30.seconds)

            assertEquals(listOf(startedCall("TimeoutException")), listener.calls)
            caches.close()
        }

    @Test
    fun `an order that Valkey refuses is not an outage and reports nothing`() =
        scenario {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val caches = open(env, RefusedMode.TIERED, listener)
            val users = caches.users(env)
            env.refusals = 1

            runCatching { users.invalidate(1) }
            step(30.seconds)

            assertFalse(caches.isInOutage())
            assertEquals(emptyList<String>(), listener.calls)
            caches.close()
        }

    @Test
    fun `a listener that throws is logged once per class without the message, and the next events arrive`() =
        scenario {
            val env = RefusedEnv()
            val listener =
                RecordingListener(
                    started = { throw ListenerFailure("SECRET-START") },
                    ended = { throw ListenerError("SECRET-END") },
                )
            val caches = open(env, RefusedMode.TIERED, listener)
            val users = caches.users(env)

            repeat(2) { round ->
                goDown(env, users, round.toLong())
                comeBack(env)
            }

            val start = startedCall("TimeoutException")
            assertEquals(listOf(start, ENDED, start, ENDED), listener.calls)
            for (name in listOf("ListenerFailure", "ListenerError")) {
                assertEquals(1, env.warnings().count { name in it }, "one WARNING for $name: ${env.logger.text()}")
            }
            assertFalse("SECRET" in env.logger.text(), env.logger.text())
            assertEquals(UserDto("50", "old"), users.get(50))
            assertTrue("GET app:users:50" in env.l2.events, "the cache works")
            caches.close()
        }

    @Test
    fun `a listener that throws a CancellationException does not stop the next events`() =
        scenario {
            val env = RefusedEnv()
            val listener = RecordingListener(started = { throw CancellationException("SECRET") })
            val caches = open(env, RefusedMode.TIERED, listener)
            val users = caches.users(env)

            goDown(env, users, 1)
            comeBack(env)
            goDown(env, users, 2)

            val start = startedCall("TimeoutException")
            assertEquals(listOf(start, ENDED, start), listener.calls)
            assertEquals(1, env.warnings().count { "CancellationException" in it }, env.logger.text())
            assertFalse("SECRET" in env.logger.text(), env.logger.text())
            caches.close()
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `neither the events nor the log lines hold keys or values`(mode: RefusedMode) =
        scenario {
            val env = RefusedEnv()
            env.version = "SECRET-VALUE"
            val listener = RecordingListener()
            val caches = open(env, mode, listener)
            val users =
                caches.cache<String, UserDto>("users", source = { UserDto(it, "SECRET-VALUE") }) { ttl = 10.minutes }
            users.get("SECRET-KEY-1")
            env.l2.goDown()

            users.put("SECRET-KEY-2", UserDto("2", "SECRET-VALUE"))
            users.invalidate("SECRET-KEY-1")
            runCurrent()
            comeBack(env)

            assertEquals(listOf(startedCall("TimeoutException"), ENDED), listener.calls)
            assertFalse("SECRET" in env.logger.text(), env.logger.text())
            caches.close()
        }

    /** Not an `OutOfMemoryError`: one that escapes ends the test JVM instead of failing its test. */
    private class NoThread : Error("SECRET-DISPATCH")

    /** The dispatcher of the events that cannot take the first delivery, as when no thread can be created. */
    private class FailingOnce(
        private val inner: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        private val failed = AtomicBoolean()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            if (failed.compareAndSet(false, true)) throw NoThread()
            inner.dispatch(context, block)
        }
    }

    private fun TestScope.openFailingOnce(
        env: RefusedEnv,
        mode: RefusedMode,
        listener: SmartCacheListener,
    ): SmartCaches {
        val runtime =
            testRuntime(
                logger = env.logger,
                listener = listener,
                // Below the timeout of runTest, so that a close() that waits fails on its assertion.
                listenerWait = 30.seconds,
                eventDispatcher = FailingOnce(StandardTestDispatcher(testScheduler)),
            )
        val caches =
            if (mode == RefusedMode.TIERED) {
                tieredCaches(env.l2, env.hub.bus(), runtime = runtime)
            } else {
                remoteCaches(env.l2, runtime = runtime)
            }
        opened += caches
        return caches
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a dispatcher of the events that throws does not break the outage mode or the next events`(mode: RefusedMode) =
        scenario {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val caches = openFailingOnce(env, mode, listener)
            val users = caches.users(env, mode)
            L2Op.values().forEach { env.l2.failAll(it, InMemoryL2Store.unavailable()) }

            assertEquals(UserDto("1", "old"), users.get(1), "the get that finds the outage asks the source")
            runCurrent()

            assertTrue(caches.isInOutage())
            assertEquals(emptyList<String>(), listener.calls)
            assertEquals(1, env.warnings().count { "NoThread" in it }, env.logger.text())
            assertFalse("SECRET" in env.logger.text(), env.logger.text())

            comeBack(env)
            assertFalse(caches.isInOutage(), "the instance recovers")

            goDown(env, users, 2, "ConnectionException")
            assertEquals(listOf(startedCall("ConnectionException")), listener.calls)
            comeBack(env)
            assertEquals(listOf(startedCall("ConnectionException"), ENDED), listener.calls)
            assertEquals(1, env.warnings().count { "NoThread" in it }, env.logger.text())
            caches.close()
        }

    @Test
    fun `close does not wait for an event that the dispatcher could not take`() =
        scenario {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val caches = openFailingOnce(env, RefusedMode.TIERED, listener)
            val users = caches.users(env)
            goDown(env, users, 1)

            val took = measureTime { caches.close() }

            assertTrue(took < 20.seconds, "close() waited: $took")
            assertEquals(emptyList<String>(), listener.calls)
        }

    /** The recovery got to its switch when `close()` began; the events are still open, as in `SmartCaches.close()`. */
    @Test
    fun `an end reached by the recovery once close began is not reported`() =
        runTest {
            val l2 = InMemoryL2Store()
            val logger = CapturingLogger()
            val listener = RecordingListener()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val events = EventDelivery(listener, dispatcher, logger)
            var closedAtSwitch = false
            lateinit var outage: OutageMode
            outage =
                OutageMode(
                    backgroundScope,
                    l2,
                    bus = null,
                    keyPrefix = "app:",
                    notice = { _, encoded -> encoded },
                    caches = { emptyList() },
                    checkpoints =
                        Checkpoints(
                            beforeRecoveryStep = { step: RecoveryStep ->
                                if (step == RecoveryStep.SWITCH) {
                                    outage.close(Duration.ZERO)
                                    closedAtSwitch = true
                                }
                            },
                        ),
                    logger = logger,
                    events = events,
                )
            outage.enter("TimeoutException")
            runCurrent()

            step(5.seconds)

            assertTrue(closedAtSwitch)
            assertFalse(outage.isDown, "the recovery reached the switch")
            assertEquals(listOf(startedCall("TimeoutException")), listener.calls)
            events.close(Duration.ZERO)
        }

    /** Real dispatcher and real probe (5 s): what the listener does right when it gets the end. */
    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a get from the call that reports the end goes to Valkey`(mode: RefusedMode) {
        val env = RefusedEnv()
        val users = AtomicReference<SmartCache<Long, UserDto>>()
        val caches = AtomicReference<SmartCaches>()
        val seen = AtomicReference<Pair<Boolean, Boolean>>()
        val done = java.util.concurrent.CountDownLatch(1)
        val listener =
            RecordingListener(
                ended = {
                    val down = caches.get().isInOutage()
                    runBlocking { users.get().get(1) }
                    seen.set(down to ("GET app:users:1" in env.l2.events))
                    done.countDown()
                },
            )
        val runtime = CacheRuntime(logger = env.logger, listener = listener)
        val bus = if (mode == RefusedMode.TIERED) env.hub.bus() else null
        caches.set(SmartCaches(runtime, env.l2, "app", bus = bus, startDown = "TimeoutException"))
        users.set(caches.get().users(env, mode))

        caches.get().use {
            assertTrue(done.await(30, java.util.concurrent.TimeUnit.SECONDS), listener.calls.toString())
            assertEquals(false to true, seen.get(), "in outage mode to Valkey read")
        }
    }
}
