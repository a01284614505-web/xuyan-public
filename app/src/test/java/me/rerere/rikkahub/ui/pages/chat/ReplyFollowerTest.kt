package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyFollowerTest {
    @Test
    fun followsGrowthOnlyFromBottom() {
        val follower = ReplyFollower()
        assertFalse(follower.update(2, 10, true, false, true))
        assertFalse(follower.update(2, 10, false, false, false))
        assertTrue(follower.update(2, 10, true, false, true))
        assertFalse(follower.update(2, 10, true, false, true))
        assertFalse(follower.update(3, 10, false, false, true))
        assertFalse(follower.update(3, 10, true, false, false))
    }

    @Test
    fun pausesForDragAndInstantJumpsUntilBackAtBottom() {
        val follower = ReplyFollower()
        for ((index, offset, dragging) in listOf(Triple(4, 30, true), Triple(3, 50, false), Triple(4, 15, false))) {
            follower.update(4, 30, false, false, true)
            assertFalse(follower.update(index, offset, true, dragging, true))
            assertFalse(follower.update(index, offset, true, false, true))
        }
        follower.update(4, 30, false, false, true)
        assertTrue(follower.update(4, 30, true, false, true))
    }
}
