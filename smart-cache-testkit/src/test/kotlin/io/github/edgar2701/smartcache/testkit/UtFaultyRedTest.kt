// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.testkit

import io.github.edgar2701.smartcache.assertThrowsSuspend
import io.github.edgar2701.smartcache.spi.SetMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

// UT-FAULTY (ACCEPTANCE-TESTS.md; PLAN T-3.3, PLAN-DEFECT-004). Prueba en rojo: la primera llamada, addRule, falla con
// TODO("T-3.3"). Resultados esperados por regla (PLAN-DEFECT-004, propuesta aplicada):
//   Delay(ms)          cada operación tarda al menos ms.
//   Fail(msg)          set lanza IOException(msg) y no escribe.
//   DropNth(n)         el n-ésimo set (1-based) no se aplica; los demás sí.
//   ReturnNotApplied   set con IF_ABSENT devuelve false y no escribe.
//   Duplicate(n)       el n-ésimo mensaje se entrega dos veces.
//   Reorder(n)         los mensajes n y n+1 se entregan en orden inverso.
//   Pause / Resume     con Pause no hay entregas; con Resume se entregan los retenidos.
//   CutSubscription / RestoreSubscription  el suscriptor no recibe mientras está cortado.
//   InjectPayload(b)   el mensaje entregado lleva el payload b.
//   Hook(action)       action se ejecuta antes de entregar el mensaje.
// Las entregas esperadas se esperan con sondeo acotado (5 s, PLAN §9.4: sin retardos fijos para los positivos); los casos negativos
// («no se entrega») conservan una espera corta, que solo puede dar un falso verde, nunca un falso rojo.
@Suppress("ktlint:standard:function-naming")
class UtFaultyRedTest {
    private fun store(rule: FaultRule): FaultyL2Store = FaultyL2Store(InMemoryL2Store()).also { it.addRule(rule) }

    private suspend fun awaitUntil(
        message: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition() && System.nanoTime() < deadline) delay(5)
        assertTrue(condition(), message)
    }

    private fun bus(rule: FaultRule): FaultyBus = FaultyBus(InMemoryBusHub().newBus()).also { it.addRule(rule) }

    @Tag("UT-FAULTY")
    @Tag("RED")
    @Test
    fun UT_FAULTY_eachRuleHasItsExpectedEffect() =
        runBlocking {
            // Primera llamada: TODO("T-3.3") de addRule, fuera de cualquier aserción.
            store(FaultRule.Delay(50))

            // Delay: cada operación tarda al menos 50 ms.
            val delayed = store(FaultRule.Delay(50))
            val started = System.nanoTime()
            delayed.set("k", byteArrayOf(1), 60_000L, SetMode.ALWAYS)
            assertTrue((System.nanoTime() - started) / 1_000_000 >= 50, "Delay(50) debe retrasar la operación")

            // Fail: set lanza IOException(message) y no escribe.
            val failingDelegate = InMemoryL2Store()
            val failing = FaultyL2Store(failingDelegate).also { it.addRule(FaultRule.Fail("boom")) }
            val error = assertThrowsSuspend<IOException> { failing.set("k", byteArrayOf(1), 60_000L, SetMode.ALWAYS) }
            assertEquals("boom", error.message)
            assertNull(failingDelegate.get("k"))

            // DropNth(2): el segundo set no se aplica; el primero y el tercero sí.
            val dropDelegate = InMemoryL2Store()
            val dropping = FaultyL2Store(dropDelegate).also { it.addRule(FaultRule.DropNth(2)) }
            dropping.set("a", byteArrayOf(1), 60_000L, SetMode.ALWAYS)
            dropping.set("b", byteArrayOf(2), 60_000L, SetMode.ALWAYS)
            dropping.set("c", byteArrayOf(3), 60_000L, SetMode.ALWAYS)
            assertNotNull(dropDelegate.get("a"))
            assertNull(dropDelegate.get("b"))
            assertNotNull(dropDelegate.get("c"))

            // ReturnNotApplied: set con IF_ABSENT devuelve false y no escribe.
            val notAppliedDelegate = InMemoryL2Store()
            val notApplied = FaultyL2Store(notAppliedDelegate).also { it.addRule(FaultRule.ReturnNotApplied) }
            assertFalse(notApplied.set("k", byteArrayOf(1), 60_000L, SetMode.IF_ABSENT))
            assertNull(notAppliedDelegate.get("k"))

            // Duplicate(1): el primer mensaje llega dos veces.
            val duplicated = CopyOnWriteArrayList<ByteArray>()
            val duplicateBus = bus(FaultRule.Duplicate(1))
            duplicateBus.start { duplicated.add(it) }
            duplicateBus.publish(byteArrayOf(7))
            awaitUntil("Duplicate(1) entrega dos veces") { duplicated.size >= 2 }
            assertEquals(2, duplicated.size, "Duplicate(1) debe entregar el primer mensaje dos veces")

            // Reorder(1): los mensajes 1 y 2 llegan en orden inverso.
            val reordered = CopyOnWriteArrayList<Byte>()
            val reorderBus = bus(FaultRule.Reorder(1))
            reorderBus.start { reordered.add(it[0]) }
            reorderBus.publish(byteArrayOf(1))
            reorderBus.publish(byteArrayOf(2))
            awaitUntil("Reorder(1) entrega los dos mensajes") { reordered.size >= 2 }
            assertEquals(listOf<Byte>(2, 1), reordered.toList())

            // Pause / Resume: con Pause no hay entregas; al reanudar llegan los retenidos.
            val paused = CopyOnWriteArrayList<Byte>()
            val pauseBus = bus(FaultRule.Pause())
            pauseBus.start { paused.add(it[0]) }
            pauseBus.publish(byteArrayOf(1))
            delay(100)
            assertTrue(paused.isEmpty(), "Pause no debe entregar")
            pauseBus.addRule(FaultRule.Resume)
            awaitUntil("Resume entrega los retenidos") { paused.isNotEmpty() }
            assertEquals(listOf<Byte>(1), paused.toList())

            // CutSubscription / RestoreSubscription: el suscriptor no recibe mientras está cortado.
            val cut = CopyOnWriteArrayList<Byte>()
            val cutBus = bus(FaultRule.CutSubscription)
            cutBus.start { cut.add(it[0]) }
            cutBus.publish(byteArrayOf(1))
            delay(100)
            assertTrue(cut.isEmpty(), "CutSubscription no debe entregar")
            cutBus.addRule(FaultRule.RestoreSubscription)
            cutBus.publish(byteArrayOf(2))
            awaitUntil("RestoreSubscription restablece la entrega") { cut.isNotEmpty() }
            assertEquals(listOf<Byte>(2), cut.toList())

            // InjectPayload: el mensaje entregado lleva el payload inyectado.
            val injected = CopyOnWriteArrayList<ByteArray>()
            val injectBus = bus(FaultRule.InjectPayload(byteArrayOf(9, 9)))
            injectBus.start { injected.add(it) }
            injectBus.publish(byteArrayOf(1))
            awaitUntil("InjectPayload entrega el mensaje") { injected.isNotEmpty() }
            assertArrayEquals(byteArrayOf(9, 9), injected.single())

            // Hook: la acción se ejecuta antes de entregar el mensaje.
            val order = CopyOnWriteArrayList<String>()
            val hookBus = bus(FaultRule.Hook { order.add("hook") })
            hookBus.start { order.add("deliver") }
            hookBus.publish(byteArrayOf(1))
            awaitUntil("Hook y entrega ocurren") { order.size >= 2 }
            assertEquals(listOf("hook", "deliver"), order.toList())
        }
}
