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
| callers: 1 | remote | 1,842 (1,800–1,871) | 526 µs (523 µs–545 µs) | 716 µs (693 µs–1.2 ms) |
| callers: 1 | tiered | 6,973,861 (6,694,818–7,100,341) | 0.08 µs (0.08 µs–0.08 µs) | 1.13 µs (1.08 µs–1.17 µs) |
| callers: 1 | by hand | 1,857 (1,832–2,040) | 557 µs (474 µs–566 µs) | 769 µs (747 µs–840 µs) |
| callers: 64 | remote | 60,853 (58,588–62,296) | 1.0 ms (1.0 ms–1.1 ms) | 2.3 ms (1.9 ms–2.3 ms) |
| callers: 64 | tiered | 7,054,445 (6,513,251–7,057,427) | 0.71 µs (0.67 µs–0.71 µs) | 1.21 µs (1.21 µs–1.21 µs) |
| callers: 64 | by hand | 61,382 (60,464–61,637) | 1.0 ms (1.0 ms–1.0 ms) | 1.9 ms (1.8 ms–1.9 ms) |

### Changes (`changes`)

| case | subject | per second | p50 | p99 |
| --- | --- | --- | --- | --- |
| callers: 1, keys: 1,000 | remote | 1,855 (1,745–2,209) | 465 µs (446 µs–604 µs) | 714 µs (609 µs–723 µs) |
| callers: 1, keys: 1,000 | tiered | 883 (882–922) | 1.2 ms (1.0 ms–1.2 ms) | 1.4 ms (1.4 ms–1.5 ms) |
| callers: 1, keys: 1,000 | by hand | 2,094 (1,848–2,115) | 463 µs (457 µs–570 µs) | 688 µs (649 µs–691 µs) |
| callers: 64, keys: 1,000 | remote | 63,092 (61,509–63,494) | 962 µs (942 µs–978 µs) | 2.3 ms (2.1 ms–2.4 ms) |
| callers: 64, keys: 1,000 | tiered | 29,152 (28,986–29,561) | 2.1 ms (2.1 ms–2.1 ms) | 4.0 ms (4.0 ms–4.2 ms) |
| callers: 64, keys: 1,000 | by hand | 71,775 (68,964–74,742) | 858 µs (831 µs–867 µs) | 1.6 ms (1.5 ms–2.0 ms) |
| callers: 1, keys: 1 | remote | 1,878 (1,813–1,927) | 543 µs (496 µs–561 µs) | 706 µs (698 µs–741 µs) |
| callers: 1, keys: 1 | tiered | 927 (877–967) | 993 µs (990 µs–1.0 ms) | 2.3 ms (1.4 ms–3.2 ms) |
| callers: 1, keys: 1 | by hand | 1,905 (1,901–2,171) | 542 µs (455 µs–559 µs) | 652 µs (651 µs–668 µs) |
| callers: 64, keys: 1 | remote | 1,973 (1,902–2,225) | 32.7 ms (28.1 ms–34.0 ms) | 38.9 ms (36.1 ms–47.8 ms) |
| callers: 64, keys: 1 | tiered | 1,910 (1,884–1,985) | 33.7 ms (31.2 ms–34.0 ms) | 51.8 ms (38.3 ms–52.1 ms) |
| callers: 64, keys: 1 | by hand | 72,077 (70,429–72,647) | 852 µs (843 µs–872 µs) | 1.6 ms (1.6 ms–1.8 ms) |

### Simultaneous reads of a missing key (`missing`)

| subject | calls to the source per key | until all have the value |
| --- | --- | --- |
| remote | 1 (1–1) | 67.0 ms (66.3 ms–68.2 ms) |
| tiered | 1 (1–1) | 69.8 ms (66.9 ms–73.3 ms) |
| by hand | 1,000 (1,000–1,000) | 1.27 s (1.27 s–1.27 s) |

### Two instances that read and change the same keys (`two-instances`)

| subject | reads | changes | old reads | old reads, % of reads | oldest age | errors |
| --- | --- | --- | --- | --- | --- | --- |
| remote | 48,827 (48,555–48,977) | 1,261 (1,254–1,262) | 189 (163–476) | 0.39 % (0.33 %–0.98 %) | 678.9 ms (617.5 ms–2.55 s) | 0 (0–0) |
| tiered | 99,978 (99,169–100,113) | 1,138 (1,126–1,148) | 335 (220–422) | 0.33 % (0.22 %–0.43 %) | 1.59 s (1.15 s–1.74 s) | 0 (0–0) |
| by hand | 48,469 (44,833–49,846) | 1,256 (1,182–1,272) | 346 (178–638) | 0.69 % (0.40 %–1.32 %) | 1.33 s (1.22 s–2.38 s) | 0 (0–0) |

### Valkey down: paused (`paused`)

