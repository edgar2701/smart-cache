// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What reaches the future when something fails: always the cause, never an invented `CancellationException`. */
final class JavaFacadeErrorsTest {
    private static final CacheOptions OPTIONS = CacheOptions.ttl(Duration.ofMinutes(10));

    private SmartCachesAsync caches;

    @BeforeEach
    void open() {
        caches = SmartCaches.local().asAsync();
    }

    @AfterEach
    void close() {
        caches.close();
    }

    /**
     * The failure that arrives is the one that was thrown. With assertions on, kotlinx.coroutines may hand it over as a
     * copy of the same class and message whose cause is the original (stack trace recovery), so this accepts both.
     */
    private static void assertSameFailure(Throwable expected, Throwable actual) {
        assertEquals(expected.getClass(), actual.getClass());
        assertEquals(expected.getMessage(), actual.getMessage());
        assertTrue(actual == expected || actual.getCause() == expected, "not the failure that was thrown: " + actual);
    }

    @Test
    void sourceFailureIsTheCauseOfCompletionExceptionAndExecutionException() {
        IOException failure = new IOException("boom");
        SmartCacheAsync<String, String> cache =
                caches.cache("c", String.class, String.class, k -> CompletableFuture.failedFuture(failure), OPTIONS);

        CompletionException joined = assertThrows(CompletionException.class, () -> cache.get("k").join());
        assertSameFailure(failure, joined.getCause());
        ExecutionException got = assertThrows(ExecutionException.class, () -> cache.get("k").get());
        assertSameFailure(failure, got.getCause());
    }

    @Test
    void sourceFailureOfADerivedStageIsUnwrappedFromItsCompletionException() {
        IOException failure = new IOException("boom");
        SmartCacheAsync<String, String> cache =
                caches.cache(
                        "c",
                        String.class,
                        String.class,
                        k -> CompletableFuture.completedFuture("x").thenApply(v -> { throw new CompletionException(failure); }),
                        OPTIONS);

        CompletionException joined = assertThrows(CompletionException.class, () -> cache.get("k").join());
        assertSameFailure(failure, joined.getCause());
    }

    @Test
    void sourceThatThrowsBeforeReturningTheStageIsTreatedTheSame() {
        IllegalStateException failure = new IllegalStateException("sync");
        SmartCacheAsync<String, String> cache =
                caches.cache("c", String.class, String.class, k -> { throw failure; }, OPTIONS);

        CompletionException joined = assertThrows(CompletionException.class, () -> cache.get("k").join());
        assertSameFailure(failure, joined.getCause());
        ExecutionException got = assertThrows(ExecutionException.class, () -> cache.get("k").get());
        assertSame(failure, got.getCause());
    }

    @Test
    void aCancelledSourceStageArrivesAsSmartCacheExceptionWithItsCancellationAsCause() {
        SmartCacheAsync<String, String> cache =
                caches.cache(
                        "c",
                        String.class,
                        String.class,
                        k -> {
                            CompletableFuture<String> stage = new CompletableFuture<>();
                            stage.cancel(true);
                            return stage;
                        },
                        OPTIONS);

        CompletionException joined = assertThrows(CompletionException.class, () -> cache.get("k").join());
        SmartCacheException wrapped = assertInstanceOf(SmartCacheException.class, joined.getCause());
        assertInstanceOf(java.util.concurrent.CancellationException.class, wrapped.getCause());
    }

    @Test
    void nullFromTheSourceCompletesWithNullAndIsNotCached() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        SmartCacheAsync<String, String> cache =
                caches.cache(
                        "c",
                        String.class,
                        String.class,
                        k -> {
                            calls.incrementAndGet();
                            return CompletableFuture.completedFuture(null);
                        },
                        OPTIONS);

