package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.db.dao.MemoryDAO
import me.rerere.rikkahub.data.db.entity.MemoryFileEntity
import me.rerere.rikkahub.data.db.entity.MemoryFileEntity.Companion.ACTIVE
import me.rerere.rikkahub.data.db.entity.MemoryFileEntity.Companion.ARCHIVED
import me.rerere.rikkahub.data.db.entity.MemoryFileEntity.Companion.DELETED
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.model.MemoryMetadata
import me.rerere.rikkahub.data.model.locked
import me.rerere.rikkahub.data.model.metadataOrNull
import me.rerere.rikkahub.data.model.preservingMetadataOf
import me.rerere.rikkahub.data.model.withMetadata
import me.rerere.rikkahub.data.model.purgeRemovedEvidence

sealed interface MemoryWriteResult {
    /** [file] 为 null 表示文件已被删除 */
    data class Success(val file: MemoryFile?) : MemoryWriteResult

    /** 版本对不上；[current] 是最新内容，为 null 表示文件不存在 */
    data class Conflict(val current: MemoryFile?) : MemoryWriteResult

    data class Rejected(val reason: String) : MemoryWriteResult
}

/**
 * 记忆库：每个助手（或全局）一组 Markdown 文件。
 *
 * 写操作都带 ifVersion 做乐观锁：传 [NEW_FILE_VERSION] 表示新建，传版本号表示基于该版本修改，
 * 传 null 则不校验（用户在界面里直接编辑）。
 */
class MemoryRepository(private val memoryDAO: MemoryDAO) {
    companion object {
        const val GLOBAL_MEMORY_ID = "__global__"
        const val NEW_FILE_VERSION = "new"
    }

    // 读取、校验版本、写入必须一起完成，否则两个写入方会互相覆盖
    private val writeLock = Mutex()

    fun getFilesFlow(assistantId: String, includeArchived: Boolean = false): Flow<List<MemoryFile>> =
        memoryDAO.getFilesOfAssistantFlow(assistantId).map { entities ->
            entities.filter { it.isVisible(includeArchived) }.map { it.toMemoryFile() }
        }

    suspend fun getFiles(assistantId: String): List<MemoryFile> =
        memoryDAO.getFilesOfAssistant(assistantId).filter { it.status == ACTIVE }.map { it.toMemoryFile() }

    suspend fun getFile(assistantId: String, path: String): MemoryFile? {
        val normalized = MemoryFile.normalizePath(path) ?: return null
        return memoryDAO.getFile(assistantId, normalized)?.takeIf { it.status == ACTIVE }?.toMemoryFile()
    }

    internal suspend fun previewImport(id: String, bytes: ByteArray): MemoryImport {
        require(id != GLOBAL_MEMORY_ID)
        val files = MemoryArchive.decode(bytes)
        val occupied = memoryDAO.getFilesOfAssistant(id).mapTo(hashSetOf()) { it.path }
        return MemoryImport(id, files, occupied)
    }

    internal suspend fun importNew(
        plan: MemoryImport,
        transaction: suspend (suspend () -> Unit) -> Unit,
    ) = writeLock.withLock {
        require(plan.id != GLOBAL_MEMORY_ID && plan.additions.isNotEmpty())
        transaction {
            val occupied = memoryDAO.getFilesOfAssistant(plan.id).mapTo(hashSetOf()) { it.path }
            check(plan.additions.none { it.path in occupied })
            memoryDAO.upsertFiles(plan.additions.map {
                MemoryFileEntity(plan.id, it.path, it.content, System.currentTimeMillis())
            })
        }
    }

    internal suspend fun createDraft(memoryId: String) =
        MemoryDraft(memoryId, memoryDAO.getFilesOfAssistant(memoryId))

    // Take the repository lock before entering the Room transaction, in the same order as ordinary edits.
    internal suspend fun commitDraft(
        draft: MemoryDraft,
        transaction: suspend (persistChanges: suspend () -> Unit) -> Unit,
    ) = writeLock.withLock {
        transaction {
            check(memoryDAO.getFilesOfAssistant(draft.memoryId) == draft.base) {
                "Memory changed during Dreaming; retry with the current library"
            }
            val changes = draft.changes()
            if (changes.isNotEmpty()) memoryDAO.upsertFiles(changes)
        }
    }

