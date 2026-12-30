package me.rerere.ai.agent

import org.junit.Assert.*
import org.junit.Test

class ToolIdentityTest {
    @Test fun pendingCallCannotReuseCompletedId() {
        assertTrue(runCatching { checkToolIdentities(listOf("x", "x"), listOf("x")) }.isFailure)
        assertTrue(runCatching { checkToolIdentities(listOf(" "), listOf(" ")) }.isFailure)
        checkToolIdentities(listOf("x", "x", "y"), listOf("y"))
    }

    @Test fun summaryOmitsFramesAndNestedCauses() {
        val result = toolFailureSummary(IllegalStateException("disk full", Exception("nested detail")))
        assertTrue(result.contains("disk full"))
        assertFalse(result.contains("nested detail"))
        assertFalse(result.contains("ToolIdentityTest"))
    }
}
