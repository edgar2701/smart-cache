// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.spi.SetMode
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

// AT-K17 (ACCEPTANCE-TESTS.md, dueña T-5.2a; PLAN §7.2 «Resultados de lectura», §6.3 `writeMode`, §6.4 `CodecException` al decodificar).
// Prueba en rojo, de nivel A (source set acceptanceTest). Primera llamada que falla: `ManagerHarness(this)` (stub de T-3.2, L2 en memoria).
// Tres claves sembradas con sobres de PLAN §7.2: magic erróneo (Corrupt), `expiresAt` vencido (Expired) y versión 2 (Unsupported).
// Corrupto y vencido: se cargan y el sobre de L2 se reescribe (ALWAYS); el nuevo sobre lleva el valor cargado y un `expiresAt` futuro.
// Versión futura: se carga, el sobre de L2 queda intacto (IF_ABSENT) y no se puebla L1 (PopulateSkipped(NOT_APPLIED)).
// Desviaciones: sin `FakeSourceOfTruth` (su cuerpo es stub de T-5.2b); los loaders son lambdas con contador. La codificación de
// clave es `IdentityStringKeyCodec` (ver ManagerFixtures.kt). Los sobres se escriben con `envelopeBytes` (PLAN §7.2) y no con `put`.
@Suppress("ktlint:standard:function-naming")
class AtK17EnvelopeRepairRedTest {
    @Tag("AT-K17")
    @Tag("RED")
    @Test
    fun AT_K17_envelopeRepair_corruptAndExpiredAreOverwritten_unsupportedIsLeftAlone() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del L2 en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val events = CopyOnWriteArrayList<CacheEvent>()
            val manager =
                harness.newManager(
                    configure = { addListener(CacheListener { event -> events.add(event) }) },
                )
            try {
                manager.start()
                val users = manager.cache("users", IdentityStringKeyCodec, StringCodec())
                val now = harness.clock.nowEpochMillis()
                val futureExpiresAt = now + MANAGER_TEST_L2_TTL_MILLIS

                val corruptKey = "corrupto"
                val corruptBytes = envelopeBytes(futureExpiresAt, "viejo".toByteArray(Charsets.UTF_8), magic = CORRUPT_MAGIC_BYTE)
                val expiredKey = "vencido"
                val expiredBytes = envelopeBytes(now - EXPIRED_AGO_MILLIS, "viejo".toByteArray(Charsets.UTF_8))
                val futureKey = "futuro"
                val futureBytes =
                    envelopeBytes(
                        futureExpiresAt,
                        "viejo".toByteArray(Charsets.UTF_8),
                        formatVersion = FUTURE_ENVELOPE_FORMAT_VERSION,
                    )
                harness.l2Store.set(l2KeyOf("users", corruptKey), corruptBytes, MANAGER_TEST_L2_TTL_MILLIS, SetMode.ALWAYS)
                harness.l2Store.set(l2KeyOf("users", expiredKey), expiredBytes, MANAGER_TEST_L2_TTL_MILLIS, SetMode.ALWAYS)
                harness.l2Store.set(l2KeyOf("users", futureKey), futureBytes, MANAGER_TEST_L2_TTL_MILLIS, SetMode.ALWAYS)

                val loaderCalls = ConcurrentHashMap<String, Int>()
                val load: suspend (String) -> String? = { key ->
                    loaderCalls.merge(key, 1) { old, increment -> old + increment }
                    "fresco-$key"
                }

                // Corrupto: se carga y el sobre se reescribe con el valor cargado y un expiresAt futuro (ALWAYS).
                assertEquals("fresco-$corruptKey", users.get(corruptKey, load), "un sobre corrupto se trata como miss y se carga")
                assertEquals(1, loaderCalls[corruptKey], "el loader corre una vez para el sobre corrupto")
                assertRewritten(harness, corruptKey, "fresco-$corruptKey", now)

                // Vencido: mismo tratamiento que el corrupto.
                assertEquals("fresco-$expiredKey", users.get(expiredKey, load), "un sobre vencido se trata como miss y se carga")
                assertEquals(1, loaderCalls[expiredKey], "el loader corre una vez para el sobre vencido")
                assertRewritten(harness, expiredKey, "fresco-$expiredKey", now)

                // Versión futura: se carga, el sobre no se pisa y L1 no se puebla.
                assertEquals("fresco-$futureKey", users.get(futureKey, load), "un sobre de versión futura se carga")
                assertEquals(1, loaderCalls[futureKey], "el loader corre una vez para el sobre de versión futura")
                assertArrayEquals(
                    futureBytes,
                    harness.l2Store.get(l2KeyOf("users", futureKey)),
                    "un sobre de versión futura no se sobrescribe",
                )
                assertTrue(
                    events.contains(PopulateSkipped("users", PopulateSkipReason.NOT_APPLIED)),
                    "la escritura con IF_ABSENT sobre un sobre de versión futura emite PopulateSkipped(NOT_APPLIED)",
                )
                assertEquals("fresco-$futureKey", users.get(futureKey, load), "la segunda lectura vuelve a cargar")
                assertEquals(2, loaderCalls[futureKey], "L1 no se pobló: la segunda lectura vuelve a invocar el loader")
            } finally {
                manager.close()
            }
        }

    private suspend fun assertRewritten(
        harness: ManagerHarness,
        key: String,
        expectedValue: String,
        nowEpochMillis: Long,
    ) {
        val rewritten: ByteArray = harness.l2Store.get(l2KeyOf("users", key)) ?: fail("el sobre de `$key` debe existir tras la carga")
        assertEquals(SmartCacheDefaults.ENVELOPE_MAGIC_BYTE.toByte(), rewritten[0], "el sobre de `$key` se reescribe con magic válido")
        assertTrue(
            ByteBuffer.wrap(rewritten).getLong(ENVELOPE_EXPIRES_AT_OFFSET) > nowEpochMillis,
            "el sobre de `$key` se reescribe con un expiresAt futuro",
        )
        assertArrayEquals(
            expectedValue.toByteArray(Charsets.UTF_8),
            rewritten.copyOfRange(SmartCacheDefaults.ENVELOPE_HEADER_BYTES, rewritten.size),
            "el payload del sobre reescrito de `$key` es el valor cargado",
        )
    }

    private companion object {
        /** Magic erróneo para el sobre corrupto (PLAN §7.2: el primer byte debe ser 0x53). */
        const val CORRUPT_MAGIC_BYTE: Int = 0x00

        /** Versión de sobre «futura» (PLAN §7.2: la versión actual es 1; cualquier otra es Unsupported). */
        const val FUTURE_ENVELOPE_FORMAT_VERSION: Int = 2

        /** Desplazamiento de `expiresAtEpochMillis` en el sobre (PLAN §7.2, bytes 3..10). */
        const val ENVELOPE_EXPIRES_AT_OFFSET: Int = 3

        /** Cuánto antes de ahora vence el sobre «vencido» (contrato de la prueba; debe ser > 0 para no ser «sin expiración»). */
        const val EXPIRED_AGO_MILLIS: Long = 1_000L
    }
}
