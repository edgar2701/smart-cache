// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.examples.checkTwoInstances
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Duration
import java.util.UUID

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

            assertThrows(TimeoutCancellationException::class.java) { runBlocking { checkTwoInstances(config, "check") } }
        }
    }

    @Test
    fun `it fails when Valkey does not answer`() {
        StandaloneValkey.start().use { valkey ->
            // The default of the library: above 2 s an unreachable server can throw at startup instead (PLAN, Task 9.2).
            val config = valkey.config(requestTimeout = Duration.ofSeconds(1))
            valkey.stop()

            assertThrows(TimeoutCancellationException::class.java) { runBlocking { checkTwoInstances(config, "check") } }
        }
    }
}
