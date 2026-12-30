package me.rerere.rikkahub.service.companion

import kotlinx.serialization.Serializable
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.memoryEvidenceHash
import java.time.LocalDateTime
import java.time.ZoneId

internal const val EVENT_TTL = 48 * 3600000L
internal const val EVENT_QUEUE_MAX = 64
internal const val EVENT_SEEN_MAX = 512

/**
 * Only identity and evidence version are persisted; quotes are re-read under current
 * permissions at delivery time. The same source/message/version has one event ID.
 */
@Serializable
internal data class CompanionEvent(
    val id: String,
    val source: String,
    val message: String,
    val hash: String,
    val observed: Long,
)

@Serializable
internal data class SeenEvent(val id: String, val time: Long)

internal fun Conversation.isOrdinaryCompanionConversation(): Boolean =
    !isolatedStory && config?.rp?.enabled != true

internal fun CompanionOptions.matchesDedicated(c: Conversation): Boolean =
    eventDriven && c.isOrdinaryCompanionConversation() &&
        dedicatedConversationId == c.id.toString() && dedicatedAssistantId == c.assistantId.toString()

internal fun digestEvents(c: Conversation, old: Digest?, next: Digest, options: CompanionOptions, now: Long): List<CompanionEvent> {
    if (!options.active || !options.eventDriven || !options.share || options.eventModeSince <= 0 ||
        !c.isOrdinaryCompanionConversation() || c.id.toString() == options.dedicatedConversationId) return emptyList()
    val known = old?.entries.orEmpty().mapTo(mutableSetOf()) { it.message to it.hash }
    val actualUsers = c.currentMessages.filter {
        it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint && !it.proactive
    }.associateBy { it.id.toString() }
    return next.entries.filter { e ->
        // Questions and ordinary banter should be answered in their own conversation,
        // not turned into unsolicited second replies. These categories signify changes.
        e.user && e.origin == null && e.category in setOf("决定", "进展", "待办", "事实") &&
            (e.message to e.hash) !in known && actualUsers[e.message]?.let { m ->
                val at = runCatching {
                    LocalDateTime.parse(m.createdAt.toString()).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }.getOrDefault(0L)
                at >= options.eventModeSince && now - at in 0..EVENT_TTL
            } == true
    }.distinctBy { it.message to it.hash }.map { e ->
        CompanionEvent(memoryEvidenceHash("${next.id}/${e.message}/${e.hash}"), next.id, e.message, e.hash, now)
    }
}

internal fun mergePendingEvents(
    pending: List<CompanionEvent>, seen: List<SeenEvent>, added: List<CompanionEvent>, now: Long,
): List<CompanionEvent> {
    // A clock rollback must not erase durable receipts when a digest is recovered.
    val consumed = seen.filter { it.time >= now - EVENT_TTL }.mapTo(mutableSetOf()) { it.id }
    return (pending + added)
        .filter { now - it.observed in 0..EVENT_TTL && it.id !in consumed }
        .distinctBy { it.id }
        // New edits replace obsolete queued versions for the same source message.
        .groupBy { it.source to it.message }.values.map { versions -> versions.sortedBy { it.observed }.last() }
        .sortedBy { it.observed }.takeLast(EVENT_QUEUE_MAX)
}

internal fun seenAfter(seen: List<SeenEvent>, consumed: List<CompanionEvent>, now: Long): List<SeenEvent> =
    (seen.filter { it.time >= now - EVENT_TTL } + consumed.map { SeenEvent(it.id, now) })
        .distinctBy { it.id }.takeLast(EVENT_SEEN_MAX)

internal class EventEvidenceUnavailableException : IllegalStateException("事件来源或共享权限已失效")
internal class InvalidatedPlanException : IllegalStateException("会话或授权发生变化")
internal class PlannerParseException : IllegalArgumentException("无法解析模型返回的发言计划")
internal class PlannerRequestException : IllegalStateException("判断模型请求失败")

/** Model decides content and direction, but cannot select or guess a destination UUID. */
internal fun parsePlannerDecision(text: String, target: String): Decision {
    val first = text.indexOf('{'); val last = text.lastIndexOf('}')
    if (first < 0 || last <= first) throw PlannerParseException()
    val plan = runCatching { codec.decodeFromString<Decision>(text.substring(first, last + 1)) }
        .getOrElse { throw PlannerParseException() }
    if (plan.reason.isBlank()) throw PlannerParseException()
    return plan.copy(
        // Older models may still include target. Reject foreign targets at the policy gate.
        target = plan.target.ifBlank { target },
        direction = plan.direction.trim().lowercase(),
        topic = plan.topic.trim(),
    )
}
