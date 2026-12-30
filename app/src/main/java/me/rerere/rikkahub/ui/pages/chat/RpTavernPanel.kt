package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import android.provider.OpenableColumns
import kotlinx.coroutines.*
import me.rerere.rikkahub.data.rp.*
import me.rerere.rikkahub.data.rp.tavern.TavernExtensionImporter
import me.rerere.rikkahub.ui.pages.extensions.rememberTavernHelperEnabled

/** Native manager for the current conversation. It does not execute previews or downloads. */
@Composable
internal fun RpTavernPanel(config: RpConfig, update: (RpExtensions) -> Unit, conversationId: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tavernEnabled = rememberTavernHelperEnabled()
    val ext by rememberUpdatedState(config.extensions)
    val latest by rememberUpdatedState(config)
    val apply by rememberUpdatedState(update)
    var expanded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<List<RpTavernScript>?>(null) }
    var pendingBefore by remember { mutableStateOf<RpConfig?>(null) }
    var report by remember { mutableStateOf("") }
    var enabling by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    var reviewing by remember { mutableStateOf<String?>(null) }
    var grantingPreset by remember(conversationId) { mutableStateOf<String?>(null) }
    var grantingPagePreset by remember(conversationId) { mutableStateOf(false) }

    fun inspect(load: suspend () -> RpTavernImporter.Result) {
        if (loading) return
        loading = true
        val before = config
        pending = null
        pendingBefore = null
        report = ""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { load() }
                // Validate against the exact draft seen at selection, again before applying.
                if (latest != before) {
                    report = "草稿已改变，请重新选择脚本"
                    return@launch
                }
                RpTavernImporter.append(ext.tavernScripts, result.scripts)
                require(result.scripts.isNotEmpty()) { "没有脚本可导入" }
                pending = result.scripts
                pendingBefore = before
                report = buildString {
                    appendLine("将导入 ${result.scripts.size} 个脚本，全部默认禁用，不会执行。")
                    result.scripts.forEach {
                        appendLine("• ${it.folder?.let { folder -> "$folder / " }.orEmpty()}${it.name} · ${it.buttons.size} 按钮 · ${it.content.toByteArray().size} 字节")
                    }
                    result.warnings.forEach { appendLine(it) }
                    appendLine("不自动下载外部模块，也不授予网络、文件、凭据或其他会话访问权限。")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unsupported: UnsupportedTavernExtension) {
                report = "此扩展暂不支持：" + unsupported.message.orEmpty().take(1000)
            } catch (e: Exception) {
                report = (e.message?.take(1000) ?: "无法导入。请检查导出格式及大小限制（每个源码不超过 ${RpTavernImporter.MAX_SOURCE_BYTES / 1024} KiB，最多 ${RpTavernImporter.MAX_SCRIPTS} 个脚本）。") + "；整批未导入，现有脚本未修改。"
            } finally {
                loading = false
            }
        }
    }

    val scriptsPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) inspect {
            require(uris.size <= 8) { "单次最多 8 个文件" }
            var budget = RpTavernImporter.MAX_PACKAGE_BYTES
            val all = mutableListOf<RpTavernScript>()
            val warnings = mutableListOf<String>()
            uris.forEach { uri ->
                require(budget > 0) { "文件合计超过 1 MiB" }
                val bytes = context.contentResolver.openInputStream(uri)?.use {
                    RpCardImporter.readBounded(it, budget)
                } ?: error("文件不可读")
                budget -= bytes.size
                val input = RpImportPreflight.parse(bytes.decodeToString(throwOnInvalidSequence = true),
                    RpTavernImporter.MAX_PACKAGE_BYTES, maxDepth = 48)
                val (selected, preflight) = RpImportPreflight.scripts(input)
                val result = RpTavernImporter.parse(selected)
                warnings += preflight.describe()
                all += result.scripts
                warnings += result.warnings
            }
            RpTavernImporter.validateRegistry(all)
            RpTavernImporter.Result(all, warnings)
        }
    }
    val extensionPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) inspect {
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null } ?: "extension.zip"
            val result = context.contentResolver.openInputStream(uri)?.use {
                TavernExtensionImporter.inspect(it, name)
            } ?: error("文件不可读")
            val content = result.source
            if (!result.supported || content == null) {
                // The inspector's messages describe compatibility constraints, not raw archive data.
                throw UnsupportedTavernExtension(result.blockingReasons.take(12).joinToString("；"))
            }
            val details = listOfNotNull(result.author?.let { "作者：$it" }, result.version?.let { "版本：$it" })
                .plus(result.notices)
                .joinToString("\n").take(4096)
            RpTavernImporter.Result(listOf(RpTavernScript(
                sourceId = result.identifier.take(256),
                name = result.name.take(128).ifBlank { "扩展脚本" },
                content = content, info = details, sourceFormat = "sillytavern-extension",
                blockedReasons = RpTavernImporter.blockedReasons(content),
            )), result.notices)
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "收起 RP 插件与脚本" else "RP 插件与脚本 · ${ext.tavernScripts.size} 个")
        }
        if (expanded) {
            val registryError = remember(ext.tavernScripts) {
                runCatching { RpTavernImporter.validateRegistry(ext.tavernScripts) }.exceptionOrNull()?.message
            }
            registryError?.let {
                Text("脚本注册表超出支持范围，所有脚本停止运行：$it。请移除超限脚本后重新启用。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (!tavernEnabled) Text("酒馆助手已全局停用。现有脚本、启用选择和状态仍保留；可在插件页面重新开启。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            Text("仅此 RP 对话，导入与运行分离。仅支持续演内置的安全脚本接口；需要 DOM、网络、文件、远程依赖或未适配接口的扩展不能完整运行。", style = MaterialTheme.typography.bodySmall)
            if (conversationId != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("允许互动页面操作当前预设", style = MaterialTheme.typography.bodyMedium)
                        Text("仅当前会话，页面修改仍须点击确认；可随时撤销。", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = ext.tavernPagePresetConversation == conversationId, onCheckedChange = { wanted ->
                        if (wanted) grantingPagePreset = true else apply(ext.copy(tavernPagePresetConversation = null))
                    })
                }
            }
            TextButton(enabled = !loading, onClick = {
                scriptsPicker.launch(arrayOf("*/*"))
            }) { Text("导入酒馆助手脚本 JSON") }
            TextButton(enabled = !loading, onClick = {
                extensionPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "application/javascript", "text/javascript", "text/plain", "application/json"))
            }) { Text("检查并导入 SillyTavern 扩展（ZIP/JS/manifest）") }
            config.card?.let { card ->
                TextButton(enabled = !loading, onClick = { inspect {
                    val (selected, preflight) = RpImportPreflight.scripts(card.source, preferAttachment = true)
                    val result = RpTavernImporter.parse(selected)
                    result.copy(warnings = listOf(preflight.describe()) + result.warnings)
                } }) {
                    Text("从当前角色卡读取脚本")
                }
            }
            config.preset?.let { preset ->
                TextButton(enabled = !loading, onClick = { inspect {
                    val (selected, preflight) = RpImportPreflight.scripts(preset.source, preferAttachment = true)
                    val result = RpTavernImporter.parse(selected)
                    result.copy(warnings = listOf(preflight.describe()) + result.warnings)
                } }) {
                    Text("从当前预设读取脚本")
                }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            ext.tavernScripts.forEach { script ->
                key(script.id) {
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(script.name, style = MaterialTheme.typography.titleSmall)
                                    Text(listOfNotNull(script.folder, if (script.sourceFormat == "sillytavern-extension") "扩展脚本" else "酒馆助手",
                                        "${script.buttons.count { it.visible && script.buttonsEnabled }} 可见按钮").joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall)
                                }
                                Switch(
                                    checked = script.enabled,
                                    enabled = script.enabled || registryError == null && script.blockedReasons.isEmpty(),
                                    onCheckedChange = { wanted ->
                                        if (wanted) enabling = script.id
                                        else apply(ext.copy(
                                            tavernScripts = ext.tavernScripts.map {
                                                if (it.id == script.id) it.copy(enabled = false, presetEditConversation = null) else it
                                            },
                                            tavernRuntimeState = ext.tavernRuntimeState.retainScripts(ext.tavernScripts.filter { it.enabled && it.id != script.id }.mapTo(hashSetOf()) { it.id }), tavernCheckpoints = emptyList(),
                                        ))
                                    },
                                )
                            }
                            if (conversationId != null && script.enabled) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("读取/修改当前预设", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    Switch(checked = script.presetEditConversation == conversationId,
                                        onCheckedChange = { wanted ->
                                            if (wanted) grantingPreset = script.id
                                            else apply(ext.copy(tavernScripts = ext.tavernScripts.map {
                                                if (it.id == script.id) it.copy(presetEditConversation = null) else it
                                            }))
                                        })
                                }
                            }
                            if (script.blockedReasons.isNotEmpty()) Text(script.blockedReasons.joinToString("；"),
                                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            if (script.info.isNotBlank()) Text(script.info, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                            Row {
                                TextButton(onClick = { reviewing = script.id }) { Text("查看源码与数据") }
                                TextButton(onClick = { removing = script.id }) { Text("移除") }
                            }
                        }
                    }
                }
            }
        }
        RpMvuPanel(config.extensions.mvu) { apply(ext.copy(mvu = it)) }
    }

    if (report.isNotBlank()) AlertDialog(
        onDismissRequest = { report = ""; pending = null; pendingBefore = null },
        title = { Text("脚本导入检查") },
        text = { Text(report, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            pending?.let { incoming ->
                TextButton(onClick = {
                    if (pending === incoming) {
                        pending = null
                        try {
                            if (latest != pendingBefore) report = "草稿已改变，请重新选择脚本"
                            else {
                                val next = RpTavernImporter.append(ext.tavernScripts, incoming)
                                apply(ext.copy(tavernScripts = next))
                                report = ""
                            }
                        } catch (e: IllegalArgumentException) {
                            report = (e.message ?: "此会话脚本数量或总大小超出上限") + "；整批未导入，现有脚本未修改。"
                        } finally { pendingBefore = null }
                    }
                }) { Text("导入为禁用状态") }
            }
        },
        dismissButton = { TextButton(onClick = { report = ""; pending = null; pendingBefore = null }) { Text("关闭") } },
    )

    if (grantingPagePreset && conversationId != null) AlertDialog(
        onDismissRequest = { grantingPagePreset = false },
        title = { Text("授权当前会话的互动页面？") },
        text = { Text("已单独批准的互动页面可读取当前预设的提示词和顺序，修改需逐次点击确认。不能访问其他会话、模型设置、凭据、文件或网络。撤销后，新页面不会获得预设数据，旧页面的修改将被拒绝。") },
        confirmButton = { TextButton(onClick = {
            apply(ext.copy(tavernPagePresetConversation = conversationId)); grantingPagePreset = false
        }) { Text("仅此会话授权") } },
        dismissButton = { TextButton(onClick = { grantingPagePreset = false }) { Text("取消") } },
    )
    ext.tavernScripts.firstOrNull { it.id == grantingPreset && it.enabled }?.let { script ->
        AlertDialog(
            onDismissRequest = { grantingPreset = null },
            title = { Text("授权 ${script.name} 操作预设？") },
            text = { Text("此脚本可在当前会话的事件与按钮中读取、启停、排序、编辑或新增提示词；成功修改将保存并影响下一次模型请求。不会写其他会话、模型供应商设置、文件或网络。只授权信任的脚本，可随时关闭此项。") },
            confirmButton = { TextButton(onClick = {
                if (conversationId != null) apply(ext.copy(tavernScripts = ext.tavernScripts.map {
                    if (it.id == script.id && it.enabled) it.copy(presetEditConversation = conversationId) else it
                }))
                grantingPreset = null
            }) { Text("授权") } },
            dismissButton = { TextButton(onClick = { grantingPreset = null }) { Text("取消") } },
        )
    }
    ext.tavernScripts.firstOrNull { it.id == enabling }?.let { script ->
        AlertDialog(
            onDismissRequest = { enabling = null },
            title = { Text("启用 ${script.name}？") },
            text = { Text("保存 RP 设置后，此脚本可响应当前 RP 对话事件，并读取当前对话可见消息、使用独立脚本变量与按钮。仅运行受限接口。不会自动下载远程代码，也不能访问文件、网络、设备凭据或其他会话。修改启用列表会重新初始化此脚本；其他已启用脚本的本地变量保留。请只启用你信任的脚本。") },
            confirmButton = { TextButton(onClick = {
                if (script.blockedReasons.isEmpty()) apply(ext.copy(
                    tavernScripts = ext.tavernScripts.map { if (it.id == script.id) it.copy(enabled = true) else it },
                    tavernRuntimeState = ext.tavernRuntimeState.retainScripts(ext.tavernScripts.filter { it.enabled && it.id != script.id }.mapTo(hashSetOf()) { it.id }), tavernCheckpoints = emptyList(),
                ))
                enabling = null
            }) { Text("仅在此对话启用") } },
            dismissButton = { TextButton(onClick = { enabling = null }) { Text("取消") } },
        )
    }
    ext.tavernScripts.firstOrNull { it.id == removing }?.let { script ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("移除 ${script.name}？") },
            text = { Text("仅移除当前对话的脚本，其他会话不受影响。此脚本独立运行状态将被移除。") },
            confirmButton = { TextButton(onClick = {
                apply(ext.copy(
                    tavernScripts = ext.tavernScripts.filterNot { it.id == script.id },
                    tavernRuntimeState = ext.tavernRuntimeState.retainScripts(ext.tavernScripts.filter { it.enabled && it.id != script.id }.mapTo(hashSetOf()) { it.id }), tavernCheckpoints = emptyList(),
                ))
                removing = null
            }) { Text("移除") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } },
        )
    }
    ext.tavernScripts.firstOrNull { it.id == reviewing }?.let { script ->
        AlertDialog(
            onDismissRequest = { reviewing = null },
            title = { Text(script.name) },
            text = {
                SelectionContainer {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("来源 ID：${script.sourceId ?: "无"}")
                        Text("导出按钮：${script.buttons.joinToString { it.name }}")
                        Text("源码（预览不执行）")
                        Text(script.content, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        Text("导入数据")
                        Text(script.data.toString(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { reviewing = null }) { Text("关闭") } },
        )
    }
}

private class UnsupportedTavernExtension(reason: String) : IllegalArgumentException(reason)

@Composable
private fun RpMvuPanel(options: RpMvuOptions, update: (RpMvuOptions) -> Unit) {
    var editor by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("MVU 变量框架（原生适配）", style = MaterialTheme.typography.bodyMedium)
            Text("解析已支持的变量格式，不下载或执行外部脚本。", style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = options.enabled, onCheckedChange = { update(options.copy(enabled = it)) })
    }
    if (options.enabled) {
        StoryRuleEditor(options, update)
        Text(if (options.initialValues == null) "初始变量：从 [InitVar] 世界书或开场 JSON 读取"
            else "初始变量：手动 JSON", style = MaterialTheme.typography.bodySmall)
        Row {
            TextButton(onClick = {
                text = options.initialValues?.toString() ?: "{}"
                error = null
                editor = true
            }) { Text("设置初始变量") }
            if (options.initialValues != null) TextButton(onClick = { update(options.copy(initialValues = null)) }) { Text("恢复自动初始化") }
        }
    }
    if (editor) AlertDialog(
        onDismissRequest = { editor = false },
        title = { Text("MVU 初始变量 JSON") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(value = text, onValueChange = { if (it.length <= 128 * 1024) text = it },
                    label = { Text("JSON 对象") }, modifier = Modifier.fillMaxWidth(), minLines = 5)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = {
            try {
                update(options.copy(initialValues = RpMvu.initialValues(text)))
                editor = false
            } catch (_: Exception) {
                error = "初始变量不是受支持的 JSON 对象，未修改配置。"
            }
        }) { Text("保存") } },
        dismissButton = { TextButton(onClick = { editor = false }) { Text("取消") } },
    )
}
