// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Two instances with the same prefix, as two copies of your service. It throws if Valkey does not answer or if the
 * second instance does not hear of the change. Use a prefix of its own for this check, never the one of production: it
 * writes entries there.
 */
suspend fun checkTwoInstances(
    config: ValkeyConfig,
    prefix: String,
) {
    val source = ConcurrentHashMap(mapOf(1L to "old"))

    fun SmartCaches.names() =
        cache<Long, String>("names", source = { source[it] }) {
            ttl = 10.minutes
            localTtl = 5.minutes // long: the memory cannot expire during the check and hide a lost notice
        }

    SmartCaches.tiered(config, prefix).use { first ->
        SmartCaches.tiered(config, prefix).use { second ->
            val onFirst = first.names()
            val onSecond = second.names()
            onFirst.invalidate(1) // what a previous run may have left in Valkey
            check(onFirst.get(1) == "old") { "the first instance did not load the value" }
            check(onSecond.get(1) == "old") { "the second instance did not load the value" }

            onFirst.write(1) { source[1] = "new" }

            check(onFirst.get(1) == "new") { "the first instance still has the old value" }
            // withTimeoutOrNull: the exception of withTimeout is a cancellation, and inside a launch nobody would see it.
            val heard =
                withTimeoutOrNull(5.seconds) {
                    while (onSecond.get(1) != "new") delay(50.milliseconds)
                    true
                }
            check(heard == true) { "the second instance did not hear of the change" }
        }
    }
}
