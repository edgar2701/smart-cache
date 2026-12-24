// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.edgar2701.smartcache.JavaFixtures;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;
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
