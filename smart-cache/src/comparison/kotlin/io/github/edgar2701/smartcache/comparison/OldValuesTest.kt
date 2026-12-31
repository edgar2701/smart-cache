// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.comparison

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** PLAN §8: a read is old if it started after a change returned and gives a lower version. */
class OldValuesTest {
    private var now = 0L
    private val old = OldValues { now }

    private fun changeReturnedAt(
        time: Long,
        key: Long,
        version: Long,
    ) {
        now = time
        old.changeReturned(key, version)
    }

    @Test
    fun `a key that never changed has no old reads`() {
        assertNull(old.ageOfRead(key = 1, startedAt = 100, version = 0))
    }

    @Test
    fun `a read that started before the change returned is not old`() {
        changeReturnedAt(100, key = 1, version = 1)

        assertNull(old.ageOfRead(key = 1, startedAt = 99, version = 0))
    }

    @Test
    fun `a read that started at the instant the change returned is not old`() {
        changeReturnedAt(100, key = 1, version = 1)

        assertNull(old.ageOfRead(key = 1, startedAt = 100, version = 0))
    }

    @Test
    fun `a read that started after the change returned with a lower version is old, with its age`() {
        changeReturnedAt(100, key = 1, version = 1)

        assertEquals(1L, old.ageOfRead(key = 1, startedAt = 101, version = 0))
        assertEquals(400L, old.ageOfRead(key = 1, startedAt = 500, version = 0))
    }

    @Test
    fun `the time is taken when the change is reported, not when the read is judged`() {
        changeReturnedAt(100, key = 1, version = 1)
        now = 10_000

        assertEquals(50L, old.ageOfRead(key = 1, startedAt = 150, version = 0))
    }

    @Test
    fun `the same or a higher version is not old`() {
        changeReturnedAt(100, key = 1, version = 3)

        assertNull(old.ageOfRead(key = 1, startedAt = 500, version = 3))
        assertNull(old.ageOfRead(key = 1, startedAt = 500, version = 4))
    }

    @Test
    fun `changes that return out of order`() {
        changeReturnedAt(100, key = 1, version = 6)
        changeReturnedAt(200, key = 1, version = 5)

        assertNull(old.ageOfRead(key = 1, startedAt = 90, version = 4))
        assertEquals(50L, old.ageOfRead(key = 1, startedAt = 150, version = 4))
        assertEquals(150L, old.ageOfRead(key = 1, startedAt = 250, version = 4))
        // Version 5 is older than 6 although its change returned later.
        assertEquals(200L, old.ageOfRead(key = 1, startedAt = 300, version = 5))
        assertNull(old.ageOfRead(key = 1, startedAt = 300, version = 6))
    }

    @Test
    fun `with several newer changes the age counts from the one that returned first`() {
        changeReturnedAt(100, key = 1, version = 1)
        changeReturnedAt(200, key = 1, version = 2)
        changeReturnedAt(300, key = 1, version = 3)

        assertEquals(900L, old.ageOfRead(key = 1, startedAt = 1_000, version = 0))
        assertEquals(800L, old.ageOfRead(key = 1, startedAt = 1_000, version = 1))
        assertEquals(700L, old.ageOfRead(key = 1, startedAt = 1_000, version = 2))
        assertNull(old.ageOfRead(key = 1, startedAt = 1_000, version = 3))
    }

    @Test
    fun `keys are independent`() {
        changeReturnedAt(100, key = 1, version = 5)
        changeReturnedAt(400, key = 2, version = 1)

        assertNull(old.ageOfRead(key = 3, startedAt = 500, version = 0))
        assertNull(old.ageOfRead(key = 2, startedAt = 300, version = 0))
        assertEquals(100L, old.ageOfRead(key = 2, startedAt = 500, version = 0))
        assertEquals(400L, old.ageOfRead(key = 1, startedAt = 500, version = 0))
    }

    @Test
    fun `changes reported from many threads are all kept`() {
        val clock = AtomicLong()
        val shared = OldValues { clock.incrementAndGet() }

        List(8) { writer ->
            thread {
                repeat(1_000) { shared.changeReturned(key = writer.toLong() % 2, version = it * 8L + writer + 1) }
            }
        }.forEach { it.join() }

        // 8 000 is the highest version reported; every change of a key is newer than version 0.
        for (key in 0L..1L) {
            assertNull(shared.ageOfRead(key, startedAt = 100_000, version = 8_000), "key $key")
            val age = shared.ageOfRead(key, startedAt = 100_000, version = 0)!!
            // The earliest of the 4 000 changes of the key returned at one of the first instants of the clock.
            assertTrue(age in 92_000L..99_999L, "age of key $key: $age")
        }
    }
}
