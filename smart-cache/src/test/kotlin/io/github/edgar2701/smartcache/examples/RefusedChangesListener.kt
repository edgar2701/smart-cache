// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.OutageEndedEvent
import io.github.edgar2701.smartcache.OutageStartedEvent
import io.github.edgar2701.smartcache.RefusedChangesEvent
import io.github.edgar2701.smartcache.SmartCacheListener
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig

/** Passes what the cache reports to your metrics or alerts. */
class CacheListener(
    private val refusedChanges: (cacheName: String, refused: Long, untracked: Long, waiting: Int) -> Unit,
    private val outageStarted: (reason: String) -> Unit,
    private val outageEnded: () -> Unit,
) : SmartCacheListener {
    // Valkey refused to delete changed keys, so it may still hold their old values. `write` does not throw for this.
    override fun onRefusedChanges(event: RefusedChangesEvent) {
        refusedChanges(event.cacheName, event.refused, event.untracked, event.waiting)
    }

    // Valkey does not answer.
    override fun onOutageStarted(event: OutageStartedEvent) {
        outageStarted(event.reason)
    }

    override fun onOutageEnded(event: OutageEndedEvent) {
        outageEnded()
    }
}

fun connectWithListener(listener: CacheListener): SmartCaches =
    SmartCaches.tiered(
        ValkeyConfig.host("valkey.internal").withPassword(System.getenv("VALKEY_PASSWORD")),
        prefix = "my-app",
        listener = listener,
    )
