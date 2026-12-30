package me.rerere.rikkahub.data.rp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import java.security.MessageDigest

/**
 * Local state checkpoint for one selected RP history prefix. No transcript or provider data
 * is stored in the lineage key. Different variants naturally yield different keys.
 */
@Serializable
data class TavernCheckpoint(
    val scriptKey: String,
    val lineage: String,
    val length: Int,
    val state: TavernRuntimeState,
    val events: Set<String> = emptySet(),
    // Allows a continuing selected reply (same ID, changed text) to retain its own state only
    // if the prefix before it is identical. Older checkpoints safely use ordinary replay.
    val parentLineage: String? = null,
)

internal data class TavernHistory(
    val messages: List<TavernScriptMessage>,
    val sourceIndices: List<Int>,
    val lineages: List<String>,
)

private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

internal fun RpConfig.tavernHistory(history: List<UIMessage>): TavernHistory {
    val messages = mutableListOf<TavernScriptMessage>()
    val indices = mutableListOf<Int>()
    val lineages = mutableListOf(digest("xuyan-tavern-history-v1"))
    history.forEachIndexed { index, message ->
        if (message.isContextCheckpoint || (message.isSynthetic && !message.isRpOpening) ||
            message.role !in setOf(MessageRole.USER, MessageRole.ASSISTANT)) return@forEachIndexed
        // Only authored, visible text. Never pass reasoning, tools, attachments, summary or notices.
        val text = message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
        if (text.isBlank()) return@forEachIndexed
        val role = if (message.role == MessageRole.USER) "user" else "assistant"
        val id = message.id.toString()
        messages += TavernScriptMessage(id, role, text, if (role == "user") profile.user else profile.character)
        indices += index
        lineages += digest(lineages.last() + "\u0000" + id + "\u0000" + role + "\u0000" + digest(text))
    }
    return TavernHistory(messages, indices, lineages)
}

/** Do not carry shared script variables into a different character/user identity. */
private fun RpConfig.tavernRoleKey(): String = digest(
    profile.character + "\u0000" + profile.user + "\u0000" + card?.source?.toString().orEmpty(),
)

internal fun RpConfig.tavernScriptKey(): String = digest(
    tavernRoleKey() + "\u0000" + enabledTavernScripts().joinToString("\u0000") {
        Json.encodeToString(RpTavernScript.serializer(), it)
    }
)

/**
 * Registry changes are not a request to erase story variables. Re-key existing *completed*
 * branch checkpoints when the role stays the same, dropping private state for scripts that
 * were removed, disabled, replaced or given different initial script data. No global state
 * from a different selected branch is copied; no checkpoint is created for a streamed reply.
 */
internal fun RpConfig.tavernMigrate(previous: RpConfig?, history: List<UIMessage>): RpConfig {
    if (previous == null || previous.tavernRoleKey() != tavernRoleKey()) return resetTavernState().migratePresetMacroState(previous)
    val oldKey = previous.tavernScriptKey()
    val newKey = tavernScriptKey()
    val oldScripts = previous.enabledTavernScripts().associateBy { it.id }
    val retainedIds = enabledTavernScripts().filter { script ->
        oldScripts[script.id]?.let { it.content == script.content && it.data == script.data } == true
    }.mapTo(mutableSetOf()) { it.id }
    val checkpoints = previous.extensions.tavernCheckpoints.filter { it.scriptKey == oldKey }.map {
        if (oldKey == newKey) it else it.copy(scriptKey = newKey, state = it.state.retainScripts(retainedIds))
    }
    val migrated = copy(extensions = extensions.copy(tavernCheckpoints = checkpoints))
    // Resolve even when all scripts are disabled; retain local variables for a later re-enable.
    // Disabled scripts are still excluded from prompt bindings, execution and UI buttons.
    val state = migrated.tavernCheckpoint(migrated.tavernHistory(history))?.state ?: TavernRuntimeState()
    return migrated.copy(extensions = migrated.extensions.copy(tavernRuntimeState = state)).migratePresetMacroState(previous)
}

internal fun RpConfig.tavernCheckpoint(history: TavernHistory, length: Int = history.messages.size): TavernCheckpoint? {
    val key = tavernScriptKey()
    val max = length.coerceIn(0, history.messages.size)
    return extensions.tavernCheckpoints.asReversed().filter {
        it.scriptKey == key && it.length in 0..max && history.lineages[it.length] == it.lineage
    }.maxByOrNull { it.length }
}

