// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

/**
 * The pub/sub channel of `tiered` (`prefix:inv`), shared by every cache of one
 * [io.github.edgar2701.smartcache.SmartCaches]. It carries text and knows nothing about caches or marks: the owner
 * encodes and parses [InvalidationMessage].
 *
 * Delivery is push, through the [listen] callback, never polling. The callback may run on a thread of the client and
 * at any time, also while a `publish` of the same instance is running; it must not block for long. The bus may lose,
 * delay or repeat messages (PLAN §3.3): whoever listens must tolerate that.
 */
internal interface InvalidationBus {
    /** Sets the one receiver of the messages of the channel. Messages that arrive before it is set are dropped. */
    fun listen(listener: (String) -> Unit)

    /** Publishes [message] on the channel. May throw: the caller logs the failure and goes on. */
    suspend fun publish(message: String)

    /** Subscribes to the channel if it is not subscribed yet. May throw [L2StoreException]. */
    suspend fun subscribe()

    /** Stops delivering messages. Calling it again has no effect. */
    suspend fun close()
}
