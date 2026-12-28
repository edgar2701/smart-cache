// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.examples.checkTwoInstances
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CancellationException

/** The check of a `tiered` cache that the README gives, against a real Valkey: it passes, and it can fail. */
class TwoInstancesExampleTest {
    @Test
    fun `it passes with a Valkey that delivers the notices, twice in a row`() {
        StandaloneValkey.start().use { valkey ->
            runBlocking {
                checkTwoInstances(valkey.config(), "check")
                checkTwoInstances(valkey.config(), "check")
            }
        }
    }

    @Test
    fun `it fails when the notices are not delivered`() {
        StandaloneValkey.start().use { valkey ->
            val password = UUID.randomUUID().toString()
            // Everything but PUBLISH.
            valkey.cli(
                "ACL",
                "SETUSER",
                "app",
                "on",
                ">$password",
                "~check:*",
                "resetchannels",
                "&check:inv",
                "-@all",
                "+ping",
                "+info",
                "+get",
                "+set",
                "+del",
                "+subscribe",
            )
            val config: ValkeyConfig = valkey.config().withCredentials("app", password)

            assertFailsTheCheck(NOT_HEARD) { runBlocking { checkTwoInstances(config, "check") } }
            // Inside a launch too: a timeout is a cancellation, and there it would end that coroutine and nothing else.
            assertFailsTheCheck(NOT_HEARD) { runBlocking { launch { checkTwoInstances(config, "check") } } }
        }
    }

    /** Without `SET` no value reaches Valkey, nor the memory: every `get` asks the source, and no notice is tested. */
    @Test
    fun `it fails when the second instance does not serve from memory`() {
        StandaloneValkey.start().use { valkey ->
            val password = UUID.randomUUID().toString()
            // Everything but SET.
            valkey.cli(
                "ACL",
                "SETUSER",
                "app",
                "on",
                ">$password",
                "~check:*",
                "resetchannels",
                "&check:inv",
                "-@all",
                "+ping",
                "+info",
                "+get",
                "+del",
                "+publish",
                "+subscribe",
                "+unsubscribe",
            )
            val config: ValkeyConfig = valkey.config().withCredentials("app", password)

            assertFailsTheCheck(NOT_FROM_MEMORY) { runBlocking { checkTwoInstances(config, "check") } }
        }
    }

    @Test
    fun `it fails when Valkey does not answer`() {
        StandaloneValkey.start().use { valkey ->
            // A short requestTimeout only keeps this test short.
            val config = valkey.config(requestTimeout = Duration.ofSeconds(1))
            valkey.stop()

            assertFailsTheCheck(NOT_HEARD) { runBlocking { checkTwoInstances(config, "check") } }
        }
    }

    /** `CancellationException` is an `IllegalStateException` too, and it is what the check must not end with. */
    private fun assertFailsTheCheck(
        message: String,
        run: () -> Unit,
    ) {
        val failure = assertThrows(IllegalStateException::class.java) { run() }
        assertFalse(failure is CancellationException, "a cancellation: ${failure.javaClass.name}")
        assertEquals(message, failure.message)
    }

    private companion object {
        const val NOT_HEARD = "the second instance did not hear of the change"
        const val NOT_FROM_MEMORY = "the second instance does not serve from memory"
    }
}
