// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.OutageLimits
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.time.Duration.Companion.seconds

/**
 * Task 12.3 when the recovery deleted a key, or got it refused, and then fails on its notice, with or without room to put
 * the key back.
 */
@Timeout(300)
internal class RefusedEventsNoticeTest {
    private val limit = OutageLimits.PENDING_LIMIT.toLong()

    /** A `tiered` scene with more keys than the limit, whose notices and fillers a test can control. */
    private class Notices(
        test: TestScope,
    ) {
        lateinit var bus: NoticeBus
        lateinit var store: FillerStore
        val scene =
            EventsScene(
                test,
                RefusedMode.TIERED,
                wrapStore = { inner -> FillerStore(inner).also { store = it } },
                wrapBus = { inner -> NoticeBus(inner).also { bus = it } },
            )

        fun announced(): Int =
            scene.env.hub.published
                .count { it.second.endsWith("\n1") }
    }

    /**
     * The recovery deleted key 1, and while its notice is under way the limit fills up. The notice gets no answer, so the
     * recovery fails and puts keys back: there is no room for key 1, which is dropped, and its notice with it (§3.3).
     */
    private suspend fun TestScope.noticeLostWithTheLimitFilled(notices: Notices) {
        val scene = notices.scene
        val notice = Gate()
        notices.bus.gate = notice
        try {
            scene.comeBack()
            assertTrue(notice.reached.isCompleted, "the notice of the recovery is under way")
            scene.fill()
            notices.bus.failure = InMemoryL2Store.unavailable()
            notice.release.complete(Unit)
            step(2.seconds)
            assertTrue(scene.caches.isInOutage())
        } finally {
            notice.release.complete(Unit)
        }
    }

    /** The warning of `close()` counts every key that is still tracked: none above the limit. */
    private fun EventsScene.assertNothingKeptAboveTheLimit() {
        caches.close()
        assertTrue(
            env.warnings().any { "Closing with ${OutageLimits.PENDING_LIMIT} changed keys" in it },
            env.warnings().joinToString("\n"),
        )
    }

    @Test
    fun `a key never refused that was deleted does not count when its lost notice finds the limit full`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.goDown()
                scene.invalidate(1)

                noticeLostWithTheLimitFilled(notices)

                assertEquals(emptyList<Changes>(), scene.newEvents())
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    @Test
    fun `a refused key that was deleted counts only deleted when its lost notice finds the limit full`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.refusedAndDown(this)

                noticeLostWithTheLimitFilled(notices)

                assertEquals(listOf(Changes(deleted = 1)), scene.newEvents())
                assertBalanced(scene.events)
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    /**
     * Without the limit full: the recovery deleted key 1, its notice gets no answer and the recovery fails. The key is put
     * back, and the next recovery publishes the notice.
     */
    private suspend fun TestScope.noticeLostAndTriedAgain(
        notices: Notices,
        atFailure: () -> Unit,
    ) {
        val scene = notices.scene
        // A change refused in normal mode published its own notice.
        val before = notices.announced()
        notices.bus.failure = InMemoryL2Store.unavailable()
        scene.comeBack()
        assertTrue(scene.caches.isInOutage(), "the notice got no answer")
        assertEquals(1, scene.caches.pendingCount(), "the key is put back")
        assertEquals(before, notices.announced())
        atFailure()

        notices.bus.failure = null
        scene.comeBack()

        assertEquals(false, scene.caches.isInOutage())
        assertEquals(before + 1, notices.announced(), "the next recovery publishes its notice")
    }

    @Test
    fun `a key never refused whose notice of the recovery is tried again counts nothing`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.goDown()
                scene.invalidate(1)

                noticeLostAndTriedAgain(notices) { assertEquals(emptyList<Changes>(), scene.newEvents()) }

                step(2.seconds)
                assertEquals(emptyList<Changes>(), scene.newEvents())
            }
        }

    @Test
    fun `a refused key whose notice of the recovery is tried again counts deleted once`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.refusedAndDown(this)

                noticeLostAndTriedAgain(notices) { assertEquals(listOf(Changes(deleted = 1)), scene.newEvents()) }

                step(2.seconds)
                assertEquals(emptyList<Changes>(), scene.newEvents())
                assertBalanced(scene.events)
            }
        }

    /**
     * The limit fills up while the `DEL` of the recovery for key 1 is under way; Valkey refuses it, and then its notice
     * gets no answer.
     */
    private suspend fun TestScope.refusedAndNoticeLostWithTheLimitFilled(notices: Notices) {
        val scene = notices.scene
        val del = Gate()
        var hold = true
        scene.env.l2.hook = { op, _ ->
            if (op == L2Op.DELETE && hold) {
                hold = false
                del.pass()
                throw InMemoryL2Store.rejected()
            }
        }
        try {
            scene.comeBack()
            assertTrue(del.reached.isCompleted, "the DEL of the recovery is under way")
            scene.fill()
            notices.bus.failure = InMemoryL2Store.unavailable()
            del.release.complete(Unit)
            step(2.seconds)
            assertTrue(scene.caches.isInOutage())
        } finally {
            del.release.complete(Unit)
        }
    }

    @Test
    fun `a refused key refused again that does not fit is untracked once, although its notice is lost too`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.refusedAndDown(this)

                refusedAndNoticeLostWithTheLimitFilled(notices)

                assertEquals(Changes(untracked = 1, reason = REFUSAL), total(scene.newEvents()))
                assertBalanced(scene.events)
            }
        }

    @Test
    fun `a key first refused by the recovery that does not fit counts once, although its notice is lost too`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.goDown()
                scene.invalidate(1)

                refusedAndNoticeLostWithTheLimitFilled(notices)

                assertEquals(Changes(refused = 1, untracked = 1, reason = REFUSAL), total(scene.newEvents()))
                assertBalanced(scene.events)
            }
        }

    @Test
    fun `an old order refused after the recovery deleted its key, with the limit full, counts refused and untracked`() =
        runTest {
            val notices = Notices(this)
            val scene = notices.scene
            val order = Gate()
            val notice = Gate()
            val hold = Gate()
            var deletes = 0
            scene.env.l2.hook = { op, _ ->
                if (op == L2Op.DELETE && ++deletes == 1) {
                    order.pass()
                    throw InMemoryL2Store.rejected()
                }
            }
            scene.use {
                try {
                    val changing = async { scene.invalidate(1) }
                    runCurrent()
                    scene.goDown()
                    scene.invalidate(1)
                    notices.bus.gate = notice
                    // The recovery stays before its step 2: 100 000 leftover keys are not needed for this test.
                    scene.duringRecovery = { hold.pass() }
                    scene.comeBack()
                    assertTrue(notice.reached.isCompleted, "the recovery deleted the key and publishes its notice")
                    scene.fill()

                    order.release.complete(Unit)
                    changing.await()
                    notice.release.complete(Unit)
                    step(2.seconds)

                    assertTrue(hold.reached.isCompleted, "the recovery is done with the key")
                    val events = scene.newEvents()
                    assertEquals(Changes(refused = 1, untracked = 1, reason = REFUSAL), total(events), "$events")
                    assertBalanced(scene.events)
                } finally {
                    order.release.complete(Unit)
                    notice.release.complete(Unit)
                    hold.release.complete(Unit)
                }
            }
        }
}
