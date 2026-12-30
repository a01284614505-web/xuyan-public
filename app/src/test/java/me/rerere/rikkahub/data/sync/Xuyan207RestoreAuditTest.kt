package me.rerere.rikkahub.data.sync

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.sync.importer.DeepSeekImporter
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Xuyan207RestoreAuditTest {
    @get:Rule val temp = TemporaryFolder()
    private val assistant = Uuid.random()

    private fun session(id: String, body: String, attachment: String = "") = """
        {"id":"$id","current_message_id":1,"messages":[
          {"id":1,"role":"USER","fragments":[{"type":"REQUEST","content":"$body"}$attachment]}
        ]}
    """.trimIndent()

    private fun archive(vararg sessions: String, binary: ByteArray? = null): File {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(path: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("manifest.json", """{"export_format_version":3}""".toByteArray())
            sessions.forEachIndexed { index, json -> entry("chat_sessions/$index.json", json.toByteArray()) }
            if (binary != null) entry("chat_sessions/s_files/note.txt", binary)
        }
        return file
    }

    @Test fun conflictingSessionIdsMustNotProduceTwoWritesForOneConversation() = runTest {
        val bad = archive(session("same", "first"), session("same", "second"))
        val writes = mutableListOf<Conversation>()
        val result = runCatching { DeepSeekImporter.importStreaming(bad, assistant) { writes += it } }
        assertTrue("duplicate write IDs ${writes.map { it.id }}", writes.size <= 1)
        assertTrue("conflict needs feedback", result.isFailure ||
            result.getOrThrow().skippedExistingConversations == 1)
        writes.clear()
        val fixed = archive(session("same", "first"), session("different", "second"))
        DeepSeekImporter.importStreaming(fixed, assistant) { writes += it }
        assertEquals(2, writes.map { it.id }.distinct().size)
        assertEquals(listOf("first", "second"), writes.map { it.currentMessages.single().toText() })
    }

    @Test fun interruptedImportRetrySkipsCommittedChatBeforeSavingItsFiles() = runTest {
        val attachment = """,{"type":"FILE","files":[{"file_name":"note.txt","export_path":"chat_sessions/s_files/note.txt"}]}"""
        val file = archive(session("a", "first", attachment), session("b", "second"), binary = "合成".toByteArray())
        val committed = linkedMapOf<Uuid, Conversation>()
        val saves = mutableListOf<String>()
        val attempts = mutableListOf<Uuid>()
        suspend fun submit(interrupt: Boolean) = DeepSeekImporter.importStreaming(file, assistant,
            shouldImportConversation = { it !in committed },
            saveAttachment = {
                assertArrayEquals("合成".toByteArray(), it.bytes)
                saves += it.fileName
                "file:///synthetic/note.txt"
            }) { chat ->
            attempts += chat.id
            if (interrupt && committed.isNotEmpty()) throw IOException("interrupted")
            committed[chat.id] = chat
        }
        assertTrue(runCatching { submit(true) }.exceptionOrNull() is IOException)
        assertEquals(1, committed.size)
        val retry = submit(false)
        assertEquals(1, retry.skippedExistingConversations)
        assertEquals(1, retry.importedConversations)
        assertEquals(2, submit(false).skippedExistingConversations)
        assertEquals(listOf("note.txt"), saves)
        assertEquals(listOf(committed.keys.first(), committed.keys.last(), committed.keys.last()), attempts)
        val doc = committed.values.first().currentMessages.single().parts.filterIsInstance<UIMessagePart.Document>().single()
        assertEquals("text/plain", doc.mime)
        assertEquals("second", committed.values.last().currentMessages.single().toText())
    }

    @Test fun textFileWithStaleImageFlagMustNotBecomeVisionInput() = runTest {
        val fragment = """,{"type":"FILE","files":[{"file_name":"note.txt","is_image":true,"export_path":"chat_sessions/s_files/note.txt"}]}"""
        val file = archive(session("s", "describe", fragment), binary = "plain text".toByteArray())
        val received = mutableListOf<Conversation>()
        DeepSeekImporter.importStreaming(file, assistant, saveAttachment = { "file:///synthetic/note.txt" }) {
            received += it
        }
        val parts = received.single().currentMessages.single().parts
        assertTrue(parts.contains(UIMessagePart.Text("describe")))
        assertFalse(parts.any { it is UIMessagePart.Image })
        assertTrue(parts.any { it is UIMessagePart.Document || it is UIMessagePart.Text && it.text != "describe" })
    }

    // Bypass the Exception rollback handler to leave exactly the on-disk state of an abrupt exit.
    private class ProcessExit : Error()

    @Test fun interruptedInstallThenFailedSettingsRetryRestoresOriginalAndAllowsFreshPublish() = runTest {
        val db = temp.newFile("rikka_hub").apply { writeText("old") }
        val wal = temp.newFile("rikka_hub-wal").apply { writeText("wal") }
        val files = temp.newFolder("files")
        val live = File(files, "upload/a").apply { parentFile!!.mkdirs(); writeText("old file") }
        val extra = File(files, "upload/b")
        fun restart() = PendingRestore(File(temp.root, "restore"), db, files)
        fun publish(value: String) {
            val restore = restart()
            val stage = restore.createStagingDirectory()
            for (path in listOf("payload/database/rikka_hub", "payload/files/upload/a",
                "payload/files/upload/b", "settings.json")) {
                val target = File(stage, path)
                target.parentFile!!.mkdirs()
                target.writeText(value)
            }
            restore.publish(stage)
        }
        publish("partial")
        val exit = runCatching { restart().apply { throw ProcessExit() } }.exceptionOrNull()
        assertTrue(exit is ProcessExit)
        assertEquals("partial", extra.readText())
        assertFalse(wal.exists())
        val failure = runCatching {
            restart().apply {
                assertEquals("partial", it)
                throw IOException("settings unavailable")
            }
        }.exceptionOrNull()
        assertTrue(failure is RestoreFailedException)
        assertEquals("old", db.readText())
        assertEquals("wal", wal.readText())
        assertEquals("old file", live.readText())
        assertFalse(extra.exists())
        assertFalse(restart().apply { error("failed restore replayed") })
        publish("complete")
        val applied = mutableListOf<String>()
        assertTrue(restart().apply { applied += it })
        assertFalse(restart().apply { applied += it })
        assertEquals(listOf("complete"), applied)
        assertEquals(listOf("complete", "complete", "complete"), listOf(db, live, extra).map { it.readText() })
        assertFalse(wal.exists())
    }
}
