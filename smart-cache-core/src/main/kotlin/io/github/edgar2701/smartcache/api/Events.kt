// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import java.util.UUID

// Eventos de caché (PLAN §5.6, tabla de CacheEvent). Ningún campo contiene claves ni valores. Esqueleto de T-R.1.

/** Evento sellado. `L1Hit`, `L2Hit` y `Miss` no son eventos: solo incrementan `CacheStats`. */
public sealed interface CacheEvent {
    public val cacheName: String?
}

public enum class L2Operation { GET, SET, DELETE, DELETE_BY_PREFIX }

public enum class InvalidationType { INVALIDATE, INVALIDATE_ALL }

public enum class MessageIgnoredReason {
    FUTURE_VERSION,
    MALFORMED,
    UNKNOWN_CACHE,
    UNKNOWN_ORIGIN_LIMIT,
    STALE,
    DUPLICATE,
    SEQUENCE_JUMP,
    FORGED_OWN_ORIGIN,
}

public enum class CodecErrorReason {
    MAGIC,
    VERSION,
    FLAGS,
    TRUNCATED,
    SIZE,
    DECODE,
    ENCODE,
    FORMAT_MISMATCH,
    COMPRESSION_UNAVAILABLE,
    COMPRESSION_FAILED,
    UNSUPPORTED_SHAPE,
    TOO_DEEP,
}

public enum class PopulateSkipReason { TICKET_INVALID, DEGRADED, NOT_APPLIED, INVALID_WEIGHT }

public data class LoadSucceeded(
    override val cacheName: String,
    val durationNanos: Long,
) : CacheEvent

public data class LoadReturnedNull(
    override val cacheName: String,
    val durationNanos: Long,
) : CacheEvent

public data class LoadFailed(
    override val cacheName: String,
    val durationNanos: Long,
    /** Nombre simple de la clase de la excepción. */
    val errorType: String,
) : CacheEvent

public data class LoaderTimedOut(
    override val cacheName: String,
) : CacheEvent

public data class L2Error(
    override val cacheName: String,
    val operation: L2Operation,
    val errorType: String,
) : CacheEvent

public data class CodecError(
    override val cacheName: String,
    val reason: CodecErrorReason,
) : CacheEvent

public data class ValueRejected(
    override val cacheName: String,
    val sizeBytes: Long,
    val limitBytes: Long,
) : CacheEvent

public data class PopulateSkipped(
    override val cacheName: String,
    val reason: PopulateSkipReason,
) : CacheEvent

public data class InvalidationSent(
    override val cacheName: String,
    val keyCount: Int,
) : CacheEvent

public data class InvalidationReceived(
    override val cacheName: String,
    val keyCount: Int,
    val originId: UUID,
    val type: InvalidationType,
) : CacheEvent

public data class InvalidationNotConfirmed(
    override val cacheName: String,
) : CacheEvent

/** Evento de manager: `cacheName` es `null` (PLAN §5.6). */
public data class SequenceGapDetected(
    val originId: UUID,
) : CacheEvent {
    override val cacheName: String? get() = null
}

public data class ChannelSilenceDetected(
    val silenceMillis: Long,
) : CacheEvent {
    override val cacheName: String? get() = null
}

public data class Degraded(
    val reason: DegradedReason,
) : CacheEvent {
    override val cacheName: String? get() = null
}

public data object Recovered : CacheEvent {
    override val cacheName: String? get() = null
}

public data class MessageIgnored(
    val reason: MessageIgnoredReason,
    val originId: UUID?,
) : CacheEvent {
    override val cacheName: String? get() = null
}

public data class L2CircuitOpened(
    val openForMillis: Long,
) : CacheEvent {
    override val cacheName: String? get() = null
}

public data object L2CircuitClosed : CacheEvent {
    override val cacheName: String? get() = null
}
