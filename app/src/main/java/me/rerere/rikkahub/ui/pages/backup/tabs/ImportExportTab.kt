package me.rerere.rikkahub.ui.pages.backup.tabs

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.toast.ToastType
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.FileExport
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.WebDavConfig
import me.rerere.rikkahub.data.sync.copyBackupTo
import me.rerere.rikkahub.data.sync.transferBudget
import me.rerere.rikkahub.data.sync.importer.DeepSeekImportResult
import me.rerere.rikkahub.data.sync.importer.OperitImportResult
import me.rerere.rikkahub.data.sync.importer.OperitImporter
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.backup.BackupVM
import me.rerere.rikkahub.ui.pages.backup.ChatboxRestoreResult
import me.rerere.rikkahub.ui.pages.backup.components.BackupActionIcon
import me.rerere.rikkahub.ui.pages.backup.components.backupContentItem
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

@Composable
fun ImportExportTab(
    vm: BackupVM,
    onShowRestartDialog: () -> Unit
) {
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val selectedBackupItems by vm.localBackupItems.collectAsStateWithLifecycle()
    var isExporting by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var showImportConfirmDialog by remember { mutableStateOf(false) }
    var deepSeekImportResult by remember { mutableStateOf<DeepSeekImportResult?>(null) }
    var operitImportResult by remember { mutableStateOf<OperitImportResult?>(null) }
    var chatboxResult by remember { mutableStateOf<ChatboxRestoreResult?>(null) }

    // Preserve the selected parser across recreation while the system picker is open.
    var importType by rememberSaveable { mutableStateOf("local") }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null || isExporting || isRestoring) return@rememberLauncherForActivityResult
        isExporting = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    vm.exportToFile { file ->
                        val output = checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) {
                            "无法写入备份文件"
                        }
                        output.use { destination ->
                            val size = file.length()
                            val copied = file.inputStream().use { it.copyBackupTo(destination, size) }
                            check(size > 0 && copied == size) { "备份文件不完整" }
                        }
                    }
                }
                toaster.show(context.getString(R.string.backup_page_backup_success), type = ToastType.Success)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toaster.show("导出失败，请检查存储空间和写入权限后重试", type = ToastType.Error)
            } finally {
                isExporting = false
            }
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || isRestoring || isExporting) return@rememberLauncherForActivityResult
        val type = importType
        isRestoring = true
        scope.launch {
            try {
                if (type == "deepseek") {
                    deepSeekImportResult = vm.restoreFromDeepSeek(uri)
                } else {
                    var chatbox: ChatboxRestoreResult? = null
                    operitImportResult = withContext(Dispatchers.IO) {
                        val file = File.createTempFile("restore_", if (type == "operit") ".json" else ".zip", context.cacheDir)
                        try {
                            checkNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                                file.outputStream().use { output ->
                                    if (type == "operit") OperitImporter.copyArchive(input, output)
                                    else input.copyBackupTo(output, file.transferBudget())
                                }
                            }
                            when (type) {
                                "local" -> vm.restoreFromLocalFile(file)
                                "chatbox" -> chatbox = vm.restoreFromChatBox(file)
                                "cherry" -> vm.restoreFromCherryStudio(file)
                                "operit" -> return@withContext vm.restoreFromOperit(file)
                                else -> error("Unknown import format")
                            }
                            null
                        } finally {
                            file.delete()
                        }
                    }
                    chatboxResult = chatbox
                    if (type == "local" || type == "cherry") {
                        toaster.show(context.getString(R.string.backup_page_restore_success), type = ToastType.Success)
                        if (type == "local") onShowRestartDialog()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Parser exceptions can contain excerpts from a private conversation or API keys.
                val detail = when (e) {
                    is java.io.IOException -> "无法读取文件，请检查权限、文件完整性和存储空间"
                    is SecurityException -> "无法访问该文件，请重新选择"
                    else -> "请检查导入类型、文件大小、重复数据和服务商冲突。已导入的会话会在重试时跳过"
                }
                toaster.show(context.getString(R.string.backup_page_restore_failed, detail), type = ToastType.Error)
            } finally {
                isRestoring = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CardGroup(
            title = { Text(stringResource(R.string.backup_page_local_backup_export)) },
        ) {
            backupContentItem(
                options = WebDavConfig.BackupItem.entries,
                selected = selectedBackupItems,
                onChange = { vm.updateLocalBackupItems(it) },
            ) { item ->
                when (item) {
                    WebDavConfig.BackupItem.DATABASE -> stringResource(R.string.backup_page_chat_records)
                    WebDavConfig.BackupItem.FILES -> stringResource(R.string.backup_page_files)
                }
            }
            item(
                onClick = if (!isExporting && !isRestoring) {
                    {
                        val timestamp = LocalDateTime.now()
                            .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
                        createDocumentLauncher.launch("rikkahub_backup_$timestamp.zip")
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_local_backup_export)) },
                supportingContent = {
                    Text(
                        if (isExporting) {
                            stringResource(R.string.backup_page_exporting)
                        } else {
                            stringResource(R.string.backup_page_export_desc)
                        }
                    )
                },
                leadingContent = { BackupActionIcon(HugeIcons.FileExport, loading = isExporting) },
            )

            item(
                onClick = if (!isRestoring && !isExporting) {
                    {
                        showImportConfirmDialog = true
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_local_backup_import)) },
                supportingContent = {
                    Text(
                        if (isRestoring && importType == "local") {
                            stringResource(R.string.backup_page_importing)
                        } else {
                            stringResource(R.string.backup_page_import_desc)
                        }
                    )
                },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "local")
                },
            )
        }

        CardGroup(
            title = { Text(stringResource(R.string.backup_page_import_from_other_app)) },
        ) {
            item(
                onClick = if (!isRestoring && !isExporting) {
                    {
                        importType = "deepseek"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_import_from_deepseek)) },
                supportingContent = {
                    Text(stringResource(R.string.backup_page_import_deepseek_desc))
                },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "deepseek")
                },
            )

            item(
                onClick = if (!isRestoring && !isExporting) {
                    {
                        importType = "operit"
                        openDocumentLauncher.launch(arrayOf("application/json", "text/json", "text/plain", "application/octet-stream"))
                    }
                } else null,
                headlineContent = { Text("Operit 聊天记录（JSON）") },
                supportingContent = { Text("仅导入 Operit 1.12.2 原生聊天 JSON；每个文件不超过 16 MiB。不会导入角色卡、附件或模型配置。") },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "operit")
                },
            )

            item(
                onClick = if (!isRestoring && !isExporting) {
                    {
                        importType = "chatbox"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_import_from_chatbox)) },
                supportingContent = { Text(stringResource(R.string.backup_page_import_chatbox_desc)) },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "chatbox")
                },
            )

            item(
                onClick = if (!isRestoring && !isExporting) {
                    {
                        importType = "cherry"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                } else null,
                headlineContent = { Text(stringResource(R.string.backup_page_import_from_cherry_studio)) },
                supportingContent = { Text(stringResource(R.string.backup_page_import_cherry_studio_desc)) },
                leadingContent = {
                    BackupActionIcon(HugeIcons.FileImport, loading = isRestoring && importType == "cherry")
                },
            )
        }
    }

    deepSeekImportResult?.let { result ->
        AlertDialog(
            onDismissRequest = { deepSeekImportResult = null },
            title = { Text(stringResource(R.string.backup_page_import_deepseek_complete)) },
            text = {
                Text(
                    stringResource(
                        R.string.backup_page_import_deepseek_summary,
                        result.importedConversations,
                        result.skippedExistingConversations,
                        result.skippedEmptyConversations,
                        result.missingAttachments,
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { deepSeekImportResult = null }) {
                    Text(stringResource(R.string.confirm))
                }
            },
        )
    }

    operitImportResult?.let { result ->
        AlertDialog(
            onDismissRequest = { operitImportResult = null },
            title = { Text("Operit 导入完成") },
            text = {
                Text(
                    "已导入 ${result.importedConversations} 个会话；" +
                        "跳过 ${result.skippedExistingConversations} 个已存在会话、" +
                        "${result.skippedEmptyConversations} 个空会话及 ${result.skippedMessages} 条不支持或隐藏消息。"
                )
            },
            confirmButton = {
                TextButton(onClick = { operitImportResult = null }) {
                    Text(stringResource(R.string.confirm))
                }
            },
        )
    }

    chatboxResult?.let { result ->
        AlertDialog(
            onDismissRequest = { chatboxResult = null },
            title = { Text("Chatbox 导入结果") },
            text = {
                Text(
                    "已导入 ${result.importedConversations} 个会话、${result.importedProviders} 个服务商。" +
                        "跳过 ${result.skippedExistingConversations} 个已有会话、${result.skippedSessions} 个无效会话、" +
                        "${result.skippedImageParts} 张图片、${result.skippedEmptyMessages} 条空消息和 " +
                        "${result.skippedForkMessages} 条分支消息。",
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { chatboxResult = null }) { Text(stringResource(R.string.confirm)) }
            },
        )
    }

    if (showImportConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showImportConfirmDialog = false },
            title = { Text(stringResource(R.string.backup_page_local_backup_import)) },
            text = { Text(stringResource(R.string.backup_page_import_overwrite_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showImportConfirmDialog = false
                        importType = "local"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                ) {
                    Text(stringResource(R.string.confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportConfirmDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}
