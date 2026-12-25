package me.rerere.rikkahub.data.ai

import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

@Suppress("DEPRECATION")
class HistoricalWebLookupsTest {
    private fun local(name: String) = UIMessagePart.Tool(
        toolCallId = name, toolName = name, input = "{}", output = listOf(UIMessagePart.Text("raw result")),
    )

    @Test
    fun `drops prior web calls and output but preserves original speech and live loop`() {
        val user = UIMessage.user("查一下")
        val spoken = UIMessage.assistant("原话\n```kt\nfun example() = 1\n```\n[引用](https://example.com)")
        val unrelated = local("conversation_search")
        val old = spoken.copy(parts = listOf(local("search_web"), local("scrape_web"), unrelated) + spoken.parts)
        val followUp = UIMessage.user("接着聊")
        val inFlight = UIMessage.assistant("").copy(parts = listOf(local("search_web")))
        val source = listOf(user, old, followUp, inFlight)
        val result = source.withoutHistoricalWebLookups()

        assertEquals(listOf(user, spoken.copy(parts = listOf(unrelated) + spoken.parts), followUp, inFlight), result)
        assertSame(spoken.parts.single(), result[1].parts[1])
        assertSame(inFlight, result.last())
        assertEquals(4, old.parts.size)
    }

    @Test
    fun `removes paired legacy results and server web envelope without dropping unrelated tool`() {
        val call = UIMessagePart.ToolCall("web-1", "search_web", "{}")
        val response = UIMessagePart.ToolResult("web-1", "", JsonPrimitive("result"), JsonPrimitive("{}"))
        val builtIn = UIMessagePart.ServerTool("web-2", "web_search_call", status = ServerToolStatus.COMPLETED)
        val raw = UIMessage.assistant("").copy(parts = listOf(call, response, builtIn, UIMessagePart.Search))
        val reply = UIMessage.assistant("Search 并不是原文里的禁词。")
        val user = UIMessage.user("next")
        assertEquals(listOf(reply, user), listOf(raw, reply, user).withoutHistoricalWebLookups())
    }

    @Test
    fun `first turn is unaffected`() {
        val source = listOf(UIMessage.user("查资料"), UIMessage.assistant("").copy(parts = listOf(local("search_web"))))
        assertSame(source, source.withoutHistoricalWebLookups())
    }

    @Test
    fun closedLookupAtCompressionBoundaryDoesNotBecomeLive() {
        val first = UIMessage.user("查资料")
        val tool = UIMessage.assistant("").copy(parts = listOf(local("search_web")))
        val speech = UIMessage.assistant("原话")
        val history = listOf(first, tool, speech, UIMessage.user("下一轮"))
        assertEquals(listOf(first, speech), history.compressionSource(3))
        assertEquals(history.take(3), history.take(3).compressionSource(3))
        assertEquals(4, history.size)
    }
}
