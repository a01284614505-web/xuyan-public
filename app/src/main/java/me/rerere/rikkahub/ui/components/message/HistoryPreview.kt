package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.utils.navigateToChatPage
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

internal data class HistoryTarget(val chat: Uuid, val node: Uuid, val message: Uuid, val assistant: Uuid? = null)

@Composable
internal fun HistoryPreview(target: HistoryTarget, close: () -> Unit) {
    val repo = koinInject<ConversationRepository>()
    val nav = LocalNavController.current
    var text by remember(target) { mutableStateOf("正在读取…") }
    var heading by remember(target) { mutableStateOf("原文") }
    var selected by remember(target) { mutableStateOf(false) }
    LaunchedEffect(target) {
        val source = withContext(Dispatchers.IO) { repo.getConversationById(target.chat) }
        val node = source?.takeIf {
            target.assistant == null || (it.assistantId == target.assistant && it.isolatedStory == false)
        }?.messageNodes?.firstOrNull { it.id == target.node }
        val message = node?.messages?.firstOrNull { it.id == target.message }
        if (node == null || message == null) {
            text = "这条原文已删除或不可访问。"
            return@LaunchedEffect
        }
        selected = node.currentMessage.id == message.id
        heading = "版本 ${node.messages.indexOf(message) + 1}/${node.messages.size} · " +
            if (selected) "当前" else "仅预览"
        text = message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
            .ifBlank { "这条消息没有文字。" }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(heading) },
        text = { SelectionContainer { Text(text, Modifier.verticalScroll(rememberScrollState())) } },
        confirmButton = {
            if (selected) TextButton(onClick = {
                close()
                navigateToChatPage(nav, target.chat, nodeId = target.node)
            }) { Text("打开对话") }
        },
        dismissButton = { TextButton(onClick = close) { Text("关闭") } },
    )
}
