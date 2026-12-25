package me.rerere.ai.provider

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/** A local estimate, not a tokenizer, account quota or gateway-side context limit. */
data class RequestBudget(
    val maxEstimatedInputTokens: Int = 96_000,
    val searchResults: Int = 5,
    val initialSearchCharacters: Int = 1000,
) {
    /** A non-positive token limit disables the input guard; the search projection is independent. */
    val searchCount: Int get() = searchResults.coerceIn(1, 10)
}

enum class RequestBudgetDecision { REMOVE_SEARCH, REMOVE_TOOLS, SEND_ONCE, CANCEL }

data class RequestBudgetPrompt(
    val sessionId: String,
    val estimated: Long,
    val limit: Long,
    val canSendOnce: Boolean,
    val canRemoveSearch: Boolean,
    val canRemoveTools: Boolean,
)

/** User declined or cannot safely approve this one request. */
class RequestBudgetCancelled : IllegalStateException("已取消本次模型请求，未发送；原始会话记录保留。 Request cancelled before sending.")

class RequestBudgetApprovedSendFailed(cause: Throwable) : IllegalStateException(
    "本次确认后的请求失败，未自动重试。 " + (cause.message ?: "Request failed; no automatic retry."),
    cause,
)

class RequestBudgetExceeded(val estimated: Long, val limit: Long) : IllegalStateException(
    "请求已暂停，尚未发送：预计输入约 $estimated tokens，超过本机预算 $limit。请缩短上下文、减少工具输出，或在网络设置调整输入预算。" +
        "（这不是账号额度；服务器追加内容不在估算内。） " +
        "Request paused before sending: estimated input $estimated tokens exceeds local limit $limit."
)

private const val ITEM_BYTES = 4096
private const val LOOKUP_BYTES = 12 * 1024
private const val TURN_SEARCH_BYTES = 32 * 1024
private const val CUT = "… [truncated]"
private const val NOTICE = "Search context limited by client. Local chat history is preserved; retrieved source may be cached or truncated."
private fun String.bytes() = toByteArray(Charsets.UTF_8).size
private fun JsonElement.bytes() = toString().bytes()

/** Does not split a surrogate pair or UTF-8 code point. */
internal fun String.utf8Prefix(maxBytes: Int): String {
    var index = 0
    var used = 0
    while (index < length) {
        val cp = codePointAt(index)
        val size = when {
            cp < 0x80 -> 1
            cp < 0x800 -> 2
            cp < 0x10000 -> 3
            else -> 4
        }
        if (used > maxBytes - size) break
        used += size
        index += Character.charCount(cp)
    }
    return substring(0, index)
}

private fun boundedString(value: String, maxBytes: Int): JsonPrimitive {
    // Account for escaping in the actual serialized JSON, not just source characters.
    val prefix = value.utf8Prefix(maxBytes)
    val raw = JsonPrimitive(prefix)
    if (prefix.length == value.length && raw.bytes() <= maxBytes) return raw
    var lo = 0
    var hi = maxBytes
    while (lo < hi) {
        val mid = (lo + hi + 1) / 2
        if (JsonPrimitive(value.utf8Prefix(mid) + CUT).bytes() <= maxBytes) lo = mid
        else hi = mid - 1
    }
    return if (maxBytes >= JsonPrimitive(CUT).bytes()) JsonPrimitive(value.utf8Prefix(lo) + CUT)
    else JsonPrimitive("")
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun boundedItem(item: JsonObject, scrape: Boolean, initialChars: Int, itemBytes: Int, query: String?): JsonObject? {
    // Citation identity and URL must never be rewritten to point somewhere else.
    val map = linkedMapOf<String, JsonElement>()
    for (key in listOf("id", "index", "url", "publishedDate")) {
        val value = item[key] as? JsonPrimitive ?: continue
        if (value.bytes() > (if (key == "url") 1024 else 128)) {
            if (key == "url" || key == "id") return null
            continue
        }
        map[key] = value
    }
    item.string("title")?.let { map["title"] = boundedString(it, 192) }
    item["sourceTruncated"]?.let { map["sourceTruncated"] = it }
    val metadata = item["metadata"] as? JsonObject
    metadata?.string("title")?.let { map["title"] = boundedString(it, 192) }
    metadata?.string("publishedDate")?.let { map["publishedDate"] = boundedString(it, 96) }
    val body = if (scrape) "content" else "text"
    var space = itemBytes - JsonObject(map).bytes() - 192
    val highlights = item["highlights"] as? JsonArray
    if (!scrape && highlights != null && space > 512) {
        map["highlights"] = JsonArray(highlights.take(2).mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull?.let { value -> boundedString(value, 128) }
        })
        space = itemBytes - JsonObject(map).bytes() - 192
    }
    item.string(body)?.let { original ->
        val total = original.codePointCount(0, original.length)
        val isExcerpt = !scrape && query != null && total > initialChars
        val head = if (isExcerpt) ExtractiveSearchPreview.extract(original, query.orEmpty(), item.string("title").orEmpty(), initialChars)
            else original.substring(0, original.offsetByCodePoints(0, minOf(initialChars, total)))
        val bounded = boundedString(head, space.coerceAtLeast(0))
        val text = bounded.content
        val preview = if (text == head) head else text.removeSuffix(CUT)
        map[body] = bounded
        val shown = preview.codePointCount(0, preview.length)
        if (shown < total) {
            map["availableCharacters"] = JsonPrimitive(total)
            map["nextOffset"] = JsonPrimitive(if (isExcerpt) 0 else shown)
            map["contextNotice"] = JsonPrimitive(if (isExcerpt) "Query-focused local extract; not an AI summary. Read by id from offset 0 for contiguous text." else if (scrape) "Scraped preview limited; full source may require revisiting the original URL." else "Preview; use read_search_result with id and nextOffset for more content.")
        }
    }
    return JsonObject(map).takeIf { it.bytes() <= itemBytes }
}

