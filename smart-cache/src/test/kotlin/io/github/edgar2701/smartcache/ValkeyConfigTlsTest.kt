// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration

/** `withTrustedCertificates` and `withClientCertificate` of PLAN §8: copies, `toString`, TLS off and what is not PEM. */
class ValkeyConfigTlsTest {
    private companion object {
        /** Inside every rejected array: no message may hold it. */
        const val MARK = "zzsecretmarkzz"

        const val PRIVATE_KEY = "PRIVATE" + " KEY"

        fun key(kind: String = PRIVATE_KEY): ByteArray = TlsPems.block(kind, MARK)

        fun certificate(): ByteArray = TlsPems.block("CERTIFICATE", MARK)
    }

    private val base = ValkeyConfig.host("h")

    private fun both(config: ValkeyConfig = base): ValkeyConfig =
        config.withTrustedCertificates(TlsPems.CA).withClientCertificate(TlsPems.CLIENT, TlsPems.PKCS8_KEY)

    private fun assertCertificates(
        config: ValkeyConfig,
        what: String = "",
    ) {
        assertArrayEquals(TlsPems.CA, config.trustedCertificates, what)
        assertArrayEquals(TlsPems.CLIENT, config.clientCertificate, what)
        assertArrayEquals(TlsPems.PKCS8_KEY, config.clientKey, what)
    }

    /** An `IllegalArgumentException` with a message, without cause and without anything of the arrays. */
    private fun assertRejected(
        what: String,
        call: () -> Unit,
    ) {
        val error = assertThrows<IllegalArgumentException>(what) { call() }

        val message = checkNotNull(error.message) { "$what: no message" }
        for (content in listOf(MARK, "c2VudGluZWw")) assertFalse(content in message, "$what: $message")
        assertNull(error.cause, what)
    }

    @Test
    fun `there are no certificates by default`() {
        assertNull(base.trustedCertificates)
        assertNull(base.clientCertificate)
        assertNull(base.clientKey)
    }

    @Test
    fun `each function returns a new instance with its certificates and leaves the original alone`() {
        val trusted = base.withTrustedCertificates(TlsPems.CA)
        val client = base.withClientCertificate(TlsPems.CLIENT, TlsPems.PKCS8_KEY)

        assertNotSame(base, trusted)
        assertNotSame(base, client)
        assertArrayEquals(TlsPems.CA, trusted.trustedCertificates)
        assertNull(trusted.clientCertificate)
        assertNull(trusted.clientKey)
        assertNull(client.trustedCertificates)
        assertArrayEquals(TlsPems.CLIENT, client.clientCertificate)
        assertArrayEquals(TlsPems.PKCS8_KEY, client.clientKey)
        assertNull(base.trustedCertificates)
        assertNull(base.clientCertificate)
        assertNull(base.clientKey)
        assertCertificates(both())
    }

    @Test
    fun `the other with functions keep the certificates`() {
        val config = both()

        val copies =
            mapOf(
                "withPort" to config.withPort(6390),
                "withPassword" to config.withPassword("another"),
                "withCredentials" to config.withCredentials("svc", "another"),
                "withTls" to config.withTls(true),
                "withCluster" to config.withCluster(true),
                "withRequestTimeout" to config.withRequestTimeout(Duration.ofSeconds(2)),
            )

        copies.forEach { (name, copy) -> assertCertificates(copy, name) }
    }

    @Test
    fun `the certificates keep the other settings`() {
        val config = both(base.withPort(6390).withCredentials("svc", "another").withCluster(true))

        assertEquals(6390, config.port)
        assertEquals("svc", config.username)
        assertEquals("another", config.password)
        assertTrue(config.cluster)
    }

    @Test
    fun `a later call replaces the certificates of an earlier one`() {
        val config = both().withTrustedCertificates(certificate()).withClientCertificate(certificate(), key())

        assertArrayEquals(certificate(), config.trustedCertificates)
        assertArrayEquals(certificate(), config.clientCertificate)
        assertArrayEquals(key(), config.clientKey)
    }

    @Test
    fun `the arrays are copied on entry`() {
        val trusted = TlsPems.CA
        val client = TlsPems.CLIENT
        val privateKey = TlsPems.PKCS8_KEY
        val config = base.withTrustedCertificates(trusted).withClientCertificate(client, privateKey)

        trusted.fill(0)
        client.fill(0)
        privateKey.fill(0)

        assertCertificates(config)
    }

