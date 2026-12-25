package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.provider.stream.SseEvent
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class PersistentReasoningTest {
    private val model = Model(modelId = "gpt-6.3-astra", persistentReasoning = true)
    private val params = TextGenerationParams(model = model, reasoningLevel = ReasoningLevel.MAX,
        persistentReasoning = true)
    private val api = ResponseAPI(OkHttpClient())

    @Test fun freshRequestContract() {
        val body = api.buildRequestBody(ResponseProviderCapabilities(),
            listOf(UIMessage.system("Keep the instructions."), UIMessage.user("Plan the task.")),
            params, stream = true)
        val reasoning = body.getValue("reasoning").jsonObject
        assertFalse(reasoning.containsKey("effort"))
        assertEquals("24h", reasoning.getValue("experimental").jsonObject
            .getValue("persistent").jsonObject.getValue("deadline").jsonPrimitive.content)
        assertEquals("auto", reasoning.getValue("summary").jsonPrimitive.content)
        assertEquals("clock", body.getValue("tools").jsonArray.single().jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals(JsonPrimitive(false), body["store"])
        assertEquals(JsonPrimitive(true), body["stream"])
        assertEquals("reasoning.encrypted_content", body.getValue("include").jsonArray.single().jsonPrimitive.content)
        assertEquals(PERSISTENT_DEFAULT_MAX_OUTPUT_TOKENS, body.getValue("max_output_tokens").jsonPrimitive.int)
        assertEquals("Keep the instructions.", body["instructions"]?.jsonPrimitive?.content)
        assertFalse(body.containsKey("background"))
        assertFalse(body.containsKey("previous_response_id"))
        assertFalse(body.containsKey("conversation"))
    }

    @Test fun explicitOutputLimitRespected() {
        val body = api.buildRequestBody(ResponseProviderCapabilities(),
            listOf(UIMessage.user("Work")), params.copy(maxTokens = 2000), stream = true)
        assertEquals(2000, body.getValue("max_output_tokens").jsonPrimitive.int)
    }

    @Test fun modelSettingAloneDoesNotTriggerBackgroundOrOtherCallers() {
        val body = api.buildRequestBody(ResponseProviderCapabilities(),
            listOf(UIMessage.user("Ordinary request")), params.copy(persistentReasoning = false), stream = true)
        assertFalse(body["reasoning"]?.jsonObject?.containsKey("experimental") ?: false)
        assertFalse(body.containsKey("tools"))
    }

    @Test fun eligibleOfficialAndExplicitGateway() {
        val official = ProviderSetting.OpenAI(useResponseApi = true)
        assertTrue(supportsPersistentReasoning(official, model))
        assertTrue(supportsPersistentReasoning(official.copy(baseUrl = "https://example.invalid/v1"), model))
        assertFalse(supportsPersistentReasoning(official.copy(useResponseApi = false), model))
        assertFalse(supportsPersistentReasoning(official.copy(baseUrl = "http://example.invalid/v1"), model))
        assertFalse(supportsPersistentReasoning(official.copy(responsesPath = "/chat/completions"), model))
        assertFalse(supportsPersistentReasoning(official, model.copy(modelId = "gpt-6.3")))
        assertFalse(supportsPersistentReasoning(official, model.copy(type = ModelType.IMAGE)))
        assertFalse(supportsPersistentReasoning(ProviderSetting.Google(), model))
    }

    @Test fun rejectsUnsupportedEndpointAndNonStreaming() {
        assertThrows(IllegalArgumentException::class.java) {
            validatePersistentEndpoint("https://example.invalid/chat/completions", params, true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            validatePersistentEndpoint("http://example.invalid/v1/responses", params, true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            validatePersistentEndpoint("https://example.invalid/v1/responses", params, false)
        }
        validatePersistentEndpoint("https://example.invalid/v1/responses", params, true)
    }

    @Test fun rejectsUnsafeCombinationsAndReservedOverrides() {
        val url = "https://api.openai.com/v1/responses"
        listOf(
            params.copy(model = model.copy(persistentReasoning = false)),
            params.copy(model = model.copy(modelId = "gpt-other")),
            params.copy(model = model.copy(tools = setOf(BuiltInTools.Search))),
            params.copy(customBody = listOf(CustomBody("reasoning", JsonPrimitive("override")))),
            params.copy(customBody = listOf(CustomBody("background", JsonPrimitive(true)))),
            params.copy(customBody = listOf(CustomBody("previous_response_id", JsonPrimitive("old")))),
            params.copy(maxTokens = 0),
        ).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) {
                validatePersistentEndpoint(url, invalid, true)
            }
        }
    }

    @Test fun hostedClockNeverProducesLocalToolAndIncompleteDeadlineIsExplicit() {
        val decoder = ResponseApiStreamDecoder()
        val chunks = buildList {
            addAll(decoder.accept(SseEvent(event = "response.output_item.done", data =
                """{"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning_deadline","id":"rd_1","deadline":"2026-12-26T00:00:00Z","reason":"activated"}}"""
            )).chunks)
            addAll(decoder.accept(SseEvent(event = "response.output_item.done", data =
                """{"type":"response.output_item.done","output_index":1,"item":{"type":"current_time_reminder","id":"ctr_1","current_time":"2026-12-25T00:00:00Z"}}"""
            )).chunks)
            addAll(decoder.accept(SseEvent(event = "response.output_item.added", data =
                """{"type":"response.output_item.added","output_index":2,"item":{"type":"clock_call","id":"cc_1","call_id":"call_1"}}"""
            )).chunks)
            addAll(decoder.accept(SseEvent(event = "response.output_item.done", data =
                """{"type":"response.output_item.done","output_index":2,"item":{"type":"clock_call","id":"cc_1","call_id":"call_1"}}"""
            )).chunks)
            addAll(decoder.accept(SseEvent(event = "response.output_item.done", data =
                """{"type":"response.output_item.done","output_index":3,"item":{"type":"clock_call_output","id":"cco_1","call_id":"call_1","output":"2026-12-25T00:20:00Z"}}"""
            )).chunks)
            val terminal = decoder.accept(SseEvent(event = "response.incomplete", data =
                """{"type":"response.incomplete","response":{"id":"resp_1","model":"gpt-6.3-astra","status":"incomplete","incomplete_details":{"reason":"reasoning_deadline_exceeded"},"usage":{"input_tokens":12,"output_tokens":30,"total_tokens":42}}}"""
            ))
            assertTrue(terminal.completed)
            addAll(terminal.chunks)
        }
        val handler = StreamChunkHandler(model)
        val messages = chunks.fold(listOf(UIMessage.user("Task"))) { acc, chunk -> handler.handle(acc, chunk) }
        assertTrue(messages.last().parts.none { it is UIMessagePart.Tool })
        assertTrue(messages.last().parts.any { it is UIMessagePart.ServerTool })
        assertEquals("incomplete:reasoning_deadline_exceeded",
            chunks.filterIsInstance<StreamChunk.Finish>().single().finishReason)
    }
}
