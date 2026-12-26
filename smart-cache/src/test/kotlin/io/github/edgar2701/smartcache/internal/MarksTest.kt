// SPDX-License-Identifier: Apache-2.0
package io.github.edgar2701.smartcache.internal

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Two keys that share one lock of `Marks`. */
private const val KEY = "a"
private const val NEIGHBOUR = "b42"

class MarksTest {
    private val marks = Marks()

    private fun change(
        key: String,
        keeping: Marks.Mark? = null,
    ) = marks.withStripe(key) { marks.change(key, keeping) }

    @Test
    fun `a closed mark is not current, and closing it twice does no harm`() {
        val closed = marks.open(KEY)
        val other = marks.open(KEY)

        marks.close(closed)
        marks.close(closed)

        assertFalse(closed.isCurrent)
        assertTrue(other.isCurrent)
        assertEquals(1, marks.openCount)
        marks.close(other)
        marks.close(other)
        assertEquals(0, marks.openCount)
    }

    @Test
    fun `a change ends every open mark of its key and none of another key of the same lock`() {
        assertSame(marks.lockOf(KEY), marks.lockOf(NEIGHBOUR), "the two keys no longer share a lock")
        val first = marks.open(KEY)
        val second = marks.open(KEY)
        val neighbour = marks.open(NEIGHBOUR)

        change(KEY)

        assertFalse(first.isCurrent)
        assertFalse(second.isCurrent)
        assertTrue(neighbour.isCurrent)
        assertEquals(1, marks.openCount)
    }

    @Test
    fun `a change keeps the mark it is told to keep, which still hears a later change`() {
        val other = marks.open(KEY)
        val kept = marks.open(KEY)

        change(KEY, keeping = kept)

        assertFalse(other.isCurrent)
        assertTrue(kept.isCurrent)
        assertEquals(1, marks.openCount)
        change(KEY)
        assertFalse(kept.isCurrent)
        assertEquals(0, marks.openCount)
    }

    @Test
    fun `a change does not revive or hold again the mark it is told to keep once it was changed`() {
        val changed = marks.open(KEY)
        change(KEY)
        val later = marks.open(KEY)

        change(KEY, keeping = changed)

        assertFalse(changed.isCurrent)
        assertFalse(later.isCurrent)
        assertEquals(0, marks.openCount)
    }

    @Test
    fun `closing one of two marks of a key leaves the other current and held`() {
        val closed = marks.open(KEY)
        val open = marks.open(KEY)

        marks.close(closed)

        assertTrue(open.isCurrent)
        assertEquals(1, marks.openCount)
        change(KEY)
        assertFalse(open.isCurrent, "the mark was no longer held: it did not hear of the change")
    }

    @Test
    fun `changeAll ends every mark and leaves none held`() {
        val open = listOf(KEY, KEY, NEIGHBOUR, "c", "d").map { marks.open(it) }

        marks.changeAll()

        assertTrue(open.none { it.isCurrent })
        assertEquals(0, marks.openCount)
        assertTrue(marks.open(KEY).isCurrent, "a mark opened afterwards is current")
    }
}
