// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.BaseClient
import glide.api.GlideClient
import glide.api.GlideClusterClient
import glide.api.models.GlideString
import glide.api.models.GlideString.gs
import glide.api.models.commands.SetOptions
import glide.api.models.configuration.BaseClientConfiguration
import glide.api.models.configuration.BaseSubscriptionConfiguration
import glide.api.models.configuration.ClusterSubscriptionConfiguration
import glide.api.models.configuration.GlideClientConfiguration
import glide.api.models.configuration.GlideClusterClientConfiguration
import glide.api.models.configuration.NodeAddress
import glide.api.models.configuration.ServerCredentials
import glide.api.models.configuration.StandaloneSubscriptionConfiguration
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.future.await
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * [L2Store] over a GLIDE client, standalone or cluster. Only this file and [GlideInvalidationBus] import GLIDE: loading
 * `BaseClient` loads GLIDE's native library, and `local` mode must never do that (PLAN §5.1).
 *
 * GLIDE error messages can hold keys, values or the password, so a failure keeps only the simple class name of the
 * error ([L2StoreException.reason]); the original is neither the cause nor part of the message.
 */
internal class GlideL2Store internal constructor(
    private val client: BaseClient,
) : L2Store {
    override suspend fun get(key: String): ByteArray? = call { client.get(gs(key)) }?.bytes

    override suspend fun set(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
    ): Boolean {
        val options =
            SetOptions
                .builder()
                .expiry(SetOptions.Expiry.Milliseconds(ttl.inWholeMilliseconds.coerceAtLeast(1)))
                .apply { if (onlyIfAbsent) conditionalSetOnlyIfNotExist() }
                .build()
        // `SET ... NX PX` answers OK when it wrote and null when the key already held a value (§5.1).
        return call { client.set(gs(key), gs(value), options) } != null
    }

    override suspend fun delete(key: String) {
        call { client.del(arrayOf<GlideString>(gs(key))) }
    }

    override suspend fun probe(): Unit = throw L2StoreException("NotImplemented", unavailable = true)

    override suspend fun close() {
        try {
            client.close()
        } catch (failure: Exception) {
            throw L2StoreException(failure.javaClass.simpleName, unavailable = false)
        }
    }

    private suspend inline fun <T> call(request: () -> CompletableFuture<T>): T =
        try {
            request().await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw L2StoreException(failure.javaClass.simpleName, unavailable = false)
        }

    companion object {
        val CONNECT_TIMEOUT: java.time.Duration = java.time.Duration.ofSeconds(30)

        /**
         * The GLIDE configuration for [config]: a cluster client if `cluster`, TLS unless `tls = false`. With [onMessage]
         * the client gets a subscription configuration with that callback and no channel yet: [GlideInvalidationBus]
         * subscribes afterwards and waits for the confirmation.
         */
        fun configurationOf(
            config: ValkeyConfig,
            onMessage: BaseSubscriptionConfiguration.MessageCallback? = null,
        ): BaseClientConfiguration {
            val address =
                NodeAddress
                    .builder()
                    .host(config.host)
                    .port(config.port)
                    .build()
            val credentials =
                config.password?.let { password ->
                    ServerCredentials
                        .builder()
                        .password(password)
                        .apply { config.username?.let { username(it) } }
                        .build()
                }
            val timeoutMillis =
                config.requestTimeout
                    .toMillis()
                    .coerceIn(1, Int.MAX_VALUE.toLong())
                    .toInt()
            return if (config.cluster) {
                GlideClusterClientConfiguration
                    .builder()
                    .address(address)
                    .useTLS(config.tls)
                    .requestTimeout(timeoutMillis)
                    .credentials(credentials)
                    .apply {
                        onMessage?.let { subscriptionConfiguration(ClusterSubscriptionConfiguration.builder().callback(it).build()) }
                    }.build()
            } else {
                GlideClientConfiguration
                    .builder()
                    .address(address)
                    .useTLS(config.tls)
                    .requestTimeout(timeoutMillis)
                    .credentials(credentials)
                    .apply {
                        onMessage?.let { subscriptionConfiguration(StandaloneSubscriptionConfiguration.builder().callback(it).build()) }
                    }.build()
            }
        }

        /**
         * Creates the client and blocks until it is connected.
         *
         * @throws L2StoreException when it cannot connect; it holds the simple class name of the error and nothing else.
         */
        fun connect(
            config: ValkeyConfig,
            connectTimeout: java.time.Duration = CONNECT_TIMEOUT,
        ): GlideL2Store = GlideL2Store(connectClient(config, connectTimeout, onMessage = null))

        /** Like [connect], but returns the bare client, with the callback [onMessage] when it is given. */
        fun connectClient(
            config: ValkeyConfig,
            connectTimeout: java.time.Duration,
            onMessage: BaseSubscriptionConfiguration.MessageCallback?,
        ): BaseClient {
            val future: CompletableFuture<out BaseClient> =
                try {
                    when (val configuration = configurationOf(config, onMessage)) {
                        is GlideClusterClientConfiguration -> GlideClusterClient.createClient(configuration)
                        else -> GlideClient.createClient(configuration as GlideClientConfiguration)
                    }
                } catch (failure: Exception) {
                    throw L2StoreException(failure.javaClass.simpleName, unavailable = false)
                } catch (failure: LinkageError) {
                    // The native library did not load on this platform.
                    throw L2StoreException(failure.javaClass.simpleName, unavailable = false)
                }
            return try {
                awaitOrCloseLate(future, connectTimeout, { late -> late.close() })
            } catch (failure: ExecutionException) {
                throw L2StoreException((failure.cause ?: failure).javaClass.simpleName, unavailable = false)
            } catch (failure: TimeoutException) {
                throw L2StoreException(failure.javaClass.simpleName, unavailable = false)
            } catch (interrupted: InterruptedException) {
                throw L2StoreException(interrupted.javaClass.simpleName, unavailable = false)
            }
        }
    }
}
