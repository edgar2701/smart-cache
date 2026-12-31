// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.OutageLimits
import kotlinx.coroutines.Job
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

    /**
     * The next recovery, or the first one after a lost notice in normal mode: its `DEL` for key 1 is under way while
     * [meanwhile] runs, and then gets no answer, so the recovery fails and puts keys back.
     */
    private suspend fun TestScope.delOfTheRecoveryUnanswered(
        notices: Notices,
        meanwhile: suspend () -> Unit,
    ) {
        val scene = notices.scene
        val del = Gate()
        var hold = true
        scene.env.l2.hook = { op, _ ->
            if (op == L2Op.DELETE && hold) {
                hold = false
                del.pass()
                throw InMemoryL2Store.unavailable()
            }
        }
        try {
            scene.comeBack()
            assertTrue(del.reached.isCompleted, "the DEL of the recovery is under way")
            meanwhile()
            del.release.complete(Unit)
            step(2.seconds)
            assertTrue(scene.caches.isInOutage())
        } finally {
            del.release.complete(Unit)
        }
    }

    /**
     * The first recovery deletes key 1, which is pending, and its notice gets no answer: only its notice is left, and the
     * instance stays down.
     */
    private fun onlyTheNoticeLeft(notices: Notices) {
        val scene = notices.scene
        notices.bus.failure = InMemoryL2Store.unavailable()
        scene.comeBack()
        assertTrue(scene.caches.isInOutage(), "the notice got no answer")
        assertEquals(1, scene.caches.pendingCount(), "the key is put back")
    }

    @Test
    fun `a key with only its notice left does not count when the next DEL gets no answer with the limit full`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.goDown()
                scene.invalidate(1)
                onlyTheNoticeLeft(notices)

                delOfTheRecoveryUnanswered(notices) { scene.fill() }

                assertEquals(emptyList<Changes>(), scene.newEvents())
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    @Test
    fun `a key whose notice failed in normal mode does not count when its DEL gets no answer with the limit full`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                notices.bus.failure = InMemoryL2Store.unavailable()
                scene.invalidate(1)
                assertTrue(scene.caches.isInOutage(), "the notice got no answer")
                assertEquals(1, scene.caches.pendingCount())

                delOfTheRecoveryUnanswered(notices) { scene.fill() }

                assertEquals(emptyList<Changes>(), scene.newEvents())
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    @Test
    fun `a refused key with only its notice left counts deleted once, also when a later DEL does not fit`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.refusedAndDown(this)
                onlyTheNoticeLeft(notices)
                assertEquals(listOf(Changes(deleted = 1)), scene.newEvents())

                delOfTheRecoveryUnanswered(notices) { scene.fill() }

                assertEquals(emptyList<Changes>(), scene.newEvents())
                assertBalanced(scene.events)
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    /**
     * The notice of key 1 is lost while the recovery runs, so the switch to normal mode leaves it leftover, and a new
     * outage moves it back to pending before its `DEL` succeeds: another read finds out, or ([byItsDel]) that `DEL` gets
     * no answer. Then the `DEL` of the next recovery gets none either, with the limit full.
     */
    private suspend fun TestScope.noticeOnlyThroughLeftover(byItsDel: Boolean) {
        val notices = Notices(this)
        notices.scene.use { scene ->
            val notice = Gate()
            val retry = Gate()
            var held = false
            try {
                notices.bus.gate = notice
                val changing = async { scene.invalidate(1) }
                runCurrent()
                assertTrue(notice.reached.isCompleted, "the DEL is accepted and the notice is under way")
                scene.goDown()
                assertEquals(0, scene.caches.pendingCount())
                scene.duringRecovery = {
                    notices.bus.failure = InMemoryL2Store.unavailable()
                    notice.release.complete(Unit)
                    changing.await()
                    assertEquals(1, scene.caches.pendingCount(), "noted while the recovery runs")
                }
                scene.env.l2.hook = { op, _ ->
                    if (op == L2Op.DELETE && !held) {
                        held = true
                        retry.pass()
                        throw InMemoryL2Store.unavailable()
                    }
                }
                scene.comeBack()
                assertEquals(false, scene.caches.isInOutage())
                assertTrue(retry.reached.isCompleted, "the leftover key is being deleted again")
                notices.bus.failure = null
                if (byItsDel) {
                    retry.release.complete(Unit)
                    runCurrent()
                } else {
                    scene.goDown(998)
                }
                assertTrue(scene.caches.isInOutage())
                assertEquals(1, scene.caches.pendingCount(), "the new outage moves it back to pending")

                delOfTheRecoveryUnanswered(notices) { scene.fill() }

                assertEquals(emptyList<Changes>(), scene.newEvents())
                scene.assertNothingKeptAboveTheLimit()
            } finally {
                notice.release.complete(Unit)
                retry.release.complete(Unit)
            }
        }
    }

    @Test
    fun `a key with only its notice left that was leftover before a new outage does not count`() =
        runTest { noticeOnlyThroughLeftover(byItsDel = false) }

    @Test
    fun `a key with only its notice left whose leftover DEL gets no answer does not count`() =
        runTest { noticeOnlyThroughLeftover(byItsDel = true) }

    @Test
    fun `a new change that is kept ends the notice-only state, and the key is untracked when it does not fit`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.goDown()
                scene.invalidate(1)
                onlyTheNoticeLeft(notices)
                scene.invalidate(1)
                assertEquals(1, scene.caches.pendingCount(), "the new change fits")

                delOfTheRecoveryUnanswered(notices) { scene.fill() }

                assertEquals(listOf(Changes(untracked = 1)), scene.newEvents())
                assertBalanced(scene.events, neverRefused = mapOf("users" to 1L))
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    @Test
    fun `a change with the limit full while the DEL of a notice-only key is under way is untracked only once`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.goDown()
                scene.invalidate(1)
                onlyTheNoticeLeft(notices)

                delOfTheRecoveryUnanswered(notices) {
                    scene.fill()
                    scene.invalidate(1)
                }

                assertEquals(Changes(untracked = 1), total(scene.newEvents()))
                assertBalanced(scene.events, neverRefused = mapOf("users" to 1L))
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    @Test
    fun `a change kept while the DEL of a notice-only key is under way ends the notice-only state`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.goDown()
                scene.invalidate(1)
                onlyTheNoticeLeft(notices)

                // The new change takes one place of the limit, so one filler fewer fills it.
                delOfTheRecoveryUnanswered(notices) {
                    scene.invalidate(1)
                    scene.fill(extra = -1)
                }
                assertEquals(emptyList<Changes>(), scene.newEvents(), "the key is kept, so nothing is lost yet")

                // The next recovery holds key 1 and the fillers; the same fillers fill the limit again meanwhile.
                notices.store.refusing = false
                delOfTheRecoveryUnanswered(notices) { scene.fill() }

                assertEquals(listOf(Changes(untracked = 1)), scene.newEvents())
                assertBalanced(scene.events, neverRefused = mapOf("users" to 1L))
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    @Test
    fun `a notice-only key whose next DEL is refused is an ordinary refused key from then on`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.goDown()
                scene.invalidate(1)
                onlyTheNoticeLeft(notices)
                var refusals = 1
                scene.env.l2.hook = { op, _ ->
                    if (op == L2Op.DELETE && refusals > 0) {
                        refusals--
                        throw InMemoryL2Store.rejected()
                    }
                }
                scene.comeBack()
                assertTrue(scene.caches.isInOutage(), "the notice got no answer again")
                assertEquals(1, scene.caches.pendingCount())
                assertEquals(listOf(Changes(refused = 1, waiting = 1, reason = REFUSAL)), scene.newEvents())

                delOfTheRecoveryUnanswered(notices) { scene.fill() }

                assertEquals(listOf(Changes(untracked = 1)), scene.newEvents())
                assertBalanced(scene.events)
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    /**
     * The later change is kept, which by itself ends a notice-only state: this does not show that the recovery forgets
     * that state, only that the change is counted when it does not fit.
     */
    @Test
    fun `a change kept after a notice-only key was recovered is untracked when it does not fit`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                scene.goDown()
                scene.invalidate(1)
                noticeLostAndTriedAgain(notices) { assertEquals(emptyList<Changes>(), scene.newEvents()) }
                step(2.seconds)

                scene.goDown(998)
                scene.invalidate(1)
                delOfTheRecoveryUnanswered(notices) { scene.fill() }

                assertEquals(listOf(Changes(untracked = 1)), scene.newEvents())
                assertBalanced(scene.events, neverRefused = mapOf("users" to 1L))
                scene.assertNothingKeptAboveTheLimit()
            }
        }

    /**
     * Change A of key 1 was accepted by Valkey and its notice is held at [notice] when an outage starts; change B is then
     * noted as pending. B has not reached Valkey.
     */
    private suspend fun TestScope.secondChangeWhileTheNoticeOfTheFirstIsHeld(
        notices: Notices,
        notice: Gate,
    ): Job {
        val scene = notices.scene
        notices.bus.gate = notice
        val changeA = async { scene.invalidate(1) }
        runCurrent()
        assertTrue(notice.reached.isCompleted, "the DEL of A is accepted and its notice is under way")
        scene.goDown()
        scene.invalidate(1)
        assertEquals(1, scene.caches.pendingCount(), "B is pending")
        return changeA
    }

    /** The notice of A gets no answer now. */
    private suspend fun loseTheHeldNotice(
        notices: Notices,
        notice: Gate,
        changeA: Job,
    ) {
        notices.bus.failure = InMemoryL2Store.unavailable()
        notice.release.complete(Unit)
        changeA.join()
    }

    @Test
    fun `a lost notice of an earlier change does not make notice-only the key that the recovery is deleting`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                val notice = Gate()
                try {
                    val changeA = secondChangeWhileTheNoticeOfTheFirstIsHeld(notices, notice)
                    delOfTheRecoveryUnanswered(notices) { loseTheHeldNotice(notices, notice, changeA) }
                    assertEquals(emptyList<Changes>(), scene.newEvents())
                    assertEquals(1, scene.caches.pendingCount(), "B is put back")

                    delOfTheRecoveryUnanswered(notices) { scene.fill() }

                    assertEquals(listOf(Changes(untracked = 1)), scene.newEvents(), "B is lost")
                    assertBalanced(scene.events, neverRefused = mapOf("users" to 1L))
                    scene.assertNothingKeptAboveTheLimit()
                } finally {
                    notice.release.complete(Unit)
                }
            }
        }

    @Test
    fun `a lost notice of an earlier change does not make notice-only a key whose DEL was refused`() =
        runTest {
            val notices = Notices(this)
            notices.scene.use { scene ->
                val notice = Gate()
                val noticeOfTheRecovery = Gate()
                try {
                    val changeA = secondChangeWhileTheNoticeOfTheFirstIsHeld(notices, notice)
                    var refusals = 1
                    scene.env.l2.hook = { op, _ ->
                        if (op == L2Op.DELETE && refusals > 0) {
                            refusals--
                            throw InMemoryL2Store.rejected()
                        }
                    }
                    // The recovery stays on its own notice: the key is undeleted and the instance still down.
                    notices.bus.gate = noticeOfTheRecovery
                    scene.comeBack()
                    assertTrue(noticeOfTheRecovery.reached.isCompleted, "the DEL of the recovery was refused")
                    assertEquals(listOf(Changes(refused = 1, waiting = 1, reason = REFUSAL)), scene.newEvents())
                    assertEquals(0, scene.caches.pendingCount())

                    loseTheHeldNotice(notices, notice, changeA)
                    noticeOfTheRecovery.release.complete(Unit)
                    step(2.seconds)
                    assertTrue(scene.caches.isInOutage(), "the notice of the recovery got no answer either")
                    assertEquals(1, scene.caches.pendingCount())

                    delOfTheRecoveryUnanswered(notices) { scene.fill() }

                    assertEquals(listOf(Changes(untracked = 1)), scene.newEvents())
                    assertBalanced(scene.events)
                    scene.assertNothingKeptAboveTheLimit()
                } finally {
                    notice.release.complete(Unit)
                    noticeOfTheRecovery.release.complete(Unit)
                }
            }
        }
}
