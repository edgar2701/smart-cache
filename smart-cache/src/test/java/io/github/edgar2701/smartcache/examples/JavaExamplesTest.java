// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.JavaFixtures;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;
import java.util.stream.Collectors;
import kotlinx.coroutines.test.TestCoroutineScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Runs the Java examples of the README. `remote` and `tiered` run over an in-memory L2 and bus; their `connect` methods
 * need a Valkey and are only compiled.
 */
final class JavaExamplesTest {
    private final AtomicInteger finds = new AtomicInteger();
    private final AtomicInteger deletes = new AtomicInteger();
    private final LongFunction<String> find =
            id -> {
                finds.incrementAndGet();
                return "name" + id;
            };
    private final LongConsumer delete = id -> deletes.incrementAndGet();
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    @AfterEach
    void stop() {
        io.shutdown();
    }

    private void verify() {
        assertEquals(2, finds.get(), "the first get and the one after write");
        assertEquals(1, deletes.get());
    }

    @Test
    void theListenerPassesARefusedDeletionToTheApplication() {
        List<String> calls = new ArrayList<>();
        TestCoroutineScheduler scheduler = new TestCoroutineScheduler();
        try (SmartCachesAsync caches = JavaFixtures.remoteOn(
                scheduler, JavaFixtures.newStoreRefusingDeletes(), listener(calls), null)) {
            SmartCacheAsync<Long, String> names = names(caches, "names");

            CompletableFuture<String> written = names.write(42L, () -> CompletableFuture.completedFuture("saved"));
            scheduler.runCurrent();

            assertEquals("saved", written.join());
            assertEquals(List.of("refused names 1 0 1"), calls);
        }
    }

    @Test
    void theListenerPassesAnOutageToTheApplication() {
        List<String> calls = new ArrayList<>();
        TestCoroutineScheduler scheduler = new TestCoroutineScheduler();
        try (SmartCachesAsync caches = JavaFixtures.remoteOn(
                scheduler, JavaFixtures.newStore(), listener(calls), "TimeoutException")) {
            scheduler.runCurrent();
            assertEquals(List.of("outage TimeoutException"), calls);

            scheduler.advanceTimeBy(5_000);
            scheduler.runCurrent();

            assertEquals(List.of("outage TimeoutException", "outage over"), calls);
        }
    }

    @Test
    void aWriteInsideTheBlockThatValkeyRefusesDoesNotCutTheBlock() {
        TestCoroutineScheduler scheduler = new TestCoroutineScheduler();
        try (SmartCachesAsync caches = JavaFixtures.remoteOn(
                scheduler, JavaFixtures.newStoreRefusingDeletes(), listener(new ArrayList<>()), null)) {
            SmartCacheAsync<Long, String> names = names(caches, "names");
            SmartCacheAsync<Long, String> others = names(caches, "others");

            CompletableFuture<String> outer = names.write(
                    42L,
                    () -> others.write(1L, () -> CompletableFuture.completedFuture("inner"))
                            .thenApply(inner -> inner + " and outer"));
            scheduler.runCurrent();

            assertEquals("inner and outer", outer.getNow(null));
        }
    }

    private static RefusedChangesListener listener(List<String> calls) {
        return new RefusedChangesListener(
                (cache, refused, untracked, waiting) ->
                        calls.add("refused " + cache + " " + refused + " " + untracked + " " + waiting),
                reason -> calls.add("outage " + reason),
                () -> calls.add("outage over"));
    }

    private static SmartCacheAsync<Long, String> names(SmartCachesAsync caches, String name) {
        return caches.cache(
                name, Long.class, String.class, id -> CompletableFuture.completedFuture("name"),
                CacheOptions.ttl(Duration.ofMinutes(10)));
    }

    @Test
    void local() {
        LocalExample.run(find, delete, io);
        verify();
    }

    @Test
    void remote() {
        try (SmartCachesAsync caches = JavaFixtures.remote(JavaFixtures.newStore())) {
            RemoteExample.run(caches, find, delete, io);
        }
        verify();
    }

    @Test
    void tiered() {
        try (SmartCachesAsync caches = JavaFixtures.tiered(JavaFixtures.newStore(), JavaFixtures.newHub())) {
            TieredExample.run(caches, find, delete, io);
        }
        verify();
    }

    @Test
    void theApplicationReadsTheNewValueAfterSaveAndAsksTheSourceOnlyWhenItMust() {
        Map<Long, String> rows = new ConcurrentHashMap<>(Map.of(42L, "Alan")) {
            @Override
            public String get(Object id) {
                finds.incrementAndGet();
                return super.get(id);
            }
        };
        try (SmartCachesAsync caches = JavaFixtures.tiered(JavaFixtures.newStore(), JavaFixtures.newHub())) {
            Application.Names names = new Application.Names(caches, rows, io);

            assertEquals("Alan", names.find(42L).join());
            assertEquals("Alan", names.find(42L).join());
            assertEquals(1, finds.get());

            names.save(42L, "Ada").join();

            assertEquals("Ada", names.find(42L).join());
            assertEquals(null, names.find(7L).join());
            assertEquals(3, finds.get());
        }
    }

    @Test
    void theListenerOfTheApplicationPrintsTheThreeEventsWithoutKeys() {
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        PrintStream original = System.err;
        System.setErr(new PrintStream(printed, true));
        try {
            TestCoroutineScheduler scheduler = new TestCoroutineScheduler();
            try (SmartCachesAsync caches = JavaFixtures.remoteOn(
                    scheduler, JavaFixtures.newStoreRefusingDeletes(), new Application.Listener(), "TimeoutException")) {
                SmartCacheAsync<String, String> names = caches.cache(
                        "names", String.class, String.class, id -> CompletableFuture.completedFuture("name"),
                        CacheOptions.ttl(Duration.ofMinutes(10)));
                scheduler.runCurrent();
                scheduler.advanceTimeBy(5_000);
                scheduler.runCurrent();
                names.write("secret-key", () -> CompletableFuture.completedFuture("saved"));
                scheduler.runCurrent();
            }
        } finally {
            System.setErr(original);
        }
        assertEquals(
                List.of("Valkey is down: TimeoutException", "Valkey is back", "names: 1 refused, 0 untracked, 1 waiting"),
                printed.toString().lines().collect(Collectors.toList()));
        assertFalse(printed.toString().contains("secret-key"));
    }
}
