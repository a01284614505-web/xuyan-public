package me.rerere.rikkahub.data.sync.importer

import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.uuid.Uuid

class ChatboxImporterTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `imports backup v2 providers resources and message forks`() = runBlocking {
        val backup = temporaryFolder.newFile("chatbox.zip")
        val imageBytes = byteArrayOf(1, 2, 3, 4)
        ZipOutputStream(backup.outputStream()).use { zip ->
            zip.writeEntry(
                "manifest.json",
                """
                {
                  "format": "chatbox-backup",
                  "formatVersion": 2,
                  "data": {"settings": {"path": "settings.json"}},
                  "sessions": [{
                    "id": "test-session",
                    "path": "sessions/test-session/session.json",
                    "meta": {"name": "Manifest title", "createdAt": 1000, "starred": true}
                  }],
                  "resources": [{
                    "id": "resource-1",
                    "path": "sessions/test-session/resources/resource-1.png",
                    "mimeType": "image/png",
                    "kind": "image",
                    "originalStorageKeys": ["picture:test"]
                  }]
                }
                """.trimIndent().encodeToByteArray(),
            )
            zip.writeEntry(
                "settings.json",
                """
                {
                  "providers": {
                    "deepseek": {
                      "apiKey": "test-key",
                      "models": [{
                        "modelId": "deepseek-test",
                        "nickname": "DeepSeek Test",
                        "capabilities": ["vision", "tool_use", "reasoning"]
                      }]
                    }
                  }
                }
                """.trimIndent().encodeToByteArray(),
            )
            zip.writeEntry(
                "sessions/test-session/session.json",
                """
                {
                  "id": "test-session",
                  "name": "Session name",
                  "threadName": "Thread title",
                  "settings": {"provider": "deepseek", "modelId": "deepseek-test"},
                  "messages": [
                    {"id": "system", "role": "system", "contentParts": [{"type": "text", "text": "Be helpful"}]},
                    {"id": "user", "role": "user", "timestamp": 2000, "contentParts": [
                      {"type": "text", "text": "Describe this"},
                      {"type": "image", "storageKey": "picture:test"}
                    ]},
                    {"id": "current", "role": "assistant", "timestamp": 3000, "aiProvider": "deepseek", "contentParts": [
                      {"type": "text", "text": "Current answer"}
                    ]}
                  ],
                  "messageForksHash": {
                    "user": {
                      "position": 1,
                      "lists": [
                        {"id": "old-fork", "messages": [{"id": "alternative", "role": "assistant", "timestamp": 2500, "contentParts": [{"type": "text", "text": "Alternative answer"}]}]},
                        {"id": "current-fork", "messages": []}
                      ]
                    }
                  }
                }
                """.trimIndent().encodeToByteArray(),
            )
            zip.writeEntry("sessions/test-session/resources/resource-1.png", imageBytes)
        }

        var importedConversation: Conversation? = null
        var savedImage: ChatboxImageResource? = null
        val result = ChatboxImporter.importStreaming(
            file = backup,
            assistantId = Uuid.random(),
            providers = emptyList(),
            saveImage = { resource ->
                savedImage = resource
                "file:///imported/resource-1.png"
            },
            onConversation = { importedConversation = it },
        )

        assertEquals(1, result.providers.size)
        assertEquals(1, result.parsedConversations)
        assertEquals(1, result.importedImageParts)
        assertEquals(0, result.skippedImageParts)
        assertArrayEquals(imageBytes, savedImage?.bytes)

        val conversation = assertNotNull(importedConversation).let { importedConversation!! }
        assertEquals("Thread title", conversation.title)
        assertEquals("Be helpful", conversation.customSystemPrompt)
        assertTrue(conversation.isPinned)
        assertEquals(2, conversation.messageNodes.size)
        assertTrue(conversation.messageNodes[0].messages.single().parts[1] is UIMessagePart.Image)

        val assistantNode = conversation.messageNodes[1]
        assertEquals(2, assistantNode.messages.size)
        assertEquals(1, assistantNode.selectIndex)
        assertEquals("Alternative answer", (assistantNode.messages[0].parts.single() as UIMessagePart.Text).text)
        assertEquals("Current answer", (assistantNode.currentMessage.parts.single() as UIMessagePart.Text).text)
        assertNotNull(assistantNode.currentMessage.modelId)

        // Retry after the local user edited the existing provider.
        val existing = result.providers.single() as me.rerere.ai.provider.ProviderSetting.OpenAI
        val edited = existing.copy(apiKey = "different-synthetic-key")
        val retry = runCatching {
            ChatboxImporter.importStreaming(backup, conversation.assistantId, listOf(edited),
                saveImage = { error("Must reject before saving files") },
                onConversation = { error("Must reject before writing history") })
        }
        assertTrue(retry.exceptionOrNull() is IllegalArgumentException)
        assertTrue(result.providers.newProvidersFor(listOf(existing)).isEmpty())
    }

    @Test
    fun duplicateMessageIdsRejectTheSessionBeforeInsertion() = runBlocking {
        val backup = temporaryFolder.newFile("duplicate.zip")
        ZipOutputStream(backup.outputStream()).use { zip ->
            zip.writeEntry("manifest.json", """
                {"format":"chatbox-backup","formatVersion":2,"sessions":[{"id":"s","path":"s.json"}]}
            """.trimIndent().encodeToByteArray())
            zip.writeEntry("s.json", """
                {"id":"s","messages":[{"id":"x","role":"user","content":"first"},
                    {"id":"x","role":"assistant","content":"second"}]}
            """.trimIndent().encodeToByteArray())
        }
        val result = runCatching {
            ChatboxImporter.importStreaming(backup, Uuid.random(), emptyList(), onConversation = { error("Unexpected insertion") })
        }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun importedHistoryCannotReadLocalUrisOrRunUnfinishedCalls() = runBlocking {
        val backup = temporaryFolder.newFile("foreign.zip")
        ZipOutputStream(backup.outputStream()).use { zip ->
            zip.writeEntry("manifest.json", """
                {"format":"chatbox-backup","formatVersion":2,"sessions":[{"id":"s","path":"s.json"}]}
            """.trimIndent().encodeToByteArray())
            zip.writeEntry("s.json", """
                {"id":"s","messages":[
                    {"id":"u","role":"user","contentParts":[
                        {"type":"text","text":"keep"},
                        {"type":"image","url":"file:///synthetic/private.png"},
                        {"type":"image","url":"content://synthetic/secret"}]},
                    {"id":"a","role":"assistant","contentParts":[
                        {"type":"tool-call","toolCallId":"write","toolName":"write","args":{}}]}
                ]}
            """.trimIndent().encodeToByteArray())
        }
        val saved = mutableListOf<Conversation>()
        val result = ChatboxImporter.importStreaming(backup, Uuid.random(), emptyList(), onConversation = { saved += it })
        assertEquals(2, result.skippedImageParts)
        val messages = saved.single().currentMessages
        assertEquals("keep", (messages.first().parts.single() as UIMessagePart.Text).text)
        assertTrue(messages.last().getTools().single().isExecuted)
    }

    private fun ZipOutputStream.writeEntry(path: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(path))
        write(bytes)
        closeEntry()
    }
}
