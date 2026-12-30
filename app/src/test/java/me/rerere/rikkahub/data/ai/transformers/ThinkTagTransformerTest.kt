package me.rerere.rikkahub.data.ai.transformers

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.time.Instant

class ThinkTagTransformerTest {
    private val now = Instant.parse("2026-08-20T00:00:00Z")

    @Test
    fun `think tag at start should be converted to reasoning`() {
        val result = transform("<think>reason</think>answer")

        assertEquals("reason", result.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
        assertEquals("answer", result.parts.filterIsInstance<UIMessagePart.Text>().single().text)
        assertEquals(now, result.parts.filterIsInstance<UIMessagePart.Reasoning>().single().finishedAt)
    }

    @Test
    fun `think tag in visible answer should be preserved`() {
        val text = "The literal `<think>` tag should stay visible."

        assertEquals(listOf(UIMessagePart.Text(text)), transform(text).parts)
    }

    @Test
    fun `native reasoning does not bypass tagged text transport`() {
        val native = UIMessagePart.Reasoning("native reasoning")
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(
            native, UIMessagePart.Text("story <thinking>transport</thinking> next"),
        ))
        val result = listOf(message).transformThinkTags(now, generationFinished = true).single()
        assertEquals(listOf("native reasoning", "transport"), result.parts.filterIsInstance<UIMessagePart.Reasoning>().map { it.reasoning })
        assertEquals("story  next", result.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
    }

    @Test
    fun `multi and nested tags preserve ordinary story order`() {
        val result = transform("opening <think>one <thinking>nested</thinking></think> middle <thinking>two</thinking> end")
        assertEquals(listOf("opening ", " middle ", " end"), result.parts.filterIsInstance<UIMessagePart.Text>().map { it.text })
        assertEquals(2, result.parts.filterIsInstance<UIMessagePart.Reasoning>().size)
    }

    @Test
    fun `every adjacent text cut produces the same visible story`() {
        val raw = "<thinking>first</thinking>正文<think>second</think>继续"
        val message = UIMessage.assistant(raw)
        for (cut in 0..raw.length) {
            val input = message.copy(parts = listOf(UIMessagePart.Text(raw.substring(0, cut)), UIMessagePart.Text(raw.substring(cut))))
            val output = listOf(input).transformThinkTags(now, true).single()
            assertEquals("正文继续", output.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
            assertEquals(listOf("first", "second"), output.parts.filterIsInstance<UIMessagePart.Reasoning>().map { it.reasoning })
            assertEquals(raw, input.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
        }
    }

    @Test
    fun `orphan close and unfinished open are isolated without hiding defined following story`() {
        val orphan = transform("ambiguous prefix</thinking>visible story")
        assertEquals("visible story", orphan.parts.filterIsInstance<UIMessagePart.Text>().single().text)
        assertTrue(orphan.parts.filterIsInstance<UIMessagePart.Reasoning>().single().metadata!!.containsKey(MALFORMED_THINK_TAG))
        val open = transform("visible first <think>ambiguous tail")
        assertEquals("visible first ", open.parts.filterIsInstance<UIMessagePart.Text>().single().text)
        assertTrue(open.parts.filterIsInstance<UIMessagePart.Reasoning>().single().metadata!!.containsKey(MALFORMED_THINK_TAG))
    }

    @Test
    fun `partial tags stay out of streaming text but literal code and character thoughts are retained`() {
        val raw = "story<thi"
        val streaming = listOf(UIMessage.assistant(raw)).transformThinkTags(now, false).single()
        assertEquals("story", streaming.parts.filterIsInstance<UIMessagePart.Text>().single().text)
        val literal = "普通角色内心独白。 `<think>`\n\n~~~html\n<thinking>literal</thinking>\n~~~"
        assertEquals(listOf(UIMessagePart.Text(literal)), transform(literal).parts)
    }

    @Test
    fun `provider metadata does not break a tag and survives visible spans`() {
        val firstMeta = kotlinx.serialization.json.JsonObject(mapOf("fixture" to kotlinx.serialization.json.JsonPrimitive(1)))
        val secondMeta = kotlinx.serialization.json.JsonObject(mapOf("fixture" to kotlinx.serialization.json.JsonPrimitive(2)))
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(
            UIMessagePart.Text("visible<thi", firstMeta),
            UIMessagePart.Text("nking>transport</thinking>next", secondMeta),
        ))
        val result = listOf(message).transformThinkTags(now, true).single()
        assertEquals(listOf(UIMessagePart.Text("visible", firstMeta), UIMessagePart.Text("next", secondMeta)),
            result.parts.filterIsInstance<UIMessagePart.Text>())
        assertEquals("transport", result.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
    }

    @Test
    fun `final truncated closing marker quarantines ambiguous prefix`() {
        val result = transform("ambiguous prefix</think")
        assertTrue(result.parts.filterIsInstance<UIMessagePart.Text>().isEmpty())
        assertTrue(result.parts.filterIsInstance<UIMessagePart.Reasoning>().single().metadata!!.containsKey(MALFORMED_THINK_TAG))
        assertEquals("literal <", transform("literal <").parts.filterIsInstance<UIMessagePart.Text>().single().text)
    }

    @Test
    fun `unclosed prefix tag should remain unfinished while streaming`() {
        val message = UIMessage.assistant("<think>reason in progress")

        val result = listOf(message).transformThinkTags(now, generationFinished = false).single()

        assertEquals("reason in progress", result.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
        assertNull(result.parts.filterIsInstance<UIMessagePart.Reasoning>().single().finishedAt)
    }

    @Test
    fun `generation finish should close reasoning created by visual transform`() {
        val message = UIMessage.assistant("<think>reason in progress")
        val visualResult = listOf(message).transformThinkTags(now, generationFinished = false)

        val finishedResult = visualResult.transformThinkTags(now, generationFinished = true).single()

        assertEquals(now, finishedResult.parts.filterIsInstance<UIMessagePart.Reasoning>().single().finishedAt)
    }

    private fun transform(text: String): UIMessage {
        val message = UIMessage.assistant(text)
        return listOf(message).transformThinkTags(now, generationFinished = true).single()
    }
}
