package me.rerere.ai.provider.providers.openai

import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.*
import me.rerere.ai.provider.providers.claude.ClaudeProvider
import me.rerere.ai.provider.providers.google.GoogleProvider
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MultiSystemRequestTest {
    private val params = TextGenerationParams(model = Model(modelId = "fixture", displayName = "fixture"))
    private val long = "LONG_WORLD_STYLE_PLOT_" + "星".repeat(12000) + "_END"
    private val systems = listOf(long, "CARD_DESCRIPTION", "CARD_PERSONALITY", "DEPTH_ZERO")
    private fun system(text: String) = UIMessage.system(text).copy(isSynthetic = true)
    private val mixed = listOf(system(long), system(systems[1]), UIMessage.user("USER_ONLY"),
        system(systems[2]), UIMessage.assistant("ANSWER_ONLY"), system(systems[3]))

    // Abort inside the application interceptor. No DNS, transport or provider access.
    private fun capture(send: suspend (OkHttpClient) -> Unit): JsonObject {
        val body = AtomicReference<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            checkNotNull(chain.request().body).writeTo(buffer)
            body.set(buffer.readUtf8())
            throw IOException("fixture intercepted")
        }.build()
        try {
            runBlocking { send(client) }
        } catch (_: IOException) {
            // Deliberately stopped after serialization.
        }
        return Json.parseToJsonElement(checkNotNull(body.get())).jsonObject
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.parts(key: String) = getValue(key).jsonArray.map { it.jsonObject }

    @Test fun responsesWirePreservesRolesAndInstructions() {
        val body = capture { OpenAIProvider(it).generateText(
            ProviderSetting.OpenAI(apiKey = "fixture", useResponseApi = true), mixed, params) }
        assertEquals(long + "\n\n" + systems[1], body.text("instructions"))
        val input = body.parts("input")
        assertEquals(listOf("user", "system", "assistant", "system"), input.map { it.text("role") })
        assertEquals(systems.drop(2), input.filter { it.text("role") == "system" }.map { it.text("content") })
        assertTrue(input.first().toString().contains("USER_ONLY"))
        assertTrue(input[2].toString().contains("ANSWER_ONLY"))
    }

    @Test fun streamingResponsesKeepSummaryReplayCacheKeyAndToolPair() {
        val api = ResponseAPI(OkHttpClient())
        val tool = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(
            UIMessagePart.Tool("call_1", "lookup", "{}", output = listOf(UIMessagePart.Text("ok")))))
        val messages = mixed.take(3) + tool + system("AFTER_TOOL")
        val reasoning = params.copy(model = params.model.copy(abilities = listOf(ModelAbility.REASONING)),
            sessionId = "session", customBody = listOf(CustomBody("reasoning", buildJsonObject { put("effort","high") })))
        for (role in listOf(null, "system", "developer")) {
            val body = api.buildRequestBody(ResponseProviderCapabilities(
                systemMessageRole = role, emptyInstructionsFallback = true), messages, reasoning, true)
            assertEquals("auto", body.getValue("reasoning").jsonObject.text("summary"))
            assertEquals("high", body.getValue("reasoning").jsonObject.text("effort"))
            assertTrue(JsonPrimitive("reasoning.encrypted_content") in body.getValue("include").jsonArray)
            assertEquals("session", body.text("prompt_cache_key"))
            val items = body.parts("input")
            val call = items.indexOfFirst { it["type"] == JsonPrimitive("function_call") }
            assertTrue(call >= 0)
            assertEquals("function_call_output", items[call + 1].text("type"))
            assertEquals("call_1", items[call + 1].text("call_id"))
            assertEquals(role ?: "system", items.last().text("role"))
            assertEquals("AFTER_TOOL", items.last().text("content"))
            if (role == null) assertEquals(long + "\n\n" + systems[1], body.text("instructions"))
            else {
                assertFalse("instructions" in body)
                assertEquals(listOf(role,role,"user"), items.take(3).map { it.text("role") })
            }
            assertEquals(1, body.toString().split("LONG_").size - 1)
        }
    }

    @Test fun gatewayOptInMergesOnlySystemTextOnce() {
        val body = ResponseAPI(OkHttpClient()).buildRequestBody(ResponseProviderCapabilities(),
            mixed, params.copy(responsesMergeSystems = true), true)
        assertEquals(systems.joinToString("\n\n"), body.text("instructions"))
        assertEquals(listOf("user","assistant"), body.parts("input").map { it.text("role") })
        for (marker in listOf("LONG_", "CARD_DESCRIPTION", "CARD_PERSONALITY", "DEPTH_ZERO")) {
            assertEquals(1, body.toString().split(marker).size - 1)
        }
    }

    @Test fun singlePromptAndLateSyntheticInstructionsStayDistinct() {
        val api = ResponseAPI(OkHttpClient())
        val caps = ResponseProviderCapabilities(emptyInstructionsFallback = true)
        val plain = api.buildRequestBody(caps, listOf(UIMessage.system("ordinary"),UIMessage.user("U")), params, false)
        assertEquals("ordinary", plain.text("instructions"))
        assertEquals("user", plain.parts("input").single().text("role"))
        val late = api.buildRequestBody(caps, listOf(UIMessage.user("U"),system("late")), params, true)
        assertFalse("instructions" in late)
        assertEquals(listOf("user","system"), late.parts("input").map { it.text("role") })
        val override = api.buildRequestBody(caps, mixed, params.copy(
            customBody = listOf(CustomBody("instructions", JsonPrimitive("explicit")))), false)
        assertEquals("explicit", override.text("instructions"))
    }

    @Test fun chatCompletionsAlreadyPreservesInterleaving() {
        val body = capture { OpenAIProvider(it).generateText(
            ProviderSetting.OpenAI(apiKey = "fixture", useResponseApi = false), mixed, params) }
        val messages = body.parts("messages")
        assertEquals(mixed.map { it.role.name.lowercase() }, messages.map { it.text("role") })
        assertEquals(systems, messages.filter { it.text("role") == "system" }.map { it.text("content") })
    }

    @Test fun anthropicKeepsFinalSystemCacheBoundary() {
        val body = capture { ClaudeProvider(it).generateText(
            ProviderSetting.Claude(apiKey = "fixture", promptCaching = true), mixed, params) }
        val blocks = body.parts("system")
        assertEquals(systems, blocks.map { it.text("text") })
        assertEquals(listOf(false,false,false,true), blocks.map { "cache_control" in it })
        assertEquals(listOf("user","assistant"), body.parts("messages").map { it.text("role") })
    }

    @Test fun geminiAndInteractionsPreserveAllInstructionsInOrder() {
        for (interactions in listOf(false, true)) {
            val body = capture { GoogleProvider(it).generateText(
                ProviderSetting.Google(apiKey = "fixture", useInteractionsApi = interactions), mixed, params) }
            if (interactions) assertEquals(systems.joinToString("\n\n"), body.text("system_instruction"))
            else assertEquals(systems, body.getValue("systemInstruction").jsonObject.parts("parts").map { it.text("text") })
            val history = body.getValue(if (interactions) "input" else "contents").toString()
            assertTrue(history.contains("USER_ONLY") && history.contains("ANSWER_ONLY"))
            assertFalse(history.contains("CARD_") || history.contains("LONG_") || history.contains("DEPTH_ZERO"))
        }
    }
}
