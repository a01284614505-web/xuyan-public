package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.getAssistantOf
import me.rerere.rikkahub.data.model.getChatModelOf
import me.rerere.rikkahub.data.model.withAssistantUpdate
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class ChatAssistantMetadataTest {
    private val modelA = Model(modelId = "fake-a")
    private val modelB = Model(modelId = "fake-b")
    private val owner = Assistant(chatModelId = modelA.id, reasoningLevel = ReasoningLevel.LOW)
    private val settings = Settings(
        assistantId = owner.id,
        assistants = listOf(owner),
        chatModelId = modelA.id,
        providers = listOf(ProviderSetting.OpenAI(models = listOf(modelA, modelB))),
    )

    private fun initial() = Conversation.ofId(Uuid.random(), owner.id).copy(
        config = ConversationConfig(chatModelId = modelA.id, reasoningLevel = ReasoningLevel.LOW),
    )

    private class Store : ConversationStore {
        var durable: Conversation? = null
        override suspend fun prepareWrite(): (Conversation) -> Conversation = { it }
        override suspend fun write(previous: Conversation?, current: Conversation) { durable = current }
    }

    /** Replay the exact old pre-lock snapshot path and then the production fixed helper.
     * The second selector fired before the first DB write returns. Its displayed row is old. */
    @Test fun oldSnapshotRevertsModelWhileAdmittedFieldEditKeepsBoth() = runTest {
        for (oldPath in listOf(true, false)) {
            val start = initial()
            val store = Store().apply { durable = start }
            val session = ConversationSession(start.id, start, backgroundScope, store, {})
            session.initialize(load = { start })
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val switch = launch(start = CoroutineStart.UNDISPATCHED) {
                assertTrue(session.updateAssistantMetadata(
                    getSettings = { settings },
                    update = { it.copy(chatModelId = modelB.id) },
                    persist = { entered.complete(Unit); release.await(); store.durable = it },
                    expectedIncarnation = session.incarnation,
                    expectedTarget = start,
                ))
            }
            entered.await()
            val displayed = settings.getAssistantOf(session.state.value)
            assertEquals(modelA.id, displayed.chatModelId)
            val edited = displayed.copy(reasoningLevel = ReasoningLevel.HIGH)
            val reasoning = launch(start = CoroutineStart.UNDISPATCHED) {
                if (oldPath) {
                    // 533c7218 ChatService computed the complete Assistant before
                    // updateMetadata acquired its lock; use the same production mapper.
                    assertTrue(session.updateMetadata(
                        transform = { it.withAssistantUpdate(edited, settings) },
                        persist = { store.durable = it },
                    ))
                } else {
                    assertTrue(session.updateAssistantMetadata(
                        getSettings = { settings },
                        update = { it.applyChatEditorChanges(displayed, edited) },
                        persist = { store.durable = it },
                        expectedIncarnation = session.incarnation,
                        expectedTarget = start,
                    ))
                }
            }
            release.complete(Unit)
            switch.join()
            reasoning.join()
            val expectedModel = if (oldPath) modelA.id else modelB.id
            val actual = session.state.value
            assertEquals(expectedModel, actual.config?.chatModelId)
            assertEquals(ReasoningLevel.HIGH, actual.config?.reasoningLevel)
            assertEquals(actual.config, store.durable?.config)
            assertEquals(expectedModel, settings.getChatModelOf(actual)?.id)
            session.cleanup()
        }
    }

    @Test fun searchThenModelQueuedWhilePersistingPreservesWebSearch() = runTest {
        val start = initial()
        val store = Store().apply { durable = start }
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { start })
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(session.updateMetadata(
                transform = { it.copy(config = it.config!!.copy(enableWebSearch = true)) },
                persist = { entered.complete(Unit); release.await(); store.durable = it },
            ))
        }
        entered.await()
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            assertTrue(session.updateAssistantMetadata(
                getSettings = { settings },
                update = { it.copy(chatModelId = modelB.id) },
                persist = { store.durable = it },
                expectedIncarnation = session.incarnation,
                expectedTarget = start,
            ))
        }
        release.complete(Unit)
        first.join()
        second.join()
        assertEquals(modelB.id, session.state.value.config?.chatModelId)
        assertTrue(session.state.value.config!!.enableWebSearch)
        assertEquals(session.state.value.config, store.durable?.config)
        session.cleanup()
    }

    @Test fun pendingDraftChangesCarryIntoFirstInsertAndNoGlobalModelWrite() = runTest {
        val start = initial().copy(newConversation = true)
        val store = Store()
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { null }, create = { start })
        val incarnation = session.incarnation
        assertTrue(session.updateAssistantMetadata(
            { settings }, { it.copy(chatModelId = modelB.id) }, { error("draft has no row") },
            incarnation, start, { error("conversation-owned model cannot update defaults") },
        ))
        val displayed = settings.getAssistantOf(start)
        assertTrue(session.updateAssistantMetadata(
            { settings }, { it.applyChatEditorChanges(displayed, displayed.copy(reasoningLevel = ReasoningLevel.HIGH)) },
            { error("draft has no row") }, incarnation, start,
        ))
        assertNull(store.durable)
        session.update { it.copy(title = "fixture") }
        session.flush()
        assertEquals(modelB.id, store.durable?.config?.chatModelId)
        assertEquals(ReasoningLevel.HIGH, store.durable?.config?.reasoningLevel)
        session.cleanup()
    }

    @Test fun rebaseAfterHistoryAppendUsesOnlyAdmittedAssistantIntent() = runTest {
        val start = initial()
        val store = Store().apply { durable = start }
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { start })
        var evaluations = 0
        val message = UIMessage.user("fixture")
        assertTrue(session.updateAssistantMetadata(
            getSettings = { settings },
            update = { evaluations++; it.copy(reasoningLevel = ReasoningLevel.HIGH) },
            persist = {
                store.durable = it
                session.update { latest -> latest.upsertMessage(message.id, message) }
            },
            expectedIncarnation = session.incarnation,
        ))
        assertEquals(1, evaluations)
        assertEquals(ReasoningLevel.HIGH, session.state.value.config?.reasoningLevel)
        assertEquals(1, session.state.value.messageNodes.size)
        assertTrue(store.durable!!.messageNodes.isEmpty())
        session.flush()
        assertEquals(1, store.durable!!.messageNodes.size)
        assertEquals(ReasoningLevel.HIGH, store.durable?.config?.reasoningLevel)
        session.cleanup()
    }

    @Test fun deletedConversationRejectsOldSelectorEvenIfSameIdIsReused() = runTest {
        val start = initial()
        val store = Store().apply { durable = start }
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { start })
        val oldIncarnation = session.incarnation
        val fresh = start.copy(createAt = start.createAt.plusSeconds(1), newConversation = true)
        session.replace(fresh, existsInDatabase = false) { store.durable = null }
        assertFalse(session.updateAssistantMetadata(
            { settings }, { error("stale incarnation evaluated") }, { error("stale write") },
            oldIncarnation, start,
        ))
        val result = runCatching {
            session.updateAssistantMetadata(
                { settings }, { it.copy(chatModelId = modelB.id) }, { error("stale write") },
                session.incarnation, start,
            )
        }
        assertTrue(result.isFailure)
        assertEquals(fresh, session.state.value)
        assertNull(store.durable)
        session.cleanup()
    }

    @Test fun independentSelectionsMergeSetDeltasAndPreserveLatestGlobalFields() = runTest {
        val start = initial()
        val store = Store().apply { durable = start }
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { start })
        val oldView = settings.getAssistantOf(start)
        val quickA = Uuid.random()
        val quickB = Uuid.random()
        var currentSettings = settings
        suspend fun persistGlobal(edit: (Settings) -> Settings) {
            currentSettings = edit(currentSettings)
        }
        assertTrue(session.updateAssistantMetadata(
            { currentSettings }, { it.applyChatEditorChanges(oldView, oldView.copy(quickMessageIds = setOf(quickA))) },
            { store.durable = it }, session.incarnation, start, ::persistGlobal,
        ))
        currentSettings = currentSettings.copy(assistants = currentSettings.assistants.map {
            it.copy(name = "new assistant name")
        })
        assertTrue(session.updateAssistantMetadata(
            { currentSettings }, { it.applyChatEditorChanges(oldView, oldView.copy(quickMessageIds = setOf(quickB))) },
            { store.durable = it }, session.incarnation, start, ::persistGlobal,
        ))
        assertEquals(setOf(quickA, quickB), currentSettings.assistants.single().quickMessageIds)
        assertEquals("new assistant name", currentSettings.assistants.single().name)
        assertEquals(modelA.id, session.state.value.config?.chatModelId)
        val current = oldView.copy(mcpServers = setOf(quickA), enabledSkills = setOf("new"))
        val patched = current.applyChatEditorChanges(oldView, oldView.copy(mcpServers = setOf(quickB)))
        assertEquals(setOf(quickA, quickB), patched.mcpServers)
        assertEquals(setOf("new"), patched.enabledSkills)
        session.cleanup()
    }

    @Test fun rejectedWriteDoesNotPublishOrChangeAssistantDefaults() = runTest {
        val start = initial()
        val store = Store().apply { durable = start }
        val session = ConversationSession(start.id, start, backgroundScope, store, {})
        session.initialize(load = { start })
        val result = runCatching {
            session.updateAssistantMetadata(
                { settings }, { it.copy(chatModelId = modelB.id, quickMessageIds = setOf(Uuid.random())) },
                { error("fake missing row") }, session.incarnation, start,
                { error("assistant settings must not be touched for rejected DB write") },
            )
        }
        assertEquals("fake missing row", result.exceptionOrNull()?.message)
        assertEquals(start, store.durable)
        assertEquals(start, session.state.value)
        session.cleanup()
    }
}
