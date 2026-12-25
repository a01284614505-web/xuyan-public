package me.rerere.rikkahub.data.ai

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

// Be conservative: match known web lookup names, not arbitrary MCP names containing "search".
private val localWebLookupNames = setOf("search_web", "scrape_web", "read_search_result")
private val serverWebLookupNames = setOf("web_search", "web_fetch", "google_search", "url_context")

/**
 * Projects a history for the provider only. The last user turn, including any in-progress
 * tool loop, stays intact. A new user message closes the preceding history for this purpose.
 * Keep the original part objects (including text and citations) for everything not removed.
 */
@Suppress("DEPRECATION") // Older imported histories can still contain split call/result parts.
internal fun List<UIMessage>.withoutHistoricalWebLookups(
    activeTurn: Int = indexOfLast { it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint },
): List<UIMessage> {
    if (activeTurn <= 0) return this
    val history = subList(0, activeTurn)
    // Imported tools may reuse IDs in later turns. Only infer a missing name from its own pair.
    val pending = mutableMapOf<String, UIMessagePart.ToolCall>()
    val inferred = java.util.IdentityHashMap<UIMessagePart, Boolean>()
    for (message in history) {
        if (message.role == MessageRole.USER) pending.clear()
        if (message.role != MessageRole.ASSISTANT && message.role != MessageRole.TOOL) continue
        for (part in message.parts) {
            when (part) {
                is UIMessagePart.ToolCall -> if (part.toolCallId.isNotBlank()) pending[part.toolCallId] = part
                is UIMessagePart.ToolResult -> {
                    val call = pending.remove(part.toolCallId) ?: continue
                    if (call.toolName in localWebLookupNames && part.toolName.isBlank()) inferred[part] = true
                    if (part.toolName in localWebLookupNames && call.toolName.isBlank()) inferred[call] = true
                }
                else -> Unit
            }
        }
    }

    return buildList(size) {
        for (message in history) {
            // Never alter an actual user or system message.
            if (message.role == MessageRole.USER || message.role == MessageRole.SYSTEM) {
                add(message)
                continue
            }
            val kept = message.parts.filterNot {
                when (it) {
                    UIMessagePart.Search -> true
                    is UIMessagePart.Tool -> it.toolName in localWebLookupNames
                    is UIMessagePart.ServerTool -> it.toolName.lowercase().removeSuffix("_call") in serverWebLookupNames
                    is UIMessagePart.ToolCall -> it.toolName in localWebLookupNames || inferred.containsKey(it)
                    is UIMessagePart.ToolResult -> it.toolName in localWebLookupNames || inferred.containsKey(it)
                    else -> false
                }
            }
            when {
                kept.size == message.parts.size -> add(message)
                kept.isNotEmpty() -> add(message.copy(parts = kept))
                // Tool-only protocol envelopes have nothing left to send.
            }
        }
        addAll(this@withoutHistoricalWebLookups.subList(activeTurn, this@withoutHistoricalWebLookups.size))
    }
}

// Keep the original node boundary. Taking the prefix first can make a closed lookup look live.
internal fun List<UIMessage>.compressionSource(endExclusive: Int): List<UIMessage> {
    val prefix = take(endExclusive)
    val closed = drop(endExclusive).any { it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint }
    return if (closed) prefix.withoutHistoricalWebLookups(activeTurn = prefix.size) else prefix
}
