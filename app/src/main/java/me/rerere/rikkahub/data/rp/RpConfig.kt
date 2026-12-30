package me.rerere.rikkahub.data.rp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A conversation-owned snapshot. Importing never changes the provider or a shared assistant. */
@Serializable
data class RpConfig(
    val enabled: Boolean = false,
    val preset: RpPreset? = null,
    val profile: RpProfile = RpProfile(),
    val card: RpCharacterCard? = null,
    val openingIndex: Int = 0,
    val world: RpWorld? = null,
    val extensions: RpExtensions = RpExtensions(),
    // null inherits global limit, zero disables budget prompts, positive sets a per-story limit.
    val requestBudgetOverride: Int? = null,
    // null inherits global strict/warning mode; false warns, true requests approval.
    val requestBudgetStrictOverride: Boolean? = null,
    val responsesMergeSystems: Boolean = false,
    // Explicit per-card, per-conversation opt-in; old snapshots never apply these prompts.
    val useCardSystemPrompt: Boolean = false,
    val useCardPostHistoryInstructions: Boolean = false,
    @kotlinx.serialization.Transient internal val macroSeed: Int? = null,
    @kotlinx.serialization.Transient internal val macroBaseline: Map<String, String>? = null,
    @kotlinx.serialization.Transient internal val macroPickSeed: Int? = null,
    @kotlinx.serialization.Transient internal val macroClockMillis: Long? = null,
    @kotlinx.serialization.Transient internal val macroModelName: String? = null,
    @kotlinx.serialization.Transient internal val macroSwipeCount: Int? = null,
    @kotlinx.serialization.Transient internal val macroSwipeIndex: Int? = null,
)

@Serializable
data class RpProfile(
    val user: String = "",
    val character: String = "",
    val description: String = "",
    val personality: String = "",
    val scenario: String = "",
    val persona: String = "",
)

@Serializable
data class RpPreset(
    val entries: List<RpEntry>,
    val orders: List<RpOrder>,
    val selectedOrder: String? = null,
    // Inert, recursively credential-redacted data for compatibility diagnostics, never executed.
    val source: JsonObject,
    val importWarnings: List<String> = emptyList(),
)

@Serializable
data class RpEntry(
    val identifier: String,
    val name: String,
    val role: String = "system",
    val content: String = "",
    val marker: Boolean = false,
    val position: Int = 0,
    val depth: Int = 4,
    val injectionOrder: Int = 100,
    val hasTriggers: Boolean = false,
    val forbidOverrides: Boolean = false,
)

@Serializable
data class RpOrder(val id: String, val items: List<RpOrderItem>)

@Serializable
data class RpOrderItem(val identifier: String, val enabled: Boolean = false)

/** Card and preset are independent resources. Source extensions are inert. */
@Serializable
data class RpCharacterCard(
    val version: String,
    val profile: RpProfile,
    val firstMessage: String = "",
    val alternateGreetings: List<String> = emptyList(),
    val examples: String = "",
    val source: JsonObject,
    val warnings: List<String> = emptyList(),
) {
    val openings: List<String> get() = listOf(firstMessage) + alternateGreetings

    private fun cardPrompt(key: String): String =
        (((source["data"] as? JsonObject) ?: source)[key] as? JsonPrimitive)
            ?.takeIf { it.isString }?.content.orEmpty()

    val systemPrompt: String get() = cardPrompt("system_prompt")
    val postHistoryInstructions: String get() = cardPrompt("post_history_instructions")
}

/** A usable single-card layout, independent of third-party presets. */
fun basicRpPreset(): RpPreset {
    val entries = listOf("charDescription", "charPersonality", "scenario", "personaDescription", "dialogueExamples", "chatHistory")
        .map { RpEntry(it, it, marker = true) }
        .let { listOf(RpEntry("identity", "角色和用户", content = "角色：{{char}}\n用户：{{user}}")) + it }
    return RpPreset(entries, listOf(RpOrder("basic", entries.map { RpOrderItem(it.identifier, true) })), "basic", JsonObject(emptyMap()))
}

fun RpConfig.withCard(value: RpCharacterCard): RpConfig = copy(
    card = value,
    profile = value.profile.copy(user = profile.user, persona = value.profile.persona.ifBlank { profile.persona }),
    openingIndex = value.openings.indexOfFirst { it.isNotBlank() }.coerceAtLeast(0),
    useCardSystemPrompt = false,
    useCardPostHistoryInstructions = false,
    extensions = extensions.withPresetCards(value.source, sourceSlot = "card"),
)

/** Keep card indices (including blank entries) so selection is stable across preview and save. */
fun RpConfig.openingMessages(): List<String> = card?.openings.orEmpty().map { text ->
    Regex("\\{\\{(user|char)\\}\\}", RegexOption.IGNORE_CASE).replace(text) {
        if (it.groupValues[1].equals("user", true)) profile.user else profile.character
    }
}

fun RpConfig.openingMessage(): String = openingMessages().getOrNull(openingIndex).orEmpty()
