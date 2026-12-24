// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import glide.api.models.configuration.GlideClientConfiguration
import glide.api.models.configuration.GlideClusterClientConfiguration
import io.github.edgar2701.smartcache.internal.GlideL2Store
import io.github.edgar2701.smartcache.internal.RequestLimiter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/** Brief: standalone or cluster according to `cluster`, TLS unless `tls = false`, credentials and `requestTimeout`. */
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
}
