package me.rerere.rikkahub.data.repository

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.NodeFavoriteTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.uuid.Uuid

class NodeFavoriteAdapterTest {
    @Test
    fun `favorite pins original selected reply and preserves its text`() {
        val first = UIMessage.assistant("另一版")
        val exact = "  原话\n\n```kt\nval x = 1\n```  "
        val chosen = UIMessage.assistant(exact)
        val node = MessageNode(messages = listOf(first, chosen), selectIndex = 1)
        val target = NodeFavoriteTarget(Uuid.random(), "原会话", node.id, node)

        val favorite = NodeFavoriteAdapter.buildFavoriteEntity(target, existing = null, now = 12)
        val ref = NodeFavoriteAdapter.decodeRef(favorite)
        val snapshot = NodeFavoriteAdapter.decodeSnapshot(favorite)
        assertEquals(chosen.id, ref?.messageId)
        assertEquals(chosen.id, snapshot?.messageId)
        assertEquals(listOf(exact), snapshot?.textParts)
        assertEquals(chosen.createdAt.toString(), snapshot?.createdAt)
        assertEquals("ASSISTANT", snapshot?.role)

        val switched = target.copy(node = node.copy(selectIndex = 0))
        assertEquals(favorite, NodeFavoriteAdapter.buildFavoriteEntity(switched, favorite, now = 13))
    }

    @Test
    fun `legacy favorite remains a valid node link`() {
        val node = MessageNode(messages = listOf(UIMessage.user("旧收藏")))
        val target = NodeFavoriteTarget(Uuid.random(), "旧会话", node.id, node)
        val favorite = NodeFavoriteAdapter.buildFavoriteEntity(target, existing = null, now = 12)
        val legacy = favorite.copy(
            refJson = """{"conversationId":"${target.conversationId}","nodeId":"${node.id}"}""",
            snapshotJson = "",
        )

        assertEquals(node.id, NodeFavoriteAdapter.decodeRef(legacy)?.nodeId)
        assertNull(NodeFavoriteAdapter.decodeRef(legacy)?.messageId)
        assertNull(NodeFavoriteAdapter.decodeSnapshot(legacy))
    }
}
