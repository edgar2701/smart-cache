// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal;

import glide.api.GlideClusterClient;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A cluster client that opens nothing and counts its {@link #close()}. It is Java because Kotlin cannot name GLIDE's
 * protected builder in the call to the constructor of the parent.
 */
public final class FakeGlideClient extends GlideClusterClient {
    private final AtomicInteger closes = new AtomicInteger();

    public FakeGlideClient() {
        super(new ClientBuilder(null, null, null, Optional.empty()) {});
    }

    public int closes() {
        return closes.get();
    }

    @Override
    public void close() {
        closes.incrementAndGet();
    }
}
