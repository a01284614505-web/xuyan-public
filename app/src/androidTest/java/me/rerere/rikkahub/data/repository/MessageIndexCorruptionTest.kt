package me.rerere.rikkahub.data.repository

import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.AppDatabaseFactory
import me.rerere.rikkahub.data.db.fts.MessageFtsManager
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import kotlin.uuid.Uuid

/** #2479：FTS 索引损坏时不能删掉整个数据库，只重建索引。 */
@RunWith(AndroidJUnit4::class)
class MessageIndexCorruptionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var directory: File
    private lateinit var databaseFile: File
    private lateinit var database: AppDatabase
    private lateinit var repository: ConversationRepository

    @Before
    fun setUp() {
        directory = Files.createTempDirectory(context.cacheDir.toPath(), "fts-corruption-test-").toFile()
        databaseFile = File(directory, "db")
        database = AppDatabaseFactory.create(context, databaseFile.path)
        repository = ConversationRepository(
            conversationDAO = database.conversationDao(),
            messageNodeDAO = database.messageNodeDao(),
            favoriteDAO = database.favoriteDao(),
            database = database,
            filesManager = FilesManager(context, FilesRepository(database.managedFileDao()), AppScope()),
            messageFtsManager = MessageFtsManager(database),
        )
    }

    @After
    fun tearDown() {
        database.close()
        directory.deleteRecursively()
    }

    @Test
    fun corruptIndexKeepsDatabaseAndRebuildsIndex() = runBlocking {
        val conversation = Conversation.ofId(
            Uuid.random(),
            messages = listOf(MessageNode.of(UIMessage.user("hello corruption"))),
        )
        repository.insertConversation(conversation)
        assertEquals(1, repository.searchMessages("hello").size)

        // 删掉 FTS5 的索引段（10 是结构记录，之后是段数据），查询时 FTS5 会报 SQLITE_CORRUPT_VTAB
        database.openHelper.writableDatabase.execSQL("DELETE FROM message_fts_data WHERE id > 10")

        assertEquals(1, repository.searchMessages("hello").size)
        assertTrue("database file must not be deleted", databaseFile.exists())
        assertNotNull(repository.getConversationById(conversation.id))

        // 索引恢复后，保存会话也能正常更新索引
        repository.updateConversation(
            conversation.copy(messageNodes = listOf(MessageNode.of(UIMessage.user("goodbye corruption"))))
        )
        assertEquals(1, repository.searchMessages("goodbye").size)
    }

    @Test
    fun deletionAndConcurrentRecoveryLeaveOnlyLiveRows() = runBlocking {
        val removed = Conversation.ofId(Uuid.random(), messages = listOf(MessageNode.of(UIMessage.user("removed"))))
        val kept = Conversation.ofId(Uuid.random(), messages = listOf(MessageNode.of(UIMessage.user("kept"))))
        repository.insertConversation(removed)
        repository.insertConversation(kept)
        val db = database.openHelper.writableDatabase
        db.execSQL("DELETE FROM message_fts_data WHERE id > 10")
        val searches = List(3) { async { repository.searchMessages("kept").size } }
        val deletion = async { repository.deleteConversation(removed) }
        assertEquals(listOf(1, 1, 1), searches.awaitAll())
        deletion.await()
        for (table in listOf("message_fts", "message_fts_rowid")) {
            db.query("SELECT conversation_id FROM " + table).use {
                assertEquals(1, it.count)
                assertTrue(it.moveToFirst())
                assertEquals(kept.id.toString(), it.getString(0))
            }
        }
    }

    @Test
    fun failedRebuildRollsBackAllRows() = runBlocking {
        for (word in listOf("first", "second")) {
            repository.insertConversation(
                Conversation.ofId(Uuid.random(), messages = listOf(MessageNode.of(UIMessage.user(word))))
            )
        }
        val failure = runCatching { repository.rebuildAllIndexes { _, _ -> error("stop") } }
        assertTrue(failure.exceptionOrNull() is IllegalStateException)
        assertEquals(1, repository.searchMessages("first").size)
        assertEquals(1, repository.searchMessages("second").size)
    }

    @Test
    fun unrelatedIntegrityErrorPreventsReset() = runBlocking {
        val conversation = Conversation.ofId(
            Uuid.random(), messages = listOf(MessageNode.of(UIMessage.user("kept")))
        )
        repository.insertConversation(conversation)
        val db = database.openHelper.writableDatabase
        db.execSQL("CREATE TABLE audit_guard(value INTEGER CHECK(value > 0))")
        db.execSQL("PRAGMA ignore_check_constraints = ON")
        try {
            db.execSQL("INSERT INTO audit_guard VALUES (-1)")
        } finally {
            db.execSQL("PRAGMA ignore_check_constraints = OFF")
        }
        db.execSQL("DELETE FROM message_fts_data WHERE id > 10")
        val failure = runCatching { repository.searchMessages("kept") }
        assertTrue(failure.exceptionOrNull() is SQLiteDatabaseCorruptException)
        db.query("SELECT count(*) FROM message_fts_data WHERE id > 10").use {
            assertTrue(it.moveToFirst())
            assertEquals(0, it.getInt(0))
        }
        assertNotNull(repository.getConversationById(conversation.id))
    }
}
