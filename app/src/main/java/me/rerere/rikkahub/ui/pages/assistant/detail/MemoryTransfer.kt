package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.repository.MemoryArchive
import me.rerere.rikkahub.data.repository.MemoryImport
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

@Composable
internal fun MemoryTransfer(vm: AssistantDetailVM, id: String, name: String) {
    val repository: MemoryRepository = koinInject()
    val database: AppDatabase = koinInject()
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val toast = LocalToaster.current
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf<ByteArray?>(null) }
    var preview by remember { mutableStateOf<MemoryImport?>(null) }

    fun checkLibrary() {
        check(vm.assistant.value.id.toString() == id && vm.memoryId == id)
    }

    fun perform(failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        menu = false
        scope.launch {
            try {
                checkLibrary()
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                picking = false
                export = null
                toast.show(failure, type = ToastType.Warning)
            } finally {
                busy = false
            }
        }
    }

    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (!picking) return@rememberLauncherForActivityResult
        picking = false
        if (uri != null) perform("无法读取，请检查授权、格式、重复路径和文件大小") {
            preview = withContext(Dispatchers.IO) {
                require(uri.scheme == "content")
                val bytes = requireNotNull(resolver.openInputStream(uri)).use { MemoryArchive.read(it) }
                checkLibrary()
                repository.previewImport(id, bytes)
            }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val bytes = export ?: return@rememberLauncherForActivityResult
        export = null
        if (uri != null) perform("导出失败，请检查保存位置和权限") {
            withContext(Dispatchers.IO) {
                require(uri.scheme == "content")
                checkLibrary()
                requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            }
            toast.show("已导出助手记忆")
        }
    }

    TextButton(enabled = !busy && !picking && export == null, onClick = { menu = true }) {
        Text(if (busy) "处理中" else "迁移")
    }
    if (menu) AlertDialog(
        onDismissRequest = { menu = false },
        title = { Text("迁移 $name 的记忆") },
        text = { Text("仅迁移使用中的记忆文件，不含来源证据和关系图。JSON 为明文，请妥善保管。最多 1024 个文件，共 8 MB。") },
        confirmButton = {
            TextButton(onClick = {
                perform("无法打开文件选择器") {
                    picking = true
                    open.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                }
            }) { Text("导入预览") }
        },
        dismissButton = {
            TextButton(onClick = {
                perform("导出失败，请确认记忆库非空且未超限") {
                    export = withContext(Dispatchers.IO) { MemoryArchive.encode(repository.getFiles(id)) }
                    checkLibrary()
                    save.launch("memory.json")
                }
            }) { Text("导出 JSON") }
        },
    )
    preview?.let { plan ->
        val count = plan.additions.size
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("导入到 $name") },
            text = {
                Column {
                    Text("新增 $count 项，跳过 ${plan.files.size - count} 项。同路径及已归档、遗忘的记忆保持原样。")
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(plan.files, key = { it.path }) { file ->
                            Text((if (file in plan.additions) "新增 " else "跳过 ") + file.path)
                            Text(file.displayBody.take(180), maxLines = 3)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = count > 0 && !busy, onClick = {
                    if (preview === plan) {
                        preview = null
                        perform("未导入，记忆库可能已变化，请重新预览") {
                            repository.importNew(plan) { persist ->
                                database.withTransaction {
                                    currentCoroutineContext().ensureActive()
                                    checkLibrary()
                                    persist()
                                    checkLibrary()
                                }
                            }
                            toast.show("已新增 $count 项记忆")
                        }
                    }
                }) { Text("确认导入") }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("取消") } },
        )
    }
}
