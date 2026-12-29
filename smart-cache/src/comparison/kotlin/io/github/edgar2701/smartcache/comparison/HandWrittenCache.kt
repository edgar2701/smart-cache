// SPDX-License-Identifier: Apache-2.0
@file:OptIn(ExperimentalSerializationApi::class)

package io.github.edgar2701.smartcache.comparison

import glide.api.BaseClient
import glide.api.models.GlideString.gs
import glide.api.models.commands.SetOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import kotlin.time.Duration

/**
 * A cache written by hand over GLIDE, as applications usually do it: read through with a TTL, and delete on change.
 *
 * - [get] takes the value from Valkey. If it is not there, it loads it from the source and stores it.
 * - If Valkey cannot be read, the source answers and nothing is stored.
 * - [write] changes the source and then deletes the key. A deletion that fails is logged and not tried again.
 * - At most 500 requests are in flight, as in the library; the others wait for a place.
 *
 * Nothing is kept in memory, and simultaneous reads of a missing key each load it.
 */
internal class HandWrittenCache(
    private val client: BaseClient,
    private val prefix: String,
    private val ttl: Duration,
    private val load: suspend (Long) -> Item?,
) {
    private val logger = System.getLogger(HandWrittenCache::class.java.name)
    private val requests = Semaphore(500)

    suspend fun get(key: Long): Item? {
        val cached =
            try {
                val bytes = requests.withPermit { client.get(gs("$prefix:$key")).await() }
                bytes?.let { ProtoBuf.decodeFromByteArray(Item.serializer(), it.bytes) }
            } catch (failure: Exception) {
                // The cancellation of the caller goes on; anything else is a failure of Valkey.
                currentCoroutineContext().ensureActive()
                logger.log(System.Logger.Level.WARNING, "Reading from Valkey failed: ${failure.javaClass.simpleName}")
                return load(key)
            }
        if (cached != null) return cached
        val loaded = load(key) ?: return null
        store(key, loaded)
        return loaded
    }

    suspend fun <R> write(
        key: Long,
        change: suspend () -> R,
    ): R {
        val result = change()
        delete(key)
        return result
    }

    private suspend fun store(
        key: Long,
        item: Item,
    ) {
        try {
            val value = gs(ProtoBuf.encodeToByteArray(Item.serializer(), item))
            val expiry = SetOptions.Expiry.Milliseconds(ttl.inWholeMilliseconds)
            val options = SetOptions.builder().expiry(expiry).build()
            requests.withPermit { client.set(gs("$prefix:$key"), value, options).await() }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            logger.log(System.Logger.Level.WARNING, "Storing in Valkey failed: ${failure.javaClass.simpleName}")
        }
    }

    private suspend fun delete(key: Long) {
        try {
            requests.withPermit { client.del(arrayOf(gs("$prefix:$key"))).await() }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            logger.log(System.Logger.Level.WARNING, "Deleting from Valkey failed: ${failure.javaClass.simpleName}")
        }
    }
}