    /** 新建或整体覆盖 */
    suspend fun writeFile(
        assistantId: String,
        path: String,
        content: String,
        ifVersion: String? = null,
        sources: List<MemorySource> = emptyList(),
        forgetPrevious: Boolean = false,
        modelWrite: Boolean = false,
        transaction: (suspend (suspend () -> MemoryWriteResult) -> MemoryWriteResult)? = null,
        sourceValidation: suspend () -> Boolean = { true },
    ): MemoryWriteResult = update(assistantId, path, ifVersion, sources, modelWrite,
        allowCreate = true, transaction = transaction, sourceValidation = sourceValidation) {
        val removedContent = if (forgetPrevious && it != content) {
            val oldBody = MemoryFile(path, it, updatedAt = 0).body
            val newLines = MemoryFile(path, content, updatedAt = 0).body.lineSequence().map(String::trim).toSet()
            oldBody.lineSequence().map(String::trim).any { line -> line.isNotEmpty() && line !in newLines }
        } else {
            false
        }
        Edit.Content(content, removedContent)
    }

    /** 把唯一匹配的 [oldStr] 换成 [newStr]，[newStr] 为空即删除 */
    suspend fun replaceInFile(
        assistantId: String,
        path: String,
        oldStr: String,
        newStr: String,
        ifVersion: String?,
        sources: List<MemorySource> = emptyList(),
        forgetRemoved: Boolean = true,
        modelWrite: Boolean = false,
        transaction: (suspend (suspend () -> MemoryWriteResult) -> MemoryWriteResult)? = null,
        sourceValidation: suspend () -> Boolean = { true },
    ): MemoryWriteResult = update(assistantId, path, ifVersion, sources, modelWrite,
        transaction = transaction, sourceValidation = sourceValidation) { current ->
        if (oldStr.isEmpty()) return@update Edit.Reject("old_str must not be empty.")
        val index = current.indexOf(oldStr)
        when {
            index < 0 -> Edit.Reject("old_str was not found in $path.")
            current.indexOf(oldStr, index + 1) >= 0 ->
                Edit.Reject(
                    "old_str matches more than one place in $path; include more surrounding text to make it unique."
                )

            else -> Edit.Content(current.replaceAt(index, oldStr.length, newStr), forgetRemoved && oldStr != newStr)
        }
    }

    /** 在文件末尾追加一行 */
    suspend fun appendToFile(
        assistantId: String,
        path: String,
        line: String,
        ifVersion: String?,
        sources: List<MemorySource> = emptyList(),
        modelWrite: Boolean = false,
        transaction: (suspend (suspend () -> MemoryWriteResult) -> MemoryWriteResult)? = null,
        sourceValidation: suspend () -> Boolean = { true },
    ): MemoryWriteResult = update(assistantId, path, ifVersion, sources, modelWrite,
        transaction = transaction, sourceValidation = sourceValidation) { current ->
        val separator = if (current.isEmpty() || current.endsWith("\n")) "" else "\n"
        Edit.Content(current + separator + line.trimEnd('\n', '\r') + "\n")
    }

    suspend fun deleteFile(
        assistantId: String,
        path: String,
        ifVersion: String? = null,
        allowArchived: Boolean = false,
        modelWrite: Boolean = false,
    ): MemoryWriteResult = changeStatus(assistantId, path, ifVersion, DELETED, allowArchived, modelWrite)

    suspend fun archiveFile(assistantId: String, path: String, ifVersion: String): MemoryWriteResult =
        changeStatus(assistantId, path, ifVersion, ARCHIVED)

    suspend fun restoreFile(assistantId: String, path: String, ifVersion: String): MemoryWriteResult =
        changeStatus(assistantId, path, ifVersion, ACTIVE, allowArchived = true)

    private suspend fun changeStatus(
        assistantId: String,
        path: String,
        ifVersion: String?,
        status: Int,
        allowArchived: Boolean = false,
        modelWrite: Boolean = false,
    ): MemoryWriteResult = writeLock.withLock {
        val normalized = MemoryFile.normalizePath(path) ?: return invalidPath(path)
        val entity = memoryDAO.getFile(assistantId, normalized)?.takeIf { it.isVisible(allowArchived) }
        val current = entity?.toMemoryFile()
        if (entity == null || current == null || entity.status == status ||
            (ifVersion != null && ifVersion != current.version)
        ) {
            return MemoryWriteResult.Conflict(current)
        }
        if (modelWrite && current.locked) return MemoryWriteResult.Rejected("记忆已由用户锁定。")
        val now = maxOf(System.currentTimeMillis(), entity.excludedAt + 1)
        val exclusion = if (status == ACTIVE) null else current.exclusionAfter(entity.excludedAt, now, archive = status == ARCHIVED)
        val statusContent = when {
            status == ACTIVE -> entity.content
            status == DELETED -> MemoryFile(normalized, "", now).withMetadata(MemoryMetadata(exclusion = exclusion))
            current.metadataOrNull == null -> entity.content
            else -> current.withMetadata(checkNotNull(current.metadataOrNull).copy(exclusion = exclusion))
        }
        val updated = entity.copy(
            content = statusContent,
            sources = if (status == DELETED) "[]" else entity.sources,
            status = status,
            updatedAt = now,
            excludedAt = if (status == ACTIVE) entity.excludedAt else maxOf(entity.excludedAt, now),
        )
        memoryDAO.upsertFile(updated)
        MemoryWriteResult.Success(updated.takeIf { status != DELETED }?.toMemoryFile())
    }

