package me.rerere.rikkahub.service

import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getStoredAssistantOf
import me.rerere.rikkahub.data.model.withAssistantUpdate
import me.rerere.rikkahub.data.model.withoutConversationFields

/** Keep setting dialogs alive for ordinary configuration/history updates, not ID reuse. */
internal fun Conversation.chatMetadataOwnerKey() = Triple(id, createAt, assistantId)

/** A displayed editor may survive delete, undo, or moving the chat to another assistant. */
internal fun Conversation.requireChatMetadataTarget(expected: Conversation?) {
    // Room persists epoch milliseconds; a durable web snapshot can therefore be
    // normalized compared with a live in-memory Instant from the same creation.
    val sameCreation = expected == null || createAt == expected.createAt ||
        expected.createAt.nano % 1_000_000 == 0 && createAt.toEpochMilli() == expected.createAt.toEpochMilli()
    check(expected == null || id == expected.id && sameCreation &&
        assistantId == expected.assistantId) { "会话已切换，配置未保存，请重新打开会话。" }
}

/**
 * Build a pure user-intent transform against the latest admitted conversation, never a
 * complete Assistant snapshot read before the write lock. Keep the same plan across a
 * concurrent history append during persistence so the committed metadata is not recomputed.
 */
internal suspend fun ConversationSession.updateAssistantMetadata(
    getSettings: () -> Settings,
    update: (Assistant) -> Assistant,
    persist: suspend (Conversation) -> Unit,
    expectedIncarnation: Int,
    expectedTarget: Conversation? = null,
    persistAssistant: suspend ((Settings) -> Settings) -> Unit = {},
): Boolean {
    data class Plan(
        val settings: Settings,
        val assistant: Assistant,
        val changesStoredAssistant: Boolean,
    )
    var plan: Plan? = null
    return updateMetadata(
        transform = { current ->
            val edit = plan ?: run {
                val settings = getSettings()
                val stored = settings.getStoredAssistantOf(current)
                val view = settings.getAssistantOf(current)
                val updated = update(view)
                require(updated.id == view.id) { "助手已切换，请重新打开设置。" }
                check(updated.chatModelId == view.chatModelId || updated.chatModelId == null ||
                    settings.findModelById(updated.chatModelId) != null) { "模型已不存在，请重新选择。" }
                val global = updated.withoutConversationFields(current, stored) != stored
                check(!global || stored.id == current.assistantId) { "会话所属助手已不存在，请重新选择。" }
                Plan(settings, updated, global).also { plan = it }
            }
            current.withAssistantUpdate(edit.assistant, edit.settings)
        },
        persist = persist,
        expectedIncarnation = expectedIncarnation,
        admit = { it.requireChatMetadataTarget(expectedTarget) },
        afterCommit = { current ->
            // For assistant-owned fields (e.g. quick messages), reapply the pure intent
            // to SettingsStore's latest state under its own lock, not an old full snapshot.
            if (checkNotNull(plan).changesStoredAssistant) {
                persistAssistant { latest ->
                    val stored = latest.assistants.firstOrNull { it.id == current.assistantId }
                        ?: error("会话所属助手已不存在，请重新选择。")
                    val updated = update(latest.getAssistantOf(current))
                    require(updated.id == stored.id)
                    val assistant = updated.withoutConversationFields(current, stored)
                    latest.copy(assistants = latest.assistants.map {
                        if (it.id == assistant.id) assistant else it
                    })
                }
            }
        },
    )
}

/**
 * The shared mobile selectors return an Assistant value copied from their displayed row.
 * Translate only the intentional edits, including individual set additions/removals.
 * This keeps a stale, still-valid selector from reverting unrelated concurrent settings.
 */
internal fun Assistant.applyChatEditorChanges(displayed: Assistant, edited: Assistant): Assistant {
    check(id == displayed.id && id == edited.id) { "助手已切换，请重新打开设置。" }
    require(edited == displayed.copy(
        chatModelId = edited.chatModelId,
        reasoningLevel = edited.reasoningLevel,
        enableWebSearch = edited.enableWebSearch,
        mcpServers = edited.mcpServers,
        workspaceId = edited.workspaceId,
        quickMessageIds = edited.quickMessageIds,
        modeInjectionIds = edited.modeInjectionIds,
        lorebookIds = edited.lorebookIds,
        enabledSkills = edited.enabledSkills,
    )) { "聊天设置包含未支持的字段，请重新打开设置。" }
    fun <T> choose(old: T, new: T, latest: T): T = if (old == new) latest else new
    fun <T> setDelta(old: Set<T>, new: Set<T>, latest: Set<T>): Set<T> =
        (latest - (old - new)) + (new - old)
    return copy(
        chatModelId = choose(displayed.chatModelId, edited.chatModelId, chatModelId),
        reasoningLevel = choose(displayed.reasoningLevel, edited.reasoningLevel, reasoningLevel),
        enableWebSearch = choose(displayed.enableWebSearch, edited.enableWebSearch, enableWebSearch),
        mcpServers = setDelta(displayed.mcpServers, edited.mcpServers, mcpServers),
        workspaceId = choose(displayed.workspaceId, edited.workspaceId, workspaceId),
        quickMessageIds = setDelta(displayed.quickMessageIds, edited.quickMessageIds, quickMessageIds),
        modeInjectionIds = setDelta(displayed.modeInjectionIds, edited.modeInjectionIds, modeInjectionIds),
        lorebookIds = setDelta(displayed.lorebookIds, edited.lorebookIds, lorebookIds),
        enabledSkills = setDelta(displayed.enabledSkills, edited.enabledSkills, enabledSkills),
    )
}
