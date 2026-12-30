package me.rerere.ai.agent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.providers.openai.ChatCompletionsStreamDecoder
import me.rerere.ai.provider.stream.SseEvent
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AgentLoopTest {
    private val model = Model(modelId = "test-model")
    private val provider = FakeProvider()
    private val hooks = RecordingHooks(model)

    private fun request(
        messages: List<UIMessage> = listOf(UIMessage.user("hi")),
        tools: List<Tool> = emptyList(),
        stream: Boolean = true,
        maxSteps: Int = 256,
        retry: RetryPolicy = RetryPolicy.NONE,
        target: FakeProvider = provider,
    ) = AgentRequest(
        provider = target,
        providerSetting = ProviderSetting.OpenAI(),
        messages = messages,
        tools = tools,
        stream = stream,
        maxSteps = maxSteps,
        retry = retry,
    )

    private suspend fun runToEnd(
        request: AgentRequest = request(),
        hooks: AgentHooks = this.hooks,
    ) = runAgent(request, hooks).toList()

    @Test fun interruptedAttemptsNeverCommitOrExecute() = runTest {
        var executed = 0
        val tools = listOf(tool("write") { executed++; ok() })
        provider.stream { text("early EOF") }
        provider.stream { text("partial"); emit(StreamChunk.Finish(null)) }
        provider.stream { text("truncated"); emit(StreamChunk.Finish("length")) }
        provider.stream { emit(StreamChunk.ToolCallStart("id", "write")); finish() }
        provider.stream { toolCall("id", "write"); emit(StreamChunk.Finish("incomplete")) }
        provider.stream { finish(); text("late") }
        repeat(6) {
            assertTrue(runCatching { runToEnd(request(tools = tools)) }.exceptionOrNull() is IllegalStateException)
        }
        assertEquals(6, provider.requests.size)
        assertEquals(0, executed)
        assertTrue(hooks.newPartsFrom.isEmpty())
    }

    @Test fun missingNonStreamingReasonCannotCommit() = runTest {
        provider.result(UIMessage.assistant("partial"), reason = null)
        assertTrue(runCatching { runToEnd(request(stream = false)) }.exceptionOrNull() is IllegalStateException)
        assertTrue(hooks.newPartsFrom.isEmpty())
    }

    // 模拟会改内容的输出转换：给这一步新增的文本加后缀，之前步骤的文本不能被重复处理，也不能漏掉
    private val suffixHooks = object : AgentHooks by hooks {
        override suspend fun finishStep(message: UIMessage, newPartsFrom: Int) = message.copy(
            parts = message.parts.mapIndexed { index, part ->
                if (index >= newPartsFrom && part is UIMessagePart.Text) part.copy(text = part.text + "!") else part
            }
        )
    }

    @Test
    fun `signed direction starts a separate response`() = runTest {
        val direction = UIMessage.assistant("Guide: onward").copy(isRpDirection = true)
        provider.stream {
            text("new scene")
            finish()
        }
        val reply = runToEnd(request(messages = listOf(direction))).finished().message
        assertTrue(direction.id != reply.id)
        assertEquals(listOf("new scene"), reply.texts())
        assertEquals(direction.id, hooks.prepared.single().single().id)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun missingFinalUsageDoesNotReuseToolStepMeasurement() = runTest {
        provider.stream {
            toolCall("call-1", "search")
            usage(100, 10)
            finish()
        }
        provider.stream {
            text("answer")
            finish()
        }
        val message = runToEnd(request(tools = listOf(tool("search")))).finished().message
        assertEquals(100, message.usage?.promptTokens)
        assertNull(message.lastUsage)
        assertNull(message.contextTokens())
    }

    @Test
    fun `reply without tool calls completes after one request`() = runTest {
        provider.stream {
            text("hello")
            finish()
        }

        val events = runToEnd()

        val finished = events.finished()
        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(listOf("hello"), finished.message.texts())
        assertEquals(MessageRole.ASSISTANT, finished.message.role)
        assertEquals(model.id, finished.message.modelId)
        assertNotNull(finished.message.finishedAt)
        assertEquals(1, provider.requests.size)
        // 第一步还没有内容的助手消息不能发给模型
        assertEquals(listOf(MessageRole.USER), hooks.prepared.single().map { it.role })
        assertEquals(setOf(finished.message.id), events.messageIds())
    }

    @Test
    fun `tool results go back to the model inside the same assistant message`() = runTest {
        val received = mutableListOf<JsonElement>()
        val search = tool("search") { args ->
            received += args
            listOf(UIMessagePart.Text("result"))
        }
        provider.stream {
            toolCall("call-1", "search", """{"q":"kotlin"}""")
            finish()
        }
        provider.stream {
            text("answer")
            finish()
        }

        val finished = runToEnd(request(tools = listOf(search))).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals("kotlin", received.single().jsonObject["q"]?.jsonPrimitive?.content)
        assertEquals("result", finished.message.tool("call-1").outputText())
        assertEquals(listOf("answer"), finished.message.texts())
        // 第二步发给模型的是带工具结果的同一条助手消息，工具声明来自 AgentRequest
        val second = provider.requests[1]
        assertEquals(finished.message.id, second.messages.last().id)
        assertTrue(second.messages.last().tool("call-1").isExecuted)
        assertEquals(listOf("search"), second.params.tools.map { it.name })
        // 第二步新生成的 part 从工具调用之后开始
        assertEquals(listOf(0, 1), hooks.newPartsFrom)
    }

    @Test
    fun `a tool needing approval holds back the whole batch`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("write", needsApproval = true) {
                executed += "write"
                ok()
            },
            tool("read") {
                executed += "read"
                ok()
            },
        )
        provider.stream {
            toolCall("call-1", "write")
            toolCall("call-2", "read")
            finish()
        }

        val finished = runToEnd(request(tools = tools)).finished()

        assertEquals(AgentFinishReason.AwaitingApproval(setOf("call-1")), finished.reason)
        assertEquals(ToolApprovalState.Pending, finished.message.tool("call-1").approvalState)
        assertEquals(ToolApprovalState.Auto, finished.message.tool("call-2").approvalState)
        assertTrue(executed.isEmpty())
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `resuming after approval runs every remaining tool in call order`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("write", needsApproval = true) {
                executed += "write"
                ok()
            },
            tool("read") {
                executed += "read"
                ok()
            },
        )
        val user = UIMessage.user("hi")
        provider.stream {
            toolCall("call-1", "write")
            toolCall("call-2", "read")
            finish()
        }
        val waiting = runToEnd(request(messages = listOf(user), tools = tools)).finished().message

        provider.stream {
            text("done")
            finish()
        }
        val approved = waiting.withApproval("call-1", ToolApprovalState.Approved)
        val finished = runToEnd(request(messages = listOf(user, approved), tools = tools)).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(listOf("write", "read"), executed)
        assertEquals(waiting.id, finished.message.id)
        assertTrue(provider.requests[1].messages.last().getTools().all { it.isExecuted })
    }

    @Test
    fun `progress tool waits for approval and sends one final result to parent`() = runTest {
        var calls = 0
        val delegate = Tool(
            name = "delegate_subagents", description = "test",
            needsApproval = { true },
            executeWithProgress = { _, ctx ->
                calls++
                assertEquals("batch", ctx.callId)
                assertFalse(ctx.interrupted)
                ctx.report("running")
                ctx.report("terminal")
                listOf(UIMessagePart.Text("aggregate"))
            },
            execute = { error("wrong execution path") },
        )
        val user = UIMessage.user("hi")
        provider.stream { toolCall("batch", "delegate_subagents"); finish() }
        val waiting = runToEnd(request(messages = listOf(user), tools = listOf(delegate))).finished()
        assertEquals(AgentFinishReason.AwaitingApproval(setOf("batch")), waiting.reason)
        assertEquals(0, calls)
        provider.stream { text("One parent summary"); finish() }
        val approved = waiting.message.withApproval("batch", ToolApprovalState.Approved)
        val events = runToEnd(request(messages = listOf(user, approved), tools = listOf(delegate)))
        assertTrue(events.filterIsInstance<AgentEvent.MessageUpdated>().any {
            it.message.getTools().any { tool -> tool.toolCallId == "batch" && tool.clientProgress == "running" && !tool.isExecuted }
        })
        val finished = events.finished().message
        assertEquals(waiting.message.id, finished.id)
        assertEquals(1, calls)
        assertEquals("aggregate", finished.tool("batch").outputText())
        assertEquals("terminal", finished.tool("batch").clientProgress)
        assertEquals(2, provider.requests.size)
        assertEquals("aggregate", provider.requests.last().messages.last().tool("batch").outputText())
        assertNull(provider.requests.last().messages.last().tool("batch").clientProgress)
    }

    @Test
    fun `progress tool receives exact interrupted call identity and persisted state on resume`() = runTest {
        val message = assistant(UIMessagePart.Tool("replay", "delegate_subagents", "{}",
            approvalState = ToolApprovalState.Approved, startedAt = kotlin.time.Clock.System.now(), clientProgress = "partial"))
        var dispatched = 0
        val delegate = Tool(name = "delegate_subagents", description = "test", needsApproval = { true },
            executeWithProgress = { _, ctx ->
                assertEquals(message.id.toString(), ctx.messageId)
                assertEquals("replay", ctx.callId)
                assertEquals("partial", ctx.previous)
                if (!ctx.interrupted) dispatched++
                listOf(UIMessagePart.Text("interrupted, no re-run"))
            }, execute = { error("wrong execution path") })
        provider.stream { text("Report interruption"); finish() }
        val finished = runToEnd(request(messages = listOf(UIMessage.user("hi"), message), tools = listOf(delegate))).finished().message
        assertEquals(0, dispatched)
        assertEquals("interrupted, no re-run", finished.tool("replay").outputText())
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `resuming re-checks approval for tools that have not been decided`() = runTest {
        var executed = false
        val tools = listOf(tool("shell", needsApproval = true) {
            executed = true
            ok()
        })
        val message = assistant(UIMessagePart.Tool("call-1", "shell", "{}"))

        val finished = runToEnd(request(messages = listOf(UIMessage.user("hi"), message), tools = tools)).finished()

        assertEquals(AgentFinishReason.AwaitingApproval(setOf("call-1")), finished.reason)
        assertFalse(executed)
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun `denied and answered tools get outputs without executing`() = runTest {
        val executed = mutableListOf<String>()
        val tools = listOf(
            tool("ask_user", needsApproval = true) {
                executed += "ask_user"
                ok()
            },
            tool("delete", needsApproval = true) {
                executed += "delete"
                ok()
            },
        )
        val message = assistant(
            UIMessagePart.Tool("call-1", "ask_user", "{}", approvalState = ToolApprovalState.Answered("blue")),
            UIMessagePart.Tool("call-2", "delete", "{}", approvalState = ToolApprovalState.Denied("too risky")),
        )
        provider.stream {
            text("ok")
            finish()
        }

        val finished = runToEnd(request(messages = listOf(UIMessage.user("hi"), message), tools = tools)).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals("blue", finished.message.tool("call-1").outputText())
        assertTrue(finished.message.tool("call-2").outputText().contains("too risky"))
        assertTrue(executed.isEmpty())
        // 没有真正运行的工具不计时
        assertNull(finished.message.tool("call-1").startedAt)
        assertNull(finished.message.tool("call-2").startedAt)
    }

    @Test
    fun `stopping during tool execution keeps results of tools that already ran`() = runTest {
        val secondStarted = CompletableDeferred<Unit>()
        val tools = listOf(
            tool("first") { listOf(UIMessagePart.Text("first done")) },
            tool("second") {
                secondStarted.complete(Unit)
                awaitCancellation()
            },
        )
        provider.stream {
            toolCall("call-1", "first")
            toolCall("call-2", "second")
            finish()
        }

        val events = mutableListOf<AgentEvent>()
        val job = launch { runAgent(request(tools = tools), hooks).toList(events) }
        secondStarted.await()
        job.cancelAndJoin()

        val last = (events.last() as AgentEvent.MessageUpdated).message
        assertEquals("first done", last.tool("call-1").outputText())
        assertNotNull(last.tool("call-1").startedAt)
        assertNotNull(last.tool("call-1").finishedAt)
        assertFalse(last.tool("call-2").isExecuted)
        // 开始执行时就写入了 startedAt，界面能实时计时
        assertNotNull(last.tool("call-2").startedAt)
        assertNull(last.tool("call-2").finishedAt)
    }

    @Test
    fun ambiguousToolDefinitionsCannotConsumeAnApproval() = runTest {
        var writes = 0
        val approved = assistant(UIMessagePart.Tool("id", "write", "{}", approvalState = ToolApprovalState.Approved))
        val defs = listOf(tool("write") { writes++; ok() }, tool("write", needsApproval = true) { writes++; ok() })
        val rejected = runCatching { runToEnd(request(listOf(UIMessage.user("hi"), approved), defs)) }
        assertTrue(rejected.exceptionOrNull() is IllegalArgumentException)
        assertTrue(provider.requests.isEmpty())
        assertEquals(0, writes)
        provider.stream { text("done"); finish() }
        runToEnd(request(listOf(UIMessage.user("hi"), approved), defs.takeLast(1)))
        assertEquals(1, writes)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun interruptedWriteIsNotReplayedOnContinuation() = runTest {
        val started = CompletableDeferred<Unit>()
        var writes = 0
        val tools = listOf(tool("write") {
            if (++writes == 1) {
                started.complete(Unit)
                awaitCancellation()
            }
            ok()
        })
        provider.stream { toolCall("id", "write"); finish() }
        provider.stream { text("verify"); finish() }
        val events = mutableListOf<AgentEvent>()
        val job = launch { runAgent(request(tools = tools), hooks).toList(events) }
        started.await()
        job.cancelAndJoin()
        val interrupted = (events.last() as AgentEvent.MessageUpdated).message
        val resumed = runToEnd(request(listOf(UIMessage.user("hi"), interrupted), tools)).finished()
        assertEquals(1, writes)
        assertEquals(interrupted.tool("id").startedAt, resumed.message.tool("id").startedAt)
        assertTrue(provider.requests.last().messages.last().tool("id").outputText().contains("Outcome unknown"))
    }

    @Test
    fun localToolTimeoutCompletesBatchOnce() = runTest {
        val runs = mutableListOf<String>()
        val tools = listOf(
            tool("slow") {
                runs += "slow"
                kotlinx.coroutines.withTimeout(10L) { awaitCancellation() }
            },
            tool("next") { runs += "next"; ok() },
        )
        provider.stream { toolCall("a", "slow"); toolCall("b", "next"); finish() }
        provider.stream { text("done"); finish() }
        val message = runToEnd(request(tools = tools)).finished().message
        assertEquals(listOf("slow", "next"), runs)
        assertTrue(message.tool("a").outputText().contains("timed out"))
        assertTrue(message.getTools().all { it.isExecuted })
        assertEquals(2, provider.requests.size)
    }

    @Test
    fun `two streams without provider IDs keep split arguments and separate results`() = runTest {
        var runs = 0
        val tools = listOf(tool("write") { listOf(UIMessagePart.Text("result-${++runs}")) })
        repeat(2) {
            provider.stream {
                val decoder = ChatCompletionsStreamDecoder()
                for (frame in listOf(
                    """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"write","arguments":"{"}}]}}]}""",
                    """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"}"}}]}}]}""",
                    "[DONE]",
                )) {
                    for (chunk in decoder.accept(SseEvent(data = frame)).chunks) emit(chunk)
                }
            }
        }
        provider.stream { text("done"); finish() }
        val calls = runToEnd(request(tools = tools)).finished().message.getTools()
        assertEquals(2, runs)
        assertEquals(2, calls.map { it.toolCallId }.distinct().size)
        assertEquals(listOf("{}", "{}"), calls.map { it.input })
        assertEquals(listOf("result-1", "result-2"), calls.map { it.outputText() })
    }

    @Test
    fun `later stream cannot rewrite an executed call via start delta or output`() = runTest {
        for (bad in listOf(
            StreamChunk.ToolCallStart("old", "write"),
            StreamChunk.ToolCallDelta("old", inputDelta = "bad"),
            StreamChunk.ToolCallOutput("old", "bad"),
        )) {
            val previous = assistant(UIMessagePart.Tool("old", "write", "{}", output = ok()))
            provider.stream { emit(bad); finish() }
            val failure = runCatching {
                runToEnd(request(messages = listOf(UIMessage.user("hi"), previous)))
            }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("reused across model steps"))
            assertEquals("{}", previous.tool("old").input)
            assertEquals("ok", previous.tool("old").outputText())
        }
    }

    @Test
    fun `resumed duplicate call IDs cannot execute or overwrite another result`() = runTest {
        var count = 0
        val tools = listOf(tool("write") { count++; ok() })
        val message = assistant(
            UIMessagePart.Tool("same", "write", "{}"),
            UIMessagePart.Tool("same", "write", "{}"),
        )
        val failure = runCatching {
            runToEnd(request(messages = listOf(UIMessage.user("hi"), message), tools = tools))
        }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("duplicate tool call ID"))
        assertEquals(0, count)
    }

    @Test
    fun `tool failures are reported to the model and the run continues`() = runTest {
        val tools = listOf(tool("broken") { throw IllegalStateException("disk full") })
        provider.stream {
            toolCall("call-1", "broken")
            finish()
        }
        provider.stream {
            text("sorry")
            finish()
        }

        val finished = runToEnd(request(tools = tools)).finished()

        val output = finished.message.tool("call-1").outputText()
        assertTrue(output.contains("IllegalStateException"))
        assertTrue(output.contains("disk full"))
        assertFalse(output.contains("AgentLoopTest"))
        assertEquals(AgentFinishReason.Completed, finished.reason)
    }

    @Test
    fun `invalid arguments and unknown tools are reported instead of executed`() = runTest {
        var executed = false
        val tools = listOf(tool("search") {
            executed = true
            ok()
        })
        provider.stream {
            toolCall("call-1", "search", "{bad")
            toolCall("call-2", "missing")
            finish()
        }
        provider.stream {
            text("ok")
            finish()
        }

        val message = runToEnd(request(tools = tools)).finished().message

        assertTrue(message.tool("call-1").outputText().contains("Invalid tool arguments JSON for search"))
        assertTrue(message.tool("call-2").outputText().contains("Tool missing not found"))
        assertFalse(executed)
    }

    @Test
    fun `a tool returning nothing still counts as executed and does not run again`() = runTest {
        var runs = 0
        val tools = listOf(tool("silent") {
            runs++
            emptyList()
        })
        provider.stream {
            toolCall("call-1", "silent")
            finish()
        }
        provider.stream {
            toolCall("call-2", "silent")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        val message = runToEnd(request(tools = tools)).finished().message

        assertEquals(2, runs)
        assertTrue(message.getTools().all { it.isExecuted })
    }

    @Test
    fun `pausing after tools ends the run before the next request and a rerun continues`() = runTest {
        val pausing = object : AgentHooks by hooks {
            val asked = mutableListOf<UIMessage>()

            override suspend fun shouldPause(message: UIMessage): Boolean {
                asked += message
                return true
            }
        }
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }

        val paused = runToEnd(request(tools = listOf(tool("search"))), pausing).finished()

        assertEquals(AgentFinishReason.Paused, paused.reason)
        assertTrue(paused.message.tool("call-1").isExecuted)
        assertEquals(1, provider.requests.size)
        assertTrue(pausing.asked.single().tool("call-1").isExecuted)

        // 接着这条消息再运行：工具已经执行完，不会还没请求模型就再次暂停
        provider.stream {
            text("done")
            finish()
        }
        val finished = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), paused.message), tools = listOf(tool("search"))),
            pausing,
        ).finished()

        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(listOf("done"), finished.message.texts())
        assertEquals(1, pausing.asked.size)
    }

    @Test
    fun `new user input after a tool batch reaches the very next model request without replay`() = runTest {
        val initial = UIMessage.user("search first")
        val first = UIMessage.user("change direction")
        val second = UIMessage.user("stop searching")
        val delivered = mutableListOf<UIMessage>()
        var executed = 0
        val tools = listOf(tool("search") {
            executed++
            if (executed == 1) delivered += listOf(first, second)
            ok()
        })
        val pauseForInput = object : AgentHooks by hooks {
            override suspend fun shouldPause(message: UIMessage): Boolean {
                assertTrue(message.getTools().all { it.isExecuted })
                return delivered.isNotEmpty()
            }
        }
        provider.stream {
            toolCall("call-1", "search")
            toolCall("call-2", "search")
            finish()
        }
        val paused = runToEnd(request(messages = listOf(initial), tools = tools), pauseForInput).finished()
        assertEquals(AgentFinishReason.Paused, paused.reason)
        assertEquals(1, provider.requests.size)
        assertEquals(2, executed)
        assertTrue(paused.message.getTools().all { it.isExecuted })
        val newHistory = listOf(initial, paused.message) + delivered
        delivered.clear()
        provider.stream {
            text("understood")
            finish()
        }
        val finished = runToEnd(request(messages = newHistory, tools = tools).copy(continueLast = false), pauseForInput).finished()
        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertEquals(2, provider.requests.size)
        assertEquals(newHistory.map { it.id }, provider.requests[1].messages.map { it.id })
        assertEquals(2, provider.requests[1].messages[1].getTools().size)
        assertEquals(2, executed)
        assertTrue(finished.message.id != paused.message.id)
    }

    @Test
    fun `step limit ends the run after the last request's tools are executed`() = runTest {
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }

        val finished = runToEnd(request(tools = listOf(tool("search")), maxSteps = 1)).finished()

        assertEquals(AgentFinishReason.StepLimitReached, finished.reason)
        assertTrue(finished.message.tool("call-1").isExecuted)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `finishStep only has to process the parts produced by the current step`() = runTest {
        provider.stream {
            text("checking")
            toolCall("call-1", "search")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        val message = runToEnd(request(tools = listOf(tool("search"))), suffixHooks).finished().message

        assertEquals(listOf("checking!", "done!"), message.texts())
        // 下一步发给模型的是处理后的内容
        assertEquals(listOf("checking!"), provider.requests[1].messages.last().texts())
    }

    @Test
    fun `preview output is only emitted and never merged back into the step`() = runTest {
        val previewHooks = object : AgentHooks by hooks {
            override suspend fun previewStep(message: UIMessage, newPartsFrom: Int) = message.copy(
                parts = message.parts.map { part ->
                    if (part is UIMessagePart.Text) part.copy(text = part.text.uppercase()) else part
                }
            )
        }
        provider.stream {
            emit(StreamChunk.TextStart("text"))
            emit(StreamChunk.TextDelta("text", "hel"))
            emit(StreamChunk.TextDelta("text", "lo"))
            emit(StreamChunk.TextEnd("text"))
            finish()
        }

        val events = runToEnd(hooks = previewHooks)

        val previews = events.filterIsInstance<AgentEvent.MessageUpdated>().dropLast(1).map { it.message.texts() }
        assertTrue(listOf("HEL") in previews)
        assertTrue(listOf("HELLO") in previews)
        // 这一步结束时拿到的是原始内容，预览时的改动不会混进去
        assertEquals(listOf("hello"), events.finished().message.texts())
    }

    @Test
    fun `usage accumulates across steps while context tokens follow the last request`() = runTest {
        provider.stream {
            toolCall("call-1", "search")
            usage(100, 10)
            finish()
        }
        provider.stream {
            text("answer")
            usage(150, 20)
            finish()
        }

        val message = runToEnd(request(tools = listOf(tool("search")))).finished().message

        assertEquals(250, message.usage?.promptTokens)
        assertEquals(30, message.usage?.completionTokens)
        assertEquals(TokenUsage(promptTokens = 150, completionTokens = 20, totalTokens = 170), message.lastUsage)
        assertEquals(2, message.stepCount)
        assertNotNull(message.generationTimeMs)
    }

    @Test
    fun retryStaysWithOriginalProviderWhileAnotherChatCompletes() = runTest {
        val other = FakeProvider()
        val otherModel = Model(modelId = "other-model")
        val a = UIMessage.user("a".repeat(32_768))
        val b = UIMessage.user("b")
        val retrying = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        provider.stream {
            order += "A"
            text("partial")
            throw IOException("connection reset")
        }
        other.stream {
            order += "B"
            text("second")
            finish()
        }
        provider.stream {
            order += "A retry"
            text("first")
            finish()
        }
        val first = async {
            val events = mutableListOf<AgentEvent>()
            runAgent(request(listOf(a), retry = RetryPolicy.NETWORK), hooks).collect {
                events += it
                if (it is AgentEvent.Retrying) retrying.complete(Unit)
            }
            events.finished().message
        }
        retrying.await()
        val second = runToEnd(request(listOf(b), target = other), RecordingHooks(otherModel))
        assertEquals(listOf("second"), second.finished().message.texts())
        assertEquals(listOf("first"), first.await().texts())
        assertEquals(listOf("A", "B", "A retry"), order)
        assertEquals(listOf(listOf(a), listOf(a)), provider.requests.map { it.messages })
        assertEquals(listOf(model.id, model.id), provider.requests.map { it.params.model.id })
        assertEquals(listOf(b), other.requests.single().messages)
        assertEquals(otherModel.id, other.requests.single().params.model.id)
    }

    @Test
    fun `stream retry starts the step over and keeps the message id`() = runTest {
        provider.stream {
            text("partial")
            throw IOException("connection reset")
        }
        provider.stream {
            text("full")
            finish()
        }

        val events = runToEnd(request(retry = RetryPolicy.NETWORK))

        val retrying = events.filterIsInstance<AgentEvent.Retrying>().single()
        assertEquals(1, retrying.attempt.retry)
        assertEquals(3, retrying.attempt.maxRetries)
        val finished = events.finished()
        assertEquals(listOf("full"), finished.message.texts())
        assertEquals(setOf(finished.message.id), events.messageIds())
        assertEquals(2, provider.requests.size)
    }

    @Test
    fun `failures in the collector are not retried as network errors`() = runTest {
        provider.stream {
            text("hello")
            finish()
        }

        val error = runCatching {
            runAgent(request(retry = RetryPolicy.NETWORK), hooks).collect { event ->
                if (event is AgentEvent.MessageUpdated) throw IOException("ui failed")
            }
        }.exceptionOrNull()

        assertTrue(error is IOException)
        assertEquals("ui failed", error?.message)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `errors other than network failures are not retried`() = runTest {
        provider.stream { throw IllegalArgumentException("bad request") }

        val error = runCatching { runToEnd(request(retry = RetryPolicy.NETWORK)) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `non-streaming steps merge into the same message`() = runTest {
        provider.result(
            assistant(UIMessagePart.Text("let me search"), UIMessagePart.Tool("call-1", "search", "{}")),
            usage = TokenUsage(promptTokens = 10, completionTokens = 2),
        )
        provider.result(
            UIMessage.assistant("answer"),
            usage = TokenUsage(promptTokens = 20, completionTokens = 3),
        )

        val events = runToEnd(request(tools = listOf(tool("search")), stream = false))

        val finished = events.finished()
        val message = finished.message
        assertEquals(AgentFinishReason.Completed, finished.reason)
        assertTrue(message.tool("call-1").isExecuted)
        assertEquals(listOf("let me search", "answer"), message.texts())
        assertEquals(30, message.usage?.promptTokens)
        assertEquals(TokenUsage(promptTokens = 20, completionTokens = 3), message.lastUsage)
        assertEquals(setOf(message.id), events.messageIds())
    }

    @Test
    fun `non-streaming text after a step that ended with text is still transformed`() = runTest {
        provider.result(assistant(UIMessagePart.Tool("call-1", "search", "{}"), UIMessagePart.Text("before")))
        provider.result(UIMessage.assistant("after"))

        val message = runToEnd(request(tools = listOf(tool("search")), stream = false), suffixHooks)
            .finished().message

        assertEquals(listOf("before!", "after!"), message.texts())
    }

    @Test
    fun `pending parts start a new turn and go out with the first request`() = runTest {
        val noticeHooks = PendingHooks(hooks, listOf(notice("a")))
        provider.stream {
            text("seen")
            finish()
        }

        val events = runToEnd(hooks = noticeHooks)

        val message = events.finished().message
        assertEquals(notice("a"), message.parts.first())
        assertEquals(listOf("seen"), message.texts())
        assertEquals(model.id, message.modelId)
        assertEquals(notice("a"), provider.requests.single().messages.last().parts.single())
        // 追加的 part 不算这一步生成的
        assertEquals(listOf(1), hooks.newPartsFrom)
        assertEquals(setOf(message.id), events.messageIds())
    }

    @Test
    fun `pending parts are appended after executed tools`() = runTest {
        val noticeHooks = PendingHooks(hooks, emptyList(), listOf(notice("a")))
        provider.stream {
            toolCall("call-1", "search")
            finish()
        }
        provider.stream {
            text("done")
            finish()
        }

        val message = runToEnd(request(tools = listOf(tool("search"))), noticeHooks).finished().message

        assertEquals(
            listOf(UIMessagePart.Tool::class, UIMessagePart.Notice::class, UIMessagePart.Text::class),
            message.parts.map { it::class },
        )
        assertEquals(notice("a"), provider.requests[1].messages.last().parts.last())
    }

    @Test
    fun `a message ending with a notice is answered as a new turn`() = runTest {
        val noticeHooks = PendingHooks(hooks, listOf(notice("b")))
        provider.stream {
            text("handled")
            finish()
        }

        val message = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), assistant(notice("a")))),
            noticeHooks,
        ).finished().message

        assertEquals(listOf(notice("a"), notice("b")), message.parts.take(2))
        assertEquals(listOf("handled"), message.texts())
        assertEquals(model.id, message.modelId)
    }

    @Test
    fun `continuing a reply does not ask for pending parts`() = runTest {
        val noticeHooks = PendingHooks(hooks, listOf(notice("a")))
        provider.stream {
            text(" more", id = "more")
            finish()
        }

        val message = runToEnd(
            request(messages = listOf(UIMessage.user("hi"), assistant(UIMessagePart.Text("partial")))),
            noticeHooks,
        ).finished().message

        assertEquals(0, noticeHooks.calls)
        assertTrue(message.parts.none { it is UIMessagePart.Notice })
    }
}

