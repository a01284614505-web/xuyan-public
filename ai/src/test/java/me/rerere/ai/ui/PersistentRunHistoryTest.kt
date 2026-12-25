package me.rerere.ai.ui

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import org.junit.Assert.*
import org.junit.Test

class PersistentRunHistoryTest {
    private val reasoning = UIMessagePart.Reasoning("visible summary", metadata = buildJsonObject {
        put("encrypted_content", "opaque_test")
    })
    private val clock = UIMessagePart.ServerTool(
        toolCallId = "clock_1",
        toolName = "clock",
        status = ServerToolStatus.COMPLETED,
        metadata = buildJsonObject { put("deadline", "2026-12-26T00:00:00Z") },
    )
    private val text = UIMessagePart.Text("Visible answer", metadata = buildJsonObject { put("phase", "final_answer") })

    @Test fun markedMessageKeepsOnlyReplayableVisibleContentWithoutEditingSavedMessage() {
        val saved = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(reasoning, clock, text),
            isPersistentReasoningRun = true)
        val outgoing = saved.withoutPersistentRunTransport()
        assertEquals(listOf(UIMessagePart.Text("Visible answer")), outgoing.parts)
        assertEquals(listOf(reasoning, clock, text), saved.parts)
        assertEquals(saved.id, outgoing.id)
        assertEquals(outgoing, outgoing.withoutPersistentRunTransport())
    }

    @Test fun unrelatedReasoningAndUserMessagesStayUntouched() {
        val normal = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(reasoning, text))
        assertSame(normal, normal.withoutPersistentRunTransport())
        val user = UIMessage.user("Do not alter").copy(isPersistentReasoningRun = true)
        assertSame(user, user.withoutPersistentRunTransport())
    }
}
