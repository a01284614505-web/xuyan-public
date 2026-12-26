package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.util.KeyRoulette
import me.rerere.ai.util.json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ChatCompletionsReasoningSummaryTest {
    private fun stream(vararg deltas: String): UIMessage {
        val decoder = ChatCompletionsStreamDecoder()
        val handler = StreamChunkHandler(Model(modelId = "relay-gpt"))
        var messages = listOf(UIMessage.user("hello"))
        for (delta in deltas) {
            val line = """{"id":"r","choices":[{"index":0,"delta":$delta}]}"""
            decoder.accept(SseEvent(data = line)).chunks.forEach { messages = handler.handle(messages, it) }
        }
        decoder.accept(SseEvent(data = "[DONE]")).chunks.forEach { messages = handler.handle(messages, it) }
        return messages.last()
    }

    private fun UIMessage.visibleReasoning() = parts.filterIsInstance<UIMessagePart.Reasoning>().joinToString("") { it.reasoning }
    private fun UIMessage.answer() = parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }

    @Test
    fun `structured summary deltas arrive in the visible message including after empty legacy fields`() {
        val message = stream(
            """{"reasoning_content":"","reasoning_details":[{"type":"reasoning.summary","index":0,"summary":"Checking "}]}""",
            """{"reasoning":null,"reasoning_details":[{"type":"reasoning.summary","index":0,"summary":"the result."}]}""",
            """{"content":"Answer"}"""
        )
        assertEquals("Checking the result.", message.visibleReasoning())
        assertEquals(ReasoningType.SUMMARY_TEXT, message.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoningType)
        assertEquals("Answer", message.answer())
    }

    @Test
    fun `legacy delta wins over duplicated structured text and empty field falls back`() {
        val message = stream(
            """{"reasoning_content":"First ","reasoning_details":[{"type":"reasoning.text","text":"First "}]}""",
            """{"reasoning_content":"","reasoning":"second"}""",
            """{"content":"Answer"}"""
        )
        assertEquals("First second", message.visibleReasoning())
        assertEquals("Answer", message.answer())
    }

    @Test
    fun `encrypted reasoning is never displayed and normal answer is retained`() {
        val message = stream(
            """{"reasoning_details":[{"type":"reasoning.encrypted","data":"opaque"}]}""",
            """{"content":"Answer"}"""
        )
        assertEquals("", message.visibleReasoning())
        assertEquals("Answer", message.answer())
        assertFalse(message.visibleReasoning().contains("opaque"))
    }

    @Test
    fun `non streaming structured summary is retained alongside answer`() {
        val payload = json.parseToJsonElement(
            """{"role":"assistant","content":"Answer","reasoning_content":"","reasoning_details":[{"type":"reasoning.summary","summary":"Summary"},{"type":"reasoning.encrypted","data":"opaque"}]}"""
        ).jsonObject
        val api = ChatCompletionsAPI(OkHttpClient(), KeyRoulette.default())
        val method = ChatCompletionsAPI::class.java.getDeclaredMethod("parseMessage", JsonObject::class.java)
        method.isAccessible = true
        val message = method.invoke(api, payload) as UIMessage
        assertEquals("Summary", message.visibleReasoning())
        assertEquals(ReasoningType.SUMMARY_TEXT, message.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoningType)
        assertEquals("Answer", message.answer())
    }

    @Test
    fun `metadata-only frames do not downgrade a public summary`() {
        val message = stream(
            """{"reasoning_details":[{"type":"reasoning.summary","index":0,"summary":"Visible"}]}""",
            """{"reasoning_details":[{"type":"reasoning.encrypted","index":1,"data":"opaque"}]}""",
            """{"content":"Answer"}"""
        )
        val reasoning = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Visible", reasoning.reasoning)
        assertEquals(ReasoningType.SUMMARY_TEXT, reasoning.reasoningType)
    }

    @Test
    fun `legacy duplicate of explicitly identified summary is not appended twice`() {
        val message = stream(
            """{"reasoning_content":"Visible","reasoning_details":[{"type":"reasoning.summary","summary":"Visible"}]}""",
            """{"content":"Answer"}"""
        )
        val reasoning = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Visible", reasoning.reasoning)
        assertEquals(ReasoningType.SUMMARY_TEXT, reasoning.reasoningType)
    }

    @Test
    fun `legacy text is not misidentified as a public summary`() {
        val message = stream(
            """{"reasoning":"Provider text"}""",
            """{"content":"Answer"}"""
        )
        assertEquals(ReasoningType.REASONING_TEXT, message.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoningType)
    }

    @Test
    fun `mixed explicit raw and summary detail is not called a public summary`() {
        val message = stream(
            """{"reasoning_details":[{"type":"reasoning.text","index":0,"text":"Raw"},{"type":"reasoning.summary","index":1,"summary":"Public"}]}""",
            """{"content":"Answer"}"""
        )
        val reasoning = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("RawPublic", reasoning.reasoning)
        assertEquals(ReasoningType.REASONING_TEXT, reasoning.reasoningType)
    }
}
