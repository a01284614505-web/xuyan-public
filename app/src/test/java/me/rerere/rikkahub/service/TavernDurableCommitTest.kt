package me.rerere.rikkahub.service

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import me.rerere.rikkahub.data.rp.*
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class TavernDurableCommitTest {
    @Test fun durableChoiceIsAttemptedAtMostOnceAndPartialSuccessNeverAnchors() {
        val seed = 208
        val random = kotlin.random.Random(seed)
        repeat(128) { step ->
            val choice = random.nextBoolean()
            val admission = random.nextInt(3)
            var attempts = 0
            val outcome = TavernPageSubmitOutcome.afterSave(choice) {
                attempts++
                if (admission == 2) error("queue unavailable")
                admission == 1
            }
            val diagnostic = "seed=$seed step=$step choice=$choice admission=$admission"
            assertEquals(diagnostic, if (choice) 1 else 0, attempts)
            assertTrue(diagnostic, outcome.accepted)
            assertEquals(diagnostic, choice && admission == 1, outcome.queued)
            if (!choice) assertEquals(diagnostic, TavernPageSubmitOutcome.SAVED, outcome)
            else if (admission != 1) assertEquals(diagnostic, TavernPageSubmitOutcome.SAVED_BUT_CHOICE_NOT_QUEUED, outcome)
        }
    }

    @Test fun browserWireToReopenedRequestPreservesStoryAndRejectsStaleOwners() = runTest {
        // The Node fixture asserts this exact object against the production JS emitter.
        val wire = requireNotNull(javaClass.getResourceAsStream("/tavern-208-proposal.json"))
            .bufferedReader().use { it.readText() }
        assertNull(TavernBrowserProtocol.parse(wire, "fixture", false))
        assertNull(TavernBrowserProtocol.parse(wire, "expired", true))
        val proposal = TavernBrowserProtocol.parse(wire, "fixture", true) as TavernBrowserMessage.Proposal
        val gate = TavernBrowserGestureGate()
        gate.arm(10)
        assertTrue(gate.accept(proposal.sequence, 100))
        assertFalse(gate.accept(proposal.sequence, 101))
        val id = Uuid.random()
        val floor = UIMessage.assistant("Synthetic floor").copy(
            rpMvuInteractiveState = buildJsonObject { put("score", 7) })
        val alternative = UIMessage.assistant("Other branch")
        val initial = RpConfig(enabled = true, preset = sampleTavernPreset(),
            extensions = RpExtensions(interactiveHtml = true, mvu = RpMvuOptions(enabled = true), tavernPagePresetConversation = id.toString()))
        val history = listOf(floor)
        val macros = listOf(floor, alternative).mapIndexed { index, message ->
            RpPresetMacroCheckpoint(initial.presetMacroKey(), initial.tavernHistory(listOf(message)).lineages.last(),
                1, mapOf("path" to index.toString()))
        }
        val rp = initial.copy(extensions = initial.extensions.copy(presetMacroCheckpoints = macros))
        val original = Conversation.ofId(id, messages = listOf(MessageNode(messages = listOf(floor, alternative), selectIndex = 0)))
            .copy(config = ConversationConfig(rp = rp))
        val store = FakeConversationStore(original)
        val session = ConversationSession(id, original, backgroundScope, store, {})
        try {
            session.initialize(load = { original })
            val owner = session.pageOwner.value
            val before = TavernPageReader.browserData(rp, history, false, true, id.toString())
            assertEquals("old", before.getValue("preset").jsonObject.getValue("prompts").jsonArray.first().jsonObject.getValue("id").jsonPrimitive.content)
            assertEquals("OLD TEXT", assembleRpRequest(rp, history).messages.first().toText())
            val change = requireNotNull(proposal.mutation)
            val revoked = original.copy(config = ConversationConfig(rp = rp.copy(
                extensions = rp.extensions.copy(tavernPagePresetConversation = null))))
            assertTrue(runCatching { revoked.applyTavernPageMutation(floor.id, change) }.isFailure)
            assertTrue(runCatching { original.applyTavernPageMutation(alternative.id, change) }.isFailure)
            session.commitRpDraft { current ->
                check(current.matchesTavernPage(original, floor.id))
                current.applyTavernPageMutation(floor.id, change)
            }
            assertSame(owner, session.pageOwner.value)
            val saved = requireNotNull(store.persisted)
            assertEquals(original.messageNodes, saved.messageNodes)
            val reopened = Json.decodeFromString<RpConfig>(Json.encodeToString(saved.config!!.rp))
            val data = TavernPageReader.browserData(reopened, saved.currentMessages, false, true, id.toString())
            assertEquals(JsonPrimitive(7), data.getValue("native").jsonObject.getValue("stat_data").jsonObject["score"])
            assertEquals(JsonPrimitive(2), data.getValue("chat").jsonObject["route"])
            assertEquals("0", reopened.presetMacroState(history)["path"])
            assertEquals("1", reopened.presetMacroState(listOf(alternative))["path"])
            val rows = data.getValue("preset").jsonObject.getValue("prompts").jsonArray
            assertEquals(listOf("new", "old", "chatHistory"), rows.map { it.jsonObject.getValue("id").jsonPrimitive.content })
            val request = assembleRpRequest(reopened, saved.currentMessages + UIMessage.user(requireNotNull(proposal.send).line))
            assertEquals("EDITED TEXT", request.messages.first().toText())
            assertEquals("Continue", request.messages.last().toText())
            assertFalse(request.messages.any { it.toText() == "OLD TEXT" })
            session.replace(saved, true) {}
            assertNotSame(owner, session.pageOwner.value)
        } finally { session.cleanup() }
    }

    @Test fun pendingCompletionPublishesOnlyAfterDurableWriteAndFencesNewGeneration() = runTest {
        val id=Uuid.random();val pending=UIMessage.assistant("Floor").copy(rpMvuPendingFrom=0,rpMvuUpdates=listOf("<UpdateVariable>_.set('x',2);</UpdateVariable>"))
        val original=Conversation.ofId(id,messages=listOf(MessageNode(messages=listOf(pending))))
        val store=FakeConversationStore(original);val session=ConversationSession(id,original,backgroundScope,store,{})
        try {
            session.initialize(load={original});val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            store.beforeWrite={entered.complete(Unit);release.await()}
            val job=launch(start=CoroutineStart.LAZY){session.commitTavernEvent(session.incarnation){before->
                before.upsertMessage(before.messageNodes.single().id,pending.copy(rpMvuPendingFrom=null,rpMvuInteractiveState=buildJsonObject{put("x",2)},rpMvuInteractiveAfterBlocks=1))
            }}
            session.setJob(job)
            try {
                runCurrent();entered.await();assertEquals(0,session.state.value.currentMessages.single().rpMvuPendingFrom)
                assertFalse(session.canStartNextTurn);assertTrue(runCatching{session.update{it.copy(title="late")}}.isFailure)
            } finally { release.complete(Unit) }
            job.join();assertNull(session.state.value.currentMessages.single().rpMvuPendingFrom)
            assertNull(store.persisted!!.currentMessages.single().rpMvuPendingFrom)
        } finally { session.cleanup() }
    }
    @Test fun failedPersistenceAndStaleIncarnationDoNotPublish() = runTest {
        val id=Uuid.random();val pending=UIMessage.assistant("Floor").copy(rpMvuPendingFrom=0)
        val original=Conversation.ofId(id,messages=listOf(MessageNode(messages=listOf(pending))))
        val store=FakeConversationStore(original);val session=ConversationSession(id,original,backgroundScope,store,{})
        try {
            session.initialize(load={original});store.beforeWrite={error("disk write failed")}
            assertTrue(runCatching{session.commitTavernEvent(session.incarnation){it.upsertMessage(it.messageNodes.single().id,pending.copy(rpMvuPendingFrom=null))}}.isFailure)
            assertEquals(0,session.state.value.currentMessages.single().rpMvuPendingFrom)
            assertNull(session.commitTavernEvent(session.incarnation+1){error("stale transaction must not run")})
        } finally { session.cleanup() }
    }
    @Test fun stopAfterAdmissionFinishesCompletedFloorWithoutPublishingBeforeDisk() = runTest {
        val id=Uuid.random();val pending=UIMessage.assistant("Floor").copy(rpMvuPendingFrom=0)
        val original=Conversation.ofId(id,messages=listOf(MessageNode(messages=listOf(pending))))
        val store=FakeConversationStore(original);val session=ConversationSession(id,original,backgroundScope,store,{})
        try {
            session.initialize(load={original});val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
            store.beforeWrite={entered.complete(Unit);release.await()}
            val job=launch(start=CoroutineStart.LAZY){session.commitTavernEvent(session.incarnation){before->
                before.upsertMessage(before.messageNodes.single().id,pending.copy(rpMvuPendingFrom=null,rpMvuInteractiveState=buildJsonObject{put("x",2)}))
            }}
            session.setJob(job);runCurrent();entered.await();val stop=launch{session.stopGeneration()}
            try {
                runCurrent()
                assertEquals(0,session.state.value.currentMessages.single().rpMvuPendingFrom)
            } finally { release.complete(Unit) }
            stop.join();assertNull(session.state.value.currentMessages.single().rpMvuPendingFrom)
            assertNull(store.persisted!!.currentMessages.single().rpMvuPendingFrom)
        } finally { session.cleanup() }
    }

    @Test fun pagePresetWriteIsDurableExactlyOnceAndNextRequestUsesReopenedSnapshot() = runTest {
        val id=Uuid.random()
        val floor=UIMessage.assistant("Synthetic floor")
        val rp=RpConfig(enabled=true,preset=sampleTavernPreset(),
            extensions=RpExtensions(interactiveHtml=true,tavernPagePresetConversation=id.toString()))
        val original=Conversation.ofId(id,messages=listOf(MessageNode(messages=listOf(floor))))
            .copy(config=ConversationConfig(rp=rp))
        val store=FakeConversationStore(original); val session=ConversationSession(id,original,backgroundScope,store,{})
        val patch=TavernPageMutation(preset=buildJsonObject {
            put("order",JsonArray(listOf(buildJsonObject { put("id","new");put("enabled",true) },
                buildJsonObject { put("id","chatHistory");put("enabled",true) })))
        })
        try {
            session.initialize(load={original})
            val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            store.beforeWrite={entered.complete(Unit);release.await()}
            var publishCount=0
            val job=launch {
                session.commitRpDraft(onCommitted={publishCount++}) { before ->
                    check(before.matchesTavernPage(original,floor.id))
                    before.applyTavernPageMutation(floor.id,patch)
                }
            }
            runCurrent();entered.await()
            assertEquals(0,publishCount)
            assertEquals(rp,session.state.value.config!!.rp)
            release.complete(Unit);job.join()
            assertEquals(1,publishCount)
            assertFalse(session.state.value.matchesTavernPage(original,floor.id))
            val reopened=Json.decodeFromString<RpConfig>(Json.encodeToString(store.persisted!!.config!!.rp))
            assertEquals("NEW TEXT",assembleRpRequest(reopened,original.currentMessages).messages.first().toText())
            assertTrue(assembleRpRequest(reopened,original.currentMessages).messages.none { it.toText()=="OLD TEXT" })
            // A duplicate stale page is rejected before another durable admission.
            assertTrue(runCatching {
                session.commitRpDraft(onCommitted={publishCount++}) { before ->
                    check(before.matchesTavernPage(original,floor.id));before.applyTavernPageMutation(floor.id,patch)
                }
            }.isFailure)
            assertEquals(1,publishCount)
        } finally { session.cleanup() }
    }

    @Test fun failedPagePresetPersistenceNeverPublishesAndOutcomeSeparatesPartialAdmission() = runTest {
        val id=Uuid.random(); val floor=UIMessage.assistant("Synthetic floor")
        val rp=RpConfig(enabled=true,preset=sampleTavernPreset(),
            extensions=RpExtensions(interactiveHtml=true,tavernPagePresetConversation=id.toString()))
        val original=Conversation.ofId(id,messages=listOf(MessageNode(messages=listOf(floor)))).copy(config=ConversationConfig(rp=rp))
        val store=FakeConversationStore(original); val session=ConversationSession(id,original,backgroundScope,store,{})
        try {
            session.initialize(load={original});store.beforeWrite={error("disk rejected")}
            var committed=false
            val mutation=TavernPageMutation(preset=buildJsonObject { put("order",JsonArray(emptyList())) })
            assertTrue(runCatching {
                session.commitRpDraft(onCommitted={committed=true}) { before -> before.applyTavernPageMutation(floor.id,mutation) }
            }.isFailure)
            assertFalse(committed); assertEquals(rp,session.state.value.config!!.rp)
            assertFalse(TavernPageSubmitOutcome.REJECTED.accepted)
            assertTrue(TavernPageSubmitOutcome.SAVED_BUT_CHOICE_NOT_QUEUED.accepted)
            assertNotEquals(TavernPageSubmitOutcome.SAVED_AND_QUEUED,TavernPageSubmitOutcome.SAVED_BUT_CHOICE_NOT_QUEUED)
        } finally { session.cleanup() }
    }

}
