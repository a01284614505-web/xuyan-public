package me.rerere.rikkahub.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeeklyTurnSelectionTest {
    @Test
    fun failedClaimedTurnsDoNotBlockNewlyAppendedTurns() {
        val durableClaims = mutableSetOf<String>()
        fun select(ids: List<String>) = selectWeeklyTurns(ids, ids, { false }, durableClaims::contains)
        val firstAttempt = select(listOf("a", "b"))
        assertEquals(listOf("a", "b"), firstAttempt.unseen)
        // A transport failure after the durable write leaves both attempts ambiguous.
        durableClaims.addAll(firstAttempt.unseen)
        val nextWeek = select(listOf("a", "b", "c", "d"))
        assertEquals(listOf("c", "d"), nextWeek.unseen)
        assertFalse(nextWeek.legacyUncertain)
        durableClaims.addAll(nextWeek.unseen)
        assertTrue(select(listOf("a", "b", "c", "d")).unseen.isEmpty())
    }

    @Test
    fun excludedTurnsAndDuplicateIdsNeverEnterPayload() {
        val pending = listOf("excluded", "allowed")
        val selection = selectWeeklyTurns(pending, listOf("allowed", "allowed"), { false }, { false })
        assertEquals(listOf("allowed"), selection.unseen)
        val excludedOnly = selectWeeklyTurns(listOf("excluded"), emptyList(), { false }, { false })
        assertTrue(excludedOnly.unseen.isEmpty())
        assertFalse(excludedOnly.legacyUncertain)
    }

    @Test
    fun legacyAnchorQuarantinesCurrentWindowEvenIfAnchorNowExcluded() {
        val legacy = setOf("anchor")
        val ambiguous = selectWeeklyTurns(
            listOf("anchor", "possiblySent"), listOf("possiblySent"), legacy::contains, { false },
        )
        assertTrue(ambiguous.legacyUncertain)
        assertTrue(ambiguous.unseen.isEmpty())
        // The caller advances the existing pending cursor without writing a journal entry.
        val followingWindow = selectWeeklyTurns(listOf("new"), listOf("new"), legacy::contains, { false })
        assertEquals(listOf("new"), followingWindow.unseen)
        assertFalse(followingWindow.legacyUncertain)
    }
}
