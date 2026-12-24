// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.lang.reflect.Modifier
import java.time.Duration

/** `toString()` of `ValkeyConfig` never shows the password; the defaults, the validation and the `with...` of §2. */
class ValkeyConfigTest {
    private companion object {
        const val CREDENTIAL = "hunter2-secret"
    }

    @Test
    fun `the defaults of the plan`() {
        val config = ValkeyConfig.host("valkey.internal")

        assertEquals("valkey.internal", config.host)
        assertEquals(6379, config.port)
        assertNull(config.username)
        assertNull(config.password)
        assertTrue(config.tls, "TLS is on unless withTls(false)")
        assertFalse(config.cluster)
        assertEquals(Duration.ofSeconds(1), config.requestTimeout)
    }

    @Test
    fun `each with changes its setting and keeps the others`() {
        val config =
            ValkeyConfig
                .host("valkey.internal")
                .withPort(6390)
                .withCredentials("svc", CREDENTIAL)
                .withTls(false)
                .withCluster(true)
                .withRequestTimeout(Duration.ofMillis(250))

        assertEquals("valkey.internal", config.host)
        assertEquals(6390, config.port)
        assertEquals("svc", config.username)
        assertEquals(CREDENTIAL, config.password)
        assertFalse(config.tls)
        assertTrue(config.cluster)
        assertEquals(Duration.ofMillis(250), config.requestTimeout)
        assertEquals(250, config.requestTimeoutMillis)

        val back = config.withTls(true).withCluster(false)
        assertTrue(back.tls)
        assertFalse(back.cluster)
    }

    @Test
    fun `each with returns a new instance and does not change the original`() {
        val base = ValkeyConfig.host("h")
        val before = base.toString()

        val copies =
            listOf(
                base.withPort(1),
                base.withPassword(CREDENTIAL),
                base.withCredentials("svc", CREDENTIAL),
                base.withTls(false),
                base.withCluster(true),
                base.withRequestTimeout(Duration.ofSeconds(2)),
                base.withPort(6379),
            )

        copies.forEach { assertNotSame(base, it) }
        assertEquals(before, base.toString())
        assertNull(base.password)
        assertNull(base.username)
    }

    @Test
    fun `withPassword alone sets no username`() {
        val config = ValkeyConfig.host("h").withPassword(CREDENTIAL)

        assertNull(config.username)
        assertEquals(CREDENTIAL, config.password)
    }

    @Test
    fun `withPassword with null means no password`() {
        val unset: String? = null

        val config = ValkeyConfig.host("h").withPassword(CREDENTIAL).withPassword(unset)

        assertNull(config.password)
        assertNull(config.username)
        assertNull(ValkeyConfig.host("h").withPassword(null).password)
    }

    @Test
    fun `withPassword with null on a username is rejected without values in the message`() {
        val config = ValkeyConfig.host("h").withCredentials("svc-account", CREDENTIAL)

        val error = assertThrows<IllegalArgumentException> { config.withPassword(null) }

        assertEquals("username needs a password", error.message)
        assertEquals(CREDENTIAL, config.password)
    }

    @Test
    fun `withPassword after withCredentials changes the password and keeps the username`() {
        val first = ValkeyConfig.host("h").withCredentials("svc", CREDENTIAL)

        val second = first.withPassword("another")

        assertEquals("svc", second.username)
        assertEquals("another", second.password)
        assertEquals(CREDENTIAL, first.password)
    }

    @Test
    fun `withCredentials after withPassword replaces the password and sets the username`() {
        val config = ValkeyConfig.host("h").withPassword("old").withCredentials("svc", CREDENTIAL)

        assertEquals("svc", config.username)
        assertEquals(CREDENTIAL, config.password)
    }

    @Test
    fun `toString never shows the password`() {
        val config = ValkeyConfig.host("valkey.internal").withCredentials("svc", CREDENTIAL)

        val text = config.toString()

        assertFalse(text.contains("hunter2"), text)
        assertTrue(text.contains("password=***"), text)
        assertTrue(text.contains("valkey.internal"), text)
    }

    @Test
    fun `toString does not mention a password that is not set as if it were`() {
        assertFalse(ValkeyConfig.host("h").toString().contains("***"))
    }

    @Test
    fun `there is no public constructor, host is a static factory and there is no username without a password`() {
        val type = ValkeyConfig::class.java

        assertTrue(type.constructors.none { !it.isSynthetic }, "public constructors: ${type.constructors.toList()}")
        assertTrue(Modifier.isStatic(type.getMethod("host", String::class.java).modifiers))
        assertTrue(type.methods.none { it.name == "withUsername" })
    }

    @Test
    fun `host, port and requestTimeout are validated, without values in the message`() {
        val base = ValkeyConfig.host("h")
        assertThrows<IllegalArgumentException> { ValkeyConfig.host("") }
        assertThrows<IllegalArgumentException> { ValkeyConfig.host("   ") }
        assertThrows<IllegalArgumentException> { base.withPort(0) }
        assertThrows<IllegalArgumentException> { base.withPort(65536) }
        assertThrows<IllegalArgumentException> { base.withRequestTimeout(Duration.ZERO) }
        val negative = assertThrows<IllegalArgumentException> { base.withRequestTimeout(Duration.ofSeconds(-42)) }
        assertFalse(negative.message!!.contains("42"), negative.message)
        assertEquals("host must not be blank", assertThrows<IllegalArgumentException> { ValkeyConfig.host("") }.message)
        assertEquals("port must be between 1 and 65535", assertThrows<IllegalArgumentException> { base.withPort(0) }.message)
        assertEquals("requestTimeout must be greater than zero", negative.message)
        base.withPort(1)
        base.withPort(65535)
    }

    @Test
    fun `a negative requestTimeout too large for milliseconds is rejected as any other`() {
        val huge = Duration.ofSeconds(Long.MIN_VALUE)

        val error = assertThrows<IllegalArgumentException> { ValkeyConfig.host("h").withRequestTimeout(huge) }

        assertEquals("requestTimeout must be greater than zero", error.message)
    }

    @Test
    fun `a bad setting is never reported with the password`() {
        val config = ValkeyConfig.host("h").withPassword(CREDENTIAL)

        val error = assertThrows<IllegalArgumentException> { config.withPort(0) }

        assertFalse(error.message!!.contains("hunter2"))
    }
}
