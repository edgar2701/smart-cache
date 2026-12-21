// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.spi.SetMode
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

// AT-K14 (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.5 y G1, «una entrada de L1 nunca vive más de `l1Ttl` ni más allá del `expiresAt`
// de su sobre», D-12: L1 usa `min(l1Ttl, remanente)`) y §9.4, tiempo virtual. Prueba en rojo, de nivel A (source set acceptanceTest).
// Primera llamada que falla: `ManagerHarness(this)`, que construye el L2 en memoria (stub de T-3.2) fuera de toda aserción.
// Desviaciones: el tiempo se avanza con `harness.advance` (reloj virtual y planificador a la vez; la expiración del sobre usa el
// reloj virtual y la de L1 el planificador). En TTL, la fila acepta una lectura desde L2 o desde la fuente: la prueba exige que L1
// no sirva la entrada y que haya exactamente una consulta a una de las dos fuentes, sin fijar el instante exacto de vencimiento
// del sobre (§7.2 dice «expiresAt pasado»).
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class AtK14L1ExpiryRedTest {
    @Tag("AT-K14")
    @Tag("RED")
    @Test
    fun AT_K14_l1NeverOutlivesL2Expiry() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del L2 en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val manager = harness.newManager()
            try {
                manager.start()
                val users =
                    manager.cache(CACHE_NAME, IdentityStringKeyCodec, StringCodec()) {
                        l1Ttl(TTL)
                        l2Ttl(TTL)
                        l2TtlJitterRatio(NO_JITTER)
                    }

                // L2 sembrada en el instante 0 con expiración a los 10 s (sobre válido, PLAN §7.2).
                val expiresAt = harness.clock.nowEpochMillis() + TTL.inWholeMilliseconds
                harness.l2Store.set(
                    l2KeyOf(CACHE_NAME, KEY),
                    envelopeBytes(expiresAt, SEEDED_VALUE.toByteArray(Charsets.UTF_8)),
                    TTL.inWholeMilliseconds,
                    SetMode.ALWAYS,
                )

                // Lectura a los 7 s: sirve de L2 y deja a L1 con el remanente de 3 s, no con los 10 s de `l1Ttl`.
                harness.advance(READ_AT)
                assertEquals(SEEDED_VALUE, users.get(KEY), "la lectura a los 7 s sirve el valor de L2")

                val sourceCalls = AtomicInteger()
                val source: suspend (String) -> String? = { _ ->
                    sourceCalls.incrementAndGet()
                    RELOADED_VALUE
                }

                // Un milisegundo antes del vencimiento, L1 sirve sin invocar la fuente.
                harness.advance(REMAINING - ONE_MILLISECOND)
                assertEquals(SEEDED_VALUE, users.get(KEY, source), "un milisegundo antes del vencimiento L1 sirve la entrada")
                assertEquals(0, sourceCalls.get(), "L1 sirve sin invocar la fuente")
                assertEquals(1L, users.stats().l1Hits, "la lectura anterior al vencimiento es un acierto de L1")

                // En el vencimiento, L1 ya no sirve la entrada: la lectura consulta L2 o la fuente, una sola vez.
                harness.advance(ONE_MILLISECOND)
                val before = users.stats()
                val reread = users.get(KEY, source)
                val after = users.stats()
                assertEquals(before.l1Hits, after.l1Hits, "en el vencimiento L1 no sirve la entrada")
                val fromL2 = after.l2Hits - before.l2Hits
                assertEquals(1L, fromL2 + sourceCalls.get(), "en el vencimiento la lectura consulta L2 o la fuente, una sola vez")
                val expectedValue = if (sourceCalls.get() == 1) RELOADED_VALUE else SEEDED_VALUE
                assertEquals(expectedValue, reread, "la lectura devuelve el valor de la fuente que consultó")
            } finally {
                manager.close()
            }
        }

    private companion object {
        /** Nombre de la caché de la prueba. */
        const val CACHE_NAME: String = "users"

        /** Clave de la prueba. */
        const val KEY: String = "42"

        /** Valor sembrado en L2 en el instante 0. */
        const val SEEDED_VALUE: String = "valor-sembrado"

        /** Valor que devolvería la fuente si se consultara. */
        const val RELOADED_VALUE: String = "valor-recargado"

        /** `l1Ttl` = `l2Ttl` = 10 s (AT-K14). */
        val TTL: Duration = 10.seconds

        /** Instante de la lectura que deja a L1 con el remanente de L2 (AT-K14: a los 7 s). */
        val READ_AT: Duration = 7.seconds

        /** Remanente de L2 tras la lectura (10 s − 7 s). */
        val REMAINING: Duration = TTL - READ_AT

        /** Un milisegundo, la precisión de la comprobación de vencimiento. */
        val ONE_MILLISECOND: Duration = 1.milliseconds

        /** Jitter de L2 nulo: la prueba fija el TTL de L2 exacto. */
        const val NO_JITTER: Double = 0.0
    }
}
