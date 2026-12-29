# Performance, compared with Valkey used directly

Back to the [README](../README.md).

This page compares `remote` and `tiered` with a cache written by hand over GLIDE, the client that the library uses. The three use the same client, codec, values, TTL and request timeout.

## Read this first

- The server is local: one Valkey in Docker, on the same machine, without a real network. With a real network, every trip to Valkey costs more, for all three.
- The numbers depend on the machine and are not a promise. Compare within a table, not with a table from another machine.
- The code by hand is the usual one, not the best possible. It could be improved, for example with a single load per key or with retried deletions.
- Each cell is the median and the range (lowest and highest) of 3 runs. When the ranges overlap, there is no conclusion.

## Results

<!-- results:begin -->
### Repeated reads of loaded keys (`reads`)

| case | subject | per second | p50 | p99 |
| --- | --- | --- | --- | --- |
| callers: 1 | remote | 1,693 (1,691–1,887) | 606 µs (489 µs–610 µs) | 780 µs (765 µs–1.3 ms) |
| callers: 1 | tiered | 6,616,554 (6,463,129–6,968,740) | 0.08 µs (0.08 µs–0.08 µs) | 1.13 µs (1.04 µs–1.13 µs) |
| callers: 1 | by hand | 1,768 (1,732–1,838) | 557 µs (520 µs–592 µs) | 783 µs (707 µs–1.3 ms) |
| callers: 64 | remote | 58,964 (46,997–60,907) | 1.1 ms (1.0 ms–1.2 ms) | 2.0 ms (1.9 ms–3.6 ms) |
| callers: 64 | tiered | 7,027,111 (6,977,205–7,099,004) | 0.67 µs (0.63 µs–0.67 µs) | 1.25 µs (1.21 µs–1.25 µs) |
| callers: 64 | by hand | 58,063 (45,526–60,504) | 1.1 ms (1.0 ms–1.2 ms) | 2.3 ms (1.8 ms–4.3 ms) |

### Changes (`changes`)

| case | subject | per second | p50 | p99 |
| --- | --- | --- | --- | --- |
| callers: 1, keys: 1,000 | remote | 1,650 (1,620–1,651) | 624 µs (622 µs–630 µs) | 788 µs (772 µs–810 µs) |
| callers: 1, keys: 1,000 | tiered | 842 (831–863) | 1.2 ms (1.2 ms–1.2 ms) | 1.5 ms (1.4 ms–2.3 ms) |
| callers: 1, keys: 1,000 | by hand | 1,756 (1,754–1,857) | 584 µs (559 µs–585 µs) | 715 µs (698 µs–804 µs) |
| callers: 64, keys: 1,000 | remote | 61,622 (59,185–62,463) | 971 µs (967 µs–1.0 ms) | 2.4 ms (2.3 ms–2.4 ms) |
| callers: 64, keys: 1,000 | tiered | 29,002 (28,919–29,066) | 2.1 ms (2.1 ms–2.1 ms) | 4.1 ms (4.0 ms–4.2 ms) |
| callers: 64, keys: 1,000 | by hand | 68,802 (67,639–70,089) | 883 µs (861 µs–899 µs) | 1.8 ms (1.7 ms–1.9 ms) |
| callers: 1, keys: 1 | remote | 1,751 (1,700–1,944) | 579 µs (487 µs–608 µs) | 760 µs (736 µs–765 µs) |
| callers: 1, keys: 1 | tiered | 874 (866–941) | 1.2 ms (993 µs–1.2 ms) | 1.5 ms (1.4 ms–2.1 ms) |
| callers: 1, keys: 1 | by hand | 1,840 (1,823–1,876) | 568 µs (513 µs–572 µs) | 691 µs (689 µs–728 µs) |
| callers: 64, keys: 1 | remote | 1,821 (1,806–1,847) | 35.4 ms (34.9 ms–35.6 ms) | 43.1 ms (38.9 ms–52.6 ms) |
| callers: 64, keys: 1 | tiered | 1,798 (1,791–1,808) | 35.6 ms (35.4 ms–35.8 ms) | 42.7 ms (41.2 ms–42.9 ms) |
| callers: 64, keys: 1 | by hand | 70,989 (70,310–71,834) | 864 µs (859 µs–880 µs) | 1.6 ms (1.5 ms–1.8 ms) |

### Simultaneous reads of a missing key (`missing`)

| subject | calls to the source per key | until all have the value |
| --- | --- | --- |
| remote | 1 (1–1) | 64.7 ms (61.7 ms–65.2 ms) |
| tiered | 1 (1–1) | 63.5 ms (62.9 ms–66.2 ms) |
| by hand | 1,000 (1,000–1,000) | 1.16 s (1.15 s–1.17 s) |

