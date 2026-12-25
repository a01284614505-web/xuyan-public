package me.rerere.rikkahub.data.db.migrations

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.requery.android.database.sqlite.RequerySQLiteOpenHelperFactory
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.AppDatabaseFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * An isolated synthetic database at the exact schema shipped by RP Play 199/200.
 * Verify both fresh open and non-destructive open with the real app factory.
 */
@RunWith(AndroidJUnit4::class)
class CompanionUpgradeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(), AppDatabase::class.java,
        emptyList(), RequerySQLiteOpenHelperFactory()
    )

    @Test fun freshDatabaseOpens() {
        val name = "companion-fresh-test"
        context.deleteDatabase(name)
        try {
            val db = AppDatabaseFactory.create(context, name)
            try {
                val sqlite = db.openHelper.writableDatabase
                assertEquals(35, sqlite.version)
                sqlite.query("SELECT COUNT(*) FROM ConversationEntity").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun schema35PreservesExistingChatAndMemory() = checkUpgrade(35)
    @Test fun schema34MigrationPreservesExistingChatAndMemory() = checkUpgrade(34)

    private fun checkUpgrade(version: Int) {
        val name = "companion-upgrade-" + version + "-test"
        context.deleteDatabase(name)
        try {
            helper.createDatabase(name, version).use {
                it.execSQL("INSERT INTO ConversationEntity (id, assistant_id, title, nodes, create_at, update_at) VALUES ('conv', 'assistant', '原聊天', '[]', 1000, 2000)")
                it.execSQL("INSERT INTO message_node (id, conversation_id, node_index, messages, select_index) VALUES ('node', 'conv', 0, '[]', 0)")
                it.execSQL("INSERT INTO memory_file (assistant_id,path,content,updated_at) VALUES ('assistant','fixture','原记忆',123)")
            }
            val db = AppDatabaseFactory.create(context, name)
            try {
                val sqlite = db.openHelper.writableDatabase
                assertEquals(35, sqlite.version)
                sqlite.query("SELECT title FROM ConversationEntity WHERE id='conv'").use {
                    assertTrue(it.moveToFirst()); assertEquals("原聊天", it.getString(0))
                }
                sqlite.query("SELECT conversation_id, messages, select_index FROM message_node WHERE id='node'").use {
                    assertTrue(it.moveToFirst()); assertEquals("conv", it.getString(0))
                    assertEquals("[]", it.getString(1)); assertEquals(0, it.getInt(2))
                }
                sqlite.query("SELECT content, sources, status, excluded_at FROM memory_file WHERE path='fixture'").use {
                    assertTrue(it.moveToFirst()); assertEquals("原记忆", it.getString(0))
                    assertEquals("[]", it.getString(1)); assertEquals(0, it.getInt(2)); assertEquals(0, it.getInt(3))
                }
                sqlite.query("PRAGMA integrity_check").use {
                    assertTrue(it.moveToFirst()); assertEquals("ok", it.getString(0))
                }
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
    }
}
