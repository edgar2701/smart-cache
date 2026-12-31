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
| callers: 1 | remote | 1,669 (1,649–1,717) | 614 µs (610 µs–615 µs) | 735 µs (712 µs–807 µs) |
| callers: 1 | tiered | 7,014,869 (6,950,229–7,023,034) | 0.08 µs (0.08 µs–0.08 µs) | 1.08 µs (1.08 µs–1.08 µs) |
| callers: 1 | by hand | 1,732 (1,728–1,752) | 591 µs (589 µs–594 µs) | 724 µs (676 µs–730 µs) |
| callers: 64 | remote | 60,789 (58,316–62,412) | 1.0 ms (1.0 ms–1.1 ms) | 2.1 ms (1.7 ms–2.1 ms) |
| callers: 64 | tiered | 7,030,081 (6,577,397–7,092,171) | 0.67 µs (0.67 µs–0.71 µs) | 1.21 µs (1.21 µs–1.21 µs) |
| callers: 64 | by hand | 59,892 (59,578–60,813) | 1.0 ms (1.0 ms–1.0 ms) | 1.9 ms (1.7 ms–2.0 ms) |

### Changes (`changes`)

| case | subject | per second | p50 | p99 |
| --- | --- | --- | --- | --- |
| callers: 1, keys: 1,000 | remote | 1,698 (1,475–1,775) | 542 µs (535 µs–614 µs) | 737 µs (700 µs–2.7 ms) |
| callers: 1, keys: 1,000 | tiered | 824 (769–1,017) | 1.1 ms (943 µs–1.2 ms) | 1.8 ms (1.4 ms–4.9 ms) |
| callers: 1, keys: 1,000 | by hand | 1,814 (1,704–2,296) | 574 µs (440 µs–598 µs) | 687 µs (625 µs–695 µs) |
| callers: 64, keys: 1,000 | remote | 65,000 (43,203–66,100) | 945 µs (925 µs–1.3 ms) | 2.0 ms (2.0 ms–4.4 ms) |
| callers: 64, keys: 1,000 | tiered | 29,566 (29,062–29,655) | 2.1 ms (2.1 ms–2.1 ms) | 3.9 ms (3.6 ms–4.1 ms) |
| callers: 64, keys: 1,000 | by hand | 70,691 (69,955–74,609) | 856 µs (837 µs–867 µs) | 1.8 ms (1.3 ms–1.9 ms) |
| callers: 1, keys: 1 | remote | 1,755 (1,223–1,873) | 521 µs (509 µs–596 µs) | 797 µs (725 µs–5.0 ms) |
| callers: 1, keys: 1 | tiered | 904 (804–985) | 1.1 ms (953 µs–1.2 ms) | 1.4 ms (1.4 ms–3.7 ms) |
| callers: 1, keys: 1 | by hand | 1,936 (1,828–1,961) | 487 µs (467 µs–576 µs) | 678 µs (666 µs–696 µs) |
| callers: 64, keys: 1 | remote | 1,679 (1,560–1,865) | 35.8 ms (34.8 ms–36.5 ms) | 96.7 ms (37.1 ms–233.7 ms) |
| callers: 64, keys: 1 | tiered | 1,844 (1,364–1,857) | 35.0 ms (34.8 ms–37.6 ms) | 44.7 ms (37.9 ms–456.0 ms) |
| callers: 64, keys: 1 | by hand | 73,773 (72,218–73,842) | 847 µs (846 µs–870 µs) | 1.3 ms (1.3 ms–1.4 ms) |

### Simultaneous reads of a missing key (`missing`)

| subject | calls to the source per key | until all have the value |
| --- | --- | --- |
| remote | 1 (1–1) | 61.0 ms (60.6 ms–64.0 ms) |
| tiered | 1 (1–1) | 63.2 ms (63.0 ms–65.5 ms) |
| by hand | 1,000 (1,000–1,000) | 1.15 s (1.15 s–1.16 s) |

### Two instances that read and change the same keys (`two-instances`)

| subject | reads | changes | old reads | old reads, % of reads | oldest age | errors |
| --- | --- | --- | --- | --- | --- | --- |
| remote | 51,859 (51,822–53,011) | 1,269 (1,265–1,270) | 76 (12–154) | 0.15 % (0.02 %–0.29 %) | 1.30 s (174.7 ms–1.64 s) | 0 (0–0) |
| tiered | 102,191 (98,648–103,119) | 1,096 (1,064–1,110) | 353 (96–509) | 0.35 % (0.10 %–0.49 %) | 1.29 s (960.8 ms–1.89 s) | 0 (0–0) |
| by hand | 52,333 (50,538–53,266) | 1,277 (1,233–1,281) | 399 (228–491) | 0.76 % (0.45 %–0.92 %) | 1.92 s (1.88 s–2.45 s) | 0 (0–0) |

### Valkey down: paused (`paused`)

