package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlinx.coroutines.runBlocking
import me.rerere.ai.agent.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.*
import me.rerere.ai.ui.*
import me.rerere.rikkahub.data.ai.limitContextKeepingToolBoundary
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.cancelInterruptedTools
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.data.model.withToolApproval
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

/** No Android device or network. Drive the actual AgentLoop hooks, session FIFO lock,
 * persisted-message insertion and context-window projection against a recording provider. */
class DuplexProviderBoundaryTest {
    private val model = Model(modelId = "realtime-fixture")

    private class RecordingProvider(private val model: Model, private val first: UIMessage) : Provider<ProviderSetting> {
        val requests = mutableListOf<List<UIMessage>>()
        override suspend fun listModels(providerSetting: ProviderSetting) = listOf(model)
        override suspend fun generateText(providerSetting: ProviderSetting, messages: List<UIMessage>,
            params: TextGenerationParams): TextGenerationResult {
            requests += messages
            val reply = if (requests.size == 1) first else UIMessage.assistant("follow-up")
            return TextGenerationResult(id = "request-${requests.size}", model = model.modelId, message = reply, finishReason = "stop")
        }
        override suspend fun streamText(providerSetting: ProviderSetting, messages: List<UIMessage>,
            params: TextGenerationParams): Flow<StreamChunk> = emptyFlow()
    }

    private suspend fun runSlice(
        session: ConversationSession,
        provider: RecordingProvider,
        tools: List<Tool>,
        step: DuplexStep,
        resumeNode: Uuid? = null,
        contextLimit: Int = 0,
        boundaryReached: CompletableDeferred<Unit>? = null,
    ): AgentEvent.Finished {
        // Same immutable snapshot, anchor and protected-boundary functions as ChatService.
        val snapshot = session.tavernEventMutex.withLock { session.state.value }
        val history = if (resumeNode != null) snapshot.approvalResumeHistory(resumeNode) else snapshot.currentMessages
        val anchor = snapshot.messageNodes.lastOrNull()?.id
        val node = resumeNode ?: Uuid.random()
        step.observed = history.filter { it.role == MessageRole.USER && !it.isSynthetic }.mapTo(mutableSetOf()) { it.id }
        val protected = protectedDuplexHistoryFrom(history, session.duplexUnread.value, step.resumeAfterToolMessageId)
        val hooks = object : AgentHooks {
            override suspend fun prepareStep(messages: List<UIMessage>) =
                StepRequest(messages.limitContextKeepingToolBoundary(contextLimit, protected), TextGenerationParams(model = model))
            override suspend fun shouldPause(message: UIMessage): Boolean {
                boundaryReached?.complete(Unit)
                return session.pauseDuplexAtToolBoundary(step, message)
            }
        }
        var finished: AgentEvent.Finished? = null
        runAgent(AgentRequest(provider, ProviderSetting.OpenAI(), history, tools, stream = false,
            continueLast = resumeNode != null), hooks).collect { event ->
            when (event) {
                is AgentEvent.MessageUpdated -> session.update { current -> current.upsertDuplexReply(node, anchor, event.message) }
                is AgentEvent.Finished -> {
                    finished = event
                    session.update { current -> current.upsertDuplexReply(node, anchor, event.message) }
                }
                is AgentEvent.Retrying -> error("Fixture should not retry")
            }
        }
        session.flush()
        return checkNotNull(finished)
    }

