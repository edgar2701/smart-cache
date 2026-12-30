// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import com.github.benmanes.caffeine.cache.Ticker
import io.github.edgar2701.smartcache.internal.CacheRuntime
import io.github.edgar2701.smartcache.internal.Checkpoints
import io.github.edgar2701.smartcache.internal.DefaultSmartCachesAsync
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import kotlin.time.Duration

/**
 * What the Java tests (`src/test/java`) need from the Kotlin test doubles: `remote` and `tiered` instances over an
 * [InMemoryL2Store] and an [InMemoryBusHub], with the real clock and the real dispatcher. The members are public so that
 * Java can call them; the object itself is `internal`, so it is not part of the library.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal object JavaFixtures {
    @JvmStatic
    fun newStore(): InMemoryL2Store = InMemoryL2Store()

    @JvmStatic
    fun newStoreRefusingDeletes(): InMemoryL2Store = newStore().apply { failAll(L2Op.DELETE, InMemoryL2Store.rejected()) }

    @JvmStatic
    fun newHub(): InMemoryBusHub = InMemoryBusHub()

    /** A `local` [SmartCachesAsync] that counts [joined] down when a `get` joins a load already in flight. */
    @JvmStatic
    fun local(joined: CountDownLatch): SmartCachesAsync =
        SmartCaches(CacheRuntime(checkpoints = Checkpoints(afterJoin = { joined.countDown() }))).asAsync()

    /** A `remote` [SmartCachesAsync] with the prefix `app` over [store]. */
    @JvmStatic
    fun remote(store: InMemoryL2Store): SmartCachesAsync = SmartCaches(CacheRuntime(logger = CapturingLogger()), store, "app").asAsync()

    /** A `tiered` [SmartCachesAsync] with the prefix `app` over [store] and one subscriber of [hub]. */
    @JvmStatic
    fun tiered(
        store: InMemoryL2Store,
        hub: InMemoryBusHub,
    ): SmartCachesAsync = SmartCaches(CacheRuntime(logger = CapturingLogger()), store, "app", bus = hub.bus("app:inv")).asAsync()

    /** A `remote` [SmartCachesAsync] over [store] that starts in outage mode, with [listener] on its real thread. */
    @JvmStatic
    fun remoteDown(
        store: InMemoryL2Store,
        listener: SmartCacheListener,
    ): SmartCachesAsync {
        val runtime = CacheRuntime(logger = CapturingLogger(), listener = listener)
        return SmartCaches(runtime, store, "app", startDown = "TimeoutException").asAsync()
    }

    /** A `remote` [SmartCachesAsync] over [store] with [listener] on its real thread. */
    @JvmStatic
    fun remoteWith(
        store: InMemoryL2Store,
        listener: SmartCacheListener,
    ): SmartCachesAsync = SmartCaches(CacheRuntime(logger = CapturingLogger(), listener = listener), store, "app").asAsync()

    /**
     * A `remote` [SmartCachesAsync] over [store] whose operations, events and probe run on [scheduler], with [listener].
     * With [startDown] it starts in outage mode for that reason.
     */
    @JvmStatic
    fun remoteOn(
        scheduler: TestCoroutineScheduler,
        store: InMemoryL2Store,
        listener: SmartCacheListener,
        startDown: String?,
    ): SmartCachesAsync {
        val dispatcher = StandardTestDispatcher(scheduler)
        val runtime =
            CacheRuntime(
                ticker = Ticker { scheduler.currentTime * 1_000_000L },
                dispatcher = dispatcher,
                executor = Executor { it.run() },
                timerDispatcher = dispatcher,
                logger = CapturingLogger(),
                closeWait = Duration.ZERO,
                listener = listener,
                eventDispatcher = dispatcher,
                listenerWait = Duration.ZERO,
            )
        return DefaultSmartCachesAsync(SmartCaches(runtime, store, "app", startDown = startDown), dispatcher)
    }

    /** Counts [latch] down after each `DEL` that [store] applies. */
    @JvmStatic
    fun countDownOnDelete(
        store: InMemoryL2Store,
        latch: CountDownLatch,
    ) {
        store.afterOp = { op, _ -> if (op == L2Op.DELETE) latch.countDown() }
    }
}
