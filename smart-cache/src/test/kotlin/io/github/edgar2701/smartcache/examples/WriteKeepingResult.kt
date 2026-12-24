// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples

import io.github.edgar2701.smartcache.InvalidationFailedException
import io.github.edgar2701.smartcache.SmartCache

/** [save] writes to your source of truth and returns what was stored. */
suspend fun saveUser(
    users: SmartCache<Long, User>,
    id: Long,
    save: suspend () -> User,
): User {
    var saved: User? = null
    try {
        users.write(id) { saved = save() }
    } catch (failure: InvalidationFailedException) {
        // The source is written: do not call save() again. Valkey may keep the old value until ttl.
        System.getLogger("app").log(System.Logger.Level.WARNING, failure.message)
    }
    return checkNotNull(saved)
}
