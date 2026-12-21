// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.api.CacheEvent
import io.github.edgar2701.smartcache.api.Compressor
import io.github.edgar2701.smartcache.api.SmartCacheManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import java.util.UUID
import kotlin.time.Duration

// Símbolos internos del Anexo A (PLAN §11.2). Esqueleto de T-R.1.
// Visibilidad: `@InternalSmartCacheApi` marca lo que otros módulos o las pruebas de aceptación necesitan (opt-in);
// lo demás es `internal`.

/** Marca el API interna que usan otros módulos o las pruebas; requiere opt-in. */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR)
@Retention(AnnotationRetention.BINARY)
public annotation class InternalSmartCacheApi

/** Reloj de pared inyectable (T-2.1). Lo implementa el testkit (`SystemWallClock`). */
@InternalSmartCacheApi
public interface WallClock {
    public fun nowEpochMillis(): Long
}

/** Reloj monótono inyectable (T-2.1). */
@InternalSmartCacheApi
public interface MonotonicClock {
    public fun nowNanos(): Long
}

/**
 * Límite de la L1 (PLAN §5.6): exactamente uno, con valor > 0. `Entries` es `maximumEntries`; `Weight` es `maximumWeight`
 * (el peso de cada entrada es `L1Entry.weight`). Lo lee `CacheConfig.l1Limit` (PLAN-DEFECT-005, PR #28).
 */
@InternalSmartCacheApi
public sealed interface L1Limit {
    public val maximum: Long

    public data class Entries(
        override val maximum: Long,
    ) : L1Limit

    public data class Weight(
        override val maximum: Long,
    ) : L1Limit
}

/** Fuente de aleatoriedad inyectable (T-2.1): uniforme en `[-ratio, +ratio]`. */
@InternalSmartCacheApi
public fun interface RandomSource {
    public fun nextSymmetric(ratio: Double): Double
}

/**
 * Puntos de inyección de pruebas del manager (PLAN §9.4, PLAN-DEFECT-030). `dispatcher` es el del *scope* de la caché y del
 * manager (en pruebas, el `StandardTestDispatcher` de `runTest`); los dos relojes y el aleatorio son los de §6.3 y §6.5.
 * Se pasa con `PubSubManagerConfig.Builder.testHooks` (forma de entrada pendiente de confirmación, PLAN-DEFECT-033).
 */
@InternalSmartCacheApi
public class ManagerTestHooks(
    public val dispatcher: CoroutineDispatcher,
    public val wallClock: WallClock,
    public val monotonicClock: MonotonicClock,
    public val randomSource: RandomSource,
)

/** Receptor de eventos de caché (T-2.1). */
internal fun interface CacheEventSink {
    fun emit(event: CacheEvent)
}

/**
 * Registro (T-2.1). Público solo con opt-in (PLAN-DEFECT-028): `SmartCacheSettings.load` lo recibe como parámetro para que las
 * pruebas observen el INFO del modo `ttl-only`. La política de privacidad de los mensajes la completa T-9.1.
 */
@InternalSmartCacheApi
public interface SmartCacheLogger {
    public fun info(message: String)

    public fun warn(message: String)

    public fun debug(message: String)

    public companion object {
        /** Implementación por defecto: no escribe nada. */
        public val NOOP: SmartCacheLogger =
            object : SmartCacheLogger {
                override fun info(message: String) = Unit

                override fun warn(message: String) = Unit

                override fun debug(message: String) = Unit
            }
    }
}

/**
 * Excepción saneada de un tercero (PLAN §5.2, D-36): el mensaje es el nombre cualificado de la clase original, conserva
 * su *stack trace* y nunca encadena la excepción original como causa.
 */
internal class ThirdPartyFailure(
    original: Throwable,
) : RuntimeException(original.javaClass.name) {
    init {
        stackTrace = original.stackTrace
    }
}

/** Entrada de L1 (T-2.2). `ABSENT` representa una ausencia (PLAN §6.7.1). */
internal data class L1Entry(
    val value: Any,
    val weight: Int,
)

/** Marcador de ausencia en L1 (PLAN §6.7.1, Anexo A). */
internal object ABSENT

/** Caché local de L1 (T-2.2). Caffeine detrás de esta interfaz. */
internal interface LocalCache {
    fun getIfPresent(key: String): L1Entry?

    fun put(
        key: String,
        entry: L1Entry,
        ttl: Duration,
    )

    fun invalidate(key: String)

