package me.rerere.rikkahub.data.ai.transformers

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import kotlin.time.Clock
import kotlin.time.Instant

internal const val MALFORMED_THINK_TAG = "xuyan_malformed_think_tag"
private val THINKING_REGEX = Regex("""(?i)<(/?)(think|thinking)\s*>""")

// 部分供应商不会返回reasoning parts, 所以需要这个transformer
object ThinkTagTransformer : OutputMessageTransformer {
    override suspend fun visualTransform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        return messages.transformThinkTags(
            now = Clock.System.now(),
            generationFinished = false,
        )
    }

    override suspend fun onGenerationFinish(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        return messages.transformThinkTags(
            now = Clock.System.now(),
            generationFinished = true,
        )
    }
}

/**
 * Parse explicit transport tags, never natural-language "thoughts".
 * The raw generation is still authoritative; this projection separates reasoning from text.
 * A malformed orphan close quarantines only the ambiguous prefix of this text run.
 */
internal fun List<UIMessage>.transformThinkTags(
    now: Instant,
    generationFinished: Boolean,
): List<UIMessage> = map { message ->
    if (message.role != MessageRole.ASSISTANT) return@map message
    val parts = buildList {
        var index = 0
        while (index < message.parts.size) {
            val first = message.parts[index++]
            if (first is UIMessagePart.Reasoning) {
                add(if (generationFinished && first.finishedAt == null) first.copy(finishedAt = now) else first)
                continue
            }
            if (first !is UIMessagePart.Text) {
                add(first)
                continue
            }
            val start = index - 1
            while (index < message.parts.size && message.parts[index] is UIMessagePart.Text) index++
            val run = message.parts.subList(start, index).filterIsInstance<UIMessagePart.Text>()
            val source = run.joinToString("") { it.text }
            if ('<' !in source) {
                addAll(run)
                continue
            }
            val masked = me.rerere.rikkahub.data.rp.RpReadableMarkup.maskCode(source)
            val tags = THINKING_REGEX.findAll(masked).filter {
                it.range.first == 0 || masked[it.range.first - 1] != '\\'
            }.toList()
            val last = masked.lastIndexOf('<')
            val tail = if (last >= 0) masked.substring(last) else ""
            val candidate = last >= 0 && (last == 0 || masked[last - 1] != '\\') &&
                listOf("<think>", "<thinking>", "</think>", "</thinking>").any {
                    it.startsWith(tail, ignoreCase = true) && it.length > tail.length
                }
            val partial = if (candidate && (!generationFinished ||
                    tail.startsWith("<think", true) || tail.startsWith("</think", true))) last else source.length
            if (tags.isEmpty() && partial == source.length) {
                addAll(run)
                continue
            }
            fun visible(from: Int, to: Int) {
                // Preserve each source Text's metadata while slicing a tag that may
                // cross provider chunk boundaries. Never merge across tools/attachments.
                var offset = 0
                for (part in run) {
                    val end = offset + part.text.length
                    val a = maxOf(from, offset)
                    val b = minOf(to, end)
                    if (a < b) add(part.copy(text = part.text.substring(a - offset, b - offset)))
                    offset = end
                }
            }
            fun reason(from: Int, to: Int, closed: Boolean, malformed: Boolean = !closed) {
                add(UIMessagePart.Reasoning(
                    reasoning = source.substring(from, to).trim(),
                    createdAt = message.createdAt.toInstant(timeZone = TimeZone.currentSystemDefault()),
                    finishedAt = if (closed || generationFinished) now else null,
                    metadata = if (malformed) kotlinx.serialization.json.JsonObject(
                        mapOf(MALFORMED_THINK_TAG to kotlinx.serialization.json.JsonPrimitive(true))
                    ) else null,
                ))
            }
            var cursor = 0
            var reasonStart = -1
            val stack = mutableListOf<String>()
            for (tag in tags) {
                if (tag.range.first >= partial) break
                val name = tag.groupValues[2].lowercase()
                if (tag.groupValues[1].isEmpty()) {
                    if (stack.isEmpty()) {
                        visible(cursor, tag.range.first)
                        reasonStart = tag.range.last + 1
                    }
                    stack.add(name)
                } else {
                    if (stack.isEmpty()) {
                        // No opening marker: never render the ambiguous prefix as ordinary story.
                        reason(cursor, tag.range.first, true, malformed = true)
                        cursor = tag.range.last + 1
                    } else {
                        val matching = stack.lastIndexOf(name)
                        if (matching < 0) continue
                        while (stack.size > matching) stack.removeAt(stack.lastIndex)
                        if (stack.isEmpty()) {
                            reason(reasonStart, tag.range.first, true)
                            cursor = tag.range.last + 1
                            reasonStart = -1
                        }
                    }
                }
            }
            if (stack.isNotEmpty()) reason(reasonStart, if (generationFinished) source.length else partial, false)
            else if (generationFinished && partial < source.length && tail.startsWith("</think", true)) {
                reason(cursor, source.length, false)
            } else {
                visible(cursor, partial)
                if (generationFinished && partial < source.length) reason(partial, source.length, false)
            }
        }
    }
    if (parts == message.parts) message else message.copy(parts = parts)
}
