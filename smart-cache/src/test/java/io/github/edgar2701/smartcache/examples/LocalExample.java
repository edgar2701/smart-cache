// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCaches;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;

public final class LocalExample {
    /** `find` and `delete` block, so they run on your executor, not on the threads of the library. */
    public static void run(LongFunction<String> find, LongConsumer delete, ExecutorService io) {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            SmartCacheAsync<Long, String> names =
                    caches.cache(
                            "names",
                            Long.class,
                            String.class,
                            id -> CompletableFuture.supplyAsync(() -> find.apply(id), io),
                            CacheOptions.ttl(Duration.ofMinutes(10)));

            names.get(42L).join(); // memory, or the source of truth
            names.write(42L, () -> CompletableFuture.runAsync(() -> delete.accept(42L), io)).join();
            names.get(42L).join(); // loads again: write invalidated the key
            names.invalidate(42L).join();
            names.put(42L, "Grace").join(); // the source is not written
        }
    }
}
