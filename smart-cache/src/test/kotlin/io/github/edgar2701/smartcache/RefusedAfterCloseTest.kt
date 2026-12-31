// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.EventDelivery
import io.github.edgar2701.smartcache.internal.InvalidationBus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** A moment in which `close()` has already counted what was left and the client is not closed yet. */
internal enum class CloseWindow {
    /** `tiered`: while `close()` closes the bus. */
    TIERED_BUS_CLOSE,

    /** `remote`: while `close()` waits for a busy listener. */
    REMOTE_BUSY_LISTENER,
}

/** A change that Valkey refuses in that window is logged once, as one not sent after `close()` is (§3.2). */
@Timeout(60)
internal class RefusedAfterCloseTest {
    private val refusedLine =
        "WARNING A change made after close() was refused by Valkey (RequestException), " +
            "which can keep the old value until ttl"

    /** A `write` whose block runs until [end]. */
    private class OpenWrite(
        cache: SmartCache<String, String>,
        keys: List<String>,
    ) {
        private val started = CompletableDeferred<Unit>()
        private val committed = CompletableDeferred<Unit>()
        private val outcome: Deferred<Result<String>> =
            CoroutineScope(Dispatchers.Default).async {
                runCatching {
                    cache.write(keys.first(), *keys.drop(1).toTypedArray()) {
                        started.complete(Unit)
                        committed.await()
                        "secret-value"
                    }
                }
            }

        init {
            runBlocking { withTimeout(30.seconds) { started.await() } }
        }

        suspend fun end(): String {
            committed.complete(Unit)
            return withTimeout(30.seconds) { outcome.await() }.getOrThrow()
        }
    }

    /**
     * An instance whose Valkey refuses every `DEL`. With [leftAtClose], a refused key is still there when `close()`
     * counts, so it warns; without it, nothing is left.
     */
    private class Scene(
        private val window: CloseWindow,
        leftAtClose: Boolean = false,
    ) {
        val store = InMemoryL2Store().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }
        val logger = CapturingLogger()
        private val listenerBlock = Block()
        private var inWindow: suspend () -> Unit = {}
        private val caches: SmartCaches
        private val cache: SmartCache<String, String>

        init {
            val busy = window == CloseWindow.REMOTE_BUSY_LISTENER
            val inner = InMemoryBusHub().bus()
            val bus =
                object : InvalidationBus by inner {
                    override suspend fun close() {
                        inWindow()
                        inner.close()
                    }
                }
            val listener = if (busy) RecordingListener(refusedChanges = { listenerBlock.hold() }) else null
            caches =
                SmartCaches(
                    CacheRuntime(logger = logger, listener = listener, listenerWait = 60.seconds),
                    store,
                    "app",
                    bus = if (busy) null else bus,
                )
            cache = caches.cache("users", source = { "s" }) { ttl = 10.minutes }
            // The refusal of this key is what keeps the listener busy.
            if (busy || leftAtClose) runBlocking { runCatching { cache.invalidate("left") } }
            if (busy) {
                listenerBlock.awaitEntered()
                if (!leftAtClose) {
                    store.stopFailing(L2Op.DELETE)
                    runBlocking { cache.invalidate("left") }
                    store.failAll(L2Op.DELETE, InMemoryL2Store.rejected())
                }
            }
        }

        fun write(vararg keys: String): OpenWrite = OpenWrite(cache, keys.toList())

        /** Runs `close()`, and [action] inside the window. */
        fun close(action: suspend () -> Unit) {
            var ran = false
            val checked: suspend () -> Unit = {
                action()
                assertEquals(0, store.closeCalls, "premise: the client is not closed yet")
                ran = true
            }
            if (window == CloseWindow.TIERED_BUS_CLOSE) {
                var failure: Throwable? = null
                // close() only logs what its bus throws: it is kept for the test to see it.
                inWindow = { failure = runCatching { checked() }.exceptionOrNull() }
                caches.close()
                failure?.let { throw it }
            } else {
                val closer = thread(isDaemon = true) { caches.close() }
                try {
                    awaitWaitingForListener(closer)
                    runBlocking { checked() }
                } finally {
                    listenerBlock.release()
                    closer.join(30_000)
                }
                assertFalse(closer.isAlive, "close() did not return")
            }
            assertEquals(true, ran, "premise: the window was reached")
        }

