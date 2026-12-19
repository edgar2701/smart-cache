// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// Valores por defecto con nombre (PLAN §6.6). Única fuente: el código no repite estos números. Esqueleto de T-R.1.
// Las constantes derivadas y las que se fijan en T-9.5 no están aquí.

public object SmartCacheDefaults {
    public const val DEFAULT_L1_MAXIMUM_ENTRIES: Long = 10_000
    public const val ABSENT_ENTRY_WEIGHT: Int = 1
    public const val DEFAULT_L2_FAILURES_TO_OPEN: Int = 5
    public val DEFAULT_L2_CIRCUIT_OPEN_INITIAL: Duration = 1.seconds
    public val DEFAULT_L2_CIRCUIT_OPEN_MAX: Duration = 30.seconds
    public const val L2_CIRCUIT_BACKOFF_MULTIPLIER: Int = 2
    public val DEFAULT_INVALIDATE_ALL_TIMEOUT: Duration = 10.minutes
    public const val MAX_SEQUENCE_JUMP: Long = 100_000
    public const val MAX_KNOWN_ORIGINS: Int = 1_024
    public const val MAX_CONCURRENT_DECOMPRESSIONS: Int = 8
    public const val TRACKER_HASH_MULTIPLIER: Int = 31
    public const val INVALID_WEIGHT_SENTINEL: Int = -1
    public const val SCHEMA_SYNC_QUEUE_FULL_ERROR_TYPE: String = "SchemaSyncQueueFull"
    public const val POLL_IDLE_DELAY_INITIAL_MILLIS: Long = 1
    public const val POLL_IDLE_DELAY_MAX_MILLIS: Long = 20
    public const val HAPPY_PATH_MAX_LINES_PRODUCTION: Int = 12
    public const val RED_TEST_TIMEOUT_SECONDS: Long = 10
    public const val VALKEY_VERSION_FOR_CI: String = "9.2.1"

    // Sobre de valor (PLAN §7.2, tabla de constantes de §8). Transcritas del plan para T-4.3; sin lógica.
    public const val ENVELOPE_MAGIC_BYTE: Int = 0x53
    public const val ENVELOPE_FORMAT_VERSION: Int = 1
    public const val ENVELOPE_HEADER_BYTES: Int = 13
    public const val ENVELOPE_FLAG_COMPRESSED: Int = 0x01
    public const val ENVELOPE_FLAG_ABSENT: Int = 0x02
    public const val ENVELOPE_JSON_FIRST_BYTE: Int = 0x7B
    public const val ENVELOPE_OVERHEAD_MAX_BYTES: Int = 256
    public val DEFAULT_L1_TTL: Duration = 30.seconds
    public val DEFAULT_L2_TTL: Duration = 10.minutes
    public const val DEFAULT_L2_TTL_JITTER_RATIO: Double = 0.10
    public val DEFAULT_HEARTBEAT_INTERVAL: Duration = 5.seconds
    public val DEFAULT_HEARTBEAT_TIMEOUT: Duration = 15.seconds
    public const val HEARTBEAT_JITTER_RATIO: Double = 0.20
    public const val HEARTBEAT_TIMEOUT_MIN_INTERVALS: Int = 2
    public const val WATCHDOG_DIVISOR: Int = 4
    public val DEFAULT_PUBLISH_TIMEOUT: Duration = 2.seconds
    public val DEFAULT_START_TIMEOUT: Duration = 10.seconds
    public val DEFAULT_L2_REQUEST_TIMEOUT: Duration = 1.seconds
    public val DEFAULT_LOAD_TIMEOUT: Duration = 5.seconds
    public const val DEFAULT_MAX_VALUE_BYTES: Int = 1_048_576
    public const val MAX_KEY_BYTES: Int = 1_024
    public const val TRACKER_STRIPE_COUNT: Int = 1_024
    public const val PUBLISH_QUEUE_CAPACITY: Int = 10_000
    public const val COORDINATOR_QUEUE_CAPACITY: Int = 10_000
    public const val SCHEMA_SYNC_QUEUE_CAPACITY: Int = 1_000
    public const val MAX_KEYS_PER_INVALIDATION_MESSAGE: Int = 100
    public const val MAX_WIRE_MESSAGE_BYTES: Int = 32_768
    public const val SCAN_BATCH_SIZE: Int = 500
    public const val ORIGIN_RETENTION_FACTOR: Int = 5
    public const val RECOVERY_CONSECUTIVE_HEARTBEATS: Int = 2
    public const val DEFAULT_GAP_EPISODES_BEFORE_DEGRADING: Int = 3
    public val DEFAULT_GAP_WINDOW: Duration = 60.seconds
    public val POLL_ERROR_BACKOFF_INITIAL: Duration = 200.milliseconds
    public val POLL_ERROR_BACKOFF_MAX: Duration = 5.seconds
    public const val POLL_BACKLOG_WARN_THRESHOLD: Int = 10_000
    public const val HAPPY_PATH_MAX_LINES_KOTLIN: Int = 10
    public const val HAPPY_PATH_MAX_LINES_JAVA: Int = 14
    public const val GLIDE_BOUNDARY_MAX_LINES: Int = 200
    public const val CLASS_FILE_MAJOR_JAVA_11: Int = 55
    public const val CLASS_FILE_MAJOR_JAVA_17: Int = 61
    public const val FLAKY_CHECK_RUNS: Int = 200
    public const val KOVER_MIN_LINE_PERCENT: Int = 90
    public const val DEFAULT_SCHEMA_VERSION: String = "1"
    public const val DEFAULT_MIN_COMPRESSION_SIZE_BYTES: Int = 1_024
    public const val COMPRESSION_MIN_GAIN_RATIO: Double = 0.95
    public const val COMPRESSOR_WIRE_ID_NONE: Int = 0
    public const val COMPRESSOR_WIRE_ID_LZ4: Int = 1
    public const val COMPRESSOR_WIRE_ID_ZSTD_RESERVED: Int = 2
    public const val CUSTOM_WIRE_ID_MIN: Int = 3
    public const val CORE_JAR_MAX_BYTES_MECHANISM_TEST: Long = 1_048_576
    public const val TEST_RANDOM_SEED: Long = 42
    public const val MIN_VERSION_JACKSON2: String = "2.21"
    public const val MIN_VERSION_JACKSON3: String = "3.1"
    public const val MIN_VERSION_OTEL_API: String = "1.40"
    public const val ALL_CACHES: String = "*"
}
