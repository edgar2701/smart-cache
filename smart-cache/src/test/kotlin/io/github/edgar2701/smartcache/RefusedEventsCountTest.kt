// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The table of task 12.3 of §7: what each transition of a key counts, up to the limit of the tracked keys, which is in
 * [RefusedEventsLimitTest] (and `close()` in [RefusedEventsCloseTest]).
 */
@Timeout(120)
internal class RefusedEventsCountTest {
    private fun refusedOne() = Changes(refused = 1, waiting = 1, reason = REFUSAL)

    private fun deletedOne(reason: String? = null) = Changes(deleted = 1, reason = reason)

    /** [body] in a scene that is closed also when it fails: a probe or a retry left alive would not let `runTest` end. */
    private fun scenario(
        mode: RefusedMode,
        life: Duration = 10.minutes,
        body: suspend TestScope.(EventsScene) -> Unit,
    ) = runTest {
        EventsScene(this, mode, life = life).use { scene ->
            body(scene)
            assertBalanced(scene.events)
        }
    }

    // Refused, in normal mode or in an outage.

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a refusal in normal mode counts refused and waiting, and is reported at once`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.env.refusals = 1

            scene.invalidate(1)

            assertEquals(listOf(refusedOne()), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a refusal that arrives with the instance already in outage mode counts too`(mode: RefusedMode) =
        scenario(mode) { scene ->
            val gate = Gate()
            var hold = true
            scene.env.l2.hook = { op, _ ->
                if (op == L2Op.DELETE && hold) {
                    hold = false
                    gate.pass()
                    throw InMemoryL2Store.rejected()
                }
            }
            val changing = async { scene.invalidate(1) }
            runCurrent()
            scene.goDown()

            gate.release.complete(Unit)
            changing.await()

            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(1.seconds)
            scene.comeBack()
            assertEquals(listOf(deletedOne()), scene.newEvents(), "the recovery deletes it")
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a DEL that the recovery gets refused counts its key as refused`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.goDown()
            scene.invalidate(1)
            step(1.seconds)
            assertEquals(emptyList<Changes>(), scene.newEvents(), "pending, never refused")
            scene.env.refusals = 1

            scene.comeBack()

            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(5.seconds)
            assertEquals(listOf(deletedOne()), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a leftover DEL that Valkey refuses counts its key as refused`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.goDown()
            scene.duringRecovery = {
                scene.invalidate(7)
                scene.env.refusals = 1
            }

            scene.comeBack()

            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(5.seconds)
            assertEquals(listOf(deletedOne()), scene.newEvents())
        }

    // Refused again, or changed again while it waits.

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a key refused or changed again while it waits counts nothing`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.env.refusals = Int.MAX_VALUE
            scene.env.setRefusals = Int.MAX_VALUE
            scene.invalidate(1)
            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(1.seconds)

            scene.invalidate(1)
            scene.put(1)
            runCatching { scene.users.write(1) { } }
            step(12.seconds)

            assertTrue(scene.env.dels(1) > 3, "retried: ${scene.env.l2.events}")
            assertEquals(emptyList<Changes>(), scene.newEvents())
            scene.goDown()
            scene.invalidate(1)
            scene.put(1)
            step(1.seconds)
            assertEquals(emptyList<Changes>(), scene.newEvents(), "changed again in an outage")
        }

    // Moved to pending by an outage, or put back by a recovery that fails.

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `an outage and a recovery that fails halfway count nothing`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.env.refusals = 1
            scene.invalidate(1)
            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(1.seconds)

            scene.goDown()
            scene.env.l2.failAll(L2Op.DELETE)
            scene.env.l2.stopFailing(L2Op.PROBE)
            step(5.seconds)
            step(5.seconds)

            assertTrue(scene.caches.isInOutage(), "the DEL of the recovery gets no answer")
            assertEquals(emptyList<Changes>(), scene.newEvents())
            scene.comeBack()
            assertEquals(listOf(deletedOne()), scene.newEvents())
        }

    // Its DEL or SET succeeds: a retry, a later change or a recovery.

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a retry that succeeds counts deleted`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.env.refusals = 1
            scene.invalidate(1)
            assertEquals(listOf(refusedOne()), scene.newEvents())

            step(5.seconds)

