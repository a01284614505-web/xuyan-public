package me.rerere.ai.provider.providers.openai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.provider.EmbeddingGenerationParams
import me.rerere.ai.provider.EmbeddingGenerationResult
import me.rerere.ai.provider.ImageEditParams
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.provider.imageEndpoint
import me.rerere.ai.provider.imageGenerationBody
import me.rerere.ai.provider.imageResponseUrl
import me.rerere.ai.provider.supportsImageSize
import me.rerere.ai.provider.editsViaImageGenerations
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderQuota
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.provider.runQuotaQuery
import me.rerere.ai.ui.ImageGenerationItem
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.KeyRoulette
import me.rerere.ai.util.configureReferHeaders
import me.rerere.ai.util.json
import me.rerere.ai.util.logRequestBody
import me.rerere.ai.util.mergeCustomBody
import me.rerere.ai.util.mergeCustomHeaders
import me.rerere.common.http.await
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

private const val TAG = "OpenAIProvider"

class OpenAIProvider(
    private val client: OkHttpClient,
    context: Context? = null,
    logPayloads: Boolean = false,
) : Provider<ProviderSetting.OpenAI> {
    private val keyRoulette = if (context != null) KeyRoulette.lru(context) else KeyRoulette.default()

    private val chatCompletionsAPI = ChatCompletionsAPI(client = client, keyRoulette = keyRoulette, logPayloads = logPayloads)
    private val responseAPI = ResponseAPI(client = client, keyRoulette = keyRoulette, logPayloads = logPayloads)

    override suspend fun listModels(providerSetting: ProviderSetting.OpenAI): List<Model> =
        withContext(Dispatchers.IO) {
            val key = keyRoulette.next(providerSetting.apiKey, providerSetting.id.toString())
            val request = Request.Builder()
                .url("${providerSetting.baseUrl}/models")
                .headers(providerSetting.mergeCustomHeaders())
                .addHeader("Authorization", "Bearer $key")
                .get()
                .build()

            val response = client.newCall(request).await()
            if (!response.isSuccessful) {
                error("Failed to get models: ${response.code} ${response.body?.string()}")
            }

            val bodyStr = response.body?.string() ?: ""
            val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
            val data = bodyJson["data"]?.jsonArray ?: return@withContext emptyList()

            data.mapNotNull { modelJson ->
                val modelObj = modelJson.jsonObject
                val id = modelObj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null

                Model(
                    modelId = id,
                    displayName = id,
                )
            }
        }

    override suspend fun getQuota(providerSetting: ProviderSetting.OpenAI): ProviderQuota? =
        client.runQuotaQuery(providerSetting) {
            keyRoulette.next(providerSetting.apiKey, providerSetting.id.toString())
        }

    override suspend fun streamText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): Flow<StreamChunk> = if (providerSetting.useResponseApi) {
        responseAPI.streamText(
            providerSetting = providerSetting,
            messages = messages,
            params = params
        )
    } else {
        require(!params.persistentReasoning) { "Persistent reasoning requires OpenAI Responses API." }
        chatCompletionsAPI.streamText(
            providerSetting = providerSetting,
            messages = messages,
            params = params
        )
    }

    override suspend fun generateText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): TextGenerationResult = if (providerSetting.useResponseApi) {
        responseAPI.generateText(
            providerSetting = providerSetting,
            messages = messages,
            params = params
        )
    } else {
        require(!params.persistentReasoning) { "Persistent reasoning requires OpenAI Responses API." }
        chatCompletionsAPI.generateText(
            providerSetting = providerSetting,
            messages = messages,
            params = params
        )
    }

    override suspend fun generateEmbedding(
        providerSetting: ProviderSetting.OpenAI,
        params: EmbeddingGenerationParams
    ): EmbeddingGenerationResult = withContext(Dispatchers.IO) {
        require(params.input.isNotEmpty()) { "Embedding input cannot be empty" }

        val key = keyRoulette.next(providerSetting.apiKey, providerSetting.id.toString())
        val requestBody = json.encodeToString(
            buildJsonObject {
                put("model", params.model.modelId)
                if (params.input.size == 1) {
                    put("input", params.input.first())
                } else {
                    putJsonArray("input") {
                        params.input.forEach { add(JsonPrimitive(it)) }
                    }
                }
                params.dimensions?.let { put("dimensions", it) }
            }.mergeCustomBody(params.customBody)
        )

        val request = Request.Builder()
            .url("${providerSetting.baseUrl}/embeddings")
            .headers(providerSetting.mergeCustomHeaders(params.customHeaders))
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .post(requestBody.toRequestBody("application/json".toMediaType()))
            .build()

        val response = client.newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to generate embedding: ${response.code} ${response.body?.string()}")
        }

        val bodyStr = response.body?.string() ?: ""
        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
        val data = bodyJson["data"]?.jsonArray ?: error("No data in response")
        val model = bodyJson["model"]?.jsonPrimitive?.contentOrNull ?: params.model.modelId

        val embeddings = data.map { embeddingJson ->
            val embeddingArray = embeddingJson.jsonObject["embedding"]?.jsonArray
                ?: error("No embedding in response")
            embeddingArray.map { it.jsonPrimitive.content.toFloat() }
        }

        EmbeddingGenerationResult(
            model = model,
            embeddings = embeddings
        )
    }

    override suspend fun generateImage(
        providerSetting: ProviderSetting,
        params: ImageGenerationParams
    ): Flow<ImageGenerationItem> = flow {
        require(providerSetting is ProviderSetting.OpenAI) {
            "Expected OpenAI provider setting"
        }

        val key = keyRoulette.next(providerSetting.apiKey, providerSetting.id.toString())

        val requestBody = json.encodeToString(providerSetting.imageGenerationBody(params))

        val request = Request.Builder()
            .url(providerSetting.imageEndpoint())
            .headers(providerSetting.mergeCustomHeaders(params.customHeaders))
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .post(requestBody.toRequestBody("application/json".toMediaType()))
            .configureReferHeaders(providerSetting.baseUrl)
            .build()

        val items = withContext(Dispatchers.IO) {
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) error("Failed to generate image: ${response.code}")
                val source = response.body.source()
                require(!source.request(64L * 1024 * 1024 + 1)) { "Image response exceeds safe size" }
                parseImageResponse(source.readUtf8(), providerSetting.imageEndpoint())
            }
        }

        items.forEach { emit(it) }
    }

    override suspend fun editImage(
        providerSetting: ProviderSetting,
        params: ImageEditParams
    ): Flow<ImageGenerationItem> = flow {
        require(providerSetting is ProviderSetting.OpenAI) {
            "Expected OpenAI provider setting"
        }
        require(params.images.isNotEmpty()) {
            "At least one image is required"
        }

        val key = keyRoulette.next(providerSetting.apiKey, providerSetting.id.toString())

        // OpenRouter 没有 /images/edits，参考图通过图像生成接口的 input_references 传入
        if (providerSetting.editsViaImageGenerations(params.model)) {
            editImageWithInputReferences(providerSetting, params, key).forEach { emit(it) }
            return@flow
        }

        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", params.model.modelId)
            .addFormDataPart("prompt", params.prompt)
            .addFormDataPart("n", params.numOfImages.toString())
        if (providerSetting.supportsImageSize(params.model) && params.size.isNotBlank() && !params.size.equals("auto", true)) {
            bodyBuilder.addFormDataPart("size", params.size)
        }

        val imageFieldName = if (params.images.size == 1) "image" else "image[]"
        params.images.forEach { path ->
            val imageFile = File(path)
            require(imageFile.exists()) {
                "Image file does not exist: $path"
            }
            require(imageFile.extension.lowercase() in SUPPORTED_EDIT_IMAGE_EXTENSIONS) {
                "Unsupported image file type for OpenAI edit: ${imageFile.extension}"
            }
            bodyBuilder.addFormDataPart(
                imageFieldName,
                imageFile.name,
                imageFile.asRequestBody(imageFile.imageMediaType().toMediaType())
            )
        }

        require(params.numOfImages in 1..4)
        require(params.customBody.none { it.key.lowercase() in setOf("model", "prompt", "n", "image", "image[]") })
        params.customBody.filterNot { it.key == "size" && (!providerSetting.supportsImageSize(params.model) || !params.size.equals("auto", true)) }.forEach { customBody ->
            val value = when (val element = customBody.value) {
                is JsonPrimitive -> element.contentOrNull ?: element.toString()
                else -> element.toString()
            }
            bodyBuilder.addFormDataPart(customBody.key, value)
        }

        val request = Request.Builder()
            .url(providerSetting.imageEndpoint(edit = true))
            .headers(providerSetting.mergeCustomHeaders(params.customHeaders))
            .addHeader("Authorization", "Bearer $key")
            .post(bodyBuilder.build())
            .configureReferHeaders(providerSetting.baseUrl)
            .build()

        val items = withContext(Dispatchers.IO) {
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) error("Failed to edit image: ${response.code}")
                val source = response.body.source()
                require(!source.request(64L * 1024 * 1024 + 1)) { "Image response exceeds safe size" }
                parseImageResponse(source.readUtf8(), providerSetting.imageEndpoint(edit = true))
            }
        }

        items.forEach { emit(it) }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun editImageWithInputReferences(
        providerSetting: ProviderSetting.OpenAI,
        params: ImageEditParams,
        key: String,
    ): List<ImageGenerationItem> = withContext(Dispatchers.IO) {
        require(params.customBody.none { it.key.lowercase() in setOf("input_references", "image", "image[]") })
        val base = providerSetting.imageGenerationBody(ImageGenerationParams(
            model = params.model, prompt = params.prompt, numOfImages = params.numOfImages,
            size = params.size, customHeaders = params.customHeaders, customBody = params.customBody
        ))
        val requestBody = json.encodeToString(
            buildJsonObject {
                base.forEach { (key, value) -> put(key, value) }
                putJsonArray("input_references") {
                    params.images.forEach { path ->
                        val imageFile = File(path)
                        require(imageFile.exists()) {
                            "Image file does not exist: $path"
                        }
                        addJsonObject {
                            put("type", "image_url")
                            putJsonObject("image_url") {
                                put(
                                    "url",
                                    "data:${imageFile.imageMediaType()};base64,${Base64.encode(imageFile.readBytes())}"
                                )
                            }
                        }
                    }
                }
            }
        )

        val request = Request.Builder()
            .url(providerSetting.imageEndpoint())
            .headers(providerSetting.mergeCustomHeaders(params.customHeaders))
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .post(requestBody.toRequestBody("application/json".toMediaType()))
            .configureReferHeaders(providerSetting.baseUrl)
            .build()

        client.newCall(request).await().use { response ->
            if (!response.isSuccessful) error("Failed to edit image: ${response.code}")
            val source = response.body.source()
            require(!source.request(64L * 1024 * 1024 + 1)) { "Image response exceeds safe size" }
            parseImageResponse(source.readUtf8(), providerSetting.imageEndpoint())
        }
    }

    private suspend fun parseImageResponse(bodyStr: String, origin: okhttp3.HttpUrl): List<ImageGenerationItem> {
        val body = json.parseToJsonElement(bodyStr).jsonObject
        val defaultFormat = body["output_format"]?.jsonPrimitive?.contentOrNull ?: "png"
        val data = body["data"]?.jsonArray ?: error("No data in image response")
        require(data.size in 1..4) { "Unexpected image result count" }
        return data.map { element ->
            val obj = element.jsonObject
            val b64Json = obj["b64_json"]?.jsonPrimitive?.contentOrNull
            if (b64Json != null) {
                require(b64Json.isNotBlank() && b64Json.length <= 48 * 1024 * 1024) { "Image result exceeds safe size" }
                val outputFormat = obj["output_format"]?.jsonPrimitive?.contentOrNull ?: defaultFormat
                ImageGenerationItem(
                    data = b64Json,
                    mimeType = outputFormat.toImageMimeType(),
                )
            } else {
                val url = obj["url"]?.jsonPrimitive?.contentOrNull
                    ?: error("No b64_json or url in image response")
                downloadImageAsBase64(url, origin)
            }
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun downloadImageAsBase64(raw: String, origin: okhttp3.HttpUrl): ImageGenerationItem {
        var url = imageResponseUrl(raw, origin)
        repeat(4) { hop ->
            val sameOrigin = url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port
            // Same-origin user-configured local relays may serve their own images. Other
            // hosts need HTTPS; never attach provider auth or a cookie to a returned URL.
            val safeClient = client.newBuilder()
                .followRedirects(false).followSslRedirects(false)
                .authenticator(okhttp3.Authenticator.NONE)
                .cookieJar(okhttp3.CookieJar.NO_COOKIES)
                .dns(okhttp3.Dns { host ->
                    val addresses = client.dns.lookup(host)
                    if (!sameOrigin) require(addresses.all { a ->
                        !a.isAnyLocalAddress && !a.isLoopbackAddress && !a.isLinkLocalAddress &&
                            !a.isSiteLocalAddress && !a.isMulticastAddress &&
                            !(a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc) &&
                            !(a.address.size == 4 && a.address[0].toInt() == 100 &&
                                (a.address[1].toInt() and 0xff) in 64..127)
                    }) { "External image URL resolves to a private address" }
                    addresses
                }).build()
            val request = Request.Builder().url(url).get().build()
            val response = safeClient.newCall(request).await()
            response.use {
                if (response.code in setOf(301, 302, 303, 307, 308)) {
                    require(hop < 3) { "Too many image redirects" }
                    val location = response.header("Location") ?: error("Missing image redirect")
                    val next = url.resolve(location) ?: error("Invalid image redirect")
                    url = imageResponseUrl(next.toString(), origin)
                } else {
                    if (!response.isSuccessful) error("Failed to download generated image: ${response.code}")
                    val body = response.body
                    val source = body.source()
                    require(!source.request(36L * 1024 * 1024 + 1)) { "Downloaded image exceeds safe size" }
                    val mimeType = body.contentType()?.toString() ?: "image/png"
                    require(mimeType.substringBefore(';').lowercase() in setOf("image/png", "image/jpeg", "image/webp", "image/gif", "application/octet-stream")) {
                        "Image URL returned a non-image response"
                    }
                    return ImageGenerationItem(data = Base64.encode(source.readByteArray()), mimeType = mimeType)
                }
            }
        }
        error("Too many image redirects")
    }

    private fun File.imageMediaType(): String = when (extension.lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "image/png"
    }

    private fun String.toImageMimeType(): String = when (lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "image/png"
    }

    companion object {
        private val SUPPORTED_EDIT_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp")
    }
}
