package me.rerere.rikkahub.ui.pages.memory

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.model.MemoryStyleContext
import me.rerere.rikkahub.data.model.SemanticMemoryRelation
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult

sealed interface MemoryFileState {
    data object Loading : MemoryFileState

    /** 文件不存在：路径不合法，或者已经被删掉 */
    data object Missing : MemoryFileState

    data class Loaded(val file: MemoryFile) : MemoryFileState
}

/**
 * 单个记忆文件的查看与编辑。
 *
 * [memoryId] 是记忆库的 id（助手 id 或全局记忆库），[path] 为 null 表示新建。
 */
class MemoryFileVM(
    private val memoryId: String,
    path: String?,
    private val memoryRepository: MemoryRepository,
    private val memoryGraphRepository: MemoryGraphRepository,
) : ViewModel() {
    // 工具调用里的路径是模型给的，可能没带开头的斜杠
    private val normalizedPath = path?.let(MemoryFile::normalizePath)

    val state: StateFlow<MemoryFileState> =
        if (normalizedPath == null) {
            flowOf(MemoryFileState.Missing)
        } else {
            memoryRepository.getFilesFlow(memoryId, includeArchived = true).map { files ->
                files.find { it.path == normalizedPath }?.let(MemoryFileState::Loaded) ?: MemoryFileState.Missing
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, MemoryFileState.Loading)

    /** 新建文件，路径已被占用时返回 [MemoryWriteResult.Conflict] */
    fun create(path: String, content: String, onResult: (MemoryWriteResult) -> Unit) {
        viewModelScope.launch {
            onResult(memoryRepository.writeFile(memoryId, path, content, MemoryRepository.NEW_FILE_VERSION))
        }
    }

    fun save(content: String, ifVersion: String, onResult: (MemoryWriteResult) -> Unit) {
        val path = normalizedPath ?: return
        viewModelScope.launch {
            onResult(memoryRepository.writeFile(memoryId, path, content, ifVersion, forgetPrevious = true))
        }
    }

    fun archive(file: MemoryFile, onResult: (MemoryWriteResult) -> Unit) {
        viewModelScope.launch {
            onResult(memoryRepository.archiveFile(memoryId, file.path, file.version))
        }
    }

    fun restore(file: MemoryFile, onResult: (MemoryWriteResult) -> Unit) {
        viewModelScope.launch {
            onResult(memoryRepository.restoreFile(memoryId, file.path, file.version))
        }
    }

    fun delete(file: MemoryFile, onResult: (MemoryWriteResult) -> Unit) {
        viewModelScope.launch {
            onResult(memoryRepository.deleteFile(memoryId, file.path, file.version, allowArchived = file.archived))
        }
    }

    val relations = if (normalizedPath == null) flowOf(emptyList()) else {
        memoryGraphRepository.observe(memoryId, normalizedPath)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0, replayExpirationMillis = 0), emptyList())

    val evidence = if (normalizedPath == null) flowOf(emptyList()) else {
        memoryGraphRepository.observeEntries(memoryId, normalizedPath)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0, replayExpirationMillis = 0), emptyList())

    val semanticRelations = if (normalizedPath == null) flowOf(emptyList()) else {
        memoryGraphRepository.observeSemanticRelations(memoryId, normalizedPath)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(0, replayExpirationMillis = 0), emptyList())

    fun saveRelation(relation: SemanticMemoryRelation, version: String, onResult: (MemoryWriteResult) -> Unit) {
        val path = normalizedPath ?: return
        viewModelScope.launch { onResult(memoryGraphRepository.saveRelation(memoryId, path, version, relation)) }
    }

    fun revokeRelation(file: MemoryFile, id: String, onResult: (MemoryWriteResult) -> Unit) {
        viewModelScope.launch { onResult(memoryGraphRepository.revokeRelation(memoryId, file.path, file.version, id)) }
    }

    fun revokeEntry(file: MemoryFile, id: String, onResult: (MemoryWriteResult) -> Unit) {
        viewModelScope.launch { onResult(memoryGraphRepository.revokeEntry(memoryId, file.path, file.version, id)) }
    }

    fun setStyleContext(file: MemoryFile, entryId: String, context: MemoryStyleContext?, onResult: (MemoryWriteResult) -> Unit) {
        viewModelScope.launch { onResult(memoryGraphRepository.setStyleContext(memoryId, file.path, file.version, entryId, context)) }
    }

    fun setLocked(file: MemoryFile, locked: Boolean, onResult: (MemoryWriteResult) -> Unit) {
        viewModelScope.launch {
            onResult(memoryRepository.setLocked(memoryId, file.path, file.version, locked))
        }
    }

    fun readSource(source: MemorySource, onResult: (String?) -> Unit) {
        val path = normalizedPath ?: return
        viewModelScope.launch {
            onResult(memoryGraphRepository.readSource(memoryId, path, source))
        }
    }
}
