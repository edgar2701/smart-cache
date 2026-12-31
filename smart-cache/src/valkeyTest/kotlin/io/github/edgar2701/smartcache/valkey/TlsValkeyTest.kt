// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.CacheRuntime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.net.InetSocketAddress
import java.net.Socket
import java.time.Duration
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

/**
 * PLAN §8 "TLS with a private CA and with a client certificate", against a real Valkey that only speaks TLS. A server
 * that a standalone client cannot connect to starts the outage mode; in cluster, the startup throws (§2 "Startup").
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class TlsContract(
    private val cluster: Boolean,
) {
    private lateinit var server: TlsValkeyServer
    private val certificates get() = server.certificates

    @BeforeAll
    fun start() {
        server = TlsValkeyServer.start(cluster)
    }

    @AfterAll
    fun stop() {
        if (::server.isInitialized) server.close()
    }

    @BeforeEach
    fun askForNoClientCertificate() {
        server.requireClientCertificate(false)
    }

    private fun prefix(): String = "s-${UUID.randomUUID().toString().take(8)}"

    private fun address(host: String = "127.0.0.1"): ValkeyConfig = ValkeyConfig.host(host).withPort(server.port).withCluster(cluster)

    private fun trusting(host: String = "127.0.0.1"): ValkeyConfig = address(host).withTrustedCertificates(certificates.ca)

    /** For the servers that answer: long enough not to fail on a busy machine. */
    private fun ValkeyConfig.patient(): ValkeyConfig = withRequestTimeout(Duration.ofSeconds(5))

    private fun ValkeyConfig.identifiedAs(client: Certificates.Pair): ValkeyConfig = withClientCertificate(client.certificate, client.key)

    private fun assertWorksInRemoteAndTiered(config: ValkeyConfig) {
        for (tiered in listOf(false, true)) {
            val prefix = prefix()
            val open = { if (tiered) SmartCaches.tiered(config, prefix) else SmartCaches.remote(config, prefix) }
            val mode = if (tiered) "tiered" else "remote"
            open().use { a ->
                open().use { b ->
                    assertFalse(a.isInOutage(), "$mode: the instance did not connect")
                    assertFalse(b.isInOutage(), "$mode: the second instance did not connect")
                    val onA = a.cache<String, String>("texts", source = { "loaded" }) { ttl = 5.minutes }
                    val onB = b.cache<String, String>("texts", source = { "loaded" }) { ttl = 5.minutes }

                    assertEquals("loaded", runBlocking { onB.get("k") }, mode)
                    assertEquals("loaded", server.value("$prefix:texts:k"), "$mode: stored in Valkey")
                    if (tiered) assertEquals(1L, b.localEntryCount("texts"))

                    runBlocking { onA.put("k", "changed") }

                    assertEquals("changed", server.value("$prefix:texts:k"), mode)
                    if (tiered) awaitCondition("the notice reaches the second instance") { b.localEntryCount("texts") == 0L }
                    assertEquals("changed", runBlocking { onB.get("k") }, mode)
                }
            }
        }
    }

    /** A server that the client cannot connect to: outage mode in standalone, an exception in cluster. */
    private fun assertDoesNotConnect(
        what: String,
        config: ValkeyConfig,
    ) {
        val logger = LinesLogger()
        val open = { SmartCaches.connectRemote(config, prefix(), CacheRuntime(logger = logger)) }
        if (cluster) {
            assertThrows(SmartCacheException::class.java, { open().close() }, what)
            return
        }
        open().use { caches ->
            assertTrue(caches.isInOutage(), "$what: the instance connected")
            val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 5.minutes }
            assertEquals("loaded", runBlocking { texts.get("k") }, what)
            val warning = logger.lines.single { it.startsWith("WARNING") }
            assertTrue("check host, port, tls, the certificates and the ACL permissions" in warning, "$what: $warning")
        }
    }

    @Test
    fun `the CA of the server connects, stores and notifies`() {
        assertWorksInRemoteAndTiered(trusting().patient())
    }

    @Test
    fun `a server that requires a client certificate takes one of its CA`() {
        server.requireClientCertificate(true)

        assertWorksInRemoteAndTiered(trusting().identifiedAs(certificates.client).patient())
    }

    @Test
    fun `another CA does not connect`() {
        assertDoesNotConnect("another CA", address().withTrustedCertificates(certificates.otherCa))
    }

    @Test
    fun `a name that the certificate does not cover does not connect`() {
        // The address answers: what the client refuses is the name.
        Socket().use { it.connect(InetSocketAddress("localhost", server.port), 5_000) }

        assertDoesNotConnect("another name", trusting("localhost"))
    }

    @Test
    fun `a server that requires a client certificate refuses none and one of another CA`() {
        server.requireClientCertificate(true)

        assertDoesNotConnect("no client certificate", trusting())
        assertDoesNotConnect("a client certificate of another CA", trusting().identifiedAs(certificates.strangeClient))
    }

    @Test
    fun `a key that does not match the certificate throws, without anything of the PEM`() {
        val config =
            trusting().withClientCertificate(certificates.client.certificate, certificates.strangeClient.key)
        val logger = LinesLogger()

        val error =
            assertThrows(SmartCacheException::class.java) {
                SmartCaches.connectRemote(config, prefix(), CacheRuntime(logger = logger)).close()
            }

        val said =
            generateSequence<Throwable>(error) { it.cause }.map { it.toString() }.toList() + logger.lines
        val secrets =
            listOf(certificates.ca, certificates.client.certificate, certificates.strangeClient.key)
                .flatMap { it.decodeToString().lines() }
                .filter { it.isNotBlank() }
                // GLIDE quotes what it cannot read as decimal bytes.
                .flatMap { listOf(it, it.toByteArray().joinToString(", ")) }
        // Not with an assertion that prints the line: it would print the key.
        assertTrue(secrets.none { secret -> said.any { secret in it } }, "PEM content in the exception or in the logs")
    }
}

class TlsStandaloneValkeyTest : TlsContract(cluster = false) {
    @Test
    fun `a TLS instance goes into outage mode when the server stops and comes back when it starts again`() {
        TlsValkeyServer.start(cluster = false).use { server ->
            val config =
                ValkeyConfig
                    .host("127.0.0.1")
                    .withPort(server.port)
                    .withTrustedCertificates(server.certificates.ca)
                    .withRequestTimeout(Duration.ofSeconds(5))
            SmartCaches.remote(config, "app").use { caches ->
                assertFalse(caches.isInOutage(), "the instance did not connect")
                val texts = caches.cache<String, String>("texts", source = { "loaded" }) { ttl = 5.minutes }

                server.stop()
                assertEquals("loaded", runBlocking { texts.get("down") })
                assertTrue(caches.isInOutage())

                server.startAgain()
                awaitCondition("the instance recovers") { !caches.isInOutage() }
                runBlocking { texts.put("k", "back") }
                assertEquals("back", server.value("app:texts:k"))
            }
        }
    }
}

class TlsClusterValkeyTest : TlsContract(cluster = true)