    suspend fun deleteFilesOfAssistant(assistantId: String) = writeLock.withLock {
        memoryDAO.deleteFilesOfAssistant(assistantId)
    }

    suspend fun copyFiles(fromAssistantId: String, toAssistantId: String): Unit = writeLock.withLock {
        if (fromAssistantId == toAssistantId) return@withLock
        val existingPaths = memoryDAO.getFilesOfAssistant(toAssistantId).associateBy { it.path }
        val files = memoryDAO.getFilesOfAssistant(fromAssistantId)
            .filter { source -> existingPaths[source.path]?.let { it.status == ACTIVE && it.excludedAt == 0L && !it.toMemoryFile().locked } != false }
        if (files.isNotEmpty()) memoryDAO.upsertFiles(files.map { it.copy(assistantId = toAssistantId) })
    }

    private sealed interface Edit {
        data class Content(val content: String, val forgetPrevious: Boolean = false) : Edit
        data class Reject(val reason: String) : Edit
    }

    private suspend fun update(
        assistantId: String,
        path: String,
        ifVersion: String?,
        sources: List<MemorySource>,
        modelWrite: Boolean = false,
        allowCreate: Boolean = false,
        transaction: (suspend (suspend () -> MemoryWriteResult) -> MemoryWriteResult)? = null,
        sourceValidation: suspend () -> Boolean = { true },
        edit: (current: String) -> Edit,
    ): MemoryWriteResult = writeLock.withLock {
        runWriteTransaction(transaction) updateFile@{
            if (!sourceValidation()) return@updateFile MemoryWriteResult.Rejected("来源或记忆权限已失效。")
            val normalized = MemoryFile.normalizePath(path) ?: return@updateFile invalidPath(path)
            val previous = memoryDAO.getFile(assistantId, normalized)
            if (previous != null && previous.status != ACTIVE) {
                return@updateFile MemoryWriteResult.Rejected("此路径已归档或遗忘，不能写入。")
            }
            val current = previous?.toMemoryFile()
            val versionMatches = when (ifVersion) {
                null -> current != null || allowCreate
                NEW_FILE_VERSION -> current == null && allowCreate
                else -> current?.version == ifVersion
            }
            if (!versionMatches) return@updateFile MemoryWriteResult.Conflict(current)

            if (modelWrite && current?.locked == true) return@updateFile MemoryWriteResult.Rejected("记忆已由用户锁定。")
            val change = when (val result = edit(current?.content.orEmpty())) {
                is Edit.Reject -> return@updateFile MemoryWriteResult.Rejected(result.reason)
                is Edit.Content -> result
            }
            val preserved = MemoryFile(normalized, change.content, 0).preservingMetadataOf(current)
            val now = maxOf(System.currentTimeMillis(), (previous?.excludedAt ?: 0) + 1)
            var edited = MemoryFile(normalized, preserved, now)
            if (change.forgetPrevious && current != null && edited.metadataOrNull != null) {
                val remaining = edited.body.lineSequence().map(String::trim).toSet()
                val removed = current.body.lineSequence().map(String::trim).filter { it.isNotEmpty() && it !in remaining }.toSet()
                val exclusion = current.exclusionAfter(previous?.excludedAt ?: 0, now, removedLines = removed)
                edited = edited.copy(content = edited.withMetadata(checkNotNull(edited.metadataOrNull).copy(exclusion = exclusion)))
            }
            val content = edited.purgeRemovedEvidence()
            // 只拦会让文件变大的超限写入：迁移来的旧记忆可能本来就超限，得允许一点点删小
            val size = content.toByteArray().size
            if (size > MemoryFile.MAX_BYTES && size > current?.content?.toByteArray()?.size ?: 0) {
                return@updateFile MemoryWriteResult.Rejected(
                    "$normalized would exceed the ${MemoryFile.MAX_BYTES / 1024}KB limit. " +
                        "Merge duplicates and drop outdated details instead of adding more."
                )
            }
            if (current?.content == content) return@updateFile MemoryWriteResult.Success(current)
            val previousSources = current?.sources.orEmpty().takeUnless { change.forgetPrevious }.orEmpty()
            val excludedAt = previous?.excludedAt ?: 0
            val entity = MemoryFileEntity(
                assistantId = assistantId,
                path = normalized,
                content = content,
                updatedAt = now,
                sources = Json.encodeToString((previousSources + sources).distinct().takeLast(100)),
                excludedAt = if (change.forgetPrevious && previous != null) maxOf(excludedAt, now) else excludedAt,
            )
            if (!sourceValidation()) return@updateFile MemoryWriteResult.Rejected("来源或记忆权限已失效。")
            memoryDAO.upsertFile(entity)
            MemoryWriteResult.Success(entity.toMemoryFile())
        }
    }

