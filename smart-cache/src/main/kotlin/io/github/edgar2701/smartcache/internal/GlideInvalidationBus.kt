// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import io.github.edgar2701.smartcache.ValkeyConfig

/** Skeleton. */
internal class GlideInvalidationBus private constructor() : InvalidationBus {
    override fun listen(listener: (String) -> Unit): Unit = TODO()

    override suspend fun publish(message: String): Unit = TODO()

    override suspend fun close(): Unit = TODO()

    class Connection(
        val store: GlideL2Store,
        val bus: GlideInvalidationBus,
    )

    companion object {
        fun connect(
            config: ValkeyConfig,
            channel: String,
        ): Connection = TODO()
    }
}
