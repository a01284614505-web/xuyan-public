package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.data.rp.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RpWorldEditor(config: RpConfig, pick: Boolean, picked: () -> Unit, update: (RpWorld?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<WorldDraft?>(null) }
    var importError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) }
    fun load(block: () -> WorldDraft) {
        scope.launch {
            busy = true
            importError = null
            try {
                pending = withContext(Dispatchers.Default) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                importError = if (e is kotlinx.serialization.SerializationException) "JSON 格式无效" else "无法读取，需 entries 数组或对象（最多 500 条、2 MiB）"
            } finally { busy = false }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load {
            val bytes = context.contentResolver.openInputStream(uri)?.use { RpCardImporter.readBounded(it, RpImporter.MAX_BYTES) }
                ?: error("无法读取")
            val root = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF"))
            WorldImporter.parse(RpImporter.redact(root).jsonObject, "独立 JSON")
        }
    }
    LaunchedEffect(pick) {
        if (pick) {
            picked()
            launcher.launch(arrayOf("application/json", "text/*"))
        }
    }
    val book = config.world
    Text("静态世界书 · ${book?.source ?: "尚未绑定"}", style = MaterialTheme.typography.titleSmallEmphasized)
    Text("最近 ${book?.scanDepth ?: 6} 条本支对白 · 预算 ${book?.characterBudget ?: 4000} 字符", style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilledTonalButton(enabled = !busy, onClick = { launcher.launch(arrayOf("application/json", "text/*")) }) { Text("导入世界书") }
        config.card?.let { card ->
            card.embeddedBook?.let { json ->
                FilledTonalButton(enabled = !busy, onClick = { load { WorldImporter.parse(json, "内嵌 · ${card.profile.character}") } }) { Text("读取卡内世界书") }
            }
        }
        if (book != null) {
            FilterChip(selected = book.enabled, onClick = { update(book.copy(enabled = !book.enabled)) }, label = { Text("启用世界书") })
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起" else "编辑 ${book.rows.size} 条") }
            TextButton(onClick = { update(null) }) { Text("解绑") }
        }
    }
    importError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    pending?.let { report ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("世界书 · 共 ${report.book.rows.size + report.skipped.size} 条") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text("${report.book.source} · 支持 ${report.book.rows.size}，跳过 ${report.skipped.size}。将替换草稿的世界书。按 insertion_order 升序，同序按原顺序。默认 after_char，在 worldInfo 插槽以系统文本发送。无对应插槽时 before_char 在角色描述前，其他在历史前。")
                        Text("不执行脚本、正则、递归或复杂策略。请核对正文中的指令。" + if (report.ignored) "已忽略书级附加设置，使用上述固定规则。" else "")
                    }
                    itemsIndexed(report.skipped) { _, reason -> Text(reason, color = MaterialTheme.colorScheme.error) }
                    itemsIndexed(report.book.rows) { _, row ->
                        Text("${row.name} · ${if (!row.enabled) "关闭" else if (row.constant) "常驻" else row.keys.joinToString()}\n${row.text}")
                    }
                }
            },
            confirmButton = { TextButton(enabled = report.book.rows.isNotEmpty(), onClick = {
                update(report.book)
                pending = null
                expanded = true
            }) { Text("确认绑定草稿") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } },
        )
    }
    if (book != null && expanded) {
        fun move(index: Int, offset: Int) {
            update(book.copy(rows = book.rows.toMutableList().apply { add(index + offset, removeAt(index)) }))
        }
        fun replace(index: Int, row: WorldRow) {
            update(book.copy(rows = book.rows.toMutableList().apply { set(index, row) }))
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
            itemsIndexed(book.rows) { i, row ->
                Text("${row.name} · ${if (row.before) "角色前" else "角色后"} · ${if (row.constant) "常驻" else row.keys.joinToString()}\n${row.text.take(100)}")
                FlowRow {
                    Switch(row.enabled, { replace(i, row.copy(enabled = it)) })
                    TextButton(onClick = { editing = i }) { Text("编辑") }
                    TextButton(enabled = i > 0, onClick = { move(i, -1) }) { Text("上移") }
                    TextButton(enabled = i < book.rows.lastIndex, onClick = { move(i, 1) }) { Text("下移") }
                }
            }
        }
        editing?.let { i ->
            val row = book.rows[i]
            var content by remember(row) { mutableStateOf(row.text) }
            var keywords by remember(row) { mutableStateOf(row.keys.joinToString("\n")) }
            var constant by remember(row) { mutableStateOf(row.constant) }
            val keys = keywords.lines().map { it.trim() }.filter { it.isNotEmpty() }
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text(row.name) },
                text = {
                    LazyColumn {
                        item { FilterChip(constant, { constant = !constant }, label = { Text("常驻") }) }
                        item { OutlinedTextField(keywords, { keywords = it }, label = { Text("关键词 · 每行一个，最多 16 个") }, maxLines = 4) }
                        item { OutlinedTextField(content, { content = it }, label = { Text("正文 · 最多 8192 字符") }, maxLines = 8) }
                    }
                },
                confirmButton = { TextButton(enabled = content.isNotBlank() && content.length <= 8192 && (constant || keys.isNotEmpty()) && keys.size <= 16 && keys.all { it.length <= 80 },
                    onClick = {
                        replace(i, row.copy(text = content, keys = keys, constant = constant))
                        editing = null
                    }) { Text("完成") } },
                dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
            )
        }
    }
}
