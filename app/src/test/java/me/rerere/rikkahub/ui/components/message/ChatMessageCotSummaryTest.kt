package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.UIMessagePart
import kotlin.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ChatMessageCotSummaryTest {
    private val t1 = Instant.parse("2026-01-01T00:00:00Z")
    private val t2 = Instant.parse("2026-01-01T00:00:01Z")
    private val t3 = Instant.parse("2026-01-01T00:00:02Z")
    private fun summary(text: String, start: Instant = t1, end: Instant? = t2) =
        UIMessagePart.Reasoning(text, start, end, reasoningType = ReasoningType.SUMMARY_TEXT)
    private fun steps(parts: List<UIMessagePart>) =
        (parts.groupMessageParts().first() as MessagePartBlock.ThinkingBlock).steps

    @Test fun `consecutive provider summaries display as one rolling card`() {
        val first = summary("First")
        val next = summary("Second", t2, null)
        val parts = listOf(first, next)
        val card = (steps(parts).single() as ThinkingStep.ReasoningStep).reasoning
        assertEquals("First\n\nSecond", card.reasoning)
        assertEquals(t1, card.createdAt)
        assertNull(card.finishedAt)
        assertEquals("First", first.reasoning)
        assertEquals("Second", next.reasoning)
    }
    @Test fun `terminal snapshot finishes the same combined card`() {
        val card = (steps(listOf(summary("A"), summary("B", t2, t3))).single()
            as ThinkingStep.ReasoningStep).reasoning
        assertEquals("A\n\nB", card.reasoning)
        assertEquals(t3, card.finishedAt)
    }
    @Test fun `tool boundary and actual reasoning stay separate from public summaries`() {
        val full = UIMessagePart.Reasoning("full", t1, t2, reasoningType = ReasoningType.REASONING_TEXT)
        val tool = UIMessagePart.Tool(toolCallId = "call", toolName = "search_web", input = "{}")
        val steps = steps(listOf(summary("A"), tool, summary("B"), full, summary("C")))
        assertEquals(5, steps.size)
        assertTrue(steps[1] is ThinkingStep.ToolStep)
        assertEquals(full, (steps[3] as ThinkingStep.ReasoningStep).reasoning)
    }
    @Test fun `text boundaries retain original part indices`() {
        val blocks = listOf(summary("A"), summary("B"), UIMessagePart.Text("answer"), summary("C")).groupMessageParts()
        assertEquals(3, blocks.size)
        assertEquals(2, (blocks[1] as MessagePartBlock.ContentBlock).index)
    }
    @Test fun `blank active summary does not add dummy text or timer card`() {
        val card = (steps(listOf(summary("A"), summary("", t2, null))).single()
            as ThinkingStep.ReasoningStep).reasoning
        assertEquals("A", card.reasoning)
        assertNull(card.finishedAt)
    }
}
