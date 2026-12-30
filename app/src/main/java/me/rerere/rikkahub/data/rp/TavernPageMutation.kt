package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import kotlin.uuid.Uuid

/** Executable page output is always an inert transaction proposal until the selected-floor gate accepts it. */
data class TavernPageMutation(val chat: JsonObject? = null, val message: JsonObject? = null, val statData: JsonObject? = null) {
    companion object {
        internal fun parse(raw: JsonObject): TavernPageMutation {
            require(raw.isNotEmpty() && raw.keys.all { it in setOf("chat", "message", "statData") })
            fun obj(name: String) = raw[name]?.let { it as? JsonObject ?: error("Invalid page variable scope") }
            return TavernPageMutation(obj("chat"), obj("message"), obj("statData"))
        }
    }
}

/** Same floor, same selected branch, same reviewed RP settings. Never trust IDs alone. */
internal fun Conversation.matchesTavernPage(expected: Conversation, source: Uuid): Boolean =
    id == expected.id && config?.rp == expected.config?.rp && currentMessages == expected.currentMessages &&
        config?.rp?.let { it.enabled && it.extensions.interactiveHtml } == true &&
        currentMessages.lastOrNull()?.let { it.id == source && it.role == MessageRole.ASSISTANT &&
            !it.isContextCheckpoint && (!it.isSynthetic || it.isRpOpening) } == true && !isAwaitingToolApproval

internal fun Conversation.applyTavernPageMutation(source: Uuid, mutation: TavernPageMutation): Conversation {
    val cfg = requireNotNull(config)
    val rp = requireNotNull(cfg.rp)
    require(matchesTavernPage(this, source))
    val history = rp.tavernHistory(currentMessages)
    val floor = messageNodes.last()
    val msg = floor.currentMessage
    require(history.messages.lastOrNull()?.id == source.toString())
    mutation.statData?.let { RpMvu.validateInteractiveState(rp, it) }
    mutation.chat?.let(TavernRuntime::validateScope)
    mutation.message?.let {
        require(it.keys.none { key -> key in setOf("stat_data", "display_data", "delta_data", "initialized_lorebooks") })
        TavernRuntime.validateScope(it)
    }
    val state = rp.tavernState(currentMessages)
    val next = state.copy(variables = state.variables.toMutableMap().apply {
        mutation.chat?.let { put("chat", it) }
        mutation.message?.let { put("message:$source", it) }
    })
    require(next.variables.values.sumOf { it.toString().encodeToByteArray().size.toLong() } <= 256 * 1024L)
    val updated = if (mutation.statData != null) upsertMessage(floor.id, msg.copy(rpMvuInteractiveState = mutation.statData, rpMvuInteractiveAfterBlocks = msg.rpMvuUpdates.size)) else this
    val nextRp = if (mutation.chat != null || mutation.message != null)
        rp.withTavernCheckpoint(history, history.messages.size, next) else rp
    return updated.copy(config = cfg.copy(rp = nextRp))
}
