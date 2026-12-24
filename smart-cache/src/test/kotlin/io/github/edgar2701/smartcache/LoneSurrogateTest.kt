// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache

import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration.Companion.minutes

/**
 * Decision of the maintainer (task 5, round 1): a key whose text holds a lone UTF-16 surrogate is rejected with
 * [IllegalArgumentException] in every mode and operation, before anything touches the source, L1, L2 or the bus. Its
 * UTF-8 form would turn the surrogate into `?`, and two different keys would share one entry in Valkey.
 */
class LoneSurrogateTest {
    private val loneKeys =
        listOf(
            "\uD800abc",
            "ab\uD800c",
            "abc\uD800",
            "\uDC00abc",
            "ab\uDC00c",
            "abc\uDC00",
            "\uDC00\uD800", // a pair in the wrong order is two lone surrogates
        )

    /** A valid surrogate pair: an emoji. */
    private val emojiKey = "a\uD83D\uDE00b"

    private enum class Mode { LOCAL, REMOTE, TIERED }

    private class Env(
        val caches: SmartCaches,
        val l2: InMemoryL2Store?,
        val hub: InMemoryBusHub?,
    )

    private fun TestScope.open(mode: Mode): Env =
        when (mode) {
            Mode.LOCAL -> {
                Env(localCaches(), null, null)
            }

            Mode.REMOTE -> {
                InMemoryL2Store().let { Env(remoteCaches(it), it, null) }
            }

            Mode.TIERED -> {
                val l2 = InMemoryL2Store()
                val hub = InMemoryBusHub()
                Env(tieredCaches(l2, hub.bus()), l2, hub)
            }
        }

    private fun assertFixedMessage(
        error: IllegalArgumentException,
        key: String,
    ) {
        val message = error.message.orEmpty()
        assertTrue(message.contains("surrogate"), message)
        assertFalse(message.contains(key), "the message holds the key")
    }

    @Test
    fun `get, put, invalidate and write reject a key with a lone surrogate in every mode, touching nothing`() {
        for (mode in Mode.values()) {
            for (key in loneKeys) {
                runTest {
                    val env = open(mode)
                    var sourceCalls = 0
                    val texts = env.caches.cache<String, String>("texts", source = { "v".also { sourceCalls++ } }) { ttl = 10.minutes }
                    var blockRan = false

                    val errors =
                        listOf(
                            assertThrowsSuspend<IllegalArgumentException> { texts.get(key) },
                            assertThrowsSuspend<IllegalArgumentException> { texts.put(key, "value") },
                            assertThrowsSuspend<IllegalArgumentException> { texts.invalidate(key) },
                            assertThrowsSuspend<IllegalArgumentException> { texts.write(key) { blockRan = true } },
                            assertThrowsSuspend<IllegalArgumentException> { texts.write("valid", key) { blockRan = true } },
                        )

                    errors.forEach { assertFixedMessage(it, key) }
                    val where = "$mode, key ${key.map { "%04X".format(it.code) }}"
                    assertEquals(0, sourceCalls, where)
                    assertFalse(blockRan, "$where: write ran its block")
                    assertEquals(0L, env.caches.localEntryCount("texts"), where)
                    env.l2?.let { assertTrue(it.events.isEmpty(), "$where: L2 was touched: ${it.events}") }
                    env.hub?.let { assertTrue(it.published.isEmpty(), "$where: the bus was touched") }
                    env.caches.close()
                }
            }
        }
    }

    @Test
    fun `a key function that produces a lone surrogate is rejected too`() {
        for (mode in Mode.values()) {
            runTest {
                val env = open(mode)
                var sourceCalls = 0
                val users =
                    env.caches.cache<Long, String>("users", key = { "id\uD800$it" }, source = { "v".also { sourceCalls++ } }) {
                        ttl = 10.minutes
                    }

                assertThrowsSuspend<IllegalArgumentException> { users.get(1) }

                assertEquals(0, sourceCalls, mode.name)
                env.l2?.let { assertTrue(it.events.isEmpty()) }
                env.caches.close()
            }
        }
    }

    @Test
    fun `a key with a valid surrogate pair works in every mode`() {
        for (mode in Mode.values()) {
            runTest {
                val env = open(mode)
                var sourceCalls = 0
                val texts = env.caches.cache<String, String>("texts", source = { "loaded".also { sourceCalls++ } }) { ttl = 10.minutes }

                assertEquals("loaded", texts.get(emojiKey), mode.name)
                texts.put(emojiKey, "put")
                assertEquals("put", texts.get(emojiKey), mode.name)
                texts.invalidate(emojiKey)
                assertEquals("saved", texts.write(emojiKey) { "saved" })

                assertEquals(1, sourceCalls, mode.name)
                env.l2?.let { assertTrue(it.events.contains("DEL app:texts:$emojiKey"), "${it.events}") }
                env.caches.close()
            }
        }
    }

    @Test
    fun `a cache name with a lone surrogate is rejected at creation without the name in the message`() {
        for (mode in Mode.values()) {
            runTest {
                val env = open(mode)
                for (name in listOf("us\uD800ers", "users\uDC00", "\uD83D\uDE00")) {
                    val error =
                        assertThrows<IllegalArgumentException>(mode.name) {
                            env.caches.cache<String, String>(name, source = { null }) { ttl = 1.minutes }
                        }
                    assertFalse(error.message.orEmpty().contains(name))
                }
                env.caches.close()
            }
        }
    }

    @Test
    fun `remote and tiered reject a prefix with a lone surrogate before connecting`() {
        // Nothing listens on port 1: an attempt to connect would fail with SmartCacheException, not this.
        val config = ValkeyConfig.host("127.0.0.1").withPort(1).withTls(false)
        for (prefix in listOf("app\uD800", "\uDC00app", "a\uD83D\uDE00p")) {
            val remote = assertThrows<IllegalArgumentException> { SmartCaches.remote(config, prefix) }
            val tiered = assertThrows<IllegalArgumentException> { SmartCaches.tiered(config, prefix) }
            assertFalse(remote.message.orEmpty().contains(prefix))
            assertFalse(tiered.message.orEmpty().contains(prefix))
        }
    }
}
