package me.rerere.rikkahub.service

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class TavernDurableCommitTest {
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
}
