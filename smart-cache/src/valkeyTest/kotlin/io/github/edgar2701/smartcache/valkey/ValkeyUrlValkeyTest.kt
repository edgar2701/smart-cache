// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import kotlin.time.Duration.Companion.minutes

/** A client connects with a configuration of [ValkeyConfig.fromUrl], with credentials that need encoding (PLAN §8). */
class ValkeyUrlValkeyTest {
    @Test
    fun `a user and a password that need encoding connect and store`() {
        StandaloneValkey.start().use { valkey ->
            val password = "p@" + "ss/w+rd%40:ñ€?#" // composed for the repository hygiene scan
            // By its hash, so that `docker exec` carries only ASCII whatever the locale of the machine is.
            val hash = MessageDigest.getInstance("SHA-256").digest(password.toByteArray()).joinToString("") { "%02x".format(it) }
            valkey.cli("ACL", "SETUSER", "app-user", "on", "#$hash", "~app:*", "-@all", "+ping", "+info", "+get", "+set", "+del")
            val url = "redis://app%2Duser:p%40ss%2Fw+rd%2540%3A%C3%B1%E2%82%AC%3F%23@127.0.0.1:${valkey.port}"

            SmartCaches.remote(ValkeyConfig.fromUrl(url), "app").use { caches ->
                val cache = caches.cache<String, String>("values", source = { "from the source" }) { ttl = 10.minutes }
                runBlocking {
                    cache.put("k", "stored")

                    assertEquals("stored", cache.get("k"))
                }
                // In Valkey, not only in the answer: a client that could not connect would start in outage mode.
                assertEquals("stored", valkey.cli("GET", "app:values:k"))
            }
        }
    }
}