/** Output always stays valid JSON. A small marker replaces results beyond the per-turn content budget. */
fun projectLookup(raw: String, toolName: String, resultCount: Int, allowedBytes: Int, initialChars: Int = 1000, query: String? = null): String {
    val marker = JsonObject(mapOf("contextNotice" to JsonPrimitive(NOTICE))).toString()
    val cap = minOf(allowedBytes, LOOKUP_BYTES)
    if (cap < 256) return marker
    val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    val key = if (toolName == "scrape_web") "urls" else "items"
    val items = root?.get(key) as? JsonArray
    if (items == null) {
        if (raw.bytes() <= cap) return raw
        return JsonObject(mapOf("contextNotice" to JsonPrimitive(NOTICE),
            "content" to boundedString(raw, cap - marker.bytes() - 40))).toString()
    }
    val allSmall = items.size <= resultCount && items.all {
        it.bytes() <= ITEM_BYTES && (it as? JsonObject)?.string(if (toolName == "scrape_web") "content" else "text")
            ?.let { text -> text.codePointCount(0, text.length) <= initialChars } != false
    }
    if (allSmall && raw.bytes() <= cap) return raw
    val map = linkedMapOf<String, JsonElement>("contextNotice" to JsonPrimitive(NOTICE))
    root.string("retrievedAt")?.let { map["retrievedAt"] = boundedString(it, 96) }
    root.string("answer")?.let { map["answer"] = boundedString(it, minOf(768, cap / 4)) }
    val images = (root["images"] as? JsonArray)?.take(4)?.filter { it is JsonPrimitive && it.bytes() <= 512 }
    if (!images.isNullOrEmpty()) map["images"] = JsonArray(images)
    val kept = mutableListOf<JsonElement>()
    map[key] = JsonArray(kept.toList())
    // Optional data must not consume all space when the remaining per-turn budget is low.
    if (JsonObject(map).bytes() > cap / 2) { map.remove("images"); map.remove("answer") }
    for (element in items.take(resultCount)) {
        val item = element as? JsonObject ?: continue
        val itemBytes = ((cap - JsonObject(map).bytes() + kept.sumOf { it.bytes() } - 160) / minOf(resultCount, items.size).coerceAtLeast(1)).coerceIn(256, ITEM_BYTES)
        val bounded = boundedItem(item, toolName == "scrape_web", initialChars, itemBytes, query) ?: continue
        map[key] = JsonArray(kept + bounded)
        if (JsonObject(map).bytes() > cap) {
            map[key] = JsonArray(kept.toList())
            break
        }
        kept.add(bounded)
    }
    return JsonObject(map).toString().takeIf { it.bytes() <= cap } ?: marker
}

private val lookupNames = setOf("search_web", "scrape_web", "read_search_result")

/**
 * Only the provider-bound copy is changed. Stable left-to-right allocation means that newly
 * appended tool results cannot change an already-projected prefix. Never alter pairing or IDs.
 * Provider-native search output is not controlled by this client-side projection.
 */
