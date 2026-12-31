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
| callers: 1 | remote | 1,699 (1,557–1,877) | 523 µs (514 µs–599 µs) | 859 µs (733 µs–2.6 ms) |
| callers: 1 | tiered | 7,233,667 (7,022,133–7,403,411) | 0.08 µs (0.08 µs–0.08 µs) | 1.17 µs (1.13 µs–1.17 µs) |
| callers: 1 | by hand | 1,779 (1,768–1,781) | 582 µs (581 µs–583 µs) | 734 µs (734 µs–772 µs) |
| callers: 64 | remote | 60,884 (53,959–60,936) | 1.0 ms (1.0 ms–1.1 ms) | 1.9 ms (1.9 ms–2.7 ms) |
| callers: 64 | tiered | 7,100,251 (7,083,681–7,117,617) | 0.63 µs (0.58 µs–0.63 µs) | 1.21 µs (1.17 µs–1.21 µs) |
| callers: 64 | by hand | 59,091 (44,825–60,585) | 1.0 ms (1.0 ms–1.2 ms) | 2.1 ms (1.8 ms–4.3 ms) |

### Changes (`changes`)

| case | subject | per second | p50 | p99 |
| --- | --- | --- | --- | --- |
| callers: 1, keys: 1,000 | remote | 1,728 (1,678–1,744) | 601 µs (517 µs–614 µs) | 778 µs (770 µs–1.6 ms) |
| callers: 1, keys: 1,000 | tiered | 849 (832–857) | 1.2 ms (1.1 ms–1.2 ms) | 1.6 ms (1.6 ms–2.7 ms) |
| callers: 1, keys: 1,000 | by hand | 1,864 (1,775–1,960) | 518 µs (500 µs–582 µs) | 744 µs (736 µs–908 µs) |
| callers: 64, keys: 1,000 | remote | 63,014 (59,940–65,392) | 951 µs (928 µs–1.0 ms) | 2.2 ms (2.0 ms–2.3 ms) |
| callers: 64, keys: 1,000 | tiered | 29,347 (28,994–29,388) | 2.1 ms (2.1 ms–2.1 ms) | 4.0 ms (3.7 ms–4.1 ms) |
| callers: 64, keys: 1,000 | by hand | 72,040 (65,274–72,408) | 849 µs (847 µs–918 µs) | 1.7 ms (1.5 ms–1.9 ms) |
| callers: 1, keys: 1 | remote | 1,805 (1,776–1,814) | 551 µs (518 µs–556 µs) | 782 µs (752 µs–1.2 ms) |
| callers: 1, keys: 1 | tiered | 923 (909–926) | 1.1 ms (1.1 ms–1.1 ms) | 1.5 ms (1.5 ms–2.0 ms) |
| callers: 1, keys: 1 | by hand | 1,877 (1,846–1,891) | 535 µs (506 µs–560 µs) | 726 µs (698 µs–1.1 ms) |
| callers: 64, keys: 1 | remote | 1,848 (1,842–1,855) | 34.4 ms (34.2 ms–34.5 ms) | 47.8 ms (45.5 ms–58.3 ms) |
| callers: 64, keys: 1 | tiered | 1,809 (1,799–1,844) | 34.9 ms (34.4 ms–35.5 ms) | 44.0 ms (43.4 ms–66.7 ms) |
| callers: 64, keys: 1 | by hand | 68,379 (65,953–71,331) | 876 µs (865 µs–908 µs) | 1.9 ms (1.6 ms–2.0 ms) |

### Simultaneous reads of a missing key (`missing`)

| subject | calls to the source per key | until all have the value |
| --- | --- | --- |
| remote | 1 (1–1) | 62.9 ms (62.3 ms–65.4 ms) |
| tiered | 1 (1–1) | 65.0 ms (60.8 ms–65.0 ms) |
| by hand | 1,000 (1,000–1,000) | 1.16 s (1.15 s–1.17 s) |

### Two instances that read and change the same keys (`two-instances`)