### Two instances that read and change the same keys (`two-instances`)

| subject | reads | changes | old reads | old reads, % of reads | oldest age | errors |
| --- | --- | --- | --- | --- | --- | --- |
| remote | 52,861 (51,216–53,123) | 1,294 (1,276–1,295) | 171 (114–224) | 0.33 % (0.22 %–0.42 %) | 898.3 ms (813.1 ms–1.20 s) | 0 (0–0) |
| tiered | 105,590 (96,753–107,032) | 1,148 (1,096–1,150) | 401 (385–828) | 0.40 % (0.38 %–0.77 %) | 1.52 s (1.08 s–2.60 s) | 0 (0–0) |
| by hand | 54,100 (53,277–54,159) | 1,304 (1,296–1,312) | 442 (210–533) | 0.83 % (0.39 %–0.98 %) | 1.25 s (804.1 ms–1.68 s) | 0 (0–0) |

### Valkey down: paused (`paused`)

| case | subject | reads | reads, p50 | errors | slowest operation | calls to the source | calls to the source per read | old reads | old reads, % of reads | oldest age | last old read started after |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| down | remote | 19,011 (18,528–20,792) | 8.9 ms (8.3 ms–9.0 ms) | 0 (0–0) | 1.01 s (1.01 s–1.05 s) | 18,919 (18,409–20,676) | 0.99 (0.99–1.00) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| down | tiered | 47,883 (47,855–48,572) | 1.58 µs (1.58 µs–1.58 µs) | 0 (0–0) | 1.01 s (1.01 s–1.02 s) | 895 (892–904) | 0.02 (0.02–0.02) | 7,773 (7,628–8,017) | 16.24 % (15.93 %–16.51 %) | 8.94 s (8.88 s–8.96 s) | still at the end (still at the end–still at the end) |
| down | by hand | 288 (288–288) | 1.01 s (1.01 s–1.02 s) | 0 (0–0) | 1.03 s (1.02 s–1.09 s) | 288 (287–288) | 1.00 (1.00–1.00) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| back | remote | 38,353 (37,408–38,603) | 3.6 ms (3.6 ms–3.6 ms) | 0 (0–0) | 25.9 ms (18.7 ms–75.6 ms) | 5,546 (5,468–5,932) | 0.15 (0.14–0.15) | 0 (0–24) | 0.00 % (0.00 %–0.06 %) | 0 s (0 s–4.96 s) | none (none–still at the end) |
| back | tiered | 63,850 (63,324–64,093) | 1.75 µs (1.71 µs–1.75 µs) | 0 (0–0) | 18.6 ms (15.6 ms–23.8 ms) | 1,683 (1,673–1,723) | 0.03 (0.03–0.03) | 3,121 (2,938–3,185) | 4.93 % (4.58 %–4.99 %) | 10.94 s (10.88 s–10.97 s) | 1.95 s (1.93 s–1.96 s) |
| back | by hand | 42,225 (41,092–43,612) | 3.3 ms (2.7 ms–3.3 ms) | 0 (0–0) | 60.0 ms (17.9 ms–171.1 ms) | 1,053 (1,049–1,066) | 0.02 (0.02–0.03) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |

### Valkey down: stopped and started with its data (`stopped`)

| case | subject | reads | reads, p50 | errors | slowest operation | calls to the source | calls to the source per read | old reads | old reads, % of reads | oldest age | last old read started after |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| down | remote | 20,896 (20,672–21,377) | 8.9 ms (8.9 ms–8.9 ms) | 0 (0–0) | 29.6 ms (20.6 ms–1.00 s) | 20,733 (20,528–21,216) | 0.99 (0.99–0.99) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| down | tiered | 53,822 (53,735–54,194) | 1.54 µs (1.50 µs–1.63 µs) | 0 (0–0) | 28.4 ms (23.4 ms–1.00 s) | 962 (939–969) | 0.02 (0.02–0.02) | 9,540 (8,689–9,792) | 17.73 % (16.03 %–18.22 %) | 10.04 s (9.93 s–10.04 s) | still at the end (still at the end–still at the end) |
| down | by hand | 288 (288–288) | 1.01 s (1.01 s–1.02 s) | 0 (0–0) | 1.02 s (1.02 s–1.02 s) | 288 (288–288) | 1.00 (1.00–1.00) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| back | remote | 32,156 (32,126–37,615) | 4.5 ms (3.6 ms–4.5 ms) | 0 (0–0) | 19.0 ms (17.0 ms–24.8 ms) | 14,476 (10,518–14,583) | 0.45 (0.28–0.45) | 0 (0–2,883) | 0.00 % (0.00 %–7.66 %) | 0 s (0 s–16.87 s) | none (none–6.48 s) |
| back | tiered | 63,973 (63,677–63,978) | 1.58 µs (1.46 µs–1.63 µs) | 0 (0–0) | 21.1 ms (21.0 ms–23.5 ms) | 1,928 (1,907–1,930) | 0.03 (0.03–0.03) | 12,239 (12,118–12,627) | 19.13 % (19.03 %–19.74 %) | 16.85 s (16.83 s–16.89 s) | 6.56 s (6.53 s–6.56 s) |
| back | by hand | 34,817 (34,631–36,741) | 3.4 ms (3.3 ms–3.4 ms) | 0 (0–0) | 1.02 s (1.01 s–1.02 s) | 941 (918–949) | 0.03 (0.03–0.03) | 663 (556–675) | 1.84 % (1.60 %–1.91 %) | 21.36 s (21.30 s–22.51 s) | still at the end (still at the end–still at the end) |

