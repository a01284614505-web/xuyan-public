package me.rerere.ai.ui

import me.rerere.ai.core.MessageRole

/**
 * Single-run persistent mode does not retain every timing/clock/output item required
 * to continue its deadline. Replay only visible dialogue from marked prior assistant
 * messages, on a private request copy. Keep the complete local message for reading.
 */
fun UIMessage.withoutPersistentRunTransport(): UIMessage {
    if (role != MessageRole.ASSISTANT || !isPersistentReasoningRun) return this
    return copy(parts = parts.mapNotNull { part ->
        when {
            part is UIMessagePart.Reasoning -> null
            part is UIMessagePart.ServerTool && part.toolName.removeSuffix("_call") == "clock" -> null
            part is UIMessagePart.Tool && part.toolName.removeSuffix("_call") == "clock" -> null
            // Phase and transport metadata on a prior persistent assistant text
            // item may refer to a task we no longer have all opaque items for.
            part is UIMessagePart.Text -> part.copy(metadata = null)
            else -> part
        }
    })
}
