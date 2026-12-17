// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

// UT-TRACKER (ACCEPTANCE-TESTS.md; PLAN T-4.2, §6.3). Prueba en rojo: la primera llamada, registerCache, falla con TODO("T-4.2").
// La colisión de stripe sigue el pseudocódigo de §6.3 (PLAN-DEFECT-019, resuelto por el plan): invalida los tickets del mismo
// stripe y solo evita poblar L1. Las colisiones se buscan con las propias claves: con más claves que stripes hay al menos una.
@Suppress("ktlint:standard:function-naming")
class UtTrackerRedTest {
    @Tag("UT-TRACKER")
    @Tag("RED")
    @Test
    fun UT_TRACKER_stripeCollisionOnlyPreventsPopulating_cacheAndManagerScopes() {
        val tracker = InvalidationTracker()
        // Primera llamada: TODO("T-4.2") del seguimiento, fuera de cualquier aserción.
        // §6.3: cacheCounters tiene una entrada por cacheName registrado, creada en cache(...).
        tracker.registerCache("a")
        tracker.registerCache("b")
        val tickets = (0 until 2_100).associate { "key-$it" to tracker.issueTicket("a", "key-$it") }
        for (ticket in tickets.values) {
            assertTrue(ticket.stripeIndex in 0 until SmartCacheDefaults.TRACKER_STRIPE_COUNT, "stripe fuera de rango: $ticket")
        }

        // Colisión de stripe: solo impide poblar; el ticket de otra clave de otro stripe sigue válido.
        val byStripe = tickets.entries.groupBy { it.value.stripeIndex }
        val collision = byStripe.values.first { it.size >= 2 }
        val (keyOne, ticketOne) = collision[0].let { it.key to it.value }
        val (keyTwo, ticketTwo) = collision[1].let { it.key to it.value }
        val other = tickets.entries.first { it.value.stripeIndex != ticketOne.stripeIndex }
        tracker.markKeyInvalidated("a", keyOne)
        assertFalse(tracker.isTicketValid(ticketTwo), "colisión de stripe: el ticket de $keyTwo no puebla L1")
        assertTrue(tracker.isTicketValid(other.value), "una clave de otro stripe no se afecta")

        // Alcance por caché: invalidar "a" no afecta a los tickets de "b".
        val ticketA = tracker.issueTicket("a", "key-y")
        val ticketB = tracker.issueTicket("b", "key-y")
        tracker.markCacheInvalidated("a")
        assertFalse(tracker.isTicketValid(ticketA), "markCacheInvalidated(\"a\") invalida los tickets de \"a\"")
        assertTrue(tracker.isTicketValid(ticketB), "markCacheInvalidated(\"a\") no invalida los tickets de \"b\"")

        // Alcance de manager: markAllInvalidated invalida todos.
        val fresh = listOf(tracker.issueTicket("a", "key-z"), tracker.issueTicket("b", "key-z"))
        assertTrue(fresh.all { tracker.isTicketValid(it) }, "tickets recién emitidos válidos")
        tracker.markAllInvalidated()
        assertTrue(fresh.none { tracker.isTicketValid(it) }, "markAllInvalidated invalida todos los tickets")

        // floorMod con hash negativo: §6.3 fija stripeIndexOf = Math.floorMod(31 * cacheName.hashCode() + encodedKey.hashCode(), N).
        // "polygenelubricants".hashCode() == Int.MIN_VALUE, así que el % de Kotlin daría un índice negativo.
        val negative = tracker.issueTicket("a", "polygenelubricants")
        val expectedNegative = Math.floorMod(31 * "a".hashCode() + "polygenelubricants".hashCode(), SmartCacheDefaults.TRACKER_STRIPE_COUNT)
        assertEquals(expectedNegative, negative.stripeIndex, "hash negativo: $negative")
    }
}
