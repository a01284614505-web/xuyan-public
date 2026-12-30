package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import kotlin.uuid.Uuid

class ChatMetadataIdentityTest {
    private fun initial() = Conversation.ofId(Uuid.random(), Uuid.random(), newConversation = true)

    private class Store(
        val prepare: suspend () -> Unit = {},
        val beforeWrite: suspend () -> Unit = {},
    ) : ConversationStore {
        var durable: Conversation? = null
        var writes = 0
        override suspend fun prepareWrite(): (Conversation) -> Conversation {
            prepare()
            return { it.copy(newConversation = false) }
        }
        override suspend fun write(previous: Conversation?, current: Conversation) {
            beforeWrite()
            writes++
            durable = current
        }
    }

    @Test fun selectorOwnerKeySurvivesOrdinaryEditsButNotReplacementOrAssistantMove() {
        val initial = initial()
        val modelEdited = initial.copy(config = me.rerere.rikkahub.data.model.ConversationConfig(chatModelId = Uuid.random()))
        val message = UIMessage.user("ordinary draft")
        val edited = modelEdited.upsertMessage(message.id, message).copy(title = "ordinary edit")
        assertEquals(initial.chatMetadataOwnerKey(), edited.chatMetadataOwnerKey())
        assertNotEquals(initial.chatMetadataOwnerKey(), initial.copy(createAt = initial.createAt.plusSeconds(1)).chatMetadataOwnerKey())
        assertNotEquals(initial.chatMetadataOwnerKey(), initial.copy(assistantId = Uuid.random()).chatMetadataOwnerKey())
    }

