package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
internal fun RpExtensionPanel(config: RpConfig, autoReview: Boolean, reviewed: () -> Unit,
    pick: Boolean, picked: () -> Unit, allowTavernScripts: Boolean = true, update: (RpExtensions) -> Unit) {
    val ext = config.extensions
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<RpExtensions?>(null) }
    var report by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    fun review(get: () -> JsonElement) {
        if (loading) return
        loading = true
        scope.launch {
            try {
                val (next, info) = withContext(Dispatchers.Default) {
                    val input = get()
                    if (input is JsonObject && input["qrList"] != null) {
                        val result = RpExtensionImporter.replies(input)
                        require(result.accepted.isNotEmpty()) { "没有可用的纯文本回复，命令不执行。" }
                        ext.copy(repliesEnabled = true, replies = result.accepted) to
                            ("将替换快捷回复，共 " + result.accepted.size + " 条。\n" + result.issues.joinToString("\n"))
                    } else {
                        val result = when {
                            input is JsonArray -> RpExtensionImporter.rules(input)
                            input is JsonObject && "findRegex" in input -> RpExtensionImporter.rules(JsonArray(listOf(input)))
                            else -> RpExtensionImporter.fromSource(input.jsonObject)
                        }
                        val rules = result.accepted
                        require(rules.isNotEmpty()) { result.issues.joinToString("\n").ifBlank { "未发现可适配的正则。" } }
                        val choices = rules.any { it.enabled && it.choiceTemplate }
                        ext.copy(rules = rules, rulesEnabled = true, choicesEnabled = choices) to buildString {
                            appendLine("将替换当前规则。共 ${rules.size} 条，启用 ${rules.count { it.enabled }} 条。")
                            if (choices) appendLine(if (rules.first { it.enabled && it.choiceTemplate }.choiceDraft)
                                "点选剧情只填入输入框。" else "点选剧情会按模板写入并立即请求续写。")
                            appendLine("请求规则会改变发给模型的正文，不改原存档。")
                            rules.forEach { appendLine((if (it.enabled) "✓ " else "○ ") + it.name) }
                            result.issues.forEach { appendLine(it) }
                        }
                    }
                }
                pending = next
                report = info
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { report = e.message.orEmpty().ifBlank { "无法读取文件" }.take(1200) }
            finally { loading = false }
        }
    }
    LaunchedEffect(autoReview) {
        if (autoReview) {
            config.preset?.let { preset -> review { preset.source } }
            reviewed()
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) review {
            val bytes = context.contentResolver.openInputStream(uri)?.use { RpCardImporter.readBounded(it, RpImporter.MAX_BYTES) }
                ?: error("文件不可读")
            Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF"))
        }
    }
    LaunchedEffect(pick) {
        if (pick) {
            picked()
            picker.launch(arrayOf("application/json", "text/*"))
        }
    }
    val names = remember(config.preset?.entries) {
        val key = Regex("""\{\{xbgetvar::([^{}]{1,128})\}\}""", RegexOption.IGNORE_CASE)
        config.preset?.entries.orEmpty().asSequence().flatMap { key.findAll(it.content) }
            .map { it.groupValues[1].trim() }.filter { it.isNotBlank() }.distinct().take(32).toList()
    }
    var showBindings by remember { mutableStateOf(false) }
    Column {
        if (allowTavernScripts) RpTavernPanel(config, update)
        ToggleRow("互动 HTML · 点击可发送并续写", ext.interactiveHtml) { update(ext.copy(interactiveHtml = it)) }
        config.preset?.sampling()?.let { params ->
            ToggleRow("使用预设采样参数", ext.presetSampling) { update(ext.copy(presetSampling = it)) }
            Text(listOfNotNull(params.temperature?.let { "温度 $it" }, params.topP?.let { "Top P $it" },
                params.maxTokens?.let { "最多 $it tokens（受助手上限约束）" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall)
        }
        ToggleRow("显示状态栏", ext.statusEnabled) { update(ext.copy(statusEnabled = it)) }
        ToggleRow("快捷回复", ext.repliesEnabled) { update(ext.copy(repliesEnabled = it)) }
        ToggleRow(if (ext.rules.any { it.enabled && it.choiceDraft }) "剧情选项 · 填入输入框" else "剧情选项 · 点选直接续写", ext.choicesEnabled) { update(ext.copy(choicesEnabled = it)) }
        ToggleRow("正则规则", ext.rulesEnabled) { update(ext.copy(rulesEnabled = it)) }
        TextButton(enabled = !loading, onClick = { picker.launch(arrayOf("application/json", "text/*")) }) { Text("导入正则或快捷回复") }
        config.preset?.let { preset ->
            TextButton(enabled = !loading, onClick = { review { preset.source } }) { Text("从当前预设读取规则") }
        }
        config.card?.let { card ->
            TextButton(enabled = !loading, onClick = { review { card.source } }) { Text("从角色卡读取规则") }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (names.isNotEmpty()) {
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
        ext.rules.forEachIndexed { index, rule ->
            ToggleRow(rule.name.ifBlank { "规则 ${index + 1}" }, rule.enabled) { enable ->
                val changed = ext.rules.mapIndexed { i, old ->
                    when {
                        i == index -> old.copy(enabled = enable)
                        rule.choiceTemplate && enable && old.choiceTemplate -> old.copy(enabled = false)
                        else -> old
                    }
                }
                update(ext.copy(rules = changed, choicesEnabled = if (rule.choiceTemplate) enable else ext.choicesEnabled))
            }
        }
        if (ext.rules.isNotEmpty()) TextButton(onClick = {
            update(ext.copy(rules = emptyList(), rulesEnabled = false, choicesEnabled = false))
        }) { Text("移除规则") }
        if (ext.replies.isNotEmpty()) TextButton(onClick = {
            update(ext.copy(replies = emptyList(), repliesEnabled = false))
        }) { Text("移除快捷回复") }
    }
    if (report.isNotBlank()) AlertDialog(
        onDismissRequest = { report = ""; pending = null },
        title = { Text("导入检查") },
        text = { Text(report, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { pending?.let { value ->
            TextButton(onClick = { update(value); report = ""; pending = null }) { Text("应用到草稿") }
        } },
        dismissButton = { TextButton(onClick = { report = ""; pending = null }) { Text("关闭") } }
    )
}