| subject | down: reads | down: reads, p50 | down: errors | going down and down: slowest operation | down: calls to the source | down: calls to the source per read | down: old reads | back: errors | back: slowest operation | back: old reads | back: last old read started after |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| remote | 18,817 (18,498–19,075) | 9.0 ms (9.0 ms–9.0 ms) | 0 (0–0) | 1.02 s (1.01 s–1.06 s) | 18,708 (18,396–18,949) | 0.99 (0.99–0.99) | 0 (0–0) | 0 (0–0) | 18.9 ms (18.5 ms–36.6 ms) | 0 (0–1) | none (none–3.15 s) |
| tiered | 48,124 (47,891–48,569) | 1.50 µs (1.42 µs–1.63 µs) | 0 (0–0) | 1.01 s (1.01 s–1.02 s) | 894 (884–900) | 0.02 (0.02–0.02) | 7,679 (7,676–8,085) | 0 (0–0) | 20.9 ms (18.3 ms–124.2 ms) | 3,169 (3,036–3,271) | 1.98 s (1.93 s–1.98 s) |
| by hand | 288 (288–288) | 1.01 s (1.01 s–1.02 s) | 0 (0–0) | 1.02 s (1.02 s–1.03 s) | 286 (285–287) | 0.99 (0.99–1.00) | 0 (0–1) | 0 (0–0) | 19.0 ms (18.8 ms–27.3 ms) | 0 (0–51) | none (none–still at the end) |

### Valkey down: stopped and started with its data (`stopped`)

| subject | down: reads | down: reads, p50 | down: errors | going down and down: slowest operation | down: calls to the source | down: calls to the source per read | down: old reads | back: errors | back: slowest operation | back: old reads | back: last old read started after |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| remote | 21,281 (20,672–23,215) | 8.9 ms (8.0 ms–9.0 ms) | 0 (0–0) | 34.8 ms (21.6 ms–53.0 ms) | 21,129 (20,491–23,021) | 0.99 (0.99–0.99) | 0 (0–0) | 0 (0–0) | 19.2 ms (17.3 ms–20.4 ms) | 0 (0–5) | none (none–still at the end) |
| tiered | 53,682 (53,364–53,949) | 1.50 µs (1.46 µs–1.58 µs) | 0 (0–0) | 19.7 ms (18.3 ms–20.4 ms) | 978 (974–981) | 0.02 (0.02–0.02) | 9,809 (9,504–9,906) | 0 (0–0) | 16.1 ms (14.5 ms–29.9 ms) | 12,585 (2,226–12,755) | still at the end (6.53 s–still at the end) |
| by hand | 288 (288–288) | 1.01 s (1.01 s–1.02 s) | 0 (0–0) | 1.02 s (1.02 s–1.02 s) | 288 (288–288) | 1.00 (1.00–1.00) | 0 (0–0) | 0 (0–0) | 1.02 s (1.02 s–1.02 s) | 587 (440–758) | still at the end (still at the end–still at the end) |

Each cell: median (lowest–highest) of 3 runs.

### Parameters

- Every scenario: 3 runs, the order of the three subjects rotating; a new Valkey server and new instances for each subject and run. Value: a version and a payload of 1,024 bytes, encoded with ProtoBuf. TTL 10 min. Request timeout 1 s. The source admits 50 calls at once. Keys chosen uniformly at random. Library options at their defaults apart from the TTL.
- Valkey: one server in Docker on the same machine, no real network, `appendonly yes`, `appendfsync everysec`, no TLS.
- `reads`: 1,000 keys, all loaded before measuring (hit rate 100 %); callers 1 and 64 in a closed loop; 1 s of warm-up, 3 s measured.
- `changes`: as `reads`, each operation a change (the source takes no time), on 1,000 keys or on a single one. The keys are not loaded: they are not in Valkey.
- `missing`: 1,000 simultaneous reads of a missing key, source of 50 ms; 1 warm-up key and 5 measured keys per run (the figure of a run is the median of its keys).
- `two-instances`: 2 instances, 100 keys, 16 readers per instance with a pause of 2 ms, a writer per instance with a pause of 10 ms, source of 5 ms, 8 s after 1 s of warm-up.
- `paused` and `stopped`: 2 instances, 1,000 keys, 16 readers per instance with a pause of 5 ms, a writer per instance with a pause of 20 ms, source of 5 ms. One load that the outage does not interrupt, in five phases: 2 s healthy; "going down", while Valkey is paused (`docker pause`) or stopped (`docker stop`); 10 s "down", after that command returns; "returning", while the command that brings it back runs (`docker unpause`, or a start with its data); and 12 s "back". The reads of "going down" and "returning" are in no column, because Valkey may still, or already, answer during them. The errors of "going down" are added to "down: errors", and its operations count in "going down and down: slowest operation"; the errors of "returning" are added to "back: errors". Calls to the source are counted when they are made, the rest by the phase in which the operation started. The errors of operations that started healthy are added to "down: errors". "back: slowest operation" covers "returning" and "back". No column counts the changes of the outage; their errors and times do count in the error and slowest-operation columns.
- A reader or a writer waits for its answer, and then its pause, before its next operation, so a slow subject does fewer reads: compare the calls to the source per read, not only the calls.
- An old read: it started after a change of its key had returned and gave an earlier version.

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
- With Valkey down, `tiered` serves from memory what the other instance changed. Those old reads during the outage are the price of not asking the source. An instance keeps doing so until it leaves outage mode, some seconds after Valkey is back, and each instance leaves it at its own time. `remote` asks the source on every read, because the comparison leaves `outageTtl` unset. By hand, every read waits for the request timeout, and a deletion that failed is not retried: the old value can stay until its TTL. See [When Valkey fails](../README.md#when-valkey-fails).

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
