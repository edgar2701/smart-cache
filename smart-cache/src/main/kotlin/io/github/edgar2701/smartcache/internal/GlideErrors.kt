// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture

/** Placeholder: classifies a GLIDE error. */
internal suspend fun classifyGlideError(
    error: Throwable,
    cluster: Boolean,
    seedsAnswer: suspend () -> Boolean,
): L2StoreException = L2StoreException(error.javaClass.simpleName, unavailable = false)

/** Placeholder: awaits a GLIDE future. */
internal suspend fun <T> awaitGlide(
    future: CompletableFuture<T>,
    cluster: Boolean,
    seedsAnswer: suspend () -> Boolean,
): T = future.await()

/** Placeholder: the TCP check of the seeds. */
internal class SeedCheck(
    private val addresses: () -> List<InetSocketAddress>,
    private val answers: (InetSocketAddress) -> Boolean,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun anyAnswers(): Boolean = true
}