    fun invalidateAll()

    fun cleanUp()

    /** Punto de observación de `cleanUp()` (PLAN-DEFECT-016): número de entradas, incluidas las vencidas no purgadas. */
    @InternalSmartCacheApi
    fun estimatedSize(): Long
}

/** Compresor oficial (T-2.7): la implementa `Lz4.compressor()`; es la única forma de usar wireId 1 (PLAN §5.4). */
@InternalSmartCacheApi
public interface OfficialCompressor : Compressor

/** Registro de compresores de un manager (T-2.7, PLAN §5.4, PLAN-DEFECT-014). Valida wireId y unicidad sobre objetos; el archivo (T-5.1) solo produce la lista. */
internal object CompressorRegistry {
    /** Lanza `IllegalArgumentException` si un wireId está fuera de 3..255 (salvo `OfficialCompressor` con 1) o se repite. */
    fun register(compressors: List<Compressor>): Map<Int, Compressor> = TODO("T-2.7")
}

/** Sondas y ajustes de pruebas del manager (T-2.1). Accesible como `manager.internalOverrides` con opt-in. */
@InternalSmartCacheApi
public class InternalOverrides internal constructor() {
    public fun clearLocalCaches(): Unit = TODO("T-2.1")

    public fun setPublishQueueCapacity(n: Int): Unit = TODO("T-2.1")

    public fun setSchemaSyncQueueCapacity(n: Int): Unit = TODO("T-2.1")

    public fun l1Contains(
        cacheName: String,
        key: String,
    ): Boolean = TODO("T-2.1")

    public fun l1Size(cacheName: String): Long = TODO("T-2.1")

    public fun inFlightLoadCount(): Int = TODO("T-2.1")

    public fun publishOverflowCount(): Long = TODO("T-2.1")

    /**
     * Sonda del *scope* de la caché (PLAN-DEFECT-030, INV-I6): `true` si el `cacheScope` de `cacheName` sigue activo, es decir,
     * no se ha cancelado. Que la carga siga en vuelo se observa con [inFlightLoadCount].
     */
    public fun cacheScopeActive(cacheName: String): Boolean = TODO("T-2.1")
}

@InternalSmartCacheApi
public val SmartCacheManager.internalOverrides: InternalOverrides
    get() = TODO("T-2.1")

/** Coalescencia de cargas por clave (T-2.3). El `scope` aporta el `SupervisorJob` y el dispatcher (PLAN §6.3, §9.4). */
internal class SingleFlight<V>(
    private val scope: CoroutineScope,
) {
    suspend fun join(
        encodedKey: String,
        block: suspend () -> V,
    ): V = TODO("T-2.3")
}

/** Ticket de invalidación (T-4.2). */
internal data class Ticket(
    val cacheName: String,
    val stripeIndex: Int,
    val stripeValue: Long,
    val cacheValue: Long,
    val managerValue: Long,
)

/** Seguimiento de invalidaciones (T-4.2). */
internal class InvalidationTracker {
    fun issueTicket(
        cacheName: String,
        encodedKey: String,
    ): Ticket = TODO("T-4.2")

    fun isTicketValid(ticket: Ticket): Boolean = TODO("T-4.2")

    fun markKeyInvalidated(
        cacheName: String,
        encodedKey: String,
    ): Unit = TODO("T-4.2")

    fun markCacheInvalidated(cacheName: String): Unit = TODO("T-4.2")

    fun markAllInvalidated(): Unit = TODO("T-4.2")

    fun registerCache(cacheName: String): Unit = TODO("T-4.2")
}

/** Escritura de un sobre (PLAN §7.2). */
internal sealed interface EnvelopeWrite {
    data class Written(
        val bytes: ByteArray,
        val compressed: Boolean,
    ) : EnvelopeWrite

    data class CompressionFailed(
        val bytes: ByteArray,
    ) : EnvelopeWrite
}

/** Resultado de leer un sobre (PLAN §7.2). */
internal sealed interface EnvelopeReadResult {
    /** `remainingTime` = `expiresAt` − `nowEpochMillis`; `Duration.INFINITE` si `expiresAt` = 0 (PLAN-DEFECT-018). */
    data class Valid(
        val payload: ByteArray,
        val remaining: ByteArray,
        val flags: Int,
        val compressorWireId: Int,
        val remainingTime: Duration,
    ) : EnvelopeReadResult

    data class Negative(
        val remaining: ByteArray,
    ) : EnvelopeReadResult