    @Test fun acceptedInputWaitingForPersistenceIsNotOvertakenByTheNextProviderCall() = runBlocking {
        val a = UIMessage.user("A")
        val initial = Conversation.ofId(Uuid.random()).copy(messageNodes = listOf(a.toMessageNode()))
        val store = FakeConversationStore(initial)
        val session = ConversationSession(initial.id, initial, this, store, {})
        session.initialize(load = { store.persisted })
        val provider = RecordingProvider(model, UIMessage.assistant("").copy(parts = listOf(
            UIMessagePart.Tool("one", "lookup", "{}"), UIMessagePart.Tool("two", "inspect", "{}"),
        )))
        val began = CompletableDeferred<Unit>()
        val finishTool = CompletableDeferred<Unit>()
        val executed = mutableListOf<String>()
        val tools = listOf(
            Tool("lookup", "fixture", execute = { executed += "lookup"; began.complete(Unit); finishTool.await(); listOf(UIMessagePart.Text("RESULT_1")) }),
            Tool("inspect", "fixture", execute = { executed += "inspect"; listOf(UIMessagePart.Text("RESULT_2")) }),
        )
        val first = DuplexStep()
        val boundary = CompletableDeferred<Unit>()
        val running = async { runSlice(session, provider, tools, first, boundaryReached = boundary) }
        began.await()
        // Simulate contention on the exact FIFO lock held by history/settings/Tavern operations.
        // Both sends are accepted by the UI while tools are running, but neither is visible yet.
        val unlock = CompletableDeferred<Unit>()
        val holder = launch(start = CoroutineStart.UNDISPATCHED) { session.tavernEventMutex.withLock { unlock.await() } }
        val b = UIMessage.user("B")
        val c = UIMessage.user("C")
        val bWrite = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(session.appendDuplexSubmission(session.incarnation, b, true, { true }))
        }
        val cWrite = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(session.appendDuplexSubmission(session.incarnation, c, true, { true }))
        }
        finishTool.complete(Unit)
        boundary.await()
        yield()
        // This was the old ChatService hook. It returned false on the genuine race even
        // though two sends had been accepted before the tool batch completed.
        assertFalse(first.hasIncomingInput(session.duplexUnread.value, session.state.value.currentMessages))
        assertEquals(listOf("lookup", "inspect"), executed)
        assertEquals(1, provider.requests.size)
        assertFalse(running.isCompleted)
        unlock.complete(Unit)
        holder.join(); bWrite.join(); cWrite.join()
        val yielded = running.await()
        assertEquals(AgentFinishReason.Paused, yielded.reason)
        assertEquals(yielded.message.id, first.yieldedToolMessageId)
        assertEquals(1, provider.requests.size)
        assertEquals(listOf(a.id, yielded.message.id, b.id, c.id), store.persisted!!.currentMessages.map { it.id })
        val next = DuplexStep().apply { resumeAfterToolMessageId = first.yieldedToolMessageId }
        val completed = runSlice(session, provider, tools, next, contextLimit = 1)
        assertEquals(AgentFinishReason.Completed, completed.reason)
        assertEquals(2, provider.requests.size)
        val second = provider.requests[1]
        assertEquals(listOf(yielded.message.id, b.id, c.id), second.map { it.id })
        assertEquals(listOf("RESULT_1", "RESULT_2"), second.first().getTools().map { (it.output.single() as UIMessagePart.Text).text })
        assertTrue(second.first().getTools().all { it.isExecuted })
        assertEquals(listOf("lookup", "inspect"), executed)
        assertEquals(listOf(a.id, b.id, c.id), store.persisted!!.currentMessages.filter { it.role == MessageRole.USER }.map { it.id })
        session.cleanup()
    }

    @Test fun approvalRecoveryIncludesCommittedMessagesAndNeverRepeatsOrAnswersSendOnlyAlone() = runBlocking {
        val a = UIMessage.user("A")
        val source = Conversation.ofId(Uuid.random()).copy(messageNodes = listOf(a.toMessageNode()))
        val store = FakeConversationStore(source)
        val firstSession = ConversationSession(source.id, source, this, store, {})
        firstSession.initialize(load = { store.persisted })
        val provider = RecordingProvider(model, UIMessage.assistant("").copy(parts = listOf(
            UIMessagePart.Tool("write", "write", "{}"), UIMessagePart.Tool("read", "read", "{}"),
        )))
        val executed = mutableListOf<String>()
        val tools = listOf(
            Tool("write", "fixture", needsApproval = { true }, execute = { executed += "write"; listOf(UIMessagePart.Text("saved")) }),
            Tool("read", "fixture", execute = { executed += "read"; listOf(UIMessagePart.Text("read")) }),
        )
        val pending = runSlice(firstSession, provider, tools, DuplexStep())
        assertEquals(AgentFinishReason.AwaitingApproval(setOf("write")), pending.reason)
        assertTrue(executed.isEmpty())
        val b = UIMessage.user("B")
        val c = UIMessage.user("C send only")
        assertTrue(firstSession.appendDuplexSubmission(firstSession.incarnation, b, true, { true }))
        assertTrue(firstSession.appendDuplexSubmission(firstSession.incarnation, c, false, { true }))
        val persisted = JsonInstant.decodeFromString<Conversation>(JsonInstant.encodeToString(store.persisted!!))
        assertTrue(persisted.currentMessages.last().duplexSendOnly)
        firstSession.cleanup()
        // New process/session has no in-memory unread set. Only explicit approval recovery
        // reconstructs the already sent suffix; it never creates duplicate user messages.
        val restored = ConversationSession(source.id, persisted, this, store, {})
        restored.initialize(load = { persisted })
        val owner = restored.state.value.getMessageNodeByMessageId(pending.message.id)!!.id
        restored.update { it.withToolApproval("write", ToolApprovalState.Approved)!! }
        restored.restoreDuplexApprovalSuffix(owner)
        restored.restoreDuplexApprovalSuffix(owner)
        assertEquals(setOf(b.id), restored.duplexUnread.value)
        val approvalStep = DuplexStep()
        val yielded = runSlice(restored, provider, tools, approvalStep, resumeNode = owner)
        assertEquals(AgentFinishReason.Paused, yielded.reason)
        assertEquals(1, provider.requests.size)
        assertEquals(listOf("write", "read"), executed)
        val next = DuplexStep().apply { resumeAfterToolMessageId = approvalStep.yieldedToolMessageId }
        assertEquals(AgentFinishReason.Completed, runSlice(restored, provider, tools, next, contextLimit = 1).reason)
        assertEquals(2, provider.requests.size)
        assertEquals(listOf(pending.message.id, b.id, c.id), provider.requests.last().map { it.id })
        assertEquals(listOf("write", "read"), executed)
        assertEquals(listOf(a.id, b.id, c.id), store.persisted!!.currentMessages.filter { it.role == MessageRole.USER }.map { it.id })
        restored.cleanup()
    }

    @Test fun stopDuringToolPreservesCompletedResultAndSentInputWithoutAutomaticContinuation() = runBlocking {
        val a = UIMessage.user("A")
        val initial = Conversation.ofId(Uuid.random()).copy(messageNodes = listOf(a.toMessageNode()))
        val store = FakeConversationStore(initial)
        val session = ConversationSession(initial.id, initial, this, store, {})
        session.initialize(load = { store.persisted })
        val provider = RecordingProvider(model, UIMessage.assistant("").copy(parts = listOf(
            UIMessagePart.Tool("one", "first", "{}"), UIMessagePart.Tool("two", "second", "{}"),
        )))
        val waiting = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val tools = listOf(
            Tool("first", "fixture", execute = { calls += "first"; listOf(UIMessagePart.Text("DONE")) }),
            Tool("second", "fixture", execute = { calls += "second"; waiting.complete(Unit); awaitCancellation() }),
        )
        val running = launch { runSlice(session, provider, tools, DuplexStep()) }
        waiting.await()
        val b = UIMessage.user("B")
        session.appendDuplexSubmission(session.incarnation, b, true, { true })
        session.inbox.pause()
        session.duplexUnread.value = emptySet()
        running.cancelAndJoin()
        val reply = session.state.value.currentMessages.first { it.role == MessageRole.ASSISTANT }
        session.update { it.cancelInterruptedTools(reply.id) ?: it }
        session.flush()
        val returned = store.persisted!!.currentMessages.first { it.role == MessageRole.ASSISTANT }.getTools()
        assertEquals("DONE", (returned.first().output.single() as UIMessagePart.Text).text)
        assertTrue((returned.last().output.single() as UIMessagePart.Text).text.contains("cancelled"))
        assertEquals(listOf("first", "second"), calls)
        assertEquals(1, provider.requests.size)
        assertTrue(session.inbox.state.value.paused)
        assertTrue(session.duplexUnread.value.isEmpty())
        assertEquals(b.id, store.persisted!!.currentMessages.last().id)
        session.cleanup()
    }
}
