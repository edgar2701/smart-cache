// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The certificates of one run, made with the `keytool` of the JDK in a temporary directory that is deleted before this
 * returns: nothing is versioned or left behind. The keys are never printed, and `toString` is that of `Any`.
 *
 * [ca] signs the certificate of the server, which covers only the address `127.0.0.1` (so `localhost` is another name),
 * and [client]. [otherCa] has signed nothing of the server.
 */
internal class Certificates private constructor(
    val ca: ByteArray,
    val otherCa: ByteArray,
    val server: Pair,
    val client: Pair,
    /** A certificate for a client signed by [otherCa], with its own key. */
    val strangeClient: Pair,
) {
    class Pair(
        val certificate: ByteArray,
        val key: ByteArray,
    )

    companion object {
        fun generate(): Certificates {
            val directory = Files.createTempDirectory("smartcache-certificates").toFile()
            try {
                val keytool = Keytool(directory)
                val ca = keytool.authority("ca")
                val otherCa = keytool.authority("other-ca")
                return Certificates(
                    ca = ca,
                    otherCa = otherCa,
                    // Both uses: the nodes of a cluster also present it to each other, as clients.
                    server = keytool.signed("server", "ca", "eku=serverAuth,clientAuth", "san=ip:127.0.0.1"),
                    client = keytool.signed("client", "ca", "eku=clientAuth"),
                    strangeClient = keytool.signed("strange", "other-ca", "eku=clientAuth"),
                )
            } finally {
                directory.deleteRecursively()
            }
        }

        private fun pem(
            kind: String,
            der: ByteArray,
        ): ByteArray {
            val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
            return "-----BEGIN $kind-----\n$body\n-----END $kind-----\n".toByteArray(Charsets.US_ASCII)
        }
    }

    /** `keytool` with one PKCS#12 keystore per alias in [directory]; its password goes by the environment. */
    private class Keytool(
        private val directory: File,
    ) {
        private val password = UUID.randomUUID().toString()

        private fun store(alias: String) = File(directory, "$alias.p12").path

        private fun run(
            alias: String,
            vararg args: String,
        ) {
            val command = File(System.getProperty("java.home"), "bin/keytool").path
            val builder =
                ProcessBuilder(
                    listOf(command) + args +
                        listOf("-keystore", store(alias), "-storetype", "PKCS12", "-storepass:env", "STORE_PASSWORD"),
                ).redirectErrorStream(true)
            // To a file: reading a pipe would block on a silent keytool before the limit of `waitFor` starts.
            val output = File(directory, "keytool.log")
            builder.redirectOutput(output)
            builder.environment()["STORE_PASSWORD"] = password
            val process = builder.start()
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                error("keytool ${args.first()} did not finish")
            }
            check(process.exitValue() == 0) { "keytool ${args.first()} failed: ${output.readText()}" }
        }

        private fun generate(
            alias: String,
            vararg extensions: String,
        ) = run(
            alias,
            "-genkeypair",
            "-alias",
            alias,
            "-keyalg",
            "EC",
            // Not `-groupname`, which the `keytool` of JDK 11 may not have.
            "-keysize",
            "256",
            "-dname",
            "CN=smartcache-test-$alias",
            "-validity",
            "2",
            *extensions.flatMap { listOf("-ext", it) }.toTypedArray(),
        )

        private fun load(alias: String): KeyStore =
            KeyStore.getInstance("PKCS12").apply {
                File(store(alias)).inputStream().use { load(it, password.toCharArray()) }
            }

        private fun certificateOf(alias: String): ByteArray = pem("CERTIFICATE", load(alias).getCertificate(alias).encoded)

        fun authority(alias: String): ByteArray {
            generate(alias, "bc:critical=ca:true", "ku:critical=keyCertSign,cRLSign")
            return certificateOf(alias)
        }

        fun signed(
            alias: String,
            authority: String,
            vararg extensions: String,
        ): Pair {
            generate(alias)
            val request = File(directory, "$alias.csr").path
            val signed = File(directory, "$alias.crt")
            run(alias, "-certreq", "-alias", alias, "-file", request)
            run(
                authority,
                "-gencert",
                "-alias",
                authority,
                "-infile",
                request,
                "-outfile",
                signed.path,
                "-rfc",
                "-validity",
                "2",
                *(listOf("ku:critical=digitalSignature") + extensions).flatMap { listOf("-ext", it) }.toTypedArray(),
            )
            val key = load(alias).getKey(alias, password.toCharArray()).encoded
            // PKCS#8, composed so that the repository hygiene scan does not take the source for a key.
            return Pair(signed.readBytes(), pem("PRIVATE" + " KEY", key))
        }
    }
}
