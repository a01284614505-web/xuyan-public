package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.provider.stream.DecodeResult
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.provider.stream.StreamChunkDecoder
import me.rerere.ai.ui.OpenAIReasoningMetadata
import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.toMetadata
import me.rerere.ai.util.json
import me.rerere.ai.util.parseErrorDetail
import me.rerere.common.http.jsonObjectOrNull

// A summary whose provider item identity never arrives is display-only. Never turn
// the local stream key into a provider reasoning ID or replay an unbound item.
internal const val LOCAL_UNBOUND_SUMMARY = "local_unbound_responses_summary"

private val publicSummaryEvents = setOf(
    "response.reasoning_summary_text.delta",
    "response.reasoning_summary_part.added",
    "response.reasoning_summary_part.done",
    "response.reasoning_summary_text.done",
)

private data class PublicSummaryUpdate(
    val type: String,
    val summaryIndex: Int,
    val text: String?,
)

internal class ResponseApiStreamDecoder : StreamChunkDecoder {
    private val state = ResponseStreamState()

    override fun accept(event: SseEvent): DecodeResult {
        if (state.finished) return DecodeResult(completed = true)
        if (event.data == "[DONE]") return DecodeResult(state.finish(), completed = true)

        val payload = json.parseToJsonElement(event.data).jsonObject
        val eventType = payload["type"]?.jsonPrimitive?.contentOrNull ?: event.event
        val chunks = parseEvent(payload, eventType)
        val completed = eventType == "response.completed" || eventType == "response.incomplete" ||
            event.event == "response.completed" || event.event == "response.incomplete"
        return DecodeResult(chunks, completed)
    }

    override fun onClosed(): List<StreamChunk> = state.finish()

