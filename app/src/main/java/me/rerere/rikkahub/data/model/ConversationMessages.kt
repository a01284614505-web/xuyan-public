package me.rerere.rikkahub.data.model

import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.finishPendingTools
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * 删除一条消息：节点里没有别的分支时整个节点一起删掉，否则选中的分支向前收拢。
 * 消息不存在时返回 null。
 */
internal fun Conversation.deleteMessage(messageId: Uuid): Conversation? {
    val targetNodeIndex = messageNodes.indexOfFirst { node -> node.messages.any { it.id == messageId } }
    if (targetNodeIndex == -1) return null

    val updatedNodes = messageNodes.mapIndexedNotNull { index, node ->
        if (index != targetNodeIndex) return@mapIndexedNotNull node
        val nextMessages = node.messages.filterNot { it.id == messageId }
        if (nextMessages.isEmpty()) return@mapIndexedNotNull null
        val selectedId = node.messages.getOrNull(node.selectIndex)?.id
        val preservedIndex = nextMessages.indexOfFirst { it.id == selectedId }
        // Deleting a different variant must not switch the selected identity.
        node.copy(messages = nextMessages, selectIndex = if (preservedIndex >= 0) preservedIndex
            else node.selectIndex.coerceIn(nextMessages.indices))
    }
    // Migrate older compact forks which stored their only baseline on the first summary.
    val legacy = currentMessages.firstOrNull()?.takeIf { it.id == messageId && it.isContextCheckpoint }
        ?.rpCompactBaseline
    val migrated = config?.let {
        if (legacy != null && it.rp.compactMvuBaseline == null) it.copy(rp = it.rp.copy(compactMvuBaseline = legacy))
        else it
    }
    val changed = copy(messageNodes = updatedNodes, config = migrated)
    val originalNode = messageNodes[targetNodeIndex]
    if (originalNode.currentMessage.id != messageId) return changed
    val removedNode = updatedNodes.none { it.id == originalNode.id }
    return changed.invalidateStoryCheckpointsFrom(targetNodeIndex + if (removedNode) 0 else 1)
}

/**
 * 用 [parts] 替换消息的内容，作为原节点的新分支；压缩检查点原地改写。消息不存在时原样返回。
 */
internal fun Conversation.editMessage(messageId: Uuid, parts: List<UIMessagePart>): Conversation {
    val node = getMessageNodeByMessageId(messageId) ?: return this
    val original = node.messages.first { it.id == messageId }
    val edited = if (original.isContextCheckpoint) {
        // 摘要原地改写：新建分支会丢掉检查点标记，删除摘要时还会露出旧版本。
        original.copy(parts = parts)
    } else {
        UIMessage(
            role = node.role,
            parts = parts,
            // 编辑的是原消息的内容，来源仍是生成它的模型
            modelId = original.modelId,
            modelSnapshot = original.modelSnapshot,
            storySources = if (config?.rp?.enabled == true) listOf(original.id) else emptyList(),
        )
    }
    return upsertMessage(node.id, edited)
}

/** 设置消息的翻译，[translation] 为 null 时清除；消息不存在时原样返回 */
internal fun Conversation.withTranslation(messageId: Uuid, translation: String?): Conversation {
    val node = getMessageNodeByMessageId(messageId) ?: return this
    return upsertMessage(node.id, node.messages.first { it.id == messageId }.copy(translation = translation))
}

/** 切换节点选中的分支，调用方负责校验节点和下标 */
internal fun Conversation.selectBranch(nodeId: Uuid, selectIndex: Int, expectedMessageId: Uuid? = null): Conversation {
    val node = messageNodes.firstOrNull { it.id == nodeId } ?: return this
    if (selectIndex !in node.messages.indices || selectIndex == node.selectIndex ||
        (expectedMessageId != null && node.messages[selectIndex].id != expectedMessageId)) return this
    return copy(messageNodes = messageNodes.map {
        if (it.id == nodeId) it.copy(selectIndex = selectIndex) else it
    }).syncRpOpeningSelection().invalidateStoryCheckpointsFrom(messageNodes.indexOf(node) + 1)
}

