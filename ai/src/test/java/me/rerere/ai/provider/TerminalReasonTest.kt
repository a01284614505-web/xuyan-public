package me.rerere.ai.provider

import me.rerere.ai.provider.providers.google.InteractionsStreamDecoder
import me.rerere.ai.provider.providers.openai.ChatCompletionsStreamDecoder
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.ui.StreamChunk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalReasonTest {
    private fun List<StreamChunk>.reason() = filterIsInstance<StreamChunk.Finish>().single().finishReason

    @Test fun doneIsTerminalOnceAndDoesNotOverwriteTruncation() {
        val done = SseEvent(data = "[DONE]")
        val decoder = ChatCompletionsStreamDecoder()
        assertEquals("stop", decoder.accept(done).chunks.reason())
        assertTrue(decoder.accept(done).chunks.isEmpty())
        assertTrue(decoder.onClosed().isEmpty())
        val truncated = ChatCompletionsStreamDecoder()
        truncated.accept(SseEvent(data = """{"choices":[{"index":0,"delta":{},"finish_reason":"length"}]}"""))
        assertEquals("length", truncated.accept(done).chunks.reason())
        assertNull(ChatCompletionsStreamDecoder().onClosed().reason())
    }

    @Test fun statusUpdatesCannotCommitASummary() {
        val decoder = InteractionsStreamDecoder()
        decoder.accept(SseEvent(event = "interaction.status_update", data = """{"status":"completed"}"""))
        assertNull(decoder.onClosed().reason())
        assertTrue(decoder.accept(SseEvent(event = "interaction.completed", data = "{}")).chunks.isEmpty())
        assertEquals("completed", InteractionsStreamDecoder().accept(
            SseEvent(event = "interaction.completed", data = """{"interaction":{"status":"completed"}}""")
        ).chunks.reason())
    }
}
