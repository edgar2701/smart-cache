// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.BaseClient
import glide.api.GlideClient
import glide.api.GlideClusterClient
import glide.api.models.GlideString
import glide.api.models.GlideString.gs
import glide.api.models.commands.SetOptions
import glide.api.models.configuration.AdvancedGlideClientConfiguration
import glide.api.models.configuration.AdvancedGlideClusterClientConfiguration
import glide.api.models.configuration.BaseClientConfiguration
import glide.api.models.configuration.BaseSubscriptionConfiguration
import glide.api.models.configuration.ClusterSubscriptionConfiguration
import glide.api.models.configuration.GlideClientConfiguration
import glide.api.models.configuration.GlideClusterClientConfiguration
import glide.api.models.configuration.NodeAddress
import glide.api.models.configuration.ServerCredentials
import glide.api.models.configuration.StandaloneSubscriptionConfiguration
import glide.api.models.configuration.TlsAdvancedConfiguration
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration

/**
 * The one GLIDE client of a `remote` or `tiered` instance, shared by its [GlideL2Store] and its [GlideInvalidationBus].
 *
 * A standalone client connects lazily: it is created at once, also with Valkey down, and the first command tells a
 * server that does not answer (`TimeoutException`) from a refused password (`RequestException`). A cluster client
 * connects at creation, so it exists only once a seed answered by TCP ([SeedCheck]); when the cluster was down at
 * startup there is no client, and [ensureClient] creates it when the probe of the outage mode finds a seed.
 *
 * Every failure keeps only the simple class name of GLIDE's error ([L2StoreException.reason]), classified by type
 * ([classifyGlideError]): GLIDE messages can hold keys, values or the password.
 */
