// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

/**
 * What an application learns from a [SmartCaches] without reading its log. It is optional: register it when the instance
 * is created, with [SmartCaches.remote] or [SmartCaches.tiered]. Every function does nothing by default, so implement
 * only the ones you need.
 *
 * ```kotlin
 * class OutageListener(
 *     private val outageStarted: (atStartup: Boolean, reason: String) -> Unit,
 *     private val outageEnded: () -> Unit,
 * ) : SmartCacheListener {
 *     override fun onOutageStarted(event: OutageStartedEvent) {
 *         outageStarted(event.atStartup, event.reason)
 *     }
 *
 *     override fun onOutageEnded(event: OutageEndedEvent) {
 *         outageEnded()
 *     }
 * }
 * ```
 *
 * - The calls are made on a daemon thread of the instance, `smart-cache-events`, one at a time: never on a thread of the
 *   Valkey client or of a caller of the cache.
 * - One at a time is for each instance: a listener given to two instances can be called by both at once, and the events
 *   do not say which instance they come from.
 * - The first event can arrive before [SmartCaches.remote] or [SmartCaches.tiered] return.
 * - If a function blocks, only the events wait: the cache goes on. Afterwards the listener gets only the current state,
 *   and only if it differs from the last one it received, so it may miss whole outages.
 * - If it throws, the class name of what it threw is logged, once per class, and the next events go on.
 * - It can call the cache, and `close()`.
 * - [SmartCaches.close] waits at most 1 s for it and discards what is left. Closing during an outage does not report its
 *   end.
 */
public interface SmartCacheListener {
    /** The instance entered outage mode: Valkey does not answer. */
    public fun onOutageStarted(event: OutageStartedEvent) {}

    /** Valkey answers again and the instance is back in normal mode. */
    public fun onOutageEnded(event: OutageEndedEvent) {}
}

/** The start of an outage, for [SmartCacheListener.onOutageStarted]. */
public class OutageStartedEvent internal constructor(
    /** Whether Valkey did not answer while the instance was being created. */
    public val atStartup: Boolean,
    /** The class name of the failure, as in the log. It holds no key, value or password. */
    public val reason: String,
)

/** The end of an outage, for [SmartCacheListener.onOutageEnded]. It has no data yet. */
public class OutageEndedEvent internal constructor()
