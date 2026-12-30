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

/** Threshold for last provider-measured context usage, not an account quota or preflight tokenizer. */
data class RequestBudget(
    val maxEstimatedInputTokens: Int = 96_000,
    val searchResults: Int = 5,
    val initialSearchCharacters: Int = 1000,
    val approvalTimeoutSeconds: Int = 0,
    // Ordinary chats warn without pausing; only explicit strict mode asks permission.
    val strictApproval: Boolean = false,
) {
    /** A non-positive token limit disables the input guard; the search projection is independent. */
    val searchCount: Int get() = searchResults.coerceIn(1, 10)
}

enum class RequestBudgetDecision { REMOVE_SEARCH, REMOVE_TOOLS, SEND_ONCE, SEND_TURN, CANCEL }

data class RequestBudgetPrompt(
    val sessionId: String,
    val actualTokens: Long,
    val limit: Long,
    val canSendOnce: Boolean,
    val canRemoveSearch: Boolean,
    val canRemoveTools: Boolean,
    val canSendTurn: Boolean = false,
    val timeoutSeconds: Int = 0,
    val source: BudgetPromptSource? = null,
    val nextReminderAbove: Long? = null,
    val modelWindow: Long? = null,
    val outputReserve: Long? = null,
)

/** User declined or cannot safely approve this one request. */
class RequestBudgetCancelled : IllegalStateException("已取消本次模型请求，未发送；原始会话记录保留。 Request cancelled before sending.")

class RequestBudgetApprovedSendFailed(cause: Throwable) : IllegalStateException(
    "本次确认后的请求失败，未自动重试。 " + (cause.message ?: "Request failed; no automatic retry."),
    cause,
)

