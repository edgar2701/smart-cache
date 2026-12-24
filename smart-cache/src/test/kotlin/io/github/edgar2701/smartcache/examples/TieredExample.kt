// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

fun connectTiered(): SmartCaches =
    SmartCaches.tiered(
        ValkeyConfig.host("valkey.internal").withPassword(System.getenv("VALKEY_PASSWORD")),
        prefix = "my-app",
    )

suspend fun tieredExample(
    caches: SmartCaches,
    repository: UserRepository,
) {
    val users =
        caches.cache<Long, User>(
            "users",
            source = { id -> withContext(Dispatchers.IO) { repository.find(id) } },
        ) {
            ttl = 10.minutes // lifetime in Valkey
            localTtl = 30.seconds // lifetime in memory
        }

    users.get(42) // memory, then Valkey, then the source of truth
    users.write(42) { withContext(Dispatchers.IO) { repository.save(User(42, "Ada")) } }
    users.get(42) // the other instances were told to drop their copy too
}
