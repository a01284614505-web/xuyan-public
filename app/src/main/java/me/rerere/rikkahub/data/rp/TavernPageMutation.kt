package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import kotlin.uuid.Uuid

/** Native outcome distinguishes durable configuration from choice admission. */
internal enum class TavernPageSubmitOutcome {
    REJECTED, SAVED, QUEUED, SAVED_AND_QUEUED, SAVED_BUT_CHOICE_NOT_QUEUED;
    companion object {
        // Called only after a durable save. There is deliberately no mutation callback here.
        fun afterSave(hasChoice: Boolean, enqueue: () -> Boolean): TavernPageSubmitOutcome {
            if (!hasChoice) return SAVED
            val queued = try {
                enqueue()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            return if (queued) SAVED_AND_QUEUED else SAVED_BUT_CHOICE_NOT_QUEUED
        }
    }

    val accepted: Boolean get() = this != REJECTED
    val queued: Boolean get() = this == QUEUED || this == SAVED_AND_QUEUED
    val feedback: String get() = when (this) {
        REJECTED -> "操作未提交，请检查授权和当前楼层"
        SAVED -> "页面修改已保存"
        QUEUED -> "剧情选择已入队"
        SAVED_AND_QUEUED -> "页面修改已保存，剧情选择已入队"
        SAVED_BUT_CHOICE_NOT_QUEUED -> "修改已保存，剧情选择未入队。请只发送选择，勿重复修改"
    }
}

/** Executable page output is always an inert transaction proposal until the selected-floor gate accepts it. */
data class TavernPageMutation(val chat: JsonObject? = null, val message: JsonObject? = null, val statData: JsonObject? = null, val preset: JsonObject? = null) {
    companion object {
        internal fun parse(raw: JsonObject): TavernPageMutation {
            require(raw.isNotEmpty() && raw.keys.all { it in setOf("chat", "message", "statData", "preset") })
            fun obj(name: String) = raw[name]?.let { it as? JsonObject ?: error("Invalid page variable scope") }
            return TavernPageMutation(obj("chat"), obj("message"), obj("statData"), obj("preset"))
        }
    }
}

/** Same floor, same selected branch, same reviewed RP settings. Never trust IDs alone. */
internal fun Conversation.matchesTavernPage(expected: Conversation, source: Uuid): Boolean =
    id == expected.id && createAt == expected.createAt && assistantId == expected.assistantId && config?.rp == expected.config?.rp && currentMessages == expected.currentMessages &&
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
    val preset = mutation.preset?.let {
        require(rp.extensions.tavernPagePresetConversation == id.toString()) { "当前会话未授权互动页面修改预设" }
        requireNotNull(TavernPresetBridge.pageSnapshot(rp, id.toString()))
        TavernPresetBridge.apply(rp.preset ?: basicRpPreset(), it)
    }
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
    val checkpointRp = if (mutation.chat != null || mutation.message != null)
        rp.withTavernCheckpoint(history, history.messages.size, next) else rp
    val nextRp = preset?.let { TavernPresetBridge.install(checkpointRp, it) } ?: checkpointRp
    return updated.copy(config = cfg.copy(rp = nextRp))
}
