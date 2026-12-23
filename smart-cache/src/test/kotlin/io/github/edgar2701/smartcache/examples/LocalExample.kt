// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.SmartCaches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes

suspend fun localExample(repository: UserRepository) {
    SmartCaches.local().use { caches ->
        val users =
            caches.cache<Long, User>(
                "users",
                // Loads run on Dispatchers.Default: move blocking calls to Dispatchers.IO.
                source = { id -> withContext(Dispatchers.IO) { repository.find(id) } },
            ) {
                ttl = 10.minutes
                maxEntries = 1_000
            }

        users.get(42) // memory, or the source of truth
        users.write(42) { withContext(Dispatchers.IO) { repository.save(User(42, "Ada")) } }
        users.get(42) // loads again: write invalidated the key
        users.invalidate(42) // the data changed by some other way
        users.put(42, User(42, "Grace")) // you already hold the new value; the source is not written
    }
}