@Suppress("DEPRECATION")
internal fun List<UIMessage>.projectSearchContext(resultCount: Int, initialChars: Int = 1000): List<UIMessage> {
    var remaining = TURN_SEARCH_BYTES
    val names = mutableMapOf<String, String>()
    return map { message ->
        if (message.role == MessageRole.USER && !message.isSynthetic) {
            remaining = TURN_SEARCH_BYTES
            names.clear()
        }
        if (message.role == MessageRole.USER || message.role == MessageRole.SYSTEM) return@map message
        fun project(raw: String, name: String): String {
            val shortened = projectLookup(raw, name, resultCount, remaining, initialChars)
            remaining = (remaining - shortened.bytes()).coerceAtLeast(0)
            return shortened
        }
        val parts = message.parts.map { part ->
            when {
                part is UIMessagePart.ToolCall -> {
                    names[part.toolCallId] = part.toolName
                    part
                }
                part is UIMessagePart.ToolResult -> {
                    val name = part.toolName.ifBlank { names[part.toolCallId].orEmpty() }
                    if (name !in lookupNames) part else {
                        val original = part.content
                        val raw = (original as? JsonPrimitive)?.contentOrNull ?: original.toString()
                        val projected = project(raw, name)
                        part.copy(content = if (original is JsonPrimitive && original.isString) {
                            JsonPrimitive(projected)
                        } else runCatching { Json.parseToJsonElement(projected) }.getOrElse { JsonPrimitive(projected) })
                    }
                }
                part is UIMessagePart.Tool && part.toolName in lookupNames && part.isExecuted -> {
                    part.copy(output = part.output.map { output ->
                        if (output is UIMessagePart.Text) output.copy(text = project(output.text, part.toolName))
                        else output
                    })
                }
                else -> part
            }
        }
        if (parts == message.parts) message else message.copy(parts = parts)
    }
}

private fun textEstimate(s: String): Long = (s.bytes().toLong() + 1) / 2
private fun mediaEstimate(url: String, reserve: Long): Long =
    if (url.startsWith("data:")) maxOf(reserve, url.length.toLong() / 256) else reserve + textEstimate(url)

/** Text, schemas, custom bodies, tool calls/results and conservative media allowances. */
@Suppress("DEPRECATION")
internal fun estimateInput(messages: List<UIMessage>, params: TextGenerationParams): Long {
    fun partEstimate(part: UIMessagePart): Long = 12L + (part.metadata?.toString()?.let(::textEstimate) ?: 0L) + when (part) {
        is UIMessagePart.Text -> textEstimate(part.text)
        is UIMessagePart.Reasoning -> textEstimate(part.reasoning)
        is UIMessagePart.Image -> mediaEstimate(part.url, 4096)
        is UIMessagePart.Audio -> mediaEstimate(part.url, 16384)
        is UIMessagePart.Video -> mediaEstimate(part.url, 32768)
        is UIMessagePart.Document -> mediaEstimate(part.url, 16384) + textEstimate(part.fileName)
        is UIMessagePart.Tool -> textEstimate(part.toolCallId) + textEstimate(part.toolName) +
            textEstimate(part.input) + part.output.sumOf(::partEstimate)
        is UIMessagePart.ToolCall -> textEstimate(part.toolCallId + part.toolName + part.arguments)
        is UIMessagePart.ToolResult -> textEstimate(part.toolCallId + part.toolName) +
            textEstimate(part.content.toString()) + textEstimate(part.arguments.toString())
        is UIMessagePart.ServerTool -> textEstimate(part.toolCallId + part.toolName) +
            textEstimate(part.input.toString()) + textEstimate(part.output.toString())
        is UIMessagePart.Notice -> textEstimate(part.text)
        else -> 0L
    }
    return 512L + messages.sumOf { 16L + it.parts.sumOf(::partEstimate) } +
        params.tools.sumOf { 64L + textEstimate(it.name + it.description) +
            textEstimate(it.parameters()?.toString().orEmpty()) } +
        (params.customBody + params.model.customBodies).sumOf { 8L + textEstimate(it.key) + textEstimate(it.value.toString()) }
}

/**
 * Remove only closed historical groups, in a copy. A tool call and its result in the active
 * user turn are untouched; imported legacy pairs crossing that boundary are also untouched.
 */
