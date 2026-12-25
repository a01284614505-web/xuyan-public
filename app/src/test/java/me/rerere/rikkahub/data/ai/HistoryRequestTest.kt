package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.*
import me.rerere.ai.provider.providers.openai.ChatCompletionsAPI
import me.rerere.ai.ui.*
import me.rerere.ai.util.KeyRoulette
import me.rerere.rikkahub.data.model.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

@Suppress("DEPRECATION")
class HistoryRequestTest {
    @Test fun reusedIds() {
        fun call(name: String) = UIMessage.assistant("").copy(parts = listOf(UIMessagePart.ToolCall("1", name, "{}")))
        val result = UIMessage.assistant("").copy(role = MessageRole.TOOL, parts = listOf(
            UIMessagePart.ToolResult("1", "", JsonPrimitive("error"), JsonPrimitive("{}"))
        ))
        val keep = listOf(UIMessage.user("again"), call("local_search_notebook"), result.copy(parts = result.parts.map {
            (it as UIMessagePart.ToolResult).copy()
        }), UIMessage.user("next"))
        assertEquals(keep, (listOf(call("search_web"), result) + keep).withoutHistoricalWebLookups())
    }

    @Test fun capture() = runBlocking {
        var body = ""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            body = Buffer().also { chain.request().body!!.writeTo(it) }.readUtf8()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"choices":[{"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}""".toResponseBody()).build()
        }.build()
        val api = ChatCompletionsAPI(client, KeyRoulette.default(), false)
        fun tool(name: String, marker: String) = UIMessagePart.Tool(toolCallId = marker, toolName = name,
            input = "{}", output = listOf(UIMessagePart.Text(marker)))
        val words = "我只保留这句原话。说明见[测试手册](https://example.invalid/glass)。\n\u0060\u0060\u0060text\nlight = amber\n\u0060\u0060\u0060"
        val old = UIMessage.assistant(words)
        val chat = Conversation(assistantId = Uuid.random(), messageNodes = listOf(
            UIMessage.user("请查灯塔玻璃的说明，保留 URL。"),
            old.copy(parts = old.parts + listOf(tool("search_web","OLD_SEARCH_REMOVE_17"),
                tool("scrape_web","OLD_FETCH_REMOVE_18"), tool("local_search_notebook","KEEP_NON_WEB_TOOL_20"))),
            UIMessage.user("改查另一种玻璃。"),
            UIMessage.assistant("").copy(parts = listOf(tool("search_web","ACTIVE_WEB_KEEP_21")))
        ).map { it.toMessageNode() })
        suspend fun send(source: Conversation): String {
            api.generateText(ProviderSetting.OpenAI(baseUrl = "https://example.invalid"),
                source.currentMessages.withoutHistoricalWebLookups().limitContext(0).withContinuationHint(),
                TextGenerationParams(model = Model(modelId = "fixture")))
            println("CAPTURE $body")
            assertTrue("ACTIVE_WEB_KEEP_21" in body)
            assertFalse("OLD_" in body)
            return body
        }
        val plain = send(chat)
        assertTrue("KEEP_NON_WEB_TOOL_20" in plain)
        assertTrue("light = amber" in plain && "https://example.invalid/glass" in plain)
        val compressed = chat.insertContextCheckpoint(chat.messageNodes[1].id, "合成摘要")!!
        val summary = send(compressed)
        assertTrue("合成摘要" in summary && "light = amber" !in summary)
        val restored = Json.decodeFromString<Conversation>(Json.encodeToString(compressed))
        assertEquals(summary, send(restored))
        assertEquals(words, restored.currentMessages[1].parts.filterIsInstance<UIMessagePart.Text>().single().text)
    }
}
