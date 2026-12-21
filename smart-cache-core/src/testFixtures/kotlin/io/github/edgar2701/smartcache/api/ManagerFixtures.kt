// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.VirtualClock
import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import io.github.edgar2701.smartcache.spi.InvalidationBus
import io.github.edgar2701.smartcache.spi.L2Store
import io.github.edgar2701.smartcache.testkit.InMemoryBusHub
import io.github.edgar2701.smartcache.testkit.InMemoryL2Store
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

// Harness de manager compartido por las pruebas de aceptación e integración del manager (PLAN §5.2, §11, T-R.2c1; PLAN-DEFECT-028).
// Vive en testFixtures para que lo usen los source sets `test`, `integrationTest` y `acceptanceTest` (T-5.1, T-5.2a y T-5.2b).
// Es código de prueba: no implementa nada del manager. Cada pieza que aún no existe lanza su TODO, con el nombre de la tarea que la implementa, al construirse:
//   - `ManagerHarness()` construye primero el L2 en memoria (`InMemoryL2Store`, TODO("T-3.2")) y después el bus (`InMemoryBusHub`,
//     TODO("T-3.2")); ambas tareas están en el cierre de `Depende` de T-5.1.
//   - `newManager(...)` llama a `smartCacheManager` (TODO("T-5.1")).
// Reloj: `VirtualClock` (testFixtures, T-R.2b). Los source sets integrationTest y acceptanceTest no ven las clases `internal` de
// `test`, así que no se usa `SchedulerClock`; estas pruebas no dependen del tiempo (si una lo necesita, avanza el reloj con `advance`).
// Dobles de cierre: las pruebas envuelven el L2 y el bus con `object : L2Store by ...` para contar `close()` sin tocar la fábrica.
// Ampliación de T-R.2c1 (grupo B, T-5.2a): `l2KeyOf`, `envelopeBytes`, `IdentityStringKeyCodec` y las constantes de sobre. Son
// solo datos de prueba: el sobre se escribe según PLAN §7.2 y la clave de L2 según §7.1, para sembrar L2 sin usar `put` (que es de T-5.3).
// La codificación de `KeyCodecs.string()` no está fijada en §5.4, así que las pruebas usan `IdentityStringKeyCodec` explícito.

/** Prefijo de clave de las pruebas de manager (ACCEPTANCE-TESTS.md, convenciones: `keyPrefix = "test"`). */
public const val MANAGER_TEST_KEY_PREFIX: String = "test"

/** Versión de esquema de las pruebas (PLAN §6.6 y §5.5: `schemaVersion` por defecto `"1"`). */
public const val MANAGER_TEST_SCHEMA_VERSION: String = "1"

/** `compressorWireId` de un sobre sin compresión (PLAN §7.2, byte 11). */
public const val NO_COMPRESSOR_WIRE_ID: Int = 0

/** Flags de un sobre sin ninguno activo (PLAN §7.2, byte 2). */
public const val NO_ENVELOPE_FLAGS: Int = 0

/** Duración de vida de los sobres sembrados por las pruebas, en milisegundos (contrato de la prueba, no de PLAN §6.6). */
public const val MANAGER_TEST_L2_TTL_MILLIS: Long = 60_000L

/** Clave de L2 de una caché de prueba con códec OPAQUE y sin compresión (PLAN §7.1): `{keyPrefix}:{cacheName}:{schemaVersion}~f0c0:{encodedKey}`. */
public fun l2KeyOf(
    cacheName: String,
    encodedKey: String,
): String = "$MANAGER_TEST_KEY_PREFIX:$cacheName:$MANAGER_TEST_SCHEMA_VERSION~f${WireFormats.OPAQUE}c$NO_COMPRESSOR_WIRE_ID:$encodedKey"

/**
 * Sobre binario de PLAN §7.2 (big-endian). Por defecto es un sobre válido sin compresión con `formatId` OPAQUE; los parámetros
 * [magic] y [formatVersion] permiten sembrar sobres corruptos o de versión futura.
 */
public fun envelopeBytes(
    expiresAtEpochMillis: Long,
    payload: ByteArray,
    magic: Int = SmartCacheDefaults.ENVELOPE_MAGIC_BYTE,
    formatVersion: Int = SmartCacheDefaults.ENVELOPE_FORMAT_VERSION,
): ByteArray {
    val buffer = ByteBuffer.allocate(SmartCacheDefaults.ENVELOPE_HEADER_BYTES + payload.size)
    buffer.put(magic.toByte())
    buffer.put(formatVersion.toByte())
    buffer.put(NO_ENVELOPE_FLAGS.toByte())
    buffer.putLong(expiresAtEpochMillis)
    buffer.put(NO_COMPRESSOR_WIRE_ID.toByte())
    buffer.put(WireFormats.OPAQUE.toByte())
    buffer.put(payload)
    return buffer.array()
}

/** Codificador de claves de texto por identidad: la clave de L2 es la propia clave (PLAN §7.1, `{encodedKey}`). */
public object IdentityStringKeyCodec : KeyCodec<String> {
    override fun encode(key: String): String = key
}

/**
 * Manager de prueba con un L2 y un bus en memoria. Los parámetros por defecto son los de las pruebas; un test sustituye `l2Store`
 * o `bus` por un doble (p. ej. uno que cuente `close()`) y el resto del entorno se mantiene.
 */
@OptIn(InternalSmartCacheApi::class)
public class ManagerHarness(
    public val clock: VirtualClock = VirtualClock(),
    public val l2Store: L2Store = InMemoryL2Store(clock),
    public val bus: InvalidationBus = InMemoryBusHub().newBus(),
) {
    /** Crea el manager en modo PUBSUB (PLAN §5.2). Su primera llamada falla con TODO("T-5.1"). */
    public fun newManager(
        l2: L2Store = l2Store,
        invalidationBus: InvalidationBus = bus,
        keyPrefix: String = MANAGER_TEST_KEY_PREFIX,
        configure: PubSubManagerConfig.Builder.() -> Unit = {},
    ): SmartCacheManager = smartCacheManager(l2, invalidationBus, keyPrefix, configure)
}

/** L2 que delega todo en [delegate] y suma 1 a [closes] en cada `close()` (para comprobar que el manager no cierra recursos ajenos). */
public fun countingL2Store(
    delegate: L2Store,
    closes: AtomicInteger,
): L2Store =
    object : L2Store by delegate {
        override fun close() {
            closes.incrementAndGet()
        }
    }

/** Bus que delega todo en [delegate] y suma 1 a [closes] en cada `close()` (para comprobar que el manager no cierra recursos ajenos). */
public fun countingBus(
    delegate: InvalidationBus,
    closes: AtomicInteger,
): InvalidationBus =
    object : InvalidationBus by delegate {
        override fun close() {
            closes.incrementAndGet()
        }
    }
