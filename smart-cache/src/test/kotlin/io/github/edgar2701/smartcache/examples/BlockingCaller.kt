// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCaches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes

// Threads for the source alone: callers that block can never take all of them.
private val sourceThreads = Dispatchers.IO.limitedParallelism(8)

fun usersForBlockingCallers(
    caches: SmartCaches,
    repository: UserRepository,
): SmartCache<Long, User> =
    caches.cache<Long, User>(
        "users",
        source = { id -> withContext(sourceThreads) { repository.find(id) } },
    ) {
        ttl = 10.minutes
    }

/** For code that cannot suspend. Call it from your own threads or `Dispatchers.IO`, never from `Dispatchers.Default`. */
fun findUser(
    users: SmartCache<Long, User>,
    id: Long,
): User? = runBlocking { users.get(id) }
