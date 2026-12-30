package me.rerere.rikkahub.service

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import kotlin.uuid.Uuid
import org.junit.Assert.*
import org.junit.Test

class GenerationReplyLeaseTest {
    private fun chat(vararg messages: UIMessage) = Conversation(
        assistantId = Uuid.random(), messageNodes = messages.map { MessageNode.of(it) }
    )

    @Test fun regenerateKeepsBothCandidatesAndLaterNodesButRejectsLateBranchWrite() {
        val user = UIMessage.user("First")
        val old = UIMessage.assistant("Original")
        val later = UIMessage.user("Later")
        val end = UIMessage.assistant("Later reply")
        val initial = chat(user, old, later, end)
        val target = initial.messageNodes[1].id
        val lease = GenerationReplyLease(initial, target, listOf(user), null)
        val candidate = UIMessage.assistant("New")
        val written = requireNotNull(lease.write(initial, candidate))
        assertEquals(listOf(old.id, candidate.id), written.messageNodes[1].messages.map { it.id })
        assertEquals(later.id, written.currentMessages[2].id)
        assertEquals(end.id, written.currentMessages[3].id)
        val selectedOld = written.copy(messageNodes = written.messageNodes.mapIndexed { i, node ->
            if (i == 1) node.copy(selectIndex = 0) else node
        })
        assertNull(lease.write(selectedOld, candidate.copy(parts = UIMessage.assistant("Late").parts)))
        assertEquals(old.id, selectedOld.currentMessages[1].id)
        val deleted = written.copy(messageNodes = written.messageNodes.filter { it.id != target })
        assertNull(lease.write(deleted, candidate))
    }

    @Test fun continuationEditIsNotOverwrittenEvenIfNodeIdRemains() {
        val user = UIMessage.user("Question")
        val old = UIMessage.assistant("Answer")
        val initial = chat(user, old)
        val target = initial.messageNodes.last().id
        val lease = GenerationReplyLease(initial, target, initial.currentMessages, old.id)
        val delta = old.copy(parts = UIMessage.assistant("Answer plus").parts)
        val first = requireNotNull(lease.write(initial, delta))
        val edited = UIMessage.assistant("Edited manually")
        val revised = first.upsertMessage(target, edited)
        assertNull(lease.write(revised, delta.copy(parts = UIMessage.assistant("Late provider delta").parts)))
        assertEquals(edited.id, revised.currentMessages.last().id)
    }

    @Test fun realtimeReplyStaysBeforeNewInputAndRejectsChangedPrefix() {
        val user = UIMessage.user("First")
        val initial = chat(user)
        val node = Uuid.random()
        val anchor = initial.messageNodes.last().id
        val lease = GenerationReplyLease(initial, node, initial.currentMessages, null, duplex = true, anchorNodeId = anchor)
        val queued = UIMessage.user("Next while generating")
        val live = initial.copy(messageNodes = initial.messageNodes + MessageNode.of(queued))
        val reply = UIMessage.assistant("Done")
        val updated = requireNotNull(lease.write(live, reply))
        assertEquals(listOf(user.id, reply.id, queued.id), updated.currentMessages.map { it.id })
        val edited = updated.copy(messageNodes = updated.messageNodes.mapIndexed { i, n ->
            if (i == 0) n.copy(messages = listOf(user.copy(parts = UIMessage.user("Changed").parts))) else n
        })
        assertNull(lease.write(edited, reply.copy(parts = UIMessage.assistant("Late").parts)))
    }

    @Test fun newOrdinaryReplyCannotJumpAfterUserOrRecreateDeletedNode() {
        val user = UIMessage.user("First")
        val initial = chat(user)
        val node = Uuid.random()
        val lease = GenerationReplyLease(initial, node, initial.currentMessages, null)
        val queued = initial.copy(messageNodes = initial.messageNodes + MessageNode.of(UIMessage.user("Later")))
        assertNull(lease.write(queued, UIMessage.assistant("Late")))
        val written = requireNotNull(lease.write(initial, UIMessage.assistant("First reply")))
        val deleted = written.copy(messageNodes = written.messageNodes.dropLast(1))
        assertNull(lease.write(deleted, UIMessage.assistant("Late reply")))
    }

    @Test fun sequenceChecksEarlierEditsEvenIfLastBubbleIdMatches() {
        val user = UIMessage.user("First")
        val bubble = UIMessage.assistant("First answer")
        val before = listOf(user, bubble)
        assertTrue(sameSelectedReplyHistory(before, before))
        assertFalse(sameSelectedReplyHistory(before, listOf(user.copy(parts = UIMessage.user("Edit").parts), bubble)))
    }

    @Test fun deliberateSilentResumeCannotDeleteExistingToolBearingReply() {
        val user = UIMessage.user("First")
        val existing = UIMessage.assistant("Preserved previous reply")
        val initial = chat(user, existing)
        val node = initial.messageNodes.last().id
        val lease = GenerationReplyLease(initial, node, initial.currentMessages, existing.id, duplex = true,
            anchorNodeId = initial.messageNodes.first().id)
        assertEquals(initial, lease.removePreview(initial, existing.id))
    }
}
