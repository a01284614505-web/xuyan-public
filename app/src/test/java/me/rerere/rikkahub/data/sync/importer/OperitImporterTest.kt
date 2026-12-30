package me.rerere.rikkahub.data.sync.importer

import kotlinx.coroutines.runBlocking
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.uuid.Uuid

class OperitImporterTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `imports Operit conversations and preserves regenerated answer branches`() = runBlocking {
        val file = temporaryFolder.newFile("operit.json")
        file.writeText(
            """
            {
              "archiveType": "operit_chat_archive",
              "formatVersion": 2,
              "exportedAt": 1798000000000,
              "chats": [{
                "id": "source-chat-1",
                "title": "A conversation",
                "createdAt": "2026-12-22T10:00:00",
                "updatedAt": "2026-12-22T10:05:00",
                "characterCardName": "Lin An",
                "pinned": true,
                "messages": [
                  {
                    "baseMessage": {
                      "sender": "user",
                      "content": "Hello",
                      "timestamp": 1797933600000
                    },
                    "variants": []
                  },
                  {
                    "baseMessage": {
                      "sender": "ai",
                      "content": "Original answer",
                      "timestamp": 1797933660000,
                      "roleName": "Lin An",
                      "selectedVariantIndex": 2,
                      "variantCount": 3,
                      "provider": "Anthropic",
                      "modelName": "Claude",
                      "inputTokens": 120,
                      "outputTokens": 40
                    },
                    "variants": [
                      {
                        "variantIndex": 1,
                        "content": "Alternative one",
                        "roleName": "Lin An",
                        "provider": "Anthropic",
                        "modelName": "Claude"
                      },
                      {
                        "variantIndex": 2,
                        "content": "Selected answer",
                        "roleName": "Lin An",
                        "provider": "Anthropic",
                        "modelName": "Claude"
                      }
                    ]
                  }
                ]
              }]
            }
            """.trimIndent()
        )

        val assistantId = Uuid.random()
        val conversations = mutableListOf<me.rerere.rikkahub.data.model.Conversation>()
        val result = OperitImporter.importFile(
            file = file,
            assistantId = assistantId,
            onConversation = { conversations += it; true },
        )

        assertEquals(1, result.importedConversations)
        assertEquals(0, result.skippedExistingConversations)
        assertEquals(0, result.skippedEmptyConversations)
        val conversation = conversations.single()
        assertEquals(assistantId, conversation.assistantId)
        assertEquals("A conversation", conversation.title)
        assertTrue(conversation.isPinned)
        assertTrue(conversation.isolatedStory)
        assertEquals(2, conversation.messageNodes.size)
        assertEquals(MessageRole.USER, conversation.messageNodes[0].role)
        assertEquals("Hello", conversation.messageNodes[0].currentMessage.toText())

