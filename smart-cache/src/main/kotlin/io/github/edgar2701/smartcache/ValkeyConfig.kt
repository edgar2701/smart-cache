// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.valkeyConfigOf
import java.time.Duration

/**
 * How to reach Valkey, for [SmartCaches.remote] and [SmartCaches.tiered]. Immutable: each `with...` returns a new
 * instance. Start with [host] or [fromUrl]; what is not set keeps its default: port 6379, no username, no password, TLS
 * on (in a URL, the scheme says it), a single server and a request timeout of 1 s.
 *
 * ```java
 * ValkeyConfig.host("valkey.internal").withPassword(password)
 * ```
 *
 * A username is only set together with a password, with [withCredentials]. An invalid value is rejected, with
 * `IllegalArgumentException`, by the call that sets it.
 *
 * It is a plain class and not a `data class` on purpose: the generated `toString`, `copy` and `componentN` of a data
 * class would expose the password. [toString] shows `password=***` when one is set and nothing else about it.
 *
 * Do not serialize or dump the object itself: the password is kept in a field, and whatever reads fields by reflection,
 * as some serializers, debuggers and logging tools do, reads it. Keep the settings you read it from instead.
 */
public class ValkeyConfig private constructor(
    @get:JvmSynthetic internal val host: String,
    @get:JvmSynthetic internal val port: Int,
    @get:JvmSynthetic internal val username: String?,
    @get:JvmSynthetic internal val password: String?,
    @get:JvmSynthetic internal val tls: Boolean,
    @get:JvmSynthetic internal val cluster: Boolean,
    @get:JvmSynthetic internal val requestTimeout: Duration,
) {
    init {
        require(host.isNotBlank()) { "host must not be blank" }
        require(username == null || password != null) { "username needs a password" }
        require(port in 1..65535) { "port must be between 1 and 65535" }
        require(!requestTimeout.isZero && !requestTimeout.isNegative) { "requestTimeout must be greater than zero" }
    }

    /**
     * [requestTimeout] in milliseconds, at least 1 and at most `Int.MAX_VALUE`: never unbounded, never an overflow.
     * Declared after the checks: it cannot convert every negative value.
     */
    @get:JvmSynthetic
    internal val requestTimeoutMillis: Int =
        if (requestTimeout > Duration.ofMillis(Int.MAX_VALUE.toLong())) {
            Int.MAX_VALUE
        } else {
            requestTimeout.toMillis().coerceAtLeast(1).toInt()
        }

    /** A copy with the port set, 1 to 65535. */
    public fun withPort(port: Int): ValkeyConfig = copy(port = port)

    /**
     * A copy with the password set, or without one if it is `null`, so that an unset environment variable can be passed
     * as it is. It does not touch the username: after [withCredentials] it replaces the password of that user, and `null`
     * is then rejected with `IllegalArgumentException`; otherwise it is the password of the default user. The password
     * is never logged, never part of an exception and never part of [toString].
     */
    public fun withPassword(password: String?): ValkeyConfig = copy(password = password)

    /** A copy with the username and password of an ACL user. Both replace whatever was set before. */
    public fun withCredentials(
        username: String,
        password: String,
    ): ValkeyConfig = copy(username = username, password = password)

    /**
     * A copy that connects over TLS or not. It is on by default; turn it off only for a server on a trusted local
     * network.
     */
    public fun withTls(tls: Boolean): ValkeyConfig = copy(tls = tls)

    /**
     * A copy for a Valkey Cluster (`true`) or a single server. In a cluster, the host and port are the address of any
     * node; the rest is discovered.
     */
    public fun withCluster(cluster: Boolean): ValkeyConfig = copy(cluster = cluster)

    /**
     * A copy with how long a command may take before it fails. Greater than zero; a value above `Integer.MAX_VALUE`
     * milliseconds (about 24.8 days) is capped to that, the most the Valkey client accepts. It also bounds the wait of
     * each operation when Valkey does not answer, before the outage mode starts, and the wait of [SmartCaches.remote] and
     * [SmartCaches.tiered] for a server that accepts the connection and does not answer. With a timeout of more than about
     * 5 s, something that accepts the connection and then closes it, such as a proxy in front of a server that is down,
     * can make them throw instead of starting in outage mode. A long value also lengthens the TCP check of the startup
     * (up to this long for each address of the host) and the return from an outage (each probe, every 5 s, can wait
     * this long).
     */
    public fun withRequestTimeout(requestTimeout: Duration): ValkeyConfig = copy(requestTimeout = requestTimeout)

    private fun copy(
        port: Int = this.port,
        username: String? = this.username,
        password: String? = this.password,
        tls: Boolean = this.tls,
        cluster: Boolean = this.cluster,
        requestTimeout: Duration = this.requestTimeout,
    ): ValkeyConfig = ValkeyConfig(host, port, username, password, tls, cluster, requestTimeout)

    /** The settings, with the password as `***`. */
    override fun toString(): String =
        "ValkeyConfig(host=$host, port=$port, username=$username, password=${if (password != null) "***" else "null"}, " +
            "tls=$tls, cluster=$cluster, requestTimeout=$requestTimeout)"

    public companion object {
        /** A configuration for the server at [host], a name or an address, not blank, with the defaults. */
        @JvmStatic
        public fun host(host: String): ValkeyConfig =
            ValkeyConfig(
                host = host,
                port = 6379,
                username = null,
                password = null,
                tls = true,
                cluster = false,
                requestTimeout = Duration.ofSeconds(1),
            )

        /**
         * A configuration read from [url], such as `rediss://user:password@host:6379`.
         *
         * ```java
         * String url = Objects.requireNonNull(System.getenv("VALKEY_URL"), "VALKEY_URL is not set");
         * ValkeyConfig config = ValkeyConfig.fromUrl(url);
         * ```
         *
         * - The scheme, in any case: `redis` and `valkey` connect without TLS; `rediss` and `valkeys`, with TLS.
         * - The host is a name or an IPv4 address (ASCII letters, digits, `.`, `-` and `_`), or an IPv6 address in
         *   brackets. The port is 6379 if missing.
         * - The credentials are optional: `:password@` or `user:password@`; `:@` means no password. Percent-encode them
         *   as UTF-8, at least every `@`, `/`, `?`, `#` and `%`, and a `:` of the user. A `+` is a `+`.
         * - The path can be empty, `/` or `/0`.
         *
         * Rejected: another scheme or none, a user without a password, another database, a query, a fragment, and any
         * other form. Nothing is trimmed. The rest, a cluster included, is set with the `with...` functions.
         *
         * @throws IllegalArgumentException if [url] is not accepted. The message says which part is wrong and never
         *   holds anything of the URL.
         */
        @JvmStatic
        public fun fromUrl(url: String): ValkeyConfig = valkeyConfigOf(url)
    }
}
