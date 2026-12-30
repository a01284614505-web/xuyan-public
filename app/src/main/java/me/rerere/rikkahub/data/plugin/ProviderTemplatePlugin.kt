package me.rerere.rikkahub.data.plugin

import java.io.InputStream
import kotlinx.serialization.json.*
import me.rerere.ai.provider.*
import me.rerere.rikkahub.data.rp.RpImportPreflight
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Declarative provider extension v1. This is not a script loader: the manifest can add
 * a disabled OpenAI-compatible configuration, but cannot reference existing credentials,
 * replace providers, enable a connection, or make requests. Existing ProviderManager
 * dispatches all model types through the same built-in protocol.
 */
internal object ProviderTemplatePlugin {
    const val CAPABILITY = "provider.openai-compatible"
    const val MAX_BYTES = 65536
    const val EXAMPLE = """{
      "schema": 1,
      "capability": "provider.openai-compatible",
      "provider": {
        "name": "My relay",
        "base_url": "https://example.com/v1",
        "chat_path": "/chat/completions",
        "image_generations_path": "/images/generations",
        "image_edits_path": "/images/edits",
        "models": [
          {"id":"chat-model","name":"Chat","type":"chat","parameters":{"temperature":0.8}},
          {"id":"image-model","name":"Image","type":"image","image_size":true,"parameters":{"quality":"standard"}}
        ]
      }
    }"""

    data class Draft(val provider: ProviderSetting.OpenAI) {
        fun appendTo(existing: List<ProviderSetting>): List<ProviderSetting> {
            require(existing.none {
                it is ProviderSetting.OpenAI && it.name == provider.name &&
                    it.baseUrl.trimEnd('/') == provider.baseUrl.trimEnd('/') &&
                    it.models.map { m -> m.modelId to m.type } == provider.models.map { m -> m.modelId to m.type }
            }) { "同一服务商模板已存在；不会覆盖已有配置或密钥" }
            return existing + provider
        }
    }

    private fun JsonObject.fields(vararg allowed: String) {
        require(keys.all { it in allowed }) { "模板包含不支持的字段；禁止密钥、脚本及额外权限" }
    }
    private fun JsonObject.text(key: String, default: String? = null, max: Int = 256): String {
        val raw = get(key) ?: return default ?: error("Missing $key")
        return (raw as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            ?.takeIf { it.isNotBlank() && it.length <= max && it.none(Char::isISOControl) }
            ?: error("Invalid $key")
    }
    private fun JsonObject.flag(key: String, default: Boolean): Boolean {
        val raw = get(key) ?: return default
        return (raw as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: error("Invalid $key")
    }
    private fun path(value: String): String {
        require(isOpenAiEndpointPath(value)) { "API 路径必须为同源相对路径" }
        return value
    }
    private val forbidden = setOf("model", "prompt", "n", "messages", "input", "stream", "tools",
        "tool_choice", "authorization", "api_key", "apikey", "access_token", "refresh_token",
        "password", "cookie", "headers", "provider_overwrite", "secret", "credentials", "image", "image[]")
    private fun validateValue(value: JsonElement, depth: Int = 0) {
        require(depth <= 16)
        when (value) {
            is JsonObject -> {
                require(value.size <= 64)
                value.forEach { (key, child) ->
                    require(key.length in 1..128 && key.lowercase() !in forbidden &&
                        key.none(Char::isISOControl)) { "模板参数包含保留或敏感字段" }
                    validateValue(child, depth + 1)
                }
            }
            is JsonArray -> { require(value.size <= 128); value.forEach { validateValue(it, depth + 1) } }
            is JsonPrimitive -> if (value.isString) require(value.content.length <= 8192 &&
                !Regex("""(?i)\{\{\s*(?:api.?key|authorization|password|secret|credential|token)""").containsMatchIn(value.content))
        }
    }

    fun parse(input: InputStream): Draft {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= MAX_BYTES) { "模板文件超过 64 KiB" }
            output.write(buffer, 0, count)
        }
        return parse(output.toByteArray().decodeToString(throwOnInvalidSequence = true))
    }