class RequestBudgetExceeded(val actualTokens: Long, val limit: Long) : IllegalStateException(
    "请求已暂停，尚未发送：最近一次实际上下文 $actualTokens tokens，超过本机预算 $limit。请缩短上下文、减少工具输出，或在偏好设置调整输入预算。" +
        "（当前尚未发送的请求用量未知；这不是账号额度。） " +
        "Request paused before sending: last measured context $actualTokens tokens exceeds local limit $limit."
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
private val pagingNames = setOf("read_search_result", "read_tool_result")
private val budgetedLookupNames = lookupNames + pagingNames

/**
 * A page has exact offsets. Do not bury truncated JSON in a content string (which
 * would silently drop the next offset) or imply that omitted bytes were read.
 * As with the search marker, a short stop notice may consume a few extra bytes
 * after the turn's data allowance is exhausted, but it contains no source text.
 */
private fun projectLocalPage(raw: String, remaining: Int): String {
    if (raw.bytes() <= minOf(remaining, LOOKUP_BYTES)) return raw
    val page = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    val id = page?.string("id")?.takeIf { it.length <= 128 }
    val offset = (page?.get("offset") as? JsonPrimitive)?.contentOrNull?.toIntOrNull()?.takeIf { it >= 0 }
    return JsonObject(buildMap {
        if (id != null) put("id", JsonPrimitive(id))
        if (offset != null) {
            put("offset", JsonPrimitive(offset))
            put("nextOffset", JsonPrimitive(offset))
        }
        put("hasMore", JsonPrimitive(false))
        put("error", JsonPrimitive("Local page omitted: this turn reached the client lookup allowance. No source text was sent; resume at the same offset in a later user turn."))
    }).toString()
}

/**
 * Only the provider-bound copy is changed. Stable left-to-right allocation means that newly
 * appended tool results cannot change an already-projected prefix. Never alter pairing or IDs.
 * Search and local archive paging share the per-turn allowance, so switching readers
 * cannot bypass it. Provider-native search output is outside this client-side projection.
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
            val shortened = if (name in pagingNames) projectLocalPage(raw, remaining)
                else projectLookup(raw, name, resultCount, remaining, initialChars)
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
                    if (name !in budgetedLookupNames) part else {
                        val original = part.content
                        val raw = (original as? JsonPrimitive)?.contentOrNull ?: original.toString()
                        val projected = project(raw, name)
                        part.copy(content = if (original is JsonPrimitive && original.isString) {
                            JsonPrimitive(projected)
                        } else runCatching { Json.parseToJsonElement(projected) }.getOrElse { JsonPrimitive(projected) })
                    }
                }
                part is UIMessagePart.Tool && part.toolName in budgetedLookupNames && part.isExecuted -> {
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

/** Same recorded context value as the chat UI. A previous completed request
 * is not a measurement of the unsent next request. Never create a local estimate.
 * A legacy cumulative multi-step usage value is not a valid measurement.
 */
fun actualContextTokens(messages: List<UIMessage>, model: Model): Long? {
    return recordedContextTokens(messages, model.id)?.toLong()
}

fun recordedContextTokens(
    messages: List<UIMessage>,
    requiredModel: kotlin.uuid.Uuid? = null,
): Int? {
    val afterCheckpoint = messages.subList(messages.indexOfLast { it.isContextCheckpoint } + 1, messages.size)
    val end = afterCheckpoint.indexOfLast { it.role == MessageRole.ASSISTANT && !it.isNoticeOnly }
    if (end < 0) return null
    val message = afterCheckpoint[end]
    if (requiredModel != null && message.modelId != requiredModel) return null
    // ChatService keeps request metadata on the first bubble. Only a newly
    // created, metadata-free continuation can borrow that measurement.
    val sequence = message.sequenceId ?: return message.contextTokens()
    for (index in end downTo 0) {
        val part = afterCheckpoint[index]
        if (part.role != MessageRole.ASSISTANT || part.modelId != message.modelId ||
            part.sequenceId != sequence || part.isNoticeOnly
        ) return null
        if (part.id == sequence) return part.contextTokens()
        if (part.usage != null || part.lastUsage != null || part.stepCount != null) return part.contextTokens()
    }
    return null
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

private data class TurnApproval(val key: String, val limit: Long, val allowedActualTokens: Long, val removal: RequestBudgetDecision? = null)

private data class PreparedRequest(val messages: List<UIMessage>, val explicitlyApproved: Boolean = false)

private suspend fun prepare(
    messages: List<UIMessage>,
    params: TextGenerationParams,
    budget: RequestBudget,
    decide: (suspend (RequestBudgetPrompt) -> RequestBudgetDecision)?,
    getApproval: () -> TurnApproval?,
    saveApproval: (TurnApproval?) -> Unit,
    observe: ((BudgetObservation) -> Unit)?,
): PreparedRequest {
    var projected = messages.projectSearchContext(budget.searchCount, budget.initialSearchCharacters.coerceIn(100, 10_000))
    val effective = params.budgetOverride ?: budget.maxEstimatedInputTokens
    val limit = effective.toLong()
    val strict = params.budgetStrictOverride ?: budget.strictApproval
    // Previous usage is a measurement only of the last completed provider request.
    val actual = if (params.budgetMeasurementSupplied) params.budgetMeasuredContextTokens else actualContextTokens(messages, params.model)
    val window = params.model.contextLength.toLong().takeIf { it > 1 }
    val reserve = window?.let {
        (params.maxTokens?.toLong()?.takeIf { it > 0 } ?: minOf(8192L, it / 10)).coerceIn(1L, it - 1L)
    }
    params.sessionId?.let { sessionId ->
        observe?.invoke(BudgetObservation(
            sessionId = sessionId, modelId = params.model.id.toString(), checkpointId = params.budgetCheckpointId,
            actualTokens = actual, limit = limit, strict = strict, modelWindow = window,
            outputReserve = reserve, source = params.budgetPromptSource,
        ))
    }
    if (effective <= 0 || !strict) { saveApproval(null); return PreparedRequest(projected) }
    val userId = messages.lastOrNull { it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint }?.id
    val key = params.budgetTurnId?.let { id -> userId?.let { "${params.sessionId}:${params.model.id}:$id:$it" } }
    val prior = getApproval()
    if (prior != null && (prior.key != key || prior.limit != limit)) saveApproval(null)
    val grant = getApproval()?.takeIf { key != null && it.key == key && it.limit == limit }
    val removal = grant?.removal
    if (removal != null) projected = projected.removeCompletedToolsForRequest(removal == RequestBudgetDecision.REMOVE_SEARCH)

    if (actual == null || actual <= limit) return PreparedRequest(projected, removal != null)
    if (grant != null && actual <= grant.allowedActualTokens) return PreparedRequest(projected, true)
    val session = params.sessionId
    if (decide == null || session == null) throw RequestBudgetExceeded(actual, limit)
    val noSearch = projected.removeCompletedToolsForRequest(true)
    val noTools = projected.removeCompletedToolsForRequest(false)
    val reminderAbove = actual + maxOf(4096L, actual / 4)
    fun remember(selection: RequestBudgetDecision?) {
        if (key != null) saveApproval(TurnApproval(key, limit,
            reminderAbove, selection))
    }
    return when (val decision = decide(RequestBudgetPrompt(session, actual, limit, true,
        noSearch != projected, noTools != projected, key != null, budget.approvalTimeoutSeconds,
        params.budgetPromptSource, reminderAbove.takeIf { key != null }, window, reserve))) {
        RequestBudgetDecision.REMOVE_SEARCH, RequestBudgetDecision.REMOVE_TOOLS -> {
            val cleaned = if (decision == RequestBudgetDecision.REMOVE_SEARCH) noSearch else noTools
            if (cleaned == projected) throw RequestBudgetCancelled()
            // Historical measured count cannot change until the next provider response.
            // Send the explicitly approved cleaned copy once, retaining this projection for the round.
            remember(decision)
            PreparedRequest(cleaned, true)
        }
        RequestBudgetDecision.SEND_ONCE, RequestBudgetDecision.SEND_TURN -> {
            if (decision == RequestBudgetDecision.SEND_TURN) remember(removal)
            else if (key != null) saveApproval(null)
            PreparedRequest(projected, true)
        }
        RequestBudgetDecision.CANCEL -> { saveApproval(null); throw RequestBudgetCancelled() }
    }
}

/** Each actual call/collection is checked, including retries and tool continuations. */
internal class BudgetGuardProvider<T : ProviderSetting>(
    private val delegate: Provider<T>,
    private val decide: (suspend (RequestBudgetPrompt) -> RequestBudgetDecision)? = null,
    private val observe: ((BudgetObservation) -> Unit)? = null,
    private val budget: () -> RequestBudget,
) : Provider<T> by delegate {
    private var approval: TurnApproval? = null
    override suspend fun generateText(providerSetting: T, messages: List<UIMessage>, params: TextGenerationParams): TextGenerationResult {
        val prepared = prepare(messages, params, budget(), decide, { approval }, { approval = it }, observe)
        try {
            return delegate.generateText(providerSetting, prepared.messages, params)
        } catch (e: CancellationException) {
            approval = null
            throw e
        } catch (e: Throwable) {
            if (prepared.explicitlyApproved) { approval = null; throw RequestBudgetApprovedSendFailed(e) }
            throw e
        }
    }

    override suspend fun streamText(providerSetting: T, messages: List<UIMessage>, params: TextGenerationParams): Flow<StreamChunk> = flow {
        val prepared = prepare(messages, params, budget(), decide, { approval }, { approval = it }, observe)
        // Only guard upstream failures; do not wrap cancellation or a downstream collector failure.
        val upstream = try {
            delegate.streamText(providerSetting, prepared.messages, params)
        } catch (e: CancellationException) {
            approval = null
            throw e
        } catch (e: Throwable) {
            if (prepared.explicitlyApproved) { approval = null; throw RequestBudgetApprovedSendFailed(e) }
            throw e
        }
        emitAll(if (prepared.explicitlyApproved) upstream.catch { e ->
            if (e is CancellationException) { approval = null; throw e }
            approval = null
            throw RequestBudgetApprovedSendFailed(e)
        } else upstream)
    }
}
