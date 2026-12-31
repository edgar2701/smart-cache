// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import io.github.edgar2701.smartcache.*;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.*;

public final class Application {
    // Pass these to your metrics or alerts. No keys come in them.
    public static final class Listener implements SmartCacheListener {
        @Override
        public void onRefusedChanges(RefusedChangesEvent e) {
            System.err.printf("%s: %d refused, %d untracked, %d waiting%n",
                    e.getCacheName(), e.getRefused(), e.getUntracked(), e.getWaiting());
        }

        @Override
        public void onOutageStarted(OutageStartedEvent event) {
            System.err.println("Valkey is down: " + event.getReason());
        }

        @Override
        public void onOutageEnded(OutageEndedEvent event) {
            System.err.println("Valkey is back");
        }
    }

    public static final class Names {
        private final SmartCacheAsync<Long, String> cache;
        private final Map<Long, String> rows;
        private final ExecutorService blocking;

        public Names(SmartCachesAsync caches, Map<Long, String> rows, ExecutorService blocking) {
            this.rows = rows;
            this.blocking = blocking;
            CacheOptions options = CacheOptions.ttl(Duration.ofMinutes(10)).withLocalTtl(Duration.ofSeconds(30))
                    .withLoadTimeout(Duration.ofSeconds(3)); // maximum time of one call to the source
            cache = caches.cache("names", Long.class, String.class,
                    id -> CompletableFuture.supplyAsync(() -> rows.get(id), blocking), options);
        }

        public CompletableFuture<String> find(long id) {
            return cache.get(id);
        }
        public CompletableFuture<Void> save(long id, String name) {
            return cache.write(id, () -> CompletableFuture.runAsync(() -> rows.put(id, name), blocking));
        }
    }

    public static void main(String[] args) {
        String url = Objects.requireNonNull(System.getenv("VALKEY_URL"), "Set VALKEY_URL=redis://localhost:6379");
        SmartCachesAsync caches = SmartCaches.tiered(ValkeyConfig.fromUrl(url), "my-app", new Listener()).asAsync();
        Runtime.getRuntime().addShutdownHook(new Thread(caches::close));
        ExecutorService blocking = Executors.newFixedThreadPool(4); // for the calls that block
        try {
            Names names = new Names(caches, new ConcurrentHashMap<>(Map.of(42L, "Alan")), blocking);
            System.out.println(names.find(42).join());
            names.save(42, "Ada").join();
            System.out.println(names.find(42).join());
        } finally {
            blocking.shutdown(); // its threads would keep the JVM running
        }
    }
}