        val answerNode = conversation.messageNodes[1]
        assertEquals(3, answerNode.messages.size)
        assertEquals(2, answerNode.selectIndex)
        assertEquals("Selected answer", answerNode.currentMessage.toText())
        assertEquals("Alternative one", answerNode.messages[1].toText())
        assertEquals("Original answer", answerNode.messages[0].toText())
        assertEquals(answerNode.messages[0].createdAt, answerNode.messages[2].createdAt)
        val metadata = (answerNode.currentMessage.parts.single() as UIMessagePart.Text).metadata!!
        assertEquals("Operit", metadata["source"]?.toString()?.trim('"'))
        assertEquals("Anthropic", metadata["operitProvider"]?.toString()?.trim('"'))
        assertEquals("Claude", metadata["operitModelName"]?.toString()?.trim('"'))
    }

    @Test
    fun `skips existing conversations deterministically`() = runBlocking {
        val file = temporaryFolder.newFile("operit.json")
        file.writeText(
            """
            {"archiveType":"operit_chat_archive","formatVersion":2,"chats":[{
              "id":"same-id","title":"One","messages":[{
                "baseMessage":{"sender":"user","content":"Hi","timestamp":1000},
                "variants":[]
              }]
            }]}
            """.trimIndent()
        )

        var saved = false
        val result = OperitImporter.importFile(
            file = file,
            assistantId = Uuid.random(),
            shouldImportConversation = { false },
            onConversation = { saved = true; true },
        )
        assertEquals(0, result.importedConversations)
        assertEquals(1, result.skippedExistingConversations)
        assertFalse(saved)
    }

    @Test
    fun `rejects non Operit JSON archives`() {
        val file = temporaryFolder.newFile("wrong.json")
        file.writeText("""{"archiveType":"other","formatVersion":1,"chats":[]}""")
        try {
            runBlocking {
                OperitImporter.importFile(file, Uuid.random(), onConversation = { true })
            }
            throw AssertionError("Expected unsupported archive to be rejected")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("not an Operit"))
        }
    }

    @Test
    fun `mixed and misplaced JSON fail before storage callback and permit valid retry`() = runBlocking {
        val file = temporaryFolder.newFile("mixed.json")
        val valid = """{"archiveType":"operit_chat_archive","formatVersion":2,"chats":[{"id":"one","messages":[{"baseMessage":{"sender":"user","content":"hi","timestamp":1000}}]}]}"""
        val wrong = listOf(
            """{"name":"card","description":"CARD"}""",
            """{"name":"preset","prompts":[{"identifier":"P"}]}""",
            """{"display_name":"plugin","js":"index.js"}""",
            valid.dropLast(1) + ""","name":"card","description":"CARD","prompts":[{"identifier":"P"}],"display_name":"plugin","js":"index.js"}""",
        )
        var checked = 0
        var saved = 0
        val assistant = Uuid.random()
        suspend fun load() = OperitImporter.importFile(file, assistant,
            shouldImportConversation = { checked++; true }, onConversation = { saved++; true })
        wrong.forEach {
            file.writeText(it)
            assertTrue(runCatching { load() }.isFailure)
            assertEquals(0, checked)
            assertEquals(0, saved)
        }
        file.writeText(valid)
        assertEquals(1, load().importedConversations)
        assertEquals(1, checked)
        assertEquals(1, saved)
    }

    @Test
    fun `native hidden placeholder and summary are never promoted to model roles`() = runBlocking {
        val file = temporaryFolder.newFile("hidden.json")
        file.writeText("""{"archiveType":"operit_chat_archive","formatVersion":2,"chats":[{"id":"hidden","messages":[
          {"baseMessage":{"sender":"user","content":"hello","timestamp":1000}},
          {"baseMessage":{"sender":"user","displayMode":"HIDDEN_PLACEHOLDER","content":"private placeholder","timestamp":1001}},
          {"baseMessage":{"sender":"summary","content":"summary","timestamp":1002}},
          {"baseMessage":{"sender":"system","content":"system config","timestamp":1003}},
          {"baseMessage":{"sender":"ai","content":"reply","timestamp":1004,"selectedVariantIndex":0}}
        ]}]}""")
        val conversations = mutableListOf<me.rerere.rikkahub.data.model.Conversation>()
        val r = OperitImporter.importFile(file, Uuid.random(), onConversation = { conversations += it; true })
        assertEquals(3, r.skippedMessages)
        assertEquals(listOf("hello", "reply"), conversations.single().messageNodes.map { it.currentMessage.toText() })
        assertFalse(conversations.single().isolatedStory)
    }

    @Test
    fun `illegal selected version rejects entire new archive before any writes`() {
        val file = temporaryFolder.newFile("invalid-variant.json")
        file.writeText("""{"archiveType":"operit_chat_archive","formatVersion":2,"chats":[
          {"id":"valid","messages":[{"baseMessage":{"sender":"user","content":"good","timestamp":1000}}]},
          {"id":"bad","messages":[{"baseMessage":{"sender":"ai","content":"base","timestamp":1001,"selectedVariantIndex":3},"variants":[{"variantIndex":2,"content":"other"}]}]}
        ]}""")
        var written = 0
        try {
            runBlocking { OperitImporter.importFile(file, Uuid.random(), onConversation = { written++; true }) }
            throw AssertionError("Expected invalid version")
        } catch (_: IllegalArgumentException) {}
        assertEquals(0, written)
    }

    @Test
    fun `duplicate archive chat ids and duplicate variant indices rejected`() {
        val f = temporaryFolder.newFile("duplicates.json")
        val payloads = listOf(
            """[{"id":"dup","messages":[]},{"id":"dup","messages":[]}]""",
            """[{"id":"foo","messages":[{"baseMessage":{"sender":"ai","content":"base","timestamp":1000},"variants":[{"variantIndex":1,"content":"one"},{"variantIndex":1,"content":"two"}]}]}]"""
        )
        payloads.forEach { chats ->
            f.writeText("""{"archiveType":"operit_chat_archive","formatVersion":2,"chats":$chats}""")
            var written = 0
            try {
                runBlocking { OperitImporter.importFile(f, Uuid.random(), onConversation = { written++; true }) }
                throw AssertionError("Expected duplicate rejection")
            } catch (_: IllegalArgumentException) {}
            assertEquals(0, written)
        }
    }

    @Test
    fun `atomic callback may skip a concurrent insertion without overwriting`() = runBlocking {
        val f = temporaryFolder.newFile("race.json")
        f.writeText("""{"archiveType":"operit_chat_archive","formatVersion":2,"chats":[{"id":"race","messages":[{"baseMessage":{"sender":"user","content":"hi","timestamp":1000}}]}]}""")
        val r = OperitImporter.importFile(f, Uuid.random(), onConversation = { false })
        assertEquals(0, r.importedConversations)
        assertEquals(1, r.skippedExistingConversations)
    }

    @Test
    fun `cache copy enforces limit before writing excess bytes`() {
        val input = object : java.io.InputStream() {
            var bytes = 0L
            override fun read(): Int = if (bytes++ <= OperitImporter.MAX_ARCHIVE_BYTES) 0 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (bytes > OperitImporter.MAX_ARCHIVE_BYTES) return -1
                val n = minOf(len.toLong(), OperitImporter.MAX_ARCHIVE_BYTES + 1L - bytes).toInt()
                bytes += n
                return n
            }
        }
        var copied = 0L
        val output = object : java.io.OutputStream() {
            override fun write(b: Int) { copied++ }
            override fun write(b: ByteArray, off: Int, len: Int) { copied += len }
        }
        try {
            runBlocking { OperitImporter.copyArchive(input, output) }
            throw AssertionError("Expected file size rejection")
        } catch (_: IllegalArgumentException) {}
        assertEquals(OperitImporter.MAX_ARCHIVE_BYTES, copied)
    }
}
