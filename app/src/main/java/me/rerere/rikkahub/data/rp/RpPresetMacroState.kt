package me.rerere.rikkahub.data.rp

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.RpPresetMacroPending
import java.security.MessageDigest
import kotlin.uuid.Uuid

/** Native preset-local state. Never shares a scope with scripts, MVU, or another conversation. */
@Serializable
data class RpPresetMacroCheckpoint(
    val presetKey: String,
    val lineage: String,
    val length: Int,
    val values: Map<String, String>,
    // Parent/terminal ID permit recovery of the already committed baseline when
    // continuing the same assistant message is interrupted after its text changed.
    val parentLineage: String = "",
    val replyId: String = "",
)

internal object RpPresetMacroLimits {
    const val MAX_CHECKPOINTS = 64
    const val MAX_BYTES = RpImporter.MAX_BYTES
    fun stringBytes(value: String): Int = Json.encodeToString(value).toByteArray(Charsets.UTF_8).size
    fun valid(values: Map<String, String>): Boolean =
        values.size <= 512 && values.all { (k, v) -> k.length in 1..128 && v.length <= 65536 } &&
            Json.encodeToString(values).toByteArray(Charsets.UTF_8).size <= MAX_BYTES - 1024
}

private fun macroDigest(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in fields) {
        val bytes = field.toByteArray(Charsets.UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

private fun baselineDigest(values: Map<String, String>): String =
    macroDigest("preset-macro-baseline-v1", Json.encodeToString(values.toSortedMap().toMap()))

internal fun RpConfig.presetMacroKey(): String {
    val p = preset ?: basicRpPreset()
    return macroDigest(
        "preset-macro-state-v1", Json.encodeToString(p.entries),
        Json.encodeToString(p.orders), p.selectedOrder.orEmpty(),
        Json.encodeToString(profile), card?.source?.toString().orEmpty(),
        openingIndex.toString(), useCardSystemPrompt.toString(), useCardPostHistoryInstructions.toString(),
        // These preset-owned templates can also contain native macro operations.
        listOf("new_chat_prompt", "new_example_chat_prompt", "personality_format", "scenario_format", "wi_format")
            .joinToString("\u0000") { p.source[it]?.toString().orEmpty() },
    )
}

private fun RpConfig.findPresetMacroCheckpoint(history: List<UIMessage>): RpPresetMacroCheckpoint? {
    val checkpoints = extensions.presetMacroCheckpoints
    if (checkpoints.isEmpty()) return null
    val key = presetMacroKey()
    val selected = tavernHistory(history)
    val lineage = selected.lineages
    val valid = checkpoints.takeLast(RpPresetMacroLimits.MAX_CHECKPOINTS).filter { it.presetKey == key && RpPresetMacroLimits.valid(it.values) }
    val direct = valid.asReversed().filter { it.length in 1 until lineage.size && lineage[it.length] == it.lineage }
        .maxByOrNull { it.length }
    // A continuation overwrites the same assistant ID, so the old completed text
    // no longer hashes to its original checkpoint. Recover ONLY a validated
    // prior completed checkpoint with the same reply ID, exact parent lineage, and
    // pending baseline. This restores committed values, not the failed candidate.
    val recovery = selected.sourceIndices.mapIndexedNotNull { position, sourceIndex ->
        val message = history[sourceIndex]
        val pending = message.rpPresetMacroPending ?: return@mapIndexedNotNull null
        if (pending.presetKey != key || pending.anchorLength != position ||
            pending.anchorLineage != lineage[position]) return@mapIndexedNotNull null
        valid.lastOrNull { it.length == position + 1 && it.parentLineage == pending.anchorLineage &&
            it.replyId == message.id.toString() && baselineDigest(it.values) == pending.baselineDigest }
    }.maxByOrNull { it.length }
    return listOfNotNull(direct, recovery).maxByOrNull { it.length }
}

internal fun RpConfig.presetMacroState(history: List<UIMessage>, warnings: MutableSet<String>? = null): Map<String, String> {
    val checkpoints = extensions.presetMacroCheckpoints
    if (checkpoints.isEmpty()) return emptyMap()
    val matching = findPresetMacroCheckpoint(history)
    if (matching == null && checkpoints.any { it.presetKey == presetMacroKey() }) warnings?.add("当前所选分支没有可用的预设变量记录，未套用其他分支的变量")
    return matching?.values.orEmpty().toMap()
}

internal fun RpConfig.resetPresetMacroState(): RpConfig =
    copy(extensions = extensions.copy(presetMacroCheckpoints = emptyList()))

internal fun RpConfig.migratePresetMacroState(previous: RpConfig?): RpConfig {
    if (previous == null || previous.presetMacroKey() != presetMacroKey()) return resetPresetMacroState()
    return copy(extensions = extensions.copy(presetMacroCheckpoints = previous.extensions.presetMacroCheckpoints.takeLast(RpPresetMacroLimits.MAX_CHECKPOINTS)))
}

internal fun RpConfig.forkPresetMacroState(history: List<UIMessage>): RpConfig {
    val key = presetMacroKey()
    val lineage = tavernHistory(history).lineages
    val recovered = findPresetMacroCheckpoint(history)
    return copy(extensions = extensions.copy(presetMacroCheckpoints = extensions.presetMacroCheckpoints.takeLast(RpPresetMacroLimits.MAX_CHECKPOINTS).filter {
        it.presetKey == key && (it == recovered || it.length in 1 until lineage.size && lineage[it.length] == it.lineage) &&
            RpPresetMacroLimits.valid(it.values)
    }))
}

internal fun RpConfig.withPresetMacroCheckpoint(
    history: List<UIMessage>, key: String, values: Map<String, String>,
): RpConfig {
    if (!enabled || key != presetMacroKey() || !RpPresetMacroLimits.valid(values)) return this
    val selected = tavernHistory(history)
    val lineage = selected.lineages
    if (lineage.size <= 1) return this
    // Most imported presets set the same large values every turn. Keep the last
    // matching committed snapshot if the map is unchanged: the earlier prefix
    // remains valid in this branch, avoiding a full duplicate snapshot per reply.
    // A continued reply whose old text changed has no matching direct lineage
    // and therefore receives a new checkpoint when needed.
    val previous = extensions.presetMacroCheckpoints.takeLast(RpPresetMacroLimits.MAX_CHECKPOINTS)
        .asReversed().filter { it.presetKey == key && it.length in 1 until lineage.size &&
            lineage[it.length] == it.lineage && RpPresetMacroLimits.valid(it.values) }.maxByOrNull { it.length }
    if (previous?.values == values) return this
    val next = RpPresetMacroCheckpoint(key, lineage.last(), lineage.lastIndex, values.toMap(),
        lineage[lineage.lastIndex - 1], selected.messages.last().id)
    val retained = mutableListOf<RpPresetMacroCheckpoint>()
    var bytes = 0
    for (item in (extensions.presetMacroCheckpoints.takeLast(RpPresetMacroLimits.MAX_CHECKPOINTS).filterNot { it.presetKey == key && it.lineage == next.lineage } + next).asReversed()) {
        if (!RpPresetMacroLimits.valid(item.values)) continue
        val size = Json.encodeToString(item).toByteArray(Charsets.UTF_8).size
        if (retained.size >= RpPresetMacroLimits.MAX_CHECKPOINTS || bytes + size > RpPresetMacroLimits.MAX_BYTES) continue
        retained += item
        bytes += size
    }
    // Do not silently evict the new value when a state cannot fit.
    if (retained.firstOrNull() != next) return this
    return copy(extensions = extensions.copy(presetMacroCheckpoints = retained.asReversed()))
}

/**
 * One logical reply transaction. Every real provider prepare starts with the same immutable
 * baseline; retry/summary/preview never commits. A later tool prepare replaces the staged
 * result rather than accumulating another increment. The transaction must be attached only
 * to the actual ChatService turn, never a preview or compression context.
 */
// Each new logical turn gets a new sample even for identical history/IDs. A monotonic
// counter with a random starting point prevents within-process seed collisions.
private val macroSeedCounter = java.util.concurrent.atomic.AtomicInteger(kotlin.random.Random.nextInt())

internal class RpPresetMacroTransaction(
    private val rp: RpConfig,
    initialHistory: List<UIMessage>,
    continuedMessageId: Uuid?,
    explicitSeed: Int?,
    resumePending: Boolean,
) {
    val key = rp.presetMacroKey()
    private var anchor = lineageBefore(initialHistory, continuedMessageId)
    val baseline: Map<String, String> = rp.presetMacroState(initialHistory)
    private val restored = initialHistory.lastOrNull()?.takeIf { resumePending && it.id == continuedMessageId }
        ?.rpPresetMacroPending?.takeIf {
            it.presetKey == key && it.anchorLength == anchor.second && it.anchorLineage == anchor.first &&
                it.baselineDigest == baselineDigest(baseline)
        }
    val resumedFromPending: Boolean get() = restored != null
    val seed = explicitSeed ?: restored?.seed ?: macroSeedCounter.getAndIncrement()
    val clockMillis = System.currentTimeMillis()
    private val baselineHash = baselineDigest(baseline)
    private var candidate: Map<String, String>? = null
    private var prepared = false

    private fun lineageBefore(history: List<UIMessage>, continued: Uuid?): Pair<String, Int> {
        val prefix = if (continued != null && history.lastOrNull()?.id == continued) history.dropLast(1) else history
        val lineage = rp.tavernHistory(prefix).lineages
        return lineage.last() to lineage.lastIndex
    }

    fun beginAttempt(history: List<UIMessage>, continued: Uuid?) {
        anchor = lineageBefore(history, continued)
        candidate = null
        prepared = false
    }

    fun stage(values: Map<String, String>?) {
        prepared = true
        candidate = values?.takeIf(RpPresetMacroLimits::valid)?.toMap()
    }

    /** Local digest/seed on the exact partial variant. Explicit approval resumes its seed;
     * interrupted continuation can recover only the matching already-committed checkpoint. */
    fun pending(): RpPresetMacroPending? =
        if (!prepared && restored == null && baseline.isEmpty()) null else RpPresetMacroPending(key, anchor.first, anchor.second, baselineHash, seed)

    /** Commit only to the actual selected completed prefix, excluding queued user suffix. */
    fun completedConfig(current: RpConfig, history: List<UIMessage>, firstReplyId: Uuid, finalReplyId: Uuid): RpConfig {
        val next = candidate ?: return current
        if (!current.enabled || current.presetMacroKey() != key) return current
        val first = history.indexOfFirst { it.id == firstReplyId }
        val last = history.indexOfFirst { it.id == finalReplyId }
        if (first < 0 || last < first) return current
        if (lineageBefore(history.take(first), null) != anchor) return current
        val delivered = history.subList(first, last + 1)
        if (delivered.any { it.role != me.rerere.ai.core.MessageRole.ASSISTANT || it.isContextCheckpoint }) return current
        if (current.tavernHistory(delivered).messages.isEmpty()) return current
        return current.withPresetMacroCheckpoint(history.take(last + 1), key, next)
    }
}
