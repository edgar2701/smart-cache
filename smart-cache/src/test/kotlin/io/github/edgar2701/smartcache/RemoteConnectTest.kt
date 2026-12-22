// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.ServerSocket

/** Brief: Valkey unavailable at `remote(...)` throws `SmartCacheException`, and the password is nowhere in it. */
class RemoteConnectTest {
    private companion object {
        const val CREDENTIAL = "hunter2-secret"
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    @Test
    fun `remote throws SmartCacheException when nothing listens, without the password anywhere`() {
        val password = CREDENTIAL
        val config = ValkeyConfig("127.0.0.1", port = freePort(), password = password, tls = false)

        val error = assertThrows<SmartCacheException> { SmartCaches.remote(config, "app") }

        val chain = generateSequence<Throwable>(error) { it.cause }.toList()
        val text = chain.joinToString("\n") { "${it.javaClass.name}: ${it.message}\n" + it.stackTrace.joinToString("\n") }
        assertFalse(text.contains(password), "the password is in the exception: $text")
        assertFalse(error.suppressed.any { it.message.orEmpty().contains(password) })
        assertTrue(error.message!!.isNotBlank())
    }
}
