// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import glide.api.models.configuration.BaseClientConfiguration
import glide.api.models.configuration.GlideClientConfiguration
import glide.api.models.configuration.GlideClusterClientConfiguration
import glide.api.models.configuration.TlsAdvancedConfiguration
import io.github.edgar2701.smartcache.internal.GlideL2Store
import io.github.edgar2701.smartcache.internal.RequestLimiter
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/** Standalone or cluster according to `cluster`, TLS unless `tls = false`, credentials and `requestTimeout`. */
class GlideConfigurationTest {
    private companion object {
        const val CREDENTIAL = "hunter2"
    }

    @Test
    fun `standalone by default, with TLS on, 1 s of request timeout and the address`() {
        val configuration = GlideL2Store.configurationOf(ValkeyConfig.host("valkey.internal").withPort(6390))

        assertTrue(configuration is GlideClientConfiguration, "standalone: $configuration")
        assertTrue(configuration.isUseTLS)
        assertEquals(1000, configuration.requestTimeout)
        assertEquals("valkey.internal", configuration.addresses.single().host)
        assertEquals(6390, configuration.addresses.single().port)
        assertEquals(null, configuration.credentials)
        assertEquals(RequestLimiter.GLIDE_LIMIT, configuration.inflightRequestsLimit)
    }

    @Test
    fun `cluster, without TLS, with credentials and a request timeout`() {
        val configuration =
            GlideL2Store.configurationOf(
                ValkeyConfig
                    .host("valkey.internal")
                    .withCredentials("svc", CREDENTIAL)
                    .withTls(false)
                    .withCluster(true)
                    .withRequestTimeout(Duration.ofMillis(250)),
            )

        assertTrue(configuration is GlideClusterClientConfiguration, "cluster: $configuration")
        assertFalse(configuration.isUseTLS)
        assertEquals(250, configuration.requestTimeout)
        assertEquals("svc", configuration.credentials.username)
        assertEquals(CREDENTIAL, configuration.credentials.password)
        assertEquals(RequestLimiter.GLIDE_LIMIT, configuration.inflightRequestsLimit)
    }

    @Test
    fun `standalone connects lazily, so that a first PING tells a down server from a refused password, and cluster does not`() {
        assertTrue(GlideL2Store.configurationOf(ValkeyConfig.host("h")).isLazyConnect)
        assertFalse(GlideL2Store.configurationOf(ValkeyConfig.host("h").withCluster(true)).isLazyConnect)
    }

    @Test
    fun `a huge requestTimeout is capped at Int MAX_VALUE milliseconds instead of overflowing`() {
        val configuration = GlideL2Store.configurationOf(ValkeyConfig.host("h").withRequestTimeout(Duration.ofSeconds(Long.MAX_VALUE)))

        assertEquals(Int.MAX_VALUE, configuration.requestTimeout)
    }

    @Test
    fun `a password without a username gives credentials with the password only`() {
        val configuration = GlideL2Store.configurationOf(ValkeyConfig.host("h").withPassword(CREDENTIAL))

        assertEquals(CREDENTIAL, configuration.credentials.password)
        assertEquals(null, configuration.credentials.username)
    }

    private fun standaloneConnectionTimeout(requestTimeout: Duration): Int {
        val configuration = GlideL2Store.configurationOf(ValkeyConfig.host("h").withRequestTimeout(requestTimeout))
        return (configuration as GlideClientConfiguration).advancedConfiguration.connectionTimeout
    }

    @Test
    fun `with a requestTimeout below 1 s the connection timeout is not below 2 s`() {
        for (millis in listOf(1L, 250L, 999L)) {
            assertEquals(2_000, standaloneConnectionTimeout(Duration.ofMillis(millis)), "requestTimeout of $millis ms")
        }
    }

    @Test
    fun `from 1 s on the connection timeout is 1 s above the requestTimeout, without overflow`() {
        assertEquals(2_000, standaloneConnectionTimeout(Duration.ofSeconds(1)))
        assertEquals(2_001, standaloneConnectionTimeout(Duration.ofMillis(1_001)))
        assertEquals(6_000, standaloneConnectionTimeout(Duration.ofSeconds(5)))
        assertEquals(Int.MAX_VALUE, standaloneConnectionTimeout(Duration.ofSeconds(Long.MAX_VALUE)))
    }

    private fun tlsOf(configuration: BaseClientConfiguration): TlsAdvancedConfiguration? =
        when (configuration) {
            is GlideClusterClientConfiguration -> configuration.advancedConfiguration?.tlsAdvancedConfiguration
            else -> (configuration as GlideClientConfiguration).advancedConfiguration?.tlsAdvancedConfiguration
        }

    private fun bothTopologies(config: ValkeyConfig): List<BaseClientConfiguration> =
        listOf(false, true).map { GlideL2Store.configurationOf(config.withCluster(it)) }

    @Test
    fun `trusted certificates reach GLIDE, standalone and cluster, with the verification on`() {
        for (configuration in bothTopologies(ValkeyConfig.host("h").withTrustedCertificates(TlsPems.CA))) {
            val tls = tlsOf(configuration)

            assertTrue(configuration.isUseTLS)
            assertArrayEquals(TlsPems.CA, tls?.rootCertificates, "$configuration")
            assertNull(tls?.clientCertificate)
            assertNull(tls?.clientKey)
            assertFalse(tls!!.isUseInsecureTLS)
        }
    }

    @Test
    fun `a client certificate and its key reach GLIDE, standalone and cluster, without own trusted certificates`() {
        val config = ValkeyConfig.host("h").withClientCertificate(TlsPems.CLIENT, TlsPems.PKCS8_KEY)

        for (configuration in bothTopologies(config)) {
            val tls = tlsOf(configuration)

            assertArrayEquals(TlsPems.CLIENT, tls?.clientCertificate, "$configuration")
            assertArrayEquals(TlsPems.PKCS8_KEY, tls?.clientKey)
            assertNull(tls?.rootCertificates)
            assertFalse(tls!!.isUseInsecureTLS)
        }
    }

    @Test
    fun `trusted certificates and a client certificate reach GLIDE together and standalone keeps its connection timeout`() {
        val config =
            ValkeyConfig
                .host("h")
                .withRequestTimeout(Duration.ofSeconds(5))
                .withTrustedCertificates(TlsPems.CA)
                .withClientCertificate(TlsPems.CLIENT, TlsPems.PKCS8_KEY)

        for (configuration in bothTopologies(config)) {
            val tls = tlsOf(configuration)

            assertArrayEquals(TlsPems.CA, tls?.rootCertificates, "$configuration")
            assertArrayEquals(TlsPems.CLIENT, tls?.clientCertificate)
            assertArrayEquals(TlsPems.PKCS8_KEY, tls?.clientKey)
            assertFalse(tls!!.isUseInsecureTLS)
        }
        val standalone = GlideL2Store.configurationOf(config) as GlideClientConfiguration
        assertEquals(6_000, standalone.advancedConfiguration.connectionTimeout)
    }

    @Test
    fun `without certificates GLIDE gets none and the verification stays on`() {
        for (configuration in bothTopologies(ValkeyConfig.host("h"))) {
            val tls = tlsOf(configuration)

            assertNull(tls?.rootCertificates, "$configuration")
            assertNull(tls?.clientCertificate)
            assertNull(tls?.clientKey)
            assertFalse(tls?.isUseInsecureTLS ?: false)
        }
    }
}
