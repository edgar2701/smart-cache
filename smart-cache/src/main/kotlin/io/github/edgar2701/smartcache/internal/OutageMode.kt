// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The steps of the recovery of §3.2, for [Checkpoints.beforeRecoveryStep]. */
internal enum class RecoveryStep { DELETE_PENDING, BUMP_MARKS, CLEAR_MEMORY, SWITCH }

internal object OutageLimits {
    val PROBE_INTERVAL: Duration = 5.seconds
    const val PENDING_LIMIT = 100_000
}
