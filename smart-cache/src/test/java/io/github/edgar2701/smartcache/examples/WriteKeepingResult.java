// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.examples;

import io.github.edgar2701.smartcache.InvalidationFailedException;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

public final class WriteKeepingResult {
    /** `save` writes to your source of truth and returns what was stored. It blocks, so it runs on `io`. */
    public static CompletableFuture<String> saveName(
            SmartCacheAsync<Long, String> names, long id, Supplier<String> save, Executor io) {
        AtomicReference<String> saved = new AtomicReference<>();
        AtomicBoolean completed = new AtomicBoolean();
        return names.write(
                        id,
                        () -> CompletableFuture.runAsync(
                                        () -> {
                                            saved.set(save.get());
                                            completed.set(true);
                                        },
                                        io)
                                .thenApply(done -> saved.get()))
                .exceptionally(failure -> {
                    // The failure can come wrapped in a CompletionException.
                    Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
                    // A write made inside save can throw it too, and cuts the block short: nothing to keep then.
                    if (cause instanceof InvalidationFailedException && completed.get()) {
                        // The source is written: do not call save again. Valkey may keep the old value until ttl.
                        System.getLogger("app").log(System.Logger.Level.WARNING, "Saved, but not invalidated", cause);
                        return saved.get();
                    }
                    throw new CompletionException(cause);
                });
    }
}
