package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.rp.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RpWorldEditor(config: RpConfig, pick: Boolean, picked: () -> Unit, worldContextTokens: Int? = null, onPageChange: () -> Unit = {}, update: (RpWorld?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<RpImportConfirmation<Pair<WorldDraft, String>, RpConfig>?>(null) }
    val latest by rememberUpdatedState(config)
    var importError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var bookMenu by remember { mutableStateOf(false) }
    var jump by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var limits by remember { mutableStateOf(false) }
    var reorderBasis by remember { mutableStateOf<RpWorld?>(null) }
    var rules by remember { mutableStateOf<Int?>(null) }
    fun load(cardBound: Boolean = false, block: () -> Pair<WorldDraft, String>) {
        if (busy) return
        val before = config
        pending = null
        busy = true
        importError = null
        scope.launch {
            try {
                val (report, summary) = withContext(Dispatchers.IO) { block() }
                if (latest == before) pending = RpImportConfirmation(
                    report.copy(book = report.book.copy(cardBound = cardBound)) to summary, before,
                )
                else importError = "草稿已改变，请重新选择世界书"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                importError = if (e is kotlinx.serialization.SerializationException) "JSON 格式无效" else e.message?.take(1200) ?: "无法读取世界书；原绑定未改变"
            } finally { busy = false }
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load {
            val bytes = context.contentResolver.openInputStream(uri)?.use { RpCardImporter.readBounded(it, WorldResources.MAX_FILE_BYTES) }
                ?: error("无法读取")
            val root = RpImportPreflight.parse(bytes.decodeToString(throwOnInvalidSequence = true), limit = WorldResources.MAX_FILE_BYTES)
            val (selected, report) = RpImportPreflight.world(root)
            WorldImporter.parseForBinding(selected, "选择的世界书 JSON") to report.describe()
        }
    }
    LaunchedEffect(pick) {
        if (pick) {
            picked()
            launcher.launch(arrayOf("*/*"))
        }
    }
    val book = config.world
    val latestBook by rememberUpdatedState(book)
    val latestUpdate by rememberUpdatedState(update)
    fun commitLargeEdit(before: RpWorld, after: RpWorld) {
        if (busy) return
        busy = true
        scope.launch {
            importError = null
            try {
                withContext(Dispatchers.Default) { after.validateStorage() }
                if (latestBook == before) latestUpdate(after)
                else importError = "世界书草稿已改变，未覆盖新选择，请重新编辑。"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { importError = e.message?.take(240) ?: "保存失败，原草稿保留" }
            finally { busy = false }
        }
    }
    // Title and switch share one row. All less-frequent actions are in a compact menu.
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(book?.source ?: "尚未绑定世界书", style = MaterialTheme.typography.titleSmallEmphasized,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            book?.let { Text("${it.rows.size} 条 · 最近 ${it.scanDepth} 条对白", style = MaterialTheme.typography.bodySmall) }
        }
        if (book != null) {
            Switch(checked = book.enabled, onCheckedChange = { update(book.copy(enabled = it)) }, enabled = !busy,
                modifier = Modifier.semantics { contentDescription = "启用世界书" })
        }
        Box {
            TextButton(onClick = { bookMenu = true }, enabled = !busy) { Text(if (book == null) "绑定" else "更多") }
            DropdownMenu(expanded = bookMenu, onDismissRequest = { bookMenu = false }) {
                DropdownMenuItem(text = { Text(if (book == null) "导入世界书" else "更换世界书") }, onClick = {
                    bookMenu = false
                    launcher.launch(arrayOf("*/*"))
                })
                config.card?.let { card -> card.embeddedBook?.let { json ->
                    DropdownMenuItem(text = { Text("读取卡内世界书") }, onClick = {
                        bookMenu = false
                        load(cardBound = true) { WorldImporter.parseForBinding(json, "内嵌 · ${card.profile.character}") to "所选角色卡的内嵌世界书；其他附件不导入。" }
                    })
                } }
                if (book != null) {
                    DropdownMenuItem(text = { Text("长按排序词条") }, enabled = book.rows.size > 1, onClick = {
                        bookMenu = false
                        reorderBasis = book
                    })
                    DropdownMenuItem(text = { Text(stringResource(R.string.rp_world_limits)) }, onClick = { bookMenu = false; limits = true })
                    DropdownMenuItem(text = { Text("解绑") }, onClick = { bookMenu = false; update(null) })
                }
            }
        }
    }
    book?.let {
        Text(it.budgetLabel(worldContextTokens), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { expanded = !expanded }, enabled = !busy) { Text(if (expanded) "收起词条" else "查看 ${it.rows.size} 条词条") }
    }
    if (book == null) Text(stringResource(R.string.rp_world_storage_help), style = MaterialTheme.typography.bodySmall)
    importError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    pending?.let { review ->
        val (report, summary) = review.value
        AlertDialog(
            onDismissRequest = { review.cancel(); pending = null },
            title = { Text("世界书 · 共 ${report.book.rows.size + report.skipped.size} 条") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(summary)
                        Text("${report.book.source} · 保留 ${report.book.rows.size} 条可用资料，${report.skipped.size} 条不支持。扫描 ${report.book.maxSteps} 次。")
                        Text(report.book.budgetLabel(worldContextTokens))
                        Text(stringResource(R.string.rp_world_storage_help))
                        Text("确认后替换草稿中的世界书；本次预算不会截断或删除已导入内容。")
                        Text(stringResource(R.string.rp_world_help))
                    }
                    itemsIndexed(report.book.diagnostics) { _, reason -> Text(reason, color = MaterialTheme.colorScheme.error) }
                    itemsIndexed(report.book.rows) { _, row ->
                        Text("${row.name} · ${row.placement()} · ${if (!row.enabled) "关闭" else if (row.constant) "常驻" else row.keys.take(4).joinToString { it.take(80) } + if (row.keys.size > 4) " +${row.keys.size - 4}" else ""}\n${row.text.take(400)}${if (row.text.length > 400) "…（全文保留）" else ""}")
                    }
                }
            },
            confirmButton = { TextButton(enabled = report.book.rows.isNotEmpty(), onClick = {
                if (pending === review) {
                    pending = null
                    if (review.consume(latest) == null) importError = "草稿已改变，请重新选择世界书"
                    else { update(report.book); page = 0; expanded = true }
                }
            }) { Text("确认绑定草稿") } },
            dismissButton = { TextButton(onClick = { review.cancel(); pending = null }) { Text("取消") } },
        )
    }
    reorderBasis?.let { basis ->
        RpWorldReorderDialog(basis, onDismiss = { reorderBasis = null }) { order ->
            reorderBasis = null
            if (latestBook == basis) latestUpdate(basis.copy(rows = order.map { basis.rows[it] }))
            else importError = "世界书草稿已改变，未应用排序；请重新打开排序。"
        }
    }
    if (book != null && limits) {
        WorldSettings(book, null, worldContextTokens, { limits = false }) { update(it); limits = false }
    }
    if (book != null && expanded) {
        fun move(index: Int, offset: Int) {
            update(book.copy(rows = book.rows.toMutableList().apply { add(index + offset, removeAt(index)) }))
        }
        fun replace(index: Int, row: WorldRow) {
            val after = book.copy(rows = book.rows.toMutableList().apply { set(index, row) })
            val old = book.rows[index]
            if (old.text != row.text || old.keys != row.keys || old.secondaryKeys != row.secondaryKeys)
                commitLargeEdit(book, after)
            else update(after)
        }
        val pageCount = worldEditorPageCount(book.rows.size)
        val shownPage = page.coerceIn(0, pageCount - 1)
        // No nested vertical LazyColumn: RP settings/HybridDialog owns scrolling.
        // Paging keeps a 20,000-entry book bounded and still allows every entry to be reached.
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (pageCount > 1) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { page = shownPage - 1; onPageChange() }, enabled = shownPage > 0 && !busy) { Text("上一页") }
                    TextButton(onClick = { jump = true }, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Text("${shownPage + 1}/$pageCount", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { page = shownPage + 1; onPageChange() }, enabled = shownPage + 1 < pageCount && !busy) { Text("下一页") }
                }
            }
            worldEditorPageRows(book.rows.size, shownPage).forEach { i ->
                val row = book.rows[i]
                key(i, row.name) {
                    var menu by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(row.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${row.placement()} · ${if (row.constant) "常驻" else row.keys.take(4).joinToString { it.take(80) } + if (row.keys.size > 4) " +${row.keys.size - 4}" else ""}",
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(row.text.take(100), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Switch(checked = row.enabled, onCheckedChange = { update(book.withWorldRowEnabled(i, it)) }, enabled = !busy,
                            modifier = Modifier.semantics { contentDescription = "启用词条 ${row.name}" })
                        Box {
                            TextButton(onClick = { menu = true }, enabled = !busy,
                                modifier = Modifier.semantics { contentDescription = "词条 ${row.name} 更多操作" }) { Text("⋯") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.rp_world_rules)) }, onClick = { menu = false; rules = i })
                                DropdownMenuItem(text = { Text("编辑") }, onClick = { menu = false; editing = i })
                                DropdownMenuItem(text = { Text("上移") }, enabled = i > 0, onClick = { menu = false; move(i, -1) })
                                DropdownMenuItem(text = { Text("下移") }, enabled = i < book.rows.lastIndex, onClick = { menu = false; move(i, 1) })
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
            if (pageCount > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { page = shownPage + 1; onPageChange() }, enabled = shownPage + 1 < pageCount && !busy) { Text("下一页") }
            }
        }
        if (jump) {
            var target by remember { mutableStateOf((shownPage + 1).toString()) }
            AlertDialog(onDismissRequest = { jump = false }, title = { Text("跳转词条页") }, text = {
                OutlinedTextField(value = target, onValueChange = { if (it.length <= 5 && it.all(Char::isDigit)) target = it },
                    singleLine = true, label = { Text("页码 1–$pageCount") })
            }, confirmButton = {
                TextButton(enabled = target.toIntOrNull()?.let { it in 1..pageCount } == true, onClick = {
                    page = target.toInt() - 1; jump = false; onPageChange()
                }) { Text("跳转") }
            }, dismissButton = { TextButton(onClick = { jump = false }) { Text("取消") } })
        }
        rules?.takeIf { it in book.rows.indices }?.let { index ->
            WorldSettings(book, index, worldContextTokens, { rules = null }) {
                if (it.rows[index].secondaryKeys != book.rows[index].secondaryKeys) commitLargeEdit(book, it)
                else update(it)
                rules = null
            }
        }
        editing?.takeIf { it in book.rows.indices }?.let { i ->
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
                        item { OutlinedTextField(keywords, { keywords = it }, label = { Text(stringResource(R.string.rp_world_keys_edit)) }, maxLines = 4) }
                        item { OutlinedTextField(content, { content = it }, label = { Text(stringResource(R.string.rp_world_text_edit)) }, maxLines = 8) }
                    }
                },
                confirmButton = { TextButton(enabled = content.isNotBlank() && content.length <= WorldResources.MAX_STORED_TEXT_CHARS && (constant || keys.isNotEmpty()) &&
                    keys.size <= WorldResources.MAX_KEYS_PER_ROW && keys.all { it.length <= WorldResources.MAX_KEY_CHARS },
                    onClick = {
                        replace(i, row.copy(text = content, keys = keys, constant = constant))
                        editing = null
                    }) { Text("完成") } },
                dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } },
            )
        }
    }
}

