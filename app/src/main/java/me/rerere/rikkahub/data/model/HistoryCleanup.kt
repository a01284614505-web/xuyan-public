package me.rerere.rikkahub.data.model

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart

/** Two explicit local history operations; these are not request-time filters. */
enum class HistoryCleanupKind { TOOLS, SEARCH }

internal data class HistoryCleanupResult(val conversation: Conversation, val removedParts: Int)

private val webLocalNames = setOf("search_web", "scrape_web")
private val webServerNames = setOf("web_search", "web_fetch", "google_search", "url_context")

/**
 * Keep node IDs, message IDs, selected version, citations and text unchanged.
 * A tool-only version becomes an empty envelope (providers skip empty inputs);
 * this intentionally retains the ID used by branch, favorite and provenance links.
 * Never infer search tools from substring matching (e.g. an MCP file search).
 */
@Suppress("DEPRECATION")
internal fun Conversation.cleanHistory(kind: HistoryCleanupKind): HistoryCleanupResult {
    var removed = 0
    // Legacy split records are normally migrated at load time. If they survive
    // in imported versions, only remove verified pairs within the same turn.
    fun legacyNames(nodes: List<MessageNode>): Map<String, List<String>> {
        val calls = mutableMapOf<String, MutableList<String>>()
        val results = mutableMapOf<String, MutableList<String>>()
        nodes.flatMap { it.messages }.filter {
            it.role == MessageRole.ASSISTANT || it.role == MessageRole.TOOL
        }.flatMap { it.parts }.forEach { part ->
            when (part) {
                is UIMessagePart.ToolCall -> if (part.toolCallId.isNotBlank()) {
                    calls.getOrPut(part.toolCallId) { mutableListOf() }.add(part.toolName)
                }
                is UIMessagePart.ToolResult -> if (part.toolCallId.isNotBlank()) {
                    results.getOrPut(part.toolCallId) { mutableListOf() }.add(part.toolName)
                }
                else -> Unit
            }
        }
        return calls.keys.intersect(results.keys).mapNotNull { id ->
            val call = calls.getValue(id)
            val result = results.getValue(id)
            // Ambiguous reused identifiers/versions are not a verified pair.
            if (call.size != 1 || result.size != 1) return@mapNotNull null
            val names = (call + result).filter(String::isNotBlank).distinct()
            if (names.size > 1) null else id to names
        }.toMap()
    }

    val groups = mutableListOf<MutableList<MessageNode>>()
    for (node in messageNodes) {
        if (groups.isEmpty() || node.role == MessageRole.USER || node.role == MessageRole.SYSTEM) {
            groups.add(mutableListOf())
        }
        groups.last().add(node)
    }
    val cleaned = groups.flatMap { group ->
        val legacy = legacyNames(group)
        fun removeLegacy(id: String): Boolean = legacy[id]?.let {
            kind == HistoryCleanupKind.TOOLS || it.singleOrNull() in webLocalNames
        } ?: false
        group.map { node ->
            val messages = node.messages.map { message ->
                if (message.role != MessageRole.ASSISTANT && message.role != MessageRole.TOOL) return@map message
                val kept = message.parts.filterNot { part ->
                    when (part) {
                        UIMessagePart.Search -> kind == HistoryCleanupKind.SEARCH
                        is UIMessagePart.Tool -> part.isExecuted && (
                            kind == HistoryCleanupKind.TOOLS || part.toolName in webLocalNames
                        )
                        is UIMessagePart.ServerTool -> part.isFinished && (
                            kind == HistoryCleanupKind.TOOLS ||
                                part.toolName.lowercase().removeSuffix("_call") in webServerNames
                        )
                        is UIMessagePart.ToolCall -> removeLegacy(part.toolCallId)
                        is UIMessagePart.ToolResult -> removeLegacy(part.toolCallId)
                        else -> false
                    }
                }
                removed += message.parts.size - kept.size
                if (kept == message.parts) message else message.copy(parts = kept)
            }
            if (messages == node.messages) node else node.copy(messages = messages)
        }
    }
    return HistoryCleanupResult(
        if (removed == 0) this else copy(messageNodes = cleaned),
        removed,
    )
}
