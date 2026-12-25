package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 204: a fresh, foreground, single-request hosted persistent reasoning turn.
 * No client tool continuations, previous_response_id, background polling or automatic retries.
 * https://developers.openai.com/api/docs/guides/persistent-reasoning
 */
private const val ASTRA = "gpt-6.3-astra"
const val PERSISTENT_DEFAULT_MAX_OUTPUT_TOKENS = 32768

fun supportsPersistentReasoning(provider: ProviderSetting?, model: Model): Boolean =
    provider is ProviderSetting.OpenAI &&
        provider.useResponseApi &&
        isHttpsResponsesEndpoint(provider.baseUrl + provider.responsesPath) &&
        model.type == ModelType.CHAT &&
        model.modelId == ASTRA

private fun isHttpsResponsesEndpoint(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    return parsed.isHttps && parsed.username.isEmpty() && parsed.password.isEmpty() &&
        parsed.query == null && parsed.fragment == null && parsed.pathSegments.lastOrNull() == "responses"
}

private val RESERVED_BODY_KEYS = setOf(
    "model", "stream", "store", "background", "reasoning", "tools", "tool_choice",
    "previous_response_id", "conversation", "truncation", "include", "input",
    "instructions", "max_output_tokens", "temperature", "top_p", "parallel_tool_calls",
)

internal fun validatePersistentEndpoint(url: String, params: TextGenerationParams, stream: Boolean) {
    if (!params.persistentReasoning) return
    require(isHttpsResponsesEndpoint(url)) {
        "Persistent reasoning requires an HTTPS OpenAI-compatible Responses endpoint."
    }
    validatePersistentParams(params, stream)
}

private fun validatePersistentParams(params: TextGenerationParams, stream: Boolean) {
    require(params.model.persistentReasoning && params.model.modelId == ASTRA &&
        params.model.type == ModelType.CHAT && stream) {
        "Persistent reasoning requires an opted-in GPT-6.3 Astra model and streaming."
    }
    require(params.tools.isEmpty() && params.model.tools.isEmpty()) {
        "Persistent reasoning currently supports only the hosted clock tool. Disable other tools."
    }
    require(params.maxTokens == null || params.maxTokens > 0) { "Persistent reasoning output token limit must be positive." }
    require(params.customBody.none { it.key in RESERVED_BODY_KEYS }) {
        "Persistent reasoning does not support custom overrides of its request contract."
    }
}

internal fun applyPersistentReasoning(
    body: JsonObject,
    params: TextGenerationParams,
    stream: Boolean,
): JsonObject {
    if (!params.persistentReasoning) return body
    // The endpoint has already been checked before construction. Repeat the other
    // contract checks here so direct body-builder callers cannot bypass them.
    validatePersistentParams(params, stream)
    return JsonObject(body.toMutableMap().apply {
        put("reasoning", buildJsonObject {
            put("summary", "auto")
            put("experimental", buildJsonObject {
                put("persistent", buildJsonObject { put("deadline", "24h") })
            })
        })
        put("tools", JsonArray(listOf(buildJsonObject { put("type", "clock") })))
        put("stream", JsonPrimitive(true))
        put("store", JsonPrimitive(false))
        put("include", JsonArray(listOf(JsonPrimitive("reasoning.encrypted_content"))))
        put("max_output_tokens", JsonPrimitive(params.maxTokens ?: PERSISTENT_DEFAULT_MAX_OUTPUT_TOKENS))
        remove("temperature")
        remove("top_p")
        remove("background")
        remove("previous_response_id")
        remove("conversation")
        remove("truncation")
        remove("tool_choice")
        remove("parallel_tool_calls")
    })
}