@Composable
private fun RpWorld.budgetLabel(worldContextTokens: Int?): String = when (budgetMode) {
    WorldBudgetMode.LEGACY -> stringResource(R.string.rp_world_budget_legacy_summary, characterBudget, entryBudget)
    WorldBudgetMode.FIXED_TOKENS, WorldBudgetMode.CONTEXT_PERCENT -> {
        val effective = activationBudget(worldContextTokens)
        if (effective?.tokens == null) stringResource(R.string.rp_world_budget_unknown)
        else stringResource(R.string.rp_world_budget_effective, effective.tokens,
            effective.modelInputWindow ?: 0, maxActiveEntries?.toString() ?: stringResource(R.string.rp_world_all_entries))
    }
}

@Composable
private fun WorldRow.placement(): String = when (anchor) {
    WorldAnchor.NOTE_TOP -> "作者注前"
    WorldAnchor.NOTE_BOTTOM -> "作者注后"
    WorldAnchor.EXAMPLE_TOP -> "示例前"
    WorldAnchor.EXAMPLE_BOTTOM -> "示例后"
    WorldAnchor.OUTLET -> "出口 · $outlet"
    WorldAnchor.CHARACTER -> if (depth == null) {
        stringResource(if (before) R.string.rp_world_before else R.string.rp_world_after)
    } else "@$depth ${listOf("system", "user", "assistant").getOrNull(role)}"
}

