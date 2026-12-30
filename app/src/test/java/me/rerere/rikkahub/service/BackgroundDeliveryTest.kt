package me.rerere.rikkahub.service

import kotlinx.coroutines.test.runTest
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.uuid.Uuid

class BackgroundDeliveryTest {
    @Test fun failedTaskCannotLeakIntoNextFlushAndFreshApprovalSurvivesRestartOnce() = runTest {
        val id = Uuid.random()
        val original = Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("fixture")))
        val created = original.createAt.toEpochMilli().toString()
        val store = FakeConversationStore(original)
        suspend fun reopen() = ConversationSession(id, original, backgroundScope, store, {}).also {
            it.initialize(load = { checkNotNull(store.persisted) })
        }
        val session = reopen()
        val failed = Uuid.random()
        store.beforeWrite = { throw IOException("synthetic failure") }
        val result = runCatching { session.appendBackgroundMessage(failed, created, "failed") { true } }
        assertTrue(result.exceptionOrNull() is IOException)
        store.beforeWrite = {}
        session.update { it.copy(title = "later edit") }
        session.flush()
        assertEquals(original.messageNodes, store.persisted?.messageNodes)

        val approved = Uuid.random()
        assertFalse(session.appendBackgroundMessage(approved, created, "cancelled") { false })
        assertFalse(session.appendBackgroundMessage(approved, "stale", "wrong target") { true })
        assertNull(session.appendCompanion(session.state.value, UIMessage.assistant("disabled")) { false })
        assertTrue(session.appendBackgroundMessage(approved, created, "approved") { true })
        val restarted = reopen()
        assertTrue(restarted.appendBackgroundMessage(approved, created, "duplicate") { true })
        assertEquals(2, store.writes.size)
        assertEquals("approved", store.persisted?.currentMessages?.last()?.toText())
        restarted.replace(Conversation.ofId(id), existsInDatabase = false) { store.persisted = null }
        assertFalse(restarted.appendBackgroundMessage(Uuid.random(), created, "late") { true })
        assertNull(store.persisted)
    }
}
