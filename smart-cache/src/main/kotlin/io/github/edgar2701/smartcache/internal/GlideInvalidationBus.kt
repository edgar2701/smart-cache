// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.models.GlideString.gs
import glide.api.models.PubSubMessage
import glide.api.models.configuration.BaseSubscriptionConfiguration
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.milliseconds

/**
 * [InvalidationBus] over the GLIDE client of the [GlideL2Store] of the same `tiered` instance: one client does both
 * ([GlideConnection]). GLIDE 2.6.0 speaks RESP3, where a subscribed connection still runs ordinary commands (GLIDE's
 * "PubSub model" documentation; checked against Valkey 9.2.1 by `GlideInvalidationBusTest` in `valkeyTest`).
 *
 * Messages arrive through GLIDE's callback ([Receiver]), on a thread of GLIDE, never by polling. After a lost
 * connection GLIDE subscribes again by itself; what is published meanwhile is lost (PLAN §3.3). When Valkey did not
 * answer at startup, [subscribe] runs again on recovery, before the instance goes back to normal mode (§3.2).
 *
 * [publish] goes through the same client, so GLIDE's `requestTimeout` bounds it. A failure keeps only the class name of
 * GLIDE's error ([L2StoreException.reason]): its message could hold the key.
 *
 * The client belongs to the store: [close] stops the delivery and withdraws the subscription
 * ([GlideConnection.unsubscribe]), and closing the store closes the client.
 */
internal class GlideInvalidationBus internal constructor(
    private val connection: GlideConnection,
    private val channel: String,
) : InvalidationBus {
    private val receiver: Receiver = checkNotNull(connection.receiver) { "a bus needs a connection with a receiver" }

    @Volatile private var subscribed = false

    /** Set before the first `SUBSCRIBE`: GLIDE keeps wanting the channel also when that one fails. */
    @Volatile private var requested = false

    /** GLIDE's future of the last `SUBSCRIBE`: it can still be in flight when [close] runs. */
    @Volatile private var lastSubscribe: CompletableFuture<*>? = null

    override fun listen(listener: (String) -> Unit) {
        receiver.listener = listener
    }

    override suspend fun publish(message: String) {
        // GLIDE's order: the message first, then the channel.
        connection.call { it.publish(gs(message), gs(channel)) }
    }

    /**
     * Subscribes to the channel and waits for Valkey to confirm it, within `requestTimeout` (and a margin, in case the
     * future of GLIDE never completes). Does nothing once it succeeded: GLIDE keeps the subscription across
     * reconnections.
     */
    override suspend fun subscribe() {
        if (subscribed) return
        val timeoutMillis = connection.requestTimeoutMillis
        requested = true
        try {
            withTimeout(timeoutMillis.toLong().milliseconds + SUBSCRIBE_MARGIN) {
                connection.noAnswerWithoutSeed {
                    connection.call { client -> client.subscribe(setOf(channel), timeoutMillis).also { lastSubscribe = it } }
                }
            }
        } catch (expired: TimeoutCancellationException) {
            throw L2StoreException("TimeoutException", unavailable = true)
        }
        subscribed = true
    }

    override suspend fun close() {
        receiver.listener = null
        if (requested) connection.unsubscribe(channel, lastSubscribe)
    }

    /**
     * GLIDE's subscription callback: hands the text of each message to the listener. It never throws into GLIDE; a
     * failure of the listener is logged with its class name only (the message holds a key).
     */
    internal class Receiver(
        private val logger: System.Logger,
    ) : BaseSubscriptionConfiguration.MessageCallback {
        @Volatile var listener: ((String) -> Unit)? = null

        override fun accept(
            message: PubSubMessage,
            context: Any?,
        ) {
            val target = listener ?: return
            try {
                target(String(message.message.bytes, Charsets.UTF_8))
            } catch (failure: Exception) {
                logger.log(System.Logger.Level.WARNING, "Handling an invalidation message failed: ${failure.javaClass.simpleName}")
            }
        }
    }

    /** The store and the bus of one `tiered` instance, over one client. */
    class Connection(
        val store: GlideL2Store,
        val bus: GlideInvalidationBus,
    )

    companion object {
        private val SUBSCRIBE_MARGIN = 5_000.milliseconds

        /**
         * A store and a bus whose Valkey answered and confirmed the subscription, for the tests against a real server:
         * unlike `tiered`, it throws when Valkey does not answer instead of starting in outage mode.
         *
         * @throws L2StoreException when it cannot connect or subscribe; it holds the simple class name of the error.
         */
        fun connect(
            config: ValkeyConfig,
            channel: String,
            logger: System.Logger = System.getLogger(CacheRuntime.LOGGER_NAME),
        ): Connection {
            val opened = GlideConnection.open(config, channel, logger)
            opened.down?.let { down ->
                opened.store.connection.close()
                throw down
            }
            return Connection(opened.store, checkNotNull(opened.bus))
        }
    }
}
