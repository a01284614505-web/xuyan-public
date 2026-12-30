package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.rp.RpWorld
import me.rerere.rikkahub.data.rp.WorldRow
import org.junit.Assert.*
import org.junit.Test

class WorldEditorLayoutTest {
    @Test fun everyEntryIsReachableWithBoundedSingleScrollPages() {
        for (count in listOf(0, 1, 20, 21, 41, 20000)) {
            val all = (0 until worldEditorPageCount(count)).flatMap { page ->
                val rows = worldEditorPageRows(count, page)
                assertTrue(rows.count() <= WorldEditorPageSize)
                rows.toList()
            }
            assertEquals((0 until count).toList(), all)
            assertEquals(worldEditorPageRows(count, 0), worldEditorPageRows(count, -1))
            assertEquals(worldEditorPageRows(count, worldEditorPageCount(count) - 1), worldEditorPageRows(count, Int.MAX_VALUE))
        }
    }

    @Test fun directSwitchPreservesOrderRulesAndEveryOtherEntry() {
        val world = RpWorld("fixture", (0..45).map { i ->
            WorldRow("entry-$i", "text-$i", listOf("key-$i"), false, true, true, sticky = i, probability = i)
        }, enabled = true, tokenBudget = 4000, maxSteps = 3)
        val switched = world.withWorldRowEnabled(23, false)
        assertFalse(switched.rows[23].enabled)
        assertEquals(world.rows[23], switched.rows[23].copy(enabled = true))
        assertEquals(world, switched.withWorldRowEnabled(23, true))
        assertEquals(world.rows.map { it.name }, switched.rows.map { it.name })
        assertEquals(world, world.withWorldRowEnabled(-1, false))
        assertEquals(switched, switched.copy(enabled = false).copy(enabled = true))
    }
}
