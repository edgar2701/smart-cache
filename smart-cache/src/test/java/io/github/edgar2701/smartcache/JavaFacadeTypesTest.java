// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.protobuf.StringValue;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Which value and key types each mode accepts (PLAN §2, §2.1). */
final class JavaFacadeTypesTest {
    private static final CacheOptions OPTIONS = CacheOptions.ttl(Duration.ofMinutes(10));

    /** Not a String, not protoc, not @Serializable. */
    static final class Pojo {
        final String name;

        Pojo(String name) {
            this.name = name;
        }
    }

    /** A key type with no default conversion. */
    static final class Tenant {
        final String id;

        Tenant(String id) {
            this.id = id;
        }
    }

    @Test
    void aProtocClassWorksInRemote() throws Exception {
        var store = JavaFixtures.newStore();
        AtomicInteger loads = new AtomicInteger();
        try (SmartCachesAsync caches = JavaFixtures.remote(store)) {
            SmartCacheAsync<String, StringValue> cache =
                    caches.cache(
                            "values",
                            String.class,
                            StringValue.class,
                            k -> {
                                loads.incrementAndGet();
                                return CompletableFuture.completedFuture(StringValue.of("v-" + k));
                            },
                            OPTIONS);

            assertEquals(StringValue.of("v-a"), cache.get("a").get());
            assertEquals(StringValue.of("v-a"), cache.get("a").get());
            assertEquals(1, loads.get());
            assertNotNull(store.peek("app:values:a"), "the protobuf bytes are in L2");
            assertEquals(StringValue.of("v-a").toByteArray().length, store.peek("app:values:a").length);
        }
    }

    @Test
    void aPojoIsRejectedInRemoteAndTiered() {
        try (SmartCachesAsync remote = JavaFixtures.remote(JavaFixtures.newStore());
                SmartCachesAsync tiered = JavaFixtures.tiered(JavaFixtures.newStore(), JavaFixtures.newHub())) {
            for (SmartCachesAsync caches : new SmartCachesAsync[] {remote, tiered}) {
                IllegalArgumentException rejected =
                        assertThrows(
                                IllegalArgumentException.class,
                                () ->
                                        caches.cache(
                                                "pojos",
                                                String.class,
                                                Pojo.class,
                                                k -> CompletableFuture.completedFuture(new Pojo(k)),
                                                OPTIONS));
                assertTrue(rejected.getMessage().contains("protoc"), rejected.getMessage());
            }
        }
    }

    @Test
    void aPojoIsAcceptedInLocal() throws Exception {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            SmartCacheAsync<String, Pojo> cache =
                    caches.cache("pojos", String.class, Pojo.class, k -> CompletableFuture.completedFuture(new Pojo(k)), OPTIONS);
            assertEquals("a", cache.get("a").get().name);
        }
    }

    @Test
    void keyTypesWithoutDefaultNeedTheKeyFunction() throws Exception {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            caches.cache(
                                    "no-key",
                                    Tenant.class,
                                    String.class,
                                    t -> CompletableFuture.completedFuture(t.id),
                                    OPTIONS));

            SmartCacheAsync<Tenant, String> cache =
                    caches.cache(
                            "with-key",
                            Tenant.class,
                            String.class,
                            t -> t.id,
                            t -> CompletableFuture.completedFuture("v-" + t.id),
                            OPTIONS);
            assertEquals("v-x", cache.get(new Tenant("x")).get());
        }
    }

    @Test
    void integerAndUuidKeysUseToString() throws Exception {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            SmartCacheAsync<Integer, String> ints =
                    caches.cache("ints", Integer.class, String.class, k -> CompletableFuture.completedFuture("i" + k), OPTIONS);
            assertEquals("i7", ints.get(7).get());
            java.util.UUID id = java.util.UUID.randomUUID();
            SmartCacheAsync<java.util.UUID, String> uuids =
                    caches.cache("uuids", java.util.UUID.class, String.class, k -> CompletableFuture.completedFuture("u"), OPTIONS);
            assertEquals("u", uuids.get(id).get());
        }
    }
}
