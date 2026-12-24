// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.github.edgar2701.smartcache.AppLog;
import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.InvalidationFailedException;
import io.github.edgar2701.smartcache.JavaFixtures;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;
import java.util.logging.LogRecord;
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

    private static Throwable rootCause(Throwable failure) {
        Throwable cause = failure;
        while (cause instanceof CompletionException) {
            cause = cause.getCause();
        }
        return cause;
    }

    private void verify() {
        assertEquals(2, finds.get(), "the first get and the one after write");
        assertEquals(1, deletes.get());
    }

    @Test
    void writeKeepsTheResultOfTheBlockWhenValkeyRefusesTheDelete() {
        AtomicInteger saves = new AtomicInteger();
        try (SmartCachesAsync caches = JavaFixtures.remote(JavaFixtures.newStoreRefusingDeletes())) {
            SmartCacheAsync<Long, String> names = caches.cache(
                    "names",
                    Long.class,
                    String.class,
                    id -> CompletableFuture.completedFuture("name"),
                    CacheOptions.ttl(Duration.ofMinutes(10)));

            List<LogRecord> logged = AppLog.during(() -> assertEquals(
                    "Ada1",
                    WriteKeepingResult.saveName(names, 42, () -> "Ada" + saves.incrementAndGet(), io).join()));

            // The stack trace and the cause are what tell why Valkey refused: the message alone does not.
            assertEquals(1, logged.size());
            assertInstanceOf(InvalidationFailedException.class, logged.get(0).getThrown());
            assertEquals(1, saves.get());
            CompletableFuture<String> failed = WriteKeepingResult.saveName(
                    names,
                    42,
                    () -> {
                        throw new IllegalStateException("the source failed");
                    },
                    io);
            CompletionException sourceFailure = assertThrows(CompletionException.class, failed::join);
            assertEquals("the source failed", rootCause(sourceFailure).getMessage());
            assertInstanceOf(IllegalStateException.class, rootCause(sourceFailure));
        }
    }

    /** The exception of a `write` inside the block says nothing of the block: it was cut short. */
    @Test
    void writeInsideTheBlockThatValkeyRefusesIsNotTakenForACompletedBlock() {
        try (SmartCachesAsync caches = JavaFixtures.remote(JavaFixtures.newStoreRefusingDeletes())) {
            SmartCacheAsync<Long, String> names = caches.cache(
                    "names", Long.class, String.class, id -> CompletableFuture.completedFuture("name"),
                    CacheOptions.ttl(Duration.ofMinutes(10)));
            SmartCacheAsync<Long, String> others = caches.cache(
                    "others", Long.class, String.class, id -> CompletableFuture.completedFuture("name"),
                    CacheOptions.ttl(Duration.ofMinutes(10)));

            CompletableFuture<String> outer = WriteKeepingResult.saveName(
                    names,
                    42,
                    () -> {
                        others.write(1L, () -> CompletableFuture.completedFuture("saved")).join();
                        return "Ada";
                    },
                    io);

            CompletionException failure = assertThrows(CompletionException.class, outer::join);
            assertInstanceOf(InvalidationFailedException.class, rootCause(failure));
        }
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
}
