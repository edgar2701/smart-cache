// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** PLAN §2 "Startup": what the warning of a server that does not answer says to check. */
class StartupWarningTest {
    @Test
    fun `the warning of a server that did not answer at startup names the certificates too`() =
        runTest {
            val logger = CapturingLogger()

            SmartCaches(testRuntime(logger = logger), InMemoryL2Store(), "app", startDown = "TimeoutException").use {
                val warning = logger.messages.single { it.startsWith("WARNING") }

                assertTrue("check host, port, tls, the certificates and the ACL permissions of the user" in warning, warning)
            }
        }
}
