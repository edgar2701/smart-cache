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
 * `CompletionStage`, functions written for a supertype of the key, a source that returns a subtype of the value and a
 * write whose result is kept as a supertype. They only compile with every wildcard of the facade.
 */
final class JavaDeclaredFunctionsTest {
    private static final CacheOptions OPTIONS = CacheOptions.ttl(Duration.ofMinutes(10));

    static class User {
        final String name;

        User(String name) {
            this.name = name;
        }
    }

    static final class Admin extends User {
        Admin(String name) {
            super(name);
        }
    }

    private final AtomicInteger loads = new AtomicInteger();

    private final Function<Number, CompletableFuture<Admin>> source =
            id -> {
                loads.incrementAndGet();
                return CompletableFuture.completedFuture(new Admin("user" + id));
            };

    private final Function<Number, String> key = number -> "n" + number.longValue();

    private void runExample(SmartCacheAsync<Long, User> users) throws Exception {
        assertEquals("user1", users.get(1L).get().name);
        assertEquals("user1", users.get(1L).get().name);
        assertEquals(1, loads.get());

        Supplier<CompletableFuture<String>> block = () -> CompletableFuture.completedFuture("saved");
        CompletableFuture<Object> written = users.write(1L, block);
        assertEquals("saved", written.get());
        users.get(1L).get();
        assertEquals(2, loads.get());

        CompletableFuture<Object> all = users.writeAll(Arrays.asList(1L, 2L), block);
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
