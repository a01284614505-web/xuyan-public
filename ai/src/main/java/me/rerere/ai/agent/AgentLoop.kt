package me.rerere.ai.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.sum
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.ReasoningType
import me.rerere.ai.ui.StreamChunkHandler
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.finishReasoning
import me.rerere.ai.util.json
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// 输出为空的工具会被当成没执行过，之后每一步都会再执行一次，所以换成占位文本
private const val EMPTY_TOOL_OUTPUT = "(no output)"

private class StreamChunkHandlingException(override val cause: Throwable) : RuntimeException(cause)

internal class AgentLoop(
    private val request: AgentRequest,
    private val hooks: AgentHooks,
    private val events: FlowCollector<AgentEvent>,
) {
    private val history: List<UIMessage>

    // 本轮的助手消息；新的一轮在第一次请求模型时才创建
    private var message: UIMessage?

    init {
        val last = request.messages.lastOrNull()
        if (request.continueLast && last?.role == MessageRole.ASSISTANT && !last.isRpDirection) {
            history = request.messages.dropLast(1)
            message = last
        } else {
            history = request.messages
            message = null
        }
    }

    suspend fun run() {
        var steps = 0
        while (true) {
            val current = message
            var toolsExecuted = false
            if (current != null && current.getTools().any { !it.isExecuted }) {
                // Approval and result writes are keyed by call ID across the whole message.
                val calls = current.parts.filterIsInstance<UIMessagePart.Tool>()
                checkToolIdentities(calls.map { it.toolCallId }, calls.filterNot { it.isExecuted }.map { it.toolCallId })
                val pending = requestApprovals(current)
                if (pending.isNotEmpty()) return finish(AgentFinishReason.AwaitingApproval(pending))
                executeTools()
                toolsExecuted = true
            } else if (current != null && steps > 0) {
                return finish(AgentFinishReason.Completed)
            }
            if (steps == request.maxSteps) return finish(AgentFinishReason.StepLimitReached)
            // 只在刚执行完工具时问：接着一条已经执行完的消息继续时不问，否则暂停之后再运行又会立刻暂停
            if (toolsExecuted && hooks.shouldPause(checkNotNull(message))) return finish(AgentFinishReason.Paused)
            generateStep()
            steps++
        }
    }

    // 新的工具调用按定义判断是否需要审批，需要的标为 Pending；返回仍在等待审批的调用
    private suspend fun requestApprovals(current: UIMessage): Set<String> {
        val updated = current.copy(
            parts = current.parts.map { part ->
                if (part is UIMessagePart.Tool && !part.isExecuted &&
                    part.approvalState == ToolApprovalState.Auto &&
                    findTool(part.toolName)?.needsApproval?.invoke(part.inputAsJson()) == true
                ) {
                    part.copy(approvalState = ToolApprovalState.Pending)
                } else {
                    part
                }
            }
        )
        if (updated != current) update(updated)
        return updated.getTools().filter { it.isPending }.mapTo(LinkedHashSet()) { it.toolCallId }
    }

    private suspend fun generateStep() {
        appendPendingParts()
        val current = message
        val step = hooks.prepareStep(if (current == null) history else history + current)
        val params = step.params.copy(tools = request.tools)
        // 只带着追加内容创建的消息还没有模型 id
        val base = (current?.let { it.copy(modelId = it.modelId ?: params.model.id) } ?: UIMessage(
            role = MessageRole.ASSISTANT,
            parts = emptyList(),
            modelId = params.model.id,
        )).let { if (params.persistentReasoning) it.copy(isPersistentReasoningRun = true) else it }
        // Progress is local UI state; parent model receives only the final tool output, never snapshots or live-control IDs.
        val providerMessages = step.messages.map { message ->
            if (message.getTools().none { it.clientProgress != null }) message else message.copy(parts = message.parts.map {
                if (it is UIMessagePart.Tool && it.clientProgress != null) it.copy(clientProgress = null) else it
            })
        }
        suspend fun generateOnce(): UIMessage = if (request.stream) {
            stream(providerMessages, params, base)
        } else {
            generate(providerMessages, params, base)
        }
        var generated = generateOnce()
        // 仅在本步确实返回思考、却没有正文或工具调用时尝试一次；不要重试其他空响应。
        // 保留首次结果：第二次也为空时用户仍可查看原始思考，而不是丢失它。
        val newParts = generated.parts.drop(base.parts.size)
        if (request.allowEmptyReasoningRetry && !params.persistentReasoning && newParts.any { it is UIMessagePart.Reasoning && it.reasoning.isNotBlank() } &&
            !generated.hasOutputAfter(base.parts.size)) {
            val firstAttempt = generated
            update(base)
            val retry = generateOnce()
            generated = if (retry.hasOutputAfter(base.parts.size)) retry else firstAttempt
        }
        check(generated.parts.drop(base.parts.size).none {
            it is UIMessagePart.ServerTool && it.status == me.rerere.ai.ui.ServerToolStatus.IN_PROGRESS
        }) { "Server tool result was interrupted" }
        check(!params.persistentReasoning || generated.parts.drop(base.parts.size).none { it is UIMessagePart.Tool }) {
            "Unexpected client tool call in single-request persistent reasoning; no tool was executed."
        }
        update(hooks.finishStep(generated, newPartsFrom = base.parts.size).copy(finishedAt = now()))
    }

    // 续写普通回复时最后一个 part 不是执行完的工具或通知，这时追加会把续写变成新的一轮
    private suspend fun appendPendingParts() {
        val current = message
        if (current != null && !current.parts.lastOrNull().isModelsTurn()) return
        val parts = hooks.pendingParts()
        if (parts.isEmpty()) return
        val base = current ?: UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
        update(base.copy(parts = base.parts + parts))
    }

    private suspend fun stream(
        messages: List<UIMessage>,
        params: TextGenerationParams,
        base: UIMessage,
    ): UIMessage {
        // 多轮工具调用共用同一条助手消息，消息上已有的 usage 和耗时来自之前的步骤。
        // 本步从清空的统计开始（merge 只适合同一次请求内的快照），再与之前的步骤累加。
        val previousToolIds = base.getTools().mapTo(hashSetOf()) { it.toolCallId }
        val stepStart = base.copy(finishedAt = null, usage = null, generationTimeMs = null)
        return try {
            withRetry(if (params.persistentReasoning) RetryPolicy.NONE else request.retry, onRetry = { events.emit(AgentEvent.Retrying(it)) }) {
                // 每次重试都从本步开始时的消息重新合并，不会把重试的响应接在已经展示的半截回复后面；
                // 各次尝试共用同一个消息 id，调用方直接覆盖即可。
                val handler = StreamChunkHandler(params.model)
                val terminal = GenerationTerminal()
                var attempt = stepStart
                val requestMark = TimeSource.Monotonic.markNow()
                val metrics = VisibleStreamMetrics()
                request.provider.streamText(request.providerSetting, messages, params).collect { chunk ->
                    try {
                        val elapsed = requestMark.elapsedNow()
                        // The handler searches the entire assistant message by ID. Protect prior
                        // steps before emitting a preview, even for a delta without a start.
                        val callId = when (chunk) {
                            is StreamChunk.ToolCallStart -> chunk.id
                            is StreamChunk.ToolCallDelta -> chunk.id
                            is StreamChunk.ToolCallOutput -> chunk.id
                            else -> null
                        }
                        check(callId == null || callId !in previousToolIds) {
                            "Tool call ID reused across model steps. Previous tool results were preserved."
                        }
                        terminal.beforeChunk()
                        when (chunk) {
                            is StreamChunk.ToolCallStart -> terminal.start(chunk.id)
                            is StreamChunk.ToolCallDelta -> terminal.delta(chunk.id)
                            is StreamChunk.ToolCallEnd -> terminal.end(chunk.id)
                            is StreamChunk.Finish -> terminal.finish(chunk.finishReason,
                                attempt.parts.drop(base.parts.size).any { it is UIMessagePart.Tool })
                            else -> Unit
                        }
                        metrics.observe(chunk, elapsed)
                        attempt = handler.handle(listOf(attempt), chunk).single()
                        check(!params.persistentReasoning || attempt.parts.drop(base.parts.size).none { it is UIMessagePart.Tool }) {
                            "Unexpected client tool call in single-request persistent reasoning; no tool was executed."
                        }
                        // Only finishStep may publish a completed step, after collection succeeds.
                        if (chunk !is StreamChunk.Finish) {
                            // A saved preview may be resumed after a crash. Do not publish an executable
                            // client call until the provider has committed the entire batch.
                            val visible = attempt.copy(parts = attempt.parts.filterIndexed { index, part ->
                                index < base.parts.size || part !is UIMessagePart.Tool
                            })
                            preview(metrics.apply(visible.withStepStats(base, metrics.generationDuration(elapsed)), base, elapsed), newPartsFrom = base.parts.size)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // 合并失败或下游处理失败都不是网络故障，不能重放模型请求
                        throw StreamChunkHandlingException(e)
                    }
                }
                try {
                    terminal.requireFinished()
                } catch (e: IllegalStateException) {
                    throw StreamChunkHandlingException(e)
                }
                requestMark.elapsedNow().let { elapsed ->
                    metrics.apply(attempt.withStepStats(base, metrics.generationDuration(elapsed)), base, elapsed)
                }
            }
        } catch (e: StreamChunkHandlingException) {
            throw e.cause
        }
    }

    private suspend fun generate(
        messages: List<UIMessage>,
        params: TextGenerationParams,
        base: UIMessage,
    ): UIMessage {
        // 非流式拿不到首 token 时间，只能统计最后一次尝试的整个请求耗时
        var requestMark = TimeSource.Monotonic.markNow()
        val result = withRetry(if (params.persistentReasoning) RetryPolicy.NONE else request.retry, onRetry = { events.emit(AgentEvent.Retrying(it)) }) {
            requestMark = TimeSource.Monotonic.markNow()
            request.provider.generateText(request.providerSetting, messages, params)
        }
        GenerationTerminal().finish(result.finishReason, result.message.getTools().isNotEmpty())
        val requestTime = requestMark.elapsedNow()
        // 和流式一样只追加 part，不并进之前步骤的文本或推理里，否则 newPartsFrom 之后就不全是这一步的内容了。
        // 一次请求只有一份 usage；没有返回时保持为空，累加时沿用之前步骤的统计
        val generated = base.copy(
            finishedAt = null,
            parts = base.parts + result.message.parts,
            annotations = result.message.annotations.ifEmpty { base.annotations },
            modelId = params.model.id,
            usage = result.usage,
        ).finishReasoning().withStepStats(base, requestTime).copy(
            requestDurationMs = (base.requestDurationMs ?: 0L) + requestTime.inWholeMilliseconds,
        )
        preview(generated, newPartsFrom = base.parts.size)
        return generated
    }

    // 按调用顺序逐个执行，每执行完一个就更新一次，中途取消时已经执行的结果不会丢
    private suspend fun executeTools() {
        val tools = checkNotNull(message).getTools().filter { !it.isExecuted }
        for (tool in tools) {
            // 只给真正运行的工具计时；开始时先写一次，界面才能在执行中实时显示耗时
            val runs = tool.approvalState == ToolApprovalState.Auto || tool.approvalState == ToolApprovalState.Approved
            if (runs && tool.startedAt == null) {
                updateTool(tool.toolCallId) { it.copy(startedAt = Clock.System.now(), finishedAt = null) }
            }
            currentCoroutineContext().ensureActive()
            val output = execute(tool)
            updateTool(tool.toolCallId) {
                it.copy(output = output, finishedAt = if (runs) Clock.System.now() else it.finishedAt)
            }
        }
    }

    private suspend fun updateTool(toolCallId: String, transform: (UIMessagePart.Tool) -> UIMessagePart.Tool) {
        val current = checkNotNull(message)
        update(
            current.copy(
                parts = current.parts.map { part ->
                    if (part is UIMessagePart.Tool && part.toolCallId == toolCallId) transform(part) else part
                }
            )
        )
    }

    private suspend fun execute(tool: UIMessagePart.Tool): List<UIMessagePart> =
        when (val state = tool.approvalState) {
            is ToolApprovalState.Denied -> errorOutput(
                "Tool execution denied by user. Reason: ${state.reason.ifBlank { "No reason provided" }}"
            )

            is ToolApprovalState.Answered -> listOf(UIMessagePart.Text(state.answer))
            ToolApprovalState.Auto, ToolApprovalState.Approved -> runTool(tool)
            ToolApprovalState.Pending -> error("Tool ${tool.toolCallId} is still waiting for approval")
        }

    private suspend fun runTool(tool: UIMessagePart.Tool): List<UIMessagePart> = try {
        val definition = findTool(tool.toolName) ?: error("Tool ${tool.toolName} not found")
        val args = runCatching { json.parseToJsonElement(tool.input.ifBlank { "{}" }) }
            .getOrElse { error("Invalid tool arguments JSON for ${tool.toolName}") }
        val progressExecutor = definition.executeWithProgress
        // Only progress-aware executors have an interruption/recovery protocol.
        if (tool.startedAt != null && progressExecutor == null) {
            error("Previous execution interrupted. Outcome unknown. Verify before retrying.")
        }
        val output = if (progressExecutor == null) definition.execute(args) else progressExecutor(
            args,
            me.rerere.ai.core.ToolProgressContext(
                messageId = checkNotNull(message).id.toString(),
                callId = tool.toolCallId,
                interrupted = tool.startedAt != null,
                previous = tool.clientProgress,
                report = { progress -> updateTool(tool.toolCallId) { it.copy(clientProgress = progress) } },
            ),
        )
        output.ifEmpty { listOf(UIMessagePart.Text(EMPTY_TOOL_OUTPUT)) }
    } catch (e: TimeoutCancellationException) {
        // An enclosing timeout/Stop still cancels the run. A tool-local timeout ends this call.
        currentCoroutineContext().ensureActive()
        errorOutput("Tool timed out. Outcome unknown. Verify before retrying.")
    } catch (e: CancellationException) {
        // 取消必须向上传播，否则停止生成会被误报为工具执行错误
        throw e
    } catch (e: Throwable) {
        errorOutput(toolFailureSummary(e))
    }

    private fun findTool(name: String) = request.tools.find { it.name == name }

    private suspend fun update(updated: UIMessage) {
        message = updated
        events.emit(AgentEvent.MessageUpdated(updated))
    }

    // 生成中途的内容只发给调用方，这一步结束前循环内部一直基于原始内容合并
    private suspend fun preview(generating: UIMessage, newPartsFrom: Int) {
        events.emit(AgentEvent.MessageUpdated(hooks.previewStep(generating, newPartsFrom)))
    }

    private suspend fun finish(reason: AgentFinishReason) {
        events.emit(AgentEvent.Finished(checkNotNull(message), reason))
    }
}

// 这一步有没有真正给用户看的东西：只有思考、没有正文也没有工具调用，就算空
private fun UIMessage.hasOutputAfter(offset: Int): Boolean = parts.drop(offset).any { part ->
    when (part) {
        is UIMessagePart.Text -> part.text.isNotBlank()
        is UIMessagePart.Image, is UIMessagePart.Video, is UIMessagePart.Audio, is UIMessagePart.Document -> true
        is UIMessagePart.Tool, is UIMessagePart.ToolCall, is UIMessagePart.ToolResult, is UIMessagePart.ServerTool -> true
        else -> false
    }
}

private fun UIMessagePart?.isModelsTurn() =
    (this is UIMessagePart.Tool && isExecuted) || this is UIMessagePart.Notice

private fun errorOutput(error: String): List<UIMessagePart> =
    listOf(UIMessagePart.Text(buildJsonObject { put("error", error) }.toString()))

// 把本步的 usage 和生成耗时累加到之前步骤的统计上；接收者只带本步的 usage
private fun UIMessage.withStepStats(stepBase: UIMessage, stepTime: Duration): UIMessage = copy(
    usage = stepBase.usage.sum(usage),
    generationTimeMs = (stepBase.generationTimeMs ?: 0L) + stepTime.inWholeMilliseconds,
    // 上下文占用只看最后一次请求，usage 是多步累计值；本步未返回时上下文未知
    lastUsage = usage,
    stepCount = (stepBase.stepCount ?: 0) + 1,
)

private fun now() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())

