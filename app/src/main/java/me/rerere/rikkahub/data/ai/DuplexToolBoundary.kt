package me.rerere.rikkahub.data.ai

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.limitContext
import me.rerere.ai.ui.withoutStaleContextCheckpoints
import kotlin.uuid.Uuid

/** Keep a just-completed tool/result and incoming user messages together at a duplex handoff.
 * The regular context window remains in effect elsewhere; the request budget guard still
 * applies to the full assembled request. Never restore content removed by access filters.
 */
internal fun List<UIMessage>.limitContextKeepingToolBoundary(limit: Int, from: Uuid?): List<UIMessage> {
    val history = withoutStaleContextCheckpoints()
    val limited = history.limitContext(limit)
    if (from == null || limited.any { it.id == from }) return limited
    val start = history.indexOfFirst { it.id == from }
    if (start < 0) return limited
    val checkpointIndex = history.indexOfLast { it.isContextCheckpoint }
    if (checkpointIndex >= start) return limited
    return listOfNotNull(history.getOrNull(checkpointIndex)) + history.subList(start, history.size)
}
