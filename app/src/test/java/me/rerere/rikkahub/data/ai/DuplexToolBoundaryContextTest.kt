package me.rerere.rikkahub.data.ai

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.limitContext
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class DuplexToolBoundaryContextTest {
    private val toolReply = UIMessage.assistant("").copy(parts = listOf(
        UIMessagePart.Tool("call-1", "lookup", "{}", output = listOf(UIMessagePart.Text("result")))
    ))

    @Test fun smallWindowKeepsToolResultAndEveryNewUserMessage() {
        val first = UIMessage.user("first")
        val second = UIMessage.user("second")
        val history = listOf(UIMessage.user("older"), toolReply, first, second)
        val limited = history.limitContextKeepingToolBoundary(1, toolReply.id)
        assertEquals(listOf(toolReply.id, first.id, second.id), limited.map { it.id })
        assertTrue(limited.first().getTools().single().isExecuted)
        assertEquals(history.limitContext(1), history.limitContextKeepingToolBoundary(1, null))
        assertEquals(history.limitContext(1), history.limitContextKeepingToolBoundary(1, Uuid.random()))
    }

    @Test fun keepsCheckpointAndDoesNotResurrectHistoryBeforeNewCheckpoint() {
        val checkpoint = UIMessage.assistant("summary").copy(isContextCheckpoint = true)
        val input = UIMessage.user("new")
        val history = listOf(checkpoint, UIMessage.user("older"), toolReply, input)
        assertEquals(listOf(checkpoint.id, toolReply.id, input.id),
            history.limitContextKeepingToolBoundary(1, toolReply.id).map { it.id })
        val compacted = listOf(toolReply, checkpoint, input)
        assertEquals(compacted.limitContext(1), compacted.limitContextKeepingToolBoundary(1, toolReply.id))
    }
}
