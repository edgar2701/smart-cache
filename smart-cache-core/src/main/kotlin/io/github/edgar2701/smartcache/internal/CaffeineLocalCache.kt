// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import kotlin.time.Duration

// L1 sobre Caffeine (PLAN T-2.2, §6.3, D-38; PLAN-DEFECT-008). Esqueleto de T-R.2a: la firma es la del PLAN-DEFECT-008;
// los cuerpos son TODO("T-2.2"). El reloj inyectable es MonotonicClock (Anexo A).

/** Caché local de L1 con límite por entradas o por peso ([maximumEntries] o [maximumWeight]). */
@OptIn(InternalSmartCacheApi::class)
internal class CaffeineLocalCache(
    private val clock: MonotonicClock,
    private val maximumEntries: Long? = null,
    private val maximumWeight: Long? = null,
) : LocalCache {
    override fun getIfPresent(key: String): L1Entry? = TODO("T-2.2")

    override fun put(
        key: String,
        entry: L1Entry,
        ttl: Duration,
    ): Unit = TODO("T-2.2")

    override fun invalidate(key: String): Unit = TODO("T-2.2")

    override fun invalidateAll(): Unit = TODO("T-2.2")

    override fun cleanUp(): Unit = TODO("T-2.2")
}
