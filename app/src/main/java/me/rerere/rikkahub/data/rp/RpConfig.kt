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
    // Conversation state before floor zero, independent of deletable summaries.
    internal val compactMvuBaseline: JsonObject? = null,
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

fun RpConfig.withCard(
    value: RpCharacterCard,
    keepLegacyWorld: Boolean? = null,
    keepMvu: Boolean = false,
): RpConfig = copy(
    world = world?.takeIf {
        card == value || it.cardBound == false || (it.cardBound == null && (keepLegacyWorld ?: (card == null)))
    }?.let { if (keepLegacyWorld == true && it.cardBound == null) it.copy(cardBound = false) else it },
    card = value,
    profile = value.profile.copy(user = profile.user, persona = value.profile.persona.ifBlank { profile.persona }),
    openingIndex = value.openings.indexOfFirst { it.isNotBlank() }.coerceAtLeast(0),
    useCardSystemPrompt = false,
    useCardPostHistoryInstructions = false,
    extensions = extensions.copy(
        mvu = if (card == value || keepMvu) extensions.mvu else RpMvuOptions(),
    ).withPresetCards(value.source, sourceSlot = "card"),
)

internal fun RpConfig.restoreRole(initial: RpConfig): RpConfig = copy(
    profile = initial.profile,
    card = initial.card,
    openingIndex = initial.openingIndex,
    useCardSystemPrompt = initial.useCardSystemPrompt,
    useCardPostHistoryInstructions = initial.useCardPostHistoryInstructions,
    world = if (card == initial.card || world?.cardBound == false) world else initial.world,
    extensions = if (card == initial.card) extensions else extensions.replaceVisualSlot(
        "card", initial.extensions.rules.filter { it.belongsTo("card") },
        initial.extensions.ruleImportIssues.filter { it.startsWith("[card] ") }.map { it.removePrefix("[card] ") },
    ).copy(mvu = initial.extensions.mvu),
)

internal fun RpConfig.replacePreset(value: RpPreset, includeBeauty: Boolean): RpConfig {
    val next = extensions.copy(
        interactiveHtml = false, presetSampling = false, bindings = emptyMap(),
        tavernPagePresetConversation = null, presetMacroCheckpoints = emptyList(),
    )
    return copy(
        enabled = enabled && value.selectedOrder != null,
        preset = value,
        extensions = if (includeBeauty) next.withPresetCards(value.source) else next.replaceVisualSlot("preset", emptyList()),
    )
}

// The selected card and the manual MVU settings are independent of the old floor journal.
// Even a disabled MVU can be re-enabled later, so consent must cover the journal itself.
internal fun RpConfig.requiresHistoryConsent(initial: RpConfig, hasHistory: Boolean): Boolean =
    hasHistory && card != initial.card

internal fun RpConfig.forIndependentStory(): RpConfig = copy(
    compactMvuBaseline = null,
    extensions = resetTavernState().extensions.copy(
        tavernScripts = extensions.tavernScripts.map { it.copy(enabled = false) },
        askUserConversation = null, tavernPagePresetConversation = null,
    ),
)

/** Keep card indices (including blank entries) so selection is stable across preview and save. */
fun RpConfig.openingMessages(): List<String> = card?.openings.orEmpty().map { text ->
    Regex("\\{\\{(user|char)\\}\\}", RegexOption.IGNORE_CASE).replace(text) {
        if (it.groupValues[1].equals("user", true)) profile.user else profile.character
    }
}

fun RpConfig.openingMessage(): String = openingMessages().getOrNull(openingIndex).orEmpty()
