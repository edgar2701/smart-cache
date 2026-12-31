# When Valkey fails or refuses a change

What happens when Valkey refuses a change or does not answer, and how to hear of it.

Back to the [README](../README.md). For `remote` and `tiered`.

## When Valkey refuses a change

In `remote` and `tiered`, Valkey can **refuse** to delete a key that you changed (permissions or data). Then:

- **`write` returns the result of your block**: your source is already written. If the block itself fails or is cancelled, you get its own error, with the refusal as a suppressed exception.
- **`invalidate` and `put` throw `SmartCacheException`.** If you changed your source before calling `invalidate`, that change is already made: do not repeat it.

In every case Valkey can keep the old value until `ttl`. The library tries to delete the key again in the background until Valkey accepts it or `ttl` passes, and meanwhile this instance does not read it from Valkey ([details and limit](#when-valkey-fails)).

**Register a listener to know about it.** It is optional, but without it only the log tells you that `write` left an old value in Valkey. `onRefusedChanges` is called at most once per second for each cache, with counts and never with keys: `refused` is how many keys Valkey refused, `untracked` how many changes nobody will send any more, and `waiting` how many refused keys are still not deleted. If `waiting` does not go down, the refusal is lasting: check the permissions. The same listener tells you when an outage of Valkey starts and ends.

A Valkey that does not answer is not a refusal: `write`, `invalidate` and `put` return normally and the key is deleted later (see [When Valkey fails](#when-valkey-fails)).

<!-- example: RefusedChangesListener.kt -->
```kotlin
import io.github.edgar2701.smartcache.OutageEndedEvent
import io.github.edgar2701.smartcache.OutageStartedEvent
import io.github.edgar2701.smartcache.RefusedChangesEvent
import io.github.edgar2701.smartcache.SmartCacheListener
import io.github.edgar2701.smartcache.SmartCaches
import io.github.edgar2701.smartcache.ValkeyConfig

/** Passes what the cache reports to your metrics or alerts. */
class CacheListener(
    private val refusedChanges: (cacheName: String, refused: Long, untracked: Long, waiting: Int) -> Unit,
    private val outageStarted: (reason: String) -> Unit,
    private val outageEnded: () -> Unit,
) : SmartCacheListener {
    // Valkey refused to delete changed keys, so it may still hold their old values. `write` does not throw for this.
    override fun onRefusedChanges(event: RefusedChangesEvent) {
        refusedChanges(event.cacheName, event.refused, event.untracked, event.waiting)
    }

    // Valkey does not answer.
    override fun onOutageStarted(event: OutageStartedEvent) {
        outageStarted(event.reason)
    }

    override fun onOutageEnded(event: OutageEndedEvent) {
        outageEnded()
    }
}

fun connectWithListener(listener: CacheListener): SmartCaches =
    SmartCaches.tiered(
        ValkeyConfig.host("valkey.internal").withPassword(System.getenv("VALKEY_PASSWORD")),
        prefix = "my-app",
        listener = listener,
    )
```

From Java:

<!-- example: RefusedChangesListener.java -->
```java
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
```

## When Valkey fails

### Valkey does not answer

The first connection error or timeout puts the instance in *outage mode*, shared by all its caches. From then on no operation waits for Valkey, which is tried every 5 s in the background. One `WARNING` is logged on entering and one `INFO` on leaving.

| Operation | `tiered` | `remote` |
|---|---|---|
| `get` | Memory, else the source; kept for `outageTtl` | The source, one load per key. With `outageTtl` set, as `tiered` |
| `put` | Kept in memory for `outageTtl`; key marked as pending | Key marked as pending; kept in memory only with `outageTtl` |
| `invalidate`, `write` | Removed from memory; key marked as pending | The same |

These operations end without error. In `remote` without `outageTtl`, **the source receives every read** during an outage: if it has a rate limit, set `outageTtl`.

An instance has at most 500 requests to Valkey uncompleted at a time; the rest wait their turn, so a burst does not fail. When Valkey does not answer, those waiting find the outage mode and do not wait for a timeout of their own. With a Valkey that answers but slowly, that wait grows with the line and no timeout of the library bounds it.

### When Valkey answers again

When Valkey answers again, the instance deletes the pending keys from Valkey, sends their notices, empties its memory and goes back to normal. If Valkey refuses to delete one of them (a failover in progress, or permissions), the instance goes back to normal anyway, tries that key again in the background until its `ttl` passes, and meanwhile does not read it from Valkey (see [Valkey refuses an order](#valkey-refuses-an-order-permissions-or-data)). Pending keys live in memory, at most 100 000 per instance, counting those being tried again and those deleted in the background: if the instance restarts before deleting them, or goes over that number, Valkey can keep old values until `ttl`, and the instance can read them.

Recovery finishes while your service keeps writing. The keys that change during the recovery itself are deleted right after going back to normal, in the background, and until then the instance asks the source for them. Measured with a local Valkey, about 10 s of outage and up to 3,000 invalidations per second that did not stop: `remote` and `tiered` were back to normal between about 2 and 8 s after Valkey answered, most of it waiting for the next check, and the remaining keys were deleted in less than 0.5 s more. The invalidated keys were not stored in Valkey, the cheapest case to delete.

### A heavily written key

The writes of one key (`put`, `invalidate`, the end of `write`) are sent one at a time, each after the previous one is answered; other keys do not wait. If one key is written faster than once per round trip for long, its wait grows without limit. A change can also wait for the `SET` of a load of the same key, one that is already being sent. In a test against a healthy local server, 20,000 simultaneous `invalidate` calls of one key took 11 to 13 s.

### Cancelling does not undo an order

Once `put`, `invalidate` or `write` has ordered its change, it is sent even if you cancel the caller (`withTimeout`, `cancel` of a Java future): cancelling only stops your wait.

### Closing

`close()` waits at most 5 s for the changes already ordered to reach Valkey. With a heavily written key that may not be enough to send them all, even with a healthy server: the calls whose changes are not sent still end without error. If it is not enough, or keys changed during an outage or whose change Valkey refused are still not deleted, it logs one `WARNING` with the number of keys (which can be far smaller than the number of changes not sent), and Valkey can keep their old values until `ttl`. A change made after that (the block of a `write` that ends after `close()`) can still reach Valkey if the connection is not closed yet. If it is not sent, or Valkey refuses it, one `WARNING` tells it, for the first of them only and only if `close()` did not already warn. An `invalidate` or `put` whose Java future was cancelled and that had not run when `close()` was called sends nothing and logs nothing. With a listener, `close()` can take up to 1 s more, to deliver the last events.

### Valkey refuses an order (permissions or data)

That is not an outage. A load logs it and uses the source. `put` and `invalidate` throw `SmartCacheException` after trying; `write` returns the result of your block, and [a listener](#when-valkey-refuses-a-change) tells you of the refusal. The library then tries to delete that key again in the background until Valkey accepts it or `ttl` passes. The keys are retried one at a time, in rounds that start 5 s after the previous one ends, so with many keys each one waits longer. Meanwhile this instance does not read the key from Valkey: it asks the source and, with `outageTtl` (in `tiered` it is `localTtl` by default), keeps what it loads in memory for that time. A key refused when 100 000 are already waiting is not retried, and this instance can read its old value from Valkey until `ttl`. The log also tells of these refusals, even without a listener: at most once per minute for each cache, a `WARNING` with how many changed keys Valkey refused and how many changes are not tracked. If you have alerts on `WARNING` lines, expect this one.

### At startup

`remote` and `tiered` block until Valkey answers or is found not to answer; in the second case they start in outage mode and log what to check. A wrong or missing password, or a user without the permissions needed to connect, throws `SmartCacheException`.

- **Single server:** a wrong host, port, TLS setting or certificate looks like an outage. Startup waits up to the request timeout for a server that accepts the connection and does not answer. With a request timeout of more than about 5 s, something that accepts the connection and then closes it or answers with something else, such as a proxy in front of a server that is down, can make startup throw instead; so can a wrong certificate. A client key that does not match its certificate throws `SmartCacheException` at once.
- **Cluster:** a wrong setting or certificate can throw instead; see [Valkey Cluster](cluster.md#at-startup).
