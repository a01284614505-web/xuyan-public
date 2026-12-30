package me.rerere.rikkahub.service

import android.graphics.BitmapFactory
import androidx.core.net.toUri
import java.util.Base64
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.supportsImageSize
import me.rerere.ai.ui.ImageGenSize
import me.rerere.ai.ui.ImageGenerationItem
import me.rerere.ai.ui.ModelSnapshot
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Conversation
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ImageTarget(val model: Model, val provider: ProviderSetting.OpenAI) {
    val host = provider.baseUrl.toHttpUrlOrNull()?.host.orEmpty()
    val supportsSize = provider.supportsImageSize(model)
    val presetKey = "${provider.id}.${model.id}"
}

internal fun Settings.chatImageTarget(): ImageTarget? {
    val model = findModelById(imageGenerationModelId) ?: return null
    if (model.type != ModelType.IMAGE || model.modelId.isBlank() ||
        model.findProvider(providers, checkOverwrite = false)?.enabled != true
    ) return null
    val provider = model.findProvider(providers) as? ProviderSetting.OpenAI ?: return null
    if (!provider.enabled || provider.baseUrl.toHttpUrlOrNull() == null) return null
    return ImageTarget(model, provider)
}

internal data class ImagePreset(
    val style: String = "",
    val positive: String = "",
    val size: ImageGenSize = ImageGenSize.AUTO,
) {
    fun prompt(text: String, character: String = "", scene: String = "") =
        listOf(text, character, scene, style, positive).map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
}

internal class ImageChatChanged : Exception()
internal class InvalidImageResult : Exception()
internal data class StoredChatImage(val url: String, val discard: suspend () -> Unit)

internal suspend fun FilesManager.storeChatImage(bytes: ByteArray): StoredChatImage {
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
    if (info.outWidth <= 0 || info.outHeight <= 0) throw InvalidImageResult()
    val extension = when (info.outMimeType) {
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        else -> throw InvalidImageResult()
    }
    val saved = saveManagedFromBytes(FileFolders.UPLOAD, bytes, "generated.$extension", info.outMimeType)
    return StoredChatImage(getFile(saved).toUri().toString()) { delete(saved.id) }
}

// Hold a separate slot: finishing an image must never trigger the normal chat turn callbacks.
internal suspend fun ConversationSession.generateChatImage(
    expected: Conversation,
    target: ImageTarget,
    prompt: String,
    size: ImageGenSize,
    current: () -> Boolean,
    request: suspend (ImageGenerationParams) -> Flow<ImageGenerationItem>,
    persist: suspend (ByteArray) -> StoredChatImage,
) {
    require(prompt.isNotBlank() && (target.supportsSize || size == ImageGenSize.AUTO))
    if (!imageMutex.tryLock()) throw ImageChatChanged()
    val epoch = incarnation
    val context = currentCoroutineContext()
    fun authorized() = context.isActive && incarnation == epoch && current()
    var stored: StoredChatImage? = null
    var committed = false
    try {
        context.ensureActive()
        if (!isInitialized || !canStartNextTurn || submittingMessage != null ||
            inbox.state.value.items.isNotEmpty() || duplexUnread.value.isNotEmpty() ||
            state.value != expected || !authorized()
        ) throw ImageChatChanged()
        val model = target.model
        val params = ImageGenerationParams(
            model = model, prompt = prompt, size = size.value, numOfImages = 1,
            customHeaders = model.customHeaders,
            customBody = model.customBodies,
        )
        val item = request(params).filterNot { it.partial }.firstOrNull() ?: throw InvalidImageResult()
        context.ensureActive()
        if (!authorized() || state.value != expected) throw ImageChatChanged()
        if (item.data.isBlank() || item.data.length > 48 * 1024 * 1024) throw InvalidImageResult()
        val bytes = try {
            Base64.getDecoder().decode(item.data)
        } catch (_: IllegalArgumentException) {
            throw InvalidImageResult()
        }
        withContext(NonCancellable) { stored = persist(bytes) }
        context.ensureActive()
        val message = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Image(checkNotNull(stored).url)),
            modelId = model.id,
            modelSnapshot = ModelSnapshot(model.modelId, model.displayName),
        )
        appendDirect(expected, message, onCommitted = { committed = true }, authorized = ::authorized)
            ?: throw ImageChatChanged()
    } finally {
        imageMutex.unlock()
        if (!committed) withContext(NonCancellable) { stored?.discard?.invoke() }
    }
}
