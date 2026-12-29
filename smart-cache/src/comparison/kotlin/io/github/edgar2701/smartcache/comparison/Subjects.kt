// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import io.github.edgar2701.smartcache.InvalidationFailedException
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig

/** The three things that are compared. */
internal enum class Kind(
    val label: String,
) {
    REMOTE("remote"),
    TIERED("tiered"),
    BY_HAND("by hand"),
}

/** A new instance of [kind], with its own client. Instances that share [prefix] and [source] share their data. */
internal suspend fun openSubject(
    kind: Kind,
    config: ValkeyConfig,
    prefix: String,
    source: VersionedSource,
): Subject =
    when (kind) {
        Kind.REMOTE -> LibrarySubject(SmartCaches.remote(config, prefix), source)
        Kind.TIERED -> LibrarySubject(SmartCaches.tiered(config, prefix), source)
        Kind.BY_HAND -> HandWrittenSubject(config, prefix, source).also { it.connect() }
    }

private class LibrarySubject(
    private val caches: SmartCaches,
    private val source: VersionedSource,
) : Subject {
    private val cache: SmartCache<Long, Item> = caches.cache("items", source = source::load) { ttl = Parameters.TTL }

    override suspend fun get(key: Long): Item? = cache.get(key)

    override suspend fun change(key: Long): Long {
        var written = 0L
        try {
            return cache.write(key) { source.change(key).also { written = it } }
        } catch (failure: InvalidationFailedException) {
            throw ChangeFailedAfterSource(written, failure)
        }
    }

    override fun close() = caches.close()
}

private class HandWrittenSubject(
    private val config: ValkeyConfig,
    private val prefix: String,
    private val source: VersionedSource,
) : Subject {
    private lateinit var client: glide.api.GlideClient
    private lateinit var cache: HandWrittenCache

    suspend fun connect() {
        client = handWrittenClient(config)
        // The same key layout as the library's, so that both send keys of the same length.
        cache = HandWrittenCache(client, "$prefix:items", Parameters.TTL, source::load)
    }

    override suspend fun get(key: Long): Item? = cache.get(key)

    override suspend fun change(key: Long): Long = cache.write(key) { source.change(key) }

    override fun close() = client.close()
}
