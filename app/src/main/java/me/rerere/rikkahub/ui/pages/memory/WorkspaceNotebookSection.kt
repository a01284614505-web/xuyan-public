package me.rerere.rikkahub.ui.pages.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.NotebookCache
import me.rerere.rikkahub.data.repository.NotebookStamp
import me.rerere.rikkahub.data.repository.NotebookSynchronizer
import java.text.DateFormat
import java.util.Date
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.workspace.WorkspaceStorageArea
import org.koin.compose.koinInject

/** Uses the existing workspace FILES backend/editor; no Linux install or automatic memory export. */
@Composable
fun WorkspaceNotebookSection(workspaceId: String?) {
    val repository: WorkspaceRepository = koinInject()
    val cache: NotebookCache = koinInject()
    val sync = remember(repository, cache) { NotebookSynchronizer(repository, cache) }
    val scope = rememberCoroutineScope()
    val nav = LocalNavController.current
    var workspace by remember(workspaceId) { mutableStateOf<WorkspaceEntity?>(null) }
    var files by remember(workspaceId) { mutableStateOf<List<NotebookStamp>>(emptyList()) }
    var lastSync by remember(workspaceId) { mutableStateOf(0L) }
    var loaded by remember(workspaceId) { mutableStateOf(false) }
    var loading by remember(workspaceId) { mutableStateOf(false) }
    var error by remember(workspaceId) { mutableStateOf<String?>(null) }
    var creating by remember(workspaceId) { mutableStateOf(false) }
    var fileName by remember(workspaceId) { mutableStateOf("") }
    var body by remember(workspaceId) { mutableStateOf("") }
    suspend fun load(selected: WorkspaceEntity) {
        loading = true
        error = null
        try {
            sync.refresh(selected) { index ->
                files = index.entries
                lastSync = index.syncedAt
                loaded = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = if (loaded) "同步失败，当前显示本地缓存。" else "笔记读取失败，请检查工作区连接后重试。"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(workspaceId) {
        workspace = workspaceId?.let { repository.getById(it) }
        workspace?.let { selected ->
            try {
                cache.index(selected)?.let {
                    files = it.entries
                    lastSync = it.syncedAt
                    loaded = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A corrupt/missing index must not block live reads.
            }
            load(selected)
        }
    }

    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("独立笔记本")
        val selected = workspace
        if (selected == null) {
            Text("请先在助手配置中绑定工作区。笔记使用工作区文件目录，保持与记忆库独立。")
        } else {
            Text("保存在 ${selected.name} 的 notes/ 目录。已读取的笔记保留在本机私有缓存，并后台同步。不会自动复制或导出记忆。")
            if (lastSync > 0) Text("上次同步：${DateFormat.getDateTimeInstance().format(Date(lastSync))}")
            TextButton(enabled = !loading, onClick = { scope.launch { load(selected) } }) { Text(if (loading) "后台同步中…" else "同步笔记") }
            TextButton(enabled = !loading, onClick = { creating = true }) { Text("新建 Markdown 笔记") }
            TextButton(onClick = { nav.navigate(Screen.WorkspaceDetail(selected.id)) }) { Text("在现有工作区管理文件") }
            error?.let { Text(it) }
            if (loaded && files.isEmpty()) Text("notes/ 目录暂无 Markdown 笔记。")
            if (files.isNotEmpty()) CardGroup {
                files.forEach { file ->
                    item(headlineContent = { Text(if (file.missing) "${file.name}（本地草稿）" else file.name) }, onClick = {
                        nav.navigate(Screen.WorkspaceFileEditor(selected.id, WorkspaceStorageArea.FILES.name, file.path))
                    })
                }
            }
        }
    }
    val selected = workspace
    if (creating && selected != null) {
        val name = fileName.trim().let { if (it.endsWith(".md")) it else "$it.md" }
        val valid = fileName.isNotBlank() && '/' !in fileName && MemoryFile.normalizePath("/notes/$name") != null &&
            body.toByteArray().size <= MemoryFile.MAX_BYTES
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text("新建笔记") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(fileName, { fileName = it.take(100) }, label = { Text("文件名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(body, { body = it }, label = { Text("正文") }, minLines = 5, modifier = Modifier.fillMaxWidth())
                    error?.let { Text(it) }
                }
            },
            confirmButton = {
                TextButton(enabled = valid && !loading, onClick = {
                    scope.launch {
                        loading = true
                        error = null
                        try {
                            val notePath = "notes/$name"
                            sync.create(selected, notePath, body)
                            creating = false
                            fileName = ""
                            body = ""
                            nav.navigate(Screen.WorkspaceFileEditor(selected.id, WorkspaceStorageArea.FILES.name, notePath))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "未保存。文件可能已存在或工作区不可写，请修改文件名或重试。"
                        } finally {
                            loading = false
                        }
                    }
                }) { Text("保存到 ${selected.name}") }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("取消") } },
        )
    }
}
