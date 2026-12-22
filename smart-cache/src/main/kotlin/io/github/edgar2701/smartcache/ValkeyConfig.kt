// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import java.time.Duration

/**
 * How to reach Valkey, for [SmartCaches.remote] and [SmartCaches.tiered].
 *
 * It is a plain class and not a `data class` on purpose: the generated `toString`, `copy` and `componentN` of a data
 * class would expose [password]. [toString] shows `password=***` when one is set and nothing else about it.
 *
 * TLS is on unless you pass `tls = false`; do that only for a server on a trusted local network.
 *
 * @param host the host name or address. Not blank.
 * @param port 1 to 65535.
 * @param username for servers with ACL users; `null` for the default user. It needs a [password]: a username without one
 * is rejected with [IllegalArgumentException].
 * @param password the password, or `null`. It is never logged, never part of an exception and never part of [toString].
 * @param tls whether to connect over TLS.
 * @param cluster `true` for a Valkey Cluster: [host] and [port] are the address of any node, the rest is discovered.
 * @param requestTimeout how long a command may take before it fails. Greater than zero; a value above
 * `Integer.MAX_VALUE` milliseconds (about 24.8 days) is capped to that, the most the Valkey client accepts. It also bounds
 * the wait of each operation when Valkey does not answer, before the outage mode starts.
 */
public class ValkeyConfig
    @JvmOverloads
    constructor(
        host: String,
        port: Int = 6379,
        username: String? = null,
        password: String? = null,
        tls: Boolean = true,
        cluster: Boolean = false,
        requestTimeout: Duration = Duration.ofSeconds(1),
    ) {
        internal val host: String = host
        internal val port: Int = port
        internal val username: String? = username
        internal val password: String? = password
        internal val tls: Boolean = tls
        internal val cluster: Boolean = cluster
        internal val requestTimeout: Duration = requestTimeout

        /** [requestTimeout] in milliseconds, at least 1 and at most `Int.MAX_VALUE`: never unbounded, never an overflow. */
        internal val requestTimeoutMillis: Int =
            if (requestTimeout > Duration.ofMillis(Int.MAX_VALUE.toLong())) {
                Int.MAX_VALUE
            } else {
                requestTimeout.toMillis().coerceAtLeast(1).toInt()
            }

        init {
            require(host.isNotBlank()) { "host must not be blank" }
            require(username == null || password != null) { "username needs a password" }
            require(port in 1..65535) { "port must be between 1 and 65535" }
            require(!requestTimeout.isZero && !requestTimeout.isNegative) { "requestTimeout must be greater than zero" }
        }

        /** The settings, with the password as `***`. */
        override fun toString(): String =
            "ValkeyConfig(host=$host, port=$port, username=$username, password=${if (password != null) "***" else "null"}, " +
                "tls=$tls, cluster=$cluster, requestTimeout=$requestTimeout)"
    }
