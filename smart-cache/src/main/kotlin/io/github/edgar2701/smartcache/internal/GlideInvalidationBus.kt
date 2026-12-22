// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.BaseClient
import glide.api.models.GlideString.gs
import glide.api.models.PubSubMessage
import glide.api.models.configuration.BaseSubscriptionConfiguration
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.future.await
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * [InvalidationBus] over the GLIDE client of the [GlideL2Store] of the same `tiered` instance: one client does both.
 * GLIDE 2.6.0 speaks RESP3, where a subscribed connection still runs ordinary commands (GLIDE's "PubSub model"
 * documentation; checked against Valkey 9.2.1 by `GlideInvalidationBusTest` in `valkeyTest`).
 *
 * Messages arrive through GLIDE's callback ([Receiver]), on a thread of GLIDE, never by polling. After a lost
 * connection GLIDE subscribes again by itself; what is published meanwhile is lost (PLAN §3.3).
 *
 * [publish] goes through the same client, so GLIDE's `requestTimeout` bounds it. A failure keeps only the class name of
 * GLIDE's error ([L2StoreException.reason]): its message could hold the key.
 *
 * The client belongs to the store: [close] only stops the delivery, and closing the store closes the client.
 */
internal class GlideInvalidationBus private constructor(
    private val client: BaseClient,
    private val channel: String,
    private val receiver: Receiver,
) : InvalidationBus {
    override fun listen(listener: (String) -> Unit) {
        receiver.listener = listener
    }

    override suspend fun publish(message: String) {
        try {
            // GLIDE's order: the message first, then the channel.
            client.publish(gs(message), gs(channel)).await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw L2StoreException(failure.javaClass.simpleName, unavailable = false)
        }
    }

    override suspend fun subscribe() = Unit

    override suspend fun close() {
        receiver.listener = null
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
        /**
         * Creates the client, subscribes it to [channel] and blocks until Valkey confirmed the subscription: `tiered`
         * must not return before notices can arrive. If the subscription fails the client is closed.
         *
         * @throws L2StoreException when it cannot connect or subscribe; it holds the simple class name of the error.
         */
        fun connect(
            config: ValkeyConfig,
            channel: String,
            connectTimeout: java.time.Duration = GlideL2Store.CONNECT_TIMEOUT,
            logger: System.Logger = System.getLogger(CacheRuntime.LOGGER_NAME),
        ): Connection {
            val receiver = Receiver(logger)
            val client = GlideL2Store.connectClient(config, connectTimeout, receiver)
            try {
                val timeoutMillis = connectTimeout.toMillis().coerceIn(1, Int.MAX_VALUE.toLong())
                // GLIDE waits up to timeoutMillis for the confirmation; the outer bound only guards against a future
                // that never completes.
                client.subscribe(setOf(channel), timeoutMillis.toInt()).get(timeoutMillis + SUBSCRIBE_MARGIN_MILLIS, TimeUnit.MILLISECONDS)
            } catch (failure: Exception) {
                // ExecutionException (GLIDE refused or timed out), TimeoutException (the margin) or InterruptedException.
                if (failure is InterruptedException) Thread.currentThread().interrupt()
                closeQuietly(client, logger)
                val reason = if (failure is ExecutionException) (failure.cause ?: failure) else failure
                throw L2StoreException(reason.javaClass.simpleName, unavailable = false)
            }
            return Connection(GlideL2Store(client), GlideInvalidationBus(client, channel, receiver))
        }

        private const val SUBSCRIBE_MARGIN_MILLIS = 5_000L

        private fun closeQuietly(
            client: BaseClient,
            logger: System.Logger,
        ) {
            try {
                client.close()
            } catch (failure: Exception) {
                logger.log(System.Logger.Level.WARNING, "Closing the Valkey client failed: ${failure.javaClass.simpleName}")
            }
        }
    }
}
