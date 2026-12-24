// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** `CacheOptions` maps onto the options of Kotlin, which validates them (PLAN §2). */
final class JavaCacheOptionsTest {
    private static final Duration TEN_MINUTES = Duration.ofMinutes(10);

    private static SmartCacheAsync<String, String> create(SmartCachesAsync caches, String name, CacheOptions options) {
        return caches.cache(name, String.class, String.class, k -> CompletableFuture.completedFuture("v"), options);
    }

    @Test
    void eachWithReturnsANewInstanceAndLeavesTheOriginalAlone() {
        CacheOptions base = CacheOptions.ttl(TEN_MINUTES);
        CacheOptions derived = base.withLocalTtl(Duration.ofSeconds(30));
        assertNotSame(base, derived);
        assertNotSame(base, base.withOutageTtl(Duration.ofSeconds(5)));
        assertNotSame(base, base.withMaxEntries(5));
        assertNotSame(base, base.withLoadTimeout(Duration.ofSeconds(1)));
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            create(caches, "base", base); // fine: localTtl is not in `base`
            IllegalArgumentException rejected = assertThrows(IllegalArgumentException.class, () -> create(caches, "derived", derived));
            assertTrue(rejected.getMessage().contains("localTtl"), rejected.getMessage());
        }
    }

    @Test
    void validationIsTheOneOfTheKotlinBuilder() {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            assertThrows(IllegalArgumentException.class, () -> create(caches, "a", CacheOptions.ttl(Duration.ZERO)));
            assertThrows(IllegalArgumentException.class, () -> create(caches, "b", CacheOptions.ttl(TEN_MINUTES).withMaxEntries(0)));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> create(caches, "c", CacheOptions.ttl(TEN_MINUTES).withLoadTimeout(Duration.ofSeconds(-1))));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> create(caches, "d", CacheOptions.ttl(TEN_MINUTES).withOutageTtl(Duration.ofSeconds(1))));
        }
    }

    @Test
    void aTtlTooLongForKotlinIsInfiniteAndRejected() {
        try (SmartCachesAsync local = SmartCaches.local().asAsync();
                SmartCachesAsync remote = JavaFixtures.remote(JavaFixtures.newStore())) {
            for (Duration huge : new Duration[] {Duration.ofSeconds(Long.MAX_VALUE), Duration.ofMillis(Long.MAX_VALUE)}) {
                assertThrows(IllegalArgumentException.class, () -> create(local, "huge", CacheOptions.ttl(huge)));
                assertThrows(IllegalArgumentException.class, () -> create(remote, "huge", CacheOptions.ttl(huge)));
            }
        }
    }

    @Test
    void tieredAcceptsLocalTtlAndOutageTtlAndRemoteRejectsLocalTtl() {
        try (SmartCachesAsync tiered = JavaFixtures.tiered(JavaFixtures.newStore(), JavaFixtures.newHub());
                SmartCachesAsync remote = JavaFixtures.remote(JavaFixtures.newStore())) {
            create(tiered, "ok", CacheOptions.ttl(TEN_MINUTES).withLocalTtl(Duration.ofSeconds(30)).withOutageTtl(Duration.ofSeconds(5)));
            create(remote, "ok", CacheOptions.ttl(TEN_MINUTES).withOutageTtl(Duration.ofSeconds(5)));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> create(remote, "bad", CacheOptions.ttl(TEN_MINUTES).withLocalTtl(Duration.ofSeconds(30))));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> create(tiered, "bad", CacheOptions.ttl(TEN_MINUTES).withLocalTtl(Duration.ofMinutes(11))));
        }
    }

    @Test
    void maxEntriesIsApplied() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            SmartCacheAsync<String, String> cache =
                    caches.cache(
                            "c",
                            String.class,
                            String.class,
                            k -> {
                                loads.incrementAndGet();
                                return CompletableFuture.completedFuture("v");
                            },
                            CacheOptions.ttl(TEN_MINUTES).withMaxEntries(1_000));
            cache.get("a").get();
            cache.get("a").get();
            assertEquals(1, loads.get());
        }
    }

    @Test
    void anInvalidNameFailsWhenTheCacheIsCreated() {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            assertThrows(IllegalArgumentException.class, () -> create(caches, "bad name", CacheOptions.ttl(TEN_MINUTES)));
            create(caches, "dup", CacheOptions.ttl(TEN_MINUTES));
            assertThrows(IllegalArgumentException.class, () -> create(caches, "dup", CacheOptions.ttl(TEN_MINUTES)));
        }
    }
}