internal fun RpConfig.tavernState(history: List<UIMessage>): TavernRuntimeState =
    if (enabledTavernScripts().isEmpty() && !extensions.interactiveHtml) TavernRuntimeState() else tavernCheckpoint(tavernHistory(history))?.state ?: TavernRuntimeState()

internal fun RpConfig.tavernForPrompt(history: List<UIMessage>, pluginEnabled: Boolean = true): RpConfig {
    // A global pause never rewrites this conversation's bindings, checkpoint key or persisted script state.
    if (!pluginEnabled || enabledTavernScripts().isEmpty() && !extensions.interactiveHtml) return this
    val state = tavernState(history)
    return copy(extensions = extensions.copy(
        tavernRuntimeState = state,
        // Only chat variables, and user-entered bindings win. No script-private scope is sent.
        bindings = state.promptBindings() + extensions.bindings,
    ))
}

/** Model-only revision: same-ID continuation may append hidden MVU blocks without changing visible prose. */
internal fun UIMessage.tavernMvuRevision(): String? = rpMvuUpdates.takeIf { it.isNotEmpty() }?.let { updates ->
    digest(updates.joinToString("\u0000") { digest(it) }).take(24)
}

internal fun RpConfig.withTavernCheckpoint(
    history: TavernHistory, length: Int, next: TavernRuntimeState, eventKey: String? = null,
    eventRevision: String? = null, clearEvent: String? = null,
): RpConfig {
    val key = tavernScriptKey()
    val lineage = history.lineages[length]
    val previous = extensions.tavernCheckpoints.lastOrNull { it.scriptKey == key && it.lineage == lineage }
    val checkpoint = TavernCheckpoint(
        key, lineage, length, next,
        (previous?.events.orEmpty() - setOfNotNull(clearEvent) + listOfNotNull(eventKey, eventRevision)).toList().takeLast(8).toSet(),
        history.lineages.getOrNull(length - 1),
    )
    // Bound both count and serialized checkpoint bytes to keep conversation backups usable.
    val retained = mutableListOf<TavernCheckpoint>()
    var bytes = 0
    for (item in (extensions.tavernCheckpoints.filterNot { it.scriptKey == key && it.lineage == lineage } + checkpoint).asReversed()) {
        val size = Json.encodeToString(TavernCheckpoint.serializer(), item).toByteArray(Charsets.UTF_8).size
        if (retained.size >= 64 || bytes + size > 1024 * 1024) continue
        retained += item
        bytes += size
    }
    return copy(extensions = extensions.copy(tavernRuntimeState = next, tavernCheckpoints = retained.asReversed()))
}

internal fun RpConfig.resetTavernState(): RpConfig = copy(extensions = extensions.copy(
    tavernRuntimeState = TavernRuntimeState(), tavernCheckpoints = emptyList(), presetMacroCheckpoints = emptyList(),
))

internal fun RpConfig.tavernFork(history: List<UIMessage>): RpConfig {
    val selected = tavernHistory(history)
    val key = tavernScriptKey()
    val checkpoints = extensions.tavernCheckpoints.filter {
        it.scriptKey == key && it.length in selected.lineages.indices && selected.lineages[it.length] == it.lineage
    }
    return copy(extensions = extensions.copy(
        tavernRuntimeState = tavernCheckpoint(selected)?.state ?: TavernRuntimeState(),
        tavernCheckpoints = checkpoints,
    )).forkPresetMacroState(history)
}

internal data class TavernVisibleButton(val scriptId: String, val scriptName: String, val label: String)

internal fun RpConfig.tavernButtons(history: List<UIMessage>, pluginEnabled: Boolean = true): List<TavernVisibleButton> {
    if (!pluginEnabled) return emptyList()
    val state = tavernState(history)
    return enabledTavernScripts().filter { it.buttonsEnabled }.flatMap { script ->
        (state.buttonDefinitions[script.id]?.filter { it.visible }?.map { it.name }
            ?: script.buttons.filter { it.visible }.map { it.name })
            .filter(RpTavernImporter::isValidButtonName).distinct().take(RpTavernImporter.MAX_BUTTONS)
            .map { TavernVisibleButton(script.id, script.name, it) }
    }.take(64)
}