| subject | reads | changes | old reads | old reads, % of reads | oldest age | errors |
| --- | --- | --- | --- | --- | --- | --- |
| remote | 56,755 (54,912–56,927) | 1,314 (1,295–1,316) | 155 (145–241) | 0.27 % (0.25 %–0.44 %) | 1.19 s (1.13 s–3.03 s) | 0 (0–0) |
| tiered | 107,062 (106,942–108,644) | 1,152 (1,140–1,156) | 78 (70–464) | 0.07 % (0.07 %–0.43 %) | 335.7 ms (265.7 ms–1.48 s) | 0 (0–0) |
| by hand | 57,104 (55,343–57,618) | 1,318 (1,312–1,328) | 187 (165–247) | 0.34 % (0.29 %–0.43 %) | 1.16 s (1.12 s–1.33 s) | 0 (0–0) |

### Valkey down: paused (`paused`)

| case | subject | reads | reads, p50 | errors | slowest operation | calls to the source | calls to the source per read | old reads | old reads, % of reads | oldest age | last old read started after |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| down | remote | 24,251 (23,617–24,936) | 6.0 ms (5.8 ms–6.3 ms) | 0 (0–0) | 1.01 s (1.01 s–1.04 s) | 24,060 (23,473–24,767) | 0.99 (0.99–0.99) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| down | tiered | 48,362 (48,071–48,641) | 1.46 µs (1.46 µs–1.50 µs) | 0 (0–0) | 1.01 s (1.01 s–1.03 s) | 890 (890–893) | 0.02 (0.02–0.02) | 7,828 (7,675–7,970) | 16.09 % (15.87 %–16.58 %) | 8.93 s (8.90 s–8.93 s) | still at the end (still at the end–still at the end) |
| down | by hand | 288 (288–288) | 1.01 s (1.01 s–1.01 s) | 0 (0–0) | 1.02 s (1.01 s–1.02 s) | 286 (286–288) | 0.99 (0.99–1.00) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| back | remote | 39,294 (37,636–39,995) | 3.8 ms (3.5 ms–4.1 ms) | 0 (0–0) | 21.2 ms (18.7 ms–21.9 ms) | 6,981 (6,932–7,145) | 0.18 (0.18–0.19) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| back | tiered | 68,354 (68,308–68,533) | 1.54 µs (1.54 µs–1.63 µs) | 0 (0–0) | 24.3 ms (19.6 ms–29.3 ms) | 1,699 (1,689–1,705) | 0.02 (0.02–0.02) | 3,195 (3,182–3,286) | 4.67 % (4.64 %–4.81 %) | 10.84 s (10.84 s–11.01 s) | 1.99 s (1.99 s–1.99 s) |
| back | by hand | 41,387 (41,244–41,739) | 3.4 ms (3.4 ms–3.5 ms) | 0 (0–0) | 21.6 ms (19.3 ms–25.0 ms) | 1,052 (1,051–1,057) | 0.03 (0.03–0.03) | 0 (0–29) | 0.00 % (0.00 %–0.07 %) | 0 s (0 s–19.37 s) | none (none–8.12 s) |

### Valkey down: stopped and started with its data (`stopped`)

