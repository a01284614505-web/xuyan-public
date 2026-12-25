package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookCacheTest {
    @get:Rule val root = TemporaryFolder()

    private val a = WorkspaceEntity("a", "A", "a", createdAt = 1, updatedAt = 1)
    private val b = WorkspaceEntity("b", "B", "b", createdAt = 1, updatedAt = 1)
    private val path = "notes/example.md"
    private val stamp = NotebookStamp(path, 4, 1)

    @Test fun listAndBodySurviveRestartAndAreIsolated() = runBlocking {
        val cache = NotebookCache(root.root)
        val index = NotebookIndex(listOf(stamp), 42)
        cache.putIndex(a, index)
        cache.update(a, path) { it.refreshed("base", stamp, 42) }
        val reopened = NotebookCache(root.root)
        assertEquals(index, reopened.index(a))
        assertEquals("base", reopened.body(a, path)?.visibleText)
        assertNull(reopened.body(b, path))
        assertNull(reopened.index(b))
        assertNull(reopened.body(a.copy(root = "other-root"), path))
        reopened.discard("a")
        assertNull(reopened.index(a))
        assertNull(reopened.body(a, path))
    }

    @Test fun refreshDoesNotEraseOfflineEditAndDetectsConflict() = runBlocking {
        val cache = NotebookCache(root.root)
        cache.update(a, path) { it.refreshed("base", stamp, 1) }
        cache.update(a, path) { it.edited("local", hashNote("base")) }
        val changed = cache.update(a, path) { it.refreshed("remote", stamp.copy(modified = 2), 2) }
        assertTrue(changed.conflict)
        assertEquals("local", changed.visibleText)
        assertEquals("remote", changed.remote)
        assertEquals(hashNote("base"), changed.draftBaseHash)
        assertEquals(changed, NotebookCache(root.root).body(a, path))
        val matched = cache.update(a, path) { it.refreshed("local", stamp.copy(modified = 3), 3) }
        assertNull(matched.draft)
        assertFalse(matched.conflict)
    }

    @Test fun editorKeepsOriginalBaselineAcrossSubsequentEdits() {
        val first = NotebookBody().refreshed("base", stamp, 1).edited("draft", hashNote("base"))
        val next = first.refreshed("new remote", stamp.copy(modified = 2), 2)
            .edited("edited draft", hashNote("new remote"))
        assertEquals(hashNote("base"), next.draftBaseHash)
        assertTrue(next.conflict)
    }

    @Test fun deletedRemoteRetainsDraftAndSignalsConflict() {
        val record = NotebookBody().refreshed("base", stamp, 1)
            .edited("offline", hashNote("base")).copy(remoteMissing = true)
        assertTrue(record.conflict)
        assertEquals("offline", record.visibleText)
    }

    @Test fun pathBoundaryRejectsTraversalAndOtherFolders() {
        listOf("notes/../a.md", "notes/sub/a.md", "/notes/a.md", "skills/a.md", "notes/.secret.md",
            "notes/a\\b.md", "notes/a.txt").forEach { assertFalse(it, isNotebookPath(it)) }
        assertTrue(isNotebookPath("notes/有空去看.md"))
    }
}
