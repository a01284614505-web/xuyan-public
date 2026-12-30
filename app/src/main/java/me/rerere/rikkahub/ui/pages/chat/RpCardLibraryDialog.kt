package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import kotlinx.coroutines.*
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.rp.*

@Composable
internal fun RpCardLibraryDialog(
    onClose: () -> Unit,
    applyLabel: String? = null,
    onImportSingle: (() -> Unit)? = null,
    onImportDocument: (() -> Unit)? = null,
    onApply: (RpCharacterCard) -> Unit,
) {
    val context = LocalContext.current
    val library = remember { RpCardLibrary(File(context.noBackupFilesDir, "rp-cards")) }
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(emptyList<CardSummary>()) }
    var selection by remember { mutableStateOf<Pair<CardSummary, RpCharacterCard>?>(null) }
    var query by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var reportsExpanded by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    var working by remember { mutableStateOf(false) }
    var batch by remember { mutableStateOf<Job?>(null) }
    val reports = remember { mutableStateListOf<CardReport>() }

    suspend fun refresh() {
        try {
            val (cards, skipped) = withContext(Dispatchers.IO) { library.list() }
            entries = cards
            if (skipped > 0) error = R.string.rp_lib_storage
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = R.string.rp_lib_storage
        }
    }

    fun runAction(action: () -> Pair<CardSummary, RpCharacterCard>?) {
        if (working) return
        working = true
        error = 0
        scope.launch {
            try {
                selection = withContext(Dispatchers.IO) { action() }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = R.string.rp_lib_storage
            } finally {
                working = false
            }
        }
    }

    LaunchedEffect(library) { refresh() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        reports.clear()
        reportsExpanded = false
        if (uris.size > RpCardLibrary.BATCH_LIMIT) {
            error = R.string.rp_lib_limit
            return@rememberLauncherForActivityResult
        }
        query = ""
        favorites = false
        working = true
        error = 0
        batch = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    library.importBatch(uris.size, { checkNotNull(context.contentResolver.openInputStream(uris[it])) }) {
                        withContext(Dispatchers.Main) { reports.add(it) }
                    }
                }
            } catch (e: CancellationException) {
                error = R.string.rp_lib_stopped
                throw e
            } finally {
                batch = null
                withContext(NonCancellable) { refresh() }
                working = false
            }
        }
    }

    fun back() {
        if (working) batch?.cancel()
        else if (selection != null) selection = null
        else onClose()
    }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = ::back) {
                        Text(stringResource(if (batch != null) R.string.rp_lib_stop else R.string.rp_lib_back))
                    }
                    Text(stringResource(R.string.rp_lib_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (selection == null) Box {
                        IconButton(enabled = !working, onClick = { menu = true }) {
                            Icon(HugeIcons.MoreVertical, stringResource(R.string.more_options))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            onImportSingle?.let { action -> DropdownMenuItem(text = { Text("单张角色卡 · 导入当前草稿") }, onClick = { menu = false; action() }) }
                            DropdownMenuItem(text = { Text(stringResource(R.string.rp_lib_import)) }, onClick = {
                                menu = false; picker.launch(arrayOf("*/*"))
                            })
                            onImportDocument?.let { action -> DropdownMenuItem(text = { Text("从文档导入角色描述") }, onClick = { menu = false; action() }) }
                            DropdownMenuItem(text = { Text("存储说明") }, onClick = { menu = false; note = true })
                        }
                    }
                }
                if (note) AlertDialog(onDismissRequest = { note = false }, title = { Text(stringResource(R.string.rp_lib_title)) },
                    text = { Text(stringResource(R.string.rp_lib_note)) },
                    confirmButton = { TextButton(onClick = { note = false }) { Text("完成") } })
                if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != 0) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                val selected = selection
                if (selected != null) {
                    CardDetail(selected.first, selected.second, !working, onApply, applyLabel, onSave = { star, labels ->
                        runAction {
                            library.edit(selected.first, star, labels)
                            null
                        }
                    }, onDelete = {
                        runAction {
                            library.delete(selected.first)
                            null
                        }
                        reports.clear()
                    })
                } else {
                    val filtered = entries.filter { it.matches(query, favorites) }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (reports.isNotEmpty()) item {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { reportsExpanded = !reportsExpanded }, modifier = Modifier.weight(1f)) {
                                    Text(if (reportsExpanded) "收起导入结果" else "查看导入结果 (${reports.size})")
                                }
                                TextButton(enabled = !working, onClick = { reports.clear() }) { Text(stringResource(R.string.rp_lib_hide)) }
                            }
                        }
                        if (reportsExpanded) itemsIndexed(reports) { index, result ->
                            val status = if (result.status == CardStatus.INVALID) stringResource(
                                R.string.rp_lib_invalid,
                                RpCardImporter.MAX_JSON_BYTES / (1024 * 1024),
                                RpCardImporter.MAX_FILE_BYTES / (1024 * 1024),
                            ) else stringResource(when (result.status) {
                                CardStatus.ADDED -> R.string.rp_lib_added
                                CardStatus.DUPLICATE -> R.string.rp_lib_duplicate
                                CardStatus.INVALID -> R.string.rp_lib_invalid
                                CardStatus.REVIEW -> R.string.rp_lib_review
                                CardStatus.STORAGE -> R.string.rp_lib_storage
                                CardStatus.FULL -> R.string.rp_lib_full
                            })
                            val entry = result.entry?.let { snapshot ->
                                entries.firstOrNull { it.id == snapshot.id } ?: snapshot
                            }
                            val line = "#${index + 1} · $status"
                            if (entry == null) Text(line, color = MaterialTheme.colorScheme.error)
                            else TextButton(enabled = !working, onClick = {
                                runAction { entry to library.preview(entry.id) }
                            }) { Text("$line · ${entry.name}") }
                        }
                        if (entries.isNotEmpty()) item {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(query, { query = it.take(128) }, Modifier.weight(1f),
                                    singleLine = true, label = { Text(stringResource(R.string.rp_lib_search)) })
                                FilterChip(selected = favorites, onClick = { favorites = !favorites },
                                    label = { Text(stringResource(R.string.rp_lib_favorites)) })
                            }
                        }
                        if (!working && filtered.isEmpty()) item {
                            Text(if (entries.isEmpty()) "角色库为空 · 右上角添加角色卡" else stringResource(R.string.rp_lib_empty),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        items(filtered, key = { it.id }) { entry ->
                            ListItem(
                                modifier = Modifier.fillMaxWidth().clickable(enabled = !working) { runAction { entry to library.preview(entry.id) } },
                                headlineContent = { Text((if (entry.favorite) "★ " else "") + entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                supportingContent = {
                                    Column {
                                        if (entry.description.isNotBlank()) Text(entry.description, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        val tags = entry.tags + entry.labels
                                        if (tags.isNotEmpty()) Text(tags.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                },
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CardDetail(
    entry: CardSummary,
    card: RpCharacterCard,
    enabled: Boolean,
    onApply: (RpCharacterCard) -> Unit,
    applyLabel: String?,
    onSave: (Boolean, String) -> Unit,
    onDelete: () -> Unit,
) {
    var star by remember { mutableStateOf(entry.favorite) }
    var labels by remember { mutableStateOf(entry.labels.joinToString(", ")) }
    var deleting by remember { mutableStateOf(false) }
    val invalid = runCatching { cardLabels(labels) }.isFailure
    val dirty = star != entry.favorite || labels != entry.labels.joinToString(", ")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("${entry.name} · ${card.version.take(32)}", style = MaterialTheme.typography.titleLarge)
            Text(entry.tags.joinToString(" · "))
            FilterChip(selected = star, onClick = { star = !star },
                label = { Text(stringResource(R.string.rp_lib_star)) })
            OutlinedTextField(labels, { labels = it.take(1024) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.rp_lib_labels)) }, isError = invalid,
                supportingText = { Text(stringResource(R.string.rp_lib_rules)) })
            FilledTonalButton(enabled = enabled && dirty && !invalid, onClick = { onSave(star, labels) }) {
                Text(stringResource(R.string.rp_lib_save))
            }
        }
        item {
            RpCardContentPreview(card)
            Text(stringResource(R.string.rp_lib_preview, card.alternateGreetings.size))
            Button(enabled = enabled && !dirty, onClick = { onApply(card) }) {
                Text(applyLabel ?: stringResource(R.string.rp_lib_apply))
            }
            TextButton(enabled = enabled, onClick = { deleting = true }) {
                Text(stringResource(R.string.rp_lib_delete), color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text(entry.name, maxLines = 2) },
        text = { Text(stringResource(R.string.rp_lib_confirm)) },
        confirmButton = {
            TextButton(onClick = { deleting = false; onDelete() }) { Text(stringResource(R.string.rp_lib_delete)) }
        },
        dismissButton = {
            TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.rp_lib_back)) }
        },
    )
}
