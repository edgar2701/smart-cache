// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import io.github.edgar2701.smartcache.internal.pemLabelsOf
import io.github.edgar2701.smartcache.internal.valkeyConfigOf
import java.time.Duration

/**
 * How to reach Valkey, for [SmartCaches.remote] and [SmartCaches.tiered]. Immutable: each `with...` returns a new
 * instance. Start with [host] or [fromUrl]; what is not set keeps its default: port 6379, no username, no password, TLS
 * on (in a URL, the scheme says it), a single server, a request timeout of 1 s, the certificate authorities of the system
 * and no client certificate.
 *
 * ```java
 * ValkeyConfig.host("valkey.internal").withPassword(password)
 * ```
 *
 * A username is only set together with a password, with [withCredentials]. An invalid value is rejected, with
 * `IllegalArgumentException`, by the call that sets it.
 *
 * It is a plain class and not a `data class` on purpose: the generated `toString`, `copy` and `componentN` of a data
 * class would expose the password. [toString] shows `password=***` when one is set and nothing else about it, and only
 * whether the certificates are set, nothing of them or of the private key.
 *
 * Do not serialize or dump the object itself: the password and the private key are kept in fields, and whatever reads
 * fields by reflection, as some serializers, debuggers and logging tools do, reads them. Keep the settings you read them
 * from instead.
 */
public class ValkeyConfig private constructor(
    @get:JvmSynthetic internal val host: String,
    @get:JvmSynthetic internal val port: Int,
    @get:JvmSynthetic internal val username: String?,
    @get:JvmSynthetic internal val password: String?,
    @get:JvmSynthetic internal val tls: Boolean,
    @get:JvmSynthetic internal val cluster: Boolean,
    @get:JvmSynthetic internal val requestTimeout: Duration,
    @get:JvmSynthetic internal val trustedCertificates: ByteArray?,
    @get:JvmSynthetic internal val clientCertificate: ByteArray?,
    @get:JvmSynthetic internal val clientKey: ByteArray?,
) {
    init {
        require(host.isNotBlank()) { "host must not be blank" }
        require(username == null || password != null) { "username needs a password" }
        require(port in 1..65535) { "port must be between 1 and 65535" }
        require(!requestTimeout.isZero && !requestTimeout.isNegative) { "requestTimeout must be greater than zero" }
        require(tls || (trustedCertificates == null && clientCertificate == null)) { "certificates need TLS" }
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

    /**
     * A copy that trusts the certificate authorities in [pem], one or more certificates in PEM format, to verify the
     * certificate of the server. They replace those of the system, they are not added to them, so include every CA you
     * need. The array is copied, so you can clear yours. It needs TLS: with TLS off it is rejected, and so is turning
     * TLS off afterwards. To renew a certificate, build a new `ValkeyConfig` with the new PEM, create a new
     * `SmartCaches` with it, check that it connected, move to caches created from it, and close the old one when no
     * `write` is running on it and no changed key is waiting to be deleted from Valkey.
     *
     * @throws IllegalArgumentException if [pem] holds no well-formed PEM certificate, or TLS is off.
     */
    public fun withTrustedCertificates(pem: ByteArray): ValkeyConfig {
        val certificates = pem.copyOf()
        // Checked here because GLIDE accepts a CA that is not PEM in silence and then never connects.
        require(isCertificate(certificates)) { "trusted certificates hold no well-formed PEM certificate" }
        return copy(trustedCertificates = certificates)
    }

    /**
     * A copy that identifies itself to the server with a client certificate. [certificatePem] is the certificate in PEM
     * format, optionally followed by its chain; [privateKeyPem] is its private key, unencrypted, in PEM format: PKCS#8,
     * PKCS#1 (RSA) or SEC1 (EC). Both arrays are copied, so you can clear yours. The private key is treated like the
     * password: it is never logged, never part of an exception and never part of [toString]. It needs TLS: with TLS off
     * it is rejected, and so is turning TLS off afterwards. To renew a certificate, build a new `ValkeyConfig` with the
     * new PEM, create a new `SmartCaches` with it, check that it connected, move to caches created from it, and close
     * the old one when no `write` is running on it and no changed key is waiting to be deleted from Valkey.
     *
     * @throws IllegalArgumentException if [certificatePem] holds no well-formed PEM certificate, [privateKeyPem] holds
     *   no well-formed PEM of an unencrypted private key, or TLS is off.
     */
    public fun withClientCertificate(
        certificatePem: ByteArray,
        privateKeyPem: ByteArray,
    ): ValkeyConfig {
        val certificate = certificatePem.copyOf()
        val privateKey = privateKeyPem.copyOf()
        require(isCertificate(certificate)) { "the client certificate holds no well-formed PEM certificate" }
        require(isUnencryptedKey(privateKey)) { "the client key holds no well-formed PEM of an unencrypted private key" }
        return copy(clientCertificate = certificate, clientKey = privateKey)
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
     * network. `false` is rejected, with `IllegalArgumentException`, when certificates are set.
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
        trustedCertificates: ByteArray? = this.trustedCertificates,
        clientCertificate: ByteArray? = this.clientCertificate,
        clientKey: ByteArray? = this.clientKey,
    ): ValkeyConfig =
        ValkeyConfig(
            host,
            port,
            username,
            password,
            tls,
            cluster,
            requestTimeout,
            trustedCertificates,
            clientCertificate,
            clientKey,
        )

    /** The settings, with the password as `***` and the certificates as `set` or `null`. */
    override fun toString(): String =
        "ValkeyConfig(host=$host, port=$port, username=$username, password=${if (password != null) "***" else "null"}, " +
            "tls=$tls, cluster=$cluster, requestTimeout=$requestTimeout, " +
            "trustedCertificates=${if (trustedCertificates != null) "set" else "null"}, " +
            "clientCertificate=${if (clientCertificate != null) "set" else "null"})"

    public companion object {
        private val PRIVATE_KEY_LABELS = setOf("PRIVATE KEY", "RSA PRIVATE KEY", "EC PRIVATE KEY")

        private fun isCertificate(pem: ByteArray): Boolean = pemLabelsOf(pem)?.contains("CERTIFICATE") == true

        private fun isUnencryptedKey(pem: ByteArray): Boolean {
            val labels = pemLabelsOf(pem) ?: return false
            return labels.any { it in PRIVATE_KEY_LABELS } && labels.none { "ENCRYPTED" in it }
        }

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
                trustedCertificates = null,
                clientCertificate = null,
                clientKey = null,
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
