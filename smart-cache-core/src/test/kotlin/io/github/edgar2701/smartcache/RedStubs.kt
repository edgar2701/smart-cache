// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.spi.BusListener
import io.github.edgar2701.smartcache.spi.InvalidationBus
import io.github.edgar2701.smartcache.spi.L2Store
import io.github.edgar2701.smartcache.spi.SetMode
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

// Dobles mínimos para las pruebas RED de manager y de fachada (PLAN-DEFECT-011, PLAN-DEFECT-012). No hacen trabajo real:
// las pruebas fallan en su primera llamada al manager (TODO("T-5.1")) o a la fachada (TODO("T-2.5")). Sin mockk.
internal object RedStubs {
    val l2: L2Store =
        object : L2Store {
            override suspend fun get(key: String): ByteArray? = null

            override suspend fun set(
                key: String,
                value: ByteArray,
                ttlMillis: Long,
                mode: SetMode,
            ): Boolean = false

            override suspend fun delete(key: String) = Unit

            override suspend fun deleteByPrefix(prefix: String) = Unit

            override fun close() = Unit
        }

    /** L2 que falla en cada escritura (AT-J06: los errores se propagan como causa). */
    val failingL2: L2Store =
        object : L2Store by l2 {
            override suspend fun set(
                key: String,
                value: ByteArray,
                ttlMillis: Long,
                mode: SetMode,
            ): Boolean = throw IOException("fallo de L2 simulado")
        }

    val bus: InvalidationBus =
        object : InvalidationBus {
            override suspend fun start(listener: BusListener) = Unit

            override suspend fun publish(payload: ByteArray) = Unit

            override fun close() = Unit
        }

    /** Bus que devuelve al suscriptor lo que se publica (loopback inmediato): permite `start()` sin esperar `startTimeout`. */
    fun loopbackBus(): InvalidationBus =
        object : InvalidationBus {
            private val subscriber = AtomicReference<BusListener?>()

            override suspend fun start(listener: BusListener) {
                subscriber.set(listener)
            }

            override suspend fun publish(payload: ByteArray) {
                subscriber.get()?.onMessage(payload)
            }

            override fun close() = Unit
        }
}
