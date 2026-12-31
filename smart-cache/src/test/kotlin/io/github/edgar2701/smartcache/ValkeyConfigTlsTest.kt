// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertAll
import org.junit.jupiter.api.assertThrows
import java.time.Duration

/**
 * `withTrustedCertificates` and `withClientCertificate` of PLAN §8: copies, `toString`, TLS off, what is not PEM and
 * damaged PEM, which GLIDE quotes in its log and in its exception.
 */
class ValkeyConfigTlsTest {
    private companion object {
        /** Inside every rejected array: no message may hold it. */
        const val MARK = "zzsecretmarkzz"

        const val PRIVATE_KEY = "PRIVATE" + " KEY"

        fun key(kind: String = PRIVATE_KEY): ByteArray = TlsPems.block(kind, MARK)

        fun certificate(): ByteArray = TlsPems.block("CERTIFICATE", MARK)

        /** Composed, as in [TlsPems]: the hygiene scan rejects a private key written whole. */
        const val DASHES = "-----"

        fun begin(label: String) = "${DASHES}BEGIN $label$DASHES"

        fun end(label: String) = "${DASHES}END $label$DASHES"

        /**
         * Arrays that must be rejected where a block of [label] is expected. Each one holds a well-formed marker of
         * [label], most after a whole good block, so that looking for the marker is not enough to reject them.
         */
        fun damaged(label: String): Map<String, ByteArray> {
            val begin = begin(label)
            val end = end(label)
            val good = "$begin\n$MARK\n$end\n"
            val certificate = "${begin("CERTIFICATE")}\n$MARK\n${end("CERTIFICATE")}"
            val key = "${begin(PRIVATE_KEY)}\n$MARK\n${end(PRIVATE_KEY)}"
            val literal = "\\n"

            fun other(name: String) = "${begin(name)}\n$MARK\n${end(name)}\n"
            return mapOf(
                "line breaks turned into spaces" to good.replace('\n', ' '),
                "line breaks turned into a literal backslash and n" to good.replace("\n", literal),
                "a good block, then one with spaces" to good + good.replace('\n', ' '),
                "a certificate and a key in one line" to "$certificate $key".replace('\n', ' '),
                "a certificate and a key in one line, literal breaks" to "$certificate\n$key".replace("\n", literal),
                "a certificate and a key in one line after a good block" to good + "$certificate $key".replace('\n', ' '),
                "two blocks joined without a line break" to good.trimEnd() + good,
                "BEGIN without its trailing dashes" to good + "${DASHES}BEGIN $label\n$MARK\n$end\n",
                "END without its trailing dashes" to "$begin\n$MARK\n${DASHES}END $label\n",
                "no END" to "$begin\n$MARK\n",
                "no END after a good block" to good + "$begin\n$MARK\n",
                "END with another label" to "$begin\n$MARK\n${end("PUBLIC KEY")}\n",
                "END without BEGIN" to good + "$MARK\n$end\n",
                "a BEGIN before the END of the one before" to "$begin\n$MARK\n$good",
                "BEGIN and body in one line" to "$begin$MARK\n$end\n",
                "body and END in one line" to "$begin\n$MARK$end\n",
                "indented markers" to "  $begin\n  $MARK\n  $end\n",
                "an indented BEGIN after a good block" to good + "\t$begin\n$MARK\n$end\n",
                "text after a marker" to "$begin $MARK\n$MARK\n$end\n",
                "dashes outside a block that are not a marker" to "$DASHES $MARK $DASHES\n$good",
                "a marker inside a line of text" to "key: $begin\n$good",
                "a header line in the body" to "$begin\nComment: $MARK\n\n$MARK\n$end\n",
                "a literal backslash and n in the body" to "$begin\n$MARK$literal$MARK\n$end\n",
                "an asterisk in the body" to "$begin\n$MARK*\n$end\n",
                "URL-safe base64 in the body" to "$begin\n${MARK}_-\n$end\n",
                "a byte that is not ASCII in the body" to "$begin\n$MARK\u00e9\n$end\n",
                "a NUL in the body" to "$begin\n$MARK\u0000\n$end\n",
                "a tab after BEGIN" to good + "$begin\t\n$MARK\n$end\n",
                "a form feed after BEGIN" to good + "$begin\u000C\n$MARK\n$end\n",
                "a tab after END" to good + "$begin\n$MARK\n$end\t\n",
                "a label in lower case" to good + other(MARK),
                "a label of 65 characters" to good + other("A".repeat(65)),
            ).mapValues { it.value.toByteArray(Charsets.ISO_8859_1) }
        }

        /** What GLIDE accepts, made from a block of [label]. */
        fun wellFormed(label: String): Map<String, ByteArray> {
            val begin = begin(label)
            val end = end(label)
            val good = "$begin\n$MARK\n$MARK+/09==\n$end\n"
            val parameters = "${begin("EC PARAMETERS")}\nBggqhkjOPQMBBw==\n${end("EC PARAMETERS")}\n"
            return mapOf(
                "LF" to good,
                "CRLF" to good.replace("\n", "\r\n"),
                "CR" to good.replace("\n", "\r"),
                "blank lines" to "\n\n$begin\n\n$MARK\n \t\n$end\n\n",
                "trailing white space" to "$begin  \n$MARK \t\u000C\n$end  \n",
                "no final line break" to good.trimEnd(),
                "a body in a single line" to "$begin\n${MARK.repeat(20)}\n$end\n",
                "text outside the blocks" to "Bag Attributes\n    localKeyID: 01 00\nsubject=/CN=x\n${good}the end - really\n",
                "a block of parameters before" to parameters + good,
                "a label with digits before" to "${begin("X509 CRL")}\n$MARK\n${end("X509 CRL")}\n" + good,
                "a label of 64 characters before" to
                    "${begin("A".repeat(64))}\n$MARK\n${end("A".repeat(64))}\n" + good,
                "two blocks" to good + good,
            ).mapValues { it.value.toByteArray(Charsets.US_ASCII) }
        }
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

    /** Every case is tried, so that a failure names all those that were accepted. */
    private fun assertAllRejected(
        label: String,
        call: (ByteArray) -> Unit,
    ) = assertAll(damaged(label).map { (what, bytes) -> { assertRejected(what) { call(bytes) } } })

    @Test
    fun `damaged PEM is rejected as trusted certificates`() {
        assertAllRejected("CERTIFICATE") { base.withTrustedCertificates(it) }
    }

    @Test
    fun `damaged PEM is rejected as client certificate`() {
        assertAllRejected("CERTIFICATE") { base.withClientCertificate(it, key()) }
    }

    @Test
    fun `damaged PEM is rejected as client key`() {
        for (kind in listOf(PRIVATE_KEY, "RSA $PRIVATE_KEY", "EC $PRIVATE_KEY")) {
            assertAllRejected(kind) { base.withClientCertificate(certificate(), it) }
        }
    }

    @Test
    fun `well-formed PEM is accepted as it is in the three arrays`() {
        for ((what, pem) in wellFormed("CERTIFICATE")) {
            assertArrayEquals(pem, base.withTrustedCertificates(pem).trustedCertificates, what)
            assertArrayEquals(pem, base.withClientCertificate(pem, key()).clientCertificate, what)
        }
        for (kind in listOf(PRIVATE_KEY, "RSA $PRIVATE_KEY", "EC $PRIVATE_KEY")) {
            for ((what, pem) in wellFormed(kind)) {
                assertArrayEquals(pem, base.withClientCertificate(certificate(), pem).clientKey, "$kind, $what")
            }
        }
    }

    @Test
    fun `a file with a certificate and its key is accepted as both`() {
        val file = certificate() + key()

        val config = base.withTrustedCertificates(file).withClientCertificate(file, file)

        assertArrayEquals(file, config.trustedCertificates)
        assertArrayEquals(file, config.clientCertificate)
        assertArrayEquals(file, config.clientKey)
    }
}