@Suppress("DEPRECATION")
internal fun List<UIMessage>.removeCompletedToolsForRequest(searchOnly: Boolean): List<UIMessage> {
    val boundary = indexOfLast { it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint }
    if (boundary <= 0) return this
    val matched = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<UIMessagePart, Boolean>())
    val pending = mutableMapOf<String, UIMessagePart.ToolCall>()
    for (index in 0 until boundary) {
        val message = this[index]
        if (message.role == MessageRole.USER) pending.clear()
        if (message.role == MessageRole.USER || message.role == MessageRole.SYSTEM) continue
        for (part in message.parts) {
            when (part) {
                is UIMessagePart.ToolCall -> if (part.toolCallId.isNotBlank()) pending[part.toolCallId] = part
                is UIMessagePart.ToolResult -> {
                    val call = pending.remove(part.toolCallId) ?: continue
                    val name = call.toolName.ifBlank { part.toolName }
                    if (!searchOnly || name in lookupNames) { matched.add(call); matched.add(part) }
                }
                else -> Unit
            }
        }
    }
    val serverSearch = setOf("web_search", "web_fetch", "google_search", "url_context")
    return buildList {
        for ((index, message) in this@removeCompletedToolsForRequest.withIndex()) {
            if (index >= boundary || message.role == MessageRole.USER || message.role == MessageRole.SYSTEM) {
                add(message); continue
            }
            val retained = message.parts.filterNot {
                when (it) {
                    is UIMessagePart.Tool -> it.isExecuted && (!searchOnly || it.toolName in lookupNames)
                    is UIMessagePart.ServerTool -> it.isFinished && (!searchOnly ||
                        it.toolName.lowercase().removeSuffix("_call") in serverSearch)
                    is UIMessagePart.ToolCall, is UIMessagePart.ToolResult -> it in matched
                    else -> false
                }
            }
            if (retained.isNotEmpty()) add(if (retained == message.parts) message else message.copy(parts = retained))
        }
    }
}

private data class PreparedRequest(val messages: List<UIMessage>, val explicitlyApproved: Boolean = false)

private suspend fun prepare(
    messages: List<UIMessage>,
    params: TextGenerationParams,
    budget: RequestBudget,
    decide: (suspend (RequestBudgetPrompt) -> RequestBudgetDecision)?,
): PreparedRequest {
    var projected = messages.projectSearchContext(budget.searchCount, budget.initialSearchCharacters.coerceIn(100, 10_000))
    val contextLength = params.model.contextLength.toLong()
    val reserve = (params.maxTokens ?: 4096).coerceAtLeast(0).toLong()
    val hardLimit = if (contextLength > 0) (contextLength - reserve).coerceAtLeast(1) else Long.MAX_VALUE
    val softLimit = budget.maxEstimatedInputTokens.takeIf { it > 0 }?.toLong() ?: Long.MAX_VALUE
    val limit = minOf(softLimit, hardLimit)
    var approved = false
    while (true) {
        val estimate = estimateInput(projected, params)
        if (estimate <= limit) return PreparedRequest(projected, approved)
        val session = params.sessionId
        if (decide == null || session == null) throw RequestBudgetExceeded(estimate, limit)
        approved = true
        val noSearch = projected.removeCompletedToolsForRequest(true)
        val noTools = projected.removeCompletedToolsForRequest(false)
        when (decide(RequestBudgetPrompt(session, estimate, limit, estimate <= hardLimit,
            noSearch != projected, noTools != projected))) {
            RequestBudgetDecision.REMOVE_SEARCH -> projected = noSearch
            RequestBudgetDecision.REMOVE_TOOLS -> projected = noTools
            RequestBudgetDecision.SEND_ONCE -> {
                if (estimate <= hardLimit) return PreparedRequest(projected, true)
                // An invalid UI decision must never bypass the selected model's declared context.
                throw RequestBudgetExceeded(estimate, hardLimit)
            }
            RequestBudgetDecision.CANCEL -> throw RequestBudgetCancelled()
        }
    }
}

/** Each actual call/collection is checked, including retries and tool continuations. */
internal class BudgetGuardProvider<T : ProviderSetting>(
    private val delegate: Provider<T>,
    private val decide: (suspend (RequestBudgetPrompt) -> RequestBudgetDecision)? = null,
    private val budget: () -> RequestBudget,
) : Provider<T> by delegate {
    override suspend fun generateText(providerSetting: T, messages: List<UIMessage>, params: TextGenerationParams): TextGenerationResult {
        val prepared = prepare(messages, params, budget(), decide)
        try {
            return delegate.generateText(providerSetting, prepared.messages, params)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (prepared.explicitlyApproved) throw RequestBudgetApprovedSendFailed(e)
            throw e
        }
    }

    override suspend fun streamText(providerSetting: T, messages: List<UIMessage>, params: TextGenerationParams): Flow<StreamChunk> = flow {
        val prepared = prepare(messages, params, budget(), decide)
        // Only guard upstream failures; do not wrap cancellation or a downstream collector failure.
        val upstream = try {
            delegate.streamText(providerSetting, prepared.messages, params)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (prepared.explicitlyApproved) throw RequestBudgetApprovedSendFailed(e)
            throw e
        }
        emitAll(if (prepared.explicitlyApproved) upstream.catch { e ->
            if (e is CancellationException) throw e
            throw RequestBudgetApprovedSendFailed(e)
        } else upstream)
    }
}
