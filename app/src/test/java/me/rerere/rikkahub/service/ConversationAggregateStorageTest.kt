package me.rerere.rikkahub.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.repository.ConversationStorageException
import me.rerere.rikkahub.data.repository.conversationRowContentChanged
import me.rerere.rikkahub.data.repository.conversationHistoryNeedsRewrite
import me.rerere.rikkahub.data.repository.conversationRowTooLarge
import me.rerere.rikkahub.data.repository.requireConversationConfigReadback
import me.rerere.rikkahub.data.repository.storageUtf8Bytes
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpWorld
import me.rerere.rikkahub.data.rp.WorldRow
import me.rerere.rikkahub.data.rp.validateStorage
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationAggregateStorageTest {
    private fun world(name: String, length: Int) = RpWorld(
        name, listOf(WorldRow("entry", "图".repeat(length), listOf("trigger"), false, true, false)),
        original = buildJsonObject { put("fixture_asset", "data:image/png;base64," + "A".repeat(length)) },
    )

    private fun bytes(c: Conversation) = storageUtf8Bytes(JsonInstant.encodeToString(checkNotNull(c.config)))
    private fun fixture(rp: RpWorld?, chat: RpWorld?) = Conversation.ofId(Uuid.random()).copy(
        title = "fixture", config = ConversationConfig(rp = RpConfig(world = rp), chatWorld = chat),
    )

    /** Fake a very small host row window; the limit is a test-only stand-in for transactional SELECT * readback. */
    private class BoundedReadbackStore(var saved: Conversation, val ceiling: Long) : ConversationStore {
        var gate: (suspend () -> Unit)? = null
        var committed = 0
        override suspend fun prepareWrite(): (Conversation) -> Conversation = { it }
        override suspend fun write(previous: Conversation?, current: Conversation) {
            gate?.invoke()
            val serialized = JsonInstant.encodeToString(checkNotNull(current.config))
            val size = storageUtf8Bytes(serialized)
            if (size > ceiling) throw conversationRowTooLarge(size)
            requireConversationConfigReadback(serialized, serialized)
            saved = current
            committed++
        }
    }

    @Test fun `individually valid worlds and preserved raw resources can exceed a shared row`() = runTest {
        val rp = world("rp", 1000)
        val chat = world("ordinary", 1000)
        rp.validateStorage()
        chat.validateStorage()
        val before = fixture(rp, null)
        val combined = before.copy(config = before.config!!.copy(chatWorld = chat))
        val small = world("small", 1)
        val valid = before.copy(config = before.config!!.copy(chatWorld = small))
        val ceiling = maxOf(bytes(valid), bytes(before.copy(config = ConversationConfig(chatWorld = chat))))
        assertTrue(bytes(combined) > ceiling)
        val store = BoundedReadbackStore(before, ceiling)
        val session = ConversationSession(before.id, before, backgroundScope, store, {})
        session.initialize(load = { before })
        val error = runCatching { session.commitChatWorld(before, chat) { it } }.exceptionOrNull()
        assertTrue(error is ConversationStorageException)
        assertEquals(before, session.state.value)
        assertEquals(before, store.saved)
        assertEquals(0, store.committed)
        session.commitChatWorld(session.state.value, small) { it }
        assertEquals("small", store.saved.config!!.chatWorld!!.source)
        assertEquals(1, store.committed)
    }

    @Test fun `RP mutation and generated opening remain private until successful readback`() = runTest {
        val chat = world("ordinary", 1000)
        val original = fixture(null, chat)
        val small = world("small", 1)
        val valid = original.copy(config = original.config!!.copy(rp = RpConfig(world = small)))
        val store = BoundedReadbackStore(original, bytes(valid))
        val session = ConversationSession(original.id, original, backgroundScope, store, {})
        session.initialize(load = { original })
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        store.gate = { entered.complete(Unit); release.await() }
        val attempted = async {
            runCatching {
                session.commitRpDraft { current -> current.copy(
                    config = current.config!!.copy(rp = RpConfig(world = world("rp", 1000))),
                    messageNodes = listOf(MessageNode(messages = listOf(UIMessage.assistant("new opening")))),
                ) }
            }.exceptionOrNull()
        }
        try {
            entered.await()
            assertEquals(original, session.state.value)
            assertFalse(session.canStartNextTurn)
            assertTrue(runCatching { session.update { it.copy(title = "uncommitted interference") } }.isFailure)
        } finally {
            release.complete(Unit)
        }
        assertTrue(attempted.await() is ConversationStorageException)
        assertEquals(original, session.state.value)
        assertEquals(original, store.saved)
        assertTrue(session.canStartNextTurn)
        store.gate = null
        session.commitRpDraft { it.copy(config = it.config!!.copy(rp = RpConfig(world = small))) }
        assertEquals("small", session.state.value.config!!.rp.world!!.source)
        assertEquals(session.state.value, store.saved)
    }

    @Test fun `legacy over-capacity config can be reduced and cancellation leaves old state`() = runTest {
        val before = fixture(world("legacy-rp", 1000), world("legacy-chat", 1000))
        val reduced = before.copy(config = before.config!!.copy(chatWorld = null))
        val store = BoundedReadbackStore(before, bytes(reduced) + 16)
        val session = ConversationSession(before.id, before, backgroundScope, store, {})
        session.initialize(load = { before })
        store.gate = { throw CancellationException("synthetic transaction abort") }
        assertTrue(runCatching { session.commitRpDraft { reduced } }.exceptionOrNull() is CancellationException)
        assertEquals(before, session.state.value)
        assertEquals(before, store.saved)
        assertTrue(session.canStartNextTurn)
        store.gate = null
        session.commitRpDraft { reduced }
        assertEquals(reduced, session.state.value)
        assertEquals(reduced, store.saved)
        assertEquals(1, store.committed)
    }

    @Test fun `variable metadata rejection remains invisible and a retry publishes only after persistence`() = runTest {
        val original = fixture(world("rp", 10), null)
        val store = FakeConversationStore(original)
        val session = ConversationSession(original.id, original, backgroundScope, store, {})
        session.initialize(load = { original })
        assertTrue(runCatching { session.updateMetadata(
            transform = { it.copy(customSystemPrompt = "large synthetic") },
            persist = { throw conversationRowTooLarge(null) },
        ) }.isFailure)
        assertEquals(original, session.state.value)
        var committed = false
        session.updateMetadata(
            transform = { it.copy(customSystemPrompt = "small synthetic") },
            persist = { assertEquals(original, session.state.value); committed = true },
        )
        assertTrue(committed)
        assertEquals("small synthetic", session.state.value.customSystemPrompt)
    }

    @Test fun `readback null mismatch or overflow cannot be success and history-only writes do not reprobe`() {
        val source = fixture(world("rp", 3), world("chat", 3))
        val history = source.copy(messageNodes = listOf(MessageNode(messages = listOf(UIMessage.user("hi")))))
        assertFalse(conversationRowContentChanged(source, history))
        assertTrue(conversationHistoryNeedsRewrite(source, history))
        assertTrue(conversationHistoryNeedsRewrite(null, source))
        assertFalse(conversationHistoryNeedsRewrite(history, history.copy(title = "metadata only")))
        // New history identity is conservatively persisted, even if equal.
        assertTrue(conversationHistoryNeedsRewrite(history, history.copy(messageNodes = history.messageNodes.toMutableList())))
        assertTrue(conversationRowContentChanged(null, source))
        assertTrue(conversationRowContentChanged(source, source.copy(customSystemPrompt = "new")))
        assertTrue(conversationRowContentChanged(source, source.copy(config = ConversationConfig())))
        assertEquals("A图🙂".toByteArray(Charsets.UTF_8).size.toLong(), storageUtf8Bytes("A图🙂"))
        assertTrue(runCatching { requireConversationConfigReadback("expected", null) }.isFailure)
        assertTrue(runCatching { requireConversationConfigReadback("expected", "other") }.isFailure)
        requireConversationConfigReadback("expected", "expected")
    }
}
