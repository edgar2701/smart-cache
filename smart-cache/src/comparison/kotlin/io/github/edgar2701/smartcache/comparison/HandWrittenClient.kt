// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import glide.api.GlideClient
import glide.api.models.configuration.GlideClientConfiguration
import io.github.edgar2701.smartcache.ValkeyConfig
import io.github.edgar2701.smartcache.internal.GlideL2Store
import kotlinx.coroutines.future.await

/**
 * The client of [HandWrittenCache]. It is built with the very function the library builds its own client with, so that
 * both have the same request timeout, limit of requests in flight, connection timeout and lazy connection.
 */
internal suspend fun handWrittenClient(config: ValkeyConfig): GlideClient =
    GlideClient.createClient(GlideL2Store.configurationOf(config) as GlideClientConfiguration).await()
