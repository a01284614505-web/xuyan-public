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
}
