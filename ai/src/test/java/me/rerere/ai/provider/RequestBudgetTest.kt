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

    private fun measured(model: Model, count: Int, text: String = "answer"): UIMessage =
        UIMessage.assistant(text).copy(modelId = model.id,
            lastUsage = me.rerere.ai.core.TokenUsage(promptTokens = count, completionTokens = 0))

    @Test
    fun `guard uses measured context not unsent length and zero disables`() = runTest {
        val provider = CountingProvider()
        var budget = RequestBudget(1000, strictApproval = true)
        val guard = BudgetGuardProvider(provider) { budget }
        val model = Model()
        val params = TextGenerationParams(model)
        val unknown = listOf(UIMessage.user("诗".repeat(10000)))
        guard.generateText(ProviderSetting.OpenAI(), unknown, params)
        val large = unknown + measured(model, 2000)
        val caught = runCatching { withRetry(RetryPolicy(maxRetries = 3, retryOn = { true })) {
            guard.streamText(ProviderSetting.OpenAI(), large, params).toList()
        } }.exceptionOrNull()
        assertTrue(caught is RequestBudgetExceeded)
        assertEquals(2000L, (caught as RequestBudgetExceeded).actualTokens)
        assertEquals(1, provider.calls)
        budget = budget.copy(maxEstimatedInputTokens = 0)
        guard.streamText(ProviderSetting.OpenAI(), large, params).toList()
        assertEquals(2, provider.calls)
    }

    @Test fun `actual context matches message UI value and legacy single usage`() {
        val model = Model()
        val measured = UIMessage.assistant("answer").copy(modelId = model.id,
            lastUsage = me.rerere.ai.core.TokenUsage(promptTokens = 700, completionTokens = 100),
            usage = me.rerere.ai.core.TokenUsage(promptTokens = 9000, completionTokens = 900), stepCount = 7)
        val history = listOf(UIMessage.user("q"), measured)
        assertEquals(measured.contextTokens()?.toLong(), actualContextTokens(history, model))
        assertEquals(800L, actualContextTokens(history, model))
        val legacy = measured.copy(lastUsage = null, stepCount = 1)
        assertEquals(legacy.contextTokens()?.toLong(), actualContextTokens(listOf(legacy), model))
        assertNull(actualContextTokens(listOf(measured.copy(lastUsage = null)), model))
        assertNull(actualContextTokens(history, Model()))
        assertNull(actualContextTokens(history + UIMessage.user("summary").copy(isContextCheckpoint = true), model))
        val bubble = UIMessage.assistant("second").copy(modelId = model.id, sequenceId = measured.id)
        val split = history.dropLast(1) + measured.copy(sequenceId = measured.id)
        assertEquals(800L, actualContextTokens(split + bubble, model))
        assertNull(actualContextTokens(split + bubble.copy(stepCount = 2, usage = measured.usage), model))
        assertNull(actualContextTokens(split + UIMessage.user("next") + bubble, model))
        assertNull(actualContextTokens(split + bubble.copy(lastUsage = me.rerere.ai.core.TokenUsage(
            promptTokens = 0, completionTokens = 0)), model))
        assertNull(actualContextTokens(listOf(measured.copy(sequenceId = measured.id, lastUsage = null), bubble), model))
        assertNull(actualContextTokens(split + UIMessage.user("summary").copy(isContextCheckpoint = true) + bubble, model))
        assertNull(actualContextTokens(history + UIMessage.assistant("unknown").copy(modelId = model.id), model))
    }

    @Test fun `explicit original history measurement wins and unknown does not estimate`() = runTest {
        val provider = CountingProvider()
        val model = Model()
        val guard = BudgetGuardProvider(provider) { RequestBudget(1000, strictApproval = true) }
        val transformed = listOf(measured(model, 100000))
        guard.generateText(ProviderSetting.OpenAI(), transformed, TextGenerationParams(model, budgetMeasurementSupplied = true))
        val error = runCatching { guard.generateText(ProviderSetting.OpenAI(), listOf(UIMessage.user("q")),
            TextGenerationParams(model, budgetMeasurementSupplied = true, budgetMeasuredContextTokens = 2000)) }.exceptionOrNull()
        assertEquals(2000L, (error as RequestBudgetExceeded).actualTokens)
    }

    @Test fun `clear historical tools once without asking again on unchanged measured usage`() = runTest {
        val provider = CountingProvider()
        val model = Model()
        val oldSearch = lookup("s", lookupData(5, "大".repeat(4000)))
        val oldTool = UIMessagePart.Tool("t", "toy", "{}", listOf(UIMessagePart.Text("x".repeat(6000))))
        val oldAnswer = measured(model, 3000).copy(parts = listOf(oldSearch, oldTool, UIMessagePart.Text("old prose")))
        val active = lookup("ongoing", lookupData(1, "short"))
        val history = listOf(UIMessage.user("old"), oldAnswer, UIMessage.user("new prose"), assistant(active))
        var prompts = 0
        val guard = BudgetGuardProvider(provider, decide = {
            prompts++
            assertEquals(3000L, it.actualTokens)
            assertTrue(it.canRemoveSearch && it.canRemoveTools)
            RequestBudgetDecision.REMOVE_TOOLS
        }) { RequestBudget(1000, strictApproval = true) }
        val params = TextGenerationParams(model, budgetTurnId = "one", budgetMeasurementSupplied = true, budgetMeasuredContextTokens = 3000)
        repeat(2) { guard.generateText(ProviderSetting.OpenAI(), history, params) }
        assertEquals(1, prompts)
        assertEquals(listOf("ongoing"), provider.lastMessages.flatMap { it.getTools() }.map { it.toolCallId })
        assertEquals(listOf("s", "t", "ongoing"), history.flatMap { it.getTools() }.map { it.toolCallId })
    }

    @Test fun `confirmed send failure does not retry even above nominal model context`() = runTest {
        val provider = CountingProvider()
        val model = Model(contextLength = 2048)
        val guard = BudgetGuardProvider(provider, decide = {
            assertTrue(it.canSendOnce)
            assertFalse(it.canRemoveSearch || it.canRemoveTools)
            RequestBudgetDecision.SEND_ONCE
        }) { RequestBudget(1000, strictApproval = true) }
        provider.failure = java.io.IOException("HTTP 429")
        val error = runCatching { withRetry(RetryPolicy(maxRetries = 3, retryOn = { true })) {
            guard.generateText(ProviderSetting.OpenAI(), listOf(measured(model, 3000)), TextGenerationParams(model))
        } }.exceptionOrNull()
        assertTrue(error is RequestBudgetApprovedSendFailed)
        assertEquals(1, provider.calls)
    }

    @Test fun `turn approval follows measured tool steps but not new user or big expansion`() = runTest {
        val provider = CountingProvider()
        var prompts = 0
        val model = Model()
        val guard = BudgetGuardProvider(provider, decide = {
            prompts++
            assertEquals(it.actualTokens + maxOf(4096L, it.actualTokens / 4), it.nextReminderAbove)
            assertEquals("chat title", it.source?.conversationTitle)
            RequestBudgetDecision.SEND_TURN
        }) { RequestBudget(500, strictApproval = true) }
        val params = TextGenerationParams(model, budgetTurnId = "turn", budgetPromptSource = BudgetPromptSource("chat title", "assistant", "model"))
        val user = UIMessage.user("question")
        guard.generateText(ProviderSetting.OpenAI(), listOf(user, measured(model, 1000)), params)
        guard.generateText(ProviderSetting.OpenAI(), listOf(user, measured(model, 1100)), params)
        assertEquals(1, prompts)
        guard.generateText(ProviderSetting.OpenAI(), listOf(user, measured(model, 7000)), params)
        assertEquals(2, prompts)
        guard.generateText(ProviderSetting.OpenAI(), listOf(user, measured(model, 7000), UIMessage.user("next")), params)
        assertEquals(3, prompts)
        guard.generateText(ProviderSetting.OpenAI(), listOf(user, measured(model, 7000)), params.copy(budgetTurnId = "regenerate"))
        assertEquals(4, prompts)
    }

    @Test fun `RP zero disables prompts without disabling search projection`() = runTest {
        val provider = CountingProvider()
        val model = Model()
        val guard = BudgetGuardProvider(provider, decide = { error("should not prompt") }) { RequestBudget(1, strictApproval = true) }
        val history = listOf(UIMessage.user("q"), measured(model, 50000).copy(parts = listOf(lookup("s", lookupData(10, "文".repeat(20000))))))
        guard.generateText(ProviderSetting.OpenAI(), history, TextGenerationParams(model, budgetOverride = 0))
        assertTrue(provider.lastMessages.last().getTools().single().payload().length < history.last().getTools().single().payload().length)
        assertEquals(1, provider.calls)
        guard.generateText(ProviderSetting.OpenAI(), history, TextGenerationParams(model, budgetOverride = 60000))
        assertEquals(2, provider.calls)
    }

    @Test fun `ordinary mode passes requests and observes only actual prior usage`() = runTest {
        val model = Model(contextLength = 128000)
        val provider = CountingProvider()
        val observations = mutableListOf<BudgetObservation>()
        val guard = BudgetGuardProvider(provider, decide = { error("Ordinary mode must never ask approval") },
            observe = { observations.add(it) }) { RequestBudget(96000) }
        val params = TextGenerationParams(model, maxTokens = 8000, budgetMeasurementSupplied = true,
            budgetMeasuredContextTokens = 98000, budgetCheckpointId = "cp1")
        guard.streamText(ProviderSetting.OpenAI(), listOf(UIMessage.user("q")), params).toList()
        guard.generateText(ProviderSetting.OpenAI(), listOf(UIMessage.user("huge".repeat(10000))),
            params.copy(budgetMeasuredContextTokens = null))
        assertEquals(2, provider.calls)
        assertEquals(98000L, observations.first().actualTokens)
        assertEquals(120000L, observations.first().usableModelWindow)
        assertEquals("cp1", observations.first().checkpointId)
        assertNull(observations.last().actualTokens)
    }

    @Test fun `RP may opt out of global strict and opt into strict while global warns`() = runTest {
        val provider = CountingProvider()
        val model = Model()
        var budget = RequestBudget(1000, strictApproval = true)
        var prompts = 0
        val guard = BudgetGuardProvider(provider, decide = {
            prompts++
            RequestBudgetDecision.SEND_ONCE
        }) { budget }
        val messages = listOf(measured(model, 3000))
        guard.generateText(ProviderSetting.OpenAI(), messages, TextGenerationParams(model, budgetStrictOverride = false))
        assertEquals(0, prompts)
        budget = budget.copy(strictApproval = false)
        guard.generateText(ProviderSetting.OpenAI(), messages, TextGenerationParams(model, budgetStrictOverride = true))
        assertEquals(1, prompts)
    }

    @Test fun `both archive page aliases share total allowance without corrupting offsets or history`() {
        val id = "arc_" + "a".repeat(64)
        val raw = JsonObject(mapOf(
            "id" to JsonPrimitive(id), "offset" to JsonPrimitive(3000),
            "nextOffset" to JsonPrimitive(5600), "hasMore" to JsonPrimitive(true),
            "text" to JsonPrimitive("汉".repeat(2600)),
        )).toString()
        val tools = (0..19).map { index ->
            UIMessagePart.Tool("read-$index", if (index % 2 == 0) "read_tool_result" else "read_search_result",
                "{}", listOf(UIMessagePart.Text(raw)))
        }
        val user = UIMessage.user("q")
        val history = listOf(user, assistant(*tools.toTypedArray()))
        val prefix = listOf(user, assistant(*tools.take(3).toTypedArray())).projectSearchContext(10)
        val projected = history.projectSearchContext(10)
        val pages = projected.last().getTools().map { it.payload() }
        assertEquals(prefix.last().getTools().map { it.payload() }, pages.take(3))
        assertEquals(tools.map { it.toolCallId }, projected.last().getTools().map { it.toolCallId })
        assertEquals(20, history.last().getTools().count { it.payload() == raw })
        assertTrue(pages.take(4).all { it == raw })
        val last = Json.parseToJsonElement(pages.last()).jsonObject
        assertEquals(id, last.getValue("id").jsonPrimitive.content)
        assertEquals("3000", last.getValue("nextOffset").jsonPrimitive.content)
        assertFalse(last.containsKey("text"))
        assertNotNull(last["error"])
        assertTrue(pages.sumOf { it.toByteArray().size } < 40 * 1024)
        val nextRound = (history + UIMessage.user("continue") + assistant(tools.first())).projectSearchContext(10)
        assertEquals(raw, nextRound.last().getTools().single().payload())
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
            return TextGenerationResult("r", "m", UIMessage.assistant("ok"), finishReason = "stop")
        }

        override suspend fun streamText(providerSetting: ProviderSetting, messages: List<UIMessage>, params: TextGenerationParams): Flow<StreamChunk> {
            calls++
            lastMessages = messages
            return emptyFlow()
        }
    }
}