| case | subject | reads | reads, p50 | errors | slowest operation | calls to the source | calls to the source per read | old reads | old reads, % of reads | oldest age | last old read started after |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| down | remote | 26,115 (26,048–27,154) | 6.3 ms (5.9 ms–6.3 ms) | 0 (0–0) | 26.8 ms (14.2 ms–55.5 ms) | 25,915 (25,867–26,958) | 0.99 (0.99–0.99) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| down | tiered | 53,344 (51,509–53,450) | 1.46 µs (1.42 µs–1.54 µs) | 0 (0–0) | 19.9 ms (19.8 ms–1.01 s) | 953 (937–977) | 0.02 (0.02–0.02) | 9,787 (9,407–9,854) | 18.35 % (18.26 %–18.44 %) | 10.14 s (10.07 s–10.16 s) | still at the end (still at the end–still at the end) |
| down | by hand | 320 (320–320) | 1.01 s (1.01 s–1.01 s) | 0 (0–0) | 1.02 s (1.01 s–1.02 s) | 320 (320–320) | 1.00 (1.00–1.00) | 0 (0–0) | 0.00 % (0.00 %–0.00 %) | 0 s (0 s–0 s) | none (none–none) |
| back | remote | 38,869 (35,713–39,195) | 3.7 ms (3.7 ms–5.7 ms) | 0 (0–0) | 25.5 ms (19.5 ms–32.2 ms) | 11,280 (10,846–18,338) | 0.29 (0.28–0.51) | 2,944 (0–3,165) | 7.57 % (0.00 %–8.08 %) | 16.84 s (0 s–16.87 s) | 6.30 s (none–6.31 s) |
| back | tiered | 66,210 (66,180–66,590) | 1.54 µs (1.50 µs–1.58 µs) | 0 (0–0) | 21.2 ms (14.5 ms–104.1 ms) | 1,936 (1,928–2,605) | 0.03 (0.03–0.04) | 12,041 (6,753–12,481) | 18.19 % (10.14 %–18.86 %) | 16.90 s (16.85 s–16.99 s) | 6.31 s (6.31 s–still at the end) |
| back | by hand | 34,401 (33,679–34,783) | 3.3 ms (3.3 ms–3.5 ms) | 0 (0–0) | 1.01 s (1.01 s–1.02 s) | 932 (901–954) | 0.03 (0.03–0.03) | 535 (526–567) | 1.56 % (1.51 %–1.68 %) | 22.76 s (21.56 s–23.92 s) | still at the end (still at the end–still at the end) |

Each cell: median (lowest–highest) of 3 runs.

### Parameters

- Every scenario: 3 runs, the order of the three subjects rotating; a new Valkey server and new instances for each subject and run. Value: a version and a payload of 1,024 bytes, encoded with ProtoBuf. TTL 10 min. Request timeout 1 s. The source admits 50 calls at once. Keys chosen uniformly at random. Library options at their defaults apart from the TTL.
- Valkey: one server in Docker on the same machine, no real network, `appendonly yes`, `appendfsync everysec`, no TLS.
- `reads`: 1,000 keys, all loaded before measuring (hit rate 100 %); callers 1 and 64 in a closed loop; 1 s of warm-up, 3 s measured.
- `changes`: as `reads`, each operation a change (the source takes no time), on 1,000 keys or on a single one. The keys are not loaded: they are not in Valkey.
- `missing`: 1,000 simultaneous reads of a missing key, source of 50 ms; 1 warm-up key and 5 measured keys per run (the figure of a run is the median of its keys).
- `two-instances`: 2 instances, 100 keys, 16 readers per instance with a pause of 2 ms, a writer per instance with a pause of 10 ms, source of 5 ms, 8 s after 1 s of warm-up.
- `paused` and `stopped`: 2 instances, 1,000 keys, 16 readers per instance with a pause of 5 ms, a writer per instance with a pause of 20 ms, source of 5 ms. One load that the outage does not interrupt, in five phases: 2 s healthy; "going down", while Valkey is paused (`docker pause`) or stopped (`docker stop`); 10 s "down", after that command returns and, in `stopped`, the ports of the server refuse connections; "returning", while the command that brings it back runs (`docker unpause`, or a start with its data); and 12 s "back". The results have two cases, "down" and "back", with the same columns, each for the phase of its name. The reads of "going down" and "returning" are in neither case, because Valkey may still, or already, answer during them. In the case "down", "errors" also counts those of "going down" and of operations that started healthy, and "slowest operation" covers "going down" and "down". In the case "back", "errors" and "slowest operation" cover "returning" and "back". Calls to the source are counted when they are made, the rest by the phase in which the operation started. "last old read started after" counts from the start of the phase of the case; "still at the end" means that it started in the last second of that phase. No column counts the changes of the outage; their errors and times do count in the "errors" and "slowest operation" columns.
- A reader or a writer waits for its answer, and then its pause, before its next operation, so a slow subject does fewer reads: compare the calls to the source per read, not only the calls.
- An old read: it started after a change of its key had returned and gave an earlier version.
- "oldest age": how long the value of an old read had been old when the read started, counted from the first newer change that returned (in `paused` and `stopped`, that change may have been made before the phase). The column gives the oldest one.

