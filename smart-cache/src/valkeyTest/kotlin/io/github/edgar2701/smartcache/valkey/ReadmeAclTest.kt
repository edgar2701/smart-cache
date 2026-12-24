// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.valkey

import io.github.edgar2701.smartcache.SmartCacheException
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

/** The ACL user that the README describes is enough for `tiered`, on a standalone server and on a cluster. */
class ReadmeAclTest {
    private val credential = UUID.randomUUID().toString()

    private fun ValkeyFixture.createUser(
        name: String,
        vararg extra: String,
    ) {
        cliOnEveryNode(
            "ACL",
            "SETUSER",
            name,
            "on",
            ">$credential",
            "~my-app:*",
            "resetchannels",
            "&my-app:inv",
            "-@all",
            "+ping",
            "+info",
            "+get",
            "+set",
            "+del",
            "+publish",
            "+subscribe",
            "+unsubscribe",
            *extra,
        )
    }

    private fun ValkeyFixture.userConfig(
        name: String,
        cluster: Boolean,
    ) = ValkeyConfig
        .host("127.0.0.1")
        .withPort(config().port)
        .withCredentials(name, credential)
        .withTls(false)
        .withCluster(cluster)

    /** `put` and `invalidate` throw if Valkey refuses an order, and a refused subscription leaves the instance down. */
    private fun exercise(caches: SmartCaches) {
        val cache = caches.cache<String, String>("names", source = { "name-$it" }) { ttl = 1.minutes }
        runBlocking {
            // Keys of different slots, so that in a cluster every primary gets orders.
            for (i in 0 until 50) {
                cache.get("k$i")
                cache.put("k$i", "value")
                cache.invalidate("k$i")
            }
        }
        assertFalse(caches.isInOutage())
    }

    @Test
    fun `standalone - the commands of the README are enough`() {
        StandaloneValkey.start().use { valkey ->
            valkey.createUser("app")
            SmartCaches.tiered(valkey.userConfig("app", cluster = false), "my-app").use(::exercise)
        }
    }

    @Test
    fun `cluster - CLUSTER SLOTS is needed too`() {
        ClusterValkey.start().use { valkey ->
            valkey.createUser("app", "+cluster|slots")
            valkey.createUser("no-slots")
            assertThrows(SmartCacheException::class.java) {
                SmartCaches.tiered(valkey.userConfig("no-slots", cluster = true), "my-app").close()
            }
            SmartCaches.tiered(valkey.userConfig("app", cluster = true), "my-app").use(::exercise)
        }
    }
}
