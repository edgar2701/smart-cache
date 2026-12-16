// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.testkit

import io.github.edgar2701.smartcache.internal.InternalSmartCacheApi
import io.github.edgar2701.smartcache.internal.WallClock
import io.github.edgar2701.smartcache.spi.BusListener
import io.github.edgar2701.smartcache.spi.InvalidationBus
import io.github.edgar2701.smartcache.spi.L2Store
import io.github.edgar2701.smartcache.spi.SetMode

// Testkit (PLAN §11.2, Anexo A). Esqueleto de T-R.1: las firmas son las del anexo; los cuerpos son stubs con su tarea.

/** Reloj de pared del sistema (opt-in: solo para pruebas de integración manuales). T-3.2. */
@InternalSmartCacheApi
public object SystemWallClock : WallClock {
    override fun nowEpochMillis(): Long = TODO("T-3.2")
}

/**
 * L2 en memoria para pruebas (T-3.2). Dos constructores (PLAN-DEFECT-002): el sin argumentos es el de los snippets de
 * PLAN §5.3 y §5.5 y usa el reloj del sistema; el de `WallClock` es el del Anexo A y necesita opt-in, porque el reloj
 * inyectable es API interna.
 */
public class InMemoryL2Store
    @InternalSmartCacheApi
    public constructor(
        private val clock: WallClock,
    ) : L2Store {
        @OptIn(InternalSmartCacheApi::class)
        public constructor() : this(SystemWallClock)

        override suspend fun get(key: String): ByteArray? = TODO("T-3.2")

        override suspend fun set(
            key: String,
            value: ByteArray,
            ttlMillis: Long,
            mode: SetMode,
        ): Boolean = TODO("T-3.2")

        override suspend fun delete(key: String): Unit = TODO("T-3.2")

        override suspend fun deleteByPrefix(prefix: String): Unit = TODO("T-3.2")

        override fun close(): Unit = TODO("T-3.2")
    }

/** Concentrador de buses en memoria para pruebas (T-3.2): varios buses que se publican entre sí. */
public class InMemoryBusHub {
    public fun newBus(): InvalidationBus = TODO("T-3.2")
}

/** Reglas de fallo que `FaultyL2Store` y `FaultyBus` aplican (PLAN §11.2, T-3.3). */
public sealed interface FaultRule {
    public data class Delay(
        public val millis: Long,
    ) : FaultRule

    public data class Fail(
        public val message: String,
    ) : FaultRule

    public data class DropNth(
        public val n: Int,
    ) : FaultRule

    public data class Duplicate(
        public val n: Int,
    ) : FaultRule

    public data class Reorder(
        public val n: Int,
    ) : FaultRule

    public data object Pause : FaultRule

    public data object Resume : FaultRule

    public data object CutSubscription : FaultRule

    public data object RestoreSubscription : FaultRule

    public class InjectPayload(
        public val bytes: ByteArray,
    ) : FaultRule

    /** `set` con `IF_ABSENT` devuelve `false` sin escribir. */
    public data object ReturnNotApplied : FaultRule

    public class Hook(
        public val action: () -> Unit,
    ) : FaultRule
}

/** L2 con fallos inyectados (T-3.3). */
public class FaultyL2Store(
    public val delegate: L2Store,
) : L2Store {
    public fun addRule(rule: FaultRule): Unit = TODO("T-3.3")

    override suspend fun get(key: String): ByteArray? = TODO("T-3.3")

    override suspend fun set(
        key: String,
        value: ByteArray,
        ttlMillis: Long,
        mode: SetMode,
    ): Boolean = TODO("T-3.3")

    override suspend fun delete(key: String): Unit = TODO("T-3.3")

    override suspend fun deleteByPrefix(prefix: String): Unit = TODO("T-3.3")

    override fun close(): Unit = TODO("T-3.3")
}

/** Bus con fallos inyectados (T-3.3). */
public class FaultyBus(
    public val delegate: InvalidationBus,
) : InvalidationBus {
    public fun addRule(rule: FaultRule): Unit = TODO("T-3.3")

    override suspend fun start(listener: BusListener): Unit = TODO("T-3.3")

    override suspend fun publish(payload: ByteArray): Unit = TODO("T-3.3")

    override fun close(): Unit = TODO("T-3.3")
}
