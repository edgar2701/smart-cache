// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.testkit

import io.github.edgar2701.smartcache.api.L2Operation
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

/**
 * Reglas de fallo que `FaultyL2Store` y `FaultyBus` aplican (PLAN §11.2, T-3.3). Resultados esperados por regla: PLAN-DEFECT-004,
 * con las ampliaciones de PLAN-DEFECT-029 (`Fail` sobre toda operación de L2) y PLAN-DEFECT-032 (filtros de `Pause` y `Hook` sobre
 * `FaultyL2Store`). Los filtros por operación y clave solo se aplican en `FaultyL2Store`.
 */
public sealed interface FaultRule {
    public data class Delay(
        public val millis: Long,
    ) : FaultRule

    /**
     * En `FaultyL2Store` aplica a toda operación (`get`, `set`, `delete` y `deleteByPrefix`): la operación lanza
     * `IOException(message)` y no tiene efecto. PLAN-DEFECT-029, que modifica PLAN-DEFECT-004 (solo fijaba `set`).
     */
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

    /**
     * Suspende la entrega (bus) o las operaciones de L2 que coinciden con los filtros, hasta [Resume]. Un filtro `null` no filtra.
     * En `FaultyL2Store` la operación queda suspendida como corrutina, sin bloquear hilos (PLAN-DEFECT-032). Con `get`, la suspensión
     * ocurre **después** de aplicar la operación: el resultado de L2 queda retenido hasta [Resume] (PLAN-DEFECT-035, punto 2, opción A).
     * Para `set`, `delete` y `deleteByPrefix` el momento de la suspensión no está fijado. En `FaultyBus` no hay filtros: pausa la
     * entrega (PLAN-DEFECT-004).
     */
    public data class Pause(
        public val operation: L2Operation? = null,
        public val key: String? = null,
    ) : FaultRule

    /** Reanuda lo que [Pause] suspendió (L2 y bus). */
    public data object Resume : FaultRule

    public data object CutSubscription : FaultRule

    public data object RestoreSubscription : FaultRule

    public class InjectPayload(
        public val bytes: ByteArray,
    ) : FaultRule

    /** `set` con `IF_ABSENT` devuelve `false` sin escribir. */
    public data object ReturnNotApplied : FaultRule

    /**
     * `action` se ejecuta antes de entregar el mensaje (bus, PLAN-DEFECT-004). En `FaultyL2Store`, se ejecuta antes de aplicar la
     * operación que coincide con `operation` (`null` = todas), PLAN-DEFECT-032, dentro de la corrutina de esa operación.
     * La acción es `suspend` (PLAN-DEFECT-033, punto 1, opción B): puede llamar a `InvalidationBus.publish` o a `manager.invalidate`
     * para entregar una invalidación desde el gancho.
     */
    public class Hook(
        public val operation: L2Operation? = null,
        public val action: suspend () -> Unit,
    ) : FaultRule
}

/** L2 con fallos inyectados (T-3.3). Los filtros y resultados de cada regla están en el KDoc de [FaultRule]. */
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
