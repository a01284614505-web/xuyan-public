package me.rerere.rikkahub.service

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import kotlin.uuid.Uuid

internal const val DuplexIdleStatus = "实时对话 · 等待新消息"

/** Null means sleep until a real incoming message; zero means natural bubble delay. */
internal data class DuplexNext(val delayMillis: Long? = null)

internal class DuplexStep {
    var observed: Set<Uuid> = emptySet()
    var next: DuplexNext = DuplexNext()

    companion object {
        const val INSTRUCTION = """【续演实时对话】
你与用户正在像即时通讯软件一样双向聊天；用户可能在你写消息时发送新内容，下次请求会把已发送的新内容和真实历史一起提供给你。每次只决定是否发一条独立消息，不要把长文机械切成多条。
正文之后可另起一行附加一个控制标记：<xuyan:again/> 表示还有自然需要说的下一条；<xuyan:pause-10/> 表示等待约十秒后再判断是否补一句（支持 2 到 20 秒）；<xuyan:wait/> 表示等待新消息；<xuyan:silence/> 表示不发言。通常发一条后等待即可，不需要回应每一句，不要刷屏，也不要复述已经看见的消息。只有标记时不产生气泡。工具调用和审批保持原有格式。"""
    }
}

internal data class DuplexDelivery(val message: UIMessage?, val next: DuplexNext)

/** Accept only a terminal control marker from a realtime reply; default to waiting. */
private val duplexControl = Regex("""\s*<xuyan:(again|wait|silence|pause-([0-9]{1,3}))\s*/>\s*$""")

internal fun parseDuplexMessage(message: UIMessage): DuplexDelivery {
    val index = message.parts.indexOfLast { it is UIMessagePart.Text }
    val text = message.parts.getOrNull(index) as? UIMessagePart.Text
    val match = text?.let { duplexControl.find(it.text.withoutLegacyEnvelope(streaming = false)) }
    val next = when {
        match == null -> DuplexNext()
        match.groupValues[1] == "again" -> DuplexNext(0L)
        match.groupValues[1].startsWith("pause-") ->
            DuplexNext((match.groupValues[2].toLongOrNull() ?: 10L).coerceIn(2L, 20L) * 1000L)
        else -> DuplexNext()
    }
    val cleaned = cleanDuplexTextParts(message, streaming = false)
    val visible = cleaned.parts.any { part ->
        when (part) {
            is UIMessagePart.Text -> part.text.isNotBlank()
            is UIMessagePart.Reasoning -> false
            else -> true
        }
    }
    return DuplexDelivery(cleaned.takeIf { visible }, next)
}

/**
 * Streaming messages are cumulative snapshots, not deltas. Hide only the candidate
 * transport suffix until it is unambiguously ordinary prose; never drop a second
 * segment of an accidentally emitted legacy bubble envelope.
 */
internal fun previewDuplexMessage(message: UIMessage): UIMessage? =
    cleanDuplexTextParts(message, streaming = true).takeIf { it.parts.isNotEmpty() }

private val legacyBubbleTags = Regex("</?bubble>")
private val legacyBubblePrefixes = listOf("<bubble>", "</bubble>")
private val duplexPrefixes = listOf("<xuyan:again/>", "<xuyan:wait/>", "<xuyan:silence/>", "<xuyan:pause-")
private val pausePrefix = Regex("""<xuyan:pause-[0-9]{0,3}(?:\s*/?)?""")
private val actionPrefix = Regex("""<xuyan:(again|wait|silence)\s*/?""")

private fun String.withoutDuplexTail(streaming: Boolean): String {
    duplexControl.find(this)?.let { return substring(0, it.range.first).trimEnd() }
    val at = lastIndexOf('<')
    if (at < 0) return this
    val suffix = substring(at)
    // At finalization, keep standalone literal '<' etc. A truncated reserved
    // namespace is transport residue, not user-visible output.
    if (!streaming && !suffix.startsWith("<xuyan:")) return this
    if (duplexPrefixes.any { it.startsWith(suffix) } || pausePrefix.matches(suffix) || actionPrefix.matches(suffix)) {
        return substring(0, at).trimEnd()
    }
    return this
}

private fun String.withoutLegacyEnvelope(streaming: Boolean): String {
    val leading = trimStart()
    if ((streaming || leading.startsWith("<bubb")) && "<bubble>".startsWith(leading)) return ""
    if (!leading.startsWith("<bubble>")) return this
    val at = leading.lastIndexOf('<')
    val suffix = leading.substring(at)
    val body = if (legacyBubblePrefixes.any { it.startsWith(suffix) } &&
        suffix !in legacyBubblePrefixes) leading.substring(0, at) else leading
    return legacyBubbleTags.split(body).filter { it.isNotBlank() }.joinToString("\n\n")
}

private fun cleanDuplexTextParts(message: UIMessage, streaming: Boolean): UIMessage {
    val lastText = message.parts.indexOfLast { it is UIMessagePart.Text }
    val cleaned = message.parts.mapIndexedNotNull { i, part ->
        if (part !is UIMessagePart.Text) part else {
            val body = part.text.withoutLegacyEnvelope(streaming)
            val text = if (i == lastText) body.withoutDuplexTail(streaming) else body
            text.takeIf { it.isNotBlank() }?.let { part.copy(text = it) }
        }
    }
    return if (cleaned == message.parts) message else message.copy(parts = cleaned)
}

/**
 * A newer user message can be appended before the first model delta arrives.
 * Anchor the reply immediately after the request's last history node, so updates
 * keep the same position and provider tool/result pairs never straddle user input.
 * Do not resurrect a reply into a branch whose anchor was deleted.
 */
internal fun Conversation.upsertDuplexReply(nodeId: Uuid, anchorNodeId: Uuid?, message: UIMessage): Conversation {
    if (messageNodes.any { it.id == nodeId }) return upsertMessage(nodeId, message)
    val anchor = if (anchorNodeId == null) -1 else messageNodes.indexOfFirst { it.id == anchorNodeId }
    if (anchorNodeId != null && anchor == -1) return this
    val appended = upsertMessage(nodeId, message)
    return appended.copy(messageNodes = messageNodes.take(anchor + 1) + appended.messageNodes.last() +
        messageNodes.drop(anchor + 1))
}

/** Remove only this turn's transient reasoning preview for a deliberate silent turn. */
internal fun Conversation.removeDuplexPreview(nodeId: Uuid, messageId: Uuid): Conversation =
    copy(messageNodes = messageNodes.mapNotNull { node ->
        if (node.id != nodeId) node else {
            val index = node.messages.indexOfFirst { it.id == messageId }
            if (index < 0) node else {
                val remaining = node.messages.filterIndexed { i, _ -> i != index }
                if (remaining.isEmpty()) null else node.copy(messages = remaining,
                    selectIndex = (node.selectIndex - if (node.selectIndex >= index) 1 else 0).coerceIn(remaining.indices))
            }
        }
    })

/** Queue ordering is intentionally independent of API/tool progress and Android SDK. */
internal fun canDeliverDuplexInput(
    realtime: Boolean, running: Boolean, awaitingApproval: Boolean, queueHasMessages: Boolean,
): Boolean = realtime && (running || awaitingApproval) && !queueHasMessages

/** The next provider request starts by completing this original tool-bearing assistant. */
internal fun Conversation.approvalResumeHistory(nodeId: Uuid): List<UIMessage> {
    val index = messageNodes.indexOfFirst { it.id == nodeId }
    check(index >= 0) { "Approval reply node missing" }
    return currentMessages.take(index + 1)
}
