// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import io.github.edgar2701.smartcache.InvalidationFailedException;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public final class WriteKeepingResult {
    /** `save` writes to your source of truth and returns what was stored. It blocks, so it runs on `io`. */
    public static CompletableFuture<String> saveName(
            SmartCacheAsync<Long, String> names, long id, Supplier<String> save, Executor io) {
        AtomicReference<String> saved = new AtomicReference<>();
        return names.write(
                        id,
                        () -> CompletableFuture.runAsync(() -> saved.set(save.get()), io)
                                .thenApply(done -> saved.get()))
                .exceptionally(failure -> {
                    // The failure can come wrapped in a CompletionException.
                    Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
                    if (cause instanceof InvalidationFailedException) {
                        // The source is written: do not call save again. Valkey may keep the old value until ttl.
                        System.getLogger("app").log(System.Logger.Level.WARNING, cause.getMessage());
                        return saved.get();
                    }
                    throw new CompletionException(cause);
                });
    }
}