    suspend fun editMetadata(
        memoryId: String,
        path: String,
        ifVersion: String,
        modelWrite: Boolean = false,
        transaction: (suspend (suspend () -> MemoryWriteResult) -> MemoryWriteResult)? = null,
        edit: suspend (MemoryFile, MemoryMetadata) -> MemoryMetadata?,
    ): MemoryWriteResult = writeLock.withLock {
        runWriteTransaction(transaction) {
            val normalized = MemoryFile.normalizePath(path) ?: return@runWriteTransaction invalidPath(path)
            val entity = memoryDAO.getFile(memoryId, normalized)?.takeIf { it.status == ACTIVE }
                ?: return@runWriteTransaction MemoryWriteResult.Conflict(null)
            val file = entity.toMemoryFile()
            if (file.version != ifVersion) return@runWriteTransaction MemoryWriteResult.Conflict(file)
            val metadata = file.metadataOrNull
                ?: return@runWriteTransaction MemoryWriteResult.Rejected("记忆元数据无法读取，已保留原文。")
            if (modelWrite && file.locked) return@runWriteTransaction MemoryWriteResult.Rejected("记忆已由用户锁定。")
            val next = edit(file, metadata)
                ?: return@runWriteTransaction MemoryWriteResult.Rejected("证据、权限或内容已失效，请重新读取。")
            val content = file.withMetadata(next)
            if (content.toByteArray().size > MemoryFile.MAX_BYTES) {
                return@runWriteTransaction MemoryWriteResult.Rejected("记忆及证据超过文件大小限制。")
            }
            val updated = entity.copy(content = content, updatedAt = System.currentTimeMillis())
            memoryDAO.upsertFile(updated)
            MemoryWriteResult.Success(updated.toMemoryFile())
        }
    }

    suspend fun setLocked(memoryId: String, path: String, ifVersion: String, locked: Boolean): MemoryWriteResult =
        editMetadata(memoryId, path, ifVersion) { _, metadata -> metadata.copy(locked = locked) }

    // Keep the direct path in a named suspend function; a suspend default lambda here
    // triggers a Kotlin IR continuation-lowering failure on the Android build.
    private suspend fun runWriteTransaction(
        transaction: (suspend (suspend () -> MemoryWriteResult) -> MemoryWriteResult)?,
        action: suspend () -> MemoryWriteResult,
    ): MemoryWriteResult = if (transaction == null) action() else transaction(action)

    private fun invalidPath(path: String) = MemoryWriteResult.Rejected(
        "Invalid path \"$path\". Use an absolute path ending in .md, e.g. /topics/food.md."
    )
}

/** 助手读写的记忆库：开启全局记忆后所有助手共用一份 */
val Assistant.memoryId: String
    get() = if (useGlobalMemory) MemoryRepository.GLOBAL_MEMORY_ID else id.toString()

private fun MemoryFileEntity.isVisible(includeArchived: Boolean): Boolean =
    status == ACTIVE || (includeArchived && status == ARCHIVED)

private fun MemoryFileEntity.toMemoryFile() = MemoryFile(
    path = path,
    content = content,
    updatedAt = updatedAt,
    sources = Json.decodeFromString(sources),
    archived = status == ARCHIVED,
    exclusionRevision = excludedAt,
)

// 删掉的是完整一行时连换行一起去掉，不留空行
private fun String.replaceAt(index: Int, length: Int, replacement: String): String {
    var start = index
    var end = index + length
    if (replacement.isEmpty()) {
        val atLineStart = start == 0 || this[start - 1] == '\n'
        val atLineEnd = end == this.length || this[end] == '\n'
        if (atLineStart && atLineEnd) {
            if (end < this.length) {
                end++
            } else if (start > 0) {
                start--
            }
        }
    }
    return substring(0, start) + replacement + substring(end)
}
