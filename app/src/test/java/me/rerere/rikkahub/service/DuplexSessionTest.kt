package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class DuplexSessionTest {
    @Test fun sendsAreDurableDuringGenerationAndOnlyReadIdsAreAcknowledged() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val a = UIMessage.user("先说")
        val b = UIMessage.user("补一句")
        val assistant = UIMessage.assistant("正在回答先前内容")
        val release = CompletableDeferred<Unit>()
        val active = launch(start = CoroutineStart.LAZY) {
            release.await()
            session.update { it.upsertMessage(assistant.id, assistant) }
            session.flush()
        }
        session.setJob(active)
        assertTrue(session.appendDuplexInput(session.incarnation, a, true) { true })
        // Capture what the first request actually read.
        val observed = session.duplexUnread.value
        assertTrue(session.appendDuplexInput(session.incarnation, b, true) { true })
        assertEquals(listOf(a.id, b.id), store.persisted!!.currentMessages.map { it.id })
        assertTrue(active.isActive)
        release.complete(Unit)
        active.join()
        session.duplexUnread.update { it - observed }
        assertEquals(setOf(b.id), session.duplexUnread.value)
        assertEquals(listOf(a.id, b.id, assistant.id), store.persisted!!.currentMessages.map { it.id })
    }

    @Test fun rejectsStaleIncarnationAndDoesNotDuplicateUserHistory() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val message = UIMessage.user("保留草稿提交 ID")
        val incarnation = session.incarnation
        repeat(2) { assertTrue(session.appendDuplexInput(incarnation, message, true) { true }) }
        assertEquals(listOf(message.id), store.persisted!!.currentMessages.map { it.id })
        session.replace(Conversation.ofId(id), existsInDatabase = false) { store.persisted = null }
        assertTrue(session.duplexUnread.value.isEmpty())
        assertFalse(session.appendDuplexInput(incarnation, message, true) { true })
        assertNull(store.persisted)
    }

    @Test fun inputPersistedDuringToolAndStreamUpdatesDoesNotRelocateReplyOrDuplicate() = runBlocking {
        val id = Uuid.random()
        val first = UIMessage.user("先搜索").toMessageNode()
        val initial = Conversation.ofId(id).copy(messageNodes = listOf(first))
        val store = FakeConversationStore(initial)
        val session = ConversationSession(id, initial, this, store, {})
        session.initialize(load = { store.persisted })
        val user = UIMessage.user("新消息")
        val reply = UIMessage.assistant("")
        val tool = me.rerere.ai.ui.UIMessagePart.Tool("c1", "lookup", "{}")
        val gate = CompletableDeferred<Unit>()
        val active = launch(start = CoroutineStart.LAZY) {
            gate.await()
            session.update { it.upsertDuplexReply(reply.id, first.id, reply.copy(parts = listOf(tool.copy(output = listOf(me.rerere.ai.ui.UIMessagePart.Text("结果")))))) }
            session.flush()
        }
        session.setJob(active)
        // Slow first chunk, two taps on the same composer ID, then a tool call appears.
        repeat(2) { assertTrue(session.appendDuplexInput(session.incarnation, user, true) { true }) }
        session.update { it.upsertDuplexReply(reply.id, first.id, reply.copy(parts = listOf(tool))) }
        session.flush()
        assertEquals(listOf(first.currentMessage.id, reply.id, user.id), store.persisted!!.currentMessages.map { it.id })
        assertTrue(active.isActive)
        gate.complete(Unit)
        active.join()
        assertEquals(listOf(first.currentMessage.id, reply.id, user.id), store.persisted!!.currentMessages.map { it.id })
        assertTrue(store.persisted!!.currentMessages[1].getTools().single().isExecuted)
        assertEquals(setOf(user.id), session.duplexUnread.value)
    }
    @Test fun toolBoundarySeesOnlyUnobservedRealPersistedInput() = runBlocking {
        val id = Uuid.random()
        val initialUser = UIMessage.user("查资料")
        val initial = Conversation.ofId(id).copy(messageNodes = listOf(initialUser.toMessageNode()))
        val store = FakeConversationStore(initial)
        val session = ConversationSession(id, initial, this, store, {})
        session.initialize(load = { store.persisted })
        val step = DuplexStep().apply { observed = setOf(initialUser.id) }
        session.duplexUnread.value = setOf(initialUser.id)
        assertFalse(step.hasIncomingInput(session.duplexUnread.value, session.state.value.currentMessages))
        val reply = UIMessage.assistant("").copy(parts = listOf(
            me.rerere.ai.ui.UIMessagePart.Tool("call-1", "lookup", "{}", output = listOf(me.rerere.ai.ui.UIMessagePart.Text("结果")))
        ))
        val first = UIMessage.user("先不要继续")
        val second = UIMessage.user("换一个方向")
        assertTrue(session.appendDuplexInput(session.incarnation, first, true) { true })
        assertTrue(session.appendDuplexInput(session.incarnation, second, true) { true })
        session.update { it.upsertDuplexReply(reply.id, initial.messageNodes.single().id, reply) }
        session.flush()
        assertTrue(step.hasIncomingInput(session.duplexUnread.value, session.state.value.currentMessages))
        val history = store.persisted!!.currentMessages
        assertEquals(listOf(initialUser.id, reply.id, first.id, second.id), history.map { it.id })
        assertTrue(history[1].getTools().single().isExecuted)
        val next = DuplexStep().apply { observed = history.mapTo(mutableSetOf()) { it.id } }
        assertFalse(next.hasIncomingInput(session.duplexUnread.value, history))
        val late = UIMessage.user("补一句")
        assertTrue(session.appendDuplexInput(session.incarnation, late, true) { true })
        assertTrue(next.hasIncomingInput(session.duplexUnread.value, session.state.value.currentMessages))
        assertFalse(next.hasIncomingInput(setOf(Uuid.random()), session.state.value.currentMessages))
    }

    @Test fun failedPrimaryWriteDoesNotPublishUnreadAndSameComposerCanRetryOnce() = runBlocking {
        val initial = Conversation.ofId(Uuid.random())
        val store = FakeConversationStore(initial)
        val session = ConversationSession(initial.id, initial, this, store, {})
        session.initialize(load = { store.persisted })
        val input = UIMessage.user("retained draft")
        var acknowledgements = 0
        store.beforeWrite = { error("fixture primary write fails") }
        val result = runCatching {
            session.appendDuplexSubmission(session.incarnation, input, true, { true }) { acknowledgements++ }
        }
        assertTrue(result.isFailure)
        assertTrue(session.duplexUnread.value.isEmpty())
        assertTrue(session.duplexInputKnown.value.isEmpty())
        assertTrue(session.state.value.currentMessages.isEmpty())
        assertTrue(store.persisted!!.currentMessages.isEmpty())
        assertEquals(0, acknowledgements)
        store.beforeWrite = {}
        repeat(2) { assertTrue(session.appendDuplexSubmission(session.incarnation, input, true, { true })) }
        assertEquals(listOf(input.id), store.persisted!!.currentMessages.map { it.id })
        assertEquals(setOf(input.id), session.duplexUnread.value)
        session.cleanup()
    }

    @Test fun stopWhileAcceptedInputIsWritingKeepsMessageButDoesNotScheduleAnotherAnswer() = runBlocking {
        val initial = Conversation.ofId(Uuid.random())
        val store = FakeConversationStore(initial)
        val session = ConversationSession(initial.id, initial, this, store, {})
        session.initialize(load = { store.persisted })
        val input = UIMessage.user("accepted before stop")
        val writing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.beforeWrite = { writing.complete(Unit); release.await() }
        val pending = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(session.appendDuplexSubmission(session.incarnation, input, true, { true }))
        }
        writing.await()
        // In-memory history is staged, but not considered unread until primary commit.
        assertEquals(input.id, session.state.value.currentMessages.single().id)
        assertTrue(session.duplexUnread.value.isEmpty())
        session.inbox.pause()
        session.duplexUnread.value = emptySet()
        release.complete(Unit)
        pending.join()
        assertEquals(input.id, store.persisted!!.currentMessages.single().id)
        assertTrue(session.duplexUnread.value.isEmpty())
        assertTrue(session.inbox.state.value.paused)
        session.cleanup()
    }

    @Test fun failureAfterHistoryCommitRetainsDurableMessageWithoutDuplicateOnRetry() = runBlocking {
        val initial = Conversation.ofId(Uuid.random())
        var disk = initial
        var failDerived = true
        val store = object : ConversationStore {
            override suspend fun prepareWrite(): (Conversation) -> Conversation = { it }
            override suspend fun write(previous: Conversation?, current: Conversation) { disk = current }
            override suspend fun writeTracked(previous: Conversation?, current: Conversation, onCommitted: () -> Unit) {
                disk = current
                onCommitted()
                if (failDerived) error("fixture derived write fails")
            }
        }
        val session = ConversationSession(initial.id, initial, this, store, {})
        session.initialize(load = { disk })
        val input = UIMessage.user("committed")
        assertTrue(runCatching { session.appendDuplexSubmission(session.incarnation, input, true, { true }) }.isFailure)
        assertEquals(input.id, disk.currentMessages.single().id)
        assertEquals(input.id, session.state.value.currentMessages.single().id)
        assertEquals(setOf(input.id), session.duplexUnread.value)
        failDerived = false
        assertTrue(session.appendDuplexSubmission(session.incarnation, input, true, { true }))
        assertEquals(listOf(input.id), disk.currentMessages.map { it.id })
        assertEquals(setOf(input.id), session.duplexUnread.value)
        session.cleanup()
    }

}
