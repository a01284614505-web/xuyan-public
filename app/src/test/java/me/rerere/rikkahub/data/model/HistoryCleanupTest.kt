package me.rerere.rikkahub.data.model

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

@Suppress("DEPRECATION")
class HistoryCleanupTest {
    private fun done(name: String) = UIMessagePart.Tool(
        toolCallId = Uuid.random().toString(), toolName = name,
        input = "{}", output = listOf(UIMessagePart.Text("private result"))
    )
    private fun history(vararg nodes: MessageNode) =
        Conversation.ofId(Uuid.random(), messages = nodes.toList())

    @Test
    fun `search cleanup preserves versions notes citations and non search tools`() {
        val local = done("search_web")
        val scrape = done("scrape_web")
        val mcp = done("mcp_search_documents")
        val citation = UIMessageAnnotation.UrlCitation("reference", "https://example.com")
        val server = UIMessagePart.ServerTool("server", "web_search_call", status = ServerToolStatus.COMPLETED)
        val unfinished = UIMessagePart.ServerTool("pending", "web_fetch", status = ServerToolStatus.IN_PROGRESS)
        val user = UIMessage.user("手写搜索结果不删除")
        val selected = UIMessage.assistant("保留正文").copy(
            annotations = listOf(citation),
            parts = listOf(local, mcp, server, unfinished, UIMessagePart.Text("保留正文"), UIMessagePart.Search),
        )
        val alternate = UIMessage.assistant("IF").copy(parts = listOf(scrape, UIMessagePart.Text("IF")))
        val node = MessageNode(messages = listOf(alternate, selected), selectIndex = 1, isFavorite = true)
        val source = history(user.toMessageNode(), node)
        val result = source.cleanHistory(HistoryCleanupKind.SEARCH)
        assertEquals(4, result.removedParts)
        val saved = result.conversation.messageNodes[1]
        assertEquals(node.id, saved.id)
        assertTrue(saved.isFavorite)
        assertEquals(1, saved.selectIndex)
        assertEquals(node.messages.map { it.id }, saved.messages.map { it.id })
        assertEquals(listOf(mcp, unfinished, UIMessagePart.Text("保留正文")), saved.currentMessage.parts)
        assertEquals(listOf(citation), saved.currentMessage.annotations)
        assertEquals(user, result.conversation.currentMessages[0])
        assertEquals("IF", saved.messages[0].toText())
        assertEquals(0, result.conversation.cleanHistory(HistoryCleanupKind.SEARCH).removedParts)
    }

    @Test
    fun `tool cleanup preserves unfinished calls and stable empty envelope IDs`() {
        val pending = UIMessagePart.Tool("pending", "shell", "{}", approvalState = ToolApprovalState.Pending)
        val completed = done("mcp_lookup")
        val server = UIMessagePart.ServerTool("finished", "code_interpreter", status = ServerToolStatus.FAILED)
        val shellOnly = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(completed))
        val reply = UIMessage.assistant("text").copy(parts = listOf(pending, server, UIMessagePart.Text("text")))
        val source = history(shellOnly.toMessageNode(), reply.toMessageNode())
        val result = source.cleanHistory(HistoryCleanupKind.TOOLS)
        assertEquals(2, result.removedParts)
        assertEquals(shellOnly.id, result.conversation.currentMessages[0].id)
        assertFalse(result.conversation.currentMessages[0].isValidToUpload())
        assertEquals(listOf(pending, UIMessagePart.Text("text")), result.conversation.currentMessages[1].parts)
        assertEquals(source.messageNodes.map { it.id }, result.conversation.messageNodes.map { it.id })
    }

    @Test
    fun `legacy pair is removed together only within its turn`() {
        val call = UIMessagePart.ToolCall("id", "search_web", "{}")
        val result = UIMessagePart.ToolResult("id", "", JsonPrimitive("lookup"), JsonObject(emptyMap()))
        val unmatched = UIMessagePart.ToolCall("id2", "search_web", "{}")
        val assistant = UIMessage.assistant("a").copy(parts = listOf(call, unmatched))
        val envelope = UIMessage(role = MessageRole.TOOL, parts = listOf(result))
        val otherTurn = UIMessage(role = MessageRole.TOOL,
            parts = listOf(UIMessagePart.ToolResult("id2", "search_web", JsonPrimitive("other"), JsonObject(emptyMap()))))
        val source = history(assistant.toMessageNode(), envelope.toMessageNode(), UIMessage.user("next").toMessageNode(), otherTurn.toMessageNode())
        val clean = source.cleanHistory(HistoryCleanupKind.SEARCH)
        assertEquals(2, clean.removedParts)
        assertEquals(listOf(unmatched), clean.conversation.currentMessages[0].parts)
        assertTrue(clean.conversation.currentMessages[1].parts.isEmpty())
        assertEquals(otherTurn, clean.conversation.currentMessages.last())
    }

    @Test
    fun `user and system bodies are never rewritten`() {
        val tool = done("search_web")
        val user = UIMessage.user("who?").copy(parts = listOf(UIMessagePart.Text("who?"), tool))
        val system = UIMessage.system("test").copy(parts = listOf(tool))
        val source = history(user.toMessageNode(), system.toMessageNode())
        assertSame(source, source.cleanHistory(HistoryCleanupKind.TOOLS).conversation)
    }
}
