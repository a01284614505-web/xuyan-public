package me.rerere.rikkahub.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/** 只关心用户输入的测试用：下一轮是发送用户输入时返回它 */
internal fun ConversationInbox.nextMessage(): QueuedMessage? = (takeNext() as? InboxTurn.Message)?.message

internal fun ConversationInbox.removeMessage(id: Uuid): QueuedMessage? = remove(id) as QueuedMessage?

class ConversationInboxTest {
    @Test
    fun repeatedComposerIdsKeepTheirFirstPayloadAndFifoPosition() {
        val seed = 207
        val random = kotlin.random.Random(seed)
        val queue = ConversationInbox()
        val ids = List(6) { Uuid.parse("00000000-0000-0000-0000-00000000000$it") }
        val expected = linkedMapOf<Uuid, String>()
        repeat(80) { step ->
            val id = ids[random.nextInt(ids.size)]
            val trace = "seed=$seed step=$step id=$id"
            when (random.nextInt(5)) {
                0 -> assertEquals(trace, expected.remove(id)?.let(::text), queue.removeMessage(id)?.parts)
                1 -> {
                    val head = expected.keys.firstOrNull()
                    assertEquals(trace, head, queue.nextMessage()?.id)
                    if (head != null) expected.remove(head)
                }
                else -> {
                    expected.getOrPut(id) { trace }
                    queue.enqueue(text(trace), messageId = id)
                }
            }
            assertEquals(trace, expected.keys.toList(), queue.state.value.messages.map { it.id })
            assertEquals(trace, expected.values.map(::text), queue.state.value.messages.map { it.parts })
        }
    }

    @Test
    fun reopenedEditRejectsOldDialogAndSendsOnlyCurrentDraft() {
        for (saveFirst in listOf(false, true)) {
            val queue = ConversationInbox()
            val conversationId = Uuid.random()
            val id = Uuid.random()
            val image = UIMessagePart.Image("file:///synthetic.png")
            val original = text("original") + image
            queue.enqueue(original, answer = false, messageId = id)
            queue.enqueue(text("next"))
            val writes = mutableListOf<List<UIMessagePart>>()
            fun finish(dialog: QueuedMessageEdit, parts: List<UIMessagePart>?) =
                queue.finishEdit(dialog, parts) { writes += it; true }

            val old = queue.beginEditLease(conversationId, id)!!
            val previousSaved = (text("first save") + image).takeIf { saveFirst }
            assertEquals(original, finish(old, previousSaved)!!.parts)
            val current = queue.beginEditLease(conversationId, id)!!
            assertTrue(old.token != current.token)
            assertEquals(conversationId, current.conversationId)
            val expected = previousSaved ?: original
            val draft = text("current") + image
            assertNull(finish(old, text("stale")))
            assertNull(finish(old, null))
            assertEquals(expected, queue.state.value.messages.first().parts)
            assertNull(queue.takeNext())
            assertNull(finish(current, text(" ")))
            assertNull(queue.takeNext())
            assertEquals(expected, finish(current, draft)!!.parts)
            assertNull(finish(current, text("duplicate")))
            assertNull(finish(current, null))
            assertEquals(listOfNotNull(previousSaved, draft), writes)
            val sent = queue.nextMessage()!!
            assertEquals(id, sent.id)
            assertFalse(sent.answer)
            assertEquals(draft, sent.parts)
            assertEquals(text("next"), queue.nextMessage()!!.parts)
            assertNull(queue.takeNext())
        }
    }

    @Test
    fun oldEditDisposalAndConfirmationStayBoundToTheirOriginalConversation() {
        val firstId = Uuid.random()
        val secondId = Uuid.random()
        val messageId = Uuid.random() // Deliberately duplicate the ID across two independent chats.
        val first = ConversationInbox()
        val second = ConversationInbox()
        val queues = mapOf(firstId to first, secondId to second)
        first.enqueue(text("first"), messageId = messageId)
        second.enqueue(text("second"), messageId = messageId)
        val writes = mutableListOf<Pair<Uuid, List<UIMessagePart>>>()
        fun finish(edit: QueuedMessageEdit, parts: List<UIMessagePart>?) =
            queues[edit.conversationId]?.finishEdit(edit, parts) { writes += edit.conversationId to it; true }
        val oldFirst = first.beginEditLease(firstId, messageId)!!
        val secondLease = second.beginEditLease(secondId, messageId)!!
        // Switch chats; a callback retaining oldFirst may only close its own first lease.
        assertNull(second.finishEdit(oldFirst, text("wrong chat")))
        assertEquals(text("first"), finish(oldFirst, null)!!.parts)
        val reopenedFirst = first.beginEditLease(firstId, messageId)!!
        assertNull(finish(oldFirst, text("old confirmation")))
        assertNull(finish(oldFirst, null))
        assertNull(first.takeNext())
        assertNull(second.takeNext())
        finish(secondLease, text("second saved"))
        finish(reopenedFirst, text("first saved"))
        assertEquals(listOf(secondId to text("second saved"), firstId to text("first saved")), writes)
        assertEquals(text("first saved"), first.nextMessage()!!.parts)
        assertEquals(text("second saved"), second.nextMessage()!!.parts)
    }