internal class GlideConnection internal constructor(
    private val config: ValkeyConfig,
    /** The subscription callback, only in `tiered`. */
    val receiver: GlideInvalidationBus.Receiver?,
    private val seeds: SeedCheck,
    initial: BaseClient?,
    /** Every request of the client goes through it. */
    val limiter: RequestLimiter = RequestLimiter(),
    /** Where the instance logs. */
    private val logger: System.Logger = System.getLogger(CacheRuntime.LOGGER_NAME),
    /** Runs right before the new client is kept; tests use it to close in between. */
    private val beforeClientKept: () -> Unit = {},
    /** Creates the cluster client on recovery; tests replace it. */
    private val connector: () -> BaseClient = { GlideL2Store.connectClient(config, GlideL2Store.CONNECT_TIMEOUT, receiver) },
) {
    @Volatile private var client: BaseClient? = initial

    @Volatile private var closed = false
    private val creating = Mutex()

    // Makes keeping a late client and close() agree on which of the two closes it. Never held while creating or closing.
    private val clientLock = Any()

    // The probe goes to the client itself: no turn of the limiter, no hold of a key and no classification of its failure.
    private val clusterCheck =
        ClusterCheck(
            seedsAnswer = seeds::anyAnswers,
            probe = ::probeSlot,
            timeoutMillis = config.requestTimeoutMillis.toLong(),
        )

    val cluster: Boolean get() = config.cluster

    val requestTimeoutMillis: Int get() = config.requestTimeoutMillis

    /**
     * Runs [request] on the client, in its turn ([RequestLimiter]), and classifies its failure; without a client, Valkey
     * has not answered yet. Cancelling the caller ends its wait, not the request, which is sent all the same. [reads] is
     * the Valkey key of a `GET`, the only order that is probed when no seed answers ([ClusterCheck]); [writes], the one
     * that the order changes, held while uncompleted. An order that writes always names [writes].
     */
    suspend fun <T> call(
        reads: String? = null,
        writes: String? = null,
        request: (BaseClient) -> CompletableFuture<T>,
    ): T =
        exchange({ if (reads == null) seeds.anyAnswers() else clusterCheck.answers(reads) }) { current ->
            limiter.send(writes) { request(current) }
        }

    /**
     * [call] of the `SET` of a load on the key [writes]: `null` also when it was not sent ([RequestLimiter.sendLoaded]).
     */
    suspend fun <T : Any> callLoaded(
        writes: String,
        isCurrent: () -> Boolean,
        request: (BaseClient) -> CompletableFuture<T?>,
    ): T? = exchange { current -> limiter.sendLoaded(writes, isCurrent) { request(current) } }

    private suspend fun <T> exchange(
        clusterAnswers: suspend () -> Boolean = seeds::anyAnswers,
        send: suspend (BaseClient) -> CompletableFuture<T>,
    ): T {
        val current = client ?: throw L2StoreException("ConnectionException", unavailable = true)
        val reply =
            try {
                send(current)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (notSent: L2StoreException) {
                throw notSent
            } catch (failure: Exception) {
                // GLIDE can also fail before it returns a future, for example on a closed client.
                throw classifyGlideError(failure, cluster, clusterAnswers)
            }
        return try {
            awaitGlide(reply, cluster, clusterAnswers)
        } catch (failure: L2StoreException) {
            // What GLIDE says of a request that `close()` cut short is not a refusal of Valkey.
            if (closed) throw L2StoreException(failure.reason, unavailable = true)
            throw failure
        }
    }

    /** The probe of [ClusterCheck]: a `GET` of another key in the slot of [key], whose value is ignored. */
    private suspend fun probeSlot(key: String) {
        val current = checkNotNull(client) { "no client" }
        current.get(gs(checkNotNull(sameSlotKey(key)) { "no other key in the slot" })).await()
    }

    /** Sends `PING`. */
    suspend fun ping() {
        noAnswerWithoutSeed {
            call { current ->
                when (current) {
                    is GlideClusterClient -> current.ping()
                    is GlideClient -> current.ping()
                    else -> throw IllegalStateException("unknown client")
                }
            }
        }
    }

    /**
     * For the orders of the startup and of the probe, the first of a lazy client. When it cannot open its connection,
     * GLIDE 2.6.0 gives up after a few seconds: with a longer `requestTimeout` that ends in a `RequestException`, the type
     * of a refusal. As in cluster, only the TCP check tells them apart: with no seed answering, it is a Valkey that does not
     * answer. A refused password or permission comes from a server that answers, and stays a refusal.
     */
    suspend fun <T> noAnswerWithoutSeed(order: suspend () -> T): T =
        try {
            order()
        } catch (failure: L2StoreException) {
            if (failure.unavailable || cluster || seeds.anyAnswers()) throw failure
            throw L2StoreException(failure.reason, unavailable = true)
        }

    /**
     * Creates the cluster client that could not be created at startup, once a seed answers by TCP. Throws an
     * unavailable [L2StoreException] while no seed answers, and the refusal of [connector] (never turned into
     * "unavailable") when a seed answers but the client cannot connect: the probe logs it and keeps trying.
     */
    suspend fun ensureClient() {
        if (client != null) return
        creating.withLock {
            if (client != null || closed) return
            if (!seeds.anyAnswers()) throw L2StoreException("ConnectException", unavailable = true)
            // A refusal stays a refusal (a wrong password or TLS setting): the probe logs it and keeps trying.
            // Kept inside the block: a caller cancelled meanwhile gets no result from it, and the client would be lost.
            withContext(Dispatchers.IO) { keep(connector()) }
        }
    }

    /**
     * Keeps [created] as the client, for [close] to close it, and in the same step looks at [closed]: a [close] that ran
     * before the client was kept did not see it, so it is closed here. Only one of the two closes it: GLIDE's check of a
     * closed client is not atomic.
     */
    private fun keep(created: BaseClient) {
        beforeClientKept()
        val late =
            synchronized(clientLock) {
                client = created
                closed
            }
        if (late) created.close()
    }

    /**
     * Withdraws the subscription to [channel], before [close]. Without it GLIDE 2.6.0, once the client is dropped, tries
     * to subscribe again and writes an `ERROR` to standard output.
     *
     * GLIDE is told once to stop wanting the channel; then, with Valkey answering, this waits until GLIDE says it is not
     * subscribed any more. GLIDE's blocking `unsubscribe` is not used: a user without the `UNSUBSCRIBE` permission (which
     * the library does not require) would get an `ERROR` line per attempt. It takes no turn and does not wait in line,
     * blocks for about [UNSUBSCRIBE_WAIT_MILLIS] at most and never throws: what it could not do is logged at `DEBUG`.
     */
    fun unsubscribe(channel: String) {
        val current = client ?: return
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(UNSUBSCRIBE_WAIT_MILLIS)

        fun <T> CompletableFuture<T>.within(): T = get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
        try {
            current.unsubscribeLazy(setOf(channel)).within()
            if (limiter.gate.isDown) return
            while (channel in subscribedChannels(current).within()) {
                if (deadline - System.nanoTime() <= TimeUnit.MILLISECONDS.toNanos(2 * UNSUBSCRIBE_POLL_MILLIS)) {
                    logger.log(
                        System.Logger.Level.DEBUG,
                        "Valkey did not confirm the unsubscription within $UNSUBSCRIBE_WAIT_MILLIS ms: closing all the same",
                    )
                    return
                }
                Thread.sleep(UNSUBSCRIBE_POLL_MILLIS)
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (failure: Exception) {
            // Its message could hold the channel; closing goes on either way.
            logger.log(System.Logger.Level.DEBUG, "Unsubscribing before closing failed: ${failure.javaClass.simpleName}")
        }
    }

    /** The channels that GLIDE says it is subscribed to. It asks GLIDE's core, not Valkey. */
    private fun subscribedChannels(current: BaseClient): CompletableFuture<List<String>> =
        when (current) {
            is GlideClusterClient -> current.subscriptions.thenApply { it.actualSubscriptions.values.flatten() }
            is GlideClient -> current.subscriptions.thenApply { it.actualSubscriptions.values.flatten() }
            else -> throw IllegalStateException("unknown client")
        }

    fun close() {
        val kept =
            synchronized(clientLock) {
                closed = true
                client
            }
        limiter.close()
        kept?.close()
    }

    companion object {
        private const val UNSUBSCRIBE_WAIT_MILLIS = 500L
        private const val UNSUBSCRIBE_POLL_MILLIS = 5L

        /**
         * Opens the connection of an instance and checks that Valkey answers: `PING`, and in `tiered` ([receiver]) the
         * subscription to [channel] too. Returns the connection and, when Valkey did not answer, the failure to start
         * the outage mode with (PLAN §2 "Startup").
         *
         * @throws L2StoreException when Valkey refused the connection (a password or a permission) or, in cluster,
         * when a seed answers but the client cannot connect (for example, a wrong TLS setting).
         */
        fun open(
            config: ValkeyConfig,
            channel: String?,
            logger: System.Logger,
        ): Opened {
            val receiver = channel?.let { GlideInvalidationBus.Receiver(logger) }
            val seeds = SeedCheck.of(config)
            val client =
                if (config.cluster && !runBlocking { seeds.anyAnswers() }) {
                    null
                } else {
                    GlideL2Store.connectClient(config, GlideL2Store.CONNECT_TIMEOUT, receiver)
                }
            val connection = GlideConnection(config, receiver, seeds, client, logger = logger)
            val store = GlideL2Store(connection)
            val bus = channel?.let { GlideInvalidationBus(connection, it) }
            if (client == null) return Opened(store, bus, L2StoreException("ConnectException", unavailable = true))
            val down =
                try {
                    runBlocking {
                        store.probe()
                        bus?.subscribe()
                    }
                    null
                } catch (failure: L2StoreException) {
                    if (!failure.unavailable) {
                        connection.close()
                        throw failure
                    }
                    failure
                }
            return Opened(store, bus, down)
        }
    }

    /** What [open] returns. [down] is set when Valkey did not answer: the instance starts in outage mode. */
    class Opened(
        val store: GlideL2Store,
        val bus: GlideInvalidationBus?,
        val down: L2StoreException?,
    )
}

/** [L2Store] over the client of a [GlideConnection], standalone or cluster. */
internal class GlideL2Store internal constructor(
    internal val connection: GlideConnection,
) : L2Store {
    override suspend fun get(key: String): ByteArray? = connection.call(reads = key) { it.get(gs(key)) }?.bytes

    override suspend fun set(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
    ): Boolean {
        val options = setOptions(ttl, onlyIfAbsent)
        // `SET ... NX PX` answers OK when it wrote and null when the key already held a value (§5.1).
        return connection.call(writes = key) { it.set(gs(key), gs(value), options) } != null
    }

    override suspend fun setLoaded(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
        isCurrent: () -> Boolean,
    ): Boolean {
        val options = setOptions(ttl, onlyIfAbsent)
        return connection.callLoaded(key, isCurrent) { it.set(gs(key), gs(value), options) } != null
    }

    private fun setOptions(
        ttl: Duration,
        onlyIfAbsent: Boolean,
    ): SetOptions =
        SetOptions
            .builder()
            .expiry(SetOptions.Expiry.Milliseconds(ttl.inWholeMilliseconds.coerceAtLeast(1)))
            .apply { if (onlyIfAbsent) conditionalSetOnlyIfNotExist() }
            .build()

    override suspend fun delete(key: String) {
        connection.call(writes = key) { it.del(arrayOf<GlideString>(gs(key))) }
    }

    override fun follow(gate: OutageGate) {
        connection.limiter.gate = gate
    }

    /** Creates the cluster client if it could not be created yet, then `PING`. */
    override suspend fun probe() {
        connection.ensureClient()
        connection.ping()
    }

    override suspend fun close() {
        try {
            connection.close()
        } catch (failure: Exception) {
            throw L2StoreException(failure.javaClass.simpleName, unavailable = false)
        }
    }

    companion object {
        val CONNECT_TIMEOUT: java.time.Duration = java.time.Duration.ofSeconds(30)

        /**
         * The GLIDE configuration for [config]: a cluster client if `cluster`, TLS unless `tls` is false, the limit of
         * requests in flight ([RequestLimiter]), and a lazy
         * connection in standalone (see [GlideConnection]). With [onMessage] the client gets a subscription
         * configuration with that callback and no channel yet: [GlideInvalidationBus] subscribes afterwards and waits
         * for the confirmation.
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
            return if (config.cluster) {
                GlideClusterClientConfiguration
                    .builder()
                    .address(address)
                    .useTLS(config.tls)
                    .requestTimeout(config.requestTimeoutMillis)
                    .inflightRequestsLimit(RequestLimiter.GLIDE_LIMIT)
                    .credentials(credentials)
                    .apply {
                        tlsConfigurationOf(config)?.let { tls ->
                            advancedConfiguration(
                                AdvancedGlideClusterClientConfiguration.builder().tlsAdvancedConfiguration(tls).build(),
                            )
                        }
                        onMessage?.let { subscriptionConfiguration(ClusterSubscriptionConfiguration.builder().callback(it).build()) }
                    }.build()
            } else {
                GlideClientConfiguration
                    .builder()
                    .address(address)
                    .useTLS(config.tls)
                    .requestTimeout(config.requestTimeoutMillis)
                    .inflightRequestsLimit(RequestLimiter.GLIDE_LIMIT)
                    .credentials(credentials)
                    .lazyConnect(true)
                    // By default GLIDE gives up a connection attempt after 2 s and reports it as a refusal. Above
                    // requestTimeout, a server that accepts and does not answer ends in a TimeoutException, as it should.
                    // Never below that default, however short requestTimeout is.
                    .advancedConfiguration(
                        AdvancedGlideClientConfiguration
                            .builder()
                            .connectionTimeout(connectionTimeoutMillis(config))
                            .apply { tlsConfigurationOf(config)?.let { tlsAdvancedConfiguration(it) } }
                            .build(),
                    ).apply {
                        onMessage?.let { subscriptionConfiguration(StandaloneSubscriptionConfiguration.builder().callback(it).build()) }
                    }.build()
            }
        }

        /** `null` without certificates, so that GLIDE keeps its defaults. The verification is never turned off. */
        private fun tlsConfigurationOf(config: ValkeyConfig): TlsAdvancedConfiguration? {
            if (config.trustedCertificates == null && config.clientCertificate == null) return null
            val tls = TlsAdvancedConfiguration.builder()
            config.trustedCertificates?.let { tls.rootCertificates(it) }
            config.clientCertificate?.let { tls.useMutualTls(it, checkNotNull(config.clientKey)) }
            return tls.build()
        }

        private fun connectionTimeoutMillis(config: ValkeyConfig): Int =
            (config.requestTimeoutMillis.toLong() + CONNECTION_MARGIN_MILLIS)
                .coerceIn(MIN_CONNECTION_TIMEOUT_MILLIS, Int.MAX_VALUE.toLong())
                .toInt()

        private const val CONNECTION_MARGIN_MILLIS = 1_000L

        /** GLIDE's own default. */
        private const val MIN_CONNECTION_TIMEOUT_MILLIS = 2_000L

        /**
         * A store whose Valkey answered, for the tests against a real server: unlike `remote`, it throws when Valkey
         * does not answer instead of starting in outage mode.
         *
         * @throws L2StoreException when it cannot connect; it holds the simple class name of the error and nothing else.
         */
        fun connect(config: ValkeyConfig): GlideL2Store {
            val opened = GlideConnection.open(config, null, System.getLogger(CacheRuntime.LOGGER_NAME))
            opened.down?.let { down ->
                opened.store.connection.close()
                throw down
            }
            return opened.store
        }

        /**
         * Creates the bare client, with the callback [onMessage] when it is given, and waits up to [connectTimeout]
         * (a standalone client is lazy and returns at once). A client that connects after the deadline is closed.
         *
         * @throws L2StoreException, never unavailable, when it cannot be created.
         */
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
