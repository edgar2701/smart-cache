// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.LoadTimeoutException;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCaches;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Every thread of an executor waits for the cache: a source on that executor cannot run, one of its own can. */
final class JavaBlockingCallerTest {
    private static final int THREADS = 4;

    private final ExecutorService callers = Executors.newFixedThreadPool(THREADS);
    private final ExecutorService sourceThreads = Executors.newFixedThreadPool(THREADS);

    @AfterEach
    void stop() {
        callers.shutdownNow();
        sourceThreads.shutdownNow();
    }

    /** One blocking call per thread of `callers`, all started once every thread is taken. */
    private List<CompletableFuture<String>> callFromEveryThread(SmartCacheAsync<Long, String> names) {
        CyclicBarrier allBusy = new CyclicBarrier(THREADS);
        List<CompletableFuture<String>> calls = new ArrayList<>();
        for (long id = 0; id < THREADS; id++) {
            long key = id;
            calls.add(CompletableFuture.supplyAsync(
                    () -> {
                        try {
                            allBusy.await(30, TimeUnit.SECONDS);
                        } catch (Exception failure) {
                            throw new IllegalStateException(failure);
                        }
                        return BlockingCaller.findName(names, key);
                    },
                    callers));
        }
        return calls;
    }

    @Test
    void aSourceOnTheThreadsThatBlockTimesOut() {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            SmartCacheAsync<Long, String> names = caches.cache(
                    "names",
                    Long.class,
                    String.class,
                    id -> CompletableFuture.supplyAsync(() -> "name" + id, callers),
                    CacheOptions.ttl(Duration.ofMinutes(10)).withLoadTimeout(Duration.ofSeconds(2)));

            int timedOut = 0;
            for (CompletableFuture<String> call : callFromEveryThread(names)) {
                Throwable failure = call.handle((name, error) -> error).join();
                while (failure instanceof CompletionException) {
                    failure = failure.getCause();
                }
                if (failure != null) {
                    assertInstanceOf(LoadTimeoutException.class, failure);
                    timedOut++;
                }
            }
            // No source can run until a load times out; the thread that frees may then serve the others.
            assertTrue(timedOut > 0, "no call timed out");
        }
    }

    @Test
    void theSourceOfTheExampleHasThreadsOfItsOwn() {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            SmartCacheAsync<Long, String> names = BlockingCaller.names(caches, id -> "name" + id, sourceThreads);

            List<CompletableFuture<String>> calls = callFromEveryThread(names);

            for (int id = 0; id < THREADS; id++) {
                assertEquals("name" + id, calls.get(id).join());
            }
        }
    }
}