    @Test
    fun legacyCompletionNeverGuessesReopenedOrReusedMessageIdentity() {
        val queue = ConversationInbox()
        val id = Uuid.random()
        val conversation = Uuid.random()
        queue.enqueue(text("initial"), messageId = id)
        val old = queue.beginEdit(id)!!
        assertEquals(text("initial"), queue.finishEdit(id, text("accepted first"))!!.parts)
        val current = queue.beginEditLease(conversation, id)!!
        assertNull(queue.finishEdit(id, text("unbound stale")))
        assertNull(queue.finishEdit(id))
        assertNull(queue.finishEdit(id, old.editToken!!, text("bound stale")))
        assertEquals(text("accepted first"), queue.state.value.messages.single().parts)
        assertEquals(text("accepted first"), queue.finishEdit(current, text("correct"))!!.parts)
        queue.remove(id)
        queue.enqueue(text("reused ID"), messageId = id)
        val reused = queue.beginEdit(id)!!
        assertNull(queue.finishEdit(id, text("late legacy")))
        assertNull(queue.takeNext())
        assertEquals(text("reused ID"), queue.finishEdit(id, reused.editToken!!, text("safe explicit"))!!.parts)
        assertEquals(text("safe explicit"), queue.nextMessage()!!.parts)
    }

    @Test
    fun stopWhileInterruptionWaitsForCancellationRequiresExplicitResume() {
        val queue = ConversationInbox()
        queue.enqueue(text("older"), answer = false)
        val id = queue.insertInterruption(text("interrupt"))
        queue.pause()
        queue.pause()
        assertNull(queue.takeInterruption(id))
        assertNull(queue.takeNext())
        queue.resume()
        assertEquals(id, queue.nextMessage()!!.id)
        val older = queue.nextMessage()!!
        assertEquals(text("older"), older.parts)
        assertFalse(older.answer)
        assertNull(queue.takeNext())
    }

    @Test
    fun interruptionBypassesOnlyItsOwnPauseOnce() {
        val queue = ConversationInbox()
        queue.enqueue(text("older"))
        val id = queue.insertInterruption(text("interrupt"))
        assertEquals(id, queue.takeInterruption(id)!!.id)
        assertNull(queue.takeInterruption(id))
        assertNull(queue.takeNext())
        queue.resume()
        assertEquals(text("older"), queue.nextMessage()!!.parts)
    }

    @Test
    fun lateConfirmationCannotReplaceSavedOrCancelledQueuedEdit() {
        val random = kotlin.random.Random(206)
        val queues = List(2) { ConversationInbox() }
        val expected = List(2) { mutableListOf<List<UIMessagePart>>() }
        repeat(32) { step ->
            val index = random.nextInt(2)
            val queue = queues[index]
            val original = text("original-$step")
            val edited = listOf(UIMessagePart.Image("file:///synthetic-$step.png"))
            val save = random.nextBoolean()
            expected[index].add(if (save) edited else original)
            queue.enqueue(original)
            val id = queue.state.value.messages.last().id
            queue.beginEdit(id)
            queue.finishEdit(id, edited.takeIf { save })
            assertNull(queue.finishEdit(id, text("stale")))
        }
        queues.forEachIndexed { index, queue ->
            assertEquals(expected[index], List(expected[index].size) { queue.nextMessage()!!.parts })
            assertNull(queue.takeNext())
        }
    }

