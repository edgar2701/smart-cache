// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import io.github.edgar2701.smartcache.valkey.StandaloneValkey

/** The scenarios, in the order they run. [id] is what `-Pcomparison.scenario` takes. */
internal enum class Scenario(
    val id: String,
    val title: String,
    val measure: suspend (StandaloneValkey, Kind) -> List<Measured>,
    /** Whether Valkey is healthy from start to end; the others check it up to their outage. */
    val alwaysHealthy: Boolean = true,
) {
    READS("reads", "Repeated reads of loaded keys", ::reads),
    CHANGES("changes", "Changes", ::changes),
    MISSING("missing", "Simultaneous reads of a missing key", ::missing),
    TWO_INSTANCES("two-instances", "Two instances that read and change the same keys", ::twoInstances),
    PAUSED("paused", "Valkey down: paused", ::paused, alwaysHealthy = false),
    STOPPED("stopped", "Valkey down: stopped and started with its data", ::stopped, alwaysHealthy = false),
}
