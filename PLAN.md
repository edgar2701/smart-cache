# smart-cache — Plan

> Single plan, without versions. The previous plan (77 tasks) stays in the history: `git show 71f5797:PLAN.md`.

## 1. What it is

A cache library for Kotlin and Java with a single API and three modes:

| Mode | Where it stores | What for |
|---|---|---|
| `local` (L1) | Process memory (Caffeine) | A single instance, or data that may differ between instances |
| `remote` (L2) | Valkey (GLIDE client) | Sharing data between instances |
| `tiered` (L1+L2) | Memory and Valkey, with notices over pub/sub | Very frequent reads of shared data |

Values are stored in Valkey as protobuf. Whoever uses the library writes no codec.

**Out of the first version:** channel degradation, gap detection and heartbeats, configurable circuit breaker (§3.2 uses a fixed rule), compression, metrics, counters and events, distributed *lock*, preloading, other formats (JSON, Jackson), profiles, caching of absences, `invalidateAll`, per-entry TTL, weight limit, choosing the Valkey database (0 is used), configuration file, BOM and published testkit. What is planned for later is in §8; any other new idea is noted in an issue and does not enter this plan.

**Rate limit: the gateway sets it**, not the library (decided by the maintainer, 2026-12-21). The single load per key protects the source from simultaneous reads of the same datum in one instance. It does not protect it from many nonexistent keys: since `null` is not stored, each request reaches the source.

## 2. API

```kotlin
val caches = SmartCaches.tiered(ValkeyConfig.host("valkey.internal").withPassword(secret), prefix = "my-app")
// SmartCaches.local()   ·   SmartCaches.remote(config, prefix)

val users = caches.cache<Long, User>("users", source = { id -> repository.find(id) }) { ttl = 10.minutes }

val user = users.get(42)   // L1 → L2 → source of truth

users.write(42) { repository.save(changed) }   // writes to the source; then deletes L1 and L2 and notifies
users.invalidate(42)                           // the datum changed by another path
caches.close()
```

```java
SmartCachesAsync caches = SmartCaches.local().asAsync();
SmartCacheAsync<Long, User> users =
    caches.cache("users", Long.class, User.class, id -> repository.findAsync(id),
        CacheOptions.ttl(Duration.ofMinutes(10)));
CompletableFuture<User> user = users.get(42L);
CompletableFuture<User> saved = users.write(42L, () -> repository.saveAsync(changed));
```

| Option | Default | Rule |
|---|---|---|
| `ttl` | mandatory | > 0 and finite (`Duration.INFINITE` is rejected in the three modes). Life of the datum in L2; in `local`, in memory |
| `localTtl` | the lesser of `ttl` and 1 minute | > 0 and ≤ `ttl`. Only allowed in `tiered` |
| `outageTtl` | in `tiered`, same as `localTtl`; in `remote`, no value | > 0 and ≤ `ttl`. Life in memory of what is stored with Valkey down (§3.2). Not allowed in `local` |
| `maxEntries` | 10 000 | > 0. Entries in memory |
| `loadTimeout` | 30 s | > 0. Prevents a hung load from blocking its key. It measures only the query to the source, not the read or the write in Valkey (`requestTimeout` bounds those) |

- **Source of truth (`source`):** mandatory when creating the cache, in the three modes. It is a read-only function of the consumer that receives the key and returns the value: a `GET` to an external API or a query to the database. The library does not write to it on its own: it only runs the function that `write` receives. Every `get` that does not find the datum in the cache goes to it; there is no read that stays only in the cache.
- **Operations:** `get(key)`, `write(key) { … }`, `invalidate(key)`, `put(key, value)`. Nothing else.
- **`write`:** the normal way to change a datum (`POST` to an API or write to the database). This way the library knows that the source changed and does not wait for the TTL.
  - It runs the write only once, without retries, and then does the same as `invalidate(key)`. It returns the result of the write and does not cache it. It accepts several keys, because the library cannot deduce which ones the change affects.
  - It also invalidates if the write fails, times out or is cancelled: a `POST` without an answer may have been applied. The original error reaches the caller.
  - The transaction must commit **inside** the block. Inside an already open transaction it would invalidate before committing, and another read could store the old value again: in that case `invalidate` is used after committing.
- **`invalidate`:** for that case and for changes the service learns of by another path (a *webhook*, an event). It deletes from L1 and L2 and, in `tiered`, notifies over pub/sub.
- **`put`:** optional, for whoever already has the complete new value. It writes only to the cache, never to the source, and also notifies.
- **`null` from the source:** it is returned and not stored; the next `get` queries it again.
- **Keys:** `String`, `Int`, `Long` and `UUID` are written with `toString()`. Any other type requires a `key` function when creating the cache; without it, it is rejected (decision H). An empty key, or one with a lone UTF-16 *surrogate* (half a pair; in UTF-8 it would be `?` and two keys would share an entry), throws `IllegalArgumentException` in all modes and operations, before touching the source, memory, Valkey or the channel; `write` does not run the block. A valid pair (an emoji) is accepted. The message does not carry the key.
- **Closing:** `close()` waits at most 5 s for the changes already requested to reach Valkey (§3.2), in `tiered` also at most 0.5 s to remove its subscription, and can be repeated. With a listener, it waits at most 1 s more for it (§3.2). Afterwards, any operation throws `IllegalStateException`, and `write` does not run the write.
- **Own errors:** `SmartCacheException` and its subclass `LoadTimeoutException` (§3.1). `InvalidationFailedException` is deprecated and is no longer thrown. Those of the source and those of `write` arrive unwrapped, except a `CancellationException` from the source that does not come from `close()` or from `loadTimeout` (a `withTimeout` inside it or a source that cancels its own load): it arrives as `SmartCacheException` with the original as cause (§3.1). That of `write` is not wrapped, because the block runs in the caller's coroutine. The caller's cancellation is not wrapped either.
- **Cache names and `prefix`:** `[A-Za-z0-9_.-]{1,64}`, ASCII only (they form the Valkey keys, the channel and the notices; a *surrogate* does not pass). A repeated name is rejected. The message does not carry the value.
- **`ValkeyConfig`:** it is created with `ValkeyConfig.host(host)`, or with `ValkeyConfig.fromUrl(url)` and the rules of §8, and is immutable: each `with...` returns another instance. Default values: `port` = 6379, no user or password, `tls` = `true`, `cluster` = `false`, `requestTimeout` = 1 s, the certificate authorities of the system and no client certificate. The user is only set together with the password (`withCredentials`), so there is no "user without password"; `withPassword` afterwards changes only the password and keeps the user. `withPassword(null)` is "no password" (an undefined environment variable can be passed as is); with a user set it throws `IllegalArgumentException`. An invalid value throws `IllegalArgumentException` in the call that sets it. `toString()` does not show the password, nor the certificates or the private key: only whether the certificates are set. `requestTimeout` must be > 0; above `Integer.MAX_VALUE` ms (about 24.8 days, the most GLIDE accepts) it is trimmed to that value, so that no order waits for Valkey without limit.
- **Startup:** `remote` and `tiered` block until Valkey answers (and confirms the subscription, in `tiered`) or until it is established that it does not answer. If it does not answer, they start in outage mode (§3.2), with a `WARNING` notice in the log that says what to check (*host*, port, TLS, certificates and ACL permissions), without password or user. A wrong password, or none when the server asks for one (`NOAUTH`), throws `SmartCacheException` with only the class name of the error. How it is told apart (GLIDE 2.6.0 gives the same type of error on connect in both cases; measured with Valkey 9.2.1):
  - *Standalone:* the client connects lazily and the first order is a `PING`. A `TimeoutException` is "does not answer"; a `RequestException`, "refuses". A wrong *host*, port, TLS setting or certificate (another CA, another host name, expired, a missing or refused client certificate) looks like Valkey down: the instance starts in outage mode and the log notice says so. A client key that does not match its certificate throws at once. The client carries a `connectionTimeout` of `requestTimeout` + 1 s, and at least 2 s (by default GLIDE abandons each attempt at 2 s with `RequestException`), so a server that accepts TCP and does not answer is "does not answer" and startup waits for it up to `requestTimeout`. If the connection fails, GLIDE gives up after a few seconds with `RequestException`: that is why the `PING` and the subscription that fail this way also probe the address over TCP, as in cluster; if it does not reply, it is "does not answer". With a `requestTimeout` of more than about 5 s, something that accepts TCP and then closes or replies with something else (a proxy in front of a dead server) throws (measured: with 5 s it starts in outage mode; with 30 s it throws at 5 or 6 s). The same happens with a wrong certificate: with a `requestTimeout` of 10 s (measured) it throws at about 6 s.
  - *Cluster:* before creating the client, each address `host` resolves to is probed over TCP, on `port`, with `requestTimeout` as the limit for each. If none replies, it starts in outage mode without a client, and the client is created at recovery. If some reply and the client does not connect, it throws `SmartCacheException`. That is why, in cluster, a wrong TLS setting throws instead of starting down, and a node that accepts TCP but takes more than 30 s to answer (starting up or saturated) also throws. All the wrong certificates above throw too, and so does a client key that does not match (the expired certificate was not measured in cluster, §5.1).
- **Valkey permissions (ACL), measured with Valkey 9.2.1 and GLIDE 2.6.0** (the `ACL SETUSER` of `docs/permissions.md` includes `UNSUBSCRIBE`, which only the closing of `tiered` uses: without it everything works, but each `close()` leaves a GLIDE `ERROR` line and takes about 0.5 s more): the user needs `PING` and `INFO` (GLIDE runs `INFO` on connect), and `GET`, `SET` and `DEL` on the keys `prefix:*`. In `tiered`, also `PUBLISH`, `SUBSCRIBE` and `UNSUBSCRIBE` on the channel `prefix:inv`. In cluster, also `CLUSTER SLOTS`, granted on each node; without it, startup throws `SmartCacheException` (measured in task 8; `PermissionsAclTest` pins it).
  - Without `INFO` or without `PING`, startup throws `SmartCacheException`. A user with only `GET`, `SET`, `DEL`, `PUBLISH`, `SUBSCRIBE` and `PING` is not enough, because it lacks `INFO`.
  - Without access to the keys, it starts, but each order fails as "Valkey refuses the order" (§3.1).
  - In `tiered`, without `SUBSCRIBE` or without access to the channel, Valkey does not confirm the subscription and GLIDE gives `TimeoutException`: the instance stays in outage mode, with the log notice, as long as the permissions do not change. Without `PUBLISH` on the channel, the notices fail and are logged (§3.1).
- **Values in memory:** the same object is shared; they must be immutable.

### 2.1 Value types

| Type | How it is encoded |
|---|---|
| Kotlin class with `@Serializable` | `kotlinx-serialization-protobuf`; with generics (`List<User>`) from Kotlin |
| Class generated by `protoc` (Kotlin or Java) | Its own methods |
| `String`, `ByteArray` | Direct bytes |

Any other type is rejected when creating the cache in `remote` and `tiered`, with a message that explains the two options. In `local` nothing is encoded, so any class will do.

To evolve a `@Serializable` class: number the fields with `@ProtoNumber` and give the new ones a default value. Known limits of this format: it does not accept `null` inside a list, and an empty nullable list is read as `null`.

### 2.2 Public signatures

Package `io.github.edgar2701.smartcache`. What is not here is `internal`.

```kotlin
public class SmartCaches : AutoCloseable {                       // internal constructor
    public inline fun <reified K : Any, reified V : Any> cache(
        name: String,
        noinline key: ((K) -> String)? = null,
        noinline source: suspend (K) -> V?,
        noinline options: CacheOptionsBuilder.() -> Unit,
    ): SmartCache<K, V>
    public fun asAsync(): SmartCachesAsync                       // task 7
    override fun close()

    public companion object {                                    // all with @JvmStatic
        public fun local(): SmartCaches
        public fun remote(config: ValkeyConfig, prefix: String): SmartCaches   // task 4
        public fun tiered(config: ValkeyConfig, prefix: String): SmartCaches   // task 5
        public fun remote(config: ValkeyConfig, prefix: String, listener: SmartCacheListener): SmartCaches   // task 12.2
        public fun tiered(config: ValkeyConfig, prefix: String, listener: SmartCacheListener): SmartCaches   // task 12.2
        public fun setValkeyClientLog(level: System.Logger.Level)                      // task 12.5
        public fun setValkeyClientLog(level: System.Logger.Level, fileName: String)    // task 12.5
    }
}

public interface SmartCache<K : Any, V : Any> {
    public suspend fun get(key: K): V?
    public suspend fun <R> write(key: K, vararg otherKeys: K, block: suspend () -> R): R
    public suspend fun invalidate(key: K)
    public suspend fun put(key: K, value: V)
}

public open class SmartCacheException(message: String, cause: Throwable? = null) : RuntimeException
public class LoadTimeoutException(message: String) : SmartCacheException
@Deprecated public class InvalidationFailedException(message: String) : SmartCacheException   // no longer thrown; removed in 1.0

public class CacheOptionsBuilder {                               // kotlin.time.Duration
    public var ttl: Duration?; public var localTtl: Duration?; public var outageTtl: Duration?
    public var maxEntries: Long; public var loadTimeout: Duration
}

public class ValkeyConfig {                                      // private constructor; immutable
    public fun withPort(port: Int): ValkeyConfig
    public fun withPassword(password: String?): ValkeyConfig
    public fun withCredentials(username: String, password: String): ValkeyConfig
    public fun withTls(tls: Boolean): ValkeyConfig
    public fun withCluster(cluster: Boolean): ValkeyConfig
    public fun withRequestTimeout(requestTimeout: java.time.Duration): ValkeyConfig
    public fun withTrustedCertificates(pem: ByteArray): ValkeyConfig // task 12.7
    public fun withClientCertificate(certificatePem: ByteArray, privateKeyPem: ByteArray): ValkeyConfig // task 12.7

    public companion object {                                    // with @JvmStatic
        public fun host(host: String): ValkeyConfig
        public fun fromUrl(url: String): ValkeyConfig            // task 12.5
    }
}

public interface SmartCacheListener {                            // every function does nothing by default; task 12.2
    public fun onRefusedChanges(event: RefusedChangesEvent) {}   // task 12.3
    public fun onOutageStarted(event: OutageStartedEvent) {}
    public fun onOutageEnded(event: OutageEndedEvent) {}
}

public class OutageStartedEvent {                                // internal constructor
    public val atStartup: Boolean
    public val reason: String                                    // the class name of the failure, as in the log
}

public class OutageEndedEvent                                    // internal constructor; no data yet

public class RefusedChangesEvent {                               // internal constructor
    public val cacheName: String
    public val refused: Long     // keys whose change Valkey refused
    public val deleted: Long     // refused keys that Valkey later accepted to delete or replace
    public val expired: Long     // refused keys whose ttl passed first: the old value is gone from Valkey
    public val untracked: Long   // changes that nobody will send to Valkey any more: limit full, or close()
    public val waiting: Int      // refused keys of this cache not deleted yet
    public val reason: String?   // class name of the last refusal since the previous event; null if there was none
}
```

For Java (task 7), with `CompletableFuture`:

```kotlin
public interface SmartCachesAsync : AutoCloseable {
    public fun <K : Any, V : Any> cache(name: String, keyType: Class<K>, valueType: Class<V>,
        source: Function<in K, out CompletionStage<out V?>>, options: CacheOptions): SmartCacheAsync<K, V>
    // and an overload with `key: Function<in K, String>` after `valueType`
}

public interface SmartCacheAsync<K : Any, V : Any> {
    public fun get(key: K): CompletableFuture<V?>
    public fun <R> write(key: K, block: Supplier<out CompletionStage<out R>>): CompletableFuture<R>
    public fun <R> writeAll(keys: Collection<K>, block: Supplier<out CompletionStage<out R>>): CompletableFuture<R>
    public fun invalidate(key: K): CompletableFuture<Void>
    public fun put(key: K, value: V): CompletableFuture<Void>
}

public class CacheOptions {                                      // immutable, java.time.Duration
    // CacheOptions.ttl(d).withLocalTtl(d).withOutageTtl(d).withMaxEntries(n).withLoadTimeout(d)
}
```

## 3. How it works

Key in Valkey: `prefix:cache:key`, without braces (here `{prefix}`, `{cache}` and `{key}` are placeholders; without braces there are no cluster *hash tags*). Channel: `prefix:inv`. UTF-8 message: `originId \n cache \n key`. The value carries no header of its own.

A **mark** belongs to one key. Each load, and each `put` that may store in memory, opens its own when it starts and closes it when it ends, however it ends. `drop(key)` changes all the open marks of that key, removes the load in flight and deletes the L1 entry, in that order. A changed or closed mark never becomes valid again. Only keys with an open mark take memory. Each cache has 256 locks shared by its keys: checking a mark and storing are one step under the lock of the key, and sharing a lock only makes a thread wait.

```
get(key):
  if it is in L1 → return
  a single load per key and instance; the other callers wait for the same result:
    mark = open a mark of key
    read L2 → if there is a readable value: storeInL1(mark) and return
    value = source(key) with loadTimeout;  null → return null
    if the mark changed → return value without storing
    SET in L2 with NX (without NX if what was there was unreadable), unless the key has an uncompleted write or the mark changed before sending it
      (without NX, also unless a change of the key by this instance is not over yet)
    if it was not sent or NX found another value → return value without storing in L1
    storeInL1(mark) and return value

storeInL1(mark): if the mark changed, do not store; store; if it changed meanwhile, delete

put(key, value):    drop(key); SET in L2; always: drop(key) and publish notice
invalidate(key):    drop(key); DEL in L2; always: drop(key) and publish notice
write(key, block):  run block; always, even if it fails or is cancelled: invalidate(key); return or rethrow
notice received:    if originId is one's own, ignore; if not, drop(key)
```

- `local`: without L2 or notices; `put` stores directly in L1. Since `put` writes to L1, checking the mark and storing in L1 (`storeInL1`) is a single step under the lock of the key, like `drop` and `put`: the second check of `storeInL1` would delete the value of a concurrent `put`.
- `remote`: without L1 or notices; the single load per key is kept.
- `put` in `tiered` does not write to L1: the next read brings the value from L2. It prevents two simultaneous `put`s from leaving the loser in L1.
- The load runs in its own *scope*: cancelling a waiter does not cancel it.
- A `get` that arrives just as a load ends (it no longer found the datum in L1 and the load was removed before it joined it) starts another, which may query the source again: in `local` it queries it; in `tiered` it reads L2 first and only queries it if there is no readable value there (with Valkey down, it goes to the source). In `remote`, without L1 in normal mode, every read after a load reads L2 first. The earlier load had already ended (if `loadTimeout` expired, its query to the source may still be running), and this adds no stale data window to those of §3.3.

### 3.1 Failures

