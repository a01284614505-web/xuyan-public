package me.rerere.rikkahub.data.model

import kotlin.uuid.Uuid

@kotlinx.serialization.Serializable
data class StoryFork(
    val parent: Uuid,
    val node: Uuid,
    val version: Uuid,
    val floor: Int,
    val variant: Int,
)

private val forkTitleSuffixRegex = Regex("""\((\d+)\)$""")

internal fun forkConversationTitle(sourceTitle: String, existingTitles: Set<String>): String {
    // 源标题已带 (N) 后缀时递增序号，避免多次 fork 后叠加成 xxx(1)(1)(1)
    val suffix = forkTitleSuffixRegex.find(sourceTitle)
    val baseTitle = suffix?.let { sourceTitle.removeRange(it.range) } ?: sourceTitle
    val start = suffix?.groupValues?.get(1)?.toIntOrNull()?.plus(1) ?: 1
    return generateSequence(start) { it + 1 }
        .map { "$baseTitle($it)" }
        .first { it !in existingTitles }
}

internal fun Conversation.compactStart(messageId: Uuid): Int {
    val end = messageNodes.indexOfFirst { it.currentMessage.id == messageId }
    return (end downTo 1).firstOrNull { index ->
        val message = messageNodes[index].currentMessage
        message.isContextCheckpoint && !message.contextCheckpointStale &&
            message.parts.filterIsInstance<me.rerere.ai.ui.UIMessagePart.Text>().any { it.text.isNotBlank() }
    } ?: -1
}

/**
 * 从开头复制到 [messageId] 所在的节点（含），得到一个新会话；没有这条消息时返回 null。
 *
 * 继承助手、系统提示词、提示词注入、会话配置、工作目录和文件夹，标题在 [existingTitles] 中顺延编号。
 * 节点换新 id；本地附件经 [copyFile] 复制一份，两个会话之后各删各的文件，互不影响。
 */
internal fun Conversation.fork(
    messageId: Uuid,
    existingTitles: Set<String>,
    compact: Boolean = false,
    copyFile: (url: String) -> String,
): Conversation? {
    val nodeIndex = messageNodes.indexOfFirst { node -> node.messages.any { it.id == messageId } }
    if (nodeIndex == -1) return null
    val start = if (compact) compactStart(messageId) else 0
    if (start < 0) return null
    val base = messageNodes[nodeIndex]
    val variant = base.messages.indexOfFirst { it.id == messageId }
    val story = isolatedStory
    val snapshot = if (story) config?.copy(
        storyFork = StoryFork(id, base.id, messageId, nodeIndex + 1, variant + 1),
        rpOpeningConsumed = true,
    ) else config
    return Conversation(
        id = Uuid.random(),
        assistantId = assistantId,
        title = forkConversationTitle(title, existingTitles),
        messageNodes = messageNodes.subList(start, nodeIndex + 1).mapIndexed { offset, node ->
            val index = start + offset
            val versions = when {
                !story -> node.messages
                index == nodeIndex -> listOf(node.messages[variant])
                else -> listOf(node.currentMessage)
            }
            node.copy(
                id = Uuid.random(),
                selectIndex = if (story) 0 else node.selectIndex,
                messages = versions.map { message ->
                    message.copy(parts = message.parts.map { it.mapLocalFileUrls(copyFile) })
                },
            )
        },
        customSystemPrompt = customSystemPrompt,
        modeInjectionIds = modeInjectionIds,
        lorebookIds = lorebookIds,
        config = snapshot,
        workspaceCwd = workspaceCwd,
        folderId = folderId,
    )
}