### Environment

- Date: 2026-12-31
- CPU: Apple M1, 8 cores; memory: 16.0 GiB
- OS: Mac OS X 27.2.1
- JVM: OpenJDK 64-Bit Server VM 21.0.13.0.3, maximum heap 2.0 GiB
- Docker 29.5.2, with 4 CPUs and 5.8 GiB
- Valkey 9.2.1; valkey-glide 2.6.0; smart-cache 0.2.0
- Command: `./gradlew :smart-cache:compareWithValkey -Pcomparison.publish`
<!-- results:end -->

## What to look at

- `tiered` reads from memory. Its table has all its keys in memory, so it is its best case. A key that is not in memory costs the trip to Valkey, as in `remote`.
- A change in `tiered` costs two trips to Valkey, a `DEL` and a `PUBLISH`, one after the other. In `remote` and by hand, it costs one.
- The changes of a single key go one at a time in the library, each one a round trip. With many callers changing the same key, the code by hand is much faster. The library does it this way because GLIDE does not keep the order of its calls, and a value stored before the change could stay.
- A missing key is loaded once per instance. By hand, it is loaded once per caller.
- None of the three is free of old values: a load in one instance can cross a change made in another. In `tiered`, a read can also be old until the notice arrives. That value stays until the next change of the key or until its TTL, so a few old reads "at the end" of an outage can come from a crossing like this one, and not from the outage. See [the guarantees](../README.md#guarantees-you-can-read-old-data).
- With Valkey down, `tiered` serves from memory what the other instance changed. In these runs that was between 16 % and 18 % of its reads. Those old reads are the price of not asking the source. `remote` asks the source on every read, because the comparison leaves `outageTtl` unset. By hand, every read waits for the request timeout.
- When Valkey is back, old reads go on until the instances leave outage mode, each one at its own time, normally in less than 8 s. This is most of the old reads of `tiered` after an outage. In `remote` it depends on which instance leaves first: until the one that made a change deletes the key, Valkey still has the old value, and the other can read it. That happened in two of the three runs of `stopped` (2,944 and 3,165 old reads, 7.57 % and 8.08 %, the last one after about 6.3 s); the other one had none. "Still at the end" does not say how many reads were old by then: it can be a single key. By hand, a deletion that failed is not retried: there are fewer old reads than in `tiered`, but in `stopped` they were still there at the end, 12 s later, in all the runs, and the old value can stay until its TTL. See [When Valkey fails](valkey-down.md#when-valkey-fails).

## What changed since 0.1.1

The same comparison was run with 0.1.1 on 2026-12-29, on the same machine; its tables are in the [history of this page](https://github.com/edgar2701/smart-cache/blob/af4b86e/docs/performance.md).

- No change in speed that can be attributed to the version. The code by hand, which is the same, varies between the two runs about as much as the library: its reads in `two-instances` went from 52,333 to 57,104, and those of `remote` from 51,859 to 56,755. In the tables of reads and changes per second, the largest difference in proportion is in `remote` with 64 callers that change a single key, from 1,679 to 1,848, and there the ranges overlap.
- In `stopped`, `remote` returned old values after the outage in two of the three runs, and in one of three with 0.1.1. It depends on which instance recovers first, so three runs do not say that it is more frequent now.
- The "down" figures of `stopped` start a little later than those of 0.1.1, because the comparison now also waits until the ports of the stopped server refuse connections.
- The comparison registers no listener, so it does not measure what one costs.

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
