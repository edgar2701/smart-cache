// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Duration

/** Brief, "Pruebas": `toString()` of `ValkeyConfig` never shows the password; the defaults and the validation of §2. */
class ValkeyConfigTest {
    private companion object {
        const val CREDENTIAL = "hunter2-secret"
    }

    @Test
    fun `the defaults of the plan`() {
        val config = ValkeyConfig("valkey.internal")

        assertEquals("valkey.internal", config.host)
        assertEquals(6379, config.port)
        assertNull(config.username)
        assertNull(config.password)
        assertTrue(config.tls, "TLS is on unless tls = false")
        assertFalse(config.cluster)
        assertEquals(Duration.ofSeconds(1), config.requestTimeout)
    }

    @Test
    fun `toString never shows the password`() {
        val config = ValkeyConfig("valkey.internal", username = "svc", password = CREDENTIAL)

        val text = config.toString()

        assertFalse(text.contains("hunter2"), text)
        assertTrue(text.contains("password=***"), text)
        assertTrue(text.contains("valkey.internal"), text)
    }

    @Test
    fun `toString does not mention a password that is not set as if it were`() {
        assertFalse(ValkeyConfig("h").toString().contains("***"))
    }

    @Test
    fun `it is Java-friendly because the overloads of JvmOverloads exist`() {
        val counts =
            ValkeyConfig::class.java.constructors
                .map { it.parameterCount }
                .toSet()
        assertTrue(counts.containsAll(listOf(1, 2, 3, 4, 5, 6, 7)), "constructors with $counts parameters")
    }

    @Test
    fun `host, port and requestTimeout are validated, without values in the message`() {
        assertThrows<IllegalArgumentException> { ValkeyConfig("") }
        assertThrows<IllegalArgumentException> { ValkeyConfig("   ") }
        assertThrows<IllegalArgumentException> { ValkeyConfig("h", port = 0) }
        assertThrows<IllegalArgumentException> { ValkeyConfig("h", port = 65536) }
        assertThrows<IllegalArgumentException> { ValkeyConfig("h", requestTimeout = Duration.ZERO) }
        val negative = assertThrows<IllegalArgumentException> { ValkeyConfig("h", requestTimeout = Duration.ofSeconds(-42)) }
        assertFalse(negative.message!!.contains("42"), negative.message)
        ValkeyConfig("h", port = 1)
        ValkeyConfig("h", port = 65535)
    }

    @Test
    fun `a username without a password is rejected without values in the message`() {
        val error = assertThrows<IllegalArgumentException> { ValkeyConfig("h", username = "svc-account") }
        assertFalse(error.message!!.contains("svc-account"), error.message)
        assertThrows<IllegalArgumentException> { ValkeyConfig("h", username = "svc", password = null) }
        ValkeyConfig("h", username = "svc", password = CREDENTIAL)
        ValkeyConfig("h", password = CREDENTIAL)
    }

    @Test
    fun `an invalid password is never in the exception of a bad configuration`() {
        val error = assertThrows<IllegalArgumentException> { ValkeyConfig("", password = CREDENTIAL) }
        assertFalse(error.message!!.contains("hunter2"))
    }
}