    fun parse(text: String): Draft {
        val root = RpImportPreflight.parse(text, MAX_BYTES, 32) as? JsonObject ?: error("Template must be a JSON object")
        root.fields("schema", "capability", "provider")
        require(root["schema"] == JsonPrimitive(1) && root["capability"] == JsonPrimitive(CAPABILITY))
        val p = root["provider"] as? JsonObject ?: error("Missing provider")
        p.fields("name", "base_url", "chat_path", "responses_path", "image_generations_path", "image_edits_path", "use_responses", "models")
        val base = p.text("base_url", max = 2048).toHttpUrlOrNull() ?: error("Invalid base_url")
        require(base.username.isEmpty() && base.password.isEmpty() && base.query == null && base.fragment == null) {
            "模板地址不能包含账号、密码、查询参数或片段"
        }
        require(base.isHttps || base.host in setOf("localhost", "127.0.0.1", "::1")) {
            "模板需 HTTPS；本机回环地址可使用 HTTP。其他自建地址请在服务商设置手动填写。"
        }
        val rows = p["models"] as? JsonArray ?: error("Missing models")
        require(rows.size in 1..64)
        val models = rows.map { row ->
            val m = row as? JsonObject ?: error("Invalid model")
            m.fields("id", "name", "type", "parameters", "image_size", "image_edit_via_generations", "context_length", "input_modalities",
                "output_modalities", "abilities")
            val type = when (m.text("type", "chat")) {
                "chat" -> ModelType.CHAT
                "image" -> ModelType.IMAGE
                "embedding" -> ModelType.EMBEDDING
                else -> error("Unknown model type")
            }
            val modelId = m.text("id", max = 256)
            val parameters = m["parameters"]?.let { it as? JsonObject ?: error("parameters must be an object") } ?: JsonObject(emptyMap())
            validateValue(parameters)
            fun modalities(key: String, fallback: List<Modality>): List<Modality> {
                val raw = m[key] ?: return fallback
                return (raw as? JsonArray ?: error("Invalid $key")).map { item ->
                    when (item) {
                        JsonPrimitive("text") -> Modality.TEXT
                        JsonPrimitive("image") -> Modality.IMAGE
                        else -> error("Invalid modality")
                    }
                }.distinct().also { require(it.isNotEmpty()) }
            }
            val abilities = m["abilities"]?.let { raw ->
                (raw as? JsonArray ?: error("Invalid abilities")).map { item ->
                    when (item) {
                        JsonPrimitive("tool") -> ModelAbility.TOOL
                        JsonPrimitive("reasoning") -> ModelAbility.REASONING
                        else -> error("Invalid ability")
                    }
                }.distinct()
            }.orEmpty()
            val contextLength = m["context_length"]?.let {
                (it as? JsonPrimitive)?.takeUnless { p -> p.isString }?.intOrNull?.takeIf { n -> n > 0 }
                    ?: error("Invalid context length")
            } ?: 1_000_000
            require(type == ModelType.IMAGE || m["image_size"] == null && m["image_edit_via_generations"] == null)
            Model(modelId = modelId, displayName = m.text("name", modelId), type = type,
                customBodies = parameters.map { (key, value) -> CustomBody(key, value) },
                inputModalities = modalities("input_modalities", listOf(Modality.TEXT)),
                outputModalities = modalities("output_modalities", if (type == ModelType.IMAGE) listOf(Modality.IMAGE) else listOf(Modality.TEXT)),
                abilities = abilities, contextLength = contextLength,
                imageSizeSupported = m["image_size"]?.let { m.flag("image_size", true) },
                imageEditViaGenerations = m["image_edit_via_generations"]?.let { m.flag("image_edit_via_generations", false) })
        }
        require(models.map { it.modelId to it.type }.distinct().size == models.size) { "Duplicate model" }
        return Draft(ProviderSetting.OpenAI(
            name = p.text("name"), baseUrl = base.toString().trimEnd('/'), enabled = false, apiKey = "",
            models = models, chatCompletionsPath = path(p.text("chat_path", "/chat/completions")),
            responsesPath = path(p.text("responses_path", "/responses")), useResponseApi = p.flag("use_responses", false),
            imageGenerationsPath = path(p.text("image_generations_path", "/images/generations")),
            imageEditsPath = path(p.text("image_edits_path", "/images/edits")),
        ))
    }
}
