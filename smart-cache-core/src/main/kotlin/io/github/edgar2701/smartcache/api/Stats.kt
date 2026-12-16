// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

// Estadísticas (PLAN §5.6). `stats()` devuelve instantáneas inmutables. Esqueleto de T-R.1.

/** Estadísticas por caché (`SmartCache.stats()`). */
public data class CacheStats(
    val l1Hits: Long,
    val l2Hits: Long,
    val misses: Long,
    val negativeHits: Long,
    val loadSuccesses: Long,
    val loadNulls: Long,
    val loadFailures: Long,
    val loadTimeouts: Long,
    val loadDurationNanosTotal: Long,
    val l2Errors: Long,
    val codecErrors: Long,
    val codecErrorsByReason: Map<String, Long>,
    val valuesRejected: Long,
    val populatesSkipped: Long,
    val populatesSkippedByReason: Map<String, Long>,
    val invalidationsSent: Long,
    val invalidationsReceived: Long,
    val invalidationsNotConfirmed: Long,
    val negativeCachedWrites: Long,
    val compressedWrites: Long,
    val uncompressedWrites: Long,
    val compressionSavedBytesTotal: Long,
    val encodeNanosTotal: Long,
    val decodeNanosTotal: Long,
    val compressNanosTotal: Long,
    val decompressNanosTotal: Long,
)

/** Estadísticas del manager (`SmartCacheManager.stats()`). */
public data class ManagerStats(
    val sequenceGaps: Long,
    val gapEpisodes: Long,
    val silenceDetections: Long,
    val degradedTransitions: Long,
    val degradedMillis: Long,
    val messagesIgnored: Long,
    val messagesIgnoredByReason: Map<String, Long>,
    val l2CircuitOpenTransitions: Long,
    val l2ShortCircuited: Long,
    val l2CircuitOpen: Boolean,
    val publishQueueDepth: Int,
    val coordinatorQueueDepth: Int,
    val schemaSyncQueueDepth: Int,
    val invalidationPublishOverflows: Long,
)
