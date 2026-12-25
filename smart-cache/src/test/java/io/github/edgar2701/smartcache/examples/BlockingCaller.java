// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.LongFunction;

public final class BlockingCaller {
    /** `sourceThreads` is for the source alone: never an executor whose threads wait for the cache. */
    public static SmartCacheAsync<Long, String> names(
            SmartCachesAsync caches, LongFunction<String> find, Executor sourceThreads) {
        return caches.cache(
                "names",
                Long.class,
                String.class,
                id -> CompletableFuture.supplyAsync(() -> find.apply(id), sourceThreads),
                CacheOptions.ttl(Duration.ofMinutes(10)));
    }

    /** Blocks the calling thread, which must not be one of `sourceThreads`. */
    public static String findName(SmartCacheAsync<Long, String> names, long id) {
        return names.get(id).join();
    }
}