Each cell: median (lowest–highest) of 3 runs.

### Parameters

- Every scenario: 3 runs, the order of the three subjects rotating; a new Valkey server and new instances for each subject and run. Value: a version and a payload of 1,024 bytes, encoded with ProtoBuf. TTL 10 min. Request timeout 1 s. The source admits 50 calls at once. Keys chosen uniformly at random. Library options at their defaults apart from the TTL.
- Valkey: one server in Docker on the same machine, no real network, `appendonly yes`, `appendfsync everysec`, no TLS.
- `reads`: 1,000 keys, all loaded before measuring (hit rate 100 %); callers 1 and 64 in a closed loop; 1 s of warm-up, 3 s measured.
- `changes`: as `reads`, each operation a change (the source takes no time), on 1,000 keys or on a single one. The keys are not loaded: they are not in Valkey.
- `missing`: 1,000 simultaneous reads of a missing key, source of 50 ms; 1 warm-up key and 5 measured keys per run (the figure of a run is the median of its keys).
- `two-instances`: 2 instances, 100 keys, 16 readers per instance with a pause of 2 ms, a writer per instance with a pause of 10 ms, source of 5 ms, 8 s after 1 s of warm-up.
- `paused` and `stopped`: 2 instances, 1,000 keys, 16 readers per instance with a pause of 5 ms, a writer per instance with a pause of 20 ms, source of 5 ms. One load that the outage does not interrupt, in five phases: 2 s healthy; "going down", while Valkey is paused (`docker pause`) or stopped (`docker stop`); 10 s "down", after that command returns; "returning", while the command that brings it back runs (`docker unpause`, or a start with its data); and 12 s "back". The results have two cases, "down" and "back", with the same columns, each for the phase of its name. The reads of "going down" and "returning" are in neither case, because Valkey may still, or already, answer during them. In the case "down", "errors" also counts those of "going down" and of operations that started healthy, and "slowest operation" covers "going down" and "down". In the case "back", "errors" and "slowest operation" cover "returning" and "back". Calls to the source are counted when they are made, the rest by the phase in which the operation started. "last old read started after" counts from the start of the phase of the case; "still at the end" means that it started in the last second of that phase. No column counts the changes of the outage; their errors and times do count in the "errors" and "slowest operation" columns.
- A reader or a writer waits for its answer, and then its pause, before its next operation, so a slow subject does fewer reads: compare the calls to the source per read, not only the calls.
- An old read: it started after a change of its key had returned and gave an earlier version.
- "oldest age": how long the value of an old read had been old when the read started, counted from the first newer change that returned (in `paused` and `stopped`, that change may have been made before the phase). The column gives the oldest one.

### Environment

- Date: 2026-12-28
- CPU: Apple M1, 8 cores; memory: 16.0 GiB
- OS: Mac OS X 27.2.1
- JVM: OpenJDK 64-Bit Server VM 21.0.13.0.3, maximum heap 2.0 GiB
- Docker 29.5.2, with 4 CPUs and 5.8 GiB
- Valkey 9.2.1; valkey-glide 2.6.0; smart-cache 0.1.1
- Command: `./gradlew :smart-cache:compareWithValkey -Pcomparison.publish`
<!-- results:end -->

## What to look at

