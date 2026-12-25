package me.rerere.rikkahub.data.draft

import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.ui.hooks.ChatInputState
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class ComposerDraftStoreTest {
    private class MemoryStorage : DraftStorage {
        private val records = mutableMapOf<String, String>()
        override fun read(key: String) = records[key]
        override fun keys(): Set<String> = records.keys.toSet()
        override fun write(key: String, value: String?, durable: Boolean): Boolean {
            if (value == null) records.remove(key) else records[key] = value
            return true
        }
    }

    @Test fun draftsArePerConversationAndSurviveNewStoreInstances() {
        val db = MemoryStorage()
        val a = Uuid.random()
        val b = Uuid.random()
        val draft = ComposerDraft("  中文草稿\n\n尾部  ", listOf(UIMessagePart.Image("file:///a.png")))
        val store = ComposerDraftStore(db)
        assertTrue(store.save(a, draft))
        assertTrue(store.save(b, ComposerDraft("different")))
        val reopened = ComposerDraftStore(db)
        assertEquals(draft, reopened.active(a))
        assertEquals(ComposerDraft("different"), reopened.active(b))
        assertEquals(ComposerDraft(), reopened.active(Uuid.random()))
        assertEquals(setOf("file:///a.png"), reopened.referencedFileUrls())
        reopened.discard(a)
        assertFalse(reopened.hasDraft(a))
        assertTrue(reopened.hasDraft(b))
    }

    @Test fun queuedDraftSurvivesRestartWithoutAutomaticallyReplayingIt() {
        val db = MemoryStorage()
        val c = Uuid.random()
        val m = Uuid.random()
        val store = ComposerDraftStore(db)
        val old = ComposerDraft("first", listOf(UIMessagePart.Image("file:///queued.png")))
        assertTrue(store.beginSubmission(c, m, old))
        assertEquals(ComposerDraft(), store.active(c))
        val newer = ComposerDraft("second")
        store.save(c, newer)
        assertEquals(newer, store.recover(c, emptySet(), newer)) // Still owned by live inbox
        val reopened = ComposerDraftStore(db) // Process runtime reset, same persisted data
        val recovered = reopened.recover(c, emptySet(), reopened.active(c))
        assertEquals(ComposerDraft("first\n\nsecond", old.attachments), recovered)
        assertEquals(recovered, reopened.recover(c, emptySet(), recovered))
        assertFalse(reopened.isPending(c, m))
    }

    @Test fun successfulDurableSendDoesNotReturnAsDraftEvenAfterAbruptRestart() {
        val db = MemoryStorage()
        val c = Uuid.random()
        val m = Uuid.random()
        val first = ComposerDraft("same text")
        val store = ComposerDraftStore(db)
        assertTrue(store.beginSubmission(c, m, first))
        // Simulate DB committed, process stopped before the recovery copy was removed.
        val reopened = ComposerDraftStore(db)
        assertEquals(ComposerDraft(), reopened.recover(c, setOf(m), reopened.active(c)))
        assertFalse(reopened.hasDraft(c))
        val n = Uuid.random()
        assertTrue(reopened.beginSubmission(c, n, first))
        // Equal text is not the same message ID.
        val again = ComposerDraftStore(db)
        assertEquals(first, again.recover(c, setOf(m), ComposerDraft()))
    }

    @Test fun rejectionAndFailurePreserveInputWhileSuccessfulQueueRemovalDoesNot() {
        val db = MemoryStorage()
        val store = ComposerDraftStore(db)
        val c = Uuid.random()
        val m = Uuid.random()
        val original = ComposerDraft("try again")
        assertTrue(store.beginSubmission(c, m, original))
        store.rejectSubmission(c, m, original)
        assertEquals(original, store.active(c))
        assertTrue(store.beginSubmission(c, m, original))
        val edited = listOf(UIMessagePart.Text("edited"), UIMessagePart.Image("file:///queued.png"))
        store.updatePending(c, m, edited)
        store.failSubmission(c, m)
        val recovered = store.recover(c, emptySet(), ComposerDraft("new"))
        assertEquals(ComposerDraft("edited\n\nnew", listOf(edited.last())), recovered)
        val next = Uuid.random()
        assertTrue(store.beginSubmission(c, next, recovered))
        store.completeSubmission(c, next)
        assertFalse(store.hasDraft(c))
    }

    @Test fun historyEditingNeverOverwritesUnsentComposer() {
        val state = ChatInputState()
        val draft = ComposerDraft("unsent", listOf(UIMessagePart.Image("file:///unsent.png")))
        state.restoreComposerDraft(draft)
        state.beginEditing(Uuid.random(), listOf(UIMessagePart.Text("history")))
        state.setMessageText("changed old history")
        assertEquals(draft, state.composerDraft())
        assertEquals(listOf(UIMessagePart.Text("changed old history")), state.getContents())
        state.clearInput()
        assertEquals(draft, state.composerDraft())
        assertFalse(state.isEditing())
        state.clearInput()
        assertTrue(state.composerDraft().isEmpty)
    }
}