| case | subject | reads | reads, p50 | errors | slowest operation | calls to the source | calls to the source per read | old reads | old reads, % of reads | oldest age | last old read started after |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| down | remote | 24,092 (23,621–24,806) | 5.9 ms (5.9 ms–6.3 ms) | 0 (0–0) | 1.01 s (1.01 s–1.06 s) | 23,937 (23,494–24,656) | 0.99 (0.99–0.99) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| down | tiered | 48,375 (47,649–48,542) | 1.50 µs (1.46 µs–1.50 µs) | 0 (0–0) | 1.01 s (1.01 s–1.01 s) | 890 (875–891) | 0.02 (0.02–0.02) | 7,816 (7,705–8,059) | 16.17 % (16.10 %–16.66 %) | 8.96 s (8.92 s–10.04 s) | still at the end (still at the end–still at the end) |
| down | by hand | 288 (288–288) | 1.01 s (1.01 s–1.01 s) | 0 (0–0) | 1.02 s (1.01 s–1.02 s) | 286 (285–288) | 0.99 (0.99–1.00) | 0 (0–1) | 0.00 % (0.00 %–0.35 %) | 0 s (0 s–5.03 s) | none (none–still at the end) |
| back | remote | 37,278 (35,450–37,452) | 3.7 ms (3.6 ms–3.8 ms) | 0 (0–0) | 31.6 ms (27.7 ms–267.0 ms) | 6,558 (6,317–6,576) | 0.18 (0.17–0.18) | 4 (0–20) | 0.01 % (0.00 %–0.06 %) | 1.10 s (0 s–7.15 s) | still at the end (none–still at the end) |
| back | tiered | 67,599 (67,517–67,813) | 1.50 µs (1.42 µs–1.50 µs) | 0 (0–0) | 30.6 ms (19.9 ms–41.6 ms) | 1,718 (1,693–1,745) | 0.03 (0.03–0.03) | 3,203 (3,194–3,387) | 4.73 % (4.72 %–5.01 %) | 11.00 s (10.96 s–16.61 s) | 1.99 s (1.94 s–6.30 s) |
| back | by hand | 39,955 (39,595–40,003) | 3.2 ms (3.2 ms–3.2 ms) | 0 (0–0) | 26.4 ms (24.3 ms–53.7 ms) | 1,031 (1,030–1,039) | 0.03 (0.03–0.03) | 0 (0–24) | 0.00 % (0.00 %–0.06 %) | 0 s (0 s–6.30 s) | none (none–still at the end) |

### Valkey down: stopped and started with its data (`stopped`)

| case | subject | reads | reads, p50 | errors | slowest operation | calls to the source | calls to the source per read | old reads | old reads, % of reads | oldest age | last old read started after |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| down | remote | 26,125 (25,864–26,510) | 6.1 ms (6.0 ms–6.2 ms) | 0 (0–0) | 48.0 ms (35.3 ms–53.5 ms) | 25,936 (25,656–26,300) | 0.99 (0.99–0.99) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| down | tiered | 53,142 (50,242–53,401) | 1.25 µs (1.25 µs–1.33 µs) | 0 (0–0) | 1.01 s (21.2 ms–1.02 s) | 959 (937–980) | 0.02 (0.02–0.02) | 9,589 (8,585–9,681) | 17.96 % (17.09 %–18.22 %) | 10.08 s (9.99 s–12.12 s) | still at the end (still at the end–still at the end) |
| down | by hand | 288 (288–288) | 1.01 s (1.01 s–1.01 s) | 0 (0–0) | 1.02 s (1.02 s–1.06 s) | 288 (288–288) | 1.00 (1.00–1.00) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| back | remote | 33,590 (33,101–37,007) | 5.7 ms (3.7 ms–5.8 ms) | 0 (0–0) | 96.5 ms (31.3 ms–401.0 ms) | 17,645 (11,079–18,188) | 0.53 (0.30–0.54) | 0 (0–2,527) | 0.00 % (0.00 %–6.83 %) | 0 s (0 s–16.91 s) | none (none–6.16 s) |
| back | tiered | 64,424 (63,181–66,173) | 1.29 µs (1.17 µs–1.29 µs) | 0 (0–0) | 50.2 ms (44.9 ms–181.2 ms) | 2,173 (1,947–2,603) | 0.03 (0.03–0.04) | 11,651 (10,679–12,448) | 18.44 % (16.14 %–19.32 %) | 17.01 s (16.92 s–24.25 s) | still at the end (6.49 s–still at the end) |
| back | by hand | 31,768 (28,828–33,864) | 3.3 ms (3.1 ms–3.4 ms) | 0 (0–0) | 1.01 s (1.01 s–1.02 s) | 883 (823–920) | 0.03 (0.03–0.03) | 578 (424–600) | 1.71 % (1.47 %–1.89 %) | 22.12 s (20.79 s–22.58 s) | still at the end (still at the end–still at the end) |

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

- Date: 2026-12-29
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
- When Valkey is back, old reads go on until the instances leave outage mode, each one at its own time, normally in less than 8 s. This is most of the old reads of `tiered` after an outage. In `remote` it depends on which instance leaves first: until the one that made a change deletes the key, Valkey still has the old value, and the other can read it. That happened in one of the three runs of `stopped` (2,527 old reads, 6.83 %, the last one after 6.16 s); the other two had none. "Still at the end" does not say how many reads were old by then: it can be a single key. By hand, a deletion that failed is not retried: there are fewer old reads than in `tiered`, but in `stopped` they were still there at the end, 12 s later, in all the runs, and the old value can stay until its TTL. See [When Valkey fails](valkey-down.md#when-valkey-fails).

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