/** Monotonic, local observations only. Metadata/usage do not count as generated text. */
internal class VisibleStreamMetrics {
    private var firstContent: Duration? = null
    private var firstText: Duration? = null
    private var firstSummary: Duration? = null
    private var lastText: Duration? = null
    private var characters: Int = 0

    fun observe(chunk: StreamChunk, elapsed: Duration) {
        val visible = when (chunk) {
            is StreamChunk.TextDelta -> {
                if (chunk.text.isNotEmpty()) {
                    if (firstText == null) firstText = elapsed
                    lastText = elapsed
                    characters += chunk.text.codePointCount(0, chunk.text.length)
                    true
                } else false
            }
            is StreamChunk.ReasoningDelta -> {
                if (chunk.reasoningType == ReasoningType.SUMMARY_TEXT && chunk.text.isNotEmpty() && firstSummary == null) firstSummary = elapsed
                chunk.text.isNotEmpty()
            }
            is StreamChunk.ToolCallDelta -> chunk.inputDelta.isNotEmpty() || chunk.toolNameDelta.isNotEmpty()
            is StreamChunk.ImageDelta -> chunk.data.isNotEmpty()
            is StreamChunk.ImageSnapshot -> chunk.data.isNotEmpty()
            else -> false
        }
        if (visible && firstContent == null) firstContent = elapsed
    }

    fun generationDuration(elapsed: Duration): Duration = firstContent?.let { elapsed - it } ?: Duration.ZERO

    fun apply(message: UIMessage, base: UIMessage, requestElapsed: Duration): UIMessage {
        val first = firstText
        val last = lastText
        // Do not infer a speed from a single snapshot; only accumulate measured intervals.
        val interval = if (first != null && last != null && last > first) (last - first).inWholeMilliseconds.takeIf { it > 0 } else null
        return message.copy(
            requestDurationMs = (base.requestDurationMs ?: 0L) + requestElapsed.inWholeMilliseconds,
            firstTextLatencyMs = base.firstTextLatencyMs ?: first?.inWholeMilliseconds,
            firstSummaryLatencyMs = base.firstSummaryLatencyMs ?: firstSummary?.inWholeMilliseconds,
            visibleTextDurationMs = interval?.let { (base.visibleTextDurationMs ?: 0L) + it } ?: base.visibleTextDurationMs,
            visibleTextCharacters = interval?.let { (base.visibleTextCharacters ?: 0) + characters } ?: base.visibleTextCharacters,
        )
    }
}

