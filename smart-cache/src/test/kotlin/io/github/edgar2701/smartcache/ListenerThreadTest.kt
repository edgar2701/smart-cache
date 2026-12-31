// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.EventDelivery
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.net.URLClassLoader
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** The thread of the events: a listener that blocks or calls the cache, `close()` and the life of the thread. */
@Timeout(120)
internal class ListenerThreadTest {
    private class Scene(
        val env: RefusedEnv,
        val runtime: CacheRuntime,
        val caches: SmartCaches,
        val users: SmartCache<Long, UserDto>,
    )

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

    /** Virtual time for the cache, the real events thread for [listener]. */
    private fun TestScope.scene(
        listener: SmartCacheListener?,
        mode: RefusedMode = RefusedMode.TIERED,
        listenerWait: Duration = 30.seconds,
        closeWait: Duration = 5.seconds,
    ): Scene {
        val env = RefusedEnv()
        val runtime =
            testRuntime(
                logger = env.logger,
                listener = listener,
                realEvents = true,
                listenerWait = listenerWait,
                closeWait = closeWait,
            )
        val caches =
            if (mode == RefusedMode.TIERED) {
                tieredCaches(env.l2, env.hub.bus(), runtime = runtime)
            } else {
                remoteCaches(env.l2, runtime = runtime)
            }
        opened += caches
        return Scene(env, runtime, caches, caches.users(env, mode))
    }

    private suspend fun Scene.goDown(
        key: Long,
        reason: String = "TimeoutException",
    ) {
        L2Op.values().forEach { env.l2.failAll(it, InMemoryL2Store.unavailable(reason)) }
        users.get(key)
        assertTrue(caches.isInOutage())
    }

    private fun TestScope.comeBack(scene: Scene) {
        scene.env.l2.recover()
        step(5.seconds)
        assertFalse(scene.caches.isInOutage())
    }

