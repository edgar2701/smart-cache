// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.VirtualClock
import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.internal.internalOverrides
import io.github.edgar2701.smartcache.testkit.FaultRule
import io.github.edgar2701.smartcache.testkit.FaultyBus
import io.github.edgar2701.smartcache.testkit.FaultyL2Store
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// INV-I4b (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.2 (INV-I4: «vale también frente a una carga ya validada cuando llega la
// degradación (INV-I4b)»), §6.3 (`get(key, loader)`: `isTicketValid`, después `writeL2` (`SET`), después `populateIfStillValid`), D-19
// (un hueco aislado vacía L1 sin degradar; `DEGRADED` por `gapEpisodesBeforeDegrading` episodios dentro de `gapWindow`).
// Prueba en rojo, de nivel I (source set integrationTest). Primera llamada que falla: `InMemoryBusHub().newBus()` (stub de T-3.2)
// fuera de toda aserción.
// Decisiones de esta prueba (PLAN-DEFECT-032, opción E, decidida por el mantenedor el 2026-12-21; sin símbolos nuevos):
//   - El gancho es `FaultRule.Hook(L2Operation.SET)`, igual que INV-I1b (PLAN-DEFECT-032, opción A). Se ejecuta después del
//     `isTicketValid` inicial y antes del `SET`: la degradación ocurre dentro de la ventana entre validación y `put`.
//   - La degradación no se inyecta con una sonda: se produce con huecos reales de secuencia. El emisor publica siete mensajes de
//     §7.3 con `sequence` 1 a 7 por un `FaultyBus` con `DropNth(2)`, `DropNth(4)` y `DropNth(6)`: el coordinador de B ve
//     1, 3, 5 y 7, es decir, tres huecos aislados.
//   - Parámetros de T-4.6a por defecto (PLAN §6.6): `gapEpisodesBeforeDegrading` = 3, `gapWindow` = 60 s,
//     `heartbeatInterval` = 5 s y `HEARTBEAT_JITTER_RATIO` = 0,20, luego `gapEpisodeWindow` = 6 s. Cada hueco va separado 7 s del
//     anterior (`GAP_SPACING`, mayor que 6 s), así que cuenta como episodio nuevo. Los tres caben en `gapWindow`, así que el tercero
//     produce `GAP_STORM` (con dos episodios no basta; AT-D15).
//   - `MESSAGE_MAX_AGE_MILLIS` no interviene: cada mensaje lleva su `sentAtEpochMillis` del instante en que se publica.
//   - El tiempo avanza en el reloj virtual y en el planificador a la vez (ver `advanceClockAndScheduler`). Los latidos propios de B
//     siguen su curso, así que el *watchdog* no degrada por silencio en esos 14 s.
//   - Se afirma L1 y, además, lo observable sin sonda nueva: el evento `PopulateSkipped("users", DEGRADED)` (PLAN §6.3: la comprobación
//     de `isChannelDegraded` precede a la del ticket, así que ese motivo distingue la degradación de un ticket anulado) y
//     `ManagerStats.degradedTransitions` = 1 y `gapEpisodes` = 3 (PLAN §7). `InternalOverrides` no tiene acceso a `isChannelDegraded`
//     (sería una sonda nueva, PLAN-DEFECT-032 opción F).
// El manager es B (un solo manager); el emisor es un bus del mismo `InMemoryBusHub` con reglas de fallo.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class InvI4bDegradationBetweenValidationAndPutRedTest {
    @Tag("INV-I4b")
    @Tag("RED")
    @Test
    fun INV_I4b_degradationBetweenValidationAndPut() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 (bus en memoria), fuera de cualquier aserción.
            val hub = InMemoryBusHub()
            val subscriberBus = hub.newBus()
            val senderBus = FaultyBus(hub.newBus())
            senderBus.addRule(FaultRule.DropNth(2))
            senderBus.addRule(FaultRule.DropNth(4))
            senderBus.addRule(FaultRule.DropNth(6))
            val harness = ManagerHarness(this, bus = subscriberBus)
            val faultyL2 = FaultyL2Store(harness.l2Store)
            val hookFired = AtomicBoolean(false)
            val events = CopyOnWriteArrayList<CacheEvent>()
            faultyL2.addRule(
                FaultRule.Hook(L2Operation.SET) {
                    hookFired.set(true)
                    for (sequence in 1L..7L) {
                        if (sequence == 5L || sequence == 7L) advanceClockAndScheduler(harness.clock, GAP_SPACING)
                        senderBus.publish(invalidationPayload(KEY, sequence, harness.clock.nowEpochMillis()))
                        yield()
                    }
                },
            )
            val manager =
                harness.newManager(
                    l2 = faultyL2,
                    configure = { addListener(CacheListener { event -> events.add(event) }) },
                )
            try {
                manager.start()
                val users = manager.cache(CACHE_NAME, IdentityStringKeyCodec, StringCodec())

                users.get(KEY) { VALUE }

                assertTrue(hookFired.get(), "el gancho se dispara entre la validación del ticket y el SET de la carga")
                assertFalse(
                    manager.internalOverrides.l1Contains(CACHE_NAME, KEY),
                    "la degradación llegada entre la validación y el put no deja la entrada en L1",
                )
                assertTrue(
                    events.contains(PopulateSkipped(CACHE_NAME, PopulateSkipReason.DEGRADED)),
                    "la carga no se puebla porque el canal está degradado (PopulateSkipped con motivo DEGRADED)",
                )
                assertEquals(1L, manager.stats().degradedTransitions, "una sola transición a DEGRADED por la tormenta de huecos")
                assertEquals(3L, manager.stats().gapEpisodes, "tres huecos aislados cuentan como tres episodios")
            } finally {
                manager.close()
            }
        }

    /**
     * Avanza el reloj virtual y el planificador a la vez, como `ManagerHarness.advance`, pero sin llamarlo desde dentro del gancho:
     * el gancho ya corre en una corrutina del planificador. Se confirma al implementar T-5.2b.
     */
    private suspend fun advanceClockAndScheduler(
        clock: VirtualClock,
        duration: Duration,
    ) {
        clock.advance(duration)
        delay(duration)
    }

    /** Mensaje de bus de PLAN §7.3: `1 \t INVALIDATE \t originId \t sequence \t sentAt \t cacheName \t versión \t base64url(clave)`. */
    private fun invalidationPayload(
        key: String,
        sequence: Long,
        sentAtEpochMillis: Long,
    ): ByteArray {
        val encodedKey = Base64.getUrlEncoder().withoutPadding().encodeToString(key.toByteArray(Charsets.UTF_8))
        val fields =
            listOf(
                "1",
                "INVALIDATE",
                SENDER_ORIGIN_ID,
                sequence.toString(),
                sentAtEpochMillis.toString(),
                CACHE_NAME,
                MANAGER_TEST_SCHEMA_VERSION,
                encodedKey,
            )
        return fields.joinToString("\t").toByteArray(Charsets.UTF_8)
    }

    private companion object {
        /** Nombre de la caché de la prueba. */
        const val CACHE_NAME: String = "users"

        /** Clave invalidada por el emisor y leída por el manager. */
        const val KEY: String = "42"

        /** Valor que devuelve el loader. */
        const val VALUE: String = "valor-del-loader"

        /** `originId` del emisor: UUID canónico en minúsculas, distinto del origen del manager (PLAN §7.3). */
        const val SENDER_ORIGIN_ID: String = "00000000-0000-4000-8000-000000000001"

        /** Separación entre huecos: mayor que `gapEpisodeWindow` (6 s con los parámetros por defecto de T-4.6a). */
        val GAP_SPACING: Duration = 7.seconds
    }
}
