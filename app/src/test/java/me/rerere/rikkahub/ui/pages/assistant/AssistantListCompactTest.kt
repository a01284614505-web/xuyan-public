package me.rerere.rikkahub.ui.pages.assistant

import org.junit.Assert.*
import org.junit.Test

class AssistantListCompactTest {
    @Test fun narrowSpacingDoesNotAffectWiderPhonesOrTablets() {
        assertTrue(assistantListCompact(341f))
        assertTrue(assistantListCompact(399f))
        assertFalse(assistantListCompact(411f))
        assertFalse(assistantListCompact(600f))
        assertFalse(assistantListCompact(Float.NaN))
    }
}
