package me.rerere.rikkahub.ui.pages.extensions.workspace

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.ui.toast.ToastType
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.repository.NotebookCache
import me.rerere.rikkahub.data.repository.NotebookBody
import me.rerere.rikkahub.data.repository.NotebookSynchronizer
import me.rerere.rikkahub.data.repository.NotebookSaveResult
import me.rerere.rikkahub.data.repository.hashNote
import me.rerere.rikkahub.data.repository.isNotebookPath
import java.text.DateFormat
import java.util.Date
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.ui.webview.WebView
import me.rerere.ui.webview.rememberWebViewState
import me.rerere.workspace.WorkspaceStorageArea
import org.koin.compose.koinInject

/**
 * 工作区文本文件编辑/预览页.
 *
 * FILES 区文件可编辑并保存; LINUX (rootfs) 区文件仅只读预览 (readOnly), 避免误改系统文件.
 */
@Composable
fun WorkspaceFileEditorPage(
    id: String,
    area: WorkspaceStorageArea,
    path: String,
) {
    val repository = koinInject<WorkspaceRepository>()
    val cache: NotebookCache = koinInject()
    val sync = remember(repository, cache) { NotebookSynchronizer(repository, cache) }
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val editable = area == WorkspaceStorageArea.FILES
    val notebook = editable && isNotebookPath(path)
    val fileName = path.substringAfterLast('/').ifBlank { path }
    val extension = fileName.substringAfterLast('.', "").lowercase()
    val supportsPreview = extension in setOf("html", "htm", "svg")
    var showPreview by rememberSaveable(id, area, path) { mutableStateOf(supportsPreview) }

    // 不能用 rememberTextFieldState: 它会把全文存进 saved state Bundle, 大文件切后台时触发 TransactionTooLargeException (#1953).
    // 内容本就由下方 LaunchedEffect 从磁盘加载, 无需 saveable.
    val textState = remember(id, area, path) { TextFieldState() }
    var loading by remember(id, area, path) { mutableStateOf(true) }
    var loadError by remember(id, area, path) { mutableStateOf<String?>(null) }
    var saving by remember(id, area, path) { mutableStateOf(false) }
    var refreshing by remember(id, area, path) { mutableStateOf(false) }
    var noteWorkspace by remember(id, area, path) { mutableStateOf<WorkspaceEntity?>(null) }
    var note by remember(id, area, path) { mutableStateOf<NotebookBody?>(null) }
    var displayed by remember(id, area, path) { mutableStateOf<String?>(null) }
    var baseline by remember(id, area, path) { mutableStateOf<String?>(null) }
    var syncError by remember(id, area, path) { mutableStateOf(false) }
    var showRemote by remember(id, area, path) { mutableStateOf(false) }

    fun display(content: NotebookBody) {
        val value = content.visibleText ?: return
        if (displayed == null || textState.text.toString() == displayed) {
            textState.setTextAndPlaceCursorAtEnd(value)
            displayed = value
            baseline = if (content.draft != null) content.draftBaseHash else hashNote(content.remote)
        }
        note = content
        loading = false
    }

    LaunchedEffect(id, area, path) {
        loading = true
        loadError = null
        refreshing = notebook
        try {
            if (notebook) {
                val workspace = repository.getById(id) ?: error("工作区不存在")
                noteWorkspace = workspace
                // First show local contents, including pending edits, even without SSH.
                try {
                    cache.body(workspace, path)?.let(::display)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A damaged cache should not prevent the live reader.
                }
                display(sync.refreshBody(workspace, path))
            } else {
                val content = repository.readTextForPreview(id, area, path)
                textState.setTextAndPlaceCursorAtEnd(content)
                loading = false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            if (notebook && displayed != null) syncError = true
            else loadError = if (notebook) "无法连接工作区且没有可用的本地缓存" else e.message ?: "读取文件失败"
        } finally {
            refreshing = false
            loading = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = fileName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = { BackButton() },
                actions = {
                    if (supportsPreview && !loading && loadError == null) {
                        TextButton(onClick = { showPreview = !showPreview }) {
                            Text(if (showPreview) "源码" else "预览")
                        }
                    }
                    if (editable && !loading && loadError == null) {
                        TextButton(
                            onClick = {
                                if (saving) return@TextButton
                                saving = true
                                scope.launch {
                                    try {
                                        val value = textState.text.toString()
                                        if (notebook) {
                                            val workspace = noteWorkspace ?: error("工作区不存在")
                                            val (status, updated) = sync.save(workspace, path, value, baseline)
                                            note = updated
                                            if (textState.text.toString() == value) {
                                                displayed = value
                                                baseline = if (updated.draft != null) updated.draftBaseHash else hashNote(updated.remote)
                                            }
                                            syncError = status == NotebookSaveResult.LOCAL_ONLY
                                            when (status) {
                                                NotebookSaveResult.SYNCED -> toaster.show("已同步到服务器", type = ToastType.Success)
                                                NotebookSaveResult.LOCAL_ONLY -> toaster.show("已保存本地草稿，联网后再次保存可重试", type = ToastType.Success)
                                                NotebookSaveResult.CONFLICT -> toaster.show("服务器版本已变化，本地草稿已保留", type = ToastType.Error)
                                            }
                                        } else {
                                            repository.writeText(
                                                id = id, path = path, text = value, overwrite = true,
                                            )
                                            toaster.show("已保存", type = ToastType.Success)
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (e: Exception) {
                                        toaster.show(if (notebook) "保存失败，请保留当前编辑并重试" else e.message ?: "保存失败", type = ToastType.Error)
                                    }
                                    saving = false
                                }
                            },
                            enabled = !saving && (!notebook || !refreshing),
                        ) {
                            Text(if (notebook) "保存 / 同步" else "Save")
                        }
                    }
                },
                colors = CustomColors.topBarColors,
            )
        },
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        when {
            loading -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }

            loadError != null -> Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(16.dp),
            ) {
                Text(
                    text = loadError ?: "",
                    color = MaterialTheme.colorScheme.error,
                )
            }

            showPreview -> WorkspaceWebPreview(
                content = textState.text.toString(),
                isSvg = extension == "svg",
                modifier = Modifier.fillMaxSize().padding(innerPadding),
            )

            else -> Column(
                modifier = Modifier.fillMaxSize().padding(innerPadding).imePadding(),
            ) {
                if (notebook) {
                    val status = when {
                        refreshing -> "后台同步中…"
                        note?.conflict == true || note?.remoteMissing == true -> "服务器内容已变化或删除，本地内容保留。请先复制内容或另存为新笔记，避免覆盖。"
                        note?.draft != null -> "本地草稿，尚未同步；联网后点击保存重试。"
                        syncError -> "离线，使用本地缓存"
                        note?.syncedAt != null && (note?.syncedAt ?: 0) > 0 ->
                            "上次同步：${DateFormat.getDateTimeInstance().format(Date(note?.syncedAt ?: 0))}"
                        else -> "本地缓存"
                    }
                    Text(status, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall)
                    if (note?.conflict == true && note?.remote != null && note?.remoteMissing != true) {
                        TextButton(onClick = { showRemote = true }) { Text("查看服务器版本") }
                    }
                }
                TextField(
                    state = textState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    readOnly = !editable,
                    lineLimits = TextFieldLineLimits.MultiLine(),
                    textStyle = LocalTextStyle.current.copy(
                        fontFamily = JetbrainsMono,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    ),
                )
            }
        }
    }
    if (showRemote && note?.remote != null) AlertDialog(
        onDismissRequest = { showRemote = false },
        title = { Text("服务器版本（本地草稿不变）") },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState())) { Text(note?.remote.orEmpty()) }
            }
        },
        confirmButton = { TextButton(onClick = { showRemote = false }) { Text("关闭") } },
    )
}

@Composable
private fun WorkspaceWebPreview(
    content: String,
    isSvg: Boolean,
    modifier: Modifier = Modifier,
) {
    val state = rememberWebViewState(
        data = content,
        baseUrl = "https://workspace-preview.invalid/",
        mimeType = if (isSvg) "image/svg+xml" else "text/html",
        settings = {
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
        },
    )
    WebView(state = state, modifier = modifier)
}
