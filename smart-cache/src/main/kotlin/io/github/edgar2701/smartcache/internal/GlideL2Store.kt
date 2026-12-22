// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import glide.api.BaseClient
import glide.api.models.configuration.BaseClientConfiguration
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlin.time.Duration

/** Skeleton, task 4. The only file that imports GLIDE. */
internal class GlideL2Store private constructor(
    private val client: BaseClient,
) : L2Store {
    override suspend fun get(key: String): ByteArray? = TODO("task 4")

    override suspend fun set(
        key: String,
        value: ByteArray,
        ttl: Duration,
        onlyIfAbsent: Boolean,
    ): Boolean = TODO("task 4")

    override suspend fun delete(key: String): Unit = TODO("task 4")

    override suspend fun close(): Unit = TODO("task 4")

    companion object {
        fun configurationOf(config: ValkeyConfig): BaseClientConfiguration = TODO("task 4")

        fun connect(config: ValkeyConfig): GlideL2Store = TODO("task 4")
    }
}
