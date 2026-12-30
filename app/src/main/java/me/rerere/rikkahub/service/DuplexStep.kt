package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import kotlin.uuid.Uuid

/** Null means sleep until a real incoming message; zero means natural bubble delay. */
internal data class DuplexNext(val delayMillis: Long? = null)

internal class DuplexStep {
    var observed: Set<Uuid> = emptySet()
    var next: DuplexNext = DuplexNext()
    // If an earlier run yielded at a tool boundary, preserve its complete tool/result
    // message and everything after it in the next request, even with a tiny context limit.
    var resumeAfterToolMessageId: Uuid? = null
    var yieldedToolMessageId: Uuid? = null

    fun hasIncomingInput(unread: Set<Uuid>, current: List<UIMessage>): Boolean =
        current.any { it.id in unread && it.id !in observed && it.role == MessageRole.USER && !it.isSynthetic }

    companion object {
        const val INSTRUCTION = """【续演实时对话】
你与用户正在像即时通讯软件一样双向聊天；用户可能在你写消息时发送新内容，下次请求会把已发送的新内容和真实历史一起提供给你。每次只决定是否发一条独立消息，不要把长文机械切成多条。
正文之后可另起一行附加一个控制标记：<xuyan:again/> 表示还有自然需要说的下一条；<xuyan:pause-10/> 表示等待约十秒后再判断是否补一句（支持 2 到 20 秒）；<xuyan:wait/> 表示等待新消息；<xuyan:silence/> 表示不发言。通常发一条后等待即可，不需要回应每一句，不要刷屏，也不要复述已经看见的消息。只有标记时不产生气泡。工具调用和审批保持原有格式。"""
    }
}

/** Keep all currently unread user messages and the completed tool/result boundary together,
 * including a normal-mode fallback after turning realtime off. Do not invent an ID that
 * is not present in the actual selected request history. */
internal fun protectedDuplexHistoryFrom(history: List<UIMessage>, unread: Set<Uuid>, toolBoundary: Uuid?): Uuid? {
    val firstUnread = history.indexOfFirst { it.id in unread && it.role == MessageRole.USER && !it.isSynthetic }
    val explicit = history.indexOfFirst { it.id == toolBoundary }
    val previous = history.getOrNull(firstUnread - 1)
    val recovered = if (previous != null && previous.let { message ->
        message.role == MessageRole.ASSISTANT && message.getTools().isNotEmpty() &&
            message.getTools().all { it.isExecuted } && message.parts.lastOrNull() is me.rerere.ai.ui.UIMessagePart.Tool
    }) firstUnread - 1 else -1
    return listOf(firstUnread, explicit, recovered).filter { it >= 0 }.minOrNull()?.let { history[it].id }
}
