package me.rerere.ai.provider

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.util.mergeCustomBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A declarative capability, not guessed from the name of an intermediary or its model. */
fun ProviderSetting.OpenAI.supportsImageSize(model: Model): Boolean =
    model.imageSizeSupported ?: baseUrl.toHttpUrlOrNull()?.host?.let {
        it != "x.ai" && !it.endsWith(".x.ai")
    } ?: false

fun ProviderSetting.OpenAI.editsViaImageGenerations(model: Model): Boolean =
    model.imageEditViaGenerations ?: (baseUrl.toHttpUrlOrNull()?.host == "openrouter.ai")

/** Relative API suffix only. Never let a model/template redirect a credential to another origin. */
fun isOpenAiEndpointPath(path: String): Boolean =
    path.length in 2..256 && path.startsWith("/") && !path.startsWith("//") &&
        path.split('/').drop(1).all { it.isNotEmpty() && it != "." && it != ".." &&
            it.all { c -> c.isLetterOrDigit() || c in "-_." } }

fun ProviderSetting.OpenAI.imageEndpoint(edit: Boolean = false): HttpUrl {
    val base = baseUrl.toHttpUrlOrNull() ?: error("Invalid OpenAI-compatible base URL")
    require(base.username.isEmpty() && base.password.isEmpty() && base.fragment == null)
    val path = if (edit) imageEditsPath else imageGenerationsPath
    require(isOpenAiEndpointPath(path)) { "Image endpoint must be a relative API path" }
    return base.newBuilder().encodedPath(base.encodedPath.trimEnd('/') + path).build()
}

/** Shared by chat image generation and the dedicated image screen. */
internal fun ProviderSetting.OpenAI.imageGenerationBody(params: ImageGenerationParams): JsonObject {
    require(params.model.modelId.isNotBlank() && params.prompt.isNotBlank())
    require(params.numOfImages in 1..4) { "Image count must be between 1 and 4" }
    val body = params.customBody.filterNot { it.key == "size" &&
        (!supportsImageSize(params.model) || params.size.isNotBlank() && !params.size.equals("auto", true)) }
    require(body.none { it.key.lowercase() in setOf("model", "prompt", "n") }) {
        "Image model, prompt and image count are selected in the UI, not overridden by custom parameters"
    }
    return buildJsonObject {
        put("model", params.model.modelId)
        put("prompt", params.prompt)
        put("n", params.numOfImages)
        if (supportsImageSize(params.model) && params.size.isNotBlank() && !params.size.equals("auto", true)) put("size", params.size)
    }.mergeCustomBody(body)
}

/** Resolve signed CDN or same-origin relay URLs without allowing another cleartext origin. */
internal fun imageResponseUrl(raw: String, origin: HttpUrl): HttpUrl {
    val url = origin.resolve(raw) ?: error("Invalid image URL")
    require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
    val sameOrigin = url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port
    require(sameOrigin || url.isHttps) { "External image URL must use HTTPS" }
    return url
}
