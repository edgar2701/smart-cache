// SPDX-License-Identifier: Apache-2.0
package consumer;

import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCaches;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import io.github.edgar2701.smartcache.ValkeyConfig;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class JavaConsumer {
    /** The source of truth: one name, and how many times it was read. */
    private static final class Database {
        final AtomicReference<String> name = new AtomicReference<>("Ada");
        final AtomicInteger reads = new AtomicInteger();
    }

    private static SmartCacheAsync<Long, String> names(SmartCachesAsync caches, Database database) {
        return caches.cache(
                "names",
                Long.class,
                String.class,
                id -> {
                    database.reads.incrementAndGet();
                    return CompletableFuture.completedFuture(database.name.get());
                },
                // Long: what an instance drops before this time, it drops because it was told to.
                CacheOptions.ttl(Duration.ofMinutes(10)));
    }

    private static void expect(boolean condition, String what) {
        if (!condition) {
            throw new IllegalStateException("Java: " + what);
        }
    }

    private static void rename(SmartCacheAsync<Long, String> names, long id, Database database) {
        names.write(id, () -> CompletableFuture.runAsync(() -> database.name.set("Grace"))).join();
    }

    private static void oneInstance(String mode, SmartCachesAsync caches) {
        Database database = new Database();
        SmartCacheAsync<Long, String> names = names(caches, database);
        expect("Ada".equals(names.get(1L).join()), mode + ": first read");
        expect("Ada".equals(names.get(1L).join()) && database.reads.get() == 1, mode + ": the second read is cached");
        rename(names, 1L, database);
        expect("Grace".equals(names.get(1L).join()) && database.reads.get() == 2, mode + ": write invalidates");
    }

    private static void twoInstances(String mode, SmartCachesAsync first, SmartCachesAsync second)
            throws InterruptedException {
        Database database = new Database();
        SmartCacheAsync<Long, String> a = names(first, database);
        SmartCacheAsync<Long, String> b = names(second, database);
        a.get(2L).join();
        expect("Ada".equals(b.get(2L).join()) && database.reads.get() == 1, mode + ": the other reads from Valkey");
        rename(a, 2L, database);
        // The notice of tiered takes a moment.
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!"Grace".equals(b.get(2L).join())) {
            expect(System.nanoTime() < deadline, mode + ": the other instance never saw the write");
            Thread.sleep(20);
        }
    }

    public static void main(String[] args) throws InterruptedException {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            oneInstance("local", caches);
        }

        ValkeyConfig config =
                ValkeyConfig.host("127.0.0.1")
                        .withPort(Integer.parseInt(System.getenv("VALKEY_PORT")))
                        .withTls(false);

        String remotePrefix = "consumer-java-remote-" + UUID.randomUUID();
        try (SmartCachesAsync first = SmartCaches.remote(config, remotePrefix).asAsync();
                SmartCachesAsync second = SmartCaches.remote(config, remotePrefix).asAsync()) {
            twoInstances("remote", first, second);
        }
        try (SmartCachesAsync caches = SmartCaches.remote(config, remotePrefix + "-one").asAsync()) {
            oneInstance("remote", caches);
        }

        String tieredPrefix = "consumer-java-tiered-" + UUID.randomUUID();
        try (SmartCachesAsync first = SmartCaches.tiered(config, tieredPrefix).asAsync();
                SmartCachesAsync second = SmartCaches.tiered(config, tieredPrefix).asAsync()) {
            twoInstances("tiered", first, second);
        }
        try (SmartCachesAsync caches = SmartCaches.tiered(config, tieredPrefix + "-one").asAsync()) {
            oneInstance("tiered", caches);
        }
        System.out.println("Java consumer: local, remote and tiered OK");
    }
}
