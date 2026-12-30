package me.rerere.rikkahub.service

import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.draft.ComposerDraft
import me.rerere.rikkahub.data.draft.ComposerDraftStore
import me.rerere.rikkahub.data.draft.DraftStorage
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class QueuedEditPersistenceTest {
    // Simulate SharedPreferences updating its in-memory value even if committing to disk fails.
    private class Storage : DraftStorage {
        val records = mutableMapOf<String, String>()
        var rejectNextDurable = false
        var durableWrites = 0
        override fun read(key: String) = records[key]
        override fun keys() = records.keys.toSet()
        override fun write(key: String, value: String?, durable: Boolean): Boolean {
            if (value == null) records.remove(key) else records[key] = value
            if (durable) durableWrites++
            if (durable && rejectNextDurable) { rejectNextDurable = false; return false }
            return true
        }
    }

    @Test fun `failed queued edit save leaves lease blocked and pending draft intact until retry`() {
        val storage = Storage()
        val store = ComposerDraftStore(storage)
        val chat = Uuid.random()
        val otherChat = Uuid.random()
        val id = Uuid.random()
        val original = ComposerDraft("original", listOf(UIMessagePart.Image("file:///old.png")))
        val newer = ComposerDraft("newer unsent")
        val other = ComposerDraft("independent")
        assertTrue(store.beginSubmission(chat, id, original))
        assertTrue(store.save(chat, newer))
        assertTrue(store.beginSubmission(otherChat, id, other))
        val queue = ConversationInbox()
        val originalParts = listOf(UIMessagePart.Text(original.text)) + original.attachments
        queue.enqueue(originalParts, messageId = id)
        val old = queue.beginEditLease(chat, id)!!
        assertNotNull(queue.finishEdit(old, null))
        val current = queue.beginEditLease(chat, id)!!
        val replacement = listOf(UIMessagePart.Text("replacement"), UIMessagePart.Image("file:///new.png"))
        fun finish(edit: QueuedMessageEdit, parts: List<UIMessagePart>?) = queue.finishEdit(edit, parts) {
            // The queue must still be blocked while its durable recovery copy is being updated.
            assertNull(queue.takeNext())
            store.commitPendingEdit(edit.conversationId, edit.messageId, it)
        }
        val writesBefore = storage.durableWrites
        assertNull(finish(old, replacement))
        assertNull(finish(old, null))
        assertEquals(writesBefore, storage.durableWrites)
        storage.rejectNextDurable = true
        assertNull(finish(current, replacement))
        assertEquals(originalParts, queue.state.value.messages.single().parts)
        assertTrue(queue.state.value.messages.single().isEditing)
        assertNull(queue.takeNext())
        // Independent process view of the failed write; original recovery copy and newer composer survive.
        val failedReopened = ComposerDraftStore(Storage().also { it.records.putAll(storage.records) })
        assertEquals(ComposerDraft("original\n\nnewer unsent", original.attachments), failedReopened.recover(chat, emptySet(), newer))
        assertEquals(other, failedReopened.recover(otherChat, emptySet(), ComposerDraft()))
        assertEquals(newer, store.active(chat))
        assertEquals(originalParts, finish(current, replacement)!!.parts)
        assertNull(finish(current, replacement))
        assertEquals(replacement, queue.nextMessage()!!.parts)
        assertNull(queue.takeNext())
        val reopened = ComposerDraftStore(Storage().also { it.records.putAll(storage.records) })
        assertEquals(ComposerDraft("replacement\n\nnewer unsent", listOf(replacement.last())), reopened.recover(chat, emptySet(), newer))
        assertEquals(other, reopened.recover(otherChat, emptySet(), ComposerDraft()))
    }
}
