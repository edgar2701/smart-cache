// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.EventDelivery
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** §8 "How it is reported": at once, then at most one event per second and cache, one call at a time. */
@Timeout(120)
internal class RefusedEventsDeliveryTest {
    private fun refused(
        count: Long,
        waiting: Int,
        cache: String = "users",
    ) = Changes(cacheName = cache, refused = count, waiting = waiting, reason = REFUSAL)

    private fun scenario(
        mode: RefusedMode,
        listener: RecordingListener = RecordingListener(),
        body: suspend TestScope.(EventsScene) -> Unit,
    ) = runTest {
        EventsScene(this, mode, listener = listener).use { scene ->
            scene.env.refusals = Int.MAX_VALUE
            body(scene)
            assertBalanced(scene.events)
        }
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the first event goes at once and the rest of the second is one event when it passes`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.invalidate(0)
            assertEquals(listOf(refused(1, 1)), scene.newEvents(), "at once")

            for (key in 1L..9_999L) scene.invalidate(key)

            assertEquals(emptyList<Changes>(), scene.newEvents(), "within the second")
            step(999.milliseconds)
            assertEquals(emptyList<Changes>(), scene.newEvents(), "the second has not passed")
            step(1.milliseconds)
            assertEquals(listOf(refused(9_999, 10_000)), scene.newEvents(), "without another change")
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `10 000 refusals at once are at most two events with the exact sum`(mode: RefusedMode) =
        scenario(mode) { scene ->
            val changes = List(10_000) { key -> async { scene.invalidate(key.toLong()) } }
            changes.awaitAll()
            step(1.seconds)

            val events = scene.events
            assertTrue(events.size in 1..2, "${events.size} events")
            assertEquals(refused(10_000, 10_000), total(events))
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the second counts from the last event handed over, and an empty second sends nothing`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.invalidate(1)
            assertEquals(1, scene.newEvents().size)
            step(1500.milliseconds)
            assertEquals(emptyList<Changes>(), scene.newEvents(), "nothing was waiting")

            scene.invalidate(2)
            assertEquals(listOf(refused(1, 2)), scene.newEvents(), "more than a second since the last one")
            step(100.milliseconds)
            scene.invalidate(3)
            assertEquals(emptyList<Changes>(), scene.newEvents())
            step(900.milliseconds)
            assertEquals(listOf(refused(1, 3)), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `two caches do not limit each other, and waiting is that of each cache`(mode: RefusedMode) =
        scenario(mode) { scene ->
            val orders = scene.cache("orders")
            val carts = scene.cache("carts")
            scene.invalidate(1)
            scene.invalidate(2)
            scene.invalidate(1, orders)

            assertEquals(
                listOf(refused(1, 1, "orders"), refused(2, 2)),
                scene.newEvents().sortedBy { it.cacheName },
            )
            scene.invalidate(3)
            assertEquals(emptyList<Changes>(), scene.newEvents(), "users waits for its second")
            scene.invalidate(1, carts)
            assertEquals(listOf(refused(1, 1, "carts")), scene.newEvents(), "carts had no event yet")
            step(1.seconds)
            assertEquals(listOf(refused(1, 3)), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a listener that throws is logged once per class and gets the next events`(mode: RefusedMode) =
        scenario(mode, RecordingListener(refusedChanges = { throw IllegalStateException("SECRET-LISTENER") })) { scene ->
            scene.invalidate(1)
            assertEquals(1, scene.newEvents().size)
            step(1.seconds)
            scene.invalidate(2)
            assertEquals(1, scene.newEvents().size)

            val lines = scene.env.warnings().filter { "IllegalStateException" in it }
            assertEquals(1, lines.size, scene.env.logger.text())
            assertFalse("SECRET" in scene.env.logger.text(), scene.env.logger.text())
        }

    /** Virtual time for the cache, the real events thread for the listener. */
    private fun TestScope.realScene(
        mode: RefusedMode,
        listener: RecordingListener,
        withListener: Boolean = true,
    ) = EventsScene(
        this,
        mode,
        listener = listener,
        realEvents = true,
        listenerWait = 30.seconds,
        withListener = withListener,
    )

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a blocked listener gets one event with the sum of what happened meanwhile`(mode: RefusedMode) =
        runTest {
            val block = Block()
            var first = true
            val listener =
                RecordingListener(
                    refusedChanges = {
                        if (first) {
                            first = false
                            block.hold()
                        }
                    },
                )
            realScene(mode, listener).use { scene ->
                try {
                    scene.env.refusals = Int.MAX_VALUE
                    scene.invalidate(0)
                    runCurrent()
                    block.awaitEntered()

                    for (key in 1L..100L) scene.invalidate(key)
                    step(2.seconds)
                    for (key in 101L..200L) scene.invalidate(key)
                    step(2.seconds)
                    assertFalse(block.returned, "all of it happened while the listener was blocked")
                    assertEquals(1, listener.changes.size)
                } finally {
                    block.release()
                }
                runCurrent()
                listener.awaitChanges(2)

                assertEquals(listOf(refused(1, 1), refused(200, 201)), scene.events)
                assertBalanced(scene.events)
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the events of the refused changes run on the events thread of the instance`(mode: RefusedMode) =
        runTest {
            val thread = AtomicReference<Thread>()
            val listener = RecordingListener(refusedChanges = { thread.set(Thread.currentThread()) })
            realScene(mode, listener).use { scene ->
                scene.env.refusals = 1
                scene.invalidate(1)
                runCurrent()
                listener.awaitChanges()

                assertEquals(scene.runtime.requireEventsThread(), thread.get())
                assertTrue(thread.get().name.startsWith("smart-cache-events"), thread.get().name)
                assertTrue(thread.get().isDaemon)
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `without a listener refused changes create no events thread`(mode: RefusedMode) =
        runTest {
            realScene(mode, RecordingListener(), withListener = false).use { scene ->
                scene.env.refusals = 1
                scene.invalidate(1)
                step(5.seconds)

                assertNull(scene.runtime.eventsThread())
            }
        }

    /** Not an `OutOfMemoryError`: one that escapes ends the test JVM instead of failing its test. */
    private class NoThread : Error("SECRET-DISPATCH")

    private class QueueFull : RuntimeException("SECRET-DISPATCH")

    /** Throws what [failure] gives to every dispatch, while it gives something; then hands over to [inner]. */
    private class Refusing(
        private val inner: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var failure: (() -> Throwable)? = null

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            failure?.let { throw it() }
            inner.dispatch(context, block)
        }
    }

    /** 50 refusals while the dispatcher throws one class, and 50 while it throws another. */
    private suspend fun refuseWithoutDispatcher(
        scene: EventsScene,
        dispatcher: Refusing,
    ) {
        scene.env.refusals = Int.MAX_VALUE
        dispatcher.failure = ::NoThread
        for (key in 0L until 50L) scene.invalidate(key)
        dispatcher.failure = ::QueueFull
        for (key in 50L until 100L) scene.invalidate(key)

        assertEquals(emptyList<Changes>(), scene.events)
        for (name in listOf("NoThread", "QueueFull")) {
            val lines = scene.env.warnings().filter { "Passing an event to the listener failed: " in it && name in it }
            assertEquals(1, lines.size, "one line for $name, not one per refusal: ${lines.size}")
        }
        assertFalse("SECRET" in scene.env.logger.text(), scene.env.logger.text())
        dispatcher.failure = null
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a dispatcher that always throws is logged once per class, and the next change brings the counts`(mode: RefusedMode) =
        runTest {
            val dispatcher = Refusing(StandardTestDispatcher(testScheduler))
            EventsScene(this, mode, eventDispatcher = dispatcher).use { scene ->
                refuseWithoutDispatcher(scene, dispatcher)

                scene.invalidate(100)
                runCurrent()

                assertEquals(listOf(refused(101, 101)), scene.events)
            }
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `what a dispatcher that threw could not take is delivered at close`(mode: RefusedMode) =
        runTest {
            // Inline: close() blocks the thread of the test, so the test dispatcher could not run the delivery.
            val dispatcher = Refusing(Executor { it.run() }.asCoroutineDispatcher())
            EventsScene(this, mode, eventDispatcher = dispatcher, listenerWait = 30.seconds).use { scene ->
                refuseWithoutDispatcher(scene, dispatcher)

                scene.caches.close()

                assertEquals(Changes(refused = 100, untracked = 100, reason = REFUSAL), total(scene.events))
                assertBalanced(scene.events)
            }
        }

    /** Runs nothing more once [stopped], as a dispatcher whose threads are all blocked by sources. */
    private class Stoppable(
        private val inner: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var stopped = false

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            if (!stopped) inner.dispatch(context, block)
        }
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the second does not depend on the dispatcher of the loads`(mode: RefusedMode) =
        runTest {
            val env = RefusedEnv()
            val listener = RecordingListener()
            val virtual = StandardTestDispatcher(testScheduler)
            val loads = Stoppable(StandardTestDispatcher(testScheduler))
            val runtime =
                CacheRuntime(
                    ticker = Ticker { testScheduler.currentTime * 1_000_000L },
                    dispatcher = loads,
                    executor = Executor { it.run() },
                    timerDispatcher = virtual,
                    logger = env.logger,
                    listener = listener,
                    eventDispatcher = virtual,
                    listenerWait = Duration.ZERO,
                )
            val caches =
                if (mode == RefusedMode.TIERED) {
                    tieredCaches(env.l2, env.hub.bus(), runtime = runtime)
                } else {
                    remoteCaches(env.l2, runtime = runtime)
                }
            caches.use {
                val users = caches.users(env, mode)
                env.refusals = Int.MAX_VALUE
                runCatching { users.invalidate(1) }
                runCurrent()
                assertEquals(listOf(refused(1, 1)), listener.changes.toList())

                loads.stopped = true
                runCatching { users.invalidate(2) }
                step(999.milliseconds)
                assertEquals(1, listener.changes.size, "the second has not passed")
                step(1.milliseconds)

                assertEquals(listOf(refused(1, 1), refused(1, 2)), listener.changes.toList())
                loads.stopped = false
            }
        }

    /** The events dispatcher of a test that says itself when the events thread runs. */
    private class Queued : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        private var running = false

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            tasks.addLast(block)
        }

        fun run() {
            if (running) return
            running = true
            try {
                while (tasks.isNotEmpty()) tasks.removeFirst().run()
            } finally {
                running = false
            }
        }
    }

    /**
     * Makes the delivery that is waiting run each time the lock of [delivery] is released, as an events thread that gets
     * in at every chance would: whatever is told to [delivery] in two steps can be taken between them. By reflection, so
     * that the test does not depend on how the parts of the library tell it.
     */
    private fun runAtEveryRelease(
        delivery: EventDelivery,
        dispatcher: Queued,
    ) {
        val lock =
            object : ReentrantLock() {
                override fun unlock() {
                    super.unlock()
                    if (holdCount == 0) dispatcher.run()
                }
            }
        for ((name, value) in listOf("lock" to lock, "progress" to lock.newCondition())) {
            EventDelivery::class.java
                .getDeclaredField(name)
                .apply { isAccessible = true }
                .set(delivery, value)
        }
    }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the reason of a refusal never goes out before its count, nor a count of refused without reason`(mode: RefusedMode) =
        runTest {
            val dispatcher = Queued()
            EventsScene(this, mode, eventDispatcher = dispatcher).use { scene ->
                var reason = "FirstException"
                scene.env.l2.hook = { op, _ -> if (op == L2Op.DELETE) throw InMemoryL2Store.rejected(reason) }
                // Its delivery is on its way and has not run when the second refusal arrives.
                scene.invalidate(1)
                runAtEveryRelease(checkNotNull(scene.runtime.events), dispatcher)

                reason = "SecondException"
                scene.invalidate(2)
                step(1.seconds)
                dispatcher.run()

                val events = scene.events
                assertEquals(2L, events.sumOf { it.refused }, "$events")
                assertTrue(events.none { it.refused > 0 && it.reason == null }, "refused without a reason: $events")
                var counted = 0L
                for (event in events) {
                    counted += event.refused
                    assertTrue(
                        event.reason != "SecondException" || counted == 2L,
                        "the reason of the second refusal went out before its count: $events",
                    )
                }
                assertBalanced(events)
                scene.env.l2.hook = { _, _ -> }
            }
        }

    /** Not an `OutOfMemoryError`: one that escapes ends the test JVM instead of failing its test. */
    private class NoTimer : Error("SECRET-TIMER")

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `when the timer of the second cannot be started the next event goes without waiting`(mode: RefusedMode) {
        // The scope of the timers may also report the failure as uncaught, which runTest throws at its end.
        val outcome =
            runCatching {
                runTest {
                    val env = RefusedEnv()
                    val listener = RecordingListener()
                    val virtual = StandardTestDispatcher(testScheduler)
                    val noTimer =
                        object : CoroutineDispatcher() {
                            override fun dispatch(
                                context: CoroutineContext,
                                block: Runnable,
                            ): Unit = throw NoTimer()
                        }
                    val runtime =
                        CacheRuntime(
                            ticker = Ticker { testScheduler.currentTime * 1_000_000L },
                            dispatcher = virtual,
                            executor = Executor { it.run() },
                            timerDispatcher = noTimer,
                            logger = env.logger,
                            listener = listener,
                            eventDispatcher = virtual,
                            listenerWait = Duration.ZERO,
                        )
                    val caches =
                        if (mode == RefusedMode.TIERED) {
                            tieredCaches(env.l2, env.hub.bus(), runtime = runtime)
                        } else {
                            remoteCaches(env.l2, runtime = runtime)
                        }
                    caches.use {
                        val users = caches.users(env, mode)
                        env.refusals = Int.MAX_VALUE
                        runCatching { users.invalidate(1) }
                        runCurrent()
                        runCatching { users.invalidate(2) }
                        runCurrent()

                        assertEquals(listOf(refused(1, 1), refused(1, 2)), listener.changes.toList())
                        assertFalse("SECRET" in env.logger.text(), env.logger.text())
                    }
                }
            }

        val failure = outcome.exceptionOrNull() ?: return
        val others = (listOf(failure) + failure.suppressed).filterNot { it is NoTimer }
        if (others.isNotEmpty()) throw failure
    }
}
