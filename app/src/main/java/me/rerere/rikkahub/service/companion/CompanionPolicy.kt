package me.rerere.rikkahub.service.companion

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.service.background.BackgroundPolicy
import java.time.ZoneId

internal val codec = Json { ignoreUnknownKeys = true }

@Serializable
internal data class CompanionOptions(
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val interval: Int = 180,
    val limit: Int = 2,
    val start: Int = 22,
    val end: Int = 8,
    val idle: Int = 45,
    val planner: String? = null,
    val writer: String? = null,
    // Legacy global flag is decoded only to display a migration hint; it is never an opt-in.
    val bubbles: Boolean = false,
    val follow: Boolean = true,
    val explore: Boolean = true,
    val notifyUser: Boolean = true,
    val share: Boolean = false,
    // Event mode is opt-in and bound to a fixed ordinary assistant conversation.
    val eventDriven: Boolean = false,
    val dedicatedConversationId: String? = null,
    val dedicatedAssistantId: String? = null,
    val eventCooldownMinutes: Int = 15,
    // Independent event mode does not inherit the old global 45-minute idle gate.
    val eventIdleMinutes: Int = 0,
    val eventPeriodicCheck: Boolean = true,
    val eventModeSince: Long = 0,
) {
    val active get() = enabled && !paused && (follow || explore) &&
        (!eventDriven || (dedicatedConversationId != null && dedicatedAssistantId != null))

    // A suspended planner or bubble delay may straddle quiet hours, travel or a clock rollback.
    fun windowOpen(startedAt: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean =
        active && now >= startedAt && start in 0..23 && end in 0..23 &&
            BackgroundPolicy.nextAllowed(now, zone.id, start, end, longArrayOf(), 1) == now

    fun due(now: Long, lastCheck: Long, activity: Long, attempts: List<Long>): Long =
        BackgroundPolicy.nextAllowed(
            maxOf(now, lastCheck + interval * 60000L, activity + idle * 60000L),
            ZoneId.systemDefault().id, start, end, attempts.toLongArray(), limit,
        )

    // No daily contact cap for event mode, only a per-attempt cooldown, idle and quiet hours.
    fun eventDue(now: Long, lastAttempt: Long, activity: Long, targetActivity: Long = 0): Long = BackgroundPolicy.nextAllowed(
        maxOf(now, lastAttempt + eventCooldownMinutes.coerceIn(5, 720) * 60000L,
            if (eventIdleMinutes > 0) activity + eventIdleMinutes.coerceIn(0, 360) * 60000L else now,
            targetActivity + 30_000L),
        ZoneId.systemDefault().id, start, end, longArrayOf(), 1,
    )

    fun cancelsForInput(conversationId: String?): Boolean = !eventDriven || eventIdleMinutes > 0 ||
        conversationId != null && conversationId == dedicatedConversationId

    fun eventActivityStillValid(globalBefore: Long, globalNow: Long, targetBefore: Long, targetNow: Long): Boolean =
        targetBefore == targetNow && (eventIdleMinutes <= 0 || globalBefore == globalNow)
}

@Serializable
internal data class Decision(
    val speak: Boolean,
    val reason: String,
    val target: String = "",
    val direction: String = "",
    val topic: String = "",
    val recall: Boolean = false,
    val generate: Boolean = true,
    val message: String = "",
) {
    fun rejection(options: CompanionOptions, id: String): String? = when {
        !options.active -> "陪伴已停用"
        target != id -> "投递目标不匹配"
        topic.isBlank() -> "缺少主题"
        reason.isBlank() -> "缺少判断原因"
        !generate && !recall && message.isBlank() -> "未生成消息正文"
        direction == "follow" && !options.follow -> "跟进方向未授权"
        direction in setOf("new", "share") && !options.explore -> "分享方向未授权"
        direction !in setOf("follow", "new", "share") -> "未知话题方向"
        else -> null
    }

    fun allowed(options: CompanionOptions, id: String) = speak && rejection(options, id) == null
}

private val tags = Regex("</?bubble>")
private val quoted = Regex(""""(?:[^"\\]|\\.)*"""")
private val arrayStart = Regex("""^\s*(?:```(?:json)?\s*)?(?:\{\s*"messages"\s*:\s*)?\[\s*""")

/** Keep the unfinished last element. Overflow belongs in the last allowed bubble. */
internal fun bubbles(raw: String, limit: Int, streaming: Boolean = false): List<String> {
    val text = raw.trimStart()
    val result = when {
        text.startsWith("<bubble>") -> {
            val tail = if (streaming) text.substringBefore("</bubble>").removePartialTag() else text
            tags.split(tail)
        }
        streaming && "<bubble>".startsWith(text) -> listOf("")
        arrayStart.containsMatchIn(text) -> {
            val body = text.replaceFirst(arrayStart, "")
            // Consume just the array of string elements. A quoted key or metadata
            // value after the closing bracket is never another chat bubble.
            stringArray(body, raw, streaming)
        }
        else -> return listOf(raw)
    }.map(String::trim).filter(String::isNotEmpty)
    if (result.isEmpty()) return listOf(if (streaming) "" else raw)
    val safeLimit = limit.coerceAtLeast(1)
    if (streaming) return result.take(1)
    if (result.size <= safeLimit) return result
    return result.take(safeLimit - 1) + result.drop(safeLimit - 1).joinToString("\n\n")
}

private fun stringArray(body: String, raw: String, streaming: Boolean): List<String> {
    var rest = body.trimStart()
    val values = mutableListOf<String>()
    while (rest.startsWith('"')) {
        val match = quoted.find(rest)?.takeIf { it.range.first == 0 }
        if (match == null) {
            // A partially streamed string has no closing quote yet. Keep the
            // visible characters without feeding incomplete JSON to the decoder.
            values += rest.drop(1)
            return values
        }
        val value = runCatching { codec.decodeFromString<String>(match.value) }.getOrElse { return listOf(raw) }
        values += value
        if (streaming) return values
        rest = rest.drop(match.range.last + 1).trimStart()
        if (rest.isEmpty() || rest.startsWith(']')) return values
        if (!rest.startsWith(',')) return listOf(raw)
        rest = rest.drop(1).trimStart()
        if (rest.isEmpty()) return values
    }
    return if (streaming && rest.isEmpty()) values else listOf(raw)
}

private fun String.removePartialTag(): String {
    val suffix = substring(lastIndexOf('<').coerceAtLeast(0))
    return if ("</bubble>".startsWith(suffix)) dropLast(suffix.length) else this
}

internal fun UIMessage.sequenceParts(limit: Int, streaming: Boolean): Pair<UIMessage, List<String>> {
    val part = parts.lastOrNull() as? UIMessagePart.Text ?: return this to emptyList()
    val values = runCatching { bubbles(part.text, limit, streaming) }.getOrElse { return this to emptyList() }
    return copy(parts = parts.dropLast(1) + part.copy(text = values.first())) to values.drop(1)
}

/**
 * Legacy models can echo the old transport markers after continuous delivery was disabled.
 * Only an explicit leading bubble envelope is recognized: literal XML mentioned in prose,
 * user messages, fenced code and JSON are not rewritten. No limit is applied to the body.
 */
internal fun collapseBubbleEnvelope(raw: String): String {
    val leading = raw.trimStart()
    if (!leading.startsWith("<bubble>")) return raw
    // Retain *every* content segment, including a final incomplete wrapper and text
    // outside its closing tag. Only the reserved transport delimiters are removed.
    return tags.split(leading).filter { it.isNotBlank() }.joinToString("\n\n")
        .ifEmpty { raw }
}

internal fun UIMessage.withoutBubbleEnvelope(): UIMessage {
    if (role != MessageRole.ASSISTANT) return this
    val clean = parts.map { part ->
        if (part is UIMessagePart.Text) {
            val text = collapseBubbleEnvelope(part.text)
            if (text == part.text) part else part.copy(text = text)
        } else part
    }
    return if (clean == parts) this else copy(parts = clean)
}

/** Gate every request, including callers outside the normal ChatService send path. */
internal fun me.rerere.rikkahub.data.model.MessageDeliveryOptions.allowedInstruction(
    requested: String,
    rp: Boolean,
): String = when {
    requested.isEmpty() -> ""
    requested.startsWith("【续演实时对话】") -> requested.takeIf { realtimeEnabled(rp) }.orEmpty()
    else -> requested.takeIf { enabled(rp) }.orEmpty()
}
