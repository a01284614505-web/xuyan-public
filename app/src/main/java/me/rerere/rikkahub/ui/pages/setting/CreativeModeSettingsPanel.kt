package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.service.companion.CreationEntry
import me.rerere.rikkahub.service.companion.CreationKind
import me.rerere.rikkahub.service.companion.creativeWorkspace
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem

/** Separate explicit local grant; never enables existing shell, MCP or GitHub permissions. */
@Composable
internal fun CreativeModeSettingsPanel(assistants: List<Assistant>) {
    val context = LocalContext.current
    val workspace = remember(context) { creativeWorkspace(context) }
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    var items by remember { mutableStateOf<List<CreationEntry>>(emptyList()) }
    var ready by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<CreationEntry?>(null) }
    var openedText by remember { mutableStateOf("") }
    var remove by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(workspace) {
        try {
            granted = withContext(Dispatchers.IO) { workspace.enabledOwner() }
            selected = granted ?: assistants.firstOrNull()?.id?.toString()
            ready = true
        } catch (_: Exception) { error = "创造目录无法访问" }
    }
    LaunchedEffect(selected, refresh, ready) {
        if (!ready) return@LaunchedEffect
        items = try {
            withContext(Dispatchers.IO) { selected?.let(workspace::list).orEmpty() }
        } catch (_: Exception) { error = "无法读取创造目录"; emptyList() }
    }
    fun changeGrant(id: String?) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { workspace.authorize(id) }
                granted = id
                error = null
                refresh++
            } catch (_: Exception) { error = "未能保存授权，原授权不变" }
        }
    }
    fun assistantName(id: String?) = assistants.firstOrNull { it.id.toString() == id }?.name
        ?.ifBlank { "未命名助手" } ?: "未选择助手"
    val validSelection = assistants.any { it.id.toString() == selected }
    val enabled = ready && validSelection && selected == granted

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CardGroup(title = { Text("创造模式") }) {
            item(onClick = { picker = true }, supportingContent = { Text(assistantName(selected)) }) {
                Text("管理创造目录的助手")
            }
            if (ready && validSelection) {
                switchItem(enabled, onCheckedChange = { enable ->
                    if (enable) confirm = true else changeGrant(null)
                }, supportingContent = {
                    Text("仅授权该助手在非 RP 对话和主动表达中，自动维护私有 Skill 和 JS 插件。")
                }) { Text("创造模式 · 本地全授权") }
            }
            if (granted != null && granted != selected) {
                item(onClick = { changeGrant(null) }, supportingContent = {
                    Text("当前授权：${assistantName(granted)}")
                }) { Text("关闭当前授权", color = MaterialTheme.colorScheme.error) }
            }
            item(onClick = { refresh++ }, supportingContent = { Text("${items.size} 项 · 单击条目查看源码或删除") }) {
                Text("刷新创造目录")
            }
            items.forEach { entry ->
                item(
                    onClick = {
                        scope.launch {
                            try {
                                val id = checkNotNull(selected)
                                openedText = withContext(Dispatchers.IO) { workspace.readCreation(id, entry.kind, entry.name) }
                                opened = entry
                            } catch (_: Exception) { error = "无法读取该条目" }
                        }
                    },
                    supportingContent = { Text(entry.description) },
                    overlineContent = { Text(if (entry.kind == CreationKind.SKILL) "Skill · SKILL.md" else "插件 · plugin.json") },
                ) { Text(entry.name) }
            }
        }
        Text(
            "关闭后立即撤销读、写和运行权限，已创建的条目仍能由你查看、删除。插件只运行在受限 QuickJS 中，不能访问文件、网络、Shell 或密钥；Github、MCP 与工作区权限不受此开关影响。需选支持工具调用的模型。",
            style = MaterialTheme.typography.bodySmall,
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }

    if (picker) AlertDialog(
        onDismissRequest = { picker = false },
        title = { Text("选择创造助手") },
        text = {
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                assistants.forEach { assistant ->
                    TextButton(onClick = { selected = assistant.id.toString(); picker = false }) {
                        Text(assistant.name.ifBlank { "未命名助手" } + if (assistant.id.toString() == granted) "（已授权）" else "")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { picker = false }) { Text("关闭") } },
    )
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("开启创造模式？") },
        text = {
            Text("允许 ${assistantName(selected)} 在自己的设备内目录创建、更新、阅读和执行 Skill/受限插件，不再逐次询问；也可能在主动陪伴时运行。仅限非 RP，不授予外部写入或额外工具权限。启用会替换之前的创造授权。")
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
        confirmButton = {
            TextButton(onClick = { confirm = false; selected?.let(::changeGrant) }) { Text("同意开启") }
        },
    )
    opened?.let { entry ->
        AlertDialog(
            onDismissRequest = { opened = null; remove = false },
            title = { Text(entry.name) },
            text = {
                if (remove) Text("删除该条目？此操作不可撤销。")
                else SelectionContainer {
                    Text(openedText, Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()))
                }
            },
            dismissButton = {
                TextButton(onClick = { opened = null; remove = false }) { Text("关闭") }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!remove) { remove = true; return@TextButton }
                    val id = selected ?: return@TextButton
                    scope.launch {
                        try {
                            check(withContext(Dispatchers.IO) { workspace.delete(id, entry.kind, entry.name) })
                            error = null
                        } catch (_: Exception) { error = "删除失败" }
                        opened = null
                        remove = false
                        refresh++
                    }
                }) { Text(if (remove) "确认删除" else "删除", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}
