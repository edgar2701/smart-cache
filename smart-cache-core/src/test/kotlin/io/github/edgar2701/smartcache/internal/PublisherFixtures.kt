// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.spi.BusListener
import io.github.edgar2701.smartcache.spi.InvalidationBus
import kotlinx.coroutines.CompletableDeferred
import java.util.Base64
import java.util.Collections
import kotlin.time.Duration

// Dobles compartidos por UT-PUBLISHER y AT-D10 (PLAN §6.3, InvalidationPublisher). RecordingBus guarda lo que se publica;
// publish espera a que el test abra la puerta, así que el emisor puede quedar bloqueado a propósito.
internal const val VERSION_1: String = "1~f1c0"
internal const val VERSION_2: String = "2~f1c0"

internal class RecordingBus(
    private val gate: CompletableDeferred<Unit>,
) : InvalidationBus {
    val published: MutableList<WireMessage> = Collections.synchronizedList(mutableListOf())

    override suspend fun start(listener: BusListener) = Unit

    override suspend fun publish(payload: ByteArray) {
        gate.await()
        val decoded = WireCodec.decode(payload)
        check(decoded is WireDecodeResult.Ok) { "mensaje mal formado: $decoded" }
        published += decoded.message
    }

    override fun close() = Unit
}

/** Clave base64url válida de `index` (el publicador no decodifica, pero el receptor sí). */
internal fun encodedKey(index: Int): String = Base64.getUrlEncoder().withoutPadding().encodeToString("k$index".toByteArray())

/** Espera a que [condition] se cumpla, con un tope de [timeout] en tiempo real. Devuelve si se cumplió. */
internal fun waitUntil(
    timeout: Duration,
    condition: () -> Boolean,
): Boolean {
    val deadline = System.nanoTime() + timeout.inWholeNanoseconds
    while (System.nanoTime() < deadline) {
        if (condition()) return true
        Thread.sleep(5)
    }
    return condition()
}