internal fun Conversation.withNodeFavorite(nodeId: Uuid, favorite: Boolean): Conversation = copy(
    messageNodes = messageNodes.map { node ->
        if (node.id == nodeId) node.copy(isFavorite = favorite) else node
    }
)

internal data class PendingCall(val nodeId: Uuid, val messageId: Uuid, val tool: UIMessagePart.Tool)

internal fun Conversation.pendingCall(callId: String): PendingCall? {
    if (callId.isBlank()) return null
    var match: PendingCall? = null
    for (node in messageNodes) {
        val message = node.currentMessage
        for (tool in message.getTools()) {
            if (!tool.isPending || tool.toolCallId != callId) continue
            if (match != null || message.getTools().count { it.toolCallId == callId } != 1) return null
            match = PendingCall(node.id, message.id, tool)
        }
    }
    return match
}

internal fun Conversation.withToolApproval(toolCallId: String, approvalState: ToolApprovalState): Conversation? {
    val target = pendingCall(toolCallId) ?: return null
    return copy(
        messageNodes = messageNodes.map { node ->
            if (node.id != target.nodeId) return@map node
            node.copy(messages = node.messages.mapIndexed { index, message ->
                if (index != node.selectIndex) return@mapIndexed message
                message.copy(parts = message.parts.map { part ->
                    if (part is UIMessagePart.Tool && part === target.tool) {
                        part.copy(approvalState = approvalState)
                    } else {
                        part
                    }
                })
            })
        }
    )
}

/**
 * 生成被停止时，为正在执行的助手消息补上尚未完成的工具取消结果。
 * 实时聊天中后面可能已有用户消息；不要因此放弃工具调用或删除整个助手回复。
 * 没有需要补的工具时返回 null。
 */
internal fun Conversation.cancelInterruptedTools(replyMessageId: Uuid? = null): Conversation? {
    val activeNode = replyMessageId?.let(::getMessageNodeByMessageId)
    val node = activeNode ?: messageNodes.lastOrNull {
        it.role == me.rerere.ai.core.MessageRole.ASSISTANT && !it.currentMessage.isRpDirection
    } ?: return null
    val message = activeNode?.messages?.firstOrNull { it.id == replyMessageId } ?: node.currentMessage
    val updatedMessage = message.finishPendingTools(::cancelToolByUser)
    if (updatedMessage === message) return null
    return upsertMessage(node.id, updatedMessage)
}

private fun cancelToolByUser(tool: UIMessagePart.Tool): UIMessagePart.Tool = tool.copy(
    output = listOf(
        UIMessagePart.Text(
            """{"status":"cancelled","error":"Generation cancelled by user before tool execution completed."}"""
        )
    ),
    // 执行到一半被停止的工具，耗时算到取消为止
    finishedAt = tool.finishedAt ?: tool.startedAt?.let { Clock.System.now() },
)

/** Commit against the current session. A stale sheet must not restore removed attempts. */
internal fun Conversation.saveStoryDraft(
    node: MessageNode,
    text: String,
    sources: List<Uuid>,
): Conversation {
    require(config?.rp?.enabled == true && text.isNotBlank() && sources.isNotEmpty())
    val current = messageNodes.first { it.id == node.id }
    require(current.messages == node.messages && current.selectIndex == node.selectIndex)
    require(current.role == me.rerere.ai.core.MessageRole.ASSISTANT)
    require(sources.all { id ->
        current.messages.any { it.id == id && !it.isContextCheckpoint && !it.isRpOpening && it.role == current.role }
    })
    return upsertMessage(
        current.id,
        UIMessage(role = current.role, parts = listOf(UIMessagePart.Text(text)), storySources = sources.distinct())
    )
}
