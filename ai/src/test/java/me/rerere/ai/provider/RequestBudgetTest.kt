package me.rerere.ai.provider

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.agent.RetryPolicy
import me.rerere.ai.agent.withRetry
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.*
import org.junit.Test

class RequestBudgetTest {
    private fun lookupData(count: Int, body: String): String = JsonObject(mapOf(
        "items" to JsonArray((1..count).map { id ->
            JsonObject(mapOf("id" to JsonPrimitive("id$id"), "index" to JsonPrimitive(id),
                "title" to JsonPrimitive("title$id"), "url" to JsonPrimitive("https://example.com/$id"),
                "text" to JsonPrimitive(body)))
        }),
    )).toString()

    private fun lookup(id: String, raw: String) = UIMessagePart.Tool(
        toolCallId = id, toolName = "search_web", input = "{}", output = listOf(UIMessagePart.Text(raw)),
    )

    private fun assistant(vararg parts: UIMessagePart) = UIMessage(role = MessageRole.ASSISTANT, parts = parts.toList())
    private fun UIMessagePart.Tool.payload() = (output.single() as UIMessagePart.Text).text

    @Test
    fun `three or five results with explicit marker and stable IDs`() {
        val raw = lookupData(12, "short")
        for (count in listOf(3, 5, 10)) {
            val result = Json.parseToJsonElement(projectLookup(raw, "search_web", count, 12 * 1024)).jsonObject
            val items = result.getValue("items").jsonArray
            assertEquals(count, items.size)
            assertEquals("id$count", items.last().jsonObject.getValue("id").jsonPrimitive.content)
            assertNotNull(result["contextNotice"])
        }
    }

    @Test
    fun `unicode and JSON escaped text never exceed item limit`() {
        assertEquals("中文😀", "中文😀abc".utf8Prefix(10))
        assertEquals("中文", "中文😀abc".utf8Prefix(9))
        val raw = lookupData(6, "中文😀\\\"\n".repeat(5000))
        val result = Json.parseToJsonElement(projectLookup(raw, "search_web", 5, 12 * 1024)).jsonObject
        val items = result.getValue("items").jsonArray
        assertEquals(5, items.size)
        for (item in items) {
            assertTrue(item.toString().toByteArray().size <= 4096)
            val body = item.jsonObject.getValue("text").jsonPrimitive.content
            assertTrue(body.contains("truncated"))
            assertFalse(body.contains('�'))
        }
    }

    @Test
    fun `whole turn budget stable as tools append and original untouched`() {
        val raw = lookupData(10, "中文".repeat(4000))
        val tools = (1..25).map { lookup("call$it", raw) }
        val user = UIMessage.user("原始正文")
        val prefix = listOf(user, assistant(*tools.take(3).toTypedArray())).projectSearchContext(5)
        val original = listOf(user, assistant(*tools.toTypedArray()))
        val copy = original.projectSearchContext(5)
        val projected = copy.last().getTools()
        assertEquals(prefix.last().getTools().map { it.payload() }, projected.take(3).map { it.payload() })
        assertEquals(tools.map { it.toolCallId }, projected.map { it.toolCallId })
        assertTrue(projected.all { it.isExecuted })
        assertTrue(projected.sumOf { it.payload().toByteArray().size } <= 32 * 1024 + 25 * 160)
        assertEquals(raw, original.last().getTools().first().payload())
        assertEquals(user, copy.first())
    }

