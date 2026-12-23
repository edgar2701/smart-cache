// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * Functions declared before the call, with the types that Java code usually has: a `CompletableFuture` instead of a
 * `CompletionStage`, and a `key` function written for a supertype of the key. They only compile with wildcards.
 */
final class JavaDeclaredFunctionsTest {
    private static final CacheOptions OPTIONS = CacheOptions.ttl(Duration.ofMinutes(10));

    static final class User {
        final String name;

        User(String name) {
            this.name = name;
        }
    }

    private final AtomicInteger loads = new AtomicInteger();

    private final Function<Long, CompletableFuture<User>> source =
            id -> {
                loads.incrementAndGet();
                return CompletableFuture.completedFuture(new User("user" + id));
            };

    private final Function<Number, String> key = number -> "n" + number.longValue();

    private void runExample(SmartCacheAsync<Long, User> users) throws Exception {
        assertEquals("user1", users.get(1L).get().name);
        assertEquals("user1", users.get(1L).get().name);
        assertEquals(1, loads.get());

        Supplier<CompletableFuture<String>> block = () -> CompletableFuture.completedFuture("saved");
        CompletableFuture<String> written = users.write(1L, block);
        assertEquals("saved", written.get());
        users.get(1L).get();
        assertEquals(2, loads.get());

        CompletableFuture<String> all = users.writeAll(Arrays.asList(1L, 2L), block);
        assertEquals("saved", all.get());
        users.get(1L).get();
        assertEquals(3, loads.get());
    }

    @Test
    void anAlreadyDeclaredSourceAndBlockAreAccepted() throws Exception {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            runExample(caches.cache("users", Long.class, User.class, source, OPTIONS));
        }
    }

    @Test
    void anAlreadyDeclaredKeyFunctionOfASupertypeIsAccepted() throws Exception {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            runExample(caches.cache("users", Long.class, User.class, key, source, OPTIONS));
        }
    }
}
