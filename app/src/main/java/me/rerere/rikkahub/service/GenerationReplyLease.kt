package me.rerere.rikkahub.service

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import kotlin.uuid.Uuid

/** Selected-version write lease for a real provider reply. Never selects a late candidate
 * after an edit, deletion or branch selection. Metadata-only changes do not invalidate it. */
internal class GenerationReplyLease(
    initial: Conversation,
    private val nodeId: Uuid,
    history: List<UIMessage>,
    continuedMessageId: Uuid?,
    private val duplex: Boolean = false,
    private val anchorNodeId: Uuid? = null,
) {
    private data class Revision(val id: Uuid, val parts: List<me.rerere.ai.ui.UIMessagePart>)
    private fun UIMessage.revision() = Revision(id, parts)
    private val prefix = (if (continuedMessageId != null && history.lastOrNull()?.id == continuedMessageId)
        history.dropLast(1) else history).map { it.revision() }
    private var current = initial.messageNodes.firstOrNull { it.id == nodeId }?.currentMessage?.revision()
    private var existing = current != null
    private val initiallyExisting = existing

    private fun matches(latest: Conversation): Boolean {
        val index = latest.messageNodes.indexOfFirst { it.id == nodeId }
        if (existing) {
            if (index < 0 || latest.messageNodes[index].currentMessage.revision() != current) return false
            return latest.currentMessages.take(index).map { it.revision() } == prefix
        }
        if (index >= 0) return false
        if (duplex) {
            val anchor = anchorNodeId?.let { id -> latest.messageNodes.indexOfFirst { it.id == id } } ?: -1
            if (anchorNodeId != null && anchor < 0) return false
            return latest.currentMessages.take(anchor + 1).map { it.revision() } == prefix
        }
        // A normal reply cannot be inserted after a user's newer selected message.
        return latest.currentMessages.map { it.revision() } == prefix
    }

    fun write(latest: Conversation, reply: UIMessage): Conversation? {
        if (!matches(latest)) return null
        val updated = if (duplex) latest.upsertDuplexReply(nodeId, anchorNodeId, reply)
            else latest.upsertMessage(nodeId, reply)
        val installed = updated.messageNodes.firstOrNull { it.id == nodeId }?.currentMessage ?: return null
        if (installed.id != reply.id || installed.parts != reply.parts) return null
        current = installed.revision()
        existing = true
        return updated
    }

    fun removePreview(latest: Conversation, messageId: Uuid): Conversation? {
        if (!existing) return latest
        if (!matches(latest) || current?.id != messageId) return null
        // An approval/continuation can be silent but still contain durable tool results.
        // Never remove a reply that already existed before this logical request.
        if (initiallyExisting) return latest
        val updated = latest.removeDuplexPreview(nodeId, messageId)
        val remaining = updated.messageNodes.firstOrNull { it.id == nodeId }?.currentMessage
        current = remaining?.revision()
        existing = remaining != null
        return updated
    }
}

internal fun sameSelectedReplyHistory(before: List<UIMessage>, after: List<UIMessage>): Boolean =
    before.size == after.size && before.zip(after).all { (a, b) -> a.id == b.id && a.parts == b.parts }