    @Test
    fun storySourceAndRoleApplyToOneTurnOnly() {
        val queue = ConversationInbox()
        val source = Uuid.random()
        queue.enqueue(text("Guide: onward"), storySource = source, asCharacter = true)
        queue.enqueue(text("ordinary"))
        val signed = queue.nextMessage()!!
        assertTrue(signed.asCharacter)
        assertEquals(source, signed.storySource)
        val ordinary = queue.nextMessage()!!
        assertFalse(ordinary.asCharacter)
        assertNull(ordinary.storySource)
    }

    private fun text(value: String) = listOf(UIMessagePart.Text(value))

    private fun notice(name: String) = UIMessagePart.Notice(title = name, text = "<notice>$name</notice>")

    @Test
    fun `editing a voice message preserves its reply observer and queue position`() {
        val queue = ConversationInbox()
        val reply = CompletableDeferred<String?>()
        queue.enqueue(text("original"), reply = reply)
        queue.enqueue(text("later"))
        val id = queue.state.value.messages.first().id
        queue.beginEdit(id)
        assertNull(queue.nextMessage())
        queue.finishEdit(id, text("edited"))
        val dispatched = queue.nextMessage()!!
        assertEquals(text("edited"), dispatched.parts)
        assertTrue(dispatched.reply === reply)
        assertFalse(reply.isCompleted)
        assertEquals(text("later"), queue.nextMessage()!!.parts)
    }

    @Test
    fun `pausing resolves voice observers but retains queued content for manual resume`() = runBlocking {
        val queue = ConversationInbox()
        val reply = CompletableDeferred<String?>()
        queue.enqueue(text("keep me"), reply = reply)
        queue.pause()
        assertTrue(reply.isCompleted)
        assertTrue(runCatching { reply.await() }.exceptionOrNull() is IllegalStateException)
        assertEquals(text("keep me"), queue.state.value.messages.single().parts)
        queue.resume()
        assertEquals(text("keep me"), queue.nextMessage()!!.parts)
    }

    @Test
    fun `tool approval can release reply observers without removing or resuming messages`() = runBlocking {
        val queue = ConversationInbox()
        val reply = CompletableDeferred<String?>()
        queue.enqueue(text("pending"), reply = reply)
        queue.failReplyWaiters("approval required")
        assertEquals("approval required", runCatching { reply.await() }.exceptionOrNull()?.message)
        assertEquals(1, queue.state.value.messages.size)
        assertFalse(queue.state.value.paused)
    }

    @Test
    fun `dispatches in submission order and preserves send without answer`() {
        val queue = ConversationInbox()
        queue.enqueue(text("first"))
        queue.enqueue(text("second"), answer = false)

        assertEquals(text("first"), queue.nextMessage()!!.parts)
        val second = queue.nextMessage()!!
        assertEquals(text("second"), second.parts)
        assertFalse(second.answer)
        assertNull(queue.nextMessage())
    }

    @Test
    fun `editing the head blocks later messages and keeps its position`() {
        val queue = ConversationInbox()
        queue.enqueue(text("first"))
        queue.enqueue(text("second"))
        val id = queue.state.value.messages.first().id

        queue.beginEdit(id)
        assertNull(queue.nextMessage())
        queue.finishEdit(id, text("edited"))

        val first = queue.nextMessage()!!
        assertEquals(id, first.id)
        assertEquals(text("edited"), first.parts)
        assertEquals(text("second"), queue.nextMessage()!!.parts)
    }

    @Test
    fun `editing a later message does not block earlier messages`() {
        val queue = ConversationInbox()
        queue.enqueue(text("first"))
        queue.enqueue(text("second"))
        queue.beginEdit(queue.state.value.messages.last().id)

        assertEquals(text("first"), queue.nextMessage()!!.parts)
        assertNull(queue.nextMessage())
    }

    @Test
    fun `cancelling an edit restores the original input and attachments`() {
        val queue = ConversationInbox()
        val parts = text("question") + UIMessagePart.Image("file:///test.png")
        queue.enqueue(parts)
        val id = queue.state.value.messages.single().id
        queue.beginEdit(id)
        queue.finishEdit(id)

        assertEquals(parts, queue.nextMessage()!!.parts)
    }

    @Test
    fun `removing a message skips it without changing following input`() {
        val queue = ConversationInbox()
        queue.enqueue(text("first"))
        queue.enqueue(text("second"))
        queue.removeMessage(queue.state.value.messages.first().id)

        assertEquals(text("second"), queue.nextMessage()!!.parts)
        assertNull(queue.nextMessage())
    }

