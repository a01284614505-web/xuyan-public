package me.rerere.rikkahub.data.ai.subagents

import kotlinx.serialization.json.Json
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.requireChatProvider
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Separate configured assistant identity, model and provider. Never serialize this route into a message. */
internal data class SubagentMemberRoute(
    val assistant: Assistant,
    val model: Model,
    val provider: ProviderSetting,
    val clockAllowed: Boolean,
) {
    val label: String get() = assistant.name.ifBlank { assistant.id.toString().take(8) }.take(100)
    val modelLabel: String get() = model.displayName.ifBlank { model.modelId }.take(100)
    val routeLabel: String get() = "$modelLabel · ${provider.name.take(100)}"
}

// The process-local key intentionally invalidates pending named-member approvals after process death.
// Route changes (including credential/config edits) invalidate older tokens without disclosing secrets.
private val memberRouteKey by lazy { ByteArray(32).also { SecureRandom().nextBytes(it) } }
internal fun SubagentMemberRoute.token(): String {
    val mac = Mac.getInstance("HmacSHA256").apply {
        init(SecretKeySpec(memberRouteKey, "HmacSHA256"))
    }
    // Serialization includes credential changes even when toString() deliberately redacts them.
    // HMAC output alone leaves this function; no raw route material is logged/persisted.
    val payload = listOf(Json.encodeToString(assistant), Json.encodeToString(model),
        Json.encodeToString<ProviderSetting>(provider), clockAllowed.toString()).joinToString("\u0000")
    return mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

internal fun resolveSubagentMembers(settings: Settings): Map<String, SubagentMemberRoute> {
    val policy = settings.networkSetting.subagents
    if (!policy.enabled) return emptyMap()
    return buildMap {
        settings.assistants.filter { it.id.toString() in policy.memberAssistantIds }
            .groupBy { it.id }.values.filter { it.size == 1 }.forEach { entries ->
                val assistant = entries.single()
                val model = settings.findModelById(assistant.chatModelId ?: settings.chatModelId) ?: return@forEach
                if (model.type != ModelType.CHAT || model.persistentReasoning || Modality.TEXT !in model.inputModalities || Modality.TEXT !in model.outputModalities) return@forEach
                val provider = runCatching { model.requireChatProvider(settings.providers) }.getOrNull() ?: return@forEach
                val route = SubagentMemberRoute(assistant, model, provider,
                    assistant.id.toString() in policy.memberClockIds &&
                        LocalToolOption.TimeInfo in assistant.localTools && ModelAbility.TOOL in model.abilities)
                val token = runCatching { route.token() }.getOrNull() ?: return@forEach
                put(token, route)
            }
    }
}

/** Explicit selection never degrades to the parent route on stale/invalid input. */
internal fun resolveSubagentTaskRoutes(tasks: List<SubagentTask>, roster: Map<String, SubagentMemberRoute>): Map<String, SubagentMemberRoute?> =
    tasks.associate { task ->
        task.id to task.member?.let { roster[it] ?: error("Member unavailable or changed; request new approval.") }
    }
