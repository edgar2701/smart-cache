# One complete example per mode

Complete examples of each mode.

The Kotlin examples use `User` and `UserRepository`, which are in `Domain.kt` in [the complete tiered application](../README.md#a-complete-tiered-application).

Back to the [README](../README.md).

## `local`

A cache in memory, no Valkey needed:

<!-- example: LocalExample.kt -->
```kotlin
import io.github.edgar2701.smartcache.SmartCaches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes

suspend fun localExample(repository: UserRepository) {
    SmartCaches.local().use { caches ->
        val users =
            caches.cache<Long, User>(
                "users",
                // Loads run on Dispatchers.Default: move blocking calls to Dispatchers.IO.
                source = { id -> withContext(Dispatchers.IO) { repository.find(id) } },
            ) {
                ttl = 10.minutes
                maxEntries = 1_000
            }

        users.get(42) // memory, or the source of truth
        users.write(42) { withContext(Dispatchers.IO) { repository.save(User(42, "Ada")) } }
        users.get(42) // loads again: write invalidated the key
        users.invalidate(42) // the data changed by some other way
        users.put(42, User(42, "Grace")) // you already hold the new value; the source is not written
    }
}
```

The same from Java. `asAsync()` gives the same caches with `CompletableFuture`. These examples cache a `String`.

<!-- example: LocalExample.java -->
```java
import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCaches;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;

public final class LocalExample {
    /** `find` and `delete` block, so they run on your executor, not on the threads of the library. */
    public static void run(LongFunction<String> find, LongConsumer delete, ExecutorService io) {
        try (SmartCachesAsync caches = SmartCaches.local().asAsync()) {
            SmartCacheAsync<Long, String> names =
                    caches.cache(
                            "names",
                            Long.class,
                            String.class,
                            id -> CompletableFuture.supplyAsync(() -> find.apply(id), io),
                            CacheOptions.ttl(Duration.ofMinutes(10)));

            names.get(42L).join(); // memory, or the source of truth
            names.write(42L, () -> CompletableFuture.runAsync(() -> delete.accept(42L), io)).join();
            names.get(42L).join(); // loads again: write invalidated the key
            names.invalidate(42L).join();
            names.put(42L, "Grace").join(); // the source is not written
        }
    }
}
```

## `remote`

<!-- example: RemoteExample.kt -->
```kotlin
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

fun connectRemote(): SmartCaches =
    SmartCaches.remote(
        ValkeyConfig.host("valkey.internal").withPassword(System.getenv("VALKEY_PASSWORD")),
        prefix = "my-app",
    )

suspend fun remoteExample(
    caches: SmartCaches,
    repository: UserRepository,
) {
    val users =
        caches.cache<Long, User>(
            "users",
            source = { id -> withContext(Dispatchers.IO) { repository.find(id) } },
        ) {
            ttl = 10.minutes
            // Optional: keep values in memory for this long, only while Valkey does not answer,
            // and for a key whose change Valkey refused.
            outageTtl = 30.seconds
        }

    users.get(42) // Valkey, or the source of truth
    users.write(42) { withContext(Dispatchers.IO) { repository.save(User(42, "Ada")) } }
    users.get(42) // every instance with this prefix now loads the new value
}
```

<!-- example: RemoteExample.java -->
```java
import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCaches;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import io.github.edgar2701.smartcache.ValkeyConfig;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;

public final class RemoteExample {
    public static SmartCachesAsync connect() {
        ValkeyConfig config = ValkeyConfig.host("valkey.internal").withPassword(System.getenv("VALKEY_PASSWORD"));
        return SmartCaches.remote(config, "my-app").asAsync();
    }

    public static void run(SmartCachesAsync caches, LongFunction<String> find, LongConsumer delete, ExecutorService io) {
        SmartCacheAsync<Long, String> names =
                caches.cache(
                        "names",
                        Long.class,
                        String.class,
                        id -> CompletableFuture.supplyAsync(() -> find.apply(id), io),
                        CacheOptions.ttl(Duration.ofMinutes(10)).withOutageTtl(Duration.ofSeconds(30)));

        names.get(42L).join(); // Valkey, or the source of truth
        names.write(42L, () -> CompletableFuture.runAsync(() -> delete.accept(42L), io)).join();
        names.get(42L).join(); // loads again
    }
}
```

## `tiered`

<!-- example: TieredExample.kt -->
```kotlin
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

fun connectTiered(): SmartCaches =
    SmartCaches.tiered(
        ValkeyConfig.host("valkey.internal").withPassword(System.getenv("VALKEY_PASSWORD")),
        prefix = "my-app",
    )

suspend fun tieredExample(
    caches: SmartCaches,
    repository: UserRepository,
) {
    val users =
        caches.cache<Long, User>(
            "users",
            source = { id -> withContext(Dispatchers.IO) { repository.find(id) } },
        ) {
            ttl = 10.minutes // lifetime in Valkey
            localTtl = 30.seconds // lifetime in memory
        }

    users.get(42) // memory, then Valkey, then the source of truth
    users.write(42) { withContext(Dispatchers.IO) { repository.save(User(42, "Ada")) } }
    users.get(42) // the other instances were told to drop their copy too
}
```

<!-- example: TieredExample.java -->
```java
import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCaches;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import io.github.edgar2701.smartcache.ValkeyConfig;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.LongConsumer;
import java.util.function.LongFunction;

public final class TieredExample {
    public static SmartCachesAsync connect() {
        ValkeyConfig config = ValkeyConfig.host("valkey.internal").withPassword(System.getenv("VALKEY_PASSWORD"));
        return SmartCaches.tiered(config, "my-app").asAsync();
    }

    public static void run(SmartCachesAsync caches, LongFunction<String> find, LongConsumer delete, ExecutorService io) {
        SmartCacheAsync<Long, String> names =
                caches.cache(
                        "names",
                        Long.class,
                        String.class,
                        id -> CompletableFuture.supplyAsync(() -> find.apply(id), io),
                        CacheOptions.ttl(Duration.ofMinutes(10)).withLocalTtl(Duration.ofSeconds(30)));

        names.get(42L).join(); // memory, then Valkey, then the source of truth
        names.write(42L, () -> CompletableFuture.runAsync(() -> delete.accept(42L), io)).join();
        names.get(42L).join(); // the other instances were told to drop their copy too
    }
}
```