    private fun parseEvent(payload: JsonObject, eventType: String?): List<StreamChunk> {
        val chunkType = eventType ?: error("chunk type not found")
        val outputIndex = payload["output_index"]?.jsonPrimitive?.intOrNull
        val explicitItemId = payload["item_id"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
        val itemId = explicitItemId ?: outputIndex?.let { state.itemIdsByOutputIndex[it] }
        val contentIndex = payload["content_index"]?.jsonPrimitive?.intOrNull ?: 0
        val summaryIndex = payload["summary_index"]?.jsonPrimitive?.intOrNull ?: contentIndex
        val textId = itemId?.let { "$it:text:$contentIndex" }
        val contentReasoningId = itemId?.let { "$it:reasoning:content:$contentIndex" }

        if (chunkType in publicSummaryEvents) {
            val summaryText = if (chunkType == "response.reasoning_summary_text.delta") {
                payload["delta"]?.jsonPrimitive?.contentOrNull
            } else {
                payload["text"]?.jsonPrimitive?.contentOrNull
                    ?: payload["part"]?.jsonObjectOrNull?.get("text")?.jsonPrimitive?.contentOrNull
            }
            val update = PublicSummaryUpdate(chunkType, summaryIndex, summaryText)
            val summaryItemId = explicitItemId ?: itemId?.takeIf { it in state.reasoningMetadata }
            if (summaryItemId == null) {
                // Some compatible gateways omit item_id and send the summary before
                // output_item.added. Store only the provider's visible public text.
                if (outputIndex != null) state.deferPublicSummary(outputIndex, update)
                return emptyList()
            }
            val mappedIndex = state.associateOutputIndex(outputIndex, summaryItemId)
            // The event itself can carry the genuine provider identity even when a
            // gateway omits output_item.added/done completely.
            val metadata = state.reasoningMetadata.getOrPut(summaryItemId) {
                OpenAIReasoningMetadata(reasoningId = summaryItemId).toMetadata()
            }
            return state.flushPendingPublicSummary(mappedIndex, summaryItemId, metadata) +
                state.applyPublicSummary(summaryItemId, update, metadata)
        }

        return when (chunkType) {
            "response.output_text.delta" -> state.textDelta(
                textId ?: error("item_id not found"),
                payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            "response.reasoning_text.delta" -> state.reasoningDelta(
                contentReasoningId ?: error("item_id not found"),
                payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
                state.reasoningMetadata[itemId],
                ReasoningType.REASONING_TEXT,
            )
            "response.content_part.added" -> {
                val part = payload["part"]?.jsonObject ?: return emptyList()
                if (part["type"]?.jsonPrimitive?.contentOrNull == "output_text") {
                    state.startText(textId ?: error("item_id not found"))
                } else {
                    emptyList()
                }
            }
            "response.content_part.done", "response.output_text.done" ->
                state.endText(textId ?: error("item_id not found"))
            "response.reasoning_text.done" -> emptyList()
            "response.output_item.added" -> {
                val item = payload["item"]?.jsonObject ?: error("chunk item not found")
                val type = item["type"]?.jsonPrimitive?.content ?: error("chunk type not found")
                val id = if (type == "reasoning") item.reasoningItemId()
                    ?: outputIndex?.let { state.itemIdsByOutputIndex[it] }?.takeIf { it in state.reasoningMetadata }
                else item.itemIdOrCallId()
                if (id == null && type == "reasoning") {
                    // Do not abort the response solely because an abbreviated provider
                    // lifecycle omitted identity. Preserve only public summary snapshots.
                    if (outputIndex != null) state.deferPublicSummaryParts(outputIndex, item, final = false)
                    return emptyList()
                }
                if (id == null) error("chunk id not found")
                val mappedIndex = state.associateOutputIndex(outputIndex, id)
                when (type) {
                    "function_call" -> {
                        val callId = item["call_id"]?.jsonPrimitive?.contentOrNull ?: id
                        state.toolCallIdsByItemId[id] = callId
                        outputIndex?.let { state.toolCallIdsByOutputIndex[it] = callId }
                        state.startTool(
                            id = callId,
                            name = item["name"]?.jsonPrimitive?.contentOrNull ?: "",
                            initialInput = item["arguments"]?.jsonPrimitive?.contentOrNull ?: "",
                        )
                    }
                    "function_call_output" -> functionCallOutput(item)
                    "image_generation_call" -> state.startImage(id)
                    "reasoning" -> {
                        state.reasoningMetadata[id] = OpenAIReasoningMetadata(
                            reasoningId = id,
                            encryptedContent = item["encrypted_content"]?.jsonPrimitive?.contentOrNull
                                ?: state.reasoningMetadata[id]?.get("encrypted_content")?.jsonPrimitive?.contentOrNull,
                        ).toMetadata()
                        state.flushPendingPublicSummary(mappedIndex, id, state.reasoningMetadata[id]) +
                            state.readSummaryParts(id, item, state.reasoningMetadata[id], final = false)
                    }
                    else -> if (isOpenAIServerToolCall(type)) {
                        state.startServerTool(item.toOpenAIServerTool())
                    } else {
                        emptyList()
                    }
                }
            }
            "response.output_item.done" -> {
                val item = payload["item"]?.jsonObject ?: error("chunk item not found")
                val type = item["type"]?.jsonPrimitive?.content ?: error("chunk type not found")
                val id = if (type == "reasoning") item.reasoningItemId()
                    ?: outputIndex?.let { state.itemIdsByOutputIndex[it] }?.takeIf { it in state.reasoningMetadata }
                else item.itemIdOrCallId()
                if (id == null && type == "reasoning") {
                    if (outputIndex != null) state.deferPublicSummaryParts(outputIndex, item, final = true)
                    return emptyList()
                }
                if (id == null) error("chunk id not found")
                val mappedIndex = state.associateOutputIndex(outputIndex, id)
                when (type) {
                    "reasoning" -> state.completeReasoningItem(id, item, mappedIndex)
                    "image_generation_call" -> buildList {
                        addAll(state.startImage(id))
                        item["result"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotEmpty)?.let {
                            add(StreamChunk.ImageSnapshot(id, it))
                        }
                        addAll(state.endImage(id))
                    }
                    "function_call" -> state.endTool(state.toolCallIdsByItemId.remove(id) ?: id)
                    "function_call_output" -> functionCallOutput(item)
                    else -> if (isOpenAIServerToolCall(type)) {
                        val tool = item.toOpenAIServerTool()
                        state.endServerTool(
                            id = tool.toolCallId,
                            input = tool.input,
                            output = tool.output,
                            status = tool.status.takeUnless { it == ServerToolStatus.IN_PROGRESS }
                                ?: ServerToolStatus.COMPLETED,
                            metadata = tool.metadata,
                        )
                    } else {
                        emptyList()
                    }
                }
            }
            "response.function_call_arguments.delta" -> state.toolDelta(
                resolveToolCallId(payload, itemId, outputIndex),
                payload["delta"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            "response.function_call_arguments.done" -> {
                val toolCallId = resolveToolCallId(payload, itemId, outputIndex)
                buildList {
                    if (toolCallId !in state.toolIdsWithInput) {
                        addAll(state.toolDelta(
                            toolCallId,
                            payload["arguments"]?.jsonPrimitive?.contentOrNull ?: "",
                        ))
                    }
                    addAll(state.endTool(toolCallId))
                }
            }
            "response.image_generation_call.partial_image" -> {
                val requiredItemId = itemId ?: error("item_id not found")
                buildList {
                    addAll(state.startImage(requiredItemId))
                    add(StreamChunk.ImageSnapshot(
                        requiredItemId,
                        payload["partial_image_b64"]?.jsonPrimitive?.contentOrNull ?: "",
                    ))
                }
            }
            "response.completed", "response.incomplete" -> parseTerminalResponse(payload)
            "response.failed" -> failWithResponseError(payload)
            "error" -> failWithError(payload)
            else -> parseServerToolStatusEvent(chunkType, itemId)
        }
    }

    // 部分兼容网关的 arguments 事件不带 item_id，只带 call_id，依次回退到 call_id、output_index
    private fun resolveToolCallId(payload: JsonObject, itemId: String?, outputIndex: Int?): String =
        itemId?.let { state.toolCallIdsByItemId[it] ?: it }
            ?: payload["call_id"]?.jsonPrimitive?.contentOrNull
            ?: outputIndex?.let { state.toolCallIdsByOutputIndex[it] }
            ?: error("item_id not found")

    // 部分兼容网关会在服务端执行函数工具并下发 function_call_output，需挂到对应工具上，避免客户端重复执行
    private fun functionCallOutput(item: JsonObject): List<StreamChunk> {
        val callId = item["call_id"]?.jsonPrimitive?.contentOrNull ?: return emptyList()
        return state.endTool(callId) + StreamChunk.ToolCallOutput(callId, item.functionCallOutputText())
    }

    // function_call 的 item.id 在规范中是可选的，只有 call_id 必填
    private fun JsonObject.reasoningItemId(): String? =
        this["id"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)

    private fun JsonObject.itemIdOrCallId(): String? =
        reasoningItemId() ?: this["call_id"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)

    private fun parseTerminalResponse(payload: JsonObject): List<StreamChunk> {
        val response = payload["response"]?.jsonObject
        val status = response?.get("status")?.jsonPrimitive?.contentOrNull
            ?: payload["type"]?.jsonPrimitive?.contentOrNull?.removePrefix("response.")
        val incompleteReason = response?.get("incomplete_details")?.jsonObjectOrNull
            ?.get("reason")?.jsonPrimitive?.contentOrNull
        val finishReason = if (status == "incomplete" && incompleteReason != null) {
            "$status:$incompleteReason"
        } else {
            status
        }

        return buildList {
            // Some compatible providers send a summary only in the final response snapshot.
            (response?.get("output") as? JsonArray)?.forEachIndexed { index, output ->
                val item = output.jsonObjectOrNull ?: return@forEachIndexed
                if (item["type"]?.jsonPrimitive?.contentOrNull == "reasoning") {
                    val id = item.reasoningItemId()
                        ?: state.itemIdsByOutputIndex[index]?.takeIf { it in state.reasoningMetadata }
                    if (id != null) {
                        // The final output order is authoritative when the earlier
                        // index-only events did not have an item lifecycle mapping.
                        val mappedIndex = state.itemIdsByOutputIndex.entries.firstOrNull { it.value == id }?.key
                        val resolvedIndex = mappedIndex ?: index.takeIf {
                            state.itemIdsByOutputIndex[it] == null || state.itemIdsByOutputIndex[it] == id
                        }
                        if (resolvedIndex != null) state.itemIdsByOutputIndex[resolvedIndex] = id
                        addAll(state.completeReasoningItem(id, item, resolvedIndex))
                    } else {
                        // No provider identity; still make actual visible summary
                        // text readable locally, without opaque or synthesized IDs.
                        addAll(state.readUnboundSummary(index, item))
                    }
                }
            }
            parseResponsesUsage(response?.get("usage") as? JsonObject)?.let { add(StreamChunk.Usage(it)) }
            addAll(state.finish(
                finishReason = finishReason,
                responseId = response?.get("id")?.jsonPrimitive?.contentOrNull,
                model = response?.get("model")?.jsonPrimitive?.contentOrNull,
            ))
        }
    }

    private fun failWithResponseError(payload: JsonObject): Nothing {
        val response = payload["response"]?.jsonObject
        return failWithError(
            response?.get("error")?.takeUnless { it is JsonNull }
                ?: response
                ?: payload
        )
    }

    private fun failWithError(error: JsonElement): Nothing {
        state.abort()
        throw error.parseErrorDetail()
    }

    private fun parseServerToolStatusEvent(chunkType: String, itemId: String?): List<StreamChunk> {
        val event = chunkType.removePrefix("response.")
        val itemType = event.substringBeforeLast('.', missingDelimiterValue = "")
        val providerStatus = event.substringAfterLast('.', missingDelimiterValue = "")
        if (!isOpenAIServerToolCall(itemType) || itemId == null) return emptyList()

        return when (providerStatus) {
            "completed" -> state.endServerTool(itemId, status = ServerToolStatus.COMPLETED)
            "failed", "cancelled", "incomplete" ->
                state.endServerTool(itemId, status = ServerToolStatus.FAILED)
            else -> state.startServerTool(itemId, itemType.removeSuffix("_call"))
        }
    }

    private class ResponseStreamState {
        val itemIdsByOutputIndex = mutableMapOf<Int, String>()
        val toolCallIdsByItemId = mutableMapOf<String, String>()
        val toolCallIdsByOutputIndex = mutableMapOf<Int, String>()
        val toolIdsWithInput = mutableSetOf<String>()
        val reasoningMetadata = mutableMapOf<String, JsonObject>()

        // 文本 id（item:text:index）到当前 part id。xAI 在服务端工具前后都往同一个 message item 写正文，
        // 中间插进了其他 part 时要另起一段，part 才能按生成顺序排列
        private val openTexts = linkedMapOf<String, String>()
        private val textSegmentCounts = mutableMapOf<String, Int>()
        private val interruptedTextIds = mutableSetOf<String>()
        private val openReasoningIds = linkedSetOf<String>()
        private val knownReasoningIds = linkedSetOf<String>()
        private val completedReasoningItems = mutableSetOf<String>()
        private val summaries = mutableMapOf<String, String>()
        private val authoritativeSummaryIds = mutableSetOf<String>()
        private val completedSummaryParts = mutableSetOf<String>()
        private val pendingPublicSummaries = linkedMapOf<Int, MutableList<PublicSummaryUpdate>>()
        private val unboundSummaryMetadata = JsonObject(mapOf(LOCAL_UNBOUND_SUMMARY to JsonPrimitive(true)))
        private val openImageIds = linkedSetOf<String>()
        private val openToolIds = linkedSetOf<String>()
        private val openServerToolIds = linkedSetOf<String>()
        private val knownServerToolIds = mutableSetOf<String>()
        var finished = false
            private set

        fun abort() {
            finished = true
        }

        /** Keep an index bound to its established item; contradictory compatible
         * gateway events may still use their actual explicit ID, never steal another. */
        fun associateOutputIndex(index: Int?, id: String): Int? {
            if (index == null || itemIdsByOutputIndex[index]?.let { it != id } == true) return null
            itemIdsByOutputIndex[index] = id
            return index
        }

        fun startText(id: String): List<StreamChunk> = buildList {
            if (interruptedTextIds.remove(id)) addAll(endText(id))
            if (id !in openTexts) {
                val segment = textSegmentCounts.merge(id, 1, Int::plus)!! - 1
                val partId = if (segment == 0) id else "$id#$segment"
                openTexts[id] = partId
                add(StreamChunk.TextStart(partId))
            }
        }
        fun textDelta(id: String, text: String) = startText(id) + StreamChunk.TextDelta(openTexts.getValue(id), text)
        fun endText(id: String): List<StreamChunk> {
            interruptedTextIds.remove(id)
            return listOfNotNull(openTexts.remove(id)?.let(StreamChunk::TextEnd))
        }

        // 正文之后追加了新的 part，正文再有内容就得写到新 part 里
        private fun interruptTexts() {
            interruptedTextIds += openTexts.keys
        }

        fun startReasoning(id: String, metadata: JsonObject?, reasoningType: ReasoningType) =
            if (openReasoningIds.add(id)) {
                if (knownReasoningIds.add(id)) interruptTexts()
                listOf(StreamChunk.ReasoningStart(id, metadata, reasoningType))
            } else {
                emptyList()
            }
        fun reasoningDelta(
            id: String,
            text: String,
            metadata: JsonObject?,
            reasoningType: ReasoningType,
        ): List<StreamChunk> {
            if (reasoningType == ReasoningType.SUMMARY_TEXT) {
                summaries[id] = summaries[id].orEmpty() + text
            }
            return startReasoning(id, metadata, reasoningType) +
                StreamChunk.ReasoningDelta(id, text, metadata, reasoningType)
        }

        fun deferPublicSummary(outputIndex: Int, update: PublicSummaryUpdate) {
            pendingPublicSummaries.getOrPut(outputIndex) { mutableListOf() }.add(update)
        }

        fun deferPublicSummaryParts(outputIndex: Int, item: JsonObject, final: Boolean) {
            (item["summary"] as? JsonArray).orEmpty().forEachIndexed { index, element ->
                val part = element.jsonObjectOrNull ?: return@forEachIndexed
                if (part["type"]?.jsonPrimitive?.contentOrNull != "summary_text") return@forEachIndexed
                val text = part["text"]?.jsonPrimitive?.contentOrNull ?: return@forEachIndexed
                val type = if (final) "response.reasoning_summary_part.done" else "response.reasoning_summary_part.added"
                deferPublicSummary(outputIndex, PublicSummaryUpdate(type, index, text))
            }
        }

        fun applyPublicSummary(itemKey: String, update: PublicSummaryUpdate, metadata: JsonObject?): List<StreamChunk> {
            val id = "$itemKey:reasoning:summary:${update.summaryIndex}"
            return when (update.type) {
                "response.reasoning_summary_text.delta" ->
                    if (id in completedSummaryParts || itemKey in completedReasoningItems) emptyList()
                    else reasoningDelta(id, update.text.orEmpty(), metadata, ReasoningType.SUMMARY_TEXT)
                "response.reasoning_summary_part.added" ->
                    if (id in completedSummaryParts || itemKey in completedReasoningItems) emptyList()
                    else startReasoning(id, metadata, ReasoningType.SUMMARY_TEXT) +
                        (update.text?.let { summarySnapshot(id, it, metadata, final = false) } ?: emptyList())
                else -> update.text?.let { summarySnapshot(id, it, metadata) } ?: emptyList()
            }
        }

        fun flushPendingPublicSummary(outputIndex: Int?, itemKey: String, metadata: JsonObject?): List<StreamChunk> {
            val pending = outputIndex?.let { pendingPublicSummaries.remove(it) }.orEmpty()
            return pending.groupBy { it.summaryIndex }.flatMap { (index, updates) ->
                val id = "$itemKey:reasoning:summary:$index"
                val existing = summaries[id].orEmpty()
                val finalSnapshot = updates.lastOrNull {
                    it.type in setOf("response.reasoning_summary_text.done", "response.reasoning_summary_part.done") &&
                        !it.text.isNullOrEmpty()
                }
                when {
                    // A later completed snapshot already contains the earlier fragments.
                    id in completedSummaryParts && id in authoritativeSummaryIds -> emptyList()
                    // An earlier full completion is never just a prefix of later deltas.
                    finalSnapshot != null -> applyPublicSummary(itemKey, finalSnapshot, metadata)
                    // Never append pending deltas behind an authoritative snapshot.
                    id in authoritativeSummaryIds -> emptyList()
                    existing.isEmpty() -> updates.flatMap { applyPublicSummary(itemKey, it, metadata) }
                    else -> {
                        // If a later item-id-only delta arrived before the mapping,
                        // the deferred fragments belong before the already seen text.
                        val prefix = updates.fold("") { current, update ->
                            when (update.type) {
                                "response.reasoning_summary_text.delta" -> current + update.text.orEmpty()
                                else -> update.text?.takeIf(String::isNotEmpty) ?: current
                            }
                        }
                        if (prefix.isEmpty()) emptyList()
                        else {
                            val combined = prefix + existing
                            summaries[id] = combined
                            startReasoning(id, metadata, ReasoningType.SUMMARY_TEXT) +
                                StreamChunk.ReasoningDelta(id, combined, metadata, ReasoningType.SUMMARY_TEXT, replace = true)
                        }
                    }
                }
            }
        }

        fun readUnboundSummary(outputIndex: Int, item: JsonObject? = null): List<StreamChunk> {
            val localKey = "local-unbound-output-index:$outputIndex"
            return flushPendingPublicSummary(outputIndex, localKey, unboundSummaryMetadata) +
                (item?.let { readSummaryParts(localKey, it, unboundSummaryMetadata) } ?: emptyList())
        }

        // Final summary snapshots are authoritative. Do not append them to deltas a second time.
        fun summarySnapshot(id: String, text: String, metadata: JsonObject?, final: Boolean = true): List<StreamChunk> {
            if (final) completedSummaryParts.add(id)
            if (text.isEmpty()) return emptyList()
            authoritativeSummaryIds.add(id)
            if (summaries[id] == text) return emptyList()
            summaries[id] = text
            return startReasoning(id, metadata, ReasoningType.SUMMARY_TEXT) +
                StreamChunk.ReasoningDelta(id, text, metadata, ReasoningType.SUMMARY_TEXT, replace = true)
        }

        fun readSummaryParts(itemId: String, item: JsonObject, metadata: JsonObject?, final: Boolean = true): List<StreamChunk> =
            (item["summary"] as? JsonArray).orEmpty().flatMapIndexed { index, element ->
                val part = element.jsonObjectOrNull ?: return@flatMapIndexed emptyList()
                if (part["type"]?.jsonPrimitive?.contentOrNull != "summary_text") return@flatMapIndexed emptyList()
                val text = part["text"]?.jsonPrimitive?.contentOrNull ?: return@flatMapIndexed emptyList()
                summarySnapshot("$itemId:reasoning:summary:$index", text, metadata, final)
            }

        fun completeReasoningItem(itemId: String, item: JsonObject, outputIndex: Int? = null): List<StreamChunk> {
            val metadata = OpenAIReasoningMetadata(
                reasoningId = itemId,
                encryptedContent = item["encrypted_content"]?.jsonPrimitive?.contentOrNull
                    ?: reasoningMetadata[itemId]?.get("encrypted_content")?.jsonPrimitive?.contentOrNull,
            ).toMetadata()
            val previousMetadata = reasoningMetadata.put(itemId, metadata)
            return buildList {
                addAll(flushPendingPublicSummary(outputIndex, itemId, metadata))
                addAll(readSummaryParts(itemId, item, metadata))
                if (itemId !in completedReasoningItems || previousMetadata != metadata ||
                    openReasoningIds.any { it.startsWith("$itemId:reasoning:") }) {
                    addAll(endReasoningItem(itemId, metadata))
                }
            }
        }

        fun endReasoning(id: String, metadata: JsonObject?) =
            if (openReasoningIds.remove(id)) listOf(StreamChunk.ReasoningEnd(id, metadata)) else emptyList()

        fun endReasoningItem(itemId: String, metadata: JsonObject?): List<StreamChunk> {
            completedReasoningItems.add(itemId)
            val ids = knownReasoningIds.filter { it.startsWith("$itemId:reasoning:") }
            if (ids.isNotEmpty()) return ids.map { id ->
                openReasoningIds.remove(id)
                StreamChunk.ReasoningEnd(id, metadata)
            }

            // encrypted_content can occur without a public summary; retain it only as metadata.
            val id = "$itemId:reasoning:metadata:0"
            return startReasoning(id, metadata, ReasoningType.REASONING_TEXT) + endReasoning(id, metadata)
        }

        fun startImage(id: String) = if (openImageIds.add(id)) {
            interruptTexts()
            listOf(StreamChunk.ImageStart(id))
        } else {
            emptyList()
        }
        fun endImage(id: String) = if (openImageIds.remove(id)) listOf(StreamChunk.ImageEnd(id)) else emptyList()
        fun startTool(id: String, name: String, initialInput: String): List<StreamChunk> = buildList {
            if (openToolIds.add(id)) {
                interruptTexts()
                add(StreamChunk.ToolCallStart(id, name))
            }
            if (initialInput.isNotEmpty()) addAll(toolDelta(id, initialInput))
        }
        fun toolDelta(id: String, input: String): List<StreamChunk> = buildList {
            if (openToolIds.add(id)) {
                interruptTexts()
                add(StreamChunk.ToolCallStart(id))
            }
            if (input.isNotEmpty()) {
                toolIdsWithInput += id
                add(StreamChunk.ToolCallDelta(id, inputDelta = input))
            }
        }
        fun endTool(id: String) = if (openToolIds.remove(id)) {
            toolIdsWithInput.remove(id)
            listOf(StreamChunk.ToolCallEnd(id))
        } else {
            emptyList()
        }

        fun startServerTool(tool: me.rerere.ai.ui.UIMessagePart.ServerTool): List<StreamChunk> =
            startServerTool(tool.toolCallId, tool.toolName, tool.input, tool.metadata)

        fun startServerTool(
            id: String,
            toolName: String,
            input: kotlinx.serialization.json.JsonElement? = null,
            metadata: JsonObject? = null,
        ): List<StreamChunk> = if (openServerToolIds.add(id)) {
            if (knownServerToolIds.add(id)) interruptTexts()
            listOf(StreamChunk.ServerToolStart(id, toolName, input, metadata))
        } else if (input != null || metadata != null) {
            listOf(StreamChunk.ServerToolStart(id, toolName, input, metadata))
        } else {
            emptyList()
        }

        fun endServerTool(
            id: String,
            input: kotlinx.serialization.json.JsonElement? = null,
            output: kotlinx.serialization.json.JsonElement? = null,
            status: ServerToolStatus,
            metadata: JsonObject? = null,
        ): List<StreamChunk> {
            openServerToolIds.remove(id)
            // 没收到开始事件时 part 在这里新建
            if (knownServerToolIds.add(id)) interruptTexts()
            return listOf(StreamChunk.ServerToolEnd(id, input, output, status, metadata))
        }

        fun finish(
            finishReason: String? = null,
            responseId: String? = null,
            model: String? = null,
        ): List<StreamChunk> {
            if (finished) return emptyList()
            finished = true
            return buildList {
                // No item identity ever arrived. Keep received public text visible
                // but mark it local-only so it won't be replayed in later requests.
                pendingPublicSummaries.keys.toList().forEach { addAll(readUnboundSummary(it)) }
                openTexts.keys.toList().forEach { addAll(endText(it)) }
                reasoningMetadata.toMap().filterKeys { it !in completedReasoningItems }.forEach { (itemId, metadata) ->
                    addAll(endReasoningItem(itemId, metadata))
                }
                openReasoningIds.toList().forEach { addAll(endReasoning(it, null)) }
                openImageIds.toList().forEach { addAll(endImage(it)) }
                openToolIds.toList().forEach { addAll(endTool(it)) }
                openServerToolIds.clear()
                add(StreamChunk.Finish(finishReason, responseId, model))
            }
        }
    }
}
