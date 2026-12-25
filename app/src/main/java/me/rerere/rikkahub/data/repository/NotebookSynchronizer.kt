package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity

internal sealed interface NotebookWriteResult {
    val text: String
    val stamp: NotebookStamp
    data class Synchronized(override val text: String, override val stamp: NotebookStamp) : NotebookWriteResult
    data class Conflict(override val text: String, override val stamp: NotebookStamp) : NotebookWriteResult
}

internal enum class NotebookSaveResult { SYNCED, LOCAL_ONLY, CONFLICT }

internal class NotebookSynchronizer(
    private val repository: WorkspaceRepository,
    private val cache: NotebookCache,
) {
    /**
     * Publish the remote list as soon as fetched, independently of body prefetch.
     * Keep drafts for deleted remote files visible. Only changed/uncached note bodies are read.
     */
    suspend fun refresh(workspace: WorkspaceEntity, publish: (NotebookIndex) -> Unit) {
        val old = cache.index(workspace)
        val entries = repository.notebookEntries(workspace)
        val remotePaths = entries.mapTo(hashSetOf()) { it.path }
        val missingDrafts = old?.entries.orEmpty().filterNot { it.path in remotePaths }.filter {
            cache.body(workspace, it.path)?.draft != null
        }.map { it.copy(missing = true) }
        for (entry in missingDrafts) cache.update(workspace, entry.path) { it.copy(remoteMissing = true) }
        val index = NotebookIndex(entries + missingDrafts, System.currentTimeMillis())
        cache.putIndex(workspace, index)
        publish(index)
        // Bound background IO; further notes are cached when explicitly opened.
        var budget = 4L * 1024 * 1024
        var remaining = 24
        for (entry in entries.sortedByDescending { it.modified }) {
            if (remaining <= 0 || entry.size > budget || entry.size > NotebookCache.MAX_NOTE_BYTES) continue
            val cached = cache.body(workspace, entry.path)
            if (cached?.remote != null && cached.stamp == entry && !cached.remoteMissing) continue
            remaining--
            budget -= entry.size.coerceAtLeast(1L)
            try {
                read(workspace, entry)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The cached copy is still usable; the editor can retry this individual note.
            }
        }
    }

    suspend fun refreshBody(workspace: WorkspaceEntity, path: String): NotebookBody {
        val stamp = repository.notebookEntries(workspace).firstOrNull { it.path == path }
        if (stamp == null) {
            val old = cache.body(workspace, path) ?: error("Notebook file no longer exists")
            if (old.visibleText == null) error("Notebook file no longer exists")
            return cache.update(workspace, path) { it.copy(remoteMissing = true) }
        }
        val cached = cache.body(workspace, path)
        if (cached?.remote != null && cached.stamp == stamp && !cached.remoteMissing) return cached
        return read(workspace, stamp)
    }

    private suspend fun read(workspace: WorkspaceEntity, stamp: NotebookStamp): NotebookBody {
        require(stamp.size <= NotebookCache.MAX_NOTE_BYTES) { "Notebook is too large to cache" }
        val before = cache.body(workspace, stamp.path) ?: NotebookBody()
        val text = repository.notebookReadText(workspace, stamp.path)
        return cache.update(workspace, stamp.path) { current ->
            // A late prefetch must not overwrite a cache revision changed by another reader/save
            // (SFTP modification timestamps are only accurate to the second).
            if (current != before) current
            else current.refreshed(text, stamp, System.currentTimeMillis())
        }
    }

    suspend fun save(workspace: WorkspaceEntity, path: String, text: String, baseHash: String?): Pair<NotebookSaveResult, NotebookBody> {
        // Save durably before touching SSH; cancellation, failed writes and conflicts leave a draft.
        val local = cache.update(workspace, path) { it.edited(text, baseHash) }
        // A note opened through the general workspace editor may not yet have an index entry.
        val index = cache.index(workspace)
        if (local.draft != null && index?.entries.orEmpty().none { it.path == path }) {
            val stamp = local.stamp ?: NotebookStamp(path, text.toByteArray().size.toLong(), 0L, missing = true)
            cache.putIndex(workspace, NotebookIndex(index?.entries.orEmpty() + stamp, index?.syncedAt ?: 0))
        }
        if (local.draft == null) return NotebookSaveResult.SYNCED to local
        val result = try {
            repository.notebookWriteText(workspace, path, text, local.draftBaseHash)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return NotebookSaveResult.LOCAL_ONLY to local
        }
        return withContext(NonCancellable) {
            val updated = cache.update(workspace, path) {
                it.refreshed(result.text, result.stamp, System.currentTimeMillis())
            }
            (if (result is NotebookWriteResult.Conflict) NotebookSaveResult.CONFLICT else NotebookSaveResult.SYNCED) to updated
        }
    }

    suspend fun create(workspace: WorkspaceEntity, path: String, text: String): NotebookBody {
        // New notes still require a live connection; the UI retains the form on failure.
        val stamp = repository.notebookCreate(workspace, path, text)
        return withContext(NonCancellable) {
            val body = cache.update(workspace, path) { it.refreshed(text, stamp, System.currentTimeMillis()) }
            val old = cache.index(workspace)
            cache.putIndex(workspace, NotebookIndex(old?.entries.orEmpty().filterNot { it.path == path } + stamp, old?.syncedAt ?: 0))
            body
        }
    }
}