    @Test fun actualDisplayedDraftCanInsertExactlyOnceThenUpdateOneColumn() = runTest {
        val start = initial()
        val store = Store()
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { null }, create = { start })
        val incarnation = session.incarnation
        assertTrue(session.updateExplicitColumn(
            transform = { it.copy(title = "explicit title") },
            persist = { error("missing row must not be updated") },
            expectedIncarnation = incarnation,
            expectedTarget = start,
            allowDraftInsert = true,
        ))
        assertTrue(session.existsInDatabase)
        assertEquals(1, store.writes)
        assertEquals("explicit title", store.durable?.title)
        assertTrue(session.updateExplicitColumn(
            transform = { it.copy(customSystemPrompt = "explicit prompt") },
            persist = { store.durable = it },
            expectedIncarnation = incarnation,
            expectedTarget = start,
            allowDraftInsert = true,
        ))
        assertEquals(1, store.writes)
        assertEquals("explicit title", store.durable?.title)
        assertEquals("explicit prompt", store.durable?.customSystemPrompt)
        session.cleanup()
    }

    @Test fun oldTitleOrPromptCannotResurrectDeletedIdButFreshExplicitDraftCanInsert() = runTest {
        val old = initial().copy(newConversation = false, title = "saved")
        val store = Store().apply { durable = old }
        val session = ConversationSession(old.id, old, backgroundScope, store, {})
        session.initialize(load = { old })
        val oldIncarnation = session.incarnation
        val fresh = old.copy(title = "", customSystemPrompt = null, createAt = old.createAt.plusSeconds(1), newConversation = true)
        session.replace(fresh, existsInDatabase = false) { store.durable = null }
        for (edit in listOf<(Conversation) -> Conversation>(
            { it.copy(title = "late title") }, { it.copy(customSystemPrompt = "late prompt") },
        )) {
            // Old callback arrived before deletion but was held behind the write lock.
            assertFalse(session.updateExplicitColumn(
                edit, { error("stale write") }, oldIncarnation, old, allowDraftInsert = true,
            ))
            // Old UI reopened on the same object after deletion; capturing a fresh
            // incarnation is insufficient without the displayed creation identity.
            assertTrue(runCatching {
                session.updateExplicitColumn(
                    edit, { error("stale write") }, session.incarnation, old, allowDraftInsert = true,
                )
            }.isFailure)
            // An old ID on its own never authorizes a blank draft insert.
            assertTrue(runCatching {
                session.updateExplicitColumn(
                    edit, { error("stale write") }, session.incarnation, null, allowDraftInsert = true,
                )
            }.isFailure)
            assertNull(store.durable)
            assertEquals(fresh, session.state.value)
        }
        assertTrue(session.updateExplicitColumn(
            { it.copy(title = "new explicit draft") }, { error("new draft not persisted") },
            session.incarnation, fresh, allowDraftInsert = true,
        ))
        assertEquals(1, store.writes)
        assertEquals("new explicit draft", store.durable?.title)
        session.cleanup()
    }

    @Test fun persistedWebSnapshotMatchesRoomPrecisionYetCannotInsertMissingRow() = runTest {
        val live = initial().copy(newConversation = false, createAt = Instant.ofEpochSecond(100, 123_456_789))
        val durableSnapshot = live.copy(createAt = Instant.ofEpochMilli(live.createAt.toEpochMilli()))
        val store = Store().apply { durable = live }
        val session = ConversationSession(live.id, live, backgroundScope, store, {})
        session.initialize(load = { live })
        assertTrue(session.updateExplicitColumn(
            { it.copy(title = "web title") }, { store.durable = it },
            session.incarnation, durableSnapshot, allowDraftInsert = false,
        ))
        assertEquals("web title", store.durable?.title)
        val fresh = live.copy(createAt = live.createAt.plusSeconds(1), newConversation = true)
        session.replace(fresh, false) { store.durable = null }
        assertTrue(runCatching {
            session.updateExplicitColumn(
                { it.copy(title = "must not insert") }, { error("missing row") },
                session.incarnation, fresh, allowDraftInsert = false,
            )
        }.isFailure)
        assertNull(store.durable)
        assertEquals(0, store.writes)
        session.cleanup()
    }

    @Test fun actualFirstInsertDuringMetadataPreparationUsesExistingRowWithoutHistoryRewrite() = runTest {
        val start = initial()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var first = true
        val store = Store(prepare = {
            if (first) {
                first = false
                entered.complete(Unit)
                release.await()
            }
        })
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { null }, create = { start })
        var columnWrites = 0
        val metadata = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(session.updateExplicitColumn(
                { it.copy(title = "later title") }, { columnWrites++; store.durable = it },
                session.incarnation, start, allowDraftInsert = true,
            ))
        }
        entered.await()
        val message = UIMessage.user("first message")
        session.update { it.upsertMessage(message.id, message) }
        session.flush()
        assertEquals(1, store.writes)
        release.complete(Unit)
        metadata.join()
        assertEquals(1, store.writes)
        assertEquals(1, columnWrites)
        assertEquals("later title", store.durable?.title)
        assertEquals(listOf(message), store.durable?.currentMessages)
        session.cleanup()
    }

    @Test fun deleteDuringPreparationRejectsDelayedDraftInsert() = runTest {
        val start = initial()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val store = Store(prepare = { entered.complete(Unit); release.await() })
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { null }, create = { start })
        val oldIncarnation = session.incarnation
        val metadata = launch(start = CoroutineStart.UNDISPATCHED) {
            assertFalse(session.updateExplicitColumn(
                { it.copy(customSystemPrompt = "stale draft") }, { error("stale write") },
                oldIncarnation, start, allowDraftInsert = true,
            ))
        }
        entered.await()
        val fresh = start.copy(createAt = start.createAt.plusSeconds(1))
        session.replace(fresh, false) { store.durable = null }
        release.complete(Unit)
        metadata.join()
        assertEquals(0, store.writes)
        assertNull(store.durable)
        assertEquals(fresh, session.state.value)
        session.cleanup()
    }

    @Test fun cancellationBeforeAdmissionDoesNotWriteOrTurnIntoAnError() = runTest {
        val start = initial()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val store = Store(prepare = { entered.complete(Unit); release.await() })
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { null }, create = { start })
        var returned = false
        val metadata = launch(start = CoroutineStart.UNDISPATCHED) {
            session.updateExplicitColumn(
                { it.copy(title = "cancelled") }, { error("cancelled write") },
                session.incarnation, start, allowDraftInsert = true,
            )
            returned = true
        }
        entered.await()
        metadata.cancel()
        release.complete(Unit)
        metadata.join()
        assertTrue(metadata.isCancelled)
        assertFalse(returned)
        assertEquals(0, store.writes)
        assertNull(store.durable)
        assertEquals(start, session.state.value)
        session.cleanup()
    }

    @Test fun cancelAfterAdmissionCommitsExactlyOnceAndCancellationPropagates() = runTest {
        val start = initial()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val store = Store(beforeWrite = { entered.complete(Unit); release.await() })
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { null }, create = { start })
        var returned = false
        val metadata = launch(start = CoroutineStart.UNDISPATCHED) {
            session.updateExplicitColumn(
                { it.copy(title = "admitted") }, { error("first insert not an UPDATE") },
                session.incarnation, start, allowDraftInsert = true,
            )
            returned = true
        }
        entered.await()
        metadata.cancel()
        release.complete(Unit)
        metadata.join()
        assertTrue(metadata.isCancelled)
        assertFalse(returned)
        assertEquals(1, store.writes)
        assertEquals("admitted", store.durable?.title)
        assertEquals("admitted", session.state.value.title)
        assertTrue(session.existsInDatabase)
        session.flush()
        assertEquals(1, store.writes)
        session.cleanup()
    }
}
