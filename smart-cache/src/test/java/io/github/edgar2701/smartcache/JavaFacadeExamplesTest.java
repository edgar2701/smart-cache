// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.protobuf.Timestamp;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongFunction;
import org.junit.jupiter.api.Test;

/** The Java example of PLAN §2, in the three modes. */
final class JavaFacadeExamplesTest {
    /** A plain class: `local` keeps it in memory and does not encode anything. */
    static final class User {
        final long id;
        final String name;

        User(long id, String name) {
            this.id = id;
            this.name = name;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof User && ((User) other).id == id && ((User) other).name.equals(name);
        }

        @Override
        public int hashCode() {
            return Long.hashCode(id);
        }
    }

    /** The whole example: get, write, invalidate, put. */
    private static <V> void runExample(SmartCachesAsync caches, Class<V> type, LongFunction<V> make) throws Exception {
        AtomicInteger loads = new AtomicInteger();
        SmartCacheAsync<Long, V> users =
                caches.cache(
                        "users",
                        Long.class,
                        type,
                        id -> {
                            loads.incrementAndGet();
                            return CompletableFuture.completedFuture(make.apply(id));
                        },
                        CacheOptions.ttl(Duration.ofMinutes(10)));

        CompletableFuture<V> user = users.get(42L);
        assertEquals(make.apply(42L), user.get());
        assertEquals(make.apply(42L), users.get(42L).get());
        assertEquals(1, loads.get(), "the second get is served by the cache");

        CompletableFuture<String> saved = users.write(42L, () -> CompletableFuture.completedFuture("saved"));
        assertEquals("saved", saved.get());
        assertEquals(make.apply(42L), users.get(42L).get());
        assertEquals(2, loads.get(), "write invalidates: the next get loads again");

        assertNull(users.invalidate(42L).get());
        users.get(42L).get();
        assertEquals(3, loads.get(), "invalidate: the next get loads again");

        assertNull(users.put(42L, make.apply(7L)).get());
        assertEquals(make.apply(7L), users.get(42L).get());
        assertEquals(3, loads.get(), "put stores the value: no load");
    }

    private static Timestamp timestamp(long seconds) {
        return Timestamp.newBuilder().setSeconds(seconds).build();
    }

    @Test
    void localExample() throws Exception {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            runExample(caches, User.class, id -> new User(id, "name" + id));
        }
    }

    @Test
    void remoteExample() throws Exception {
        try (SmartCachesAsync caches = JavaFixtures.remote(JavaFixtures.newStore())) {
            runExample(caches, Timestamp.class, JavaFacadeExamplesTest::timestamp);
        }
    }

    @Test
    void tieredExample() throws Exception {
        try (SmartCachesAsync caches = JavaFixtures.tiered(JavaFixtures.newStore(), JavaFixtures.newHub())) {
            runExample(caches, Timestamp.class, JavaFacadeExamplesTest::timestamp);
        }
    }
}