        fun afterCloseLines(): List<String> = logger.messages.filter { "after close()" in it }

        fun closeWarnings(): Int = logger.messages.count { "Closing with" in it }

        /** Returns once [closer] waits inside [EventDelivery.close]; its name in the stack is mangled. */
        private fun awaitWaitingForListener(closer: Thread) {
            val from = System.nanoTime()
            while (!(
                    closer.state == Thread.State.TIMED_WAITING &&
                        closer.stackTrace.any {
                            it.className == EventDelivery::class.java.name && it.methodName.startsWith("close")
                        }
                )
            ) {
                check(closer.state != Thread.State.TERMINATED) { "close() returned without waiting for the listener" }
                check(System.nanoTime() - from < 30.seconds.inWholeNanoseconds) { "close() neither waits nor returns" }
                Thread.onSpinWait()
            }
        }
    }

    private fun assertNothingSecret(scene: Scene) {
        val text = scene.logger.text()
        assertFalse("secret" in text, text)
    }

    @ParameterizedTest
    @EnumSource(CloseWindow::class)
    fun `a change refused after close counted what was left is logged once`(window: CloseWindow) {
        val scene = Scene(window)
        val writing = scene.write("secret-key")

        scene.close { assertEquals("secret-value", writing.end(), "the block completed") }

        assertEquals(0, scene.closeWarnings(), "premise: close() had nothing to warn about")
        assertEquals(listOf(refusedLine), scene.afterCloseLines(), scene.logger.text())
        assertNothingSecret(scene)
    }

    @ParameterizedTest
    @EnumSource(CloseWindow::class)
    fun `a write of two keys refused in that window is logged once, not once per key`(window: CloseWindow) {
        val scene = Scene(window)
        val writing = scene.write("secret-key-1", "secret-key-2")

        scene.close { assertEquals("secret-value", writing.end(), "the block completed") }

        assertEquals(0, scene.closeWarnings(), "premise: close() had nothing to warn about")
        assertEquals(listOf(refusedLine), scene.afterCloseLines(), scene.logger.text())
        assertNothingSecret(scene)
    }

    @ParameterizedTest
    @EnumSource(CloseWindow::class)
    fun `after the line of a refused change, a change that is not sent logs nothing more`(window: CloseWindow) {
        val scene = Scene(window)
        val refused = scene.write("secret-key-1")
        val unsent = scene.write("secret-key-2")

        scene.close { assertEquals("secret-value", refused.end()) }
        // The client is closed now: it answers no more orders.
        scene.store.failAll(L2Op.DELETE, InMemoryL2Store.unavailable())
        assertEquals("secret-value", runBlocking { unsent.end() })

        assertEquals(listOf(refusedLine), scene.afterCloseLines(), scene.logger.text())
        assertNothingSecret(scene)
    }

    @ParameterizedTest
    @EnumSource(CloseWindow::class)
    fun `a change refused after the warning of close logs nothing more`(window: CloseWindow) {
        val scene = Scene(window, leftAtClose = true)
        val writing = scene.write("secret-key")

        scene.close { assertEquals("secret-value", writing.end()) }

        assertEquals(1, scene.closeWarnings(), "premise: close() warned")
        assertEquals(emptyList<String>(), scene.afterCloseLines(), scene.logger.text())
        assertNothingSecret(scene)
    }

    @ParameterizedTest
    @EnumSource(CloseWindow::class)
    fun `a change that Valkey accepts in that window logs nothing`(window: CloseWindow) {
        val scene = Scene(window)
        val writing = scene.write("secret-key")

        scene.close {
            scene.store.stopFailing(L2Op.DELETE)
            assertEquals("secret-value", writing.end())
        }

        assertEquals(0, scene.closeWarnings())
        assertEquals(emptyList<String>(), scene.afterCloseLines(), scene.logger.text())
        assertNothingSecret(scene)
    }
}