    private val start = startedCall("TimeoutException")

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a blocked listener does not delay the cache, and afterwards gets the end`(mode: RefusedMode) =
        scenario {
            val block = Block()
            val listener = RecordingListener(started = { block.hold() })
            val scene = scene(listener, mode)
            scene.goDown(1)
            block.awaitEntered()

            scene.users.get(2)
            scene.users.put(3, UserDto("3", "put"))
            scene.users.invalidate(4)
            assertEquals("saved", scene.users.write(5) { "saved" })
            comeBack(scene)
            scene.users.get(6)
            scene.users.put(7, UserDto("7", "put"))
            scene.users.invalidate(8)
            assertEquals("saved", scene.users.write(9) { "saved" })
            assertFalse(block.returned, "all of it happened while the listener was blocked")
            assertEquals(listOf(start), listener.calls)

            block.release()
            listener.await(2)

            assertEquals(listOf(start, ENDED), listener.calls)
            scene.caches.close()
        }

    @Test
    fun `a listener blocked while the outage ends and another begins gets nothing`() =
        scenario {
            val block = Block()
            val listener = RecordingListener(started = { block.hold() })
            val scene = scene(listener)
            scene.goDown(1)
            block.awaitEntered()
            comeBack(scene)
            scene.goDown(2, "ConnectionException")

            block.release()
            scene.caches.close()
            assertEventsThreadEnds(scene.runtime.requireEventsThread())

            assertEquals(listOf(start), listener.calls)
        }

    @Test
    fun `a listener blocked over several changes gets only the last state`() =
        scenario {
            val block = Block()
            val listener = RecordingListener(started = { block.hold() })
            val scene = scene(listener)
            scene.goDown(1)
            block.awaitEntered()
            comeBack(scene)
            scene.goDown(2)
            comeBack(scene)

            block.release()
            scene.caches.close()
            assertEventsThreadEnds(scene.runtime.requireEventsThread())

            assertEquals(listOf(start, ENDED), listener.calls)
        }

    @Test
    fun `a listener blocked in the end gets the start of the next outage with its reason`() =
        scenario {
            val block = Block()
            val listener = RecordingListener(ended = { block.hold() })
            val scene = scene(listener)
            scene.goDown(1)
            listener.await()
            comeBack(scene)
            block.awaitEntered()
            scene.users.get(2)
            scene.users.put(3, UserDto("3", "put"))
            scene.goDown(4, "ConnectionException")
            assertFalse(block.returned)

            block.release()
            listener.await(2)

            assertEquals(listOf(start, ENDED, startedCall("ConnectionException")), listener.calls)
            scene.caches.close()
        }

    @Test
    fun `a listener can call get, write and close from its call, and its close does not wait for itself`() {
        val env = RefusedEnv()
        val caches = AtomicReference<SmartCaches>()
        val users = AtomicReference<SmartCache<Long, UserDto>>()
        val closing = AtomicReference<Duration>()
        val failure = AtomicReference<Throwable>()
        val done = CountDownLatch(1)
        // The get that finds the outage is over: the close() of the listener would cancel its load.
        val found = CountDownLatch(1)
        val listener =
            RecordingListener(
                started = {
                    try {
                        check(found.await(30, SECONDS))
                        runBlocking {
                            users.get().get(2)
                            users.get().write(3) { "saved" }
                        }
                        closing.set(measureTime { caches.get().close() })
                    } catch (thrown: Throwable) {
                        failure.set(thrown)
                    }
                    done.countDown()
                },
            )
        val runtime = CacheRuntime(logger = env.logger, listener = listener, listenerWait = 60.seconds)
        caches.set(SmartCaches(runtime, env.l2, "app", bus = env.hub.bus()))
        users.set(caches.get().users(env))
        env.l2.goDown()

        runBlocking { users.get().get(1) }
        found.countDown()

        assertTrue(done.await(30, SECONDS), "deadlock: ${listener.calls}")
        assertNull(failure.get())
        assertTrue(closing.get() < 20.seconds, "close() waited for the listener that called it: ${closing.get()}")
        assertThrows<IllegalStateException> { runBlocking { users.get().get(1) } }
        assertEventsThreadEnds(runtime.requireEventsThread())
    }

    @Test
    fun `close from the listener discards what was still to be delivered`() =
        scenario {
            val block = Block()
            val caches = AtomicReference<SmartCaches>()
            val listener =
                RecordingListener(
                    started = {
                        block.hold()
                        caches.get().close()
                    },
                )
            val scene = scene(listener)
            caches.set(scene.caches)
            scene.goDown(1)
            block.awaitEntered()
            comeBack(scene)

            block.release()
            assertEventsThreadEnds(scene.runtime.requireEventsThread())

            assertEquals(listOf(start), listener.calls)
            assertThrowsSuspend<IllegalStateException> { scene.users.get(2) }
        }

    @Test
    fun `close with a busy listener returns after listenerWait, without interrupting it or starting another call`() =
        scenario {
            val block = Block()
            val listener = RecordingListener(started = { block.hold() })
            val scene = scene(listener, listenerWait = 500.milliseconds)
            scene.goDown(1)
            block.awaitEntered()
            comeBack(scene)

            val took = measureTime { scene.caches.close() }

            assertTrue(took >= 400.milliseconds, "close() did not wait for the busy listener: $took")
            assertTrue(took < 20.seconds, "close() waited too long: $took")
            assertFalse(block.returned, "the running call goes on")
            block.release()
            assertEventsThreadEnds(scene.runtime.requireEventsThread())
            assertFalse(block.interrupted, "the running call was interrupted")
            assertEquals(listOf(start), listener.calls, "the pending end is discarded")
        }

    @Test
    fun `by default close waits about one second for a busy listener`() =
        scenario {
            val block = Block()
            val env = RefusedEnv()
            val listener = RecordingListener(started = { block.hold() })
            val runtime = CacheRuntime(logger = env.logger, listener = listener)
            val caches = SmartCaches(runtime, env.l2, "app", startDown = "TimeoutException")
            opened += caches
            block.awaitEntered()

            val took = measureTime { caches.close() }

            block.release()
            assertTrue(took >= 900.milliseconds, "close() did not wait: $took")
            assertTrue(took < 20.seconds, "close() waited too long: $took")
        }

    @Test
    fun `close delivers a pending event that the listener takes within the wait`() =
        scenario {
            val block = Block()
            val listener = RecordingListener(started = { block.hold() })
            val scene = scene(listener, listenerWait = 60.seconds)
            scene.goDown(1)
            block.awaitEntered()
            comeBack(scene)
            val atReturn = AtomicReference<List<String>>()
            val closer =
                thread(start = false, isDaemon = true) {
                    scene.caches.close()
                    atReturn.set(listener.calls.toList())
                }
            closer.start()

            // The listener is released only once close() is seen waiting for it, so no fixed time decides the result.
            awaitWaitingForListener(closer)
            block.release()
            closer.join(30_000)

            assertFalse(closer.isAlive, "close() did not return once the listener took the event")
            assertEquals(listOf(start, ENDED), atReturn.get(), "delivered before close() returned")
        }

    /** Returns once [closer] waits inside [EventDelivery.close]; fails if it ends without having done so. */
    private fun awaitWaitingForListener(closer: Thread) {
        val from = System.nanoTime()
        while (!waitsForListener(closer)) {
            check(closer.state != Thread.State.TERMINATED) { "close() returned without waiting for the busy listener" }
            check(System.nanoTime() - from < 30.seconds.inWholeNanoseconds) { "close() neither waits nor returns" }
            Thread.onSpinWait()
        }
    }

    /** The name of `close` in the stack is mangled: it takes a `Duration`. */
    private fun waitsForListener(closer: Thread): Boolean =
        closer.state == Thread.State.TIMED_WAITING &&
            closer.stackTrace.any { it.className == EventDelivery::class.java.name && it.methodName.startsWith("close") }

    @Test
    fun `close with an idle listener and nothing to deliver does not wait, and reports no end`() =
        scenario {
            val listener = RecordingListener()
            val scene = scene(listener, listenerWait = 60.seconds)
            scene.goDown(1)
            listener.await()

            val took = measureTime { scene.caches.close() }

            assertTrue(took < 20.seconds, "close() waited: $took")
            assertEventsThreadEnds(scene.runtime.requireEventsThread())
            assertEquals(listOf(start), listener.calls, "closing during an outage does not report its end")
        }

    @Test
    fun `close of a listener that was never called does not wait`() =
        scenario {
            val listener = RecordingListener()
            val scene = scene(listener, listenerWait = 60.seconds)

            val took = measureTime { scene.caches.close() }

            assertTrue(took < 20.seconds, "close() waited: $took")
            assertEquals(emptyList<String>(), listener.calls)
        }

    @Test
    fun `nothing is reported of an outage detected after close`() =
        scenario {
            val listener = RecordingListener()
            val env = RefusedEnv()
            val runtime = testRuntime(logger = env.logger, listener = listener, closeWait = 100.milliseconds)
            val caches = remoteCaches(env.l2, runtime = runtime)
            opened += caches
            val users = caches.users(env, RefusedMode.REMOTE)
            val gate = Gate()
            env.l2.hook = { op, _ -> if (op == L2Op.DELETE) gate.pass() }
            env.l2.failAll(L2Op.DELETE)
            val invalidation = async { runCatching { users.invalidate(1) } }
            gate.reached.await()

            caches.close()
            gate.release.complete(Unit)
            invalidation.await()
            runCurrent()

            assertFalse(caches.isInOutage())
            assertEquals(emptyList<String>(), listener.calls)
        }

    @Test
    fun `without a listener there is no events thread`() =
        scenario {
            val before = eventThreads()
            val scene = scene(listener = null)

            scene.goDown(1)
            comeBack(scene)

            assertNull(scene.runtime.eventsThread())
            assertEquals(emptySet<Thread>(), eventThreads() - before)
            scene.caches.close()
        }

    @Test
    fun `the events run on a daemon thread of each runtime, which close stops`() =
        scenario {
            val on = AtomicReference<Thread>()
            val daemon = AtomicBoolean()
            val name = AtomicReference<String>()
            val listener =
                RecordingListener(
                    started = {
                        on.set(Thread.currentThread())
                        daemon.set(Thread.currentThread().isDaemon)
                        name.set(Thread.currentThread().name)
                    },
                    ended = {},
                )
            val scene = scene(listener)
            val other = scene(RecordingListener())
            scene.goDown(1)
            other.goDown(1)
            // Only the current state is kept: an outage that ends before its start is taken reports nothing.
            listener.await()
            comeBack(scene)
            listener.await()

            val thread = scene.runtime.requireEventsThread()
            assertSame(thread, on.get())
            assertNotSame(Thread.currentThread(), thread)
            assertTrue(daemon.get())
            assertTrue(name.get().startsWith("smart-cache-events"), name.get())
            val otherThread = other.runtime.requireEventsThread()
            assertNotSame(thread, otherThread)

            scene.caches.close()
            assertEventsThreadEnds(thread)
            assertTrue(otherThread.isAlive, "the other instance keeps its thread")
            other.caches.close()
            assertEventsThreadEnds(otherThread)
        }

    @Test
    fun `the events thread has the class loader of the creator of the runtime, not of who detects the outage`() {
        val current = Thread.currentThread()
        val original = current.contextClassLoader
        val creator = URLClassLoader(emptyArray(), original)
        val detector = URLClassLoader(emptyArray(), original)
        val seen = AtomicReference<ClassLoader>()
        val listener = RecordingListener(started = { seen.set(Thread.currentThread().contextClassLoader) })
        var caches: SmartCaches? = null
        try {
            current.contextClassLoader = creator
            val runtime = CacheRuntime(logger = CapturingLogger(), listener = listener)
            current.contextClassLoader = detector
            // The outage is noted, and the thread created, on this thread.
            caches = SmartCaches(runtime, InMemoryL2Store(), "app", startDown = "TimeoutException")
            current.contextClassLoader = original

            // await() returns once `started` has finished, so `seen` is set.
            listener.await()
            caches.close()

            assertSame(creator, seen.get())
        } finally {
            current.contextClassLoader = original
            caches?.close()
            creator.close()
            detector.close()
        }
    }

    @Test
    fun `an injected dispatcher creates no events thread`() =
        scenario {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val runtime = testRuntime(logger = env.logger, listener = listener)
            val caches = remoteCaches(env.l2, startDown = "TimeoutException", runtime = runtime)
            opened += caches
            runCurrent()

            assertEquals(1, listener.calls.size)
            assertNull(runtime.eventsThread())
            caches.close()
        }

    @Test
    fun `when the creation fails after the outage began, the events thread does not stay alive`() {
        val l2 = InMemoryL2Store()
        l2.goDown()
        val listener = RecordingListener()
        val runtime = CacheRuntime(logger = CapturingLogger(), listener = listener)
        val thread = AtomicReference<Thread>()
        val built = AtomicReference<SmartCaches>()
        val failure = IllegalStateException("boom")

        try {
            val thrown =
                assertThrows<IllegalStateException> {
                    SmartCaches.buildOrClose(l2, null, runtime) {
                        built.set(SmartCaches(runtime, l2, "app", startDown = "TimeoutException"))
                        listener.await()
                        thread.set(runtime.requireEventsThread())
                        throw failure
                    }
                }

            assertSame(failure, thrown)
            assertEventsThreadEnds(thread.get())
        } finally {
            // Its probe would go on for the rest of the JVM.
            built.get()?.close()
        }
    }

    @Test
    fun `when the creation fails at once, no events thread stays alive`() {
        val before = eventThreads()
        val l2 = InMemoryL2Store()
        l2.goDown()
        val runtime = CacheRuntime(logger = CapturingLogger(), listener = RecordingListener())
        val built = AtomicReference<SmartCaches>()

        try {
            assertThrows<IllegalStateException> {
                SmartCaches.buildOrClose(l2, null, runtime) {
                    built.set(SmartCaches(runtime, l2, "app", startDown = "TimeoutException"))
                    throw IllegalStateException("boom")
                }
            }

            (eventThreads() - before).forEach { assertEventsThreadEnds(it) }
        } finally {
            built.get()?.close()
        }
    }
}
