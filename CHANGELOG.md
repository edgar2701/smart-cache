# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [0.2.0] - 2026-12-31

The API only adds, but behaviour changes: above all, `write` no longer throws when Valkey refuses to delete a key. Before you update, read the first entry, and *Fixed* for an exception of `invalidate` and `put`.

### Changed

- **`write` and `writeAll` return the result of the block even if Valkey refuses to delete a key.** Before, they threw `InvalidationFailedException`, although the source was already written, and a `write` inside the block of another cut it short. If you catch that exception, delete that `catch` and register a `SmartCacheListener`: `onRefusedChanges` tells you of the refusal. `invalidate` and `put` still throw `SmartCacheException`, and an `Error` is still thrown.
- New log line, also without a listener: at most once per minute and cache, a `WARNING` with how many changed keys Valkey refused and how many changes are not tracked. It contains the name of the cache and no keys.
- New log line: a `WARNING` when Valkey refuses a change made after `close()` (the block of a `write` that was still running). Of this line and that of a change not sent after `close()`, only one is written, once, and only if `close()` did not already warn. It contains no keys.
- The startup warning, when Valkey does not answer, now also names the certificates.
- `ValkeyConfig.toString()` ends with whether the certificates are set (`trustedCertificates` and `clientCertificate`), never with their content.

### Deprecated

- `InvalidationFailedException`: it is no longer thrown, and it will be removed in 1.0. Use `SmartCacheListener`.

### Added

- An optional listener, `SmartCacheListener`, that you pass to `SmartCaches.remote` or `SmartCaches.tiered`: it tells your application when an outage of Valkey starts and ends, and when Valkey refuses to delete or replace changed keys (`onRefusedChanges`): how many, how many were deleted later, and how many nobody will send any more. The refused changes are at most one event per second and cache. It runs on a daemon thread of its own, `smart-cache-events`, so a listener that is slow or fails does not affect the cache. With a listener, `close()` can take up to 1 s more.
- A comparison of `remote` and `tiered` with Valkey used directly, that anyone can repeat, in `docs/performance.md`.
- `ValkeyConfig.fromUrl`: the configuration from a URL with the scheme `redis`, `rediss`, `valkey` or `valkeys`, with percent-encoded credentials. What it does not accept is rejected, with a message that never holds a part of the URL.
- `SmartCaches.setValkeyClientLog`: the level of the native log of the Valkey client, and optionally a file for it. You no longer have to declare `valkey-glide` to change it; if you did it only for that, you can remove it.
- `ValkeyConfig.withTrustedCertificates` and `ValkeyConfig.withClientCertificate`: TLS with a private CA, and with a client certificate, both in PEM format. The CA you give replaces those of the system. The private key must be unencrypted, and it is never logged or shown by `toString()`. The form of the PEM is checked when you set it (its markers, and only Base64 inside), but not whether it holds a valid certificate or key.

### Fixed

- A `write`, `invalidate` or `put` whose order to Valkey failed in an unexpected way (not a refusal nor a lack of answer) left the old value in Valkey, and the same instance went on reading it until `ttl`. Its key is now treated as a refused one: it is not read from Valkey, and its deletion is tried again.
- If such an order was cancelled by something other than the caller, `invalidate` and `put` threw a bare `CancellationException`. They now throw `SmartCacheException`.

## [0.1.1] - 2026-12-28

Fixes only: the public API does not change. If you use `remote` or `tiered`, update: 0.1.0 can serve an old value for longer than it should after a failover, a refused change or a load that coincides with a change.

### Changed

- The warning of a refused read or store of a load is logged at most once per minute for each cache, operation and class name, with the number of those omitted.
- A change of a key now waits for the store in Valkey of a load of that same key, if one is in progress; and a load does not store its value while a change of its key is in progress.
- New log lines: a `WARNING` when Valkey refuses to delete or replace changed keys, an `INFO` when none is left, and a `WARNING` when the `ttl` of some passes first. None contains keys.
- The limit of 100 000 changed keys kept in memory, and the warning of `close()`, also count the keys whose deletion is being tried again or is done in the background.

### Fixed

