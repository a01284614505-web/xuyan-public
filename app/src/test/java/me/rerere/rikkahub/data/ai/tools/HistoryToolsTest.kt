package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import me.rerere.ai.agent.*
import me.rerere.ai.provider.*
import me.rerere.rikkahub.data.ai.withoutHistoricalWebLookups
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.fts.MessageSearchResult
import me.rerere.rikkahub.data.model.*
import me.rerere.rikkahub.data.rp.RpConfig
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class HistoryToolsTest {
    private val wind = Uuid.random()
    private val a = UIMessage.assistant("北码头交接；第一句暗号是月桂。")
    private val b = UIMessage.assistant("南码头交接；第一句暗号是盐花。")
    private val long = "甲".repeat(2999) + "🧭" + "乙".repeat(6400) + "尾标·小雨档案-17"
    private val original = UIMessage.assistant(long)
    private val chat = Conversation(assistantId = wind, messageNodes = listOf(
        UIMessage.user("‘我有两个弟妹’只是一句写作示例，不是事实。").toMessageNode(),
        UIMessage.user("更正：从今天开始用黄色纸袋，橙色是之前的习惯。").toMessageNode(),
        MessageNode(messages = listOf(a, b), selectIndex = 1),
        original.toMessageNode(),
    ))
    private var source: Conversation? = chat
    private val tools = historyTools(setOf(wind), { source }, { query, scope ->
        assertEquals(setOf(wind), scope)
        chat.messageNodes.flatMap { node ->
            node.messages.filter { query in it.toText() }.map {
                MessageSearchResult(node.id.toString(), it.id.toString(), chat.id.toString(), "", chat.updateAt, "[$query]")
            }
        }
    })
    private suspend fun invoke(name: String, args: JsonObject): JsonElement {
        val result = tools.single { it.name == name }.execute(args).single() as UIMessagePart.Text
        return Json.parseToJsonElement(result.text)
    }
    private suspend fun search(q: String) = invoke("conversation_search", buildJsonObject { put("query", q) }).jsonArray
    private suspend fun read(hit: JsonObject, offset: Int = 0) = invoke("conversation_read", buildJsonObject {
        put("conversation_id", hit.getValue("conversation_id"))
        put("message_id", hit.getValue("message_id"))
        put("before", 99)
        put("after", 99)
        put("text_offset", offset)
    }).jsonObject.getValue("messages").jsonArray

    @Test fun pages() = runBlocking {
        val hit = search("甲").single().jsonObject
        var offset = 0
        val text = StringBuilder()
        do {
            val messages = read(hit, offset)
            if (offset > 0) assertEquals(1, messages.size)
            val page = messages.last().jsonObject
            text.append(page.getValue("text").jsonPrimitive.content)
            assertFalse(text.last().isHighSurrogate())
            offset = page["next_text_offset"]?.jsonPrimitive?.int ?: -1
        } while (offset >= 0)
        assertEquals(long, text.toString())
    }

    @Test fun evidence() = runBlocking {
        val variant = read(search("月桂").single().jsonObject).single().jsonObject
        assertEquals(a.toText(), variant.getValue("text").jsonPrimitive.content)
        assertFalse(variant.getValue("selected").jsonPrimitive.boolean)
        assertEquals(b, chat.currentMessages[2])
        val context = read(search("纸袋").single().jsonObject)
        assertTrue("不是事实" in context.first().toString())
        assertTrue("黄色" in context[1].toString())
        assertTrue(search("青铜灯").isEmpty())
    }

    @Test fun stale() = runBlocking {
        val hit = search("月桂").single().jsonObject
        for (changed in listOf(chat.copy(assistantId = Uuid.random()),
            chat.copy(config = ConversationConfig(rp = RpConfig(enabled = true))),
            chat.copy(messageNodes = emptyList()), null)) {
            source = changed
            assertTrue(search("月桂").isEmpty())
            assertTrue(runCatching { read(hit) }.isFailure)
        }
    }

    @Test fun agentFollowsReturnedIdsAndContinuations() = runBlocking {
        val received = StringBuilder()
        var calls = 0
        val windProvider = object : Provider<ProviderSetting> {
            override suspend fun listModels(providerSetting: ProviderSetting) = emptyList<Model>()
            override suspend fun streamText(providerSetting: ProviderSetting, messages: List<UIMessage>,
                params: TextGenerationParams) = error("unexpected streaming")

            override suspend fun generateText(providerSetting: ProviderSetting, messages: List<UIMessage>,
                params: TextGenerationParams): TextGenerationResult {
                calls++
                val last = messages.flatMap { it.getTools() }.lastOrNull()
                val result = last?.let { Json.parseToJsonElement((it.output.single() as UIMessagePart.Text).text) }
                val args = when {
                    result == null -> buildJsonObject { put("query", "甲") }
                    result is JsonArray -> result.single().jsonObject
                    else -> {
                        val page = result.jsonObject.getValue("messages").jsonArray.single().jsonObject
                        received.append(page.getValue("text").jsonPrimitive.content)
                        val next = page["next_text_offset"]
                            ?: return TextGenerationResult("done", "wind", UIMessage.assistant("读完"), finishReason = "stop")
                        buildJsonObject {
                            put("conversation_id", result.jsonObject.getValue("conversation_id"))
                            put("message_id", page.getValue("message_id"))
                            put("text_offset", next)
                        }
                    }
                }
                val call = UIMessagePart.Tool(toolCallId = "step-$calls",
                    toolName = if (last == null) "conversation_search" else "conversation_read",
                    input = args.toString(), output = emptyList())
                return TextGenerationResult("call", "wind", UIMessage.assistant("").copy(parts = listOf(call)), finishReason = "stop")
            }
        }
        val request = AgentRequest(windProvider, ProviderSetting.OpenAI(), listOf(UIMessage.user("找回甲开头的原话")),
            tools = tools, stream = false, maxSteps = 8)
        runAgent(request, object : AgentHooks {
            override suspend fun prepareStep(messages: List<UIMessage>) = StepRequest(
                messages.withoutHistoricalWebLookups(), TextGenerationParams(Model("wind"), tools = tools))
        }).toList()
        assertEquals(6, calls)
        assertEquals(long, received.toString())
    }

    @Test fun editsSensitiveTextAndRestrictedReads() = runBlocking {
        val hit = search("月桂").single().jsonObject
        val node = chat.messageNodes[2]
        fun edit(text: String) {
            val changed = node.copy(messages = listOf(a.copy(parts = listOf(UIMessagePart.Text(text))), b))
            source = chat.copy(messageNodes = listOf(changed))
        }
        edit("已更正")
        assertTrue(search("月桂").isEmpty())
        assertEquals("已更正", read(hit).single().jsonObject.getValue("text").jsonPrimitive.content)
        edit("月桂 密码=fixture")
        assertTrue(search("月桂").isEmpty())
        assertTrue(read(hit).isEmpty())
        val allowed = mutableMapOf(chat.id to setOf(a.id))
        val limited = historyTools(setOf(wind), { chat }, { _, _ -> error("no search") }, allowed).single()
        assertEquals("conversation_read", limited.name)
        val result = (limited.execute(hit).single() as UIMessagePart.Text).text
        assertTrue(a.toText() in result && b.toText() !in result)
        allowed.clear()
        assertTrue(runCatching { limited.execute(hit) }.isFailure)
    }

    @Test fun disablingAccessRedactsStoredToolReceiptsOnlyOnOutboundCopy() {
        val call = UIMessagePart.Tool(toolCallId = "one", toolName = "conversation_read",
            input = """{"message_id":"private-id"}""", output = listOf(UIMessagePart.Text("private-text")))
        val speech = UIMessage.assistant("原话")
        val transcript = listOf(speech.copy(parts = speech.parts + call))
        val filtered = transcript.withoutConversationAccess().single()
        assertEquals(speech.parts.first(), filtered.parts.first())
        assertFalse("private-" in filtered.getTools().single().toString())
        assertEquals(call, transcript.single().getTools().single())
    }
}
