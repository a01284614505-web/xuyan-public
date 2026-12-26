package me.rerere.rikkahub.data.ai.transformers

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * Legacy compatibility fallback. Request assembly now uses DeferredAttachmentContext with
 * a conversation-scoped local reader. A caller lacking that scope must not parse or inject
 * the original document and must not expose a workspace path.
 */
@Deprecated("Use DeferredAttachmentContext in ChatRequestFactory")
object DocumentAsPromptTransformer : InputMessageTransformer {
    override suspend fun transform(ctx: TransformerContext, messages: List<UIMessage>): List<UIMessage> =
        messages.map { message ->
            message.copy(parts = message.parts.map { part ->
                if (part is UIMessagePart.Document) UIMessagePart.Text(
                    "[Deferred attachment: ${part.fileName.take(160)}. This request has no scoped attachment reader.]"
                ) else part
            })
        }
}
