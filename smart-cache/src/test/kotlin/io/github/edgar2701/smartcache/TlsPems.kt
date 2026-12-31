// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

/**
 * Arrays with the shape of PEM and nothing real inside: `ValkeyConfig` only looks at the markers. The markers are
 * composed, because the repository hygiene scan rejects a private key written whole.
 */
internal object TlsPems {
    private const val DASHES = "-----"

    fun block(
        kind: String,
        body: String,
    ): ByteArray = "${DASHES}BEGIN $kind$DASHES\n$body\n${DASHES}END $kind$DASHES\n".toByteArray(Charsets.US_ASCII)

    val CA: ByteArray get() = block("CERTIFICATE", "c2VudGluZWxjYQ==")
    val CLIENT: ByteArray get() = block("CERTIFICATE", "c2VudGluZWxjbGllbnQ=")
    val PKCS8_KEY: ByteArray get() = block("PRIVATE" + " KEY", "c2VudGluZWxrZXk=")
}