private data class WorldNumber(val label: Int, val initial: Int?, val range: IntRange, val optional: Boolean = false)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorldSettings(book: RpWorld, index: Int?, worldContextTokens: Int?, dismiss: () -> Unit, save: (RpWorld) -> Unit) {
    val row = index?.let { book.rows[it] }
    var mode by remember(book, index) { mutableStateOf(book.budgetMode) }
    var overflowAlert by remember(book, index) { mutableStateOf(book.overflowAlert) }
    val numbers = remember(book, index) {
        if (row == null) listOf(
            WorldNumber(R.string.rp_world_steps, book.maxSteps, 1..8),
            WorldNumber(R.string.rp_world_scan, book.scanDepth, 1..64),
            WorldNumber(R.string.rp_world_chars, book.characterBudget, 0..32000),
            WorldNumber(R.string.rp_world_tokens, book.tokenBudget, 0..Int.MAX_VALUE, true),
            WorldNumber(R.string.rp_world_entries, book.entryBudget, 0..WorldResources.MAX_STORED_ENTRIES),
            WorldNumber(R.string.rp_world_percent, book.contextPercent, 0..100),
            WorldNumber(R.string.rp_world_active_entries, book.maxActiveEntries, 0..WorldResources.MAX_STORED_ENTRIES, true),
        ) else listOf(
            WorldNumber(R.string.rp_world_probability, row.probability, 0..100),
            WorldNumber(R.string.rp_world_sticky, row.sticky, 0..256),
            WorldNumber(R.string.rp_world_cooldown, row.cooldown, 0..256),
            WorldNumber(R.string.rp_world_delay, row.delay, 0..Int.MAX_VALUE),
            WorldNumber(R.string.rp_world_priority, row.priority, Int.MIN_VALUE..Int.MAX_VALUE),
            WorldNumber(R.string.rp_world_order, row.insertionOrder, Int.MIN_VALUE..Int.MAX_VALUE),
            WorldNumber(R.string.rp_world_depth, row.depth, 0..10000, true),
            WorldNumber(R.string.rp_world_inherit, row.scanDepth, 0..64, true),
            WorldNumber(R.string.rp_world_weight, row.groupWeight, 1..10000),
        )
    }
    val values = remember(numbers) {
        mutableStateMapOf<Int, String>().apply {
            numbers.forEach { put(it.label, it.initial?.toString().orEmpty()) }
        }
    }
    val visibleNumbers = numbers.filter { field ->
        if (row != null) field.label != R.string.rp_world_depth || row.anchor == WorldAnchor.CHARACTER else when (field.label) {
            R.string.rp_world_chars, R.string.rp_world_entries -> mode == WorldBudgetMode.LEGACY
            R.string.rp_world_percent -> mode == WorldBudgetMode.CONTEXT_PERCENT
            R.string.rp_world_active_entries -> mode != WorldBudgetMode.LEGACY
            else -> true
        }
    }
    fun valid(field: WorldNumber): Boolean {
        val input = values.getValue(field.label)
        val optional = field.optional && !(field.label == R.string.rp_world_tokens && mode == WorldBudgetMode.FIXED_TOKENS)
        return (optional && input.isEmpty()) || input.toIntOrNull()?.let { it in field.range } == true
    }
    var draft by remember(row) { mutableStateOf(row) }
    var secondary by remember(row) { mutableStateOf(row?.secondaryKeys.orEmpty().joinToString("\n")) }
    val words = secondary.lines().map { it.trim() }.filter { it.isNotEmpty() }
    var minimum by remember(book) { mutableStateOf(book.minActivations.toString()) }
    var minimumDepth by remember(book) { mutableStateOf(book.minActivationsDepthMax.toString()) }
    val validMinimum = minimum.toIntOrNull()?.let { it in 0..WorldResources.MAX_STORED_ENTRIES } == true &&
        minimumDepth.toIntOrNull()?.let { it in 0..64 } == true
    val edit = draft
    val validKeys = words.size <= WorldResources.MAX_KEYS_PER_ROW && words.all { it.length <= WorldResources.MAX_KEY_CHARS }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(row?.name ?: stringResource(R.string.rp_world_limits)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text(stringResource(R.string.rp_world_help), style = MaterialTheme.typography.bodySmall) }
                if (edit == null) item {
                    FlowRow {
                        listOf(
                            WorldBudgetMode.CONTEXT_PERCENT to R.string.rp_world_mode_percent,
                            WorldBudgetMode.FIXED_TOKENS to R.string.rp_world_mode_fixed,
                            WorldBudgetMode.LEGACY to R.string.rp_world_mode_legacy,
                        ).forEach { (value, label) ->
                            FilterChip(mode == value, { mode = value }, { Text(stringResource(label)) })
                        }
                    }
                    Text(stringResource(R.string.rp_world_budget_help), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(minimum, { minimum = it }, singleLine = true,
                        label = { Text("最低激活数（0 关闭）") }, isError = !validMinimum)
                    OutlinedTextField(minimumDepth, { minimumDepth = it }, singleLine = true,
                        label = { Text("补扫深度限制（0 自动）") }, isError = !validMinimum)
                    val prospective = book.copy(
                        budgetMode = mode,
                        contextPercent = values[R.string.rp_world_percent]?.toIntOrNull() ?: book.contextPercent,
                        tokenBudget = values[R.string.rp_world_tokens]?.toIntOrNull(),
                        maxActiveEntries = values[R.string.rp_world_active_entries]?.toIntOrNull(),
                    )
                    Text(prospective.budgetLabel(worldContextTokens))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.rp_world_overflow_alert))
                        Switch(overflowAlert, { overflowAlert = it })
                    }
                }
                if (edit != null) {
                    item {
                        if (edit.decorator.isNotEmpty()) Text(edit.decorator)
                        if (edit.scanSources.isNotEmpty()) Text("额外扫描 · " + edit.scanSources.joinToString())
                        if (edit.triggers.isNotEmpty()) Text("生成类型 · " + edit.triggers.joinToString().take(200))
                        if (edit.filters.isNotEmpty()) Text("身份筛选 · " + edit.filters.take(8).joinToString {
                            "${it.type} ${it.state} ${it.name.take(64)}"
                        })
                        OutlinedTextField(secondary, { secondary = it }, isError = !validKeys, maxLines = 4,
                            label = { Text(stringResource(R.string.rp_world_secondary)) })
                        FlowRow {
                            listOf("AND ANY", "NOT ALL", "NOT ANY", "AND ALL").forEachIndexed { i, name ->
                                FilterChip(edit.selectiveLogic == i, { draft = edit.copy(selectiveLogic = i) }, { Text(name) })
                            }
                            FilterChip(edit.wholeWords, { draft = edit.copy(wholeWords = !edit.wholeWords) }, { Text("全词") })
                            FilterChip(edit.groupScoring, { draft = edit.copy(groupScoring = !edit.groupScoring) }, { Text("分组评分") })
                            FilterChip(edit.ignoreBudget, { draft = edit.copy(ignoreBudget = !edit.ignoreBudget) }, { Text("忽略条目 token 预算") })
                            FilterChip(edit.caseSensitive, { draft = edit.copy(caseSensitive = !edit.caseSensitive) },
                                { Text(stringResource(R.string.rp_world_sensitive)) })
                        }
                    }
                }
                itemsIndexed(visibleNumbers) { _, field ->
                    val label = if (field.label == R.string.rp_world_tokens) when (mode) {
                        WorldBudgetMode.FIXED_TOKENS -> R.string.rp_world_token_fixed
                        WorldBudgetMode.CONTEXT_PERCENT -> R.string.rp_world_token_cap
                        else -> field.label
                    } else field.label
                    OutlinedTextField(values.getValue(field.label), { values[field.label] = it }, singleLine = true, isError = !valid(field),
                        label = { Text(stringResource(label)) },
                        supportingText = { if (!valid(field)) Text(field.range.toString()) })
                }
                if (edit != null) {
                    item {
                        FlowRow {
                            if (edit.anchor != WorldAnchor.CHARACTER) {
                                Text(edit.placement())
                            } else if (values.getValue(R.string.rp_world_depth).isEmpty()) {
                                FilterChip(edit.before, { draft = edit.copy(before = true) }, { Text(stringResource(R.string.rp_world_before)) })
                                FilterChip(!edit.before, { draft = edit.copy(before = false) }, { Text(stringResource(R.string.rp_world_after)) })
                            } else listOf("system", "user", "assistant").forEachIndexed { i, name ->
                                FilterChip(edit.role == i, { draft = edit.copy(role = i) }, { Text(name) })
                            }
                        }
                        OutlinedTextField(edit.group, { if (it.length <= 512 && it.count { c -> c == ',' } < 32) draft = edit.copy(group = it) },
                            singleLine = true, label = { Text(stringResource(R.string.rp_world_group)) })
                        FlowRow {
                            FilterChip(edit.groupOverride, { draft = edit.copy(groupOverride = !edit.groupOverride) },
                                { Text(stringResource(R.string.rp_world_override)) })
                            FilterChip(edit.excludeRecursion, {
                                draft = edit.copy(excludeRecursion = !edit.excludeRecursion, delayUntilRecursion = false)
                            }, { Text(stringResource(R.string.rp_world_exclude)) })
                            FilterChip(edit.delayUntilRecursion, {
                                draft = edit.copy(delayUntilRecursion = !edit.delayUntilRecursion, excludeRecursion = false)
                            }, { Text(stringResource(R.string.rp_world_recursive)) })
                            FilterChip(edit.preventRecursion, { draft = edit.copy(preventRecursion = !edit.preventRecursion) },
                                { Text(stringResource(R.string.rp_world_prevent)) })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = validMinimum && validKeys && visibleNumbers.all(::valid), onClick = {
                fun value(label: Int) = values.getValue(label).toInt()
                if (edit == null) {
                    save(book.copy(
                        minActivations = minimum.toInt(),
                        minActivationsDepthMax = minimumDepth.toInt(),
                        maxSteps = value(R.string.rp_world_steps),
                        scanDepth = value(R.string.rp_world_scan),
                        characterBudget = values[R.string.rp_world_chars]?.toIntOrNull()?.takeIf { it in 0..32000 } ?: book.characterBudget,
                        tokenBudget = values[R.string.rp_world_tokens]?.toIntOrNull(),
                        entryBudget = values[R.string.rp_world_entries]?.toIntOrNull()?.takeIf { it in 0..WorldResources.MAX_STORED_ENTRIES } ?: book.entryBudget,
                        budgetMode = mode,
                        contextPercent = values[R.string.rp_world_percent]?.toIntOrNull()?.takeIf { it in 0..100 } ?: book.contextPercent,
                        maxActiveEntries = values[R.string.rp_world_active_entries]?.toIntOrNull()?.takeIf { it in 0..WorldResources.MAX_STORED_ENTRIES },
                        overflowAlert = overflowAlert))
                } else {
                    val changed = edit.copy(
                        secondaryKeys = words, probability = value(R.string.rp_world_probability),
                        sticky = value(R.string.rp_world_sticky),
                        cooldown = value(R.string.rp_world_cooldown),
                        delay = value(R.string.rp_world_delay), priority = value(R.string.rp_world_priority),
                        insertionOrder = value(R.string.rp_world_order),
                        depth = values[R.string.rp_world_depth]?.toIntOrNull(),
                        scanDepth = values[R.string.rp_world_inherit]?.toIntOrNull(),
                        groupWeight = value(R.string.rp_world_weight), group = edit.group.trim())
                    save(book.copy(rows = book.rows.toMutableList().apply { set(checkNotNull(index), changed) }))
                }
            }) { Text("完成") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}