/** 按调用顺序依次返回预设的响应，并记录每次请求 */
private class FakeProvider : Provider<ProviderSetting> {
    data class Request(val messages: List<UIMessage>, val params: TextGenerationParams)

    val requests = mutableListOf<Request>()
    private val streams = ArrayDeque<suspend FlowCollector<StreamChunk>.() -> Unit>()
    private val results = ArrayDeque<TextGenerationResult>()

    fun stream(block: suspend FlowCollector<StreamChunk>.() -> Unit) {
        streams += block
    }

    fun result(message: UIMessage, usage: TokenUsage? = null, reason: String? = "stop") {
        results += TextGenerationResult(id = "result", model = "test-model", message = message, usage = usage, finishReason = reason)
    }

    override suspend fun listModels(providerSetting: ProviderSetting): List<Model> = emptyList()

    override suspend fun generateText(
        providerSetting: ProviderSetting,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): TextGenerationResult {
        requests += Request(messages, params)
        return results.removeFirst()
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<StreamChunk> {
        requests += Request(messages, params)
        val block = streams.removeFirst()
        return flow { block() }
    }
}

private class RecordingHooks(private val model: Model) : AgentHooks {
    val prepared = mutableListOf<List<UIMessage>>()
    val newPartsFrom = mutableListOf<Int>()

