package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.rp.RpDiscussion
import me.rerere.rikkahub.data.rp.RpRewrite

@Composable
internal fun RpDiscussionDialog(
    provider: suspend (RpDiscussion.Request) -> String,
    onDismiss: () -> Unit,
    onSelected: (String) -> Unit,
) {
    val window = remember { RpDiscussion() }
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var turns by remember { mutableStateOf(window.turns, referentialEqualityPolicy()) }
    var draft by remember { mutableStateOf("") }
    var running by remember { mutableStateOf<Job?>(null) }
    var failure by remember { mutableStateOf(false) }
    DisposableEffect(window) { onDispose { window.close() } }

    fun stop() {
        window.cancel()
        running?.cancel()
        running = null
    }
    fun dismiss() {
        stop()
        window.close()
        onDismiss()
    }
    fun submit(question: String?) {
        if (running != null) return
        failure = false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (window.ask(question, provider)) {
                    turns = window.turns
                    if (question != null) draft = ""
                    list.requestScrollToItem(turns.lastIndex + 1)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (running === coroutineContext[Job]) failure = true
            } finally {
                if (running === coroutineContext[Job]) running = null
            }
        }
        running = job
        job.start()
    }
    Dialog(onDismissRequest = ::dismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(16.dp)) {
                Text("场外讨论", style = MaterialTheme.typography.titleLarge)
                Text("只发送角色与玩家资料和本窗口问答。关闭即清空，不进入剧情或摘要。", style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text("长按回复选择文字，可带回正文草稿，仍需自行发送。", style = MaterialTheme.typography.bodySmall) }
                    items(turns.size) { index ->
                        val turn = turns[index]
                        var answer by remember(turn, turns.size) { mutableStateOf(TextFieldValue(turn.second)) }
                        Column {
                            Text(turn.first, color = MaterialTheme.colorScheme.primary)
                            OutlinedTextField(
                                value = answer, onValueChange = { answer = it }, readOnly = true,
                                modifier = Modifier.fillMaxWidth(), maxLines = 10,
                            )
                            if (!answer.selection.collapsed) {
                                FilledTonalButton(enabled = running == null, onClick = {
                                    window.takeSelection(turn, answer.selection.min, answer.selection.max)?.let(onSelected)
                                }) { Text("将选段带回正文草稿") }
                            }
                        }
                    }
                    if (turns.isNotEmpty()) item {
                        TextButton(enabled = running == null, onClick = { submit(null) }) { Text("重答上个问题") }
                    }
                }
                if (failure) Text("讨论失败，请检查模型后重试", color = MaterialTheme.colorScheme.error)
                OutlinedTextField(
                    value = draft, onValueChange = { draft = it }, enabled = running == null,
                    label = { Text("场外问题") }, modifier = Modifier.fillMaxWidth(), maxLines = 3,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = ::dismiss) { Text("回正文") }
                    if (running != null) FilledTonalButton(onClick = ::stop) { Text("停止") }
                    else Button(enabled = draft.isNotBlank(), onClick = { submit(draft) }) { Text("讨论") }
                }
            }
        }
    }
}

@Composable
internal fun RpRewriteDialog(
    previous: Int?,
    preview: suspend (Int?) -> String,
    onDismiss: () -> Unit,
    send: (Int?) -> Unit,
) {
    val rewrite = remember { RpRewrite(previous) }
    DisposableEffect(rewrite) { onDispose { rewrite.close() } }
    fun dismiss() {
        rewrite.close()
        onDismiss()
    }
    var choice by remember { mutableStateOf<RpRewrite.Choice?>(null) }
    var report by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    val selected = choice
    LaunchedEffect(selected) {
        if (selected != null) {
            try {
                rewrite.preview(selected, preview)?.let { report = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (choice === selected) failed = true
            }
        }
    }
    fun choose(redraw: Boolean) {
        report = null
        failed = false
        choice = rewrite.choose(redraw)
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text("重新生成") },
        text = {
            LazyColumn {
                item {
                    Text("只控制预设 random / roll 宏。世界书概率不变，重抽可能相同。模型仍可自由创作。")
                    FilledTonalButton(onClick = { choose(false) }, modifier = Modifier.fillMaxWidth()) {
                        Text("同一事件换写法")
                    }
                    FilledTonalButton(onClick = { choose(true) }, modifier = Modifier.fillMaxWidth()) {
                        Text("重新抽取随机事件")
                    }
                    if (selected != null) {
                        Text(if (selected.redraw) "重抽 · 请求预览" else "沿用 · 请求预览")
                        if (report == null) Text(if (failed) "预览失败，请重新选择" else "正在预览…")
                    }
                }
                val content = report.orEmpty()
                items((content.length + 2047) / 2048) { index ->
                    Text(content.substring(index * 2048, minOf(content.length, (index + 1) * 2048)))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = report != null, onClick = {
                if (selected != null) rewrite.submit(selected, send)
            }) { Text("确认生成") }
        },
        dismissButton = { TextButton(onClick = ::dismiss) { Text("取消") } },
    )
}
