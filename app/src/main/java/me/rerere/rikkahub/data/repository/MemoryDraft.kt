package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import me.rerere.rikkahub.data.db.dao.MemoryDAO
import me.rerere.rikkahub.data.db.entity.MemoryFileEntity

/** A private working copy for one Dreaming run, including exclusions. */
internal class MemoryDraft(
    val memoryId: String,
    val base: List<MemoryFileEntity>,
) : MemoryDAO {
    val excludedAt = base.maxOfOrNull { it.excludedAt } ?: 0L
    val blockedSources = base.sourcePolicy().blocked
    val restrictHistory = excludedAt != 0L || blockedSources.isNotEmpty()
    private val rows = MutableStateFlow(base.associateBy { it.path })
    val repository = MemoryRepository(this)

    fun changes(): List<MemoryFileEntity> {
        val previous = base.associateBy { it.path }
        return rows.value.values.filter { it != previous[it.path] }
    }

    override fun getFilesOfAssistantFlow(assistantId: String) =
        rows.map { it.values.sortedBy(MemoryFileEntity::path) }

    override suspend fun getFilesOfAssistant(assistantId: String) =
        rows.value.values.sortedBy(MemoryFileEntity::path)

    override suspend fun getFile(assistantId: String, path: String) = rows.value[path]

    override suspend fun upsertFile(file: MemoryFileEntity) = upsertFiles(listOf(file))

    override suspend fun upsertFiles(files: List<MemoryFileEntity>) {
        rows.value = rows.value + files.associateBy { it.path }
    }

    override suspend fun deleteFile(assistantId: String, path: String) {
        error("Dreaming must retain exclusions")
    }

    override suspend fun deleteFilesOfAssistant(assistantId: String) {
        error("Dreaming must retain exclusions")
    }
}