    @Test
    @Suppress("DEPRECATION")
    fun `legacy pair preserves names IDs and server result remains unaffected`() {
        val raw = lookupData(8, "short")
        val call = UIMessagePart.ToolCall("abc", "search_web", "{}")
        val result = UIMessagePart.ToolResult("abc", "", JsonPrimitive(raw), JsonObject(emptyMap()))
        val server = UIMessagePart.Text("ordinary result and normal prose")
        val messages = listOf(UIMessage.user("q"), assistant(call), UIMessage(role = MessageRole.TOOL, parts = listOf(result, server)))
        val copy = messages.projectSearchContext(3)
        assertEquals(call, copy[1].parts.single())
        val projected = copy[2].parts.first() as UIMessagePart.ToolResult
        assertEquals("abc", projected.toolCallId)
        assertEquals(3, Json.parseToJsonElement(projected.content.jsonPrimitive.content).jsonObject.getValue("items").jsonArray.size)
        assertEquals(server, copy[2].parts.last())
    }

    @Test
    fun `guard checks streaming and nonstreaming every invocation without retry`() = runTest {
        val provider = CountingProvider()
        var budget = RequestBudget(1_000)
        val guard = BudgetGuardProvider(provider) { budget }
        val params = TextGenerationParams(Model())
        val small = listOf(UIMessage.user("hello"))
        val huge = small + UIMessage.user("诗".repeat(1000))
        guard.generateText(ProviderSetting.OpenAI(), small, params)
        assertEquals(1, provider.calls)
        val caught = runCatching { withRetry(RetryPolicy(maxRetries = 3, retryOn = { true })) {
            guard.streamText(ProviderSetting.OpenAI(), huge, params).toList()
        } }.exceptionOrNull()
        assertTrue(caught is RequestBudgetExceeded)
        assertEquals(1, provider.calls)
        val second = runCatching { guard.generateText(ProviderSetting.OpenAI(), huge, params) }.exceptionOrNull()
        assertTrue(second is RequestBudgetExceeded)
        budget = budget.copy(maxEstimatedInputTokens = 0)
        guard.streamText(ProviderSetting.OpenAI(), huge, params).toList()
        assertEquals(2, provider.calls)
        assertEquals(huge, provider.lastMessages)
    }

    @Test
    fun `budget boundary includes tool descriptions and tool loop output`() = runTest {
        val provider = CountingProvider()
        val base = listOf(UIMessage.user("hello"))
        val tool = Tool("toy", "abc".repeat(500), execute = { emptyList() })
        val params = TextGenerationParams(Model(), tools = listOf(tool))
        val boundary = estimateInput(base, params).toInt()
        val guard = BudgetGuardProvider(provider) { RequestBudget(boundary) }
        guard.generateText(ProviderSetting.OpenAI(), base, params)
        val next = base + assistant(UIMessagePart.Tool("call", "toy", "{}", listOf(UIMessagePart.Text("x".repeat(4000)))))
        val error = runCatching { guard.generateText(ProviderSetting.OpenAI(), next, params) }.exceptionOrNull()
        assertTrue(error is RequestBudgetExceeded)
        assertEquals(1, provider.calls)
    }

    @Test
    fun `small model reserves output space and stops before sending`() = runTest {
        val provider = CountingProvider()
        val guard = BudgetGuardProvider(provider) { RequestBudget(96_000) }
        val params = TextGenerationParams(Model(contextLength = 2048), maxTokens = 512)
        guard.generateText(ProviderSetting.OpenAI(), listOf(UIMessage.user("x".repeat(1000))), params)
        val longInput = listOf(UIMessage.user("x".repeat(2500)))
        val error = runCatching { guard.generateText(ProviderSetting.OpenAI(), longInput, params) }.exceptionOrNull()
        assertTrue(error is RequestBudgetExceeded)
        assertEquals(1536L, (error as RequestBudgetExceeded).limit)
        assertEquals(1, provider.calls)
        assertEquals("x".repeat(2500), longInput.single().toText())
    }

