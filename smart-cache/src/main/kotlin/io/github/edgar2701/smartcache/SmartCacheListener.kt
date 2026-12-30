// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

/**
 * What an application learns from a [SmartCaches] without reading its log. It is optional: register it when the instance
 * is created, with [SmartCaches.remote] or [SmartCaches.tiered]. Every function does nothing by default, so implement
 * only the ones you need.
 *
 * ```kotlin
 * class CacheListener(
 *     private val outageStarted: (atStartup: Boolean, reason: String) -> Unit,
 *     private val outageEnded: () -> Unit,
 *     private val refusedChanges: (cacheName: String, refused: Long, untracked: Long, waiting: Int) -> Unit,
 * ) : SmartCacheListener {
 *     override fun onRefusedChanges(event: RefusedChangesEvent) {
 *         refusedChanges(event.cacheName, event.refused, event.untracked, event.waiting)
 *     }
 *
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
 * - If a function blocks, only the events wait: the cache goes on. Of the outage, the listener gets afterwards only the
 *   current state, and only if it differs from the last one it received, so it may miss whole outages. Of the refused
 *   changes nothing is lost: the counts add up into one event per cache.
 * - [onRefusedChanges] is called at most once per second for each cache: the first event goes at once, and what happens
 *   within the second after it goes in one event when that second passes.
 * - There is no order between the events of an outage and those of the refused changes.
 * - If it throws, the class name of what it threw is logged, once per class, and the next events go on.
 * - It can call the cache, and `close()`.
 * - [SmartCaches.close] sends one last event of refused changes for each cache that has something to say, without waiting
 *   for its second. It waits at most 1 s for the listener and discards what is left; it does not wait, and discards it,
 *   if the listener is the one that calls it. Closing during an outage does not report its end.
 */
public interface SmartCacheListener {
    /**
     * Valkey refused to delete or replace changed keys of a cache, or some refused keys were closed since the previous
     * call, or some changes are not tracked any more.
     */
    public fun onRefusedChanges(event: RefusedChangesEvent) {}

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

/**
 * What happened to the changes of one cache that Valkey refused (a `put`, `invalidate` or `write`), for
 * [SmartCacheListener.onRefusedChanges]. A key counts as refused once, and is later counted once as [deleted], [expired]
 * or [untracked]. Another refusal or change of it meanwhile, or an outage, counts nothing. [refused], [deleted],
 * [expired] and [untracked] count since the previous event of the cache, and at least one of them is not zero. It holds no
 * key, value or password.
 */
public class RefusedChangesEvent internal constructor(
    /** The name of the cache. */
    public val cacheName: String,
    /** The keys whose change Valkey refused: it may keep their old values. */
    public val refused: Long,
    /** The refused keys that Valkey later accepted to delete or replace. */
    public val deleted: Long,
    /** The refused keys whose `ttl` passed first: Valkey no longer holds the old value, and the deletion is not retried. */
    public val expired: Long,
    /**
     * The changes that nobody will send to Valkey any more, so it may keep their old values until `ttl`: more than
     * 100 000 changed keys were waiting, or the instance was closed. It counts changes and not keys, also changes that
     * were never refused, such as those of an outage. When the instance closes it is an upper bound.
     */
    public val untracked: Long,
    /**
     * The refused keys of the cache that are not deleted yet, at the moment of this event. If it does not go down, the
     * refusal is lasting.
     */
    public val waiting: Int,
    /**
     * The class name of the last refusal since the previous event of the cache, as in the log, or `null` if there was
     * none. It does not tell a failover of Valkey from a missing permission: what does is that [waiting] does not go down.
     */
    public val reason: String?,
)
