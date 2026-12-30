package me.rerere.rikkahub.ui.pages.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RpContextBudgetTest {
    @Test fun measuredFractionIsBoundedAndNotAnEstimate() {
        assertNull(rpBudgetFraction(null, 96000))
        assertNull(rpBudgetFraction(-1, 96000))
        assertNull(rpBudgetFraction(12000, 0))
        assertNull(rpBudgetFraction(12000, -1))
        assertEquals(0f, rpBudgetFraction(0, 96000)!!, 0.0001f)
        assertEquals(0.5f, rpBudgetFraction(48000, 96000)!!, 0.0001f)
        assertEquals(1f, rpBudgetFraction(Long.MAX_VALUE, 96000)!!, 0.0001f)
    }
}
