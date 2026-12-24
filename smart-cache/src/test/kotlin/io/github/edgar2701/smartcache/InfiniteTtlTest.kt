// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** Task 9.1: `ttl` must be finite in every mode, because Valkey cannot store an entry for ever with an expiry. */
class InfiniteTtlTest {
    private fun rejectsInfiniteTtl(caches: SmartCaches) {
        for (ttl in listOf(Duration.INFINITE, Long.MAX_VALUE.milliseconds, Long.MAX_VALUE.days)) {
            val error =
                assertThrows<IllegalArgumentException> {
                    caches.cache<Long, String>("c", source = { null }) { this.ttl = ttl }
                }
            assertTrue(error.message!!.contains("finite"), error.message)
        }
        // The rejected creations left the name free, and a long finite ttl is accepted; so is an infinite loadTimeout.
        caches.cache<Long, String>("c", source = { null }) {
            this.ttl = (365 * 100).days
            loadTimeout = Duration.INFINITE
        }
        caches.close()
    }

    @Test
    fun `local rejects an infinite ttl`() = runTest { rejectsInfiniteTtl(localCaches()) }

    @Test
    fun `remote rejects an infinite ttl`() = runTest { rejectsInfiniteTtl(remoteCaches(InMemoryL2Store())) }

    @Test
    fun `tiered rejects an infinite ttl`() = runTest { rejectsInfiniteTtl(tieredCaches(InMemoryL2Store(), InMemoryBusHub().bus())) }

    @Test
    fun `an infinite localTtl or outageTtl is above ttl and is rejected too`() =
        runTest {
            val caches = tieredCaches(InMemoryL2Store(), InMemoryBusHub().bus())
            assertThrows<IllegalArgumentException> {
                caches.cache<Long, String>("c", source = { null }) {
                    ttl = 1.minutes
                    localTtl = Duration.INFINITE
                }
            }
            assertThrows<IllegalArgumentException> {
                caches.cache<Long, String>("c", source = { null }) {
                    ttl = 1.minutes
                    outageTtl = Duration.INFINITE
                }
            }
            caches.close()
        }
}