    data object Absent : EnvelopeReadResult

    data object Expired : EnvelopeReadResult

    data class Corrupt(
        val reason: String,
    ) : EnvelopeReadResult

    data class Unsupported(
        val reason: String,
    ) : EnvelopeReadResult
}

/** Resultado de decodificar el valor de un sobre (PLAN §7.2). */
internal sealed interface DecodeOutcome {
    data class Value(
        val value: Any,
    ) : DecodeOutcome

    data class Corrupt(
        val reason: String,
    ) : DecodeOutcome

    data class Unsupported(
        val reason: String,
    ) : DecodeOutcome
}

/** Operaciones de sobre (PLAN §7.2, T-4.3). */
internal object Envelope {
    fun write(
        expiresAt: Long,
        codecBytes: ByteArray,
        formatId: Int,
        compressor: Compressor?,
        minCompressionSizeBytes: Int,
        absent: Boolean,
    ): EnvelopeWrite = TODO("T-4.3")

    /** `nowEpochMillis` decide `Expired` (PLAN-DEFECT-018). `bytes = null` ⇒ `Absent`. */
    fun read(
        bytes: ByteArray?,
        codecFormatId: Int,
        maxValueBytes: Int,
        compressors: Map<Int, Compressor>,
        nowEpochMillis: Long,
    ): EnvelopeReadResult = TODO("T-4.3")
}

internal fun decodeOutcome(readResult: EnvelopeReadResult): DecodeOutcome = TODO("T-5.2a")

/** Mensaje de bus (PLAN §7.3, T-4.1). */
internal data class WireMessage(
    val type: String,
    val originId: UUID,
    val sequence: Long,
    val sentAtEpochMillis: Long,
    val cacheName: String,
    val schemaVersion: String,
    val keys: List<String>,
)

/** Resultado de decodificar un mensaje de bus (PLAN §7.3). */
internal sealed interface WireDecodeResult {
    data class Ok(
        val message: WireMessage,
    ) : WireDecodeResult

    data class Ignored(
        val reason: String,
    ) : WireDecodeResult
}

/** Códec del mensaje de bus (PLAN §7.3, T-4.1). `decode` nunca lanza. */
internal object WireCodec {
    fun encode(message: WireMessage): ByteArray = TODO("T-4.1")

    fun decode(bytes: ByteArray): WireDecodeResult = TODO("T-4.1")
}

/** Resultado de esperar la confirmación de publicación (PLAN §6.3, T-4.4). */
internal sealed interface PublishResult {
    data object Confirmed : PublishResult

    data object NotConfirmed : PublishResult
}

/** Ticket de publicación (T-4.4). */
internal class PublishTicket {
    suspend fun awaitUpTo(timeout: Duration): PublishResult = TODO("T-4.4")
}

/** Publicador de invalidaciones (T-4.4): cola, emisor único y agrupación. Firma según PLAN-DEFECT-017 (aprobada). */
@OptIn(InternalSmartCacheApi::class)
internal class InvalidationPublisher(
    scope: CoroutineScope,
    bus: io.github.edgar2701.smartcache.spi.InvalidationBus,
    originId: UUID,
    wallClock: WallClock,
    monotonicClock: MonotonicClock,
    queueCapacity: Int = SmartCacheDefaults.PUBLISH_QUEUE_CAPACITY,
    publishTimeout: Duration = SmartCacheDefaults.DEFAULT_PUBLISH_TIMEOUT,
    eventSink: CacheEventSink = CacheEventSink { },
) {
    /** Clave mayor que MAX_KEY_BYTES ⇒ `IllegalArgumentException` antes de encolar, igual que put y get (PLAN-DEFECT-020). */
    fun enqueue(
        cacheName: String,
        effectiveSchemaVersion: String,
        encodedKey: String,
    ): PublishTicket = TODO("T-4.4")

    fun enqueueAll(
        cacheName: String,
        effectiveSchemaVersion: String,
    ): PublishTicket = TODO("T-4.4")

    /** HEARTBEAT por la misma cola y con la misma sequence que las invalidaciones (PLAN-DEFECT-020). */
    fun enqueueHeartbeat(): PublishTicket = TODO("T-4.4")

    fun lastAssignedSequence(): Long = TODO("T-4.4")

    /**
     * Contador de desbordamientos de la cola de publicación (`invalidationPublishOverflows`, PLAN-DEFECT-020). Cuenta episodios de
     * desbordamiento: un vaciado de la cola por desbordamiento suma 1, con independencia de cuántas solicitudes se descarten en él.
     * AT-D10 exige 1 tras una ráfaga de 10.000 solicitudes con capacidad 2.
     */
    fun overflowCount(): Long = TODO("T-4.4")
}

