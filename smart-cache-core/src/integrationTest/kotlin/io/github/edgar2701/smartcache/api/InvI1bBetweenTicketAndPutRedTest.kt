// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.internal.internalOverrides
import io.github.edgar2701.smartcache.testkit.FaultRule
import io.github.edgar2701.smartcache.testkit.FaultyL2Store
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

// INV-I1b (ACCEPTANCE-TESTS.md, dueña T-5.2b; PLAN §6.2 (INV-I1: «vale incluso si la invalidación llega entre la validación del ticket y
// la inserción (INV-I1b)»), §6.3 (`get(key, loader)`: `isTicketValid`, después `writeL2` (`SET`), después `populateIfStillValid`: `put`
// y re-validación). Prueba en rojo, de nivel I (source set integrationTest).
// Primera llamada que falla: `InMemoryBusHub().newBus()` (stub de T-3.2) fuera de toda aserción.
// Decisiones de esta prueba:
//   - El gancho es `FaultRule.Hook(L2Operation.SET)` (PLAN-DEFECT-032, opción A; PLAN-DEFECT-033, punto 1, opción B: la acción es `suspend`).
//     Se ejecuta después del `isTicketValid` inicial y antes del `SET`, es decir, dentro de la ventana de la fila.
//   - La invalidación se entrega publicando, por el bus del emisor, el mensaje de §7.3 (`INVALIDATE` con la clave en base64url). No se usa
//     `invalidate` (T-5.3) ni `put`: la dueña T-5.2b no depende de T-5.3 (PLAN-DEFECT-035).
//   - La entrega al actor del coordinador de B es asíncrona: el gancho cede (`yield`) después de publicar para que B procese el mensaje
//     antes de su `put` (PLAN §9.4, tiempo virtual). Se confirma al implementar T-5.2b.
// El manager es B (un solo manager); el emisor es un bus del mismo `InMemoryBusHub`.
@OptIn(InternalSmartCacheApi::class)
@Suppress("ktlint:standard:function-naming")
class InvI1bBetweenTicketAndPutRedTest {
    @Tag("INV-I1b")
    @Tag("RED")
    @Test
    fun INV_I1b_invalidationBetweenTicketCheckAndPut() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 (bus en memoria), fuera de cualquier aserción.
            val hub = InMemoryBusHub()
            val subscriberBus = hub.newBus()
            val senderBus = hub.newBus()
            val harness = ManagerHarness(this, bus = subscriberBus)
            val faultyL2 = FaultyL2Store(harness.l2Store)
            val hookFired = AtomicBoolean(false)
            faultyL2.addRule(
                FaultRule.Hook(L2Operation.SET) {
                    hookFired.set(true)
                    senderBus.publish(invalidationPayload(KEY, harness.clock.nowEpochMillis()))
                    yield()
                },
            )
            val manager = harness.newManager(l2 = faultyL2)
            try {
                manager.start()
                val users = manager.cache(CACHE_NAME, IdentityStringKeyCodec, StringCodec())

                users.get(KEY) { VALUE }

                assertTrue(hookFired.get(), "el gancho se dispara entre la validación del ticket y el put (antes del SET de la carga)")
                assertFalse(
                    manager.internalOverrides.l1Contains(CACHE_NAME, KEY),
                    "la invalidación recibida entre la validación y el put no deja la entrada en L1 (re-validación tras el put)",
                )
            } finally {
                manager.close()
            }
        }

    /** Mensaje de bus de PLAN §7.3: `1 \t INVALIDATE \t originId \t sequence \t sentAt \t cacheName \t versión \t base64url(clave)`. */
    private fun invalidationPayload(
        key: String,
        sentAtEpochMillis: Long,
    ): ByteArray {
        val encodedKey = Base64.getUrlEncoder().withoutPadding().encodeToString(key.toByteArray(Charsets.UTF_8))
        val fields =
            listOf(
                "1",
                "INVALIDATE",
                SENDER_ORIGIN_ID,
                "1",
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
    }
}
