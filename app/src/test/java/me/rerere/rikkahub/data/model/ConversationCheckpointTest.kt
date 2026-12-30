package me.rerere.rikkahub.data.model

import me.rerere.ai.ui.UIMessage
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.limitContext
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.assembleRpRequest
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.uuid.Uuid

class ConversationCheckpointTest {
    @Test
    fun `context checkpoint is inserted after the anchor node without touching other nodes`() {
        val nodes = List(4) { UIMessage.user("message $it").toMessageNode() }
        val source = Conversation(assistantId = Uuid.random(), messageNodes = nodes)

        val result = source.insertContextCheckpoint(afterNodeId = nodes[1].id, summary = "summary")!!

        assertEquals(nodes.subList(0, 2), result.messageNodes.subList(0, 2))
        assertEquals(nodes.subList(2, 4), result.messageNodes.subList(3, 5))
        val checkpoint = result.messageNodes[2].currentMessage
        assertTrue(checkpoint.isContextCheckpoint)
        assertEquals("summary", checkpoint.toText())
        // 只有检查点之后的消息会继续发送给模型
        assertEquals(result.currentMessages.subList(2, 5), result.currentMessages.limitContext(0))
    }

    @Test
    fun `context checkpoint is not inserted when the anchor node is gone`() {
        val source = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(UIMessage.user("message").toMessageNode()),
        )

        assertNull(source.insertContextCheckpoint(afterNodeId = Uuid.random(), summary = "summary"))
    }

    @Test
    fun `changing an older selected RP branch retains old summary but excludes it from the assembled request`() = runBlocking {
        val secret = UIMessage.assistant("A_SECRET")
        val alternate = UIMessage.assistant("B_SAFE")
        val branch = MessageNode(messages = listOf(secret, alternate))
        val before = UIMessage.user("before").toMessageNode()
        val after = UIMessage.user("after").toMessageNode()
        val config = ConversationConfig(rp = RpConfig(enabled = true))
        val source = Conversation(assistantId = Uuid.random(), messageNodes = listOf(before, branch, after), config = config)
        val compressed = source.insertContextCheckpoint(branch.id, "SUMMARY_A_SECRET")!!
        val switched = compressed.selectBranch(branch.id, 1)
        val stale = switched.currentMessages.single { it.isContextCheckpoint }
        assertTrue(stale.contextCheckpointStale)
        assertEquals("SUMMARY_A_SECRET", stale.toText())
        assertEquals(listOf(secret.id, alternate.id), switched.messageNodes[1].messages.map { it.id })
        val restored = JsonInstant.decodeFromString<Conversation>(JsonInstant.encodeToString(switched))
        assertTrue(restored.currentMessages.single { it.isContextCheckpoint }.contextCheckpointStale)
        val outbound = restored.currentMessages.limitContext(0)
        assertEquals(listOf("before", "B_SAFE", "after"), outbound.map { it.toText() })
        val assembled = assembleRpRequest(config.rp, outbound).messages.joinToString("\n") { it.toText() }
        assertFalse(assembled.contains("A_SECRET"))
        assertTrue(assembled.contains("B_SAFE"))
        // Returning to A does not silently revalidate the previous summary; recompress explicitly.
        assertTrue(restored.selectBranch(branch.id, 0).currentMessages.single { it.isContextCheckpoint }.contextCheckpointStale)
    }

    @Test
    fun `deleting inactive alternatives does not invalidate summary but editing or deleting active history does`() {
        val a = UIMessage.assistant("A")
        val b = UIMessage.assistant("B")
        val node = MessageNode(messages = listOf(a, b))
        val source = Conversation(assistantId = Uuid.random(), messageNodes = listOf(node),
            config = ConversationConfig(rp = RpConfig(enabled = true)))
        val compressed = source.insertContextCheckpoint(node.id, "summary")!!
        val unselected = compressed.deleteMessage(b.id)!!
        assertFalse(unselected.currentMessages.last().contextCheckpointStale)
        val edited = compressed.editMessage(a.id, listOf(UIMessagePart.Text("C")))
        assertTrue(edited.currentMessages.last().contextCheckpointStale)
        val deleted = compressed.deleteMessage(a.id)!!
        assertTrue(deleted.currentMessages.last().contextCheckpointStale)
        val ordinary = compressed.copy(config = ConversationConfig()).selectBranch(node.id, 1)
        assertFalse(ordinary.currentMessages.last().contextCheckpointStale)
    }

    @Test
    fun `stale summary falls back to the last valid checkpoint and a fresh summary supersedes it`() {
        val nodes = List(3) { UIMessage.user("floor $it").toMessageNode() }
        val first = Conversation(assistantId = Uuid.random(), messageNodes = nodes,
            config = ConversationConfig(rp = RpConfig(enabled = true)))
            .insertContextCheckpoint(nodes[0].id, "summary zero")!!
        val second = first.insertContextCheckpoint(nodes[1].id, "summary one")!!
        val changed = second.editMessage(nodes[1].currentMessage.id, listOf(UIMessagePart.Text("changed")))
        assertEquals(listOf("summary zero", "changed", "floor 2"), changed.currentMessages.limitContext(0).map { it.toText() })
        val recompressed = changed.insertContextCheckpoint(nodes[2].id, "latest summary")!!
        assertEquals(listOf("latest summary"), recompressed.currentMessages.limitContext(0).map { it.toText() })
        assertEquals(3, recompressed.currentMessages.count { it.isContextCheckpoint })
    }

}