/** Emisor de latidos (T-4.5). Firma según PLAN-DEFECT-017 (aprobada). */
@OptIn(InternalSmartCacheApi::class)
internal class HeartbeatEmitter(
    scope: CoroutineScope,
    publisher: InvalidationPublisher,
    randomSource: RandomSource,
    heartbeatInterval: Duration = SmartCacheDefaults.DEFAULT_HEARTBEAT_INTERVAL,
) {
    fun start(): Unit = TODO("T-4.5")

    fun close(): Unit = TODO("T-4.5")
}

/** Coordinador de invalidaciones (T-4.6a actor y huecos; T-4.6b salud). Firma según PLAN-DEFECT-017 (aprobada). */
@OptIn(InternalSmartCacheApi::class)
internal class InvalidationCoordinator(
    scope: CoroutineScope,
    originId: UUID,
    bus: io.github.edgar2701.smartcache.spi.InvalidationBus,
    wallClock: WallClock,
    monotonicClock: MonotonicClock,
    tracker: InvalidationTracker,
    publisher: InvalidationPublisher,
    localCaches: Map<String, LocalCache>,
    gapEpisodesBeforeDegrading: Int = SmartCacheDefaults.DEFAULT_GAP_EPISODES_BEFORE_DEGRADING,
    gapWindow: Duration = SmartCacheDefaults.DEFAULT_GAP_WINDOW,
    heartbeatInterval: Duration = SmartCacheDefaults.DEFAULT_HEARTBEAT_INTERVAL,
    heartbeatTimeout: Duration = SmartCacheDefaults.DEFAULT_HEARTBEAT_TIMEOUT,
    failOnBusUnavailable: Boolean = false,
    startTimeout: Duration = SmartCacheDefaults.DEFAULT_START_TIMEOUT,
    eventSink: CacheEventSink = CacheEventSink { },
    logger: SmartCacheLogger = SmartCacheLogger.NOOP,
) {
    /**
     * Arranque (§6.3): suscribe, encola un latido con `publisher.enqueueHeartbeat()` y espera su *loopback* hasta `startTimeout`
     * (PLAN-DEFECT-021, PLAN-DEFECT-022).
     */
    suspend fun start(): Unit = TODO("T-4.6a")

    fun onBusMessage(bytes: ByteArray): Unit = TODO("T-4.6a")

    fun close(): Unit = TODO("T-4.6a")

    /** Salud del canal (PLAN §5.6, PLAN-DEFECT-020). Lectura; la transición la hace T-4.6b. */
    val health: io.github.edgar2701.smartcache.api.ManagerHealth get() = TODO("T-4.6b")

    /** Estado del canal para los lectores (§6.3, PLAN-DEFECT-022). */
    val isChannelDegraded: Boolean get() = TODO("T-4.6a")

    val degradedReason: io.github.edgar2701.smartcache.api.DegradedReason? get() = TODO("T-4.6a")

    /** Contadores del coordinador (PLAN-DEFECT-022). */
    val stats: CoordinatorStats get() = TODO("T-4.6a")
}

/** Contadores que mantiene el coordinador; subconjunto de `ManagerStats` (PLAN-DEFECT-022). */
internal data class CoordinatorStats(
    val sequenceGaps: Long,
    val gapEpisodes: Long,
    val silenceDetections: Long,
    val degradedTransitions: Long,
    val messagesIgnored: Long,
    val messagesIgnoredByReason: Map<String, Long>,
)

/** Pasarela de L2 con su *timeout* (T-5.2a). */
internal class L2Gateway {
    suspend fun <T> call(
        operation: io.github.edgar2701.smartcache.api.L2Operation,
        timeout: Duration,
        block: suspend () -> T,
    ): T = TODO("T-5.2a")
}

/** Cortacircuitos de L2 (T-5.9). */
internal class L2CircuitBreaker {
    fun tryAcquire(): Boolean = TODO("T-5.9")

    fun onSuccess(): Unit = TODO("T-5.9")

    fun onFailure(): Unit = TODO("T-5.9")

    fun onAbandoned(): Unit = TODO("T-5.9")

    val isOpen: Boolean get() = TODO("T-5.9")
}
