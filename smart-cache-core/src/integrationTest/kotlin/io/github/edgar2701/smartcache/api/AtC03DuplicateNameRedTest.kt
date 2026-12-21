// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.api

import io.github.edgar2701.smartcache.assertThrowsSuspend
import io.github.edgar2701.smartcache.internal.SmartCacheDefaults
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

// AT-C03 (ACCEPTANCE-TESTS.md, dueña T-5.1; PLAN §11 T-5.1 «nombre duplicado», REQ-025). Prueba en rojo, de nivel I (integrationTest).
// La primera llamada que falla es `ManagerHarness(this)` (stub de T-3.2, el L2 en memoria), fuera de toda aserción; si el harness
// existiera, `newManager` fallaría con stub de T-5.1. El manager queda en NEW: no se llama a `start()`.
@Suppress("ktlint:standard:function-naming")
class AtC03DuplicateNameRedTest {
    @Tag("AT-C03")
    @Tag("RED")
    @Test
    fun AT_C03_duplicateNameAndNotStarted_areRejected() =
        runTest(timeout = SmartCacheDefaults.RED_TEST_TIMEOUT_SECONDS.seconds) {
            // Primera llamada: stub de T-3.2 del L2 en memoria, fuera de cualquier aserción.
            val harness = ManagerHarness(this)
            val manager = harness.newManager()
            val users = manager.cache("users", KeyCodecs.string(), StringCodec())

            val duplicate =
                assertThrows(IllegalStateException::class.java) {
                    manager.cache("users", KeyCodecs.string(), StringCodec())
                }
            assertTrue(duplicate.message.orEmpty().contains("users"), "el mensaje de nombre duplicado menciona el nombre \"users\"")
            assertThrowsSuspend<IllegalStateException> { users.get("42") }
        }
}
