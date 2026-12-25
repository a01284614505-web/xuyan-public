package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.HistoryCleanupKind
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class HistoryCleanupSessionTest {
    private class Store(var persisted: Conversation) : ConversationStore {
        override suspend fun prepareWrite(): (Conversation) -> Conversation = { it }
        override suspend fun write(previous: Conversation?, current: Conversation) { persisted = current }
    }

    @Test
    fun `cleanup persists and survives a fresh session`() = runBlocking {
        val tool = UIMessagePart.Tool("id", "search_web", "{}", listOf(UIMessagePart.Text("result")))
        val reply = UIMessage.assistant("answer").copy(parts = listOf(tool, UIMessagePart.Text("answer")))
        val id = Uuid.random()
        val initial = Conversation.ofId(id, messages = listOf(reply.toMessageNode()))
        val store = Store(initial)
        val session = ConversationSession(id, initial, this, store, {})
        session.initialize(load = { store.persisted })
        assertEquals(1, session.cleanupHistory(HistoryCleanupKind.SEARCH))
        assertEquals(listOf(UIMessagePart.Text("answer")), store.persisted.currentMessages.single().parts)
        val reopened = ConversationSession(id, initial, this, store, {})
        reopened.initialize(load = { store.persisted })
        assertEquals(reply.id, reopened.state.value.currentMessages.single().id)
        assertEquals(0, reopened.cleanupHistory(HistoryCleanupKind.SEARCH))
    }

    @Test
    fun `active generation blocks cleanup without mutating history`() = runBlocking {
        val reply = UIMessage.assistant("answer").copy(parts = listOf(UIMessagePart.Search))
        val id = Uuid.random()
        val initial = Conversation.ofId(id, messages = listOf(reply.toMessageNode()))
        val store = Store(initial)
        val session = ConversationSession(id, initial, this, store, {})
        session.initialize(load = { store.persisted })
        val gate = CompletableDeferred<Unit>()
        val job = launch { gate.await() }
        session.setJob(job)
        try {
            assertTrue(runCatching { session.cleanupHistory(HistoryCleanupKind.SEARCH) }.isFailure)
            assertEquals(initial, store.persisted)
        } finally {
            gate.complete(Unit)
            job.join()
        }
    }
}
