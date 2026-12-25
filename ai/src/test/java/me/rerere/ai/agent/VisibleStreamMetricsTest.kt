package me.rerere.ai.agent

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds

class VisibleStreamMetricsTest {
    @Test
    fun recordsActualTextAndSummaryNotStartEvents() {
        val metrics = VisibleStreamMetrics()
        val base = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
        metrics.observe(StreamChunk.ReasoningStart("r"), 5.milliseconds)
        metrics.observe(StreamChunk.TextStart("t"), 10.milliseconds)
        metrics.observe(StreamChunk.ReasoningDelta("r", "Summary", reasoningType = ReasoningType.SUMMARY_TEXT), 100.milliseconds)
        metrics.observe(StreamChunk.TextDelta("t", ""), 150.milliseconds)
        metrics.observe(StreamChunk.TextDelta("t", "你好"), 200.milliseconds)
        metrics.observe(StreamChunk.TextDelta("t", "🙂"), 400.milliseconds)
        val result = metrics.apply(base, base, 500.milliseconds)
        assertEquals(500L, result.requestDurationMs)
        assertEquals(100L, result.firstSummaryLatencyMs)
        assertEquals(200L, result.firstTextLatencyMs)
        assertEquals(200L, result.visibleTextDurationMs)
        assertEquals(3, result.visibleTextCharacters)
        assertEquals(400.milliseconds, metrics.generationDuration(500.milliseconds))
    }

    @Test
    fun oneSnapshotDoesNotPretendToHaveMeasuredThroughput() {
        val metrics = VisibleStreamMetrics()
        val base = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
        metrics.observe(StreamChunk.TextDelta("t", "one"), 100.milliseconds)
        val result = metrics.apply(base, base, 100.milliseconds)
        assertEquals(100L, result.firstTextLatencyMs)
        assertNull(result.visibleTextDurationMs)
        assertNull(result.visibleTextCharacters)
        assertNull(result.firstSummaryLatencyMs)
    }
}
