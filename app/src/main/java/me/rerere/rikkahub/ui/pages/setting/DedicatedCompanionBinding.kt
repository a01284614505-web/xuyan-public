package me.rerere.rikkahub.ui.pages.setting

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.bindConfig
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.companion.CompanionOptions
import me.rerere.rikkahub.service.companion.ProactiveScheduler
import kotlin.uuid.Uuid

/**
 * The shortcut may only open the explicit, still-valid binding. Never navigate a random
 * fallback ID (the normal chat navigation would otherwise create a conversation).
 */
internal object DedicatedCompanionBinding {
    private val gate = Mutex()

    fun eligible(assistant: Assistant): Boolean = !assistant.rp.enabled

    fun matches(options: CompanionOptions, conversation: Conversation, settings: Settings): Boolean =
        options.eventDriven &&
            options.dedicatedConversationId == conversation.id.toString() &&
            options.dedicatedAssistantId == conversation.assistantId.toString() &&
            !conversation.isolatedStory && conversation.config?.rp?.enabled != true &&
            settings.assistants.any { it.id == conversation.assistantId && eligible(it) }

    suspend fun resolve(
        options: CompanionOptions,
        settings: Settings,
        repo: ConversationRepository,
        chat: ChatService,
    ): Conversation? {
        if (!options.eventDriven) return null
        val id = options.dedicatedConversationId?.let { runCatching { Uuid.parse(it) }.getOrNull() } ?: return null
        // Only persisted conversations are valid, even when a stale in-memory session exists.
        if (!repo.existsConversationById(id)) return null
        val conversation = chat.getConversation(id) ?: return null
        return conversation.takeIf { matches(options, it, settings) }
    }

    // No preset greetings/role cards, inherited RP state or old chat history.
    fun newDedicated(assistant: Assistant, settings: Settings, title: String): Conversation {
        require(eligible(assistant))
        require(settings.assistants.any { it.id == assistant.id && eligible(it) })
        return Conversation.ofId(
            id = Uuid.random(),
            assistantId = assistant.id,
            newConversation = false,
        ).copy(title = title).bindConfig(settings, inheritRp = false)
    }

    /** Explicit selection in settings only. Serialize rapid taps; never overwrite an old conversation. */
    suspend fun createOrOpen(
        assistantId: Uuid,
        title: String,
        settingsStore: SettingsStore,
        repo: ConversationRepository,
        chat: ChatService,
    ): Conversation = gate.withLock {
        val settings = settingsStore.awaitLoaded()
        val assistant = settings.assistants.firstOrNull { it.id == assistantId && eligible(it) }
            ?: error("所选助手已不存在或已开启 RP")
        val old = ProactiveScheduler.options.value
        resolve(old, settings, repo, chat)?.takeIf { it.assistantId == assistantId }?.let { return@withLock it }
        val conversation = newDedicated(assistant, settings, title)
        // If fingers leave the settings screen during persistence, finish the binding rather than
        // creating another empty chat on the next attempt. No automatic proactive contact.
        withContext(NonCancellable) {
            repo.insertConversation(conversation)
            check(settingsStore.awaitLoaded().assistants.any { it.id == assistantId && eligible(it) }) {
                "所选助手已不存在或已开启 RP"
            }
            ProactiveScheduler.configure(ProactiveScheduler.options.value.copy(
                eventDriven = true,
                dedicatedConversationId = conversation.id.toString(),
                dedicatedAssistantId = assistantId.toString(),
                enabled = false,
                paused = false,
            ))
            conversation
        }
    }
}
