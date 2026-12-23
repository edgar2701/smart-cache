// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Cancelling a future cancels the wait of its caller, nothing else (PLAN §2, §3.1). */
final class JavaFacadeCancellationTest {
    private static final CacheOptions OPTIONS = CacheOptions.ttl(Duration.ofMinutes(10));
    private static final long GUARD_SECONDS = 10;

    @Test
    void cancellingAGetDoesNotCancelTheSharedLoad() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<String> stage = new CompletableFuture<>();
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            SmartCacheAsync<String, String> cache =
                    caches.cache(
                            "c",
                            String.class,
                            String.class,
                            k -> {
                                calls.incrementAndGet();
                                started.countDown();
                                return stage;
                            },
                            OPTIONS);

            CompletableFuture<String> first = cache.get("k");
            assertTrue(started.await(GUARD_SECONDS, TimeUnit.SECONDS));
            CompletableFuture<String> second = cache.get("k");

            assertTrue(first.cancel(true));
            assertTrue(first.isCancelled());
            assertFalse(stage.isDone(), "the stage of the source is not touched");
            assertFalse(second.isDone());

            stage.complete("value");
            assertEquals("value", second.get(GUARD_SECONDS, TimeUnit.SECONDS));
            assertEquals(1, calls.get(), "one load for both callers");
            assertEquals("value", cache.get("k").get(GUARD_SECONDS, TimeUnit.SECONDS));
            assertEquals(1, calls.get(), "the load was stored");
        }
    }

    @Test
    void cancellingTheOnlyGetKeepsTheLoadAndItsValueIsStored() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CompletableFuture<String> stage = new CompletableFuture<>();
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            SmartCacheAsync<String, String> cache =
                    caches.cache(
                            "c",
                            String.class,
                            String.class,
                            k -> {
                                calls.incrementAndGet();
                                started.countDown();
                                return stage;
                            },
                            OPTIONS);

            CompletableFuture<String> only = cache.get("k");
            assertTrue(started.await(GUARD_SECONDS, TimeUnit.SECONDS));
            assertTrue(only.cancel(true));

            // A new get joins the load that is still running: it would start a second one if the first had been cancelled.
            CompletableFuture<String> joiner = cache.get("k");
            stage.complete("value");
            assertEquals("value", joiner.get(GUARD_SECONDS, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
        }
    }

    @Test
    void cancellingAWriteInvalidatesAnyway() throws Exception {
        var store = JavaFixtures.newStore();
        CountDownLatch deleted = new CountDownLatch(1);
        JavaFixtures.countDownOnDelete(store, deleted);
        CountDownLatch entered = new CountDownLatch(1);
        CompletableFuture<String> pending = new CompletableFuture<>();
        try (SmartCachesAsync caches = JavaFixtures.remote(store)) {
            SmartCacheAsync<String, String> cache =
                    caches.cache("c", String.class, String.class, k -> CompletableFuture.completedFuture("v"), OPTIONS);
            assertEquals("v", cache.get("k").get(GUARD_SECONDS, TimeUnit.SECONDS));
            assertNotNull(store.peek("app:c:k"), "the value is in L2");

            CompletableFuture<String> write =
                    cache.write(
                            "k",
                            () -> {
                                entered.countDown();
                                return pending;
                            });
            assertTrue(entered.await(GUARD_SECONDS, TimeUnit.SECONDS));
            assertTrue(write.cancel(true));

            assertTrue(deleted.await(GUARD_SECONDS, TimeUnit.SECONDS), "the cancelled write still invalidated");
            assertNull(store.peek("app:c:k"));
            assertFalse(pending.isDone(), "the stage of the block is not touched");
        }
    }
}