        assertNull(cache.get("k").get());
        assertNull(cache.get("k").get());
        assertEquals(2, calls.get());
    }

    @Test
    void loadTimeoutArrivesAsLoadTimeoutException() {
        SmartCacheAsync<String, String> cache =
                caches.cache(
                        "c",
                        String.class,
                        String.class,
                        k -> new CompletableFuture<>(),
                        OPTIONS.withLoadTimeout(Duration.ofMillis(50)));

        CompletionException joined = assertThrows(CompletionException.class, () -> cache.get("k").join());
        assertInstanceOf(LoadTimeoutException.class, joined.getCause());
    }

    @Test
    void anInvalidKeyFailsTheFutureAndDoesNotRunTheBlock() {
        SmartCacheAsync<String, String> cache =
                caches.cache("c", String.class, String.class, k -> CompletableFuture.completedFuture("v"), OPTIONS);
        AtomicInteger blocks = new AtomicInteger();

        CompletionException joined =
                assertThrows(
                        CompletionException.class,
                        () -> cache.write("", () -> { blocks.incrementAndGet(); return CompletableFuture.completedFuture("x"); }).join());
        assertInstanceOf(IllegalArgumentException.class, joined.getCause());
        assertEquals(0, blocks.get());
    }

    @Test
    void writeErrorsArriveAsTheCauseAndTheKeyIsInvalidatedAnyway() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        SmartCacheAsync<String, String> cache =
                caches.cache(
                        "c",
                        String.class,
                        String.class,
                        k -> {
                            loads.incrementAndGet();
                            return CompletableFuture.completedFuture("v");
                        },
                        OPTIONS);
        cache.get("k").get();
        IOException failure = new IOException("write failed");

        CompletionException failedStage =
                assertThrows(CompletionException.class, () -> cache.write("k", () -> CompletableFuture.failedFuture(failure)).join());
        assertSameFailure(failure, failedStage.getCause());
        cache.get("k").get();
        assertEquals(2, loads.get(), "a failed write invalidates");

        IllegalStateException syncFailure = new IllegalStateException("sync");
        CompletionException thrown =
                assertThrows(CompletionException.class, () -> cache.write("k", () -> { throw syncFailure; }).join());
        assertSame(syncFailure, thrown.getCause());
        cache.get("k").get();
        assertEquals(3, loads.get(), "a block that throws invalidates too");
    }

    @Test
    void writeAllInvalidatesEveryKeyAndRejectsNoKeys() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        SmartCacheAsync<String, String> cache =
                caches.cache(
                        "c",
                        String.class,
                        String.class,
                        k -> {
                            loads.incrementAndGet();
                            return CompletableFuture.completedFuture("v");
                        },
                        OPTIONS);
        cache.get("a").get();
        cache.get("b").get();

        assertEquals("done", cache.writeAll(Arrays.asList("a", "b"), () -> CompletableFuture.completedFuture("done")).get());
        cache.get("a").get();
        cache.get("b").get();
        assertEquals(4, loads.get());

        CompletionException none =
                assertThrows(
                        CompletionException.class,
                        () -> cache.writeAll(java.util.Collections.<String>emptyList(), () -> CompletableFuture.completedFuture("x")).join());
        assertInstanceOf(IllegalArgumentException.class, none.getCause());
    }

    @Test
    void afterCloseTheCachesAndTheFacadeThrowIllegalStateException() {
        SmartCacheAsync<String, String> cache =
                caches.cache("c", String.class, String.class, k -> CompletableFuture.completedFuture("v"), OPTIONS);
        caches.close();
        caches.close();

        CompletionException joined = assertThrows(CompletionException.class, () -> cache.get("k").join());
        assertInstanceOf(IllegalStateException.class, joined.getCause());
        assertThrows(
                IllegalStateException.class,
                () -> caches.cache("d", String.class, String.class, k -> CompletableFuture.completedFuture("v"), OPTIONS));
    }

    @Test
    void smartCacheExceptionCanBeBuiltFromJavaWithOneArgument() {
        SmartCacheException one = new SmartCacheException("msg");
        assertEquals("msg", one.getMessage());
        assertNull(one.getCause());
        IOException cause = new IOException("c");
        assertSame(cause, new SmartCacheException("msg", cause).getCause());
        assertTrue(new LoadTimeoutException("t") instanceof SmartCacheException);
    }

    @Test
    void closingTheFacadeClosesTheUnderlyingSmartCaches() {
        SmartCaches underlying = SmartCaches.local();
        SmartCachesAsync facade = underlying.asAsync();
        facade.close();
        assertThrows(
                IllegalStateException.class,
                () ->
                        underlying
                                .asAsync()
                                .cache("x", String.class, String.class, k -> CompletableFuture.completedFuture("v"), OPTIONS));
    }
}
