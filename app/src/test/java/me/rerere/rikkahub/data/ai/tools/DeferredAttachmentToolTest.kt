package me.rerere.rikkahub.data.ai.tools

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.DeferredAttachmentContext
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class DeferredAttachmentToolTest {
    @Test fun actualToolReadsExactScopedIdOnlyAndDoesNotReexecuteOtherTools() = runBlocking {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val file = File(root, "upload.txt").apply { writeText("actual local file content") }
            val history = listOf(UIMessage(role = MessageRole.USER, parts =
                listOf(UIMessagePart.Document(file.toURI().toString(), "upload.txt", "text/plain"))))
            val context = DeferredAttachmentContext(root, Uuid.random(), Uuid.random(), true, false)
            val marker = context.project(history, history).single().toText()
            val id = Regex("att_[a-f0-9]{64}").find(marker)!!.value
            val tool = attachmentReader(context)
            assertEquals("read_attachment", tool.name)
            val args = buildJsonObject { put("id", id); put("offset", 7); put("limit", 5) }
            val result = tool.execute(args).single() as UIMessagePart.Text
            assertTrue(result.text.contains("local"))
            val invalid = tool.execute(buildJsonObject { put("id", file.absolutePath) }).single() as UIMessagePart.Text
            assertTrue(invalid.text.contains("error"))
            assertEquals("actual local file content", file.readText())
        } finally { root.deleteRecursively() }
    }
}
