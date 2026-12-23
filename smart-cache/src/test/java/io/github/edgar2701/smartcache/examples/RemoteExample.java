// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCaches;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import io.github.edgar2701.smartcache.ValkeyConfig;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;

public final class RemoteExample {
    public static SmartCachesAsync connect() {
        ValkeyConfig config =
                new ValkeyConfig("valkey.internal", 6379, null, System.getenv("VALKEY_PASSWORD"));
        return SmartCaches.remote(config, "my-app").asAsync();
    }

    public static void run(SmartCachesAsync caches, LongFunction<String> find, LongConsumer delete, ExecutorService io) {
        SmartCacheAsync<Long, String> names =
                caches.cache(
                        "names",
                        Long.class,
                        String.class,
                        id -> CompletableFuture.supplyAsync(() -> find.apply(id), io),
                        CacheOptions.ttl(Duration.ofMinutes(10)).withOutageTtl(Duration.ofSeconds(30)));

        names.get(42L).join(); // Valkey, or the source of truth
        names.write(42L, () -> CompletableFuture.runAsync(() -> delete.accept(42L), io)).join();
        names.get(42L).join(); // loads again
    }
}