- `tiered` reads from memory. Its table has all its keys in memory, so it is its best case. A key that is not in memory costs the trip to Valkey, as in `remote`.
- A change in `tiered` costs two trips to Valkey, a `DEL` and a `PUBLISH`, one after the other. In `remote` and by hand, it costs one.
- The changes of a single key go one at a time in the library, each one a round trip. With many callers changing the same key, the code by hand is much faster. The library does it this way because GLIDE does not keep the order of its calls, and a value stored before the change could stay.
- A missing key is loaded once per instance. By hand, it is loaded once per caller.
- None of the three is free of old values: a load in one instance can cross a change made in another. In `tiered`, a read can also be old until the notice arrives. That value stays until the next change of the key or until its TTL, so a few old reads "at the end" of an outage can come from a crossing like this one, and not from the outage. See [the guarantees](../README.md#guarantees-you-can-read-old-data).
- With Valkey down, `tiered` serves from memory what the other instance changed. In these runs that was between 16 % and 18 % of its reads. Those old reads are the price of not asking the source. `remote` asks the source on every read, because the comparison leaves `outageTtl` unset. By hand, every read waits for the request timeout.
- When Valkey is back, old reads go on until the instances leave outage mode, each one at its own time. In `tiered` the last one started about 2 s after Valkey was back in `paused`, and about 6.5 s after in `stopped`. In `remote` it depends on which instance leaves first: until the one that made a change deletes the key, Valkey still has the old value, and the other can read it. That happened in one of the three runs of `stopped` (2,883 old reads, 7.66 %, the last one after 6.48 s); the other two had none. By hand, a deletion that failed is not retried: there are fewer old reads, but they were still there at the end, 12 s later, and the old value can stay until its TTL. See [When Valkey fails](../README.md#when-valkey-fails).

## The code by hand

This is the cache written by hand that the comparison uses, copied from its source file:

```kotlin
/**
 * A cache written by hand over GLIDE, as applications usually do it: read through with a TTL, and delete on change.
 *
 * - [get] takes the value from Valkey. If it is not there, it loads it from the source and stores it.
 * - If Valkey cannot be read, the source answers and nothing is stored.
 * - [write] changes the source and then deletes the key. A deletion that fails is logged and not tried again.
 * - At most 500 requests are in flight, as in the library; the others wait for a place.
 *
 * Nothing is kept in memory, and simultaneous reads of a missing key each load it.
 */
internal class HandWrittenCache(
    private val client: BaseClient,
    private val prefix: String,
    private val ttl: Duration,
    private val load: suspend (Long) -> Item?,
) {
    private val logger = System.getLogger(HandWrittenCache::class.java.name)
    private val requests = Semaphore(500)

    suspend fun get(key: Long): Item? {
        val cached =
            try {
                val bytes = requests.withPermit { client.get(gs("$prefix:$key")).await() }
                bytes?.let { ProtoBuf.decodeFromByteArray(Item.serializer(), it.bytes) }
            } catch (failure: Exception) {
                // The cancellation of the caller goes on; anything else is a failure of Valkey.
                currentCoroutineContext().ensureActive()
                logger.log(System.Logger.Level.WARNING, "Reading from Valkey failed: ${failure.javaClass.simpleName}")
                return load(key)
            }
        if (cached != null) return cached
        val loaded = load(key) ?: return null
        store(key, loaded)
        return loaded
    }

    suspend fun <R> write(
        key: Long,
        change: suspend () -> R,
    ): R {
        val result = change()
        delete(key)
        return result
    }

    private suspend fun store(
        key: Long,
        item: Item,
    ) {
        try {
            val value = gs(ProtoBuf.encodeToByteArray(Item.serializer(), item))
            val expiry = SetOptions.Expiry.Milliseconds(ttl.inWholeMilliseconds)
            val options = SetOptions.builder().expiry(expiry).build()
            requests.withPermit { client.set(gs("$prefix:$key"), value, options).await() }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            logger.log(System.Logger.Level.WARNING, "Storing in Valkey failed: ${failure.javaClass.simpleName}")
        }
    }

    private suspend fun delete(key: Long) {
        try {
            requests.withPermit { client.del(arrayOf(gs("$prefix:$key"))).await() }
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            logger.log(System.Logger.Level.WARNING, "Deleting from Valkey failed: ${failure.javaClass.simpleName}")
        }
    }
}
```

## Repeat it

You need Docker running, about 15 minutes, and nothing else using the machine. Then run `./gradlew :smart-cache:compareWithValkey`.

- To run one scenario, add `-Pcomparison.scenario=reads`. The names are `reads`, `changes`, `missing`, `two-instances`, `paused` and `stopped`.
- The output goes to `smart-cache/build/comparison/results.md`, and each run to `runs.md` in the same directory.
- `-Pcomparison.publish` replaces the results of this page, between its two markers. It works only with a complete run, without `-Pcomparison.scenario`.
