// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import io.github.edgar2701.smartcache.OutageEndedEvent;
import io.github.edgar2701.smartcache.OutageStartedEvent;
import io.github.edgar2701.smartcache.RefusedChangesEvent;
import io.github.edgar2701.smartcache.SmartCacheListener;
import io.github.edgar2701.smartcache.SmartCaches;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import io.github.edgar2701.smartcache.ValkeyConfig;
import java.util.function.Consumer;

/** Passes what the cache reports to your metrics or alerts. */
public final class RefusedChangesListener implements SmartCacheListener {
    public interface RefusedChanges {
        void report(String cacheName, long refused, long untracked, int waiting);
    }

    private final RefusedChanges refusedChanges;
    private final Consumer<String> outageStarted;
    private final Runnable outageEnded;

    public RefusedChangesListener(RefusedChanges refusedChanges, Consumer<String> outageStarted, Runnable outageEnded) {
        this.refusedChanges = refusedChanges;
        this.outageStarted = outageStarted;
        this.outageEnded = outageEnded;
    }

    // Valkey refused to delete changed keys, so it may still hold their old values. `write` does not fail for this.
    @Override
    public void onRefusedChanges(RefusedChangesEvent event) {
        refusedChanges.report(event.getCacheName(), event.getRefused(), event.getUntracked(), event.getWaiting());
    }

    // Valkey does not answer.
    @Override
    public void onOutageStarted(OutageStartedEvent event) {
        outageStarted.accept(event.getReason());
    }

    @Override
    public void onOutageEnded(OutageEndedEvent event) {
        outageEnded.run();
    }

    public static SmartCachesAsync connect(RefusedChangesListener listener) {
        ValkeyConfig config = ValkeyConfig.host("valkey.internal").withPassword(System.getenv("VALKEY_PASSWORD"));
        return SmartCaches.tiered(config, "my-app", listener).asAsync();
    }
}