    @Test
    fun `remove only completed history in request copy and ask again if still over limit`() = runTest {
        val provider = CountingProvider()
        val oldSearch = lookup("s", lookupData(5, "大".repeat(4000)))
        val oldTool = UIMessagePart.Tool("t", "toy", "{}", listOf(UIMessagePart.Text("x".repeat(6000))))
        val active = lookup("ongoing", lookupData(1, "short"))
        val history = listOf(UIMessage.user("old"), assistant(oldSearch, oldTool, UIMessagePart.Text("old prose")),
            UIMessage.user("new prose"), assistant(active))
        val choices = mutableListOf<RequestBudgetPrompt>()
        val guard = BudgetGuardProvider(provider, decide = {
            choices += it
            if (choices.size == 1) RequestBudgetDecision.REMOVE_SEARCH else RequestBudgetDecision.REMOVE_TOOLS
        }) { RequestBudget(1500) }
        guard.generateText(ProviderSetting.OpenAI(), history, TextGenerationParams(Model()))
        assertEquals(2, choices.size)
        assertTrue(choices.first().canRemoveSearch)
        assertFalse(choices.last().canRemoveSearch)
        assertTrue(choices.last().estimated < choices.first().estimated)
        assertEquals(listOf("ongoing"), provider.lastMessages.flatMap { it.getTools() }.map { it.toolCallId })
        assertEquals(listOf("old", "old prose", "new prose"), provider.lastMessages.map { it.toText() }.filter { it.isNotEmpty() })
        assertEquals(listOf("s", "t", "ongoing"), history.flatMap { it.getTools() }.map { it.toolCallId })
    }

    @Test
    fun `send once permits one oversized attempt and quota failure never replays`() = runTest {
        val provider = CountingProvider()
        var decisions = 0
        val guard = BudgetGuardProvider(provider, decide = {
            decisions++
            if (decisions == 1) RequestBudgetDecision.SEND_ONCE else RequestBudgetDecision.CANCEL
        }) { RequestBudget(1000) }
        provider.failure = java.io.IOException("HTTP 429")
        val large = listOf(UIMessage.user("x".repeat(5000)))
        val params = TextGenerationParams(Model())
        val error = runCatching { withRetry(RetryPolicy(maxRetries = 3, retryOn = { true })) {
            guard.generateText(ProviderSetting.OpenAI(), large, params)
        } }.exceptionOrNull()
        assertTrue(error is RequestBudgetApprovedSendFailed)
        assertEquals(1, provider.calls)
        assertEquals(1, decisions)
        val next = runCatching { guard.generateText(ProviderSetting.OpenAI(), large, params) }.exceptionOrNull()
        assertTrue(next is RequestBudgetCancelled)
        assertEquals(2, decisions)
        assertEquals(1, provider.calls)
    }

    @Test
    fun `cannot approve a declared hard limit`() = runTest {
        val provider = CountingProvider()
        val guard = BudgetGuardProvider(provider, decide = {
            assertFalse(it.canSendOnce)
            RequestBudgetDecision.SEND_ONCE
        }) { RequestBudget(1000) }
        val result = runCatching {
            guard.generateText(ProviderSetting.OpenAI(), listOf(UIMessage.user("x".repeat(5000))),
                TextGenerationParams(Model(contextLength = 2048), maxTokens = 512))
        }.exceptionOrNull()
        assertTrue(result is RequestBudgetExceeded)
        assertEquals(0, provider.calls)
    }

    private class CountingProvider : Provider<ProviderSetting> {
        var calls = 0
        var failure: Throwable? = null
        var lastMessages: List<UIMessage> = emptyList()
        override suspend fun listModels(providerSetting: ProviderSetting): List<Model> = emptyList()
        override suspend fun generateText(providerSetting: ProviderSetting, messages: List<UIMessage>, params: TextGenerationParams): TextGenerationResult {
            calls++
            lastMessages = messages
            failure?.let { throw it }
            return TextGenerationResult("r", "m", UIMessage.assistant("ok"))
        }

        override suspend fun streamText(providerSetting: ProviderSetting, messages: List<UIMessage>, params: TextGenerationParams): Flow<StreamChunk> {
            calls++
            lastMessages = messages
            return emptyFlow()
        }
    }
}
