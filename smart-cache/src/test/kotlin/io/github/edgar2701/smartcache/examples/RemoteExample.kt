// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

fun connectRemote(): SmartCaches =
    SmartCaches.remote(
        ValkeyConfig.host("valkey.internal").withPassword(System.getenv("VALKEY_PASSWORD")),
        prefix = "my-app",
    )

suspend fun remoteExample(
    caches: SmartCaches,
    repository: UserRepository,
) {
    val users =
        caches.cache<Long, User>(
            "users",
            source = { id -> withContext(Dispatchers.IO) { repository.find(id) } },
        ) {
            ttl = 10.minutes
            // Optional: keep values in memory for this long, only while Valkey does not answer,
            // and for a key whose change Valkey refused.
            outageTtl = 30.seconds
        }

    users.get(42) // Valkey, or the source of truth
    users.write(42) { withContext(Dispatchers.IO) { repository.save(User(42, "Ada")) } }
    users.get(42) // every instance with this prefix now loads the new value
}
