package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.RadioButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.service.ChatService
import org.koin.compose.koinInject

internal val LocalStoryPreview = compositionLocalOf<((MessageNode) -> Unit)?> { null }

@Composable
internal fun StoryDraftDialog(
    conversationId: Uuid,
    node: MessageNode,
    onSelect: (MessageNode) -> Unit,
    dismiss: () -> Unit,
) {
    val service = koinInject<ChatService>()
    val scope = rememberCoroutineScope()
    val picks = remember(node) { mutableStateListOf<StoryExcerpt>() }
    var expanded by remember(node) { mutableStateOf<Int?>(null) }
    var draft by remember(node) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val opening = node.messages.any { it.isRpOpening }
    val canMix = !opening && node.role == MessageRole.ASSISTANT && node.messages.none { it.isContextCheckpoint }
    val excerpts = remember(node) {
        node.messages.map { message ->
            storyExcerpts(message.id, message.toText())
        }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) dismiss() },
        title = { Text(if (draft != null) "拼稿预览" else if (opening) "开场预览" else "本楼版本") },
        text = {
            Column {
                val body = draft
                if (body != null) {
                    Text("保存后选中新版本，原稿保留。回到聊天后发送下一句即可续写。")
                    OutlinedTextField(
                        value = body,
                        onValueChange = { draft = it },
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 10,
                        label = { Text("独立草稿") },
                    )
                } else {
                    if (canMix) Text("按勾选顺序拼接。预览不会切换版本。")
                    LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        node.messages.forEachIndexed { index, message ->
                            item {
                                val selected = index == node.selectIndex
                                val canSelect = picks.isEmpty() && !selected
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Row(Modifier.weight(1f).selectable(
                                        selected = selected, enabled = canSelect, role = Role.RadioButton,
                                        onClick = { onSelect(node.copy(selectIndex = index)); dismiss() },
                                    ), verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(selected = selected, onClick = null, enabled = canSelect || selected)
                                        Text(if (selected) "当前版本 ${index + 1}" else "版本 ${index + 1}",
                                            style = MaterialTheme.typography.titleSmall)
                                    }
                                    if (canMix && excerpts[index].isNotEmpty()) IconButton(
                                        onClick = { expanded = if (expanded == index) null else index },
                                    ) {
                                        Icon(if (expanded == index) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01, if (expanded == index) "收起片段" else "选取 ${excerpts[index].size} 个片段")
                                    }
                                }
                                if (message.storySources.isNotEmpty()) {
                                    val labels = message.storySources.map { id ->
                                        val at = node.messages.indexOfFirst { it.id == id }
                                        if (at < 0) "已移除" else (at + 1).toString()
                                    }
                                    Text("手改自 " + labels.joinToString("、"), color = MaterialTheme.colorScheme.primary)
                                }
                                if (expanded != index) Text(message.toText().take(100).ifBlank { "无正文" }, maxLines = 3)

                            }
                            if (canMix && expanded == index) {
                                itemsIndexed(excerpts[index]) { _, excerpt ->
                                    val order = picks.indexOf(excerpt)
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                        Checkbox(
                                            checked = order >= 0,
                                            onCheckedChange = { checked ->
                                                if (checked) picks.add(excerpt) else picks.remove(excerpt)
                                                draft = null
                                            }
                                        )
                                        Text(if (order >= 0) "〔${order + 1}〕${excerpt.text}" else excerpt.text,
                                            modifier = Modifier.weight(1f).padding(vertical = 8.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                if (failed) Text("未保存，请核对版本和会话状态。", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !saving) { Text("关闭") } },
        confirmButton = {
            if (draft == null && canMix) {
                TextButton(
                    enabled = picks.isNotEmpty(),
                    onClick = { draft = assembleStoryExcerpts(picks) }
                ) { Text("预览拼稿 · ${picks.size}") }
            } else if (draft != null) {
                TextButton(
                    enabled = !saving && !draft.isNullOrBlank(),
                    onClick = {
                        saving = true
                        scope.launch {
                            try {
                                service.saveStoryDraft(conversationId, node, draft.orEmpty(), picks.map { it.source })
                                dismiss()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                saving = false
                            }
                        }
                    },
                ) { Text("保存为新版本") }
            }
        },
    )
}
