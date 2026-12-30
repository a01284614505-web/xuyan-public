package me.rerere.rikkahub.data.db

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Fresh isolated Room database; no real user conversations or provider requests. */
@RunWith(AndroidJUnit4::class)
class ConversationAffectedRowsAndroidTest {
    @Test
    fun deletedOrMissingRowNeverReportsSuccessfulAggregateUpdate() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = database.conversationDao()
            val row = ConversationEntity(
                id = UUID.randomUUID().toString(),
                assistantId = UUID.randomUUID().toString(),
                title = "synthetic",
                nodes = "[]",
                createAt = 1L,
                updateAt = 1L,
                chatSuggestions = "[]",
                isPinned = false,
            )
            assertEquals(0, dao.update(row))
            assertNull(dao.getConversationById(row.id))
            dao.insert(row)
            assertEquals(1, dao.update(row.copy(title = "edited")))
            assertEquals("edited", dao.getConversationById(row.id)?.title)
            dao.deleteById(row.id)
            assertEquals(0, dao.update(row.copy(title = "stale")))
            assertNull(dao.getConversationById(row.id))
        } finally {
            database.close()
        }
    }
}
