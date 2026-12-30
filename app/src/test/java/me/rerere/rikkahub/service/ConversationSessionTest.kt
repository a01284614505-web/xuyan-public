package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.model.requireRpDraftBasis
import me.rerere.rikkahub.data.model.selectBranch
import me.rerere.rikkahub.data.model.withRpDraft
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.RpCardImporter
import me.rerere.rikkahub.data.rp.RpImporter
import me.rerere.rikkahub.data.rp.withCard
import me.rerere.rikkahub.data.rp.assembleRpRequest
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationSessionTest {
    @Test
    fun delayedStopCannotCancelAReplacementApprovalEvenAfterItsJobEnds() = runTest {
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), backgroundScope, FakeConversationStore(), {})
        session.initialize(load = { Conversation.ofId(id) })
        val unwinding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        session.setJob(launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    unwinding.complete(Unit)
                    release.await()
                }
            }
        })
        val stop = launch { session.stopGeneration() }
        unwinding.await()
        val next = UIMessage.assistant("").copy(parts = listOf(
            UIMessagePart.Tool("new", "write", "{}", approvalState = me.rerere.ai.ui.ToolApprovalState.Pending)
        ))
        val replacement = launch(start = CoroutineStart.LAZY) {
            session.update { it.upsertMessage(Uuid.random(), next) }
            session.replyMessageId.value = next.id
        }
        session.setJob(replacement)
        replacement.join()
        release.complete(Unit)
        stop.join()
        assertNull(session.getJob())
        assertEquals(next, session.state.value.currentMessages.single())
        assertTrue(session.inbox.state.value.paused)
    }

    @Test
    fun `companion rollback stops at primary commit and flush retries derived work`() = runTest {
        for (stage in listOf("primary", "fts", "digest", "cleanup")) {
            val id = Uuid.random()
            var disk = Conversation.ofId(id)
            var inject = true
            val completed = mutableSetOf<String>()
            var writes = 0
            val store = object : ConversationStore {
                override suspend fun prepareWrite(): (Conversation) -> Conversation = { it }
                override suspend fun write(previous: Conversation?, current: Conversation) =
                    writeTracked(previous, current) {}

                override suspend fun writeTracked(previous: Conversation?, current: Conversation, onCommitted: () -> Unit) {
                    writes++
                    if (inject && stage == "primary") error(stage)
                    disk = current
                    onCommitted()
                    for (step in listOf("fts", "digest", "cleanup")) {
                        if (inject && step == stage) error(step)
                        completed += step
                    }
                }
            }
            val session = ConversationSession(id, disk, this, store, {})
            session.initialize(load = { disk })
            val message = UIMessage.assistant("fixture").copy(proactive = true)
            val failure = runCatching { session.appendCompanion(disk, message) { true } }.exceptionOrNull()
            assertEquals(stage, failure?.message)
            val expected = if (stage == "primary") 0 else 1
            assertEquals(expected, disk.messageNodes.count { it.id == message.id })
            assertEquals(expected, session.state.value.messageNodes.count { it.id == message.id })
            inject = false
            session.flush()
            val afterRetry = writes
            session.flush()
            assertEquals(afterRetry, writes)
            assertEquals(expected, disk.messageNodes.count { it.id == message.id })
            if (expected == 1) assertEquals(setOf("fts", "digest", "cleanup"), completed)
            session.cleanup()
        }
    }

    @Test
    fun `explicit rp snapshot persists before the first message`() = runBlocking {
        val id = Uuid.random()
        val preset = me.rerere.rikkahub.data.rp.RpImporter.importPreset("""{"prompts":[]}""")
        val rp = me.rerere.rikkahub.data.rp.RpConfig(preset = preset)
        val store = FakeConversationStore()
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { null }, create = { Conversation.ofId(id) })
        session.update { it.copy(config = me.rerere.rikkahub.data.model.ConversationConfig(rp = rp)) }
        session.flush()
        assertTrue(session.existsInDatabase)
        assertEquals(rp, store.persisted?.config?.rp)
        assertTrue(store.persisted!!.messageNodes.isEmpty())
    }

    @Test
    fun `saved RP snapshots are independent across two chats and stale editor callbacks cannot overwrite a newer configuration`() = runBlocking {
        val assistant = Uuid.random()
        val aId = Uuid.random()
        val bId = Uuid.random()
        val card = RpCardImporter.importCard("""{"name":"Fixture","first_mes":"one","alternate_greetings":["two"]}""".toByteArray())
        val rp = RpConfig(enabled = true).withCard(card)
        val aSettings = rp.copy(preset = RpImporter.importPreset("""{"prompts":[{"identifier":"A","content":"A_PRESET","enabled":true},{"identifier":"chatHistory","marker":true,"enabled":true}]}"""),
            extensions = rp.extensions.copy(interactiveHtml = true))
        val aStore = FakeConversationStore()
        val bStore = FakeConversationStore()
        val a = ConversationSession(aId, Conversation.ofId(aId, assistant), this, aStore, {})
        val b = ConversationSession(bId, Conversation.ofId(bId, assistant), this, bStore, {})
        a.initialize(load = { null }, create = { Conversation.ofId(aId, assistant).copy(config = ConversationConfig()) })
        b.initialize(load = { null }, create = { Conversation.ofId(bId, assistant).copy(config = ConversationConfig(rp = rp)) })
        a.update { it.withRpDraft(aSettings, emptyList()) }
        val selected = a.update { it.selectBranch(it.messageNodes.single().id, 1) }
        a.flush()
        b.update { it.withRpDraft(rp, emptyList()) }
        b.flush()
        val persisted = JsonInstant.decodeFromString<Conversation>(JsonInstant.encodeToString(aStore.persisted!!))
        assertEquals(1, persisted.config!!.rp.openingIndex)
        assertTrue(persisted.config!!.rp.extensions.interactiveHtml)
        assertFalse(bStore.persisted!!.config!!.rp.extensions.interactiveHtml)
        assertEquals("two", persisted.currentMessages.single().toText())
        val assembledA = assembleRpRequest(persisted.config!!.rp, persisted.currentMessages).messages.joinToString("\n") { it.toText() }
        val assembledB = assembleRpRequest(bStore.persisted!!.config!!.rp, bStore.persisted!!.currentMessages).messages.joinToString("\n") { it.toText() }
        assertTrue(assembledA.contains("A_PRESET"))
        assertFalse(assembledB.contains("A_PRESET"))
        val newer = selected.config!!.rp.copy(extensions = selected.config!!.rp.extensions.copy(interactiveHtml = false))
        a.update { it.withRpDraft(newer, emptyList()) }
        a.flush()
        val before = aStore.persisted
        val stale = runCatching {
            a.update { latest -> latest.requireRpDraftBasis(selected.config!!.rp); latest.withRpDraft(aSettings, emptyList()) }
        }
        assertTrue(stale.isFailure)
        a.flush()
        assertEquals(before, aStore.persisted)
        assertEquals(newer, a.state.value.config!!.rp)
        a.update { latest -> latest.requireRpDraftBasis(newer); latest.withRpDraft(newer.copy(profile = newer.profile.copy(user = "new")), emptyList()) }
        a.flush()
        assertEquals("two", aStore.persisted!!.currentMessages.single().toText())
        assertEquals(rp, bStore.persisted!!.config!!.rp)
        a.cleanup(); b.cleanup()
    }

    @Test
    fun `draft only chat can be saved before any message and reopened`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore()
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { null }, create = { Conversation.ofId(id) })
        session.flushComposerDraft { false }
        assertFalse(session.existsInDatabase)
        session.flushComposerDraft()
        assertTrue(session.existsInDatabase)
        assertEquals(id, store.persisted?.id)
        assertTrue(store.persisted!!.messageNodes.isEmpty())
        val reopened = ConversationSession(id, Conversation.ofId(id), this, store, {})
        reopened.initialize(load = { store.persisted })
        assertTrue(reopened.existsInDatabase)
    }

    @Test
    fun `changing models on a bound unsaved conversation does not update a missing row`() = runBlocking {
        val id = Uuid.random()
        val oldModel = Uuid.random()
        val selected = Uuid.random()
        val store = FakeConversationStore()
        val draft = Conversation.ofId(id, newConversation = true)
            .copy(config = ConversationConfig(chatModelId = oldModel))
        val session = ConversationSession(id, draft, this, store, {})
        session.initialize(load = { null }, create = { draft })
        session.updateMetadata(
            transform = { it.copy(config = it.config!!.copy(chatModelId = selected)) },
            persist = { error("会话已不存在，保存未完成，请重新打开会话。") },
        )
        assertFalse(session.existsInDatabase)
        assertNull(store.persisted)
        assertEquals(selected, session.state.value.config?.chatModelId)
        session.flushComposerDraft()
        assertTrue(session.existsInDatabase)
        assertEquals(selected, store.persisted?.config?.chatModelId)
        val reopened = ConversationSession(id, draft, this, store, {})
        reopened.initialize(load = { store.persisted })
        assertEquals(selected, reopened.state.value.config?.chatModelId)
    }

    @Test
    fun `failed row update on a persisted conversation still refuses the edit`() = runBlocking {
        val id = Uuid.random()
        val persisted = Conversation.ofId(id).copy(config = ConversationConfig(chatModelId = Uuid.random()))
        val store = FakeConversationStore(persisted)
        val session = ConversationSession(id, persisted, this, store, {})
        session.initialize(load = { persisted })
        val failure = runCatching {
            session.updateMetadata(
                transform = { it.copy(config = it.config!!.copy(chatModelId = Uuid.random())) },
                persist = { error("会话已不存在，保存未完成，请重新打开会话。") },
            )
        }
        assertTrue(failure.isFailure)
        assertEquals(persisted, session.state.value)
        assertEquals(persisted, store.persisted)
        assertTrue(session.existsInDatabase)
    }

    @Test
    fun `cancelled metadata caller is rejected before any database write`() = runBlocking {
        val id = Uuid.random()
        val persisted = Conversation.ofId(id)
        val store = FakeConversationStore(persisted)
        val session = ConversationSession(id, persisted, this, store, {})
        session.initialize(load = { persisted })
        var writes = 0
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineContext.cancel()
            session.updateMetadata(
                transform = { it.copy(title = "cancelled") },
                persist = { writes++ },
            )
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(0, writes)
        assertEquals(persisted, session.state.value)
    }

    @Test
    fun `metadata cannot write before session initialization`() = runBlocking {
        val id = Uuid.random()
        val placeholder = Conversation.ofId(id)
        val session = ConversationSession(id, placeholder, this, FakeConversationStore(), {})
        var writes = 0
        val error = runCatching {
            session.updateMetadata(
                transform = { it.copy(title = "unloaded") },
                persist = { writes++ },
            )
        }
        assertTrue(error.isFailure)
        assertEquals(0, writes)
        assertEquals(placeholder, session.state.value)
    }

    @Test
    fun `metadata edits survive reopening and final generation save`() = runBlocking {
        val id = Uuid.random()
        val oldAssistant = Uuid.random()
        val targetAssistant = Uuid.random()
        val store =
            FakeConversationStore(Conversation.ofId(id, assistantId = oldAssistant).copy(folderId = Uuid.random()))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val streaming = session.update { it.updateCurrentMessages(listOf(partialReply())) }

        session.updateMetadata(
            transform = { it.copy(isPinned = !it.isPinned) },
            persist = { store.persisted = store.persisted!!.copy(isPinned = it.isPinned) },
        )
        session.updateMetadata(
            transform = { it.copy(assistantId = targetAssistant, folderId = null) },
            persist = { store.persisted = store.persisted!!.copy(assistantId = it.assistantId, folderId = null) },
        )

        session.initialize(load = { error("Returning to an active conversation must not reload its messages") })
        assertTrue(session.state.value.isPinned)
        assertEquals(targetAssistant, session.state.value.assistantId)
        assertNull(session.state.value.folderId)
        assertEquals(streaming.messageNodes, session.state.value.messageNodes)
        assertTrue(store.persisted!!.messageNodes.isEmpty())

        session.finishGeneration()
        val persisted = store.persisted!!
        assertTrue(persisted.isPinned)
        assertEquals(targetAssistant, persisted.assistantId)
        assertNull(persisted.folderId)
        assertEquals(streaming.currentMessages.single().id, persisted.currentMessages.single().id)
    }

    @Test
    fun `draft folder follows selection until the first save then stays fixed`() = runBlocking {
        val id = Uuid.random()
        val firstFolder = Uuid.random()
        val secondFolder = Uuid.random()
        val store = FakeConversationStore()
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { null }, create = { Conversation.ofId(id) })

        assertTrue(session.updateDraft { it.copy(folderId = firstFolder) })
        session.flush()
        assertTrue("An empty draft must not be saved just because its folder changed", store.writes.isEmpty())
        assertTrue(session.updateDraft { it.copy(folderId = secondFolder) })

        session.update { it.updateCurrentMessages(listOf(UIMessage.user("hello"))) }
        session.flush()
        assertEquals(secondFolder, store.persisted!!.folderId)

        assertFalse(session.updateDraft { it.copy(folderId = firstFolder) })
        assertEquals(secondFolder, session.state.value.folderId)
    }

    @Test
    fun `metadata edit loads history when the conversation has no initialized session`() = runBlocking {
        val id = Uuid.random()
        var persisted = Conversation.ofId(id, assistantId = Uuid.random())
            .updateCurrentMessages(listOf(UIMessage.user("existing history")))
        val session = ConversationSession(id, Conversation.ofId(id), this, FakeConversationStore(), {})
        session.initialize(load = { persisted })
        session.updateMetadata(
            transform = { it.copy(isPinned = !it.isPinned) },
            persist = { persisted = persisted.copy(isPinned = it.isPinned) },
        )
        session.initialize(load = { error("Must keep the initialized session") })
        assertEquals(persisted, session.state.value)
        assertEquals("existing history", session.state.value.currentMessages.single().toText())
    }

    @Test
    fun `concurrent pin toggles persist in order without replacing streamed messages`() = runBlocking {
        val id = Uuid.random()
        var persisted = Conversation.ofId(id)
        val session = ConversationSession(id, persisted, this, FakeConversationStore(), {})
        session.initialize(load = { persisted })
        val allowFirstSave = CompletableDeferred<Unit>()
        val writtenPins = mutableListOf<Boolean>()
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            session.updateMetadata(
                transform = { it.copy(isPinned = !it.isPinned) },
                persist = {
                    allowFirstSave.await()
                    persisted = persisted.copy(isPinned = it.isPinned)
                    writtenPins.add(it.isPinned)
                },
            )
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            session.updateMetadata(
                transform = { it.copy(isPinned = !it.isPinned) },
                persist = {
                    persisted = persisted.copy(isPinned = it.isPinned)
                    writtenPins.add(it.isPinned)
                },
            )
        }
        // Keep the visible pin unchanged until durable persistence; the second write is queued.
        // Always release the synthetic non-cancellable write, even if an assertion fails.
        val streaming = try {
            assertFalse(session.state.value.isPinned)
            assertFalse(persisted.isPinned)
            assertFalse(second.isCompleted)
            session.update { it.updateCurrentMessages(listOf(partialReply())) }
        } finally {
            allowFirstSave.complete(Unit)
        }
        first.join()
        second.join()
        assertEquals(listOf(true, false), writtenPins)
        assertFalse(persisted.isPinned)
        assertFalse(session.state.value.isPinned)
        assertEquals(streaming.messageNodes, session.state.value.messageNodes)
    }

    @Test
    fun `returning to a generating conversation retains reasoning and partial reply`() = runBlocking {
        val id = Uuid.random()
        val persisted = Conversation.ofId(id)
        val session = ConversationSession(id, persisted, this, FakeConversationStore(), {})
        session.initialize(load = { persisted })
        val streaming = session.update { it.updateCurrentMessages(listOf(partialReply())) }

        val otherId = Uuid.random()
        val other = ConversationSession(otherId, Conversation.ofId(otherId), this, FakeConversationStore(), {})
        other.initialize(load = { Conversation.ofId(otherId, assistantId = Uuid.random()) })

        // Android 重新创建 ViewModel、Web 重连及再次发送都会调用初始化。
        repeat(3) { session.initialize(load = { error("Must not reload an active session") }) }
        assertEquals(streaming, session.state.value)
        assertTrue(other.state.value.currentMessages.isEmpty())
    }

    @Test
    fun `concurrent initialization loads once without blocking another conversation`() = runBlocking {
        val id = Uuid.random()
        val initial = Conversation.ofId(id)
        val session = ConversationSession(id, initial, this, FakeConversationStore(), {})
        val loaded = CompletableDeferred<Conversation>()
        var loads = 0
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = {
                loads++
                loaded.await()
            })
        }
        val second = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = {
                loads++
                initial
            })
        }
        val otherId = Uuid.random()
        val other = ConversationSession(otherId, Conversation.ofId(otherId), this, FakeConversationStore(), {})
        other.initialize(load = { Conversation.ofId(otherId) })
        assertFalse(first.isCompleted)
        assertFalse(second.isCompleted)

        val persisted = initial.updateCurrentMessages(listOf(UIMessage.user("history")))
        loaded.complete(persisted)
        first.join()
        second.join()
        assertEquals(1, loads)
        assertEquals(persisted, session.state.value)
    }

    @Test
    fun `updates are rejected until the conversation is loaded`() = runBlocking {
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), this, FakeConversationStore(), {})
        val loaded = CompletableDeferred<Conversation>()
        val loading = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = { loaded.await() })
        }
        // 在占位的空会话上修改再落库会覆盖掉数据库里的历史
        assertTrue(runCatching { session.update { it.updateCurrentMessages(listOf(partialReply())) } }
            .exceptionOrNull() is IllegalStateException)

        val persisted = Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("history")))
        loaded.complete(persisted)
        loading.join()
        assertEquals(persisted, session.state.value)
        session.update { it.copy(title = "edited") }
        assertEquals("edited", session.state.value.title)
    }

    @Test
    fun `cancelled initial load can be retried`() = runBlocking {
        val id = Uuid.random()
        val initial = Conversation.ofId(id)
        val session = ConversationSession(id, initial, this, FakeConversationStore(), {})
        val loading = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = { awaitCancellation() })
        }
        loading.cancel()
        loading.join()
        val persisted = initial.updateCurrentMessages(listOf(UIMessage.user("history")))
        session.initialize(load = { persisted })
        assertEquals(persisted, session.state.value)
    }

    @Test
    fun `flush writes the latest state and skips when nothing changed`() = runBlocking {
        val id = Uuid.random()
        val stored = Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("history")))
        val store = FakeConversationStore(stored)
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })

        session.flush()
        assertTrue(store.writes.isEmpty())

        session.update { it.copy(title = "first") }
        session.update { it.copy(title = "second") }
        session.flush()
        session.flush()
        assertEquals(1, store.writes.size)
        val (previous, current) = store.writes.single()
        // 文件回收按上次落库的状态和这次的差集计算
        assertSame(stored, previous)
        assertEquals("second", current.title)
    }

    @Test
    fun `a flush waiting for an earlier write still persists the newest state`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a"))))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val allowWrite = CompletableDeferred<Unit>()
        store.beforeWrite = { allowWrite.await() }

        session.update { it.copy(title = "first") }
        val first = launch(start = CoroutineStart.UNDISPATCHED) { session.flush() }
        session.update { it.copy(title = "second") }
        val second = launch(start = CoroutineStart.UNDISPATCHED) { session.flush() }
        allowWrite.complete(Unit)
        first.join()
        second.join()
        assertEquals(listOf("first", "second"), store.writes.map { it.second.title })
        assertEquals("second", store.persisted?.title)
    }

    @Test
    fun `column updates on a clean session do not leave a full write behind`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a"))))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })

        session.updateMetadata(transform = { it.copy(title = "generated") }, persist = {})
        session.flush()
        assertTrue(store.writes.isEmpty())

        // 有只改了内存的内容时，按列落库不能把它标记成已写入
        session.update { it.copy(chatSuggestions = listOf("next")) }
        session.updateMetadata(transform = { it.copy(isPinned = true) }, persist = {})
        session.flush()
        assertEquals(listOf("next"), store.writes.single().second.chatSuggestions)
    }

    @Test
    fun `new conversation is not written until it has content`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore()
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { null }, create = { Conversation.ofId(id, newConversation = true) })

        session.flush()
        assertTrue(store.writes.isEmpty())

        session.update { it.updateCurrentMessages(listOf(UIMessage.user("hello"))) }
        session.flush()
        assertNull(store.writes.single().first)
        session.update { it.copy(title = "named") }
        session.flush()
        assertEquals("hello", store.writes.last().first?.currentMessages?.single()?.toText())
    }

    @Test
    fun `replace waits for jobs and in-flight writes before swapping in a fresh conversation`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val stored = Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a")))
        val store = FakeConversationStore(stored)
        val session = ConversationSession(id, Conversation.ofId(id), scope, store, {})
        try {
            session.initialize(load = { store.persisted })
            val generation = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    awaitCancellation()
                } finally {
                    session.update { it.updateCurrentMessages(it.currentMessages + partialReply()) }
                    session.finishGeneration()
                }
            }
            session.setJob(generation)
            val incarnation = session.incarnation
            val deletedSnapshots = mutableListOf<Conversation?>()

            session.replace(Conversation.ofId(id, newConversation = true), existsInDatabase = false) { previous ->
                deletedSnapshots.add(previous)
                store.persisted = null
            }

            assertTrue(generation.isCompleted)
            // 删库拿到的是生成收尾之后的内容，附件可以一起清理
            assertEquals(2, deletedSnapshots.single()?.currentMessages?.size)
            assertTrue(session.state.value.messageNodes.isEmpty())
            assertFalse(session.existsInDatabase)
            assertEquals(incarnation + 1, session.incarnation)

            session.update { it.updateCurrentMessages(listOf(UIMessage.user("fresh"))) }
            session.flush()
            assertNull(store.writes.last().first)
            assertEquals("fresh", store.persisted?.currentMessages?.single()?.toText())
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `metadata from before a replace is dropped even if it was waiting for the write lock`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a"))))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val incarnation = session.incarnation
        val deleting = CompletableDeferred<Unit>()
        val allowDelete = CompletableDeferred<Unit>()

        val replacing = launch(start = CoroutineStart.UNDISPATCHED) {
            session.replace(Conversation.ofId(id), existsInDatabase = false) {
                deleting.complete(Unit)
                allowDelete.await()
                store.persisted = null
            }
        }
        deleting.await()
        // 删库还没完成时代次没变，锁外检查会放行；等锁之后必须在锁内发现会话已经换掉
        assertEquals(incarnation, session.incarnation)
        var written = true
        val titling = launch(start = CoroutineStart.UNDISPATCHED) {
            written = session.updateMetadata(
                transform = { it.copy(title = "stale title") },
                persist = { error("Must not persist into a deleted conversation") },
                expectedIncarnation = incarnation,
            )
        }
        allowDelete.complete(Unit)
        replacing.join()
        titling.join()

        assertFalse(written)
        assertEquals("", session.state.value.title)
        session.flush()
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun `replace waits for a load in progress so the old row cannot come back`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore()
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        val loaded = CompletableDeferred<Conversation>()
        val loading = launch(start = CoroutineStart.UNDISPATCHED) {
            session.initialize(load = { loaded.await() })
        }
        val replacing = launch(start = CoroutineStart.UNDISPATCHED) {
            session.replace(Conversation.ofId(id), existsInDatabase = false) {}
        }
        assertFalse(replacing.isCompleted)
        loaded.complete(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("deleted history"))))
        loading.join()
        replacing.join()
        assertTrue(session.state.value.messageNodes.isEmpty())
        assertFalse(session.existsInDatabase)
    }

    @Test
    fun `idle eviction persists memory-only edits of a stored conversation`() = runTest {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.user("a"))))
        var evicted = false
        val session = ConversationSession(id, Conversation.ofId(id), backgroundScope, store, { evicted = true })
        session.initialize(load = { store.persisted })
        session.update { it.copy(title = "translated") }
        session.acquire()
        session.release()
        advanceTimeBy(6_000)
        runCurrent()
        assertTrue(evicted)
        assertEquals("translated", store.persisted?.title)
    }

    @Test
    fun `idle eviction does not create a conversation that was only opened`() = runTest {
        val id = Uuid.random()
        val store = FakeConversationStore()
        var evicted = false
        val session = ConversationSession(id, Conversation.ofId(id), backgroundScope, store, { evicted = true })
        session.initialize(
            load = { null },
            create = { Conversation.ofId(id).updateCurrentMessages(listOf(UIMessage.assistant("preset greeting"))) },
        )
        session.update { it.copy(workspaceCwd = "/workspace/project") }
        session.acquire()
        session.release()
        advanceTimeBy(6_000)
        runCurrent()
        assertTrue(evicted)
        assertTrue(store.writes.isEmpty())
    }

    @Test
    fun `failed stream persists partial content for a recreated session`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val failure = IllegalStateException("connection lost")
        val result = runCatching {
            flow {
                emit(partialReply())
                throw failure
            }.onCompletion {
                session.finishGeneration()
            }.collect { message ->
                session.update { it.updateCurrentMessages(listOf(message)) }
            }
        }
        assertSame(failure, result.exceptionOrNull())
        val reopened = ConversationSession(id, Conversation.ofId(id), this, FakeConversationStore(), {})
        reopened.initialize(load = { store.persisted })
        val parts = reopened.state.value.currentMessages.single().parts
        assertEquals("thinking so far", (parts[0] as UIMessagePart.Reasoning).reasoning)
        assertNotNull((parts[0] as UIMessagePart.Reasoning).finishedAt)
        assertEquals(UIMessagePart.Text("partial reply"), parts[1])
        val tool = parts[2] as UIMessagePart.Tool
        assertEquals("edit_file", tool.toolName)
        assertEquals(listOf(UIMessagePart.Text("file updated")), tool.output)
    }

    @Test
    fun `cancelled generation waits for partial content to be persisted`() = runBlocking {
        val id = Uuid.random()
        val store = FakeConversationStore(Conversation.ofId(id))
        val session = ConversationSession(id, Conversation.ofId(id), this, store, {})
        session.initialize(load = { store.persisted })
        val saving = CompletableDeferred<Unit>()
        val allowSave = CompletableDeferred<Unit>()
        store.beforeWrite = {
            saving.complete(Unit)
            allowSave.await()
        }
        val generation = launch(start = CoroutineStart.UNDISPATCHED) {
            flow {
                emit(partialReply())
                awaitCancellation()
            }.onCompletion {
                session.finishGeneration()
            }.collect { message ->
                session.update { it.updateCurrentMessages(listOf(message)) }
            }
        }
        session.setJob(generation)
        generation.cancel()
        saving.await()
        assertFalse(generation.isCompleted)
        assertTrue(session.isInUse)
        allowSave.complete(Unit)
        generation.join()
        assertNull(session.getJob())
        val persisted = store.persisted!!
        assertEquals(session.state.value, persisted)
        assertEquals("partial reply", (persisted.currentMessages.single().parts[1] as UIMessagePart.Text).text)
        session.cleanup()
    }

    private fun partialReply() = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(
            UIMessagePart.Reasoning("thinking so far", finishedAt = null),
            UIMessagePart.Text("partial reply"),
            UIMessagePart.Tool(
                toolCallId = "edit-1",
                toolName = "edit_file",
                input = "{}",
                output = listOf(UIMessagePart.Text("file updated")),
            ),
        ),
    )

    @Test
    fun `stop does not resume queued approval when predecessor cancels immediately`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            var saved = false
            val first = scope.launch(start = CoroutineStart.LAZY) { awaitCancellation() }
            session.setJob(first)
            val second = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(first) { saved = true }
            }
            session.setJob(second, cancelPrevious = false)
            session.cancelJobs().forEach { it.join() }
            assertFalse(saved)
            assertTrue(first.isCancelled)
            assertTrue(second.isCancelled)
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `queued approvals preserve a decision while its save is suspended`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val completions = mutableListOf<Throwable?>()
        val session = ConversationSession(
            id,
            Conversation.ofId(id),
            scope,
            FakeConversationStore(),
            {},
            { _, cause -> completions.add(cause) }
        )
        try {
            val save = CompletableDeferred<Unit>()
            val decisions = mutableListOf<String>()
            val first = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(null) {
                    save.await()
                    decisions.add("A")
                }
            }
            session.setJob(first, cancelPrevious = false)
            val second = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(first) { decisions.add("B") }
            }
            session.setJob(second, cancelPrevious = false)
            assertTrue(first.isActive)
            assertTrue(decisions.isEmpty())
            save.complete(Unit)
            second.join()
            assertEquals(listOf("A", "B"), decisions)
            assertEquals(listOf<Throwable?>(null), completions)
            assertNull(session.getJob())
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `stopping queued approvals waits for all predecessors to stop`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            val cleanup = CompletableDeferred<Unit>()
            val first = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(null) {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { cleanup.await() }
                    }
                }
            }
            session.setJob(first, cancelPrevious = false)
            val second = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(first) { error("Must not execute") }
            }
            session.setJob(second, cancelPrevious = false)
            val third = scope.launch(start = CoroutineStart.LAZY) {
                afterPreviousGeneration(second) { error("Must not execute") }
            }
            session.setJob(third, cancelPrevious = false)
            val stopped = session.cancelJobs()
            assertTrue(first.isCancelled)
            assertTrue(second.isCancelled)
            assertFalse(third.isCompleted)
            cleanup.complete(Unit)
            stopped.forEach { it.join() }
            assertTrue(third.isCompleted)
            assertTrue(first.isCompleted)
            assertTrue(second.isCompleted)
            assertNull(session.getJob())
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `replaced job finishing late cannot clear successor or advance queue`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val completions = mutableListOf<Throwable?>()
        val id = Uuid.random()
        val session = ConversationSession(
            id,
            Conversation.ofId(id),
            scope,
            FakeConversationStore(),
            {},
            { _, cause -> completions.add(cause) }
        )
        try {
            val releaseOld = CompletableDeferred<Unit>()
            val releaseNew = CompletableDeferred<Unit>()
            val old = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { releaseOld.await() }
                }
            }
            session.setJob(old)
            val successor = scope.launch(start = CoroutineStart.LAZY) { releaseNew.await() }
            session.setJob(successor)

            releaseOld.complete(Unit)
            old.join()
            assertSame(successor, session.getJob())
            assertTrue(completions.isEmpty())

            releaseNew.complete(Unit)
            successor.join()
            assertNull(session.getJob())
            assertEquals(listOf<Throwable?>(null), completions)
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `instant completion does not leave a stale generation job`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            session.setJob(scope.launch(start = CoroutineStart.LAZY) {})
            assertNull(session.getJob())
            assertFalse(session.isGenerating)
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `generation start time is recorded before the job runs`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            var seenByJob: Long? = null
            // 立刻失败的任务报错时，开始时间必须已经记下，否则这次的错误会被当成上一轮的
            session.setJob(scope.launch(start = CoroutineStart.LAZY) { seenByJob = session.generationStartedAt.value })
            assertNotNull(seenByJob)
            assertTrue(seenByJob!! <= System.currentTimeMillis())
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }

    @Test
    fun `pending messages retain session even when queue is paused and page has no references`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), scope, FakeConversationStore(), {})
        try {
            assertFalse(session.isInUse)
            session.inbox.enqueue(listOf(UIMessagePart.Text("next")))
            session.inbox.pause()
            assertTrue(session.isInUse)
        } finally {
            session.cleanup()
            scope.cancel()
        }
    }
}
