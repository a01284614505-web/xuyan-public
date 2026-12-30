package me.rerere.rikkahub.service

import java.io.IOException
import kotlin.random.Random
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.selectBranch
import me.rerere.rikkahub.data.model.withToolApproval
import org.junit.Assert.*
import org.junit.Test

class Xuyan207UserSequenceAuditTest {
    private fun parts(text: String) = listOf(UIMessagePart.Text(text))

    @Test fun twoInboxesReplayPauseEditWithdrawAndSend() {
        for (seed in listOf(207, 715, 1103, 1229)) {
            val random = Random(seed)
            val chats = List(2) { Uuid.random() }
            val queues = List(2) { ConversationInbox() }
            val expected = List(2) { linkedMapOf<Uuid, String>() }
            val paused = BooleanArray(2)
            repeat(96) { step ->
                val i = random.nextInt(2)
                val q = queues[i]
                val rows = expected[i]
                val action = random.nextInt(7)
                val trace = "seed=$seed step=$step chat=$i action=$action"
                val id = rows.keys.randomOrNull(random)
                when (action) {
                    0, 1 -> {
                        val key = Uuid.random()
                        rows[key] = "🌿 $step"
                        q.enqueue(parts(rows.getValue(key)), messageId = key)
                    }
                    2 -> {
                        q.pause()
                        paused[i] = true
                    }
                    3 -> {
                        q.resume()
                        paused[i] = false
                    }
                    4 -> if (id != null) {
                        val lease = checkNotNull(q.beginEditLease(chats[i], id)) { trace }
                        val edited = parts("edit $step")
                        assertNull(trace, queues[1 - i].finishEdit(lease, edited))
                        assertNull(trace, q.finishEdit(lease, edited) { false })
                        assertTrue(trace, q.state.value.messages.single { it.id == id }.isEditing)
                        assertNotNull(trace, q.finishEdit(lease, edited))
                        assertNull(trace, q.finishEdit(lease, parts("late")))
                        rows[id] = "edit $step"
                    }
                    5 -> if (id != null) {
                        rows.remove(id)
                        assertEquals(trace, id, q.remove(id)?.id)
                        assertNull(trace, q.remove(id))
                    }
                    else -> {
                        val next = rows.keys.firstOrNull()?.takeUnless { paused[i] }
                        val sent = q.takeNext() as InboxTurn.Message?
                        assertEquals(trace, next, sent?.message?.id)
                        if (next != null) assertEquals(trace, parts(rows.remove(next)!!), sent!!.message.parts)
                    }
                }
                for (j in queues.indices) {
                    val state = queues[j].state.value
                    assertEquals(trace, paused[j], state.paused)
                    assertEquals(trace, expected[j].map { it.key to parts(it.value) },
                        state.messages.map { it.id to it.parts })
                }
            }
        }
    }

    @Test fun stopDuringInterruptJoinThenResumeWithAnOpenEdit() {
        val q = ConversationInbox()
        val first = Uuid.random()
        val waiter = CompletableDeferred<String?>()
        q.enqueue(parts("draft"), reply = waiter, messageId = first)
        val edit = q.beginEditLease(Uuid.random(), first)!!
        val interrupt = q.insertInterruption(parts("urgent"))
        q.pause()
        assertTrue(waiter.isCancelled)
        assertNull(q.takeInterruption(interrupt))
        assertNull(q.takeNext())
        q.resume()
        assertEquals(interrupt, (q.takeNext() as InboxTurn.Message).message.id)
        assertNull(q.takeNext())
        assertNotNull(q.finishEdit(edit, parts("corrected")))
        assertEquals(parts("corrected"), (q.takeNext() as InboxTurn.Message).message.parts)
        assertNull(q.takeNext())
    }

    @Test fun duplicateSubmissionCannotStrandTheSecondReplyObserver() {
        val q = ConversationInbox()
        val id = Uuid.random()
        val replies = List(2) { CompletableDeferred<String?>() }
        replies.forEach { q.enqueue(parts("send once"), reply = it, messageId = id) }
        val sent = (q.takeNext() as InboxTurn.Message).message
        sent.reply!!.complete("done")
        assertNull(q.takeNext())
        assertTrue("every observer must receive completion or rejection", replies.all { it.isCompleted })
    }

    @Test fun delayedFailedWriteThenRegenerationSurvivesSwitchAndRetry() = runTest {
        val disk = FakeConversationStore()
        val other = FakeConversationStore()
        fun open(store: FakeConversationStore): ConversationSession {
            val id = Uuid.random()
            return ConversationSession(id, Conversation.ofId(id), this, store, {})
        }
        val a = open(disk)
        val b = open(other)
        for (session in listOf(a, b)) {
            val initial = session.state.value
            session.initialize(load = { null }, create = { initial })
        }
        val node = Uuid.random()
        val original = UIMessage.assistant("first")
        a.update { it.upsertMessage(node, original) }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        disk.beforeWrite = {
            entered.complete(Unit)
            release.await()
            throw IOException("synthetic disk full")
        }
        val failed = async { runCatching { a.flush() }.exceptionOrNull() }
        entered.await()
        b.update { it.upsertMessage(Uuid.random(), UIMessage.user("other chat")) }
        b.flush()
        a.update { it.upsertMessage(node, UIMessage.assistant("retry")) }
        release.complete(Unit)
        assertTrue(failed.await() is IOException)
        assertTrue(disk.writes.isEmpty())
        disk.beforeWrite = {}
        a.flush()
        a.flush()
        val saved = disk.writes.single().second
        assertEquals("retry", saved.currentMessages.single().toText())
        assertEquals("first", saved.selectBranch(node, 0, original.id).currentMessages.single().toText())
        assertEquals("other chat", other.writes.single().second.currentMessages.single().toText())
    }

    private fun pending(name: String) = UIMessagePart.Tool(
        "call_0", name, "{}", approvalState = ToolApprovalState.Pending,
    )

    @Test fun regeneratedQuestionMustLeaveHiddenToolPendingWhenProviderReusesId() {
        val node = Uuid.random()
        val hidden = UIMessage.assistant("").copy(parts = listOf(pending("write_file")))
        val question = UIMessage.assistant("").copy(parts = listOf(pending("ask_user")))
        val chat = Conversation.ofId(Uuid.random()).upsertMessage(node, hidden).upsertMessage(node, question)
        val answer = ToolApprovalState.Answered("""{"answers":{"route":"east"}}""")
        val updated = checkNotNull(chat.withToolApproval("call_0", answer))
        assertNull(updated.withToolApproval("call_0", answer))
        assertEquals(hidden, updated.selectBranch(node, 0).currentMessages.single())
        assertNotNull(updated.selectBranch(node, 0).withToolApproval("call_0", ToolApprovalState.Approved))
    }

    @Test fun ambiguousApprovalCannotReleaseTwoPendingCallsTogether() {
        val message = UIMessage.assistant("").copy(parts = listOf(pending("read_file"), pending("write_file")))
        val chat = Conversation.ofId(Uuid.random()).upsertMessage(Uuid.random(), message)
        assertNull(chat.withToolApproval("call_0", ToolApprovalState.Approved))
    }
}
