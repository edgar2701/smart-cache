// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.spi.L2Store
import io.github.edgar2701.smartcache.spi.SetMode
import io.github.edgar2701.smartcache.testkit.FaultRule
import io.github.edgar2701.smartcache.testkit.FaultyL2Store
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import java.time.Duration as JavaDuration

// INV-I8 (ACCEPTANCE-TESTS.md, dueña T-5.2a; PLAN §6.3 `readL2OrMiss` («con FAIL_OPEN devuelve Absent») y §6.4 (`get` con FAIL_OPEN:
// miss y carga); PLAN-DEFECT-029 (`Fail` sobre `get`)). Prueba en rojo, de nivel I (integrationTest). Un solo método con los tres
// casos de la fila (excepción, timeout y bytes corruptos), cada uno con su propio manager y su propio L2 en memoria.
// Primera llamada que falla: `ManagerHarness(this)`, que construye el L2 en memoria (stub de T-3.2) fuera de toda aserción.
// El timeout usa el tiempo virtual de `runTest`: el harness inyecta los puntos de prueba del manager (PLAN-DEFECT-030).
// `FaultRule.Delay` retrasa cada operación de L2 más que `l2RequestTimeout`, así que la pasarela expira la operación y, con FAIL_OPEN,
// la lectura se trata como miss y se invoca el loader.
@Suppress("ktlint:standard:function-naming")
class InvI8FailOpenNeverThrowsRedTest {
    @Tag("INV-I8")
    @Tag("RED")
    @Test
    fun INV_I8_failOpenNeverThrowsOnReads() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 (L2 en memoria), fuera de cualquier aserción.
            val failingHarness = ManagerHarness(this)
            val failingL2 = FaultyL2Store(failingHarness.l2Store)
            failingL2.addRule(FaultRule.Fail(L2_FAILURE_MESSAGE))
            val failing = readOnce(failingHarness, failingL2)
            assertEquals(VALUE, failing.first, "con excepción de L2 la lectura devuelve el valor del loader, sin lanzar")
            assertEquals(1, failing.second, "con excepción de L2 el loader se invoca una vez")

            val slowHarness = ManagerHarness(this)
            val slowL2 = FaultyL2Store(slowHarness.l2Store)
            slowL2.addRule(FaultRule.Delay(L2_DELAY_MILLIS))
            val slow = readOnce(slowHarness, slowL2) { l2RequestTimeout(JavaDuration.ofMillis(L2_TIMEOUT_MILLIS)) }
            assertEquals(VALUE, slow.first, "con timeout de L2 la lectura devuelve el valor del loader, sin lanzar")
            assertEquals(1, slow.second, "con timeout de L2 el loader se invoca una vez")

            val corruptHarness = ManagerHarness(this)
            corruptHarness.l2Store.set(
                l2KeyOf(CACHE_NAME, KEY),
                envelopeBytes(
                    expiresAtEpochMillis = corruptHarness.clock.nowEpochMillis() + MANAGER_TEST_L2_TTL_MILLIS,
                    payload = VALUE.toByteArray(Charsets.UTF_8),
                    magic = CORRUPT_MAGIC,
                ),
                MANAGER_TEST_L2_TTL_MILLIS,
                SetMode.ALWAYS,
            )
            val corrupt = readOnce(corruptHarness, FaultyL2Store(corruptHarness.l2Store))
            assertEquals(VALUE, corrupt.first, "con bytes corruptos la lectura devuelve el valor del loader, sin lanzar")
            assertEquals(1, corrupt.second, "con bytes corruptos el loader se invoca una vez")
        }

    /**
     * Crea un manager sobre [l2], lee [KEY] con un loader que cuenta sus invocaciones y lo cierra. Devuelve el valor de la lectura
     * y el número de invocaciones del loader. Cualquier excepción de L2 se propaga y falla la prueba.
     */
    private suspend fun readOnce(
        harness: ManagerHarness,
        l2: L2Store,
        configure: PubSubManagerConfig.Builder.() -> Unit = {},
    ): Pair<String?, Int> {
        val manager = harness.newManager(l2 = l2, configure = configure)
        try {
            manager.start()
            val users = manager.cache(CACHE_NAME, KeyCodecs.string(), StringCodec())
            val loads = AtomicInteger()
            val value =
                users.get(KEY) {
                    loads.incrementAndGet()
                    VALUE
                }
            return value to loads.get()
        } finally {
            manager.close()
        }
    }

    private companion object {
        /** Nombre de la caché de la prueba. */
        const val CACHE_NAME: String = "users"

        /** Clave de las lecturas de la prueba. */
        const val KEY: String = "42"

        /** Valor que devuelve el loader. */
        const val VALUE: String = "valor-del-loader"

        /** Mensaje de la falla inyectada en L2. */
        const val L2_FAILURE_MESSAGE: String = "fallo de L2 simulado"

        /** Retraso de cada operación de L2 en el caso de timeout (mayor que `L2_TIMEOUT_MILLIS`). */
        const val L2_DELAY_MILLIS: Long = 5_000L

        /** `l2RequestTimeout` del caso de timeout. */
        const val L2_TIMEOUT_MILLIS: Long = 1_000L

        /** Magia de un sobre corrupto (PLAN §7.2 exige `0x53`; cualquier otro valor es corrupto). */
        const val CORRUPT_MAGIC: Int = 0x00
    }
}