- A deletion that Valkey refuses while an instance recovers from an outage (for example `READONLY` or `NOREPLICAS` during a failover) is now tried again until Valkey accepts it or the `ttl` passes. Before, the key was forgotten and the instance could serve its old value until `ttl`.
- A load that was under way when `write`, `invalidate` or `put` ended could store the previous value in Valkey after the change, and the same instance then read it until `ttl`. A load no longer stores its value once the key changed in its instance.
- A change of a key could make a load under way of an unrelated key of the same cache not store its value, so the source was asked again. A load is now discarded only when its own key changes.
- While Valkey was down, a load that started during a `put` of the same key could replace the value of the `put` in memory by the one it read from the source, up to `outageTtl`.
- On a cluster whose configured node was down while the rest worked, a read that Valkey refused (for example `WRONGTYPE`) put the instance in outage mode, emptying its memory, again and again. It is now treated as what it is, a refusal of that read.
- A change that Valkey refused (for example during a failover, or in a cluster with a node down and a long `requestTimeout`) was forgotten after the exception, and the old value could be served until `ttl`. Now the exception is still thrown, the deletion is retried in the background, in rounds 5 s apart, until Valkey accepts it or `ttl` passes, and the instance does not read the key from Valkey meanwhile. The limit of 100 000 changed keys applies.
- On a cluster, a notice that ended without an answer could be only logged and lost; now the instance enters outage mode and publishes it on recovery.
- After an outage, a value loaded just before the return to normal mode could stay in memory although Valkey did not have it. The memory is now emptied again after the return.
- A load that exceeded `loadTimeout` could make a newer load or a `put` of the same key not keep its value in memory.
- A client created while the instance was closing could stay open.
- With a `requestTimeout` below 1 s, a slow connection was given up before 2 s and taken for a refusal.
- Under sustained writes, an instance could stay in outage mode after Valkey was back, emptying its memory again and again. The recovery now goes over the changed keys once, up to 50 at a time, goes back to normal and deletes in the background those that changed meanwhile.

### Known issues

- GLIDE writes one `ERROR` line when an instance is closed while a `SUBSCRIBE` is still in progress. It loses nothing.
- A `tiered` instance whose ACL user lacks `UNSUBSCRIBE` (which the `ACL SETUSER` example of the documentation grants) makes GLIDE write one `ERROR` line on each close.
- With a request timeout of more than about 5 s, a single server behind something that accepts the connection and then closes it, such as a proxy in front of a server that is down, can make `remote` and `tiered` throw at startup instead of starting in outage mode.
- On a cluster whose configured node is down while the rest works, a change that Valkey refuses still puts the instance in outage mode, and so do some refused reads: see [docs/cluster.md](docs/cluster.md).

## [0.1.0] - 2026-12-24

First version. Java 11 or later, and Kotlin 2.2 or later to compile Kotlin code against it; `io.github.edgar2701:smart-cache`.

### Added

- One API over one source of truth in three modes: `local` (memory), `remote` (Valkey through GLIDE 2.6.0) and `tiered` (both, with invalidation notices over pub/sub).
- `InvalidationFailedException`: thrown by `write` and `writeAll` when the block completed and Valkey refused the delete, so that you do not repeat a write that was applied.
- One load per key and instance; `write`, `invalidate` and `put`; keys of type `String`, `Int`, `Long`, `UUID` or converted by a `key` function.
- Values stored in Valkey as protobuf without a codec of your own: `@Serializable` Kotlin classes, classes generated by `protoc`, `String` and `ByteArray`.
- Outage mode: when Valkey does not answer, the caches keep working from the source and recover on their own.
- Java API with `CompletableFuture` (`asAsync()`).
- Connection settings built with `ValkeyConfig.host(...)` and `with...` methods, the same from Kotlin and Java.
- README with compiled examples, the guarantees and the accepted risks, with pages under `docs/` for permissions, clusters and the comparison.
- Open-source project documents: contributing guide, code of conduct, security policy, maintainers and issue and pull request templates.

### Known issues

- A `tiered` instance whose ACL user lacks `UNSUBSCRIBE` (which the `ACL SETUSER` example of the documentation grants) makes GLIDE write one `ERROR` line on each close.
- With a request timeout of more than about 5 s, a single server behind something that accepts the connection and then closes it, such as a proxy in front of a server that is down, can make `remote` and `tiered` throw at startup instead of starting in outage mode.