| Failure | Result |
|---|---|
| Valkey does not answer in any operation | Outage mode (§3.2). The operation ends without error |
| Valkey refuses the order (permissions or data: GLIDE's `RequestException` in *standalone*, or in cluster if a seed replies or, for a read, its slot answers, §3.2) | It is not outage mode; the line of the refused reads and stores of the loads is written at most once per minute for each cache, operation and class name, with the number omitted since the last one. In a load, the source is used and L1 does not store the value if L2 does not have it; `put` and `invalidate` throw `SmartCacheException` after trying; in the three, in `tiered` the notice is published anyway, and the key is left undeleted and its deletion is retried (§3.2); except GLIDE's refusal because of its request limit, which was never sent and is treated as a lack of answer (§3.2). Any other failure of that order is treated the same, with its class name, also a `CancellationException` that is not the caller's; an `Error` too, but it is thrown as it is. A refused change is also reported to the listener (§3.2, Events). `write` and `writeAll` return the result if the block ended well: the source is already written, and only the listener and the log tell of the refusal. An `Error` of the deletion of any of its keys is thrown, with the other failures as *suppressed*. If the block failed or was cancelled, its error arrives, with the `SmartCacheException` as *suppressed* |
| The notice cannot be published | Valkey refuses it: notice in the log, the operation ends well. No answer: outage mode, the operation ends well and its key is left pending (§3.2) |
| The value cannot be encoded | After a load: it is returned without storing it, with a notice in the log. In `put`: `SmartCacheException` |
| Unreadable bytes in L2 | Treated as absent and overwritten |
| The source throws or `loadTimeout` expires (only the call to the source counts) | The exception (`LoadTimeoutException` if it expired) reaches all waiters. An expired load ends only its own mark: a newer load or a `put` of the key is not affected. If it throws, nothing is stored. If it expires just when the source answers, the load may already have passed the mark check and send its `SET NX` to L2 (without `NX` if the bytes were unreadable) with the value just read, and L1 may store it or not depending on who wins the tie. In both cases it is the value just read from the source: it leaves no stale data |
| The source throws a `CancellationException` that does not come from `close()` or from `loadTimeout`, also if the source cancels its own load | It reaches all waiters as one same `SmartCacheException`, with the original as cause; nothing is stored. If a waiter is cancelled, it receives its own `CancellationException`, unwrapped, and the load goes on |

Log with `System.Logger` (no dependencies). It never includes keys, values or passwords.

### 3.2 Valkey down

In `tiered`, a Valkey outage leaves each instance working as a simple L1 cache, with time-based expiry.

**Entry.** The first connection error or `requestTimeout` in a read, a write or a notice puts the instance in outage mode, also at startup (§2). From then on no operation waits for Valkey; the connection is probed every 5 s in the background (`PING` and, in `tiered`, the subscription if missing). A single rule, without thresholds to configure: the cost is that an isolated failure also activates the mode for a few seconds. A `WARNING` notice in the log on entering and an `INFO` on leaving. If the probe fails for another cause (Valkey refuses the `PING` or the subscription, the cluster client does not connect although a seed replies, or an unexpected exception), a `WARNING` with the class name is logged, once per class and per outage, and probing goes on: it may be permanent, for example a changed password or permission. The probe survives any failure; only `close()` stops it.

The error is classified by its type in GLIDE, never by its message. `TimeoutException`, `ConnectionException`, `ClosingException` and `CircuitBreakerException` are "does not answer". `RequestException` is "refuses the order" (§3.1), except the refusal because of the request limit (below). In cluster, with the cluster stopped, GLIDE gives `RequestException` ("connection in recovery") instantly (measured). A cluster in `CLUSTERDOWN` gives it too, after about 4 s, if `requestTimeout` is about that long or longer (§5.1). That is why a `RequestException` in cluster is checked: first the TCP probe of the seeds of §2, only one at a time (orders that fail together wait for the same one). If a seed replies, it is a failure of that order. If none replies, it is outage mode, and the key of a change is left pending; except for a read, which may have been refused by a cluster that works without the configured node. The client, which knows the nodes it discovered, then sends a `GET` of an auxiliary key in the same slot: if it is answered, it is a failure of that read; if it fails or is not answered within `requestTimeout`, it is outage mode. Only a read is asked about, because only another read proves that it was refused: the cluster may serve reads and not writes, or the slot may come back before the answer. The auxiliary key starts with the key of the read, so the permissions on the prefix cover it; a key with braces that do not form a hash tag has none, and a user who cannot read the keys is refused that `GET` too: both are outage mode. Each read sends its own, without a turn of the limiter. The client is only created if a seed replies (§2). A `put`, `invalidate` or `write` whose order gets no answer is left pending: it may or may not have been applied.

**Limit of requests in flight** (`RequestLimiter`, internal). Above its limit, GLIDE refuses an order without sending it, with the same `RequestException` type as a refusal by Valkey. So as not to get there, an instance has at most 500 uncompleted requests; the others wait in a queue and are handed to GLIDE in their order (which is not the order in which Valkey applies them, §5.1), and whoever completes one sends the next, without depending on the coroutine that asked for it having a thread. The turn lasts until GLIDE completes the request. A read, write or notice without an answer, also one of the recovery or of a retry, notifies the outage mode before releasing its turn, and what was waiting looks at it again: it is not sent and does not wait for another expiry. The probe every 5 s, the recovery and the retries of undeleted keys take no turn and do not wait in the queue; a `DEL` of the recovery does wait for the uncompleted write of its key (below). If GLIDE still refused an order, it is recognized by the point of GLIDE that throws the exception (not by its message) and counts as not sent, not as refused: a deletion is left pending. With Valkey healthy but slow, the wait for a turn grows with the queue; neither `requestTimeout` nor `loadTimeout` counts it.

**A single uncompleted write per key.** Since GLIDE does not keep order (§5.1), it is not handed a `SET` or `DEL` of a Valkey key while another one for the same key is still uncompleted, those of the recovery included. The one that waits takes no turn and does not delay other keys, does not depend on the caller's thread and counts for `close()`; on leaving the wait it looks at the outage mode again, and in it it is not sent: the key is left pending. The `SET` of a load, with or without `NX`, takes the key too, so a change of this instance that arrives meanwhile is applied after it. But it does not wait for the key: if there is an uncompleted write of it, the `SET` is not sent, and neither is it if the mark changed by the time its turn comes or, over unreadable bytes (without `NX`), if a change of the key by this instance is not over yet. In all these cases the `get` returns the loaded value and stores it nowhere; it is not a failure, and it is not logged. The cost: writes of one same key go one at a time, each a round trip, and if they are sustained faster than one per trip the wait grows without limit; the other keys do not wait. Measured with Valkey healthy and local: 20 000 `invalidate` of one key at once take between 11.3 and 12.6 s (between 0.7 and 1.3 s without the holding).

**An order given is not cancelled.** From the moment `put`, `invalidate` or `write` request their `DEL`, `SET` or notice, it is sent even if the caller is cancelled (`withTimeout`, `cancel` of a Java future). In the Java facade, cancelling the future of `put` or `invalidate`, also before the operation has started, does not stop it: it runs on a library thread. In `put` and `invalidate`, the caller receives its `CancellationException` at once; what follows (deleting from memory, notifying, noting the key as pending if there is no answer) happens when the order ends. An order that fails when whoever asked for it no longer waits is logged with a `WARNING` with the class names. A `put` whose `SET` gets no answer, cancelled or not, only leaves its value in L1 if nobody else changed its key meanwhile. Storing the value of a `put` in L1, in this case or during an outage, is also a change of the key: a load that started during the `put` does not store over it. A notice that does not go out because the instance enters outage mode leaves its key pending, without a log line per key.

**`close()` in `tiered`.** Before closing the client it removes the subscription (`unsubscribeLazy`, without a turn in the limiter) and, if not in outage mode, waits at most 0.5 s for GLIDE to say it is no longer subscribed. Without that, GLIDE 2.6.0 tries to resubscribe with the client already destroyed and writes an `ERROR` to standard output on each close. It does not use the blocking `unsubscribe`: without the `UNSUBSCRIBE` permission it would write one line per retry. If the deadline runs out without confirmation, a `DEBUG` line is left.

**`close()`.** Before closing the client it waits, at most 5 s and blocking the thread, for what was already requested to reach Valkey. It is not always enough, not even with Valkey healthy: the waiting writes of a heavily written key go one at a time and may not all go out. Those that do not go out end without error. It counts all the keys of a `write` from the moment it starts invalidating: their `DEL`s are all requested at once, without waiting for the answer of one to request the next. If it is not enough, or pending or undeleted keys remain, it logs a single `WARNING` with the number of keys (without them; it counts keys and not orders, so it can be much smaller than what was not sent): Valkey may keep their old values up to `ttl`. A change that arrives afterwards (the block of a `write` that ends after `close()`) can still reach Valkey if the client is not closed yet. If it is not sent, or Valkey refuses it, that is logged: one line for all of them, and only if `close()` had not already warned. A notice to the other instances that cannot be published after `close()` is also logged, once, unless `close()` had already warned or one of those changes had already been logged. The exception is an `invalidate` or `put` of the Java facade whose future was cancelled and that had not started when `close()` was called: it sends and logs nothing. Closing does not activate outage mode.

| Operation | `tiered` | `remote` |
|---|---|---|
| `get` | L1; if it is not there, the source, and it is stored in L1 with `outageTtl` | The source, with a single load per key. If `outageTtl` was set, same as `tiered` (decision F) |
| `put` | Stores in L1 with `outageTtl` and notes the key as pending | Notes the key as pending; stores in memory only if `outageTtl` was set |
| `invalidate`, and `write` after writing to the source | Deletes from L1 and notes the key as pending | Deletes from memory, if there is one, and notes the key as pending |

What was already in L1 keeps its `localTtl`. While the outage lasts there are no notices: another instance may serve the previous value until it expires in its memory. In `remote`, the memory only exists if `outageTtl` was set and is only read during the outage, or for an undeleted key (below).

**Recovery**, in this order:

1. Take the pending keys, delete them from L2 and publish their notices, several keys at a time (at most 50). They are deleted, not rewritten: another instance may have changed the datum afterwards, and the next read brings the good value from the source.
2. Change all the open marks, each under the lock of its key, and then empty the memory, so that a load started during the outage stores nothing.
3. Return to normal mode, without repeating step 1. The keys that came in meanwhile become *leftover*: they are deleted in the background, starting at once and also several at a time (below). Taking those keys and changing mode is a single operation under the same lock used by whoever notes them, so none is lost. If something fails, it stays in outage mode and the pending ones are kept. Right after returning to normal mode, the memory is emptied again, once the stores under way are over: a load that stored between step 2 and the return left a value that L2 does not have. A `put` of a new outage that begins during that second emptying may lose its memory entry; its key stays pending. And a load of the outage stores in memory only if, in the same step as its mark check, the instance is still in outage mode or the key is undeleted.

If the instance started down, in `tiered` it subscribes at recovery, after the `PING` and before step 1. If the subscription fails, it stays down. In a cluster started down, the client is created at recovery, when a seed replies. In step 1, if Valkey does not answer, it stops and the remaining keys go back to pending. If it refuses the notice of a key, it is logged and nothing else: `localTtl` bounds it. If it refuses the `DEL`, the key is left undeleted and the recovery goes on.

**Leftover keys.** Those that changed during the recovery itself, after its step 1 took the pending ones. A single pass and not one until none is left, because under sustained writes there is always one left and the recovery would not finish. After the return, the new changes go straight to Valkey, so the leftover keys only decrease. Until its `DEL` succeeds, a leftover key is treated as an undeleted one: a `get` of it in this instance neither reads nor writes L2, a `DEL` or `SET` of it by this instance that succeeds takes it out, and it counts for the limit and for the warning of `close()`. When its `DEL` succeeds, the key is deleted from the memory of the instance and its notice is published. If Valkey refuses its `DEL`, it becomes undeleted, with its log line and its retries. If Valkey does not answer, the instance enters outage mode again and the leftover keys are pending again. They write no log line of their own, except that a notice that Valkey refuses is logged, as in the recovery.

**Undeleted keys.** A key becomes undeleted in two cases: the recovery gets its `DEL` refused, or a change of this instance in normal mode gets its `DEL` (of `invalidate` or `write`) or its `SET` (of `put`) refused. Valkey may refuse for a while (`READONLY` or `NOREPLICAS` in a failover) or always (permissions), so the instance does not stay down for it: a refused change in normal mode is not outage mode, its memory is not emptied, and the caller of `invalidate` and `put` still gets its exception (§3.1). The instance retries those keys in the background, one at a time, in rounds that start 5 s after the previous one ends (the first, 5 s after the key is refused or the instance returns to normal mode, earlier if a round was already due, later if one is still running). In cluster, while the configured node is down a refused `DEL` or `SET` cannot be told from an outage: the instance stays in outage mode until that node is back or the change is accepted. When a retry succeeds, the key is deleted from the memory of the instance and its notice is published. Meanwhile a `get` of that key in this instance neither reads nor writes L2: it behaves as in outage mode, for that key only. A key stops being undeleted when a retry succeeds, when another `DEL` or `SET` of it by this instance succeeds, or when the `ttl` of its cache has passed since a recovery or a change last got refused for it (a refused retry does not count): the old value has expired by then. That expiry is checked at the start of each round of retries, so a key may leave up to a round later, and no retry is started after it. If the instance enters outage mode, the undeleted keys are pending again. A retry may delete a newer value stored by a `put`: only an entry is lost, and the next read asks the source. In the log: one `WARNING` when the retries start with no key undeleted before, with the number of keys and the class name, not one per key; one `INFO` when a retry, or a successful `DEL` or `SET` of this instance, takes out the last one (not when they expire, and not during an outage); one `WARNING` each time some expire, with their number. And, for each cache, one `WARNING` a minute after the first refused or untracked change that no line has told, with how many keys were refused and how many changes are not tracked since then; `close()` does not write it, because its own warning tells.

**A single primary down in cluster** (measured with GLIDE 2.6.0, three primaries without replicas):
- Orders to the keys of that primary expire (`TimeoutException`), so the whole instance enters outage mode. After a few seconds the cluster goes to `CLUSTERDOWN` and those of all primaries expire. This is with the `requestTimeout` of 1 s; with a longer one they may end in `RequestException` (§5.1).
- Reads go to memory and to the source. `put`, `invalidate` and `write` end without error and their keys are left pending.
- The `PING` of the probe keeps answering, so the recovery tries every 5 s. While there are pending keys of that primary, their `DEL` expires and the instance stays down; without pending ones, it returns to normal mode and enters again with the next order that expires: one notice on entering and another on leaving each time.
- When the primary comes back, the recovery deletes the pending ones. The stale data window is that of any outage (§3.3).
- If an order ends in `RequestException` and the configured node is the one that is down, it is outage mode (above). If the configured node replies over TCP, it is a failure of that order: the caller of `invalidate` or `put` receives `SmartCacheException`, a `write` whose block completed returns its result, and the key is left undeleted and its `DEL` is retried (in `tiered` the notice is published anyway). Reproduced with a real Valkey and a `requestTimeout` of 5 s.

**Limits of the pending keys.** They live in memory, up to 100 000 per instance, counting the undeleted ones. If the instance restarts before they are deleted, or goes over that number (a notice in the log), L2 may keep the old value up to `ttl`.

**The recovery under sustained writes.** Its length depends on the keys that are pending when its pass starts, up to one probe interval after Valkey comes back, not on the writes that go on arriving afterwards. Up to 0.1.0 it repeated step 1 until no key was left, one key at a time: measured with 10 s of outage, `tiered` did not return in 40 s with 1 000 changes per second, nor `remote` with 3 000.

**Events.** Only with a listener, given to `remote` or `tiered` at creation. The start of an outage and its end (once the instance is back in normal mode) are noted in the same step that changes the mode, and are reported on a daemon thread of the instance, `smart-cache-events`, one call at a time, never on a thread of GLIDE or of a caller and never with a lock held. The first can arrive before `remote` or `tiered` return. Of an outage only the state is kept, not a queue: after each call, the listener receives the current state if it differs from the last one it received. So start and end alternate, and a listener that blocks can miss whole outages but delays nothing except the events. If it throws, the class name is logged, once per class, and the next events go on. It can call the cache. `close()` waits at most 1 s, in real time, for a call under way and for what is left to deliver, and then discards the rest: no call starts after the first `close()` returns, and one already running is not interrupted. If the listener is the one that calls `close()`, there is no such wait. Closing during an outage does not report its end. Events carry no keys, values or passwords.

**Event of the refused changes** (`onRefusedChanges`), on the same thread. A key is reported as refused the first time that Valkey refuses its change, or its deletion by the recovery, and is closed once: `deleted` when a deletion or a `put` of it succeeds, `expired` when its `ttl` passes, or `untracked`. Meanwhile it is one of the tracked keys (pending, being recovered, leftover or undeleted), so another refusal, another change, an outage or a recovery that fails count nothing. `untracked` also counts the changes that were never refused and that nobody will send: those that do not fit in the limit of the pending keys and those left at `close()`, whose sum is the number of its warning. A change whose notice alone failed counts nothing. What each transition counts is in §7, task 12.3. The counts add up for each cache: the first event goes at once, and after it at most one per second; what waits goes out when the second passes. `close()` sends what is left without waiting for that second, within its wait for the listener. `reason` is the class name of the last refusal since the previous event, also of one that counts nothing, such as that of a retry.

### 3.3 What is guaranteed

- **Stale data can be read**, and it is always bounded: up to `localTtl` if a notice is lost, and up to `ttl` + `localTtl` if a load coincides with a change made by **another instance** and writes the previous value to L2 again (with one of the same instance it cannot: §3.2).
- With Valkey down, another instance may serve the previous value until it expires in its memory (`localTtl` or `outageTtl`).
- After a change made with Valkey down, L2 keeps the old value until the instance that made the change recovers (normally less than 8 s after Valkey comes back, and more with a long `requestTimeout`), or up to `ttl` if that instance restarted before. If the change was made during the recovery itself, L2 may keep it a little longer, until the instance deletes the leftover keys in the background (§3.2): other instances may serve the old value meanwhile, the one that made the change does not.
- If Valkey refuses a deletion or a `put` of a change, during the recovery or in normal mode, L2 keeps the old value until it accepts a retry of that deletion, or up to `ttl` (also if the instance restarts before), and other instances may serve it meanwhile (up to `ttl` + `localTtl`). The instance that made the change does not serve it: it asks the source for that key (§3.2).
- The loss of notices is real: on a GLIDE reconnection about 3 s without deliveries were measured.
- A change made **without going through `write` or `invalidate`** (another application, or the external API itself) is not detected: it is seen when the TTL expires, at most `ttl` + `localTtl`. With external APIs, `ttl` is the delay the service accepts.
- **A `put` can be lost** if there were unreadable bytes in L2: the load that found them does `SET` without `NX` and, if its `SET` arrives after that of the `put` from another instance (in `tiered`, if its notice has not arrived yet), L2 stores the value the load read from the source instead of that of the `put`, up to `ttl`. In `tiered`, that load does not leave it in L1 (the notice of the `put` deletes it, unless it is lost), but any instance, including that of the `put` and that of the load, can read it afterwards from L2 and serve it from L1: in total, up to `ttl` + `localTtl`. Regression tests in `remote` and `tiered` pin it.
- If `invalidate` is used directly, it must be called **after** committing the change to the source.
- If the datum does not tolerate these windows, this library is not the right one for it.

### 3.4 Accepted risks

Besides the windows of §3.3, these come from the previous plan and are still in force:

- **Valkey security:** values are stored in the clear, and whoever can write to the keys or the channel of this `prefix` can forge data or notices. It is limited with TLS and permissions (ACL) per service, at the charge of whoever operates Valkey.
- **Primary server failover in Valkey:** the last deletion may be lost, and the old value reappears up to `ttl`, and in `tiered` up to `ttl` + `localTtl`.
- **Values with lone UTF-16 characters:** protobuf stores them as `?`. It only affects values: keys with a lone *surrogate* are rejected (§2).
- **No external review of the code:** there is a single maintainer.

## 4. Decisions

**Decided by the maintainer:** A, B, C, D, E, F, G and H, and the rate limit (§1). A, B, C, D, F and H were confirmed on 2026-12-21, when task 1 was launched; E and G, the same day. There are no pending decisions.

**A. Notices: own pub/sub or GLIDE client-side cache: decided by the maintainer (2026-12-21).** Decision: **own pub/sub**.

| | Own pub/sub | GLIDE `serverAssisted` |
|---|---|---|
| `local` mode | Same L1 (Caffeine) in the three modes | Does not exist: Caffeine would be needed anyway |
| What it keeps in memory | Already decoded objects | Raw responses: decoded on each read |
| Changes made outside the library | Not detected | Detected |
| Notice traffic | Only that of this `prefix` | All the writes of the server; the filter by prefix is still open ([PR 7636](https://github.com/valkey-io/valkey-glide/pull/7636)) |
| Connection cut | Stale data up to `localTtl` | Empties the cache since 2.7.0 ([PR 7493](https://github.com/valkey-io/valkey-glide/pull/7493)) |
| Our code | Task 5 | Less code |

`serverAssisted` would be chosen if detecting external changes mattered more than read speed. It requires GLIDE 2.7.0 and RESP3.

**B. Plain Java classes in L2: decided by the maintainer (2026-12-21).** Decision: **not in the first version**. In Java, classes generated by `protoc` are used. Accepting any POJO would require another reflection library (`protostuff-runtime`, latest version from 2022), with field numbers tied to the order of declaration.

**C. A single module: decided by the maintainer (2026-12-21).** Decision: **yes**. The cost: the GLIDE JAR takes 44 MB and whoever only uses `local` also drags it in. If it is a nuisance, it is split later without changing the API.

**D. Dependency verification: decided by the maintainer (2026-12-21).** Decision: keep the SHA-256 checksums and remove the PGP signatures, their keyring and their scripts. Version 0.1.0 is published this way, with the dependencies verified with SHA-256 only.

**E. Writing to the source of truth: decided by the maintainer (2026-12-21).** `put` does not write to the source. The service is who defines the write, and afterwards L1 and L2 are invalidated with a notice over pub/sub (decision G).

**F. `remote` mode with Valkey down: decided by the maintainer (2026-12-21).** Decision: **go to the source without storing in memory**, unless whoever implements sets `outageTtl`. Whoever chooses `remote` usually does so for all instances to see the same thing. The cost: during the outage, the source receives all the reads; if it is an external API with a request limit, it is advisable to set `outageTtl`.

**G. `write` operation: decided by the maintainer (2026-12-21).** The library must know about writes in order to invalidate before the TTL expires. Its behavior is in §2.

**H. Composite keys: decided by the maintainer (2026-12-21).** Decision: `String`, `Int`, `Long` and `UUID` are converted on their own; for any other type, whoever creates the cache must give a `key` function.

```kotlin
caches.cache<UserKey, User>("users", key = { "${it.tenant}:${it.id}" }, source = { … }) { ttl = 10.minutes }
```

Without that function, the cache is not created. The `toString()` of an own class is not used, because it may change when editing it or include personal data, nor its protobuf bytes, because the encoding is not guaranteed to be stable. Two different keys must give different texts.

## 5. Tasks

One task = one branch from `develop` and one PR. Tests are written inside their task, before the code; the red-test phase, `verifyRedIsRed` and traceability disappear. It is finished when its tests and `./gradlew build` pass, the ABI dump is up to date and the commits carry `Signed-off-by`. If a datum is missing, this file is corrected in the same PR.

Nominal size: S = 0.5 person-days, M = 1, L = 2.5.

| # | Task | Depends on | Size |
|---|---|---|---|
| 1 | Cleanup | — | M |
| 2 | API and `local` mode | 1 | M |
| 3 | Automatic protobuf | 1 | S |
| 4 | `remote` mode | 2, 3 | M |
| 5 | `tiered` mode with pub/sub | 4 | L |
| 6 | Valkey down | 5 | L |
| 6.1 | Functional test with two instances | 6 | M |
| 7 | Java facade | 2, 3 | S |
| 8 | README and examples | 6, 7 | S |
| 9 | Publication of 0.1.0 | 6.1, 8 | L |
| 9.1 | GLIDE limit of requests in flight | 9 | M |
| 9.2 | Fixes before publishing 0.1.0 | 9.1 | M |
| 9.3 | Repository documentation in English | 9.2 | M |
| 10.1 | Deletion refused during the recovery | 9.3 | M |
| 10.2 | Old value after `write` in the same instance | 10.1 | M |
| 10.3 | Marks per key | 10.2 | M |
| 10.4 | Refusals in cluster with the configured host down | 10.3 | M |
| 10.4.1 | Deletions lost in cluster when another node is down | 10.4 | M |
| 10.5 | Minor fixes of the code | 10.4.1 | M |
| 10.6 | Tests and external project | 10.5 | S |
| 10.7 | Documentation | 10.6 | S |
| 11 | Recovery under sustained writes | 10.7 | M |
| 10.8 | Publication of 0.1.1 | 11 | S |
| 12.1 | Comparison with Valkey used directly | 10.8 | L |
| 12.2 | Listener and events of an outage | 12.1 | M |
| 12.3 | Event of the refused changes | 12.2 | L |
| 12.3.1 | Shared code before changing `write` | 12.3 | M |
| 12.4 | `write` returns the result | 12.3.1 | S |
| 12.5 | URL of Valkey and log of GLIDE | 12.4 | M |
| 12.6 | Real failover | 12.5 | M |
| 12.7 | TLS with a private CA and with a client certificate | 12.6 | L |
| 12.8 | Shorter README | 12.7 | M |
| 12.9 | Guard of the dependency verification | 12.8 | S |
| 12.10 | Publication of 0.2.0 | 12.9 | S |

They are run in order, one at a time. The detail and criteria of each are in §7.

Nominal total: 16 person-days (the sum of the table, tasks 1 to 9.3). With the factor 1.7 of the previous plan, about 27; that plan calculated 72 and 122. The estimate is not checked against tasks already done.

Tasks 10.1 to 10.8 and task 11 are version 0.1.1 (§7, task 10): 8.5 person-days more, not included in that total.

Tasks 12.1 to 12.10 are version 0.2.0 (§7, task 12): 14 person-days more, not included either.

**Short path:** after task 2 there is already a usable in-memory cache; after 6, the three complete modes.

Tests with a real Valkey use Docker and are two separate Gradle tasks: `valkeyTest` (§7, task 4) and `functionalTest`, with two complete instances (§7, task 6.1). Without Docker they fail, they are not skipped. Version 0.1.0 is not published without both green, nor before finishing tasks 9.1 and 9.2. The timing ones use `runTest` and a `Ticker` derived from its scheduler.

### 5.1 Already measured data that saves work

GLIDE 2.6.0 against Valkey 9.2.1, measured on 2026-11-28:

- `SET NX PX` returns `OK` the first time and `null` the second. `GlideString` keeps the exact bytes.
- `publish` receives the message first and then the channel.
- After a cut, the subscription recovers on its own and does not repeat messages.
- Log of GLIDE 2.6.0 (measured on 2026-12-30, each case in its own process): `Logger.setLoggerConfig` takes effect at once, also after a client was created, in every direction (level, file, another file, back to standard output). `OFF` writes nothing, not even with a server that refuses the connection. The files are `<name>.<date and hour, UTC>` in `glide-logs/` of the working directory, or in the directory of the variable `GLIDE_LOG_DIR` (a blank one, empty or only what Rust counts as white space (U+0085 included, U+001C to U+001F not), counts as not set); an absolute name is used as it is. GLIDE creates the directory of `GLIDE_LOG_DIR` if it is missing, also with `OFF` and with no file (measured). If the file cannot be created, the process aborts (exit code 134) at the first line, not at the call. With a `GLIDE_LOG_DIR` that cannot be used, GLIDE falls back to `glide-logs`, and it aborts only if it cannot create the file there either. A failed connection is logged about 2 s after it starts. With `INFO` it shows the addresses and the settings of the connection, without user or password, also when the password is wrong.
- GLIDE takes an IPv6 address with and without brackets.
- Above `inflightRequestsLimit` (1 000 if not set), the order fails with `RequestException` before being sent (measured on 2026-12-23, standalone and in cluster). A request holds its slot until it is completed by an answer or by `requestTimeout`; cancelling the returned `CompletableFuture` does not release it.
- GLIDE 2.6.0 does not keep the order of calls, not even of those made one after another from one thread (measured on 2026-12-23, Valkey 9.2.1): of 50 000 `SET` and `DEL` pairs of one key requested without waiting, 729 keys remained.
- Loading the `BaseClient` class loads the native library: `local` mode must not touch it, and it cannot be simulated with mockk.
- *Polling* and *callback* are not mixed: *callback* is used here, which must be brief and may run in parallel.
- Measured on 2026-12-26, GLIDE 2.6.0, Valkey 9.2.1, cluster of three primaries without replicas, `requestTimeout` of 1 s. With the configured node stopped, or another one, `ping()` and `ping(RANDOM)` answer in 0 to 19 ms, just after stopping and also in `CLUSTERDOWN`, which appeared between 20 and 25 s later. The orders to the keys of the stopped node expire; in `CLUSTERDOWN`, all of them do. With a `requestTimeout` of 5 s they do not expire: those of the stopped node end in `ClosingException` (about 1.3 s) and later in `RequestException` (about 2.6 s), and in `CLUSTERDOWN` all of them in `RequestException` (about 3.9 s), while `ping()` still answers. A `GET` of another key of the same slot ends like the orders of that slot. With the slots moved off the configured node before stopping it, the cluster stays `ok`, its orders work, and a `WRONGTYPE` gives `RequestException`. With all the nodes stopped, both `PING`s and every order fail with `RequestException` in at most 10 ms. Docker keeps accepting TCP on the published port of a stopped node, so a test needs a configured address that really refuses.
- Real failover, measured on 2026-12-30, GLIDE 2.6.0, Valkey 9.2.1, three primaries with one replica each on one machine, `cluster-node-timeout` of 3 s unless said. Times are counted from the kill or from the command. Primary killed: the replica is a primary and the cluster is `ok` after 4.6 to 5.4 s, and the instance is back in normal mode after 5.0 to 6.9 s. Meanwhile reads and changes fail with `TimeoutException` with a `requestTimeout` of 1 s, and with `ClosingException` with 5 s: both are outage mode. In `tiered` the notices arrive again after 5.1 to 6.8 s. No clear difference if the node that dies is the configured one. With the default node timeout of 15 s (one run): promotion after 21.3 s, normal mode after 23 to 25 s; one instance left the outage mode and entered it again several times until the promotion, as §3.2 describes for a cluster without replicas. `CLUSTER FAILOVER`: 0.7 to 0.9 s, with no error in GLIDE and no outage. A server that becomes a replica serves reads and accepts `PUBLISH`; `SET` and `DEL` end in `RequestException`. The instance does not enter outage mode. Changes lost: none among those counted (about 900 to 3 000 finished changes per run). The loss of §3.4 is real, though: if the replica is cut off before the primary dies, the deletions that the primary confirmed are lost every time, and the old value is back until its `ttl`.
- TLS of GLIDE 2.6.0 (measured on 2026-12-31, Valkey 9.2.1, standalone and cluster, `requestTimeout` of 1 s unless said). With the right CA, it connects standalone and in cluster, also with a file that holds several CAs. With a wrong CA, with no CA given, with another host name, with an expired certificate, with no client certificate, or with a client certificate signed by another CA: standalone, it gives `TimeoutException` with 1 s, and `RequestException` with 10 s, at about 6 s; in cluster, it fails at creation at once (the expired certificate was not measured in cluster). A key that does not match its certificate gives `RequestException` at once standalone, and fails at creation in cluster. A key that cannot be read (garbage, or encrypted) gives `RequestException` at once standalone, and fails at creation in cluster (tried there only with garbage). GLIDE quotes whole, as decimal bytes, any line that starts with `-----BEGIN` and is not only the marker, in its exception and, in cluster, also in its log, at the default level: a private key whose line breaks were lost (spaces, or literal `\n`), or a certificate and its key in one line, gets out that way. With well-formed PEM, neither the key nor the certificates are in the log with `INFO`. A CA that is not PEM, DER included, is accepted in silence, and then nothing is trusted. The CA given replaces those of the system (checked on Linux with `SSL_CERT_FILE`); a client certificate without a CA of its own works with those of the system. Keys accepted: PKCS#8, PKCS#1 and SEC1, unencrypted. In cluster, the certificate of each node must cover the address or name that the node announces: with a certificate that covers only the name of `host`, and nodes that announce their IP, the client is created but orders to the other nodes time out; with `cluster-announce-hostname` and `cluster-preferred-endpoint-type hostname` it works. `valkey-server` asks for a client certificate by default (`tls-auth-clients yes`).

**Prototype (2026-12-21, outside the repository):** the algorithm of §3 and the types of §2.1 worked in the three modes with in-memory L2 and bus. In 3 000 rounds that forced the race between load and `invalidate`, L1 was never left with an old value that was not also in L2; L2 kept the old value in 199. It is the second window of §3.3. It does not cover outage mode, real GLIDE, expiry times or `loadTimeout`.

## 6. What happens with what already exists

Nothing is deleted until task 1. Everything will stay in the git history.

### Kept

| What | Files |
|---|---|
| Open project | `LICENSE`, `NOTICE`, `CODE_OF_CONDUCT.md`, `CHANGELOG.md`, `bug_report.md`, `config.yml`, `CODEOWNERS`, `dependabot.yml` |
| Gradle base | *Wrapper*, `gradle.properties`, Spotless, Kover, ABI validation |
| Useful rules | In `build-logic`: SPDX header, personal data hygiene, safety and matrix of *workflows* and Java 11 bytecode, with their tests and their list `allowed-doc-hosts.txt` |
| Decisions | ADR 000, 004, 009, 010, 014, 031 and 032 |
| Test utilities | `assertThrowsSuspend`, `UserDto` |

### Adapted

| What | Change | Task |
|---|---|---|
| `smart-cache-core` | Renamed to `smart-cache`, the only module. Task 1 also removes the skeletons in this table: each task consults them with `git show 71f5797:<path>` and writes the simple version | 1 |
| Version catalog, `settings.gradle.kts`, `build.gradle.kts`, Kotlin convention, `.gitignore` | Only what one module uses; add Caffeine, protobuf and `.kotlin/` | 1 |
| `ci.yml` | JDK 11, 17 and 21; the `jackson3` and `verify` jobs out; also run on merge into `develop` | 1 |
| `verification-metadata.xml` and its script | Decision D | 1 |
| `CONTRIBUTING.md`, `SECURITY.md`, `MAINTAINERS.md`, PR template, `feature_request.md`, `check-ci-governance.sh`, `check-oss-docs.sh` and its test, ADR 007 and 027 | Remove references to the previous process | 1 |
| `SmartCacheApi.kt`, `Config.kt`, `Exceptions.kt`, `AsyncApi.kt` | Reduce to §2 | 2 and 7 |
| `CaffeineLocalCache.kt`; `SingleFlight` and `InvalidationTracker` of `InternalApi.kt` | Implement in their simple version | 2 |
| `L2Store` and `InvalidationBus` of `Spi.kt` | Become internal, without `deleteByPrefix` | 4 and 5 |
| `ValkeyConnection.kt`, `ValkeyPort.kt` | Reduced to `ValkeyConfig` and an adapter | 4 |
| `InMemoryL2Store`, `InMemoryBusHub`, `FaultyL2Store` | Internal test doubles, without their own module | 4, 5 and 6 |
| `FakeSourceOfTruth`, `VirtualClock`, `ManagerFixtures` | A single harness with a clock derived from `runTest` | 2 |

Red tests that are rewritten on the new API (the idea is useful; the code changes):

| Task | Tests |
|---|---|
| 2 | AT-K01, K03, K04, K05, K06, K07, K08, K14; AT-C01, C02, C03; INV-I6; UT-LOCALCACHE, UT-SINGLEFLIGHT, UT-TRACKER |
| 3 | AT-K11, UT-CODECS |
| 4 | AT-K15, K17 (unreadable bytes only), K18; INV-I8; CT-L2-IM |
| 5 | INV-I1b, CT-BUS-IM |
| 6 | AT-D01 |
| 7 | UT-JAVA-FACADE, AT-J05, J06, J07 |

Of them, AT-K05, AT-C02 and INV-I1b have the defects the audit found: they are fixed when rewriting them.

### Removed (task 1)

| What | Reason |
|---|---|
| Modules `bom`, `jackson2`, `jackson3`, `kotlinx`, `compression`, `opentelemetry`; and `valkey` and `testkit` after moving what is usable | A single module and a single format |
| `Events.kt`, `Stats.kt`, `Codecs.kt`, `SmartCacheDefaults.kt` and the rest of `InternalApi.kt` (coordinator, heartbeats, envelope, wire format, publisher) | Features out of scope |
| The other red tests and their fixtures: coordinator, publisher, envelope, wire and its corpus, profiles, compression, configuration by file, weight, degradation, `FAIL_CLOSED` | They test features out of scope |
| In `build-logic`: rules for several modules, POM, JAR size and red tests | They watched a structure that disappears |
| `check-traceability.sh`, `expand-gradle-trust.sh`, `flaky-check.sh` and their tests; PGP keyring | Previous process; decision D |
| `ACCEPTANCE-TESTS.md`, `TRACEABILITY.md`, `RISKS.md`, `unsigned-dependencies.md`, template `plan_defect.md` | Replaced by §3.3, §3.4, §4 and §5 |
| The 35 `PLAN-DEFECT` | See below |

**Open defects of the previous plan:** the nine pending ones (003, 004, 012, 014, 015, 024, 026, 027 and the assumptions of 006) and the notes (a) to (e) of the last state are closed without a decision, because what they discussed disappears. Only two leave something in force: 006 is resolved in §2 and decision H (`String`, `Int`, `Long` and `UUID` use `toString()`; the other types require `key`), and 012 in task 7 (the Java facade wraps an already created cache).

## 7. Detail of the tasks

The headings use the word "Task" because the orchestrator needs it to extract each section. **Before starting any of them, read §1 to §4 of `PLAN.md` and `CLAUDE.md`**: the contract is there and is not repeated here.

### Task 1: Cleanup

**Goal:** leave a single module that compiles and without remains of the previous plan. It implements no cache function.

**Steps**
1. In §4, mark A, B, C, D, F and H as decided by the maintainer, with the day's date.
2. Rename `smart-cache-core` to `smart-cache` with `git mv`. Remove the other modules from `settings.gradle.kts` and from disk.
3. Delete what is listed in §6, "Removed", and the skeletons of "Adapted". In the module, `SmartCacheException` and `LoadTimeoutException` remain as code, and `assertThrowsSuspend` and `UserDto` in `src/test`, with a minimal test of each utility that remains.
4. Dependencies, in the catalog: Caffeine 3.3.1, `kotlinx-serialization-protobuf` 1.11.0, `protobuf-java` 4.36.2, `kotlinx-coroutines-core-jvm` 1.11.0 and GLIDE 2.6.0, plus those for tests. Caffeine, kotlinx and GLIDE go as `implementation`; `protobuf-java`, as `compileOnly` and `testImplementation`. The Kotlin serialization plugin is applied only to compile tests.
5. Dependency verification (decision D), at the root and in `build-logic`: regenerate with `--write-verification-metadata sha256`, `verify-signatures` at `false`, without keys or keyrings. Adapt `check-gradle-verification.sh`, its test and ADR-027. Check the checksums of the new dependencies against those Maven Central publishes.
6. Kotlin convention: remove red tests, `testFixtures`, `integrationTest` and `acceptanceTest`. `checkKotlinAbi` becomes part of `check`.
7. `build-logic`: keep `AtOs02`, `AtOs08`, `AtOs09`, `AtOs10` and `AtM09`, adapted to one module, and delete the rest with their rules.
8. CI: `build` with JDK 11, 17 and 21; `build-logic` tests and scripts inside the `ci` job; run on PR and on `push` to `develop`. `codeql` and `dependency-review`, the actions pinned by SHA and the minimal permissions are kept.
9. Documents: update those of "Adapted". The PR template reflects the criteria of §5. `SECURITY.md` points to §3.4. Add `.kotlin/` to `.gitignore`. Remove the opening note of `PLAN.md` about red controls.

**Done when**
- `./gradlew clean build`, `./gradlew -p build-logic cleanTest test`, `scripts/check-*.sh` and `scripts/test/*.sh` pass.
- `./gradlew projects` shows a single module and no file of "Removed" exists.
- `git grep -nE 'TODO\("T-|PLAN-DEFECT|ACCEPTANCE-TESTS|verifyRedIsRed'` only returns lines of `PLAN.md`, `CLAUDE.md` or the ADRs.

**Do not touch:** `.claude/`, the files ignored by git and the history.

### Task 2: API and `local` mode

**Goal:** a usable in-memory cache, with the definitive contract.

**Files:** `SmartCaches.kt`, `SmartCache.kt`, `CacheOptionsBuilder.kt` (`CacheOptions.kt` is left for the Java class of task 7) and, in `internal/`, `LocalCache.kt` (Caffeine), `SingleFlight.kt`, `Marks.kt`, `CacheRuntime.kt` (clock, *dispatcher*, *executor* and test checkpoints) and `DefaultSmartCache.kt`. They may be merged if they end up small.

**Detail**
- Signatures of §2.2, without `remote`, `tiered` or `asAsync`. The `inline` function calls another `@PublishedApi internal` one that receives the `KType`s.
- Caffeine with variable expiry per entry (`expireVariably`): tasks 5 and 6 store with different expiries. The `Ticker`, the *dispatcher* and the test checkpoints come in through an `internal` constructor.
- The load runs in its own *scope* with `SupervisorJob`, which `close()` cancels.
- `loadTimeout` is turned into `LoadTimeoutException` before reaching the waiter: `TimeoutCancellationException` would look like a cancellation of its own.
- `write` invalidates inside `NonCancellable`. If the write fails and the invalidation too, the second error is added with `addSuppressed`.
- `localTtl` and `outageTtl` are rejected in `local`.
- `SmartCacheException` has today no one-argument constructor that Java can use (`@JvmOverloads` is missing). It is fixed when reducing the API to §2.2; task 7 checks it from Java.

**Tests**
- A `get` without the datum queries the source and the next one does not. 1 000 simultaneous reads of a key do a single load.
- `null` and an exception from the source are not stored, and the next `get` queries it again.
- `loadTimeout` expires: all receive `LoadTimeoutException` and the key is left free.
- Cancelling one of the waiters affects neither the rest nor the load.
- It expires when `ttl` is reached and not before. `maxEntries` is respected.
- An `invalidate` during the load prevents storing. A read after the `invalidate` does not join the earlier load.
- `write` runs the write once, returns its result and invalidates all its keys if it ends well, fails or is cancelled. It keeps the original error.
- `put` during a load beats the load.
- Keys: the four direct types, a composite one with `key`, and rejection without it.
- Invalid options, names and repeated names are rejected. Repeated `close()` and later use.

**Done when** the tests and `./gradlew build` pass, and the ABI dump matches §2.2.

### Task 3: Automatic protobuf

**Goal:** convert values to bytes and back without the user writing a codec (§2.1).

**Files:** `internal/ValueCodec.kt`.

**Detail**
- An `internal` function receives the `KType` and returns the codec, or throws `IllegalArgumentException` with the two valid options and the name of the type.
- Order: `String` and `ByteArray`; `protoc` class (`MessageLite`, with the *parser* of `getDefaultInstance`); kotlinx serializer.
- `protobuf-java` may not be in the application: it is detected without causing `NoClassDefFoundError`.
- It is not connected to any cache yet: task 4 does that. `local` never uses it.

**Tests**
- Round trip of each type of the table of §2.1, of `List<User>` and of a class with a nullable property. `Timestamp`, included in `protobuf-java`, serves as the `protoc` class.
- A new field with a default value is read in both directions.
- A type not accepted is rejected. Unreadable bytes produce an error that does not contain the bytes.
- It works without `protobuf-java` on the *classpath*.

**Done when** the tests and `./gradlew build` pass.

### Task 4: `remote` mode

**Goal:** store in Valkey, without local memory.

**Files:** `ValkeyConfig.kt` and, in `internal/`, `L2Store.kt` (port), `GlideL2Store.kt` (the only file that uses GLIDE until task 5), `RemoteSmartCache.kt` (the cache of `remote`; task 5 merges it with `DefaultSmartCache` or reuses it) and `ManagedCache.kt` (what `SmartCaches` asks of each cache). In tests, an in-memory `L2Store` with programmable failures and, in `src/valkeyTest`, the Docker helper (`Docker.kt`).

**Detail**
- Port: read, write with TTL and with or without `NX`, delete and close. All `suspend`.
- *Standalone* and cluster according to `cluster`. TLS on unless `withTls(false)`. The client is created when calling `remote`.
- If Valkey does not answer, at startup or in an operation: §3.2 (task 6). If it refuses an order: §3.1.
- A type not accepted by §2.1 is rejected when creating the cache.
- The value codec is built once per cache, when creating it, not on each operation.
- `ByteArray`s are not copied: the KDoc documents that they must not be modified after `put` or after reading them.
- `valkeyTest`: Gradle task with its own *source set*, outside `check`. It uses Docker with the official image `valkey/valkey` 9.2.1, pinned by *digest*, and calls the `docker` command from a test helper, without new dependencies.
- The helper starts a single server or a cluster of three primaries, and knows how to stop it and start it again with the same data (`appendonly yes`), on the same port or on another free one. It publishes only on free ports of `127.0.0.1`. The cluster goes in a single container, with the same ports inside and outside, so that the addresses the nodes announce work from the machine.
- The containers carry a label of their own for the run and are always deleted, also if the test fails. No other container, image or volume is touched.
- CI: job `valkey` with JDK 21, which runs `valkeyTest` with the Docker of the *runner*. It is added to `needs` of the `ci` job.
- In `ci.yml`, the `ci` job ran `./gradlew classes` before the `build-logic` tests because AT-M09 reads the compiled bytecode: an order dependency that was not visible. Done: that step was removed and the `test` task of `build-logic` compiles the module first (`compileModuleForBytecodeTest`).
- `ValkeyConfig` only exposes `host`, the `with...` and `toString()`; its fields are `internal`. A user without a password cannot be set. `remote` waits up to 30 s to connect (a client that connects afterwards is closed) and, if it throws, `SmartCacheException` carries the class name of the GLIDE error, never its message. `outageTtl` is validated (> 0 and ≤ `ttl`). A wrong password throws at startup (§2, "Startup").

**Tests**
- With doubles: it loads once and the second read comes out of L2; `NX` that finds another value returns what was loaded and does not overwrite it; unreadable bytes are reloaded and overwritten; a value that cannot be encoded is returned without being stored; exact format of the key in Valkey.
- With a real Valkey, standalone and in cluster: write, read, `NX`, expiry and deletion. Two instances share the datum.
- `toString()` of `ValkeyConfig`, the logs and the exceptions do not show the password, not even with a wrong one.
- Creating a `local` cache does not load the `BaseClient` class.

**Done when** `./gradlew build` and `./gradlew valkeyTest` pass.

### Task 5: `tiered` mode with pub/sub

**Goal:** L1 and L2 together, with a notice to the other instances.

**Files:** in `internal/`, `InvalidationBus.kt` (port), `GlideInvalidationBus.kt` and `InvalidationMessage.kt`. In tests, an in-memory bus that allows losing, delaying and duplicating messages.

**Detail**
- Channel and message of §3. On reading it, it is split into three parts at most: the key may contain line breaks.
- `originId` is a UUID per `SmartCaches`. A single channel for all its caches.
- *Callback* is used, never *polling*. Check in GLIDE 2.6.0 whether one same client can subscribe and send commands; if not, two clients. Done: with RESP3 a single client does both things (`GlideInvalidationBusTest` proves it, standalone and in cluster), and `tiered` uses one per instance.
- `tiered` does not finish starting until it has the subscription active.
- The notice is sent after writing or deleting in L2. A refused notice is logged and does not make the operation fail; one without an answer enters outage mode (§3.1).
- L1 stores with `localTtl`.
- With unreadable bytes in L2, a load does `SET` without `NX` and may overwrite a `put`. It happens with a `put` from another instance B (the marks are not shared and in `remote` there are no notices) and also with one from the same instance: the `put` increments the mark before its `SET`, but a load that already checked its mark and has not yet sent its `SET` (between the check and the send) overwrites it after the `put`. A regression test with a checkpoint before the `SET` of the load pins it, in `remote` and in `tiered` (in `tiered`, L1 does not store that value because the mark changed). GLIDE 2.6.0 accepts `SET … IFEQ` with its typed API (`conditionalSetOnlyIfEqualTo`), but it requires Valkey ≥ 8.1 and is not adopted. Decided by Edgar: the window is accepted and §3.3 bounds it. Task 10.2 closed the case of the same instance; the one between instances stays.
- `loadTimeout` measures only the source. Before and after it, a load is bounded only by GLIDE's `requestTimeout`. The `GET` to L2 in `tiered` must keep that limit: no call to L2 without a limit, and `requestTimeout` is not replaced.
- In `SmartCaches.remote`, if building `SmartCaches` or its *runtime* fails after `connect` succeeds, the client is not closed. Close the store on that path when touching that constructor. Done, in `remote` and in `tiered`.

**Tests**
- With doubles: a `write` or `invalidate` on A deletes L2 and the L1 of A and of B, and the next `get` on B queries the source. `put` on A makes B read the new value.
- One's own notice, a malformed one or one of an unknown cache is ignored. A duplicated one does no harm.
- A notice during the load prevents storing in L1, forced with a checkpoint at each step of §3.
- A lost notice leaves the stale datum at most `localTtl`.
- Two simultaneous `put`s do not leave in L1 a value different from that of L2.
- With a real Valkey, standalone and in cluster: two instances; and they keep receiving notices after `CLIENT KILL TYPE pubsub`.

**Done when** `./gradlew build` and `./gradlew valkeyTest` pass.

### Task 6: Valkey down

**Goal:** the behavior of §3.2, in `tiered` and `remote`. It replaces the provisional one of task 4.

**Files:** in `internal/`, `OutageMode.kt` (state, pending keys and recovery) and its use in `RemoteSmartCache.kt` and `SmartCaches.kt`, which serve `remote` and `tiered` since tasks 4 and 5. `GlideErrors.kt` classifies the GLIDE errors and runs the TCP probe of the seeds.

**Detail**
- One state per `SmartCaches`, shared by its caches. The pending ones are a set of (cache, key).
- Connection errors and expiries enter outage mode. A data or permission error does not: it is logged and treated as a failure of that operation.
- Noting a pending one and switching to normal mode use the same lock. Valkey and the source are not called with the lock held.
- A `put`, `invalidate` or `write` whose order to L2 expires is left pending: it may or may not have been applied.
- Startup with Valkey stopped: it enters outage mode and keeps trying to connect. A wrong password or configuration throws. Check that GLIDE tells them apart; if not, stop and consult Edgar.
- A single notice in the log on entering and another on leaving.
- `L2StoreException` keeps only the class name: connection or expiry errors must be told apart from data or permission errors with a field filled in when translating the GLIDE errors, not by comparing names.
- The `L2Store` port has no connection probe for the check every 5 s: add it.
- `GlideL2Store` rethrows any `CancellationException`, also that of a `CompletableFuture` cancelled by someone else. It must rethrow it only if the coroutine is cancelled; if not, translate it to `L2StoreException`.
- Outage mode depends on `requestTimeout` being finite, so that no operation waits for Valkey without limit: keep it validated > 0 and never without limit.
- Every increment of `marks`, that of the recovery included, is done under the lock of its mark. In the recovery: increment all the `marks`, each under the lock of its mark, and then empty the memory. The other way round, a load of the outage that checks its mark still unchanged stores between the emptying and the increment, and its value survives.
- Rule of task 5: in `tiered` and in normal mode, L1 stores a loaded value only if L2 has it (not if Valkey refuses the `SET` or if `NX` finds another value). It does not hold in outage mode: §3.2 stores in L1 with `outageTtl`.
- The checkpoints do not mean the same in each mode: `beforeStore` goes before the `SET` in L2 in `remote` and `tiered` (in `local`, before storing in L1); `afterStore` goes after the `SET` in `remote` and after storing in L1 in `tiered`, where it does not run if the `SET` did not write. Tests that force a step use a point with the same meaning in both modes (for example, one of their own for the `SET` in L2).

**Tests**
- With doubles and virtual time: `tiered` reads and writes in memory, and expires at `outageTtl`. What was already in L1 keeps `localTtl`.
- In outage mode Valkey is not called except for the probe every 5 s.
- On return: the pending ones are deleted from L2, the notice is sent and L1 is emptied, in that order. The next `get` queries the source.
- A load started during the outage stores nothing afterwards. A `write` at each step of the recovery does not lose its key.
- If the recovery fails, it stays down and keeps the pending ones. On going over 100 000, it warns in the log and does not grow.
- `remote` without `outageTtl` always goes to the source with a single load; with it, it behaves like `tiered`.
- With a real Valkey: stop and start the server with two instances, and start the application with the server stopped.

**Done when** `./gradlew build` and `./gradlew valkeyTest` pass, and no mention of the provisional behavior remains.

### Task 6.1: Functional test with two instances

**Goal:** check the library as a service would use it: two processes, a real Valkey and an external API. It is a requirement to publish 0.1.0.

**Files:** *source set* `functionalTest` with its Gradle task, outside `check`. It reuses the Docker helper of task 4 (`src/valkeyTest/.../Docker.kt`: `StandaloneValkey.restart(onPort)`, `Docker.freePort()` and `awaitCondition`); `functionalTest` must be able to see it, associating its compilation with that of `valkeyTest` or moving the helper to a shared *source set*. It does not change the code of the library: if a failure appears, the test that reproduces it is written and it is fixed in this same branch.

**Detail**
- **Fake API:** a JDK `HttpServer` inside the test, with one value per key. It accepts GET and POST, counts the reads per key and can delay responses.
- **Instance:** a minimal application in `tiered` mode, with `get` and `write` against the fake API. The test starts two Java processes, A and B, and talks to them over HTTP on `127.0.0.1`. They are separate processes so that one can really be killed.
- **Times:** `localTtl` and `outageTtl` are chosen per scenario. Where a notice or the recovery is checked they are much longer than the maximum wait, so that expiry does not hide a failure. That is why each instance has two caches: one with a memory of 3 s (the expiry of scenario 4) and another of 20 min (everything else). Scenarios 4 and 5 are a single test, because 5 continues the outage of 4.
- **Waits:** a condition is polled up to a maximum deadline, with a clear error message. No fixed pauses and no repeating the test until it passes.
- Each scenario uses new keys. Processes and containers are always closed.
- CI: it runs in the `valkey` job, after `valkeyTest`.

**Tests**
1. **Cold and hot read:** the first read on A queries the API once. The second on A and the first on B do not query it.
2. **Write in one and read in the other:** with the datum in the L1 of both, a `write` on A makes B return the new value because of the notice, before `localTtl`.
3. **Burst on one key:** 200 simultaneous reads of an absent datum, split between A and B, with the API delayed. All receive the value and the API receives at most one read per instance.
4. **Valkey switched off:** A and B keep answering. A `write` on A reaches the API and A returns the new value. B may keep the old one until its memory expires, and afterwards reads the new one from the API.
5. **Valkey recovered:** before A can reconnect, the test starts Valkey with the data from before the outage on another free port, which A and B do not use, confirms that the old value of the key written in scenario 4 was still stored and stops it; without that it would prove nothing. This way the read does not compete with A's recovery, which deletes its pending ones. Only then does Valkey come back, with that data, on the port of A and B. The test does not read on B until it checks that the key is no longer in L2, that is, until A has recovered and run its `DEL`: if B recovered first and missed A's notice while resubscribing, it would read the old value from L2 and keep it during `localTtl`. Afterwards, A and B return the new one, and a later `write` on B notifies A again.
6. **Restart of an instance:** with Valkey running, A is killed without closing it. B keeps working. A starts again, reads from L2 without querying the API and receives the notices from B.

**Out of this test:** load, performance and cluster, which `valkeyTest` already covers. Killing an instance during the outage is not checked either: losing its pending keys is an accepted limit (§3.2).

**Done when** `./gradlew build`, `./gradlew valkeyTest` and `./gradlew functionalTest` pass, also in CI.

### Task 7: Java facade

**Goal:** use everything from Java without Kotlin types.

**Files:** `SmartCachesAsync.kt`, `SmartCacheAsync.kt` and `CacheOptions.kt`, in the same package as the rest and with the signatures of §2.2.

**Detail**
- It wraps `SmartCaches` and repeats no logic. The `Class<K>` and `Class<V>` are turned into `KType`.
- The error arrives as the cause of `CompletionException`, without made-up `CancellationException`s.
- The Kotlin `Duration`s and the constructors Java cannot use are hidden with `@JvmSynthetic`.
- The tests with JDK 11 and 17 have never been run locally (task 1 could only test 21): they are confirmed in CI.
- It is checked from Java that `SmartCacheException` can be built with a single argument (see task 2).

**Tests** (written in Java, in `src/test/java`)
- The Java examples of §2, in the three modes with doubles.
- The source's exception arrives as cause. A source that throws before returning the `CompletionStage` is treated the same.
- Cancelling the future of a `get` does not cancel the shared load. Cancelling a `write` invalidates anyway. Cancelling the future of `invalidate` or `put` as soon as it is received does not prevent the order, in the three modes and in outage mode.
- A class generated by `protoc` in `remote`. A POJO is rejected in `remote` and accepted in `local`.

**Done when** `./gradlew build` and the tests with JDK 11, 17 and 21 pass.

### Task 8: README and examples

**Goal:** that someone gets started in five minutes.

**Detail**
- README in English: what it is, installation, one example per mode in Kotlin and in Java, `write` versus `invalidate`, what happens with Valkey down, guarantees of §3.3 and risks of §3.4 in plain language, and how to evolve a stored class.
- Brief comparison with JetCache, Redisson and the GLIDE client-side cache. Each datum is checked in their official documentation that day and links to it. The new domains are added to `allowed-doc-hosts.txt`.
- The examples live in `src/test` as tests; a check ensures that the text of the README matches them.
- Say that `kotlinx-serialization-protobuf` is experimental according to its documentation.
- Explain in the README that renaming a subclass of a `sealed` class, or reordering fields without `@ProtoNumber`, changes the stored format.
- Warn that loads run by default on `Dispatchers.Default`: a blocking source (JDBC, a blocking HTTP client) occupies its threads. It must be wrapped in `withContext(Dispatchers.IO)` or use a non-blocking client. `loadTimeout` releases the key anyway, because its timer runs on a thread of its own.
- Say that GLIDE's native *logger* writes to standard output and may show addresses, and that whoever uses the library configures it with `glide.api.logging.Logger`: the library does not change it. The check that the password does not leak covers GLIDE's default log level; whoever turns on its debug or trace log does so under their own responsibility.
- Warn that `withTls(false)` with a password sends the password in the clear.
- With a cluster primary down, the instance may alternate between normal and outage mode every 5 s: it empties L1 on each round and writes two log lines per round (§3.2).
- During the normal restart of a cluster started down, the "this is not an outage, check credentials and configuration" `WARNING` may appear once, if a seed accepts TCP before the cluster is ready. The instance keeps retrying.
- The ACL permissions §2 asks for.
- Java section of the README:
  - From Java, `source` and the block of `write` run on library threads (`Dispatchers.Default`) and must not block; blocking work goes to an *executor* of its own.
  - With `-ea`, the error may arrive as a copy of the same class whose cause is the original: compare by type or walk the causes.
  - Cancelling the future of `write`/`writeAll` cancels it at once for the caller, but the invalidation happens when the consumer's stage ends; if that stage never ends, nothing is invalidated. `close()` with a pending stage may not send the `DEL` (L2 keeps the value up to `ttl`).
- Correct the KDoc of `maxEntries` in `CacheOptionsBuilder.kt` ("`remote` keeps no entries in memory" is no longer true with `outageTtl`) and the comment of `GlideErrors.kt` that cites the report of task 6, which is not versioned.

**Done when** the examples run in `./gradlew build` and `check-oss-docs.sh` and the `build-logic` tests pass.

### Task 9: Publication of 0.1.0

**Goal:** leave the version ready. **Edgar does the publishing, making the repository public and creating the tag**, after task 9.1.

**Decided by Edgar**
- It is published from Edgar's machine. There is no provenance attestation of the build: `SECURITY.md` does not promise it and the verification is the GPG signature.
- Gradle's `maven-publish` and `signing`, and upload of the *bundle* from the Central Portal web. No community *plugins* or new dependencies.
- Coordinates: `io.github.edgar2701:smart-cache:0.1.0`. The package of the code is still `io.github.edgar2701.smartcache`.
- 0.1.0 goes out with the dependencies verified with SHA-256 only (decision D), without Dokka, without SBOM and with the current versions of the dependencies.
- The identity of the key that signs GLIDE 2.6.0, without an official source, is also accepted for 0.1.0. Its maintainers will be asked to publish the fingerprint (ADR-032); 0.1.0 does not wait for the answer.

**Preparation by the agent, on the branch**
- On fixing `group` and version, `README.md` (coordinates and status) and `ReadmeTest` stay coherent. Today, changing only `smartcache.group` leaves `:smart-cache:test` `UP-TO-DATE`: the values of `gradle.properties` must be an input of the `test` task.
- `maven-publish` and `signing` with the credentials outside the repository. POM with license, SCM and developer with a *noreply* address. Sources and documentation JARs (the latter, without generated documentation: a `README.txt` that refers to the sources, because Dokka would be a new dependency).
- The *bundle* is built with `releaseBundle`, with `gpg` and `gpg-agent`; the only publishing repository is a directory under `build/`. Its test is `scripts/test/test-release-bundle.sh`; that of the external project, `release/consumer-check/run.sh`. Before uploading and after publishing, `release/verify-signatures.sh` checks that the key of `SECURITY.md` signs (test: `scripts/test/test-verify-signatures.sh`). Edgar's steps are in `docs/publishing.md`.
- Review the versions of GLIDE, Kotlin and kotlinx, and propose changes if there are relevant fixes.
- Also review the version of the Kover plugin: the current one causes the Gradle warning `Configuration.setVisible(boolean)`, which is removed in Gradle 11. Find a version that fixes it.
- Cross-check the identity of the signers of the runtime dependencies, which ADR-032 left not cross-checked; the result is noted in it.
- Publish to a local repository and use it from a clean external project, in Kotlin and in Java, in the three modes.
- `CHANGELOG.md` and a list of manual steps for Edgar: public repository, protection of `main` and pending checks of ADR-031, keys, publication and tag. The manual checks of `docs/publishing.md` replace `scripts/verify-repo-protection.sh`, which does not exist.

**Done when** `valkeyTest` and `functionalTest` pass on the commit that is going to be published, the external project works with the local version and Edgar has the list. After publishing, it is repeated with the version from Maven Central.

### Task 9.1: GLIDE limit of requests in flight

**Goal:** that §3.1 holds also under load. It is a requirement to publish 0.1.0. It goes in its own branch, after merging task 9.

**The failure** (measured with GLIDE 2.6.0 and Valkey 9.2.1, in `remote`): above its limit of requests in flight, GLIDE refuses the new ones with `RequestException`, which today is treated as an order refused by Valkey. With Valkey hung and 2 000 reads at once, a `write` threw `SmartCacheException`, the key was not left pending and L2 kept the old value. With Valkey healthy, of 3 000 `invalidate` at once 179 failed, and of 6 000, 496; with 500 and 1 500, none. Each refused load writes up to two log lines.

**Files:** in `internal/`, `GlideL2Store.kt` and `DefaultSmartCache.kt`; also, `SmartCache.kt`.

**Detail**
- Keep the simultaneous requests in `GlideConnection.call` below GLIDE's limit, which is set explicitly. After waiting for a turn, look at outage mode again, so that queued operations do not each wait for an expiry. Only raising the limit is not enough: it moves the threshold.
- If a deletion is still refused, the key is left pending. GLIDE uses the same error type as for a permissions refusal and the message is not read: if meeting it forces changing §3.1, §3.2 or §3.3, ask Edgar first.
- `ttl = Duration.INFINITE` is rejected when creating the cache with `IllegalArgumentException`: today it is accepted and cannot work in L2 (reasoned, not measured).
- The KDoc of `write`, `invalidate` and `put` says that they throw `SmartCacheException` when Valkey refuses the order and, in `write`, that the block has already run.
- Done: the limit is described in §3.2. Measured with Valkey hung and `requestTimeout` of 1 s, standalone and in cluster: 2 000 reads, a `write` among them or 6 000 `invalidate` end in a little more than 1 s, with a single log line on entering outage mode.

- **Pending, unresolved:** in the first run of `valkeyTest` of this task, the cluster of `ReadmeAclTest` (today `PermissionsAclTest`) did not become healthy in 90 s (node on port 38133); the next one passed. The other ports and the node logs were not saved. Two ports 10 000 apart (one is the bus port of the other) reproduce the symptom, and the test helper no longer chooses them, but it is a demonstrated possible cause, not the proven cause of that failure. 60 startups with random ports did not repeat it. If it reappears, the test message brings the ports and the node logs.
- **Open minor findings:** they are in task 10. The mark of a load that is not read again after waiting for a turn is fixed in 10.2.

**Tests**
- `valkeyTest`, in `remote` and `tiered`, with Valkey healthy: an order cancelled while waiting for a turn reaches Valkey, and `close()` sends those in the queue; with Valkey hung, `close()` ends and warns once.
- `valkeyTest`, in `remote` and `tiered`, with Valkey hung under load: a `write` in the middle of 2 000 reads ends without error and, on recovering, L2 does not keep the old value.
- `valkeyTest`, in `remote` and `tiered`, with Valkey healthy: in a burst of 6 000 `invalidate` none fails.
- `ttl = Duration.INFINITE` is rejected.

**Done when** `./gradlew build`, `./gradlew valkeyTest` and `./gradlew functionalTest` pass. The version that is published is a commit that already includes it.

### Task 9.2: Fixes before publishing 0.1.0

**Goal:** fix what came out when integrating the library in another project and the minor findings of the reviews that affect whoever uses it. It is a requirement to publish 0.1.0. The *bundle* already validated on Central is discarded (*Drop*) and `docs/publishing.md` is repeated from step 7.

**Extension by Edgar (before publishing):** A) README section about calls from blocking code (point 5) and `write` example that catches the exception (point 7); B) *Before production* list and how to test a `tiered` cache, with a verified example; C) README reordered, with quick start first and clusters, permissions and comparison in `docs/cluster.md`, `docs/permissions.md` and `docs/comparison.md`, with `ReadmeTest` over all of them; D) `InvalidationFailedException`, without `result`.

**Result.** Points 1 to 4 were reproduced and are fixed; A to D, done. For point 1, the cause was the hypothesis: on releasing the client, GLIDE empties the current subscriptions, keeps the desired one and tries to resubscribe. Without the `UNSUBSCRIBE` permission an `ERROR` line remains per close (documented).

**Round 2 (Edgar):** fixed the *standalone* startup with `requestTimeout` ≥ 3 s and Valkey refusing the connection, which threw instead of starting in outage mode (§2); `UNSUBSCRIBE` is now in the example `ACL SETUSER`; the `write` examples only catch the exception if their block ended; and a Java `write` whose *future* already completed (`orTimeout`) logs the refused deletions.

**Found while doing it, not fixed:**
- Whoever waits with `runBlocking` on all the threads of `Dispatchers.Default` leaves the loads unstarted, and `loadTimeout` does not fire: the call does not end. The README warns about it.

**Reviewers:** the task's, `cache-consistency-reviewer`, `ecc:silent-failure-hunter` and `ecc:security-reviewer`.

**Code.** Each point is first reproduced with a failing test; if it is not reproduced, it is noted here and nothing is changed.

1. **GLIDE `ERROR` on each close of `tiered`**, with Valkey healthy: `Failed to subscribe Exact channels: Internal client has been dropped`, on standard output. It reproduces with `SmartCaches.tiered(config, prefix).use { Thread.sleep(1000) }`. Cause not investigated; hypothesis: `GlideConnection.close()` closes the client with the subscription active. If it cannot be avoided without changing the application's GLIDE logging, it is documented in the README.
2. **`ValkeyConfig.withRequestTimeout` with a huge negative duration** throws `ArithmeticException` instead of `IllegalArgumentException`: `requestTimeoutMillis` is computed before the `require`.
3. **`internal` getters of `ValkeyConfig`, password included**, visible from Java with their mangled name. Hide them with `@get:JvmSynthetic`, without changing the public API, and test it from Java.
4. **Failures not logged in a cancelled *future*** (`internal/OutageMode.kt`): an `invalidate` or `put` order that ends immediately with a JVM `Error` leaves no log, and neither does the cancellation that arrives between the check and the delivery of the result. No real case with GLIDE is known.

**Documentation** (in English, in `README.md`)

5. The caller must not wait blocked (`runBlocking`, `join()`) on the threads the source uses: with 100 calls on `Dispatchers.IO`, 64 failed with `LoadTimeoutException`; from Java, the same with the source's *executor*. Give the source its own threads (`Dispatchers.IO.limitedParallelism(n)` or an *executor* of its own).
6. How to send the library's log to SLF4J: `org.slf4j:slf4j-jdk-platform-logging`, a dependency of whoever uses the library, not of the library.
7. Example of `write` when Valkey refuses the deletion: save the result inside the block, because `write` throws even if the block ended.
8. Valkey database 0 is always used.
9. In Kotlin, the block of `write` runs in the caller's coroutine.
10. In the examples with an ACL user, an undefined `System.getenv("VALKEY_PASSWORD")` gives an unclear `NullPointerException`: show the configuration error explicitly.

**Publication**

- If it is published another day, change the date of 0.1.0 in `CHANGELOG.md`, and note in it what changes for whoever uses the library.
- The tag `v0.1.0` goes on the commit of `main` from which the new *bundle* is built.

**Round 3 (Edgar: the known minor findings go into 0.1.0):** `TwoInstancesExample` fails with `IllegalStateException`, also inside a `launch`, and loads in both instances; the `write` examples log the exception; `close()` leaves a `DEBUG` line if the removal is not confirmed; a notice lost after `close()` is logged; the KDoc of `ValkeyConfig` says it should not be serialized; the `valkey` job of CI runs the external project with Kotlin 2.2 (2.2.0 passes and 2.1.0 does not compile, measured); the README says which options each mode rejects. It does not change which options each mode accepts, and the limit of the waiting queue and merging repeated `DEL`s are still undecided (Task 9.1).

**Last fix:** the *standalone* startup with Valkey hung and `requestTimeout` of 2 s or more threw at 2 s instead of starting in outage mode; fixed with the client's `connectionTimeout` (§2). From there on, only a Critical or a data loss stops 0.1.0.

**Left for after 0.1.0:** it is in task 10.

**Done when** the commands of `CLAUDE.md` and the external project (`release/consumer-check/run.sh`) pass, and the README covers points 5 to 10.

### Task 9.3: Repository documentation in English

**Goal:** that what is versioned is in English. It starts when the PR of task 9.2 is merged and ends before building the *bundle* (decided by the maintainer, 2026-12-24).

**Scope:** only translate, and change the language rule in `CLAUDE.md`. No rules, decisions or code are changed, and the history is not rewritten. Summaries to the maintainer stay in Spanish.

**Files** (list obtained by automatic search; it must be reviewed): `PLAN.md`, `CLAUDE.md`, `.claude/agents/cache-consistency-reviewer.md`, `docs/publishing.md`, `docs/adr/*.md` (content and names), and the comments and messages of `.github/workflows/ci.yml`, `.github/dependabot.yml`, `.github/CODEOWNERS`, `.gitignore`, `gradle.properties`, `gradle/libs.versions.toml`, `docs/plan/allowed-doc-hosts.txt`, `build-logic/` and `scripts/`.

**Done when** the commands of `CLAUDE.md` pass, the links still resolve and the checks that read those documents still require the same.

### Task 10: Version 0.1.1

**Goal:** fix the cases in which 0.1.0 serves stale data or loses loads for longer than it should, and close the minor findings left from 0.1.0. It is a patch: the public API and the ABI dump do not change. It is done in tasks 10.1 to 10.7, 11 and 10.8, in that order, each with its branch and its PR. The contract of §2 and §3 is changed inside the task that changes the behavior, not before.

**Origin:** the audit of the tag `v0.1.0` (2026-12-24) and the findings left open by tasks 9.1 and 9.2. The audit reproduced the failures of 10.1 to 10.4 and point 1 of 10.6; its tests are not in the repository, so `probador` writes them again. The points of 10.5 were only seen by reading the code: each is first reproduced with a failing test; if it is not reproduced, it is noted here and nothing is changed.

**Stays out of 0.1.1**
- TLS with a private CA or a client certificate (0.2.0, §8): they add public API. 10.7 documents the limit.
- A `DEL` that shares the send of another waiting one of its key, and a size limit for the waiting queue: improvements without a decision.
- New versions of GLIDE, Kotlin and the other dependencies: §5.1 and the classification of errors are measured with GLIDE 2.6.0.
- *Standalone* startup that throws with a `requestTimeout` of more than about 5 s behind something that accepts and closes the connection: the type of the error does not tell it from a refusal, and the message is not read. It stays documented.
- The TCP check that lengthens the *standalone* startup: it lasts at most `requestTimeout` per address, which whoever uses the library chooses. 10.7 documents it.
- `BlockingCallerTest` requires at least one expired load, not all: the first one that expires frees a thread, which may serve another source in time. Requiring all would make the test unstable. It is closed without a change.

### Task 10.1: Deletion refused during the recovery

**The failure** (reproduced by the audit): `OutageMode.deletePending` takes any refusal as permanent. With `READONLY` or `NOREPLICAS` (a failover), the key is forgotten, the instance returns to normal mode and serves the old value of L2 up to `ttl`. §3.2 assumed that the refusal was of permissions.

**Files:** in `internal/`, `OutageMode.kt`, `RemoteSmartCache.kt` and `ManagedCache.kt`.

**Detail**
- The recovery does not stop because of a refusal: staying down would leave an instance without the `DEL` permission in outage mode forever. A key whose `DEL` is refused goes to a set of *undeleted* keys, and the instance returns to normal mode.
- The undeleted keys are retried in the background, one at a time and as traffic of the recovery (`RecoveryTraffic`). Each round starts 5 s after the previous one ends. A key leaves the set when its `DEL` succeeds, when this instance completes another `DEL` or `SET` of it, or when the `ttl` of its cache has passed since the last time a recovery got its `DEL` refused (counting from the first could end while a value stored by another instance before the last change is still in L2): by then the old value that L2 held has expired. One that a late load of another instance stores again is the window between instances of §3.3.
- A retry may delete a newer value that a `put`, of this or another instance, stored meanwhile. It is accepted, as in step 1 of the recovery (§3.2): an entry is lost, and the next read asks the source.
- When the `DEL` of a retry succeeds: `drop(key)` in this instance and then the notice. The notice alone is not enough, because an instance ignores its own.
- While a key is undeleted, a `get` of it in this instance does not read or write L2: it behaves as in outage mode (§3.2) for that key only. Without this, the instance itself would go on serving the old value until the retry succeeds.
- If the instance enters outage mode, the undeleted keys go back to pending. Pending and undeleted together do not exceed the limit of 100 000, and `close()` counts both in its warning.
- Moving a key between sets and changing mode use the lock that already guards the pending keys. Valkey is not called with it held.
- Log: one `WARNING` per recovery with the number of refused keys and the class name, instead of one line per key; one `INFO` when none remain; one `WARNING` each time some expire without being deleted, with their number.
- A refused notice whose `DEL` succeeded is not retried: it is logged, as in normal mode, and `localTtl` bounds it.
- In normal mode a refused `DEL` is still thrown to the caller (§3.1); since 10.4.1 its key is also left undeleted.

**Contract** (already in §3.2, §3.3 and the README): a refused key is no longer taken as finished; the old value may stay in L2 until Valkey accepts the `DEL`, up to `ttl`; the instance that made the change does not serve it meanwhile.

**Tests** (doubles and virtual time, in `remote` and `tiered`)
- The `DEL` is refused once and then accepted: the instance returns to normal mode, `get` never returns the old value, and after the retry L2 does not hold it and the notice was published.
- Refused always: the instance does not stay down, `get` returns the new value, the retries end at `ttl` and the log has one line, not one per key.
- A `put`, and an `invalidate`, of an undeleted key that succeed take it out of the set.
- A new outage with undeleted keys: they are deleted in the next recovery. `close()` with undeleted keys warns with their number.
- With a real Valkey: `min-replicas-to-write 1` without replicas during the recovery gives `NOREPLICAS`; on removing it, the key is deleted.

**Done when** the commands of `CLAUDE.md` pass. Reviewers: the task's and `cache-consistency-reviewer`.

### Task 10.2: Old value after `write` in the same instance

**The failure** (reproduced by the audit in `remote` and `tiered`): a load checks its mark, a `write` of the key ends, and then the `SET NX` of the load arrives with the previous value. The instance that wrote reads it up to `ttl`.

**Files:** in `internal/`, `RequestLimiter.kt`, `L2Store.kt`, `GlideL2Store.kt` and `RemoteSmartCache.kt`.

**Detail**
- The `SET` of a load, with or without `NX`, takes the key in `RequestLimiter`, like any other write. A later `DEL` or `SET` of the key waits until it completes, so the `DEL` of the `write` is always applied after it.
- Once it has taken the key, and just before being handed to GLIDE, it checks the mark again. If it changed, it is not sent.
- Without `NX` (unreadable bytes), it is not sent either while a change of the key by this instance is under way: the `SET` of a `put` releases the key before the `put` changes the mark for the second time, and a load that read the mark after the first change would overwrite it.
- If the key already has an uncompleted write, the `SET` of the load does not wait in its line: it is not sent, and the value is returned without storing it. Waiting would tie the reads of a heavily written key to its line of writes, which has no limit.
- "Not sent" for these reasons is not a failure: it is not logged and does not enter outage mode. L1 does not store the value, as when `NX` finds another one.
- Discarded alternative: checking the mark after the `SET NX` and deleting the key if it changed. Between the `SET` and that `DEL` any instance can read the old value and keep it in L1, so it would also need another `drop` and another notice, and it would delete the value of a `put` made meanwhile.
- The window between instances stays (§3.3).

**Contract:** in §3, the `SET` step of `get` changed; in §3.2, "A single uncompleted write per key", which used to except the `SET NX` of a load, changed too; in §3.3, the window of a load that coincides with an `invalidate` is now only that of another instance, and so is the lost `put` over unreadable bytes. The README changed the same way.

**Tests**
- `RequestLimiterTest`: a `DEL` requested after the `SET` of a load waits for it; the `SET` of a load with a write under way is not sent; one whose mark changed while it waited for a turn is not sent, and it passes on its turn and its key.
- With doubles, in `remote` and `tiered`: the sequence of the failure, with `write`, `invalidate` and `put`. The next `get` returns the new value and L2 does not hold the old one. The double must reproduce the order per key of `RequestLimiter`.
- The regression tests of the lost `put` over unreadable bytes: those of the same instance now check that it is not lost, because the contract changes. The case between instances stays as it is.
- With a real Valkey: loads and `write` of one same key at once, in many rounds; at the end of each, L2 holds the value of the source or nothing.

**Done when** the commands of `CLAUDE.md` pass. Reviewers: the task's and `cache-consistency-reviewer`.

### Task 10.3: Marks per key

**The failure** (reproduced by the audit): `Marks` has 256 counters per cache. A change of a key discards the load under way of any other of its group: its value is not stored and the source is queried again. There is no wrong data, but the hit rate drops with many writes.

**Files:** in `internal/`, `Marks.kt`, `DefaultSmartCache.kt` and `RemoteSmartCache.kt`.

**Detail**
- Each load, and each `put` that may store in memory, opens a mark of its key when it starts and closes it when it ends, also if it fails or is cancelled. `drop(key)` changes only the open marks of that key; the recovery and `loadTimeout` do what they do today, over the open marks.
- Only keys with an open mark take memory. A mark leaves memory as soon as it changes or is closed, so that of a load whose source is still blocked after `loadTimeout` does not stay.
- A closed mark counts as changed: a `SET` of a load still waiting for its turn may look at it after the load was cancelled.
- The 256 locks stay: sharing a lock only makes a thread wait an instant; it discards nothing. Checking the mark and storing are still one step under that lock.
- In a `put` during an outage (`RemoteSmartCache.putDuringOutage`), a load that starts between its `drop` and its store may replace the value of the `put` in memory by the one it reads from the source, up to `outageTtl` (found and reproduced in the review of 10.2). The store of the `put` is a change of the key in the same step under the lock: if nobody else changed the key since the `put` started, it changes the marks of the loads under way and stores; if somebody did, it stores nothing. The same goes for a `put` whose `SET` gets no answer. A second `drop` before the store is not enough: a load can still start between both.
- A load opens its mark before reading L2 or querying the source, as today. A mark opened during the recovery, before the return to normal mode, must not let a value of the outage be stored in normal mode (see 10.5, point 1).

**Contract:** in §3, the paragraph and the pseudocode of `marks`; in §3.2, the sentence of the `put` prevented by another key of its group, which is no longer true, and step 2 of the recovery.

**Tests**
- In the three modes: with two keys that today share a group (the audit used `a` and `b42`), invalidating one during the load of the other does not prevent storing it, and the source is queried once.
- Changing the key itself still discards its load. The existing tests of `drop`, `put`, recovery and `loadTimeout` pass without relaxing them.
- After 10 000 loads that end well, fail, expire or are cancelled, no key stays in the memory of the marks.
- A load that starts while a `put` is under way during an outage, or whose `SET` gets no answer, does not replace the value of the `put` in memory.

**Done when** the commands of `CLAUDE.md` pass. Reviewers: the task's and `cache-consistency-reviewer`.

### Task 10.4: Refusals in cluster with the configured host down

**The failure** (reproduced by the audit): in cluster, a `RequestException` probes only the addresses of the configured `host`. If that node does not answer and the rest of the cluster does, any refusal (a `WRONGTYPE`) puts the instance in outage mode; it recovers and falls again on the next one, emptying the memory each time.

**Files:** in `internal/`, `GlideErrors.kt` and `GlideL2Store.kt`, and `docs/cluster.md`.

**Detail**
- It was measured first (§5.1): `PING` does not tell the cases apart with a `requestTimeout` longer than about 4 s; a `GET` in the slot does, for a read.
- Rule: if no address of `host` replies over TCP, it is outage mode, except for a read: a `GET` of an auxiliary key in its slot is sent through the client, and if it is answered it is a refusal of that read. With an address that replies, nothing changes, nor does startup.
- The other orders are not asked about: the answer arrives later than the order, when the slot may have come back, and a cluster may serve reads and not writes (`cluster-allow-reads-when-down yes`). Both lost deletions in the review. The cost: with the configured node down, any other order that Valkey refuses still enters outage mode, as in 0.1.0.
- Each read sends its own `GET`, without a turn of `RequestLimiter` and for at most `requestTimeout`. The TCP check is still shared.

**Contract:** in §3.1, the row of the refusal, and in §3.2, the paragraph of the classification of errors.

**Tests**
- `GlideErrorsTest`: seeds down and a probe that answers is a refusal; one that fails or expires is outage mode; each read asks about its own slot; the auxiliary key is in the slot of the key.
- `valkeyTest`, with a cluster: with the configured node stopped and the cluster healthy again, a `WRONGTYPE` does not enter outage mode. With all the nodes stopped, it does. With the configured node stopped, still owning its slots, and a `requestTimeout` of 5 s, the deletions are left pending in `CLUSTERDOWN` and none is lost. The same with `cluster-allow-reads-when-down yes`, for an `invalidate`, a `put` and the `SET` of a load.

**Done when** the commands of `CLAUDE.md` pass. Reviewers: the task's and `cache-consistency-reviewer`.

### Task 10.4.1: Deletions lost in cluster when another node is down

**The failure** (reproduced in the review of 10.4, also in 0.1.0): with a `requestTimeout` longer than about 4 s, if a node other than the configured one stops, the orders end in `RequestException` in `CLUSTERDOWN`. The configured node replies over TCP, so they are taken for refusals: the key of an `invalidate` is not left pending and L2 may keep the old value up to `ttl`. The caller receives the error. The same happens when the configured node is the one that stopped, to the changes sent up to about 4 s before it comes back: by the time they fail, it replies. With the `requestTimeout` of 1 s it does not happen.

**Files:** in `internal/`, `OutageMode.kt` and `RemoteSmartCache.kt`.

**Detail**
- Decided by the maintainer on 2026-12-26: a refused change is not outage mode, in standalone or in cluster, and the classification of errors does not change. When Valkey refuses the `DEL` of an `invalidate` or `write`, or the `SET` of a `put` (a refusal, not a lack of answer), the caller still receives its exception exactly as today and, in `tiered`, the notice is still published. In addition the key is left undeleted (10.1): the instance does not enter outage mode and its memory is not emptied; the `DEL` of that key is retried in the rounds of §3.2 until it is accepted, another `DEL` or `SET` of the key by this instance succeeds, or the `ttl` of its cache passes since a recovery or a change last got refused for it (a refused retry does not count); meanwhile a `get` of that key in this instance neither reads nor writes L2. If the instance is already in outage mode when the refusal arrives, the key is left pending. Why not outage mode: a permanent refusal (permissions, a `NOREPLICAS` that does not end) would empty the memory on every change. The cost: with another node of a cluster down and a `requestTimeout` over about 4 s, the caller sees the error although the deletion is done later.
- The probes of 10.4 have no limit of their own: with the configured host dropping packets, many refused reads may send theirs at once and go over GLIDE's limit; those count as outage mode, and nothing is lost.

**Contract:** in §3.1, §3.2 and §3.3.

**Tests:** `valkeyTest`, with a cluster and a `requestTimeout` of 5 s: with another node stopped and in `CLUSTERDOWN`, the deletions are left undeleted, the caller gets the error, and none is lost once the cluster is back. The same for the changes sent just before the configured node comes back. One of those cases, with `cluster-allow-reads-when-down yes`: a `get` refused with `WRONGTYPE` leaves the instance out of outage mode, and the `invalidate` that follows ends in `CLUSTERDOWN` when the node already replies, with its key left undeleted, the caller gets the error, and none is lost once the cluster is back. A `WRONGTYPE` with the cluster healthy is still a refusal.

Unit tests, with `runTest` and a `Ticker` derived from its scheduler for the 5 s and the `ttl`:
- A refused `DEL` and a refused `SET` of a `put` leave the key undeleted, without outage mode and without emptying the memory of other keys.
- A `get` of that key goes to the source.
- A retry that succeeds deletes the key and publishes the notice.
- A later successful `DEL` or `SET` of the key settles it.
- The key expires with the `ttl` of its cache, counted from the last refusal by a recovery or a change (a refused retry does not count).
- A refusal that arrives in outage mode leaves the key pending.
- A new refusal after the set became empty starts the retries again.

**Done when** the commands of `CLAUDE.md` pass. Reviewers: the task's and `cache-consistency-reviewer`.

### Task 10.5: Minor fixes of the code

Reviewers: the task's and `cache-consistency-reviewer`. Each point carries its test.

1. **A value of the outage stored in normal mode** (`RemoteSmartCache.storeDuringOutage`). A load that reads its mark after step 2 of the recovery and before the return to normal mode stores afterwards with `outageTtl` a value that L2 does not have. It must store only if the instance is still in outage mode, or if the key is undeleted (10.1), checked in the same step as the mark. Found when writing the tests: the memory is also emptied again right after the return to normal mode, once the stores under way are over, because the loads that stored between step 2 and the return left a value that L2 does not have.
2. **A notice without an answer that is not left pending** (`OutageMode.deliverNotice`). In cluster, a `PUBLISH` that ends in `RequestException` and is classified as "does not answer" is logged and lost, without entering outage mode, against §3.2. It must enter outage mode and leave its key pending. The classification is that of 10.4: with no seed replying it is always "does not answer".
3. **Cluster client left open on closing** (`GlideConnection.ensureClient`). `close()` may run between the check of `closed` and the assignment of the client; also, if the probe is cancelled while the client is being created, `withContext` discards the client already created. In both cases it must be closed.
4. **`WARNING` without limit for a permanent refusal** (the loads of `RemoteSmartCache`). At most one line per minute for each operation (read or store) and class name, with the number of those omitted. The time comes from the `Ticker` of the instance.
5. **`connectionTimeout` below 2 s** with a `requestTimeout` of less than 1 s (`GlideL2Store.connectionTimeoutMillis`): never below 2 000 ms.
6. **An expired load discards others of its same key** (`onTimeout` of `SingleFlight`, in `DefaultSmartCache` and `RemoteSmartCache`). When `loadTimeout` expires, every open mark of the key changes, not only that of the expired load. If a change of the key had already detached that load, a newer load or a `put` of the key under way does not store in memory (nor, the load, in L2), and the source is queried again; nothing stale is served. Only the mark of the expired load must change (found in the review of 10.3).

**Done when** the commands of `CLAUDE.md` pass and the contract of §2 and §3.2 says the same as the code.

### Task 10.6: Tests and external project

Reviewers: the task's; `ecc:security-reviewer` for point 5.

1. The tests do not compile with a POSIX *locale* because of the `§` in two names of `TieredLoadTest`: rename them. It is checked with `LC_ALL=C ./gradlew --no-daemon --no-build-cache :smart-cache:compileTestKotlin --rerun`.
2. `StartupValkeyTest` waits 8 s with `Thread.sleep` for a probe to pass: wait for the condition, with a maximum deadline. The one of 1 s in `TieredCloseLogsTest` is reviewed with the same criterion.
3. `TwoInstancesExample` passes without testing the notices if the user lacks `SET`, because no value reaches L1. It must check that the second instance serves from memory before the change. The README shows the same code. A test without the `SET` permission fails the check.
4. `assertFailsTheCheck` accepts any `IllegalStateException`: require the message of the check that must fail.
5. `release/consumer-check` runs without dependency verification: give it its own `verification-metadata.xml` with SHA-256 (decision D), except for the library itself, whose signature `release/verify-signatures.sh` checks. `scripts/check-gradle-verification.sh` checks that file too, with the library as its only trusted artifact.

**Done when** the commands of `CLAUDE.md` and `release/consumer-check/run.sh` pass.

### Task 10.7: Documentation

Only text: `redactor` and the verification of the orchestrator.

- **KDoc:** `write` warns about a nested `write`; `tiered` includes `UNSUBSCRIBE` among the permissions; `remote` says that with long deadlines a wrong TLS may throw instead of starting in outage mode; `withRequestTimeout` says that a long value lengthens the TCP check of the startup and the return from an outage.
- **README:** there is no option for a private CA or a client certificate, and `withTls(false)` is not the way out because it sends the password in the clear; an example of how to configure GLIDE's logger when the output of the application is JSON.
- **README, found when comparing it with the code (2026-12-25):**
  - "Every Kotlin and Java block […] is compiled by the build" is not true of the install block: `ReadmeTest` only checks its versions and coordinates.
  - In "Quick start", "Add the library (version …):" is followed by a paragraph and not by the code: change the order.
  - In "Accepted risks", after a failover of the primary the old value can last up to `ttl` + `localTtl` in `tiered`, not `ttl`.
  - `outageTtl` also applies to a key whose deletion Valkey refused (10.1): the options table and the comment of `RemoteExample.kt`, which `ReadmeTest` compares with the README, say that it is only while Valkey does not answer.
  - In "A heavily written key", a change can also wait for the `SET` of a load of its same key (10.2).
  - The options table does not say that `localTtl` and `outageTtl` cannot be greater than `ttl`: creating the cache throws `IllegalArgumentException`.
- **§3.3:** the "about 5 s" of the recovery grow with a long `requestTimeout`. Also in the README.
- **`CHANGELOG.md`:** in *Known issues*, the `ERROR` line of GLIDE when closing with a `SUBSCRIBE` in progress. It is not fixed: the first attempt had no effect and was withdrawn.
- **`docs/publishing.md`:** a guide for any version, with the version and the previous tag in variables, without the state of 0.1.0. What was done once (account, keys, repository) is separated from what is repeated. `main` has the README change of PR #72 since 0.1.0, so its check `git diff --quiet v0.1.0 origin/main` stops: the guide says how to accept a difference that `develop` already has.
- **`docs/adr/README.md`:** a note saying that the sections that the ADRs cite as "PLAN §…" are those of the previous plan (`git show 71f5797:PLAN.md`), except where they name the current one. Some numbers do not exist today (§10, §11, §14, §0.12) and others exist with another content (§3 in ADR-000). The ADRs are not rewritten.
- **`CLAUDE.md`:** "Git" says that `develop` reaches `main` through the release branch, not through a direct PR.

**Done when** `./gradlew build` and the scripts of `CLAUDE.md` pass (`ReadmeTest` compares the examples).

### Task 10.8: Publication of 0.1.1

**Goal:** leave the version ready. **Edgar does the publishing and creates the tag**, with `docs/publishing.md`.

- `smartcache.version` = 0.1.1, the coordinates of the README and the entry of `CHANGELOG.md` with the date of publication: what changes for whoever uses the library, and the *Known issues* that remain, those of 0.1.0 included if they still apply.
- The date of `CHANGELOG.md` is the one foreseen: if it is published another day, it is changed first.
- All the commands of `CLAUDE.md`, and `release/consumer-check/run.sh` against the local repository. CI with JDK 11, 17 and 21.
- The dump of the ABI is identical to that of `v0.1.0`.

**Done when** everything above passes on the commit that is going to be published and Edgar has the steps. After publishing, the external project is repeated with the version from Maven Central.

### Task 11: Recovery under sustained writes

Part of 0.1.1: it was planned for 0.2.0, and the maintainer moved it because it does not change the public API (2026-12-28).

Reviewers: the task's and `cache-consistency-reviewer`.

**The failure** (reproduced): `OutageMode.recover` deletes the pending keys one by one and returns to normal mode only if none came in meanwhile. Measured with a real Valkey, 10 s of outage and writes that go on:

| Changes per second | `tiered` | `remote` |
|---|---|---|
| 100 | 4.3 s | 2.6 s |
| 300 | 7.6 s | 5.1 s |
| 1 000 | not in 40 s | 36 s |
| 3 000 | not in 40 s | not in 40 s |

After the change, with the same method (12 runs; 1 000 and 3 000 twice). No change failed and no instance went back to outage mode. Most of the time is the wait for the probe; the pass took between 0.1 and 1.8 s, and the leftover keys were gone at most 0.32 s after the return:

| Changes per second | `tiered` | `remote` |
|---|---|---|
| 100 | 8.1 s | 2.0 s |
| 300 | 1.8 s | 2.0 s |
| 1 000 | 2.2 and 3.1 s | 8.0 and 1.8 s |
| 3 000 | 4.4 and 3.1 s | 2.9 and 2.5 s |

The keys deleted did not exist in Valkey: the cheapest case.

**Files:** in `internal/`, `OutageMode.kt`.

**Detail**
- One pass over the pending keys, and then normal mode. Those noted meanwhile become leftover (§3.2), in the same step under the lock that changes the mode.
- The leftover keys reuse the mechanism of the undeleted keys. Their first `DEL` does not wait 5 s, and they do not write the log lines of a refusal.
- The pass and the deletion of the leftover keys send at most 50 keys at a time. With the 500 requests of the operations they stay below the limit of GLIDE (`GLIDE_LIMIT`), also if what an earlier outage left uncompleted is still counted. The retries of refused keys stay one at a time.
- If Valkey stops answering during the pass, every key whose `DEL` and notice are not both done is pending again.
- No public API changes.

**Tests**
- With doubles and virtual time, in `remote` and `tiered`: the instance returns to normal mode with changes arriving faster and slower than what is deleted; every key changed is deleted after its change and announced; no `get` of the instance returns an old value.
- A leftover key: refused, changed again, without answer, and with `close()` before its deletion.
- With a real Valkey, 1 000 changes per second.

**Done when** the commands of `CLAUDE.md` pass and the measurement is repeated and noted here and in the README.

### Task 12: Version 0.2.0

**Goal:** the design of §8, approved by the maintainer on 2026-12-28. The reasons and the rejected options are there; here, what each task does. Tasks 12.1 to 12.10, in that order, each with its branch and its PR. §2 and §3 are changed inside the task that changes the behavior, not before. Each task adds its entry to `[Unreleased]` of `CHANGELOG.md`.

A failure is reproduced with a test before it is corrected; if it is not reproduced, the maintainer is told. No task adds a dependency.

### Task 12.1: Comparison with Valkey used directly

**Goal:** published numbers, that anyone can repeat, of `remote` and `tiered` against the code usually written by hand with GLIDE. It measures 0.1.1: the code of the library does not change.

**Files:** a source set `smart-cache/src/comparison`, declared in `smart-cache/build.gradle.kts` as `functionalTest` is, with a task `compareWithValkey` and another one, `comparisonTest`, for its tests; `docs/performance.md`; a line in "More pages" of the README.

**Detail**
- `build` compiles the source set and runs its tests, without Docker, so that it does not rot, but does not run the comparison. Neither does CI. The task fails without Docker and is never `UP-TO-DATE`.
- It uses the public API of the library, and the Docker helper of `valkeyTest`.
- The code by hand is one class of its own, readable, and `docs/performance.md` shows it. It follows §8: a failed read uses the source, a failed `DEL` is logged and not retried, and the same limit of requests in flight, request timeout, codec and TTL as the library.
- The six scenarios of §8 (the one of Valkey down counts as two), with `remote`, `tiered` and the code by hand. The order alternates in each run, with a warm-up that is not counted, and at least three runs.
- Fixed and published: size of the values, number of keys, hit rate, TTL, simultaneous calls that the source admits, machine, versions and command.
- In the outage the load is not interrupted, and what happens while Docker stops Valkey or brings it back is not counted as down: Valkey still, or already, answers.
- The table is written by the program, not by hand. The whole comparison takes at most about 15 minutes, and one scenario can be run alone.
- If a number contradicts the README or §3, the maintainer is told before publishing it.

**Tests:** of what decides the result, without Docker: the percentiles, the detection of an old value (a read that started before the change returned does not count) and the count of calls to the source. The program checks itself: with a source that never changes there are no old values.

**Done when** the commands of `CLAUDE.md` pass, the comparison was run in full, and `docs/performance.md` has its result, also where the library loses. Reviewers: the task's.

### Task 12.2: Listener and events of an outage

**Files:** new, `SmartCacheListener.kt` (the interface and the events) and `internal/EventDelivery.kt`; `SmartCaches.kt`, `internal/CacheRuntime.kt`, `internal/OutageMode.kt`.

**Detail**
- `SmartCacheListener` with `onOutageStarted` and `onOutageEnded`, `OutageStartedEvent`, `OutageEndedEvent`, and the overloads of `remote` and `tiered` with a listener. The existing ones stay as they are. `onRefusedChanges` arrives in 12.3.
- `EventDelivery` holds the thread `smart-cache-events`, the state still to be delivered and the rules of §8 for a listener that throws, that blocks, that calls the cache and that closes it. `OutageMode` only notes the change under its lock; the call is made outside.
- The thread belongs to `CacheRuntime`, only exists with a listener, and stops if the creation fails.
- `close()`: at most 1 s more, in real time, as `closeWait`.

**Contract:** in §2 (the closing) and §2.2; in §3.2, a paragraph "Events".

**Tests,** with `runTest`:
- An outage at startup, also when the event arrives before `remote` returns; one later; its end after the recovery, not before the instance is back in normal mode.
- A listener that throws an `Exception` and an `Error`: logged once per class, without the message, and the next event arrives.
- A listener that blocks: the operations of the cache do not wait, and when it is released it receives only the current state, if it changed.
- A listener that calls `get`, `write` and `close()`.
- `close()` with a listener that is busy returns in its bound, and no call starts afterwards. Closing during an outage does not report its end.
- Without a listener there is no thread. If the creation fails, it does not stay alive.
- From Java: a class that implements only one function, and the overloads through `asAsync()`.
- `valkeyTest`: Valkey stopped and started, with a listener.

**Done when** the commands of `CLAUDE.md` pass and the ABI dump only adds. Reviewers: the task's and `cache-consistency-reviewer`.

### Task 12.3: Event of the refused changes

**Files:** `SmartCacheListener.kt`; in `internal/`, `OutageMode.kt`, `EventDelivery.kt`, `RemoteSmartCache.kt`, `RefusalWarnings.kt` and `CacheRuntime.kt`.

**Detail**
- `RefusedChangesEvent` and `onRefusedChanges`, with what §8 says is counted. The set of keys refused and not closed is kept in `OutageMode`, under its lock, and only holds keys that are already tracked, so it does not add a limit of its own.
- What each transition of a key counts:

| Transition | Counts |
|---|---|
| Refused, in normal mode or in an outage | `refused` +1, `waiting` +1 |
| Refused again, or changed again while it waits, if the key is still tracked with that change | nothing |
| Moved to pending by an outage, or put back by a recovery that fails | nothing |
| Its `DEL` or `SET` succeeds: a retry, a later change or a recovery | `deleted` +1, `waiting` -1 |
| Its `ttl` passes | `expired` +1, `waiting` -1 |
| Pending or leftover, never refused | nothing, unless its `DEL` is refused |
| Refused with the limit full | `refused` +1, `untracked` +1 |
| Changed in an outage with the limit full | `untracked` +1, each time |
| Refused, and does not fit when a failed recovery puts it back | `untracked` +1, `waiting` -1 |
| Never refused, and does not fit when a failed recovery puts it back | `untracked` +1 |
| Left at `close()` | `untracked` +1; `waiting` to 0 |
| Only its notice failed | nothing |

- `reason` is the class name of the last refusal since the previous event, or `null` if there was none. The refusals of the retries and of the recovery are included.
- At most one event per second and cache; what waits is sent when the second passes.
- Any failure of an order that is not an `L2StoreException` leaves the key undeleted (§8). Today it is lost: it is reproduced first.
- The line of the log, at most one per minute and cache, also without a listener.
- A reported key that the recovery gets refused again, and that no longer fits, counts `untracked` +1 and `waiting` -1.
- Once Valkey answers the `DEL` of a key in the recovery, only its notice is left: if the recovery then fails, it is put back to publish it, and counts nothing even if it does not fit. The same holds in the later recoveries, until it gets a new change or a refusal (12.3.1).
- At `close()` the last event of each cache does not wait for its second.
- The line of the log goes out a minute after the first change that it counts, so that the tail of a burst is told.
- From the review of 12.2: a listener that fails with two classes of the same simple name gets a line for each; the start of an outage is reported even if its probe cannot be launched.

**Contract:** in §2.2, §3.1 and §3.2.

**Tests**
- One for each row of the table, in `remote` and in `tiered`, that also checks that over the life of an instance each refused key is closed at most once.
- 10 000 refusals at once: one event at first and one more when the second passes, with the exact sum.
- `invalidate` and `put` report the event and still throw. A value that cannot be encoded reports nothing.
- An order that fails with an unexpected `Exception`, with a foreign `CancellationException` and with an `Error`.
- Neither the events nor the lines contain keys, values or passwords.
- `valkeyTest`: `NOREPLICAS` that is later removed gives `refused` and then `deleted`; a user without permission for `DEL` gives `refused` and, when the `ttl` passes, `expired`.

**Done when** the commands of `CLAUDE.md` pass, and the changes per second of 12.1, with and without a listener, stay within the range of its runs or the difference is explained to the maintainer. Reviewers: the task's and `cache-consistency-reviewer`.

### Task 12.3.1: Shared code before changing `write`

**Goal:** what a review of the whole repository found repeated and worth joining, before 12.4 touches `write`. Except for the correction of `untracked`, nothing changes its behavior, and the public API does not change.

**Files:** in `internal/`, `DefaultSmartCache.kt`, `RemoteSmartCache.kt`, `OutageMode.kt` and a new file for what they share; `SmartCaches.kt`; in `valkeyTest`, the ACL test and `LinesLogger`; `scripts/test/test-check-oss-docs.sh`.

**Detail**
- **Key of Valkey.** The text `prefix:cache:key` is built in one function, which the operations and the outage mode use. Today each one builds its own: if only one changed, the recovery would delete keys that do not exist, without an error.
- **`local` and `remote`/`tiered`.** The creation of the single flight with its messages, the body of `write`, the check and conversion of a key, the failure with the rest as suppressed, and the exception of a closed instance are written once. `DefaultSmartCache` and `RemoteSmartCache` stay two classes, and what they do differently on purpose stays in each one.
- **ACL test.** It takes the permissions from the `ACL SETUSER` line of `docs/permissions.md`, and the one that a cluster adds from the sentence below it, instead of a copy. It is called `PermissionsAclTest`.
- **Tests of `check-oss-docs.sh`.** Each negative case checks the message of its failure, as those of `check-gradle-verification.sh` can.
- **`LinesLogger`.** It also keeps the class and the message of a logged `Throwable` and of its causes, so that a secret inside one is seen.
- **`untracked`.** A key of which only the notice is left counts nothing if it does not fit when a failed recovery puts it back, also when a later recovery sent its `DEL` again. It is no longer such a key once it gets a new change that is kept, or a refusal. Found by CodeRabbit in the review of 12.3. Known limit, as before: if the notice of an earlier change fails while the recovery is deleting the same key for a later one, the key is not marked, and can still count one `untracked` too many. It never counts one too few, and telling both notices apart would need more state.
- No detector of duplicates is added: it would be one more dependency, and it does not see the same rule written in two ways.

**Contract:** none new. 12.3 already says what `untracked` counts.

**Tests:** first, and failing, those of `untracked`, `LinesLogger` and the ACL line. For what is only joined, the existing tests, plus one for each message or rule that no test fixes today in one of the two classes; those pass before and after.

**Done when** the commands of `CLAUDE.md` pass and the ABI dump does not change. Reviewers: the task's and `cache-consistency-reviewer`.

### Task 12.4: `write` returns the result

**Files:** `SmartCache.kt`, `SmartCacheAsync.kt`, `SmartCaches.kt`, `Exceptions.kt`, `internal/RemoteSmartCache.kt`; `Subjects.kt` of the comparison, which catches the exception; the examples `WriteKeepingResult`; in `valkeyTest`, `PermissionsAclTest`; README, `docs/cluster.md`, `CLAUDE.md` and `CONTRIBUTING.md`.

**Detail**
- `write` and `writeAll` return the result if the block completed, except with a failure that is not a refusal (a `SmartCacheException`), such as an `Error` (§8). If it did not, everything stays as it is.
- `InvalidationFailedException` is deprecated, with a message that names `SmartCacheListener`. It stays in the ABI.
- The examples `WriteKeepingResult`, in Kotlin and in Java, are replaced by one of a listener. The README section "When `write` throws after your block" becomes one about the refused changes, and "Before production" asks for the listener. The other README changes are of 12.8, except these, which describe what 12.2 and 12.3 already do:
  - "Closing" says that with a listener `close()` can take up to 1 s more.
  - "When Valkey fails" explains the `WARNING` of the refused changes, at most one per minute and cache, also without a listener: whoever has alerts on the log will see it after updating.
  - `docs/cluster.md` says that, with one primary down, each turn between normal and outage mode also sends its events to the listener, so an alert must not go off for each one.
- `CONTRIBUTING.md` says that `DCO` is required on `develop` too.
- A change that Valkey refuses once `close()` counted what was left, and before the client is closed, is logged as one not sent is: once, and only if `close()` did not warn. Without the exception, nobody would hear of that `write` (§3.2). Found in the review of this task.
- The tests of `OutageValkeyTest` that wait for a refusal in a cluster that is down use a `requestTimeout` of 10 s: GLIDE retries for about 4 s before it gives the refusal, too close to the 5 s they had when the machine is busy.
- `CLAUDE.md` asks for `./gradlew build --rerun-tasks`: without it, or with `--rerun`, the tests can be `UP-TO-DATE` and not run.
- The README says that after an `invalidate` that throws, the change of the source is not to be repeated either.
- First entry of the changelog, with what someone who catches the exception has to do.
- In a `write` of several keys, an `Error`, or any other failure that is not a refusal, of the deletion of one is thrown even if the deletion of another was refused before. Today the first failure is thrown, with the rest as suppressed, so that `Error` would be lost once a refusal is not thrown.
- `PermissionsAclTest` also fails if one of our lines in the log says that an order or a notice was refused: today it does not notice a missing `+publish` in `docs/permissions.md`. Found by CodeRabbit in the review of 12.3.1.

**Contract:** in §2, §2.2 and §3.1. The tests that expect the exception change because the contract does: `probador` changes them, and the summary lists them.

**Tests:** a refusal with the block completed returns the result, with `write` of one and of several keys, `writeAll` and the futures of Java; also with the limit full. A nested `write` does not cut the outer block. A block that fails or is cancelled keeps its error, with the refusal as suppressed.

**Done when** the commands of `CLAUDE.md` pass and the ABI dump only changes by the deprecation. Reviewers: the task's and `cache-consistency-reviewer`.

### Task 12.5: URL of Valkey and log of GLIDE

**Files:** `ValkeyConfig.kt`, `SmartCaches.kt`; in `internal/`, a file for the URL and another for the log; the README and its example `GlideLogging`.

**Detail**
- `ValkeyConfig.fromUrl`, with the rules of §8.
- `SmartCaches.setValkeyClientLog(level)` and `(level, fileName)`, with the rules of §8. The KDoc says what was measured (§5.1).
- `local` still does not load GLIDE (§5.1): the functions only touch its classes when they are called.
- The README stops asking to declare `valkey-glide`.

**Contract:** in §2 and §2.2.

**Tests**
- URL: the four schemes, in upper case too; default port; IPv6; a host with `_`; user and password with `%40`, `%2F`, `+` and non-ASCII characters; `:@`; and every rejection of §8. For each rejection, no part of the URL is in the message, in the cause or in the suppressed ones.
- Log: the levels that are not accepted; the names that are not; a directory that cannot be written, which throws and does not end the process; `LocalLoadsNoGlideTest` still passes.
- `valkeyTest`, in a separate process: with `OFF` nothing is written to standard output when a client connects and is closed; with a file, it goes to the file, also when the call comes after a client was created; with `INFO`, no password in the output, right or wrong.
- `valkeyTest`: a client connects with a configuration of `fromUrl`, with a user and a password that need encoding.

**Done when** the commands of `CLAUDE.md` pass. Reviewers: the task's and `ecc:security-reviewer`.

### Task 12.6: Real failover

**Goal:** check §3.3 and §3.4 with a real failover. It only adds tests, unless they show a failure.

**Files:** `Docker.kt` of `valkeyTest`, to start a cluster with one replica per primary, and a new `FailoverValkeyTest`.

**Tests**
- A cluster with replicas: the primary of some keys stops with changes and reads going on, and its replica is promoted. Afterwards the instance returns to normal mode, no change reported as finished is left with its old value longer than §3.3 and §3.4 say, and the events add up.
- The same with an ordered failover (`CLUSTER FAILOVER`).
- A single server that becomes a replica: the changes are refused with `READONLY`, `write` returns its result, the event arrives and no `get` of that instance returns the old value. When it is a primary again, the keys are deleted and reported as `deleted`.
- In `tiered`, the notices are received again after the promotion.

**Detail:** what is measured (duration, what GLIDE throws, changes lost) is noted in §5.1. A failure is reported before fixing it, and what loses data beyond §3.3 and §3.4 stops the publication until the maintainer decides.

**Done when** the commands of `CLAUDE.md` pass, with these tests run three times in a row without failures. Reviewers: the task's, and `cache-consistency-reviewer` if the code changes.

### Task 12.7: TLS with a private CA and with a client certificate

**Files:** `ValkeyConfig.kt`, `internal/GlideL2Store.kt`, `Docker.kt` of `valkeyTest`, README and `docs/cluster.md`.

**Detail**
- It starts by measuring what §8 lists, against a Valkey with TLS, standalone and cluster, and notes it in §5.1. If the signatures of §8 are not possible, it stops and asks.
- The certificates are generated in each run, in a temporary directory, with a tool that is already in the image of Valkey or in the JDK. None is versioned.
- `withTrustedCertificates` and `withClientCertificate`, with copies of the arrays. The private key is never in `toString`, a log or an exception.
- The log line of a server that does not answer at startup also says to check the certificate, if the measurement shows that a wrong CA looks like that.
- The README removes the notice that there is no option for a private CA.

**Contract:** in §2, §2.2 and §3.4.

**Tests**
- Unit: copies, `toString`, TLS off in both orders of the calls, empty arrays, and what reaches the configuration of GLIDE, standalone and cluster.
- `valkeyTest`, standalone and cluster: the right CA works in `remote` and in `tiered`; a wrong one, another host name, and a missing client certificate do not connect, with the result that was measured.

**Done when** the commands of `CLAUDE.md` pass. Reviewers: the task's and `ecc:security-reviewer`.

### Task 12.8: Shorter README

**Goal:** from the README to a working `tiered` cache without reading the whole page.

**Detail**
- The README keeps: what it is and the diagram, "When to use it, and when not", the installation, a complete `tiered` application in Kotlin and in Java with the listener, how to create each mode (the complete example of each one is in `docs/examples.md`), the options, `write` and `invalidate`, the guarantees, "Before production", and links. At most about 350 lines.
- To pages under `docs/`: values and how to change a stored class; blocking code; Valkey down and refused changes in detail; logs; testing a `tiered` cache; the examples of each mode; the notes for Java.
- An example without a framework that creates the caches at startup, from a URL and with a listener, and closes them at shutdown.
- The summary has a table with each section of today and where it went. No guarantee or accepted risk is lost, and the links from other pages and from the KDoc still work.
- `docs/comparison.md` links to `docs/performance.md`, and its sentence about metrics is reviewed.

**Done when** `ReadmeTest` and the scripts pass, no internal link is broken, and an agent that does not know the project gets from the README to a running `tiered` example using only what it says; what stopped it is fixed. Only `redactor` and the verification of the orchestrator, except for the example, which is code.

### Task 12.9: Guard of the dependency verification

**Files:** `scripts/check-gradle-verification.sh` and its test.

**Detail:** it rejects what §8 lists. Also what remained from 0.1.1: a right value inside an XML comment, a tab in `<trusted-artifacts`, and an artifact with only SHA-1. In the external project, another `group` as trusted and `trusted-keys`.

**Tests:** one case per rejection, and one that is accepted next to it.

**Done when** the commands of `CLAUDE.md` pass. Reviewers: the task's and `ecc:security-reviewer`.

### Task 12.10: Publication of 0.2.0

**Goal:** leave the version ready. **The maintainer publishes and creates the tag,** with `docs/publishing.md`.

- The comparison of 12.1 is repeated, and `docs/performance.md` says what changed since 0.1.1. The figures of "When to use it, and when not" in the README are updated with it. Since task 12.3, stopping the server also waits until its ports refuse connections, so the "down" figures start a little later than those of 0.1.1: `docs/performance.md` says so if they are compared.
- Version, README and changelog with its date: first, the change of `write`.
- The ABI dump against that of `v0.1.1`: it only adds, plus the deprecation. The external project compiles without changes, and also uses the listener and `fromUrl`.
- All the commands of `CLAUDE.md`, and `release/consumer-check/run.sh` against the local repository.

**Done when** everything above passes on the commit that is going to be published. Afterwards the external project is repeated with the version from Maven Central.

## 8. Roadmap

Plans, not commitments. Anything here can change before it is released. 0.1.1 contains fixes only (§7, tasks 10 and 11). Nothing here is started without its own tasks in §5 and §7, approved by the maintainer; 0.2.0 has them (task 12).

### 0.2.0: simpler to use, and proven

**Design approved by the maintainer on 2026-12-28.** The tasks are in §5 and §7 (task 12). §2 and §3 describe 0.1.1 until the task that changes each point.

**Why.** The first real integration (Kotlin, a blocking service, `tiered`) showed what an application still has to write by hand, and two promises have no proof: how the library compares with using Valkey directly, and a real failover. The order of priorities is the maintainer's: prove, pay the debts, simplify.

**Goals**
1. `write` is correct without a `try/catch`, and the application learns of a refused change through an event, not through a log line.
2. An application configures Valkey from a URL, and the log of GLIDE without declaring GLIDE.
3. A published comparison with Valkey used directly, also where the library loses.
4. A server whose certificate is signed by a private CA, or that asks for a client certificate, can be used.
5. A new project gets from the README to a working `tiered` cache without reading the whole page.

**It would be a failure if** `write` hid a refusal from an application that registered a listener (with one exception: when the instance is closed, if the listener is busy or is the one that closes, a refusal can stay only in the log); if a listener that fails or blocks affected the cache; if the comparison were chosen to favor the library; or if updating from 0.1.1 did not compile (except with warnings treated as errors, because of the deprecation).

**Constraints.** A single module, no new dependency, no framework, Java 11, JDK and Kotlin types only in the public API. Kotlin and Java get the same. Events, like logs and exceptions, carry no keys, values, passwords or exception of the source.

#### A refused change: `write` and the events

Up to 0.1.1, `write` threw `InvalidationFailedException` when its block completed and Valkey refused the deletion. The change was committed, but the caller saw an error, and a `write` inside the block of another cut it short. It was never a complete signal either: with a Valkey that does not answer, the old value can stay just the same and `write` returns normally.

*Approaches considered:* (1) the exception carries the result: it still needs a `catch`, and with a nested `write` the result may be the inner one; (2) a function that returns result and status: two ways to write, and the easy one stays wrong; (3) `write` returns the result and an event reports the refusal; (4) a setting that chooses: the same call would do different things. **Decided by the maintainer (2026-12-28): (3), with an optional and very visible listener.** An independent review reached the same one. The price: the caller of `write` does not learn that the deletion of its own key was refused, as already happens in an outage.

- `write` and `writeAll` return the result of the block if it completed, whether Valkey accepts the deletion, refuses it or does not answer. Their signatures do not change.
- If the block fails or is cancelled, nothing changes: its error, with that of the deletion as suppressed.
- `invalidate` and `put` still throw `SmartCacheException`: the change of the cache is all they do. They also report the event.
- `InvalidationFailedException` is deprecated and no longer thrown. It is removed in 1.0.
- A deletion or a store that fails with something that is not an `L2StoreException` throws today without leaving the key undeleted. Before `write` stops throwing, any `Exception` of the order, a `CancellationException` that is not the caller's included, is treated as a refusal, with its class name. An `Error` also leaves the key undeleted, and is still thrown, also by `write`.

```kotlin
public class SmartCaches {
    public companion object {                                    // with @JvmStatic; the two without listener stay
        public fun remote(config: ValkeyConfig, prefix: String, listener: SmartCacheListener): SmartCaches
        public fun tiered(config: ValkeyConfig, prefix: String, listener: SmartCacheListener): SmartCaches
    }
}

public interface SmartCacheListener {                            // every function does nothing by default
    public fun onRefusedChanges(event: RefusedChangesEvent) {}
    public fun onOutageStarted(event: OutageStartedEvent) {}
    public fun onOutageEnded(event: OutageEndedEvent) {}
}

public class RefusedChangesEvent {                               // internal constructor
    public val cacheName: String
    public val refused: Long     // keys whose change Valkey refused
    public val deleted: Long     // refused keys that Valkey later accepted to delete or replace
    public val expired: Long     // refused keys whose ttl passed first: the old value is gone from Valkey
    public val untracked: Long   // changes that nobody will send to Valkey any more: limit full, or close()
    public val waiting: Int      // refused keys of this cache not deleted yet
    public val reason: String?   // class name of the last refusal since the previous event; null if there was none
}

public class OutageStartedEvent {                                // internal constructor
    public val atStartup: Boolean
    public val reason: String    // the class name of the failure, as in the log
}

public class OutageEndedEvent                                    // internal constructor; no data yet
```

The constructors are internal so that data can be added. The KDoc shows a listener that passes the numbers to a function of the application, which is what an application can test.

**What is counted.** The four `Long` count since the previous event of that cache; `waiting` is the state at that moment. The instance keeps the set of keys reported as refused and not closed yet:

- A key enters on its first refusal (`refused` +1), also if the refusal arrives with the instance already in outage mode. It stays while it is undeleted, pending, being recovered or leftover, so an outage, a recovery that fails halfway or another refusal of the same key count nothing.
- It leaves once: `deleted`, when a `DEL` or `SET` of it succeeds, also that of a recovery; `expired`; or `untracked`.
- `untracked` counts changes, not keys: one that does not fit counts each time, also in an outage. One that was refused and does not fit adds to `refused` and to `untracked`. It also counts what a failed recovery cannot put back. A key whose notice alone failed is not counted. At `close()` it is an upper bound.
- A value that cannot be encoded reports nothing: Valkey refused nothing.
- `reason` is what the log already says, and is almost always `RequestException`: GLIDE uses that type for a missing permission and for a failover alike, and its message is never read because it can hold a key. What tells them apart is that `waiting` does not go down.

**How it is reported.**

- **Registered at creation,** because an outage can start inside `remote` or `tiered`. So the first event can arrive before they return.
- **Aggregated per cache:** the first event goes out at once, and then at most one per second and cache; what waits for that limit goes out when it passes, without needing another change. Never one per key.
- **On a daemon thread of its own,** `smart-cache-events`, that only exists with a listener: never on a thread of GLIDE or of the caller, and never with a lock held. One event at a time. It belongs to `CacheRuntime`, as `smart-cache-timer`: tests replace its clock and its dispatcher, and it stops if the creation fails.
- **Order:** the start and the end of an outage alternate. There is no order between them and the refused changes.
- **If the listener throws** any `Throwable`, the class name is logged once per class and the next events go on. **If it blocks,** only the events wait: the counts add up, and of the outage it only receives the current state, if it differs from the last one it received. So the memory is bounded. It can call the cache.
- **`close()`** leaves one last event per cache, with what is left as `untracked`, and waits at most 1 s more for the listener. If the listener is still busy, or is the one that called `close()`, the last events are discarded and only the `WARNING` of `close()` tells. No call starts after the first `close()` returns; one already running is not interrupted. Closing during an outage does not report its end. A change that ends after `close()` is only logged, as today.
- **Log:** today it says that the refusals began, not each one, because the exception told the rest. A line is added, at most one per minute and cache: how many changes were refused, and how many are not tracked, since the last one.
- **Without a listener** everything works and only the log tells. To make it visible: every `remote` and `tiered` example registers one, "Before production" asks for it, and it is the first entry of the changelog.

#### Less code to configure

**`ValkeyConfig.fromUrl(url: String)`,** with `@JvmStatic`. The rest is set with the existing `with...`, the cluster included.

- `redis` and `valkey` mean without TLS; `rediss` and `valkeys`, with TLS. Port 6379 if missing. IPv6 in brackets, and host names with `_`, which `java.net.URI` does not read as a host.
- `:password@` or `user:password@`, percent-decoded as UTF-8; a `+` is a `+`. `:@` means no password. A user without a password, or with an empty one, is rejected, and so is a malformed `%`.
- The scheme ignores case, and the brackets of an IPv6 address do not stay in the host.
- The path can be empty, `/` or `/0`. Another database, a query or a fragment is rejected, not ignored, also an empty one.
- Also rejected: another scheme or none; an empty host, or one with anything but ASCII letters, digits, `.`, `-` and `_`; an IPv6 address without brackets or not valid; a port that is empty or not a number from 1 to 65535; credentials without a `:`; and a `@`, `/`, `?` or `#` of the credentials that is not percent-encoded, with a message that says to encode it. Nothing is trimmed. The first `:` ends the user: the password can have more. Any other character of the credentials is taken as it is.
- Every error is an `IllegalArgumentException` that says which part is wrong, never its content, and without a cause: that of `URISyntaxException` holds the whole URL.

**`SmartCaches.setValkeyClientLog(level: System.Logger.Level)`** and an overload with `fileName: String`, both with `@JvmStatic`. They configure the native log of GLIDE, so that an application does not have to declare `valkey-glide` with the version of this library. Only `OFF`, `ERROR`, `WARNING` and `INFO`: with more detail, that the password does not appear is not verified. It affects the whole JVM, so the library never calls it by itself. The SLF4J bridge still belongs to the application.

- It can be called at any moment, also with clients already created, and again to change the level or the file, or to go back to standard output (measured, §5.1).
- With a file that cannot be created, GLIDE aborts the whole process when it writes its first line. So the overload with `fileName` creates the directory and a temporary file in it first, and throws `IllegalArgumentException` if it cannot, with the class name of the failure and without a cause, which holds the path. With `OFF` the file is not used, and this call neither creates nor checks anything, but the client itself creates the directory of `GLIDE_LOG_DIR` if it does not exist. A blank name, or one that ends in a separator, is always rejected.

**No blocking variant of the API:** it is well explained, and an application with coroutines does not need it.

#### TLS with a private CA and with a client certificate

`ValkeyConfig.withTrustedCertificates(pem: ByteArray)` and `withClientCertificate(certificatePem: ByteArray, privateKeyPem: ByteArray)`. The arrays are copied; `toString` only says whether they are set; with TLS off, the call that completes the combination throws `IllegalArgumentException`. The private key is treated as the password. What GLIDE 2.6.0 does with them is measured in §5.1. The contract that follows: the CA given replaces those of the system, it is not added to them; PEM that is not well formed, and an encrypted key, is rejected in the call, with a message that holds nothing of the arrays, because GLIDE quotes a damaged line in its log, with the key in it, and accepts a CA that is not PEM in silence. Well formed means: every line with `-----` is only a BEGIN or END marker, with a label of capital letters, digits and spaces (up to 64) and nothing but spaces after it, each BEGIN is closed by its END, and inside there is only base64. What the base64 holds is not checked. Turning off the verification of the certificate is not offered. Renewing a certificate means building a new `ValkeyConfig` with the new PEM, creating a new `SmartCaches` with it, checking that it connected, moving to caches created from it, and closing the old one when no `write` is running on it and no changed key is waiting to be deleted from Valkey.

#### Proof: comparison with Valkey used directly

A program of its own, outside `build` and CI, that anyone can repeat with one command. No new dependency. It compares `remote`, `tiered` and the code that is usually written by hand with GLIDE: `GET`, decode, or read the source and `SET` with TTL; on a change, write the source and `DEL`. The same client, codec, values, TTL and request timeout in the three.

| Scenario | What is measured |
|---|---|
| Repeated reads, 1 and 64 callers | Reads per second, p50 and p99 |
| Changes, 1 and 64 callers, on different keys and on a single one | Changes per second, p50 and p99 |
| 1 000 simultaneous reads of a missing key, source of 50 ms | Calls to the source, and time until all have the value |
| Two instances that read and change the same keys | Old values read, and for how long |
| Valkey down 10 s, with reads and changes: once paused, once stopped and started with its data | Errors, slowest operation, calls to the source, and old values after it is back |

- **The code by hand,** fixed so that two people write the same: a read that fails is caught and uses the source; a `DEL` that fails is logged and not retried; the same limit of requests in flight as the library.
- **An old value:** each value carries a version that grows. A read is old if it started after a change returned and gives a lower version. The two instances run in one JVM, with one clock.
- The size of the values, the number of keys, the hit rate, the TTL and the calls that the source admits at once are fixed and published.
- At least three runs per scenario, alternating the order; the median and the range are published, with the machine, the versions and the command.
- The result goes to `docs/performance.md` whatever it is, with what the library costs in a plain read and in a change (in `tiered`, a `DEL` and a `PUBLISH`; and the changes of one key go one at a time, §3.2). It says that the server is local, without a real network, and that the code by hand could be improved: the comparison is with the usual one, not with the best possible.
- No threshold in CI: the numbers depend on the machine.
- It runs first, on 0.1.1, and again before publishing, to see whether the events cost anything.

#### Debts

- **Real failover,** with a real Valkey: a cluster with replicas whose primary stops, and a single server that becomes a replica (`READONLY`) and then a primary again. It checks what §3.3 and §3.4 say. If it shows a failure, it is reported before fixing it; what loses data beyond §3.3 and §3.4 stops the publication until the maintainer decides.
- **`check-gradle-verification.sh`** also rejects the verification turned off or made lenient outside its XML: in workflows and scripts, the long command line option (`dependency-verification`, with one or two dashes) with any value but `strict`, `-F` with `off` or `lenient`, and the system property with any value but `strict`; in every `gradle.properties`, that property with any value but `strict`. The build scripts and the Kotlin of `build-logic` also reject those options and that property, and `disableDependencyVerification` and any `dependencyVerificationMode`. Its limits are in ADR-027.
- **README:** the first page keeps what is needed to choose a mode, start, and go to production; the detail moves to pages under `docs/`, which the build already compiles. Nothing is deleted without saying where it went.

#### Order

| Task | What | Why there |
|---|---|---|
| 12.1 | Comparison with Valkey used directly | It measures 0.1.1 before touching it |
| 12.2 | Listener and events of an outage | The delivery of events, with the simplest ones |
| 12.3 | Event of the refused changes | It uses that delivery |
| 12.3.1 | Shared code | 12.4 touches what is repeated today |
| 12.4 | `write` returns the result | It cannot stop throwing before 12.3 |
| 12.5 | URL and log of GLIDE | Independent |
| 12.6 | Real failover | It uses the events to check what is reported |
| 12.7 | TLS | Independent; measured, see §5.1 |
| 12.8 | Shorter README | It describes what is already done |
| 12.9 | Guard of the dependency verification | Independent |
| 12.10 | Publication of 0.2.0 | It repeats the comparison |

#### Out of 0.2.0

- **Counters of hits and misses, and events of loads: to 0.3.0.** None of the goals needs them, and what counts as a hit has to be settled first: a caller that joins a load, a `null`, unreadable bytes, a key that skips Valkey.
- An event for a notice that Valkey refuses (`PUBLISH`): the old value lasts at most `localTtl`.
- Several listeners, removing one, or choosing its thread. A `write` that returns the status. Accepting in one mode the options of another.

### 0.3.0: counters

Counters that the application reads: hits and misses per level, and events of loads (duration, success, failure, timeout). To settle: the definitions above, whether invalidations are counted (own, received or both), and the measured cost on a read from memory.

Events that an application can create in its tests: the constructors of `OutageStartedEvent`, `OutageEndedEvent` and `RefusedChangesEvent` are `internal`, so a listener can only be tested with a real Valkey, or by having it pass the data to a function of its own. To settle: public constructors, or another way to create them that lets a field be added later without breaking the API.

### Under consideration

Integrations with a framework or with another library are only made if users ask for them, and always as separate artifacts. With the events and counters, each application can already connect its own metrics.

- OpenTelemetry (optional module): publishes the events and counters as metrics. Depends only on the OpenTelemetry API. It would change decision C (§4).
- Micrometer (optional module): the same metrics, with the same names.
- Spring Boot starter (optional module): configures the caches from `application.yml`. Spring Boot 3 and later require Java 17, and the library is Java 11.
- Cache annotations for Spring (`@Cacheable` style).
- Ktor integration.
- Caching of absences: off by default, with its own short TTL.
- Refresh before expiry for frequently read keys.