    @Test
    fun `new input and edits cannot silently resume a paused queue`() {
        val queue = ConversationInbox()
        queue.enqueue(text("first"))
        queue.pause()
        queue.enqueue(text("second"))
        val id = queue.state.value.messages.first().id
        queue.beginEdit(id)
        queue.finishEdit(id, text("edited"))

        assertTrue(queue.state.value.paused)
        assertNull(queue.nextMessage())
        queue.resume()
        assertEquals(text("edited"), queue.nextMessage()!!.parts)
        assertEquals(text("second"), queue.nextMessage()!!.parts)
    }

    @Test
    fun `late edit cannot recreate a removed or dispatched message`() {
        val queue = ConversationInbox()
        queue.enqueue(text("first"))
        val id = queue.nextMessage()!!.id

        assertNull(queue.beginEdit(id))
        queue.finishEdit(id, text("late"))
        assertTrue(queue.state.value.messages.isEmpty())
    }

    @Test
    fun `rejects empty input but accepts attachment only input`() {
        val queue = ConversationInbox()
        queue.enqueue(text("  "))
        queue.enqueue(emptyList())
        assertNull(queue.nextMessage())

        val parts = listOf(UIMessagePart.Image("file:///test.png"))
        queue.enqueue(parts)
        assertEquals(parts, queue.nextMessage()!!.parts)
    }

    @Test
    fun `submission snapshots caller owned list`() {
        val queue = ConversationInbox()
        val parts = mutableListOf<UIMessagePart>(UIMessagePart.Text("original"))
        queue.enqueue(parts)
        parts.clear()

        assertEquals(text("original"), queue.nextMessage()!!.parts)
    }

    @Test
    fun `queues are isolated per conversation`() {
        val first = ConversationInbox()
        val second = ConversationInbox()
        first.enqueue(text("first"))
        second.enqueue(text("second"))
        first.pause()

        assertNull(first.nextMessage())
        assertEquals(text("second"), second.nextMessage()!!.parts)
    }

    @Test
    fun `notices start a turn only when no user input is waiting`() {
        val inbox = ConversationInbox()
        inbox.post("a", notice("a"))
        inbox.enqueue(text("question"))

        assertEquals(text("question"), (inbox.takeNext() as InboxTurn.Message).message.parts)
        assertEquals(InboxTurn.Notices, inbox.takeNext())
        // 开始一轮不会取走通知，由那一轮自己取
        assertEquals(listOf(notice("a")), inbox.takeNotices())
        assertNull(inbox.takeNext())
    }

    @Test
    fun `pausing holds back notice turns but a running turn can still take them`() {
        val inbox = ConversationInbox()
        inbox.post("a", notice("a"))
        inbox.pause()

        assertNull(inbox.takeNext())
        assertEquals(listOf(notice("a")), inbox.takeNotices())
        assertTrue(inbox.state.value.items.isEmpty())
    }

    @Test
    fun `an edited head blocks later input but not notices`() {
        val inbox = ConversationInbox()
        inbox.enqueue(text("first"))
        inbox.beginEdit(inbox.state.value.messages.single().id)
        inbox.post("a", notice("a"))

        assertEquals(InboxTurn.Notices, inbox.takeNext())
    }

    @Test
    fun `withdrawing removes only the unsent notice with that key`() {
        val inbox = ConversationInbox()
        inbox.post("a", notice("a"))
        inbox.post("b", notice("b"))
        inbox.withdraw("a")
        inbox.withdraw("missing")

        assertEquals(listOf(notice("b")), inbox.takeNotices())
    }

    @Test
    fun `posting the same key again replaces the notice in place`() {
        val inbox = ConversationInbox()
        inbox.post("a", notice("old"))
        inbox.enqueue(text("question"))
        inbox.post("a", notice("new"))

        assertEquals(listOf("a", null), inbox.state.value.items.map { (it as? QueuedNotice)?.key })
        assertEquals(listOf(notice("new")), inbox.takeNotices())
    }

    @Test
    fun `removing a notice drops it`() {
        val inbox = ConversationInbox()
        inbox.post("a", notice("a"))
        val removed = inbox.remove(inbox.state.value.items.single().id)

        assertTrue(removed is QueuedNotice)
        assertTrue(inbox.takeNotices().isEmpty())
    }
}
