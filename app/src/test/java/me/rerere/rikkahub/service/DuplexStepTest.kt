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

    @Test fun modeFallbackKeepsEarliestUnreadAndAdjacentToolResults() {
        val a = UIMessage.user("A")
        val tool = UIMessage.assistant("").copy(parts = listOf(
            me.rerere.ai.ui.UIMessagePart.Tool("call", "lookup", "{}", output = listOf(me.rerere.ai.ui.UIMessagePart.Text("RESULT")))
        ))
        val b = UIMessage.user("B")
        val c = UIMessage.user("C")
        val history = listOf(a, tool, b, c)
        assertEquals(tool.id, protectedDuplexHistoryFrom(history, setOf(b.id, c.id), null))
        assertEquals(tool.id, protectedDuplexHistoryFrom(history, setOf(c.id), tool.id))
        assertEquals(b.id, protectedDuplexHistoryFrom(listOf(a, b, c), setOf(b.id, c.id), null))
        assertNull(protectedDuplexHistoryFrom(history, setOf(Uuid.random()), Uuid.random()))
    }

}