    @Test
    fun `toString says whether the certificates are set and never what is in them`() {
        val text = base.withTrustedCertificates(certificate()).withClientCertificate(certificate(), key()).toString()

        assertTrue(text.endsWith(", trustedCertificates=set, clientCertificate=set)"), text)
        assertFalse(MARK in text, text)
        assertFalse("BEGIN" in text, text)
        assertFalse("[" in text, "no array, neither as bytes nor as its identity: $text")
    }

    @Test
    fun `toString says null for what is not set, one at a time`() {
        val none = base.toString()
        val trusted = base.withTrustedCertificates(TlsPems.CA).toString()
        val client = base.withClientCertificate(TlsPems.CLIENT, TlsPems.PKCS8_KEY).toString()

        assertTrue(none.endsWith(", trustedCertificates=null, clientCertificate=null)"), none)
        assertTrue(trusted.endsWith(", trustedCertificates=set, clientCertificate=null)"), trusted)
        assertTrue(client.endsWith(", trustedCertificates=null, clientCertificate=set)"), client)
    }

    @Test
    fun `with TLS off, setting a certificate is rejected`() {
        val off = base.withTls(false)

        assertRejected("trusted certificates") { off.withTrustedCertificates(certificate()) }
        assertRejected("client certificate") { off.withClientCertificate(certificate(), key()) }
    }

    @Test
    fun `turning TLS off after a certificate is rejected`() {
        val trusted = base.withTrustedCertificates(certificate())
        val client = base.withClientCertificate(certificate(), key())

        assertRejected("trusted certificates") { trusted.withTls(false) }
        assertRejected("client certificate") { client.withTls(false) }
    }

    @Test
    fun `a URL without TLS rejects certificates, and one with TLS takes them`() {
        val plain = ValkeyConfig.fromUrl("redis://valkey.internal")

        assertRejected("trusted certificates") { plain.withTrustedCertificates(certificate()) }
        assertRejected("client certificate") { plain.withClientCertificate(certificate(), key()) }
        assertCertificates(both(ValkeyConfig.fromUrl("rediss://valkey.internal")))
    }

    @Test
    fun `TLS can be turned off and on again before the certificates`() {
        assertCertificates(both(base.withTls(false).withTls(true)))
    }

    @Test
    fun `what is not a PEM certificate is rejected as trusted certificates and as client certificate`() {
        val wrong =
            mapOf(
                "empty" to ByteArray(0),
                "DER" to byteArrayOf(0x30, 0x82.toByte(), 0x01, 0x0a) + MARK.toByteArray(),
                "text" to MARK.toByteArray(),
                "a path" to "certs/$MARK/ca.pem".toByteArray(),
                "a private key" to key(),
            )

        wrong.forEach { (what, bytes) ->
            assertRejected("trusted, $what") { base.withTrustedCertificates(bytes) }
            assertRejected("client, $what") { base.withClientCertificate(bytes, key()) }
        }
    }

    @Test
    fun `what is not a PEM private key is rejected as client key`() {
        val wrong =
            mapOf(
                "empty" to ByteArray(0),
                "DER" to byteArrayOf(0x30, 0x81.toByte(), 0x87.toByte()) + MARK.toByteArray(),
                "text" to MARK.toByteArray(),
                "a certificate" to certificate(),
                "a public key" to TlsPems.block("PUBLIC KEY", MARK),
                "PKCS#8 encrypted" to key("ENCRYPTED $PRIVATE_KEY"),
                "PKCS#1 encrypted" to TlsPems.block("RSA $PRIVATE_KEY", "Proc-Type: 4,ENCRYPTED\n\n$MARK"),
            )

        wrong.forEach { (what, bytes) -> assertRejected(what) { base.withClientCertificate(certificate(), bytes) } }
    }

    @Test
    fun `a certificate and a key given in the wrong order are rejected`() {
        assertRejected("swapped") { base.withClientCertificate(key(), certificate()) }
    }

    @Test
    fun `the three formats of a private key are accepted`() {
        for (kind in listOf(PRIVATE_KEY, "RSA $PRIVATE_KEY", "EC $PRIVATE_KEY")) {
            val config = base.withClientCertificate(certificate(), key(kind))

            assertArrayEquals(key(kind), config.clientKey, kind)
        }
    }

    @Test
    fun `a chain of certificates with text before it is accepted as it is`() {
        val chain = "Bag Attributes\n".toByteArray() + certificate() + TlsPems.CA

        assertArrayEquals(chain, base.withTrustedCertificates(chain).trustedCertificates)
        assertArrayEquals(chain, base.withClientCertificate(chain, key()).clientCertificate)
    }
}
