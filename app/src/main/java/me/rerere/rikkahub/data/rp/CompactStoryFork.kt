package me.rerere.rikkahub.data.rp

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation

/** Re-key only committed state on the selected prefix. Never copy later or sibling events. */
internal fun Conversation.restoreCompactStory(prefix: List<UIMessage>): Conversation {
    val snapshot = config ?: return this
    val retained = currentMessages
    val selected = prefix + retained
    val rp = snapshot.rp.tavernFork(selected)
    val original = rp.tavernHistory(selected)
    val shortened = rp.tavernHistory(retained)
    val removed = original.messages.size - shortened.messages.size
    val lines = shortened.lineages
    val scripts = rp.extensions.tavernCheckpoints
    val macros = rp.extensions.presetMacroCheckpoints
    val rebased = rp.copy(extensions = rp.extensions.copy(
        tavernCheckpoints = (listOfNotNull(scripts.filter { it.length <= removed }.maxByOrNull { it.length }) +
            scripts.filter { it.length > removed }).map {
            val n = (it.length - removed).coerceAtLeast(0)
            it.copy(length = n, lineage = lines[n], parentLineage = lines.getOrNull(n - 1))
        },
        presetMacroCheckpoints = (listOfNotNull(macros.filter { it.length <= removed }.maxByOrNull { it.length }) +
            macros.filter { it.length > removed }).map {
            val n = (it.length - removed).coerceAtLeast(0)
            // A pending continuation's old reply is only valid via the validated parent and digest.
            val direct = original.lineages[it.length] == it.lineage
            it.copy(length = n, lineage = if (direct || n == 0) lines[n] else it.lineage,
                parentLineage = lines.getOrNull(n - 1).orEmpty())
        },
    ))
    val baseline = if (rp.extensions.mvu.enabled) {
        RpMvu.replay(rp.copy(enabled = true), prefix).currentData
    } else rp.compactMvuBaseline ?: prefix.firstOrNull()?.rpCompactBaseline
    return copy(config = snapshot.copy(rp = rebased.copy(compactMvuBaseline = baseline)), messageNodes = messageNodes.mapIndexed { index, node ->
        val message = node.currentMessage
        val pending = message.rpPresetMacroPending
        val updated = when {
            index == 0 -> message.copy(rpCompactBaseline = null)
            pending != null && pending.anchorLength >= removed &&
                original.lineages.getOrNull(pending.anchorLength) == pending.anchorLineage -> {
                val n = pending.anchorLength - removed
                message.copy(rpPresetMacroPending = pending.copy(anchorLength = n, anchorLineage = lines[n]))
            }
            else -> message
        }
        node.copy(messages = listOf(updated), selectIndex = 0)
    })
}
