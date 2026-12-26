package me.rerere.ai.provider

import org.junit.Assert.*
import org.junit.Test

class BudgetReminderTrackerTest {
    private fun obs(count: Long?, session: String = "chat", model: String = "m", checkpoint: String? = null) =
        BudgetObservation(session, model, checkpoint, count, 96000, false, 128000, 8000,
            BudgetPromptSource(session, "assistant", model))

    @Test fun `crossing personal threshold does not repeat on new turns or unknown readings`() {
        val tracker = BudgetReminderTracker()
        assertNull(tracker.observe(obs(80000)).notice)
        assertNotNull(tracker.observe(obs(98000)).notice)
        assertNull(tracker.observe(obs(101000)).notice)
        assertNull(tracker.observe(obs(null)).notice)
        assertNull(tracker.observe(obs(102000)).notice)
        assertTrue(tracker.observe(obs(111000)).notice!!.approachingModelWindow)
        assertNull(tracker.observe(obs(112000)).notice)
        assertTrue(tracker.observe(obs(30000)).clearPending)
        assertNotNull(tracker.observe(obs(99000)).notice)
    }

    @Test fun `scope is conversation model and compaction checkpoint`() {
        val tracker = BudgetReminderTracker()
        assertNotNull(tracker.observe(obs(99000)).notice)
        assertNotNull(tracker.observe(obs(99000, session = "other")).notice)
        assertNotNull(tracker.observe(obs(99000, model = "m2")).notice)
        assertTrue(tracker.observe(obs(null, model = "m2", checkpoint = "new")).clearPending)
        assertNotNull(tracker.observe(obs(99000, model = "m2", checkpoint = "new")).notice)
        assertNull(tracker.observe(obs(100000, session = "other")).notice)
    }

    @Test fun `strict does not duplicate approval and disabled clears advisory notification`() {
        val tracker = BudgetReminderTracker()
        assertNotNull(tracker.observe(obs(99000)).notice)
        val strict = tracker.observe(obs(99000).copy(strict = true))
        assertNull(strict.notice)
        assertTrue(strict.clearPending)
        assertNull(tracker.observe(obs(120000).copy(limit = 0)).notice)
        val modelOnly = tracker.observe(obs(110000).copy(limit = 200000))
        assertTrue(modelOnly.notice!!.approachingModelWindow)
        assertFalse(modelOnly.notice!!.personalBudgetExceeded)
    }

    @Test fun `large measured growth can remind independently of capacity`() {
        val tracker = BudgetReminderTracker()
        val base = obs(100000).copy(modelWindow = 1000000)
        assertNotNull(tracker.observe(base).notice)
        assertNull(tracker.observe(base.copy(actualTokens = 125000L)).notice)
        assertNotNull(tracker.observe(base.copy(actualTokens = 125001L)).notice)
    }
}
