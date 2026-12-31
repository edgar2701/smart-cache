# Blocking code and Java

Calling the cache from code that blocks, and what to know when you use it from Java.

Back to the [README](../README.md).

## Calling the cache from blocking code

If your code cannot suspend or chain futures, it has to wait with `runBlocking` or `join()`. **Do not wait on the threads that your source needs.** The waiting calls take them all, the source cannot run, and the loads fail with `LoadTimeoutException`. In a test with 100 `runBlocking` calls on `Dispatchers.IO` and a source on `Dispatchers.IO` too, 64 failed; the same happens from Java when the callers run on the executor of the source.

Give the source threads of its own: `Dispatchers.IO.limitedParallelism(n)` in Kotlin, or a separate executor in Java.

The Kotlin examples use `User` and `UserRepository`, which are in `Domain.kt` in [the complete tiered application](../README.md#a-complete-tiered-application).

<!-- example: BlockingCaller.kt -->
```kotlin
import io.github.edgar2701.smartcache.SmartCache
import io.github.edgar2701.smartcache.SmartCaches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes

// Threads for the source alone: callers that block can never take all of them.
private val sourceThreads = Dispatchers.IO.limitedParallelism(8)

fun usersForBlockingCallers(
    caches: SmartCaches,
    repository: UserRepository,
): SmartCache<Long, User> =
    caches.cache<Long, User>(
        "users",
        source = { id -> withContext(sourceThreads) { repository.find(id) } },
    ) {
        ttl = 10.minutes
    }

/** For code that cannot suspend. Call it from your own threads or `Dispatchers.IO`, never from `Dispatchers.Default`. */
fun findUser(
    users: SmartCache<Long, User>,
    id: Long,
): User? = runBlocking { users.get(id) }
```

<!-- example: BlockingCaller.java -->
```java
import io.github.edgar2701.smartcache.CacheOptions;
import io.github.edgar2701.smartcache.SmartCacheAsync;
import io.github.edgar2701.smartcache.SmartCachesAsync;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.LongFunction;

public final class BlockingCaller {
    /** `sourceThreads` is for the source alone: never an executor whose threads wait for the cache. */
    public static SmartCacheAsync<Long, String> names(
            SmartCachesAsync caches, LongFunction<String> find, Executor sourceThreads) {
        return caches.cache(
                "names",
                Long.class,
                String.class,
                id -> CompletableFuture.supplyAsync(() -> find.apply(id), sourceThreads),
                CacheOptions.ttl(Duration.ofMinutes(10)));
    }

    /** Blocks the calling thread, which must not be one of `sourceThreads`. */
    public static String findName(SmartCacheAsync<Long, String> names, long id) {
        return names.get(id).join();
    }
}
```

**Never wait on the threads of `Dispatchers.Default`.** Loads start on them: if all of them are blocked, no load starts, `loadTimeout` does not count yet (it times the source only) and the calls hang for good.

## Things to know from Java

- The source and the block of `write` or `writeAll` are called on threads of the library (`Dispatchers.Default`). **They must not block**: hand blocking work to your own executor and return its stage, as above.
- Errors reach the future as the cause of the `CompletionException` (`join`) or `ExecutionException` (`get`). With assertions enabled (`-ea`) that cause can be a copy of the exception, of the same class, whose own cause is the original: compare by type, or walk the causes.
- Cancelling the future of `write` or `writeAll` cancels it at once for you. If the operation had not started, your block is never called and nothing changes. Otherwise the invalidation happens when **your** stage completes. If that stage never completes, the keys are never invalidated. Calling `close()` while a stage is pending may mean the `DEL` is never sent: Valkey then keeps the old value until `ttl`. `close()` waits (at most 5 s) only for orders already given.
- Cancelling the future of `get` does not cancel the load that other callers share.
- Cancelling the future of `invalidate` or `put`, even right after you got it, does not stop the operation: it still runs, and you no longer learn whether it failed. It may be applied after operations on the same key that you ask for later: a cancelled `put` can land after a later `invalidate`. Calling `close()` before it has run can leave the change unsent.
- `Class` tokens carry no type arguments, so generic values such as `List<User>` are available from Kotlin only.
