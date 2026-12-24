# Compared with other options

Back to the [README](../README.md).

Checked in the official documentation of each project on 2026-12-22; check them again before you decide. smart-cache is narrower than JetCache and Redisson: no method annotations, no framework integration and no metrics. GLIDE client-side caching is a feature of the Valkey client, not a cache library of this kind.

- **[JetCache](https://github.com/alibaba/jetcache/blob/master/docs/EN/Readme.md)** is a Java cache abstraction with annotation-based method caching and two-level caching. It can invalidate the local caches of other JVMs after an update when you [set `syncLocal` and a `broadcastChannel`](https://github.com/alibaba/jetcache/blob/master/docs/EN/GettingStarted.md). Version 2.8 and later need Java 17; 2.7 and earlier run on Java 8.
- **[Redisson](https://redisson.pro/docs/data-and-services/collections/)** offers a map with a local cache (`getLocalCachedMap`, in the open-source version) whose instances exchange update and invalidation events over a pub/sub channel, with configurable synchronization and reconnection strategies. Its [Spring Cache and JCache variants with local cache](https://redisson.pro/docs/cache-api-implementations/) are available only in Redisson PRO.
- **[GLIDE client-side caching](https://glide.valkey.io/concepts/client-features/client-side-caching/)** caches, inside the client, the responses of `GET`, `MGET`, `HGETALL` and `SMEMBERS`. By default entries expire only by TTL; server-assisted invalidation is opt-in and requires RESP3. It can fit when you want to cache Valkey reads directly, including changes made by other clients. smart-cache instead keeps decoded objects, loads from your source of truth, and only learns of changes made through it.