    override suspend fun prepareStep(messages: List<UIMessage>): StepRequest {
        prepared += messages
        return StepRequest(messages, TextGenerationParams(model = model))
    }

    override suspend fun finishStep(message: UIMessage, newPartsFrom: Int): UIMessage {
        this.newPartsFrom += newPartsFrom
        return message
    }
}

/** 依次返回预设的 pending parts，用完后返回空 */
private class PendingHooks(
    delegate: AgentHooks,
    vararg batches: List<UIMessagePart>,
) : AgentHooks by delegate {
    private val batches = ArrayDeque(batches.toList())
    var calls = 0

    override suspend fun pendingParts(): List<UIMessagePart> {
        calls++
        return batches.removeFirstOrNull().orEmpty()
    }
}

private fun notice(name: String) = UIMessagePart.Notice(title = name, text = "<notice>$name</notice>")

private suspend fun FlowCollector<StreamChunk>.text(text: String, id: String = "text") {
    emit(StreamChunk.TextStart(id))
    emit(StreamChunk.TextDelta(id, text))
    emit(StreamChunk.TextEnd(id))
}

private suspend fun FlowCollector<StreamChunk>.toolCall(id: String, name: String, input: String = "{}") {
    emit(StreamChunk.ToolCallStart(id, name))
    emit(StreamChunk.ToolCallDelta(id, inputDelta = input))
    emit(StreamChunk.ToolCallEnd(id))
}

private suspend fun FlowCollector<StreamChunk>.usage(prompt: Int, completion: Int) {
    emit(StreamChunk.Usage(TokenUsage(promptTokens = prompt, completionTokens = completion)))
}

private suspend fun FlowCollector<StreamChunk>.finish() {
    emit(StreamChunk.Finish(finishReason = "stop"))
}

private fun tool(
    name: String,
    needsApproval: Boolean = false,
    execute: suspend (JsonElement) -> List<UIMessagePart> = { ok() },
) = Tool(name = name, description = name, needsApproval = { needsApproval }, execute = execute)

private fun ok() = listOf(UIMessagePart.Text("ok"))

private fun assistant(vararg parts: UIMessagePart) = UIMessage(role = MessageRole.ASSISTANT, parts = parts.toList())

private fun UIMessage.tool(id: String) = getTools().single { it.toolCallId == id }

private fun UIMessage.texts() = parts.filterIsInstance<UIMessagePart.Text>().map { it.text }

private fun UIMessage.withApproval(id: String, state: ToolApprovalState) = copy(
    parts = parts.map { part ->
        if (part is UIMessagePart.Tool && part.toolCallId == id) part.copy(approvalState = state) else part
    }
)

private fun UIMessagePart.Tool.outputText() =
    output.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }

private fun List<AgentEvent>.finished() = last() as AgentEvent.Finished

private fun List<AgentEvent>.messageIds() =
    filterIsInstance<AgentEvent.MessageUpdated>().map { it.message.id }.toSet()
