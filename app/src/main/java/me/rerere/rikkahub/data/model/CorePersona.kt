package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
import me.rerere.rikkahub.data.datastore.Settings
import java.security.MessageDigest
import kotlin.uuid.Uuid

/** The single persona travels with Settings and has no model or conversation key. */
@Serializable
data class CorePersona(
    val prompt: String = "",
    val legacyAssistantId: Uuid? = null,
    val legacyPromptDigest: String? = null,
    val name: String = "",
) {
    internal fun taskPrompt(assistant: Assistant, conversationPrompt: String?): String {
        if (assistant.allowConversationSystemPrompt && !conversationPrompt.isNullOrBlank()) {
            return conversationPrompt
        }
        return assistant.systemPrompt.takeUnless {
            assistant.id == legacyAssistantId && promptDigest(it) == legacyPromptDigest
        }.orEmpty()
    }

    internal fun renderPrompt(): String = prompt.replace("{{char}}", name.ifBlank { "assistant" })
}

internal fun Settings.withCorePersona(): Settings {
    if (corePersona != null) return this
    val legacy = assistants.firstOrNull { it.id == assistantId }
    return copy(
        corePersona = CorePersona(
            prompt = legacy?.systemPrompt.orEmpty(),
            legacyAssistantId = legacy?.id,
            legacyPromptDigest = legacy?.systemPrompt?.let(::promptDigest),
            name = legacy?.name.orEmpty(),
        ),
    )
}

private fun promptDigest(prompt: String): String =
    MessageDigest.getInstance("SHA-256").digest(prompt.toByteArray()).joinToString("") { "%02x".format(it) }
