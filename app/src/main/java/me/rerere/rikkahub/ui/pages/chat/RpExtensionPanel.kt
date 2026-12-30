package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import me.rerere.rikkahub.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.rp.*

@Composable
private fun ToggleRow(label: String, active: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = active, onCheckedChange = change)
    }
}

@Composable
internal fun RpExtensionPanel(config: RpConfig, pick: Boolean, picked: () -> Unit, allowTavernScripts: Boolean = true,
    beautyOnly: Boolean = false, conversationId: String? = null, supportsAskUser: Boolean = false,
    update: (RpExtensions) -> Unit) {
    val ext = config.extensions
    val latestConfig by rememberUpdatedState(config)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<RpExtensions?>(null) }
    var pendingBefore by remember { mutableStateOf<RpConfig?>(null) }
    var report by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    fun review(preferAttachment: Boolean = false, get: () -> JsonElement) {
        if (loading) return
        loading = true
        val before = config
        pending = null
        pendingBefore = null
        report = ""
        scope.launch {
            try {
                val (next, info) = withContext(Dispatchers.Default) {
                    val input = get()
                    val preflight = RpImportPreflight.inspect(input)
                    preflight.requireSelection(if (beautyOnly) RpImportPreflight.Kind.REGEX else RpImportPreflight.Kind.REPLIES)
                    if (!beautyOnly) {
                        val result = RpExtensionImporter.replies(input.jsonObject)
                        require(result.accepted.isNotEmpty()) { "没有可用的纯文本回复，命令不执行。" }
                        ext.copy(repliesEnabled = true, replies = result.accepted) to
                            (preflight.describe() + "\n将替换快捷回复，共 " + result.accepted.size + " 条。\n" + result.issues.joinToString("\n"))
                    } else {
                        val result = when {
                            input is JsonArray -> RpExtensionImporter.rules(input, readOnlyProjection = true)
                            preferAttachment && input is JsonObject && preflight.attachments.any { it.kind == RpImportPreflight.Kind.REGEX } ->
                                RpExtensionImporter.fromSource(input, readOnlyProjection = true)
                            input is JsonObject && "findRegex" in input -> RpExtensionImporter.rules(JsonArray(listOf(input)), readOnlyProjection = true)
                            input is JsonObject && input["data"] is JsonObject && input["regex_scripts"] is JsonArray ->
                                RpExtensionImporter.rules(input["regex_scripts"] as JsonArray, readOnlyProjection = true)
                            else -> RpExtensionImporter.fromSource(input.jsonObject, readOnlyProjection = true)
                        }
                        val rules = result.accepted
                        require(rules.isNotEmpty()) { result.issues.joinToString("\n").ifBlank { "未发现可适配的正则。" } }
                        val choices = rules.any { it.enabled && it.choiceTemplate }
                        ext.replaceReviewedRules(result) to buildString {
                            appendLine(preflight.describe())
                            appendLine("共 ${rules.size} 条，启用 ${rules.count { it.enabled }} 条。")
                            if (ext.rules.isEmpty() || RpRegexLimits.canAppend(ext.rules, rules)) {
                                appendLine("可替换当前规则，已有规则时也可在其后追加。")
                            } else {
                                appendLine("追加不可用：合并后将超过 ${RpRegexLimits.MAX_REGISTRY_RULES} 条规则或 ${RpRegexLimits.MAX_REQUEST_RULES} 条请求规则的预算。可取消后删减已有规则，或明确选择替换。")
                            }
                            if (rules.any { it.staticHtml }) appendLine("HTML/CSS/SVG 美化只用于本机显示。含脚本的大型互动模板仅保留已审核源，需在楼层再次确认才能启动隔离浏览器；不会自动联网。")
                            if (rules.any { it.extendedVisual }) appendLine("高级显示正则将由限时 ECMAScript 匹配器运行；不兼容或超时会保留原文并报告。")
                            if (choices) appendLine(if (rules.first { it.enabled && it.choiceTemplate }.choiceDraft)
                                "点选剧情只填入输入框。" else "点选剧情会按模板写入并立即请求续写。")
                            appendLine("请求规则会改变发给模型的正文，不改原存档。")
                            rules.forEach { appendLine((if (it.enabled) "✓ " else "○ ") + it.name) }
                            result.issues.forEach { appendLine(it) }
                        }
                    }
                }
                if (latestConfig == before) {
                    pending = next
                    pendingBefore = before
                    report = info
                } else report = "草稿已改变，请重新选择资源"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { report = e.message.orEmpty().ifBlank { "无法读取文件" }.take(1200) }
            finally { loading = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) review {
            val bytes = context.contentResolver.openInputStream(uri)?.use { RpCardImporter.readBounded(it, RpImporter.MAX_SMALL_RESOURCE_BYTES) }
                ?: error("文件不可读")
            RpImportPreflight.parse(bytes.decodeToString(throwOnInvalidSequence = true))
        }
    }
    LaunchedEffect(pick) {
        if (pick) {
            picked()
            picker.launch(arrayOf("*/*"))
        }
    }
    val names = remember(config.preset?.entries) {
        val key = Regex("""\{\{xbgetvar::([^{}]{1,128})\}\}""", RegexOption.IGNORE_CASE)
        config.preset?.entries.orEmpty().asSequence().flatMap { key.findAll(it.content) }
            .map { it.groupValues[1].trim() }.filter { it.isNotBlank() }.distinct().take(32).toList()
    }
    var showBindings by remember { mutableStateOf(false) }
    var sample by remember { mutableStateOf("") }
    var sampleOutput by remember(config, sample) { mutableStateOf<RpView?>(null) }
    Column {
        if (!beautyOnly) {
        if (allowTavernScripts) RpTavernPanel(config, update, conversationId)
        ToggleRow("互动 HTML · 点击可发送并续写", ext.interactiveHtml) { update(ext.copy(interactiveHtml = it)) }
        if (ext.interactiveHtml) Text("只有原始、完整的 HTML 代码围栏可以手动打开隔离互动预览；静态美化规则不能执行脚本。",
            style = MaterialTheme.typography.bodySmall)
        if (conversationId != null) {
            val approved = ext.askUserConversation == conversationId
            ToggleRow("允许本会话原生询问用户", approved) { enabled ->
                update(ext.copy(askUserConversation = conversationId.takeIf { enabled }))
            }
            Text(when {
                !config.enabled -> "RP 未启用：此授权无效。"
                !approved -> "剧情隔离中，当前会话未授权询问用户。"
                !supportsAskUser -> "当前模型不支持这项工具或处于持续推理模式。"
                else -> "仅提供询问用户；是否实际调用由模型决定。不授权 MCP、文件或工作区。"
            }, style = MaterialTheme.typography.bodySmall)
        }
        config.preset?.sampling()?.let { params ->
            ToggleRow("使用预设采样参数", ext.presetSampling) { update(ext.copy(presetSampling = it)) }
            Text(listOfNotNull(params.temperature?.let { "温度 $it" }, params.topP?.let { "Top P $it" },
                params.maxTokens?.let { "最多 $it tokens（受助手上限约束）" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
        }
        ToggleRow("快捷回复", ext.repliesEnabled) { update(ext.copy(repliesEnabled = it)) }
        }
        if (beautyOnly) {
        Text("RP 美化", style = MaterialTheme.typography.titleMedium)
        Text("导入酒馆预设、角色卡或独立规则的美化；只修改显示的正则不会改写原消息或发给模型。保存后仅对当前 RP 生效。",
            style = MaterialTheme.typography.bodySmall)
        val enabledCards = ext.rules.count { it.enabled && it.staticHtml }
        Text(when {
            !config.enabled -> "RP 未开启，保存后聊天中不会显示美化"
            ext.rules.isEmpty() -> "未导入规则。已有预设可点下方「应用预设自带美化」，再保存。"
            !ext.rulesEnabled || !ext.visualRulesEnabled -> "美化已暂停，请检查正则和排版开关"
            else -> "排版已开启 · 启用 $enabledCards 条静态美化，回复完成后匹配"
        }, style = MaterialTheme.typography.bodySmall)
        ToggleRow(stringResource(R.string.rp_native_status), ext.statusEnabled) { update(ext.copy(statusEnabled = it)) }
        ToggleRow(stringResource(R.string.rp_native_choices), ext.choicesEnabled) { update(ext.copy(choicesEnabled = it)) }
        if (ext.choicesEnabled) {
            Text(stringResource(R.string.rp_native_help), style = MaterialTheme.typography.bodySmall)
            Text("""<choices>["Go","Wait"]</choices>""", style = MaterialTheme.typography.bodySmall)
        }
        if (ext.statusEnabled) Text("<status>HP: 7/10</status>", style = MaterialTheme.typography.bodySmall)
        ToggleRow("启用正则（含请求过滤）", ext.rulesEnabled) { update(ext.copy(rulesEnabled = it)) }
        ToggleRow("启用排版美化（仅显示）", ext.visualRulesEnabled) { update(ext.copy(visualRulesEnabled = it)) }
        ToggleRow("直接显示 HTML / SVG（仅已完成的助手消息）", ext.directMarkup) { update(ext.copy(directMarkup = it)) }
        Text("静态 HTML/CSS/SVG 不执行 JS；已审核互动模板可在楼层单独信任后以真实浏览器运行。请求过滤规则需要本次明确审核，浏览器不自动授予请求权限。", style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = !loading, onClick = { picker.launch(arrayOf("*/*")) }) { Text("导入正则 JSON") }
        config.preset?.let { preset ->
            TextButton(enabled = !loading, onClick = {
                loading = true
                scope.launch {
                    try {
                        val cards = withContext(Dispatchers.Default) { ext.withPresetCards(preset.source) }
                        // A stale asynchronous result must never overwrite edits made while parsing.
                        pending = null
                        if (latestConfig == config) {
                            update(cards)
                            val active = cards.rules.count { it.staticHtml && it.enabled }
                            report = buildString {
                                append("本次应用后共 ${cards.rules.size} 条规则，当前 $active 条静态美化已选。保留其他已登记来源；")
                                append(if (!cards.rulesEnabled || !cards.visualRulesEnabled) "美化总开关仍暂停，请按需开启并保存。" else "保存后回复完成时自动匹配。")
                                cards.ruleImportIssues.forEach { append("\n" + it) }
                            }
                        } else report = "设置已改变，请重新补入"
                    } finally { loading = false }
                }
            }) { Text("应用预设自带美化") }
            TextButton(enabled = !loading, onClick = { review(preferAttachment = true) { preset.source } }) { Text("从当前预设读取规则") }
        }
        config.card?.let { card ->
            TextButton(enabled = !loading, onClick = { review(preferAttachment = true) { card.source } }) { Text("从角色卡读取规则") }
        }
        if (ext.ruleImportIssues.isNotEmpty()) TextButton(onClick = {
            report = ext.ruleImportIssues.joinToString("\n")
        }) { Text("兼容性报告 · " + ext.ruleImportIssues.size + " 项") }
        OutlinedTextField(value = sample, onValueChange = { if (it.length <= 65536) sample = it },
            label = { Text("粘贴一段文字 / HTML / SVG 试排版") }, modifier = Modifier.fillMaxWidth(), maxLines = 8)
        TextButton(enabled = !loading && sample.isNotBlank(), onClick = {
            scope.launch {
                val view = withContext(Dispatchers.Default) {
                    val parsed = RpExtensionEngine.viewCompatible(config.copy(enabled = true), sample)
                    if (ext.directMarkup) runCatching { parsed.copy(text = RpStaticBeauty.directMarkdown(parsed.text)) }.getOrDefault(parsed)
                    else parsed
                }
                sampleOutput = view
            }
        }) { Text("本地预览（不请求模型）") }
        sampleOutput?.let { preview ->
            CompositionLocalProvider(LocalStaticRpBeauty provides true, LocalDirectRpMarkup provides ext.directMarkup,
                me.rerere.rikkahub.ui.components.richtext.LocalRpReadableMarkup provides true) {
                me.rerere.rikkahub.ui.components.richtext.MarkdownBlock(content = preview.text)
            }
            preview.status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            preview.warnings.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        if (ext.rules.isNotEmpty()) Text(
            "已导入 " + ext.rules.size + " 条 · 启用 " + ext.rules.count { it.enabled } + " 条 · HTML/CSS " + ext.rules.count { it.staticHtml } + " 条",
            style = MaterialTheme.typography.labelMedium,
        )
        }
        if (!beautyOnly) TextButton(enabled = !loading, onClick = { picker.launch(arrayOf("*/*")) }) { Text("导入快捷回复") }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!beautyOnly && names.isNotEmpty()) {
            TextButton(onClick = { showBindings = !showBindings }) {
                Text(if (showBindings) "收起扩展变量" else "扩展变量 · " + names.size)
            }
            if (showBindings) {
                Text("手动填写 xbgetvar 的值。仅用于当前配置，不会自动运行外部插件。", style = MaterialTheme.typography.bodySmall)
                names.forEach { name ->
                    OutlinedTextField(value = ext.bindings[name].orEmpty(), onValueChange = {
                        if (it.length <= 8192) update(ext.copy(bindings = if (it.isEmpty()) ext.bindings - name
                            else ext.bindings + (name to it)))
                    }, label = { Text(name) }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
                }
            }
        }
        if (beautyOnly) ext.rules.forEachIndexed { index, rule ->
            val type = if (rule.staticHtml) "HTML/CSS" else if (rule.display && rule.request) "显示＋请求" else if (rule.request) "请求" else "显示"
            ToggleRow(rule.name.ifBlank { "规则 ${index + 1}" } + " · " + type, rule.enabled) { enable ->
                val changed = ext.rules.mapIndexed { i, old ->
                    when {
                        i == index -> old.copy(enabled = enable)
                        rule.choiceTemplate && enable && old.choiceTemplate -> old.copy(enabled = false)
                        else -> old
                    }
                }
                update(ext.copy(rules = changed, choicesEnabled = if (rule.choiceTemplate) enable else ext.choicesEnabled))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                fun move(to: Int) {
                    val next = ext.rules.toMutableList()
                    next.add(to, next.removeAt(index))
                    update(ext.copy(rules = next))
                }
                TextButton(enabled = index > 0, onClick = { move(index - 1) }) { Text("上移") }
                TextButton(enabled = index < ext.rules.lastIndex, onClick = { move(index + 1) }) { Text("下移") }
            }
        }
        if (beautyOnly && ext.rules.isNotEmpty()) TextButton(onClick = {
            update(ext.copy(rules = emptyList(), rulesEnabled = false, ruleImportIssues = emptyList(), choicesEnabled = false))
        }) { Text("移除规则") }
        if (!beautyOnly && ext.replies.isNotEmpty()) TextButton(onClick = {
            update(ext.copy(replies = emptyList(), repliesEnabled = false))
        }) { Text("移除快捷回复") }
    }
    if (report.isNotBlank()) AlertDialog(
        onDismissRequest = { report = ""; pending = null; pendingBefore = null },
        title = { Text("导入检查") },
        text = { Text(report, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { pending?.let { value ->
            Row {
                if (beautyOnly && ext.rules.isNotEmpty() && RpRegexLimits.canAppend(ext.rules, value.rules)) {
                    TextButton(onClick = {
                        if (pending === value && latestConfig == pendingBefore) {
                        pending = null
                        val merged = (ext.rules + value.rules).distinctBy {
                            it.copy(enabled = false, autoVisualSource = null)
                        }
                        // Keep explicitly imported choice behavior and at most one active choice.
                        var hasChoice = false
                        val normalized = merged.map {
                            if (!it.choiceTemplate || !it.enabled) it
                            else if (hasChoice) it.copy(enabled = false)
                            else { hasChoice = true; it }
                        }
                        update(value.copy(rules = normalized, choicesEnabled = hasChoice,
                            visualRulesEnabled = ext.visualRulesEnabled,
                            ruleImportIssues = (ext.ruleImportIssues + value.ruleImportIssues).distinct().take(RpRegexLimits.MAX_REGISTRY_RULES * 2)))
                        report = ""
                        } else if (pending === value) { pending = null; report = "草稿已改变，请重新导入" }
                        if (pending == null) pendingBefore = null
                    }) { Text("追加") }
                }
                TextButton(onClick = {
                    if (pending === value && latestConfig == pendingBefore) {
                        pending = null
                        update(value)
                        report = ""
                    } else if (pending === value) { pending = null; report = "草稿已改变，请重新导入" }
                    if (pending == null) pendingBefore = null
                }) { Text(if (beautyOnly) "替换" else "应用到草稿") }
            }
        } },
        dismissButton = { TextButton(onClick = { report = ""; pending = null; pendingBefore = null }) { Text("关闭") } }
    )
}
