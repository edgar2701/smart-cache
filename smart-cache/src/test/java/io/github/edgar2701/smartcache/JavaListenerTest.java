// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** A listener written in Java, and the factories with a listener as Java calls them. */
@Timeout(60)
final class JavaListenerTest {
    /** Implements one function: the others do nothing by default. */
    private static final class StartsOnly implements SmartCacheListener {
        final List<OutageStartedEvent> events = new CopyOnWriteArrayList<>();
        final CountDownLatch started = new CountDownLatch(1);

        @Override
        public void onOutageStarted(OutageStartedEvent event) {
            events.add(event);
            started.countDown();
        }
    }

    private static final class EndsOnly implements SmartCacheListener {
        final CountDownLatch ended = new CountDownLatch(1);

        @Override
        public void onOutageEnded(OutageEndedEvent event) {
            ended.countDown();
        }
    }

    private static final class RefusedOnly implements SmartCacheListener {
        final List<RefusedChangesEvent> events = new CopyOnWriteArrayList<>();
        final CountDownLatch refused = new CountDownLatch(1);

        @Override
        public void onRefusedChanges(RefusedChangesEvent event) {
            events.add(event);
            refused.countDown();
        }
    }

    @Test
    void aListenerWithOnlyTheRefusedChangesReceivesThem() throws Exception {
        RefusedOnly listener = new RefusedOnly();
        try (SmartCachesAsync caches = JavaFixtures.remoteWith(JavaFixtures.newStoreRefusingDeletes(), listener)) {
            SmartCacheAsync<String, String> texts = caches.cache(
                    "texts",
                    String.class,
                    String.class,
                    key -> CompletableFuture.completedFuture("loaded"),
                    CacheOptions.ttl(Duration.ofMinutes(1)));
            ExecutionException thrown =
                    assertThrows(ExecutionException.class, () -> texts.invalidate("k").get(30, TimeUnit.SECONDS));
            assertEquals(SmartCacheException.class, thrown.getCause().getClass());

            assertTrue(listener.refused.await(30, TimeUnit.SECONDS));
            RefusedChangesEvent event = listener.events.get(0);
            assertEquals("texts", event.getCacheName());
            assertEquals(1L, event.getRefused());
            assertEquals(0L, event.getDeleted());
            assertEquals(0L, event.getExpired());
            assertEquals(0L, event.getUntracked());
            assertEquals(1, event.getWaiting());
            assertEquals("RequestException", event.getReason());
        }
    }

    @Test
    void aListenerWithOnlyTheStartReceivesIt() throws Exception {
        StartsOnly listener = new StartsOnly();
        try (SmartCachesAsync caches = JavaFixtures.remoteDown(JavaFixtures.newStore(), listener)) {
            assertTrue(listener.started.await(30, TimeUnit.SECONDS));
            OutageStartedEvent event = listener.events.get(0);
            assertTrue(event.getAtStartup());
            assertEquals("TimeoutException", event.getReason());
        }
    }

    /** The probe runs after 5 s of real time, and the store answers it. */
    @Test
    void aListenerWithOnlyTheEndReceivesIt() throws Exception {
        EndsOnly listener = new EndsOnly();
        try (SmartCachesAsync caches = JavaFixtures.remoteDown(JavaFixtures.newStore(), listener)) {
            assertTrue(listener.ended.await(30, TimeUnit.SECONDS));
        }
    }

    @Test
    void remoteWithAListenerWorksThroughTheFacade() throws Exception {
        runWithNothingListening((config, listener) -> SmartCaches.remote(config, "app", listener));
    }

    @Test
    void tieredWithAListenerWorksThroughTheFacade() throws Exception {
        runWithNothingListening((config, listener) -> SmartCaches.tiered(config, "app", listener));
    }

    private static void runWithNothingListening(BiFunction<ValkeyConfig, SmartCacheListener, SmartCaches> open)
            throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = socket.getLocalPort();
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
        ValkeyConfig config = ValkeyConfig.host("127.0.0.1").withPort(port).withTls(false);
        StartsOnly listener = new StartsOnly();
        try (SmartCachesAsync caches = open.apply(config, listener).asAsync()) {
            assertTrue(listener.started.await(30, TimeUnit.SECONDS));
            assertTrue(listener.events.get(0).getAtStartup());
            SmartCacheAsync<String, String> texts = caches.cache(
                    "texts",
                    String.class,
                    String.class,
                    key -> CompletableFuture.completedFuture("loaded"),
                    CacheOptions.ttl(Duration.ofMinutes(1)));
            assertEquals("loaded", texts.get("k").get(30, TimeUnit.SECONDS));
        }
    }
}
