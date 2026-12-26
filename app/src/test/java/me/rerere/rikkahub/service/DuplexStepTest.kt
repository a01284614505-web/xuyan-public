package me.rerere.rikkahub.service

import me.rerere.ai.ui.UIMessage
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class DuplexStepTest {
    @Test fun observesOnlyNewRealUserMessagesStillInCurrentHistory() {
        val old = UIMessage.user("old")
        val new = UIMessage.user("new during tool")
        val synthetic = UIMessage.user("notice").copy(isSynthetic = true)
        val assistant = UIMessage.assistant("tool output")
        val step = DuplexStep().apply { observed = setOf(old.id) }
        val history = listOf(old, assistant, new, synthetic)
        assertFalse(step.hasIncomingInput(setOf(old.id, assistant.id, synthetic.id, Uuid.random()), history))
        assertTrue(step.hasIncomingInput(setOf(old.id, new.id), history))
        step.observed = setOf(old.id, new.id)
        assertFalse(step.hasIncomingInput(setOf(old.id, new.id), history))
    }
}
