// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Cancelling a future cancels the wait of its caller, nothing else (PLAN §2, §3.1). */
final class JavaFacadeCancellationTest {
    private static final CacheOptions OPTIONS = CacheOptions.ttl(Duration.ofMinutes(10));
    private static final long GUARD_SECONDS = 10;

    @Test
    void cancellingAGetDoesNotCancelTheSharedLoad() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch joined = new CountDownLatch(1);
        CompletableFuture<String> stage = new CompletableFuture<>();
        try (SmartCachesAsync caches = JavaFixtures.local(joined)) {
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
            // get() returns before its coroutine runs: without this wait the load could end first and a second one start.
            assertTrue(joined.await(GUARD_SECONDS, TimeUnit.SECONDS), "the second get joined the load");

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
        CountDownLatch joined = new CountDownLatch(1);
        CompletableFuture<String> stage = new CompletableFuture<>();
        try (SmartCachesAsync caches = JavaFixtures.local(joined)) {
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
            assertTrue(joined.await(GUARD_SECONDS, TimeUnit.SECONDS), "the new get joined the load");
            stage.complete("value");
            assertEquals("value", joiner.get(GUARD_SECONDS, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
        }
    }

    /**
     * A cancelled write invalidates only after the change of the source: the coroutine keeps waiting for the stage of the
     * block. A get that runs meanwhile reads the old value and stores it; the invalidation that follows the change removes it.
     */
    private static void cancelledWriteInvalidatesAfterTheStageCompletes(boolean all) throws Exception {
        var store = JavaFixtures.newStore();
        CountDownLatch deleted = new CountDownLatch(1);
        JavaFixtures.countDownOnDelete(store, deleted);
        CountDownLatch entered = new CountDownLatch(1);
        CompletableFuture<String> pending = new CompletableFuture<>();
        AtomicReference<String> source = new AtomicReference<>("old");
        try (SmartCachesAsync caches = JavaFixtures.remote(store)) {
            SmartCacheAsync<String, String> cache =
                    caches.cache("c", String.class, String.class, k -> CompletableFuture.completedFuture(source.get()), OPTIONS);
            Supplier<CompletionStage<String>> block =
                    () -> {
                        entered.countDown();
                        return pending;
                    };

            CompletableFuture<String> write = all ? cache.writeAll(Arrays.asList("k"), block) : cache.write("k", block);
            assertTrue(entered.await(GUARD_SECONDS, TimeUnit.SECONDS));
            assertTrue(write.cancel(true));
            assertTrue(write.isCancelled(), "the caller sees the cancellation at once");

            // The change is not committed yet: a get reads the old value and stores it.
            assertEquals("old", cache.get("k").get(GUARD_SECONDS, TimeUnit.SECONDS));
            assertNotNull(store.peek("app:c:k"));
            assertEquals(1, deleted.getCount(), "nothing is invalidated while the stage of the block runs");

            source.set("new");
            pending.complete("saved");

            assertTrue(deleted.await(GUARD_SECONDS, TimeUnit.SECONDS), "the invalidation comes after the stage completed");
            assertEquals("new", cache.get("k").get(GUARD_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void cancellingAWriteInvalidatesAfterTheStageCompletes() throws Exception {
        cancelledWriteInvalidatesAfterTheStageCompletes(false);
    }

    @Test
    void cancellingAWriteAllInvalidatesAfterTheStageCompletes() throws Exception {
        cancelledWriteInvalidatesAfterTheStageCompletes(true);
    }
}