            assertEquals(listOf(deletedOne()), scene.newEvents())
            step(30.seconds)
            assertEquals(emptyList<Changes>(), scene.newEvents())
        }

    /** The later change that succeeds. */
    internal enum class Later { INVALIDATE, PUT, WRITE }

    internal data class LaterCase(
        val mode: RefusedMode,
        val change: Later,
    )

    private suspend fun apply(
        users: SmartCache<Long, UserDto>,
        change: Later,
    ) {
        when (change) {
            Later.INVALIDATE -> users.invalidate(1)
            Later.PUT -> users.put(1, UserDto("1", "later"))
            Later.WRITE -> users.write(1) { }
        }
    }

    @ParameterizedTest
    @MethodSource("laterCases")
    internal fun `a later change that succeeds counts deleted`(case: LaterCase) =
        scenario(case.mode) { scene ->
            scene.env.refusals = 1
            scene.invalidate(1)
            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(1.seconds)

            apply(scene.users, case.change)

            assertEquals(listOf(deletedOne()), scene.newEvents())
            step(30.seconds)
            assertEquals(emptyList<Changes>(), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a recovery that deletes a refused key counts deleted`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.env.refusals = 1
            scene.invalidate(1)
            step(1.seconds)
            scene.goDown()
            assertEquals(listOf(refusedOne()), scene.newEvents())

            scene.comeBack()

            assertEquals(listOf(deletedOne()), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a refused key that becomes leftover counts deleted once when its DEL succeeds`(mode: RefusedMode) =
        scenario(mode) { scene ->
            scene.env.refusals = 1
            scene.invalidate(1)
            step(1.seconds)
            scene.goDown()
            // Step 1 gets it refused again, and it is changed once more before the switch.
            scene.env.refusals = 1
            scene.duringRecovery = { scene.invalidate(1) }

            scene.comeBack()

            assertEquals(listOf(refusedOne(), deletedOne(REFUSAL)), scene.newEvents())
            step(30.seconds)
            assertEquals(emptyList<Changes>(), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a retry that succeeds while the instance is down counts nothing until the recovery`(mode: RefusedMode) =
        scenario(mode) { scene ->
            val gate = Gate()
            var deletes = 0
            scene.env.l2.hook = { op, _ ->
                if (op == L2Op.DELETE) {
                    when (++deletes) {
                        1 -> throw InMemoryL2Store.rejected()

                        // The outage cancels the retry loop: the DEL under way still succeeds, as one of GLIDE would.
                        2 -> withContext(NonCancellable) { gate.pass() }
                    }
                }
            }
            scene.invalidate(1)
            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(5.seconds)
            assertTrue(gate.reached.isCompleted, "the retry is under way")
            scene.goDown()

            gate.release.complete(Unit)
            step(1.seconds)

            assertEquals(emptyList<Changes>(), scene.newEvents(), "the key stays pending")
            scene.comeBack()
            assertEquals(listOf(deletedOne()), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a later change that succeeds while the instance is down counts nothing until the recovery`(mode: RefusedMode) =
        scenario(mode) { scene ->
            val gate = Gate()
            var deletes = 0
            scene.env.l2.hook = { op, _ ->
                if (op == L2Op.DELETE) {
                    when (++deletes) {
                        1 -> throw InMemoryL2Store.rejected()
                        2 -> gate.pass()
                    }
                }
            }
            scene.invalidate(1)
            step(1.seconds)
            val changing = async { scene.users.invalidate(1) }
            runCurrent()
            scene.goDown()

            gate.release.complete(Unit)
            changing.await()
            step(1.seconds)

            assertEquals(listOf(refusedOne()), scene.newEvents())
            scene.comeBack()
            assertEquals(listOf(deletedOne()), scene.newEvents())
        }

    // Its ttl passes.

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a refused key whose ttl passes counts expired, with the reason of the refused retries`(mode: RefusedMode) =
        scenario(mode, life = 10.seconds) { scene ->
            scene.env.refusals = Int.MAX_VALUE
            scene.invalidate(1)
            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(10.seconds - 1.milliseconds)
            assertEquals(emptyList<Changes>(), scene.newEvents(), "a refused retry counts nothing and causes no event")

            step(1.milliseconds)

            assertEquals(listOf(Changes(expired = 1, reason = REFUSAL)), scene.newEvents())
            step(30.seconds)
            assertEquals(emptyList<Changes>(), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a refused leftover key whose ttl passes counts expired`(mode: RefusedMode) =
        scenario(mode, life = 10.seconds) { scene ->
            var broken = false
            var refuse = true
            scene.env.l2.hook = { op, _ ->
                if (op == L2Op.DELETE) {
                    if (broken) throw IllegalStateException("broken")
                    if (refuse) {
                        refuse = false
                        throw InMemoryL2Store.rejected()
                    }
                }
            }
            scene.invalidate(1)
            step(1.seconds)
            scene.goDown()
            refuse = true
            scene.duringRecovery = {
                scene.invalidate(1)
                broken = true
            }

            scene.comeBack()
            step(30.seconds)

            val events = scene.newEvents()
            assertEquals(refusedOne(), events.first())
            assertEquals(Changes(expired = 1), events.drop(1).single().copy(reason = null))
        }

    // Pending or leftover, never refused.

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `pending and leftover keys never refused count nothing, deleted or expired`(mode: RefusedMode) =
        scenario(mode, life = 10.seconds) { scene ->
            scene.env.l2.hook = { op, key ->
                if (op == L2Op.DELETE && key == "app:users:8") throw IllegalStateException("broken")
            }
            scene.goDown()
            scene.invalidate(1)
            scene.put(2)
            scene.duringRecovery = {
                scene.invalidate(7)
                scene.invalidate(8)
            }

            scene.comeBack()
            step(30.seconds)

            assertEquals(emptyList<Changes>(), scene.newEvents())
            assertTrue(scene.env.dels(1) == 1 && scene.env.dels(7) == 1, "${scene.env.l2.events}")
        }

    // Retries and recovery that fail with something that is not an L2StoreException.

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `a retry that fails with another exception counts nothing and keeps the key`(mode: RefusedMode) =
        scenario(mode) { scene ->
            var deletes = 0
            scene.env.l2.hook = { op, _ ->
                if (op == L2Op.DELETE) {
                    when (++deletes) {
                        1 -> throw InMemoryL2Store.rejected()
                        2 -> throw IllegalStateException("broken")
                    }
                }
            }
            scene.invalidate(1)
            assertEquals(listOf(refusedOne()), scene.newEvents())

            step(5.seconds)

            assertEquals(emptyList<Changes>(), scene.newEvents())
            step(5.seconds)
            assertEquals(listOf(Changes(deleted = 1)), scene.newEvents().map { it.copy(reason = null) })
        }

    // The reason: the last refusal since the previous event, those that count nothing included.

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the reason of a refused retry goes in the next event, and is null once nothing was refused`(mode: RefusedMode) =
        scenario(mode) { scene ->
            var deletes = 0
            scene.env.l2.hook = { op, _ ->
                if (op == L2Op.DELETE) {
                    when (++deletes) {
                        1 -> throw InMemoryL2Store.rejected()
                        2 -> throw InMemoryL2Store.rejected("ReadOnlyException")
                    }
                }
            }
            scene.invalidate(1)
            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(5.seconds)
            assertEquals(emptyList<Changes>(), scene.newEvents(), "a refusal that counts nothing causes no event")

            step(1.seconds)
            scene.users.invalidate(1)

            assertEquals(listOf(deletedOne("ReadOnlyException")), scene.newEvents())
            step(1.seconds)
            scene.env.refusals = 1
            scene.env.l2.hook = { op, _ -> scene.env.refuse(op) }
            scene.invalidate(2)
            assertEquals(listOf(refusedOne()), scene.newEvents())
            step(5.seconds)
            assertEquals(listOf(deletedOne()), scene.newEvents(), "no refusal since the previous event")
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the reason of a refusal of the recovery that counts nothing goes in the next event`(mode: RefusedMode) =
        scenario(mode) { scene ->
            var refusal: String? = REFUSAL
            scene.env.l2.hook = { op, _ ->
                if (op == L2Op.DELETE) {
                    refusal?.let {
                        refusal = null
                        throw InMemoryL2Store.rejected(it)
                    }
                }
            }
            scene.invalidate(1)
            step(1.seconds)
            scene.goDown()
            assertEquals(listOf(refusedOne()), scene.newEvents())
            refusal = "ReadOnlyException"

            scene.comeBack()

            assertEquals(emptyList<Changes>(), scene.newEvents())
            step(5.seconds)
            assertEquals(listOf(deletedOne("ReadOnlyException")), scene.newEvents())
        }

    @ParameterizedTest
    @EnumSource(value = RefusedMode::class, names = ["TIERED", "REMOTE"])
    fun `the reason is that of the last refusal of the second`(mode: RefusedMode) =
        scenario(mode) { scene ->
            var reason = REFUSAL
            scene.env.l2.hook = { op, _ -> if (op == L2Op.DELETE) throw InMemoryL2Store.rejected(reason) }
            scene.invalidate(1)
            assertEquals(listOf(refusedOne()), scene.newEvents())

            reason = "FirstException"
            scene.invalidate(2)
            reason = "LastException"
            scene.invalidate(3)
            step(1.seconds)

            assertEquals(listOf(Changes(refused = 2, waiting = 3, reason = "LastException")), scene.newEvents())
            scene.env.l2.hook = { _, _ -> }
            step(5.seconds)
        }

    internal companion object {
        @JvmStatic
        fun laterCases(): List<LaterCase> =
            listOf(RefusedMode.TIERED, RefusedMode.REMOTE).flatMap { mode -> Later.entries.map { LaterCase(mode, it) } }
    }
}
