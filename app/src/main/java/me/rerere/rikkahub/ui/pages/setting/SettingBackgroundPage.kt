package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.getCurrentChatModel
import me.rerere.rikkahub.service.background.BackgroundTask
import me.rerere.rikkahub.service.background.BackgroundPolicy
import me.rerere.rikkahub.service.background.BackgroundKind
import me.rerere.rikkahub.service.background.BackgroundStatus
import me.rerere.rikkahub.service.background.BackgroundTasks
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.koin.androidx.compose.koinViewModel

@Composable
fun SettingBackgroundPage(vm: SettingVM = koinViewModel()) {
    val context = LocalContext.current
    val tasks = remember { BackgroundTasks.get(context) }
    val snapshot by tasks.state.collectAsStateWithLifecycle(initialValue = null)
    val settings by vm.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var rescheduling by remember { mutableStateOf<BackgroundTask?>(null) }
    var showApproval by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf(BackgroundKind.REMINDER) }
    var text by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("60") }
    var quietStart by remember(snapshot?.quietStart) { mutableStateOf((snapshot?.quietStart ?: 22).toString()) }
    var quietEnd by remember(snapshot?.quietEnd) { mutableStateOf((snapshot?.quietEnd ?: 8).toString()) }
    var limit by remember(snapshot?.dailyLimit) { mutableStateOf((snapshot?.dailyLimit ?: 1).toString()) }
    val model = settings.getCurrentChatModel()

    fun act(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "操作未完成，请检查输入、通知权限与存储后重试。"
            } finally {
                busy = false
            }
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("本地提醒与陪伴") }, navigationIcon = { BackButton() }) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("默认关闭。仅执行你逐项批准的本地提醒或陪伴消息；不使用工具。系统可能延迟执行，不能代替闹钟。本页手动添加的任务授权 24 小时。也可在普通聊天里请助手明晚跟进，在原会话确认后，最长延迟 6 小时，过期跳过。", Modifier.padding(horizontal = 16.dp))
            }
            val current = snapshot
            if (current == null) {
                item { Text("正在读取任务…", Modifier.padding(16.dp)) }
            } else if (current.storageError) {
                item { Text("任务记录读取失败，已停止执行。请保留数据并检查存储。", Modifier.padding(16.dp)) }
            } else {
                item {
                    CardGroup(modifier = Modifier.padding(horizontal = 16.dp)) {
                        switchItem(
                            checked = current.enabled, enabled = !busy,
                            onCheckedChange = { enabled -> act { tasks.configure(enabled, current.quietStart, current.quietEnd, current.dailyLimit) } },
                            headlineContent = { Text("允许本地后台任务") },
                            supportingContent = { Text("关闭即撤销全部待执行任务，重新开启不会恢复旧授权。") },
                        )
                        formItem(headlineContent = { Text("免打扰与频率") }) {
                            OutlinedTextField(quietStart, { quietStart = it }, label = { Text("安静开始小时（0–23）") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(quietEnd, { quietEnd = it }, label = { Text("安静结束小时（相同则关闭）") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(limit, { limit = it }, label = { Text("每 24 小时最多次数（1–4）") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            Text("采用设备当前时区，任意两次执行至少间隔 1 小时。失败也计入频率，避免持续重试。")
                            Button(enabled = !busy, onClick = { act { tasks.configure(current.enabled, quietStart.toInt(), quietEnd.toInt(), limit.toInt()) } }) { Text("保存规则") }
                        }
                        formItem(headlineContent = { Text("添加一次任务") }) {
                            FilterChip(selected = kind == BackgroundKind.REMINDER, onClick = { kind = BackgroundKind.REMINDER }, label = { Text("本地提醒（不联网）") })
                            FilterChip(selected = kind == BackgroundKind.COMPANION, onClick = { kind = BackgroundKind.COMPANION }, label = { Text("陪伴消息（调用当前模型）") })
                            OutlinedTextField(text, { text = it.take(500) }, label = { Text(if (kind == BackgroundKind.REMINDER) "提醒内容" else "批准发送给模型的话题") }, modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(minutes, { minutes = it }, label = { Text("多少分钟后（1–720）") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            if (kind == BackgroundKind.COMPANION) Text("模型：${model?.let { it.displayName.ifBlank { it.modelId } } ?: "尚未配置"}。仅发送此话题，不读取聊天、通知、位置或记忆。")
                            Button(
                                enabled = current.enabled && !busy && text.isNotBlank() && (minutes.toIntOrNull() ?: 0) in 1..720 && (kind == BackgroundKind.REMINDER || model != null),
                                onClick = { showApproval = true },
                            ) { Text("查看并批准") }
                        }
                    }
                }
                error?.let { item { Text(it, Modifier.padding(16.dp)) } }
                item { Text("任务（点击撤销待执行项）", Modifier.padding(horizontal = 16.dp)) }
                items(current.tasks.reversed(), key = { it.id }) { task ->
                    CardGroup(modifier = Modifier.padding(horizontal = 16.dp)) {
                        item(
                            headlineContent = { Text(task.text) },
                            supportingContent = { Text("${formatBackgroundTime(task.dueAt)} · ${backgroundStatusLabel(task.status)}") },
                            onClick = if (task.status == BackgroundStatus.QUEUED || task.status == BackgroundStatus.RUNNING) ({ act { tasks.cancel(task.id) } }) else null,
                        )
                    }
                    if (task.status == BackgroundStatus.QUEUED && task.conversationId != null) {
                        TextButton(enabled = !busy, onClick = { rescheduling = task }) { Text("改期并重新批准") }
                    }
                }
                item {
                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                        Text("活动与本地消息（最近 200 条）")
                        TextButton(enabled = !busy, onClick = { act { tasks.clearHistory() } }) { Text("清除已结束任务和活动") }
                    }
                }
                items(current.activities.reversed()) { activity ->
                    CardGroup(modifier = Modifier.padding(horizontal = 16.dp)) {
                        item(headlineContent = { Text(activity.detail.replace(legacyId, "（原记录）")) }, supportingContent = {
                            Column {
                                Text(formatBackgroundTime(activity.at))
                                current.tasks.find { it.id == activity.taskId }?.let { task ->
                                    Text(task.text.take(80))
                                }
                                activity.message?.let { Text(it) }
                            }
                        })
                    }
                }
            }
        }
    }
    rescheduling?.let { task ->
        var input by remember(task) { mutableStateOf("60") }
        val dueAt = remember(task, input) {
            input.toIntOrNull()?.takeIf { it in 2..2880 }?.let { System.currentTimeMillis() + it * 60_000L }
        }
        AlertDialog(
            onDismissRequest = { rescheduling = null },
            title = { Text("改期一次跟进") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(task.conversationTitle?.ifBlank { "原会话" } ?: "原会话")
                    Text(task.text)
                    Text(if (task.kind == BackgroundKind.COMPANION)
                        "仅发送此话题给 ${task.modelLabel ?: "原批准模型"}，可能收费，不带历史和工具。" else "按原文投递，不联网。")
                    if (task.dependsOnTaskId != null) Text("继续等待原前置任务成功。")
                    Text("原定 ${formatBackgroundTime(task.dueAt)}。确认前仍按原计划执行。")
                    OutlinedTextField(input, { input = it }, label = { Text("多少分钟后（2–2880）") }, singleLine = true)
                    if (dueAt != null) {
                        Text("改为 ${formatBackgroundTime(dueAt)}。仅一次，受静默和频率限制，迟至 ${formatBackgroundTime(dueAt + BackgroundPolicy.GRACE)} 跳过。")
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = dueAt != null && !busy && snapshot?.tasks?.contains(task) == true,
                    onClick = {
                        if (dueAt != null) {
                            rescheduling = null
                            act { tasks.reschedule(task, dueAt) }
                        }
                    }) { Text("批准新时间") }
            },
            dismissButton = { TextButton(onClick = { rescheduling = null }) { Text("不修改") } },
        )
    }
    if (showApproval) {
        AlertDialog(
            onDismissRequest = { showApproval = false },
            title = { Text("批准本次任务") },
            text = { Text("${if (kind == BackgroundKind.REMINDER) "本地提醒" else "陪伴消息：${model?.modelId}"}\n$text\n约 $minutes 分钟后，受免打扰与频率限制。授权仅本次有效，24 小时后失效；可随时在本页撤销。${if (kind == BackgroundKind.COMPANION) "将调用所示模型，仅生成文本，禁用全部工具。" else "仅发送本地系统通知。"}", modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    showApproval = false
                    act { tasks.approve(kind, text, minutes.toInt(), model?.id?.toString()) }
                }) { Text("我批准") }
            },
            dismissButton = { TextButton(onClick = { showApproval = false }) { Text("取消") } },
        )
    }
}

private val legacyId = Regex("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")

private fun formatBackgroundTime(at: Long): String = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss VV")
    .format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

private fun backgroundStatusLabel(status: BackgroundStatus): String = when (status) {
    BackgroundStatus.QUEUED -> "等待执行"
    BackgroundStatus.COMMITTING -> "正在提交消息"
    BackgroundStatus.RUNNING -> "正在执行"
    BackgroundStatus.DONE -> "已保存消息"
    BackgroundStatus.BLOCKED -> "需重新批准"
    BackgroundStatus.CANCELLED -> "已撤销"
    BackgroundStatus.INTERRUPTED -> "已中断，需重新批准"
    BackgroundStatus.FAILED -> "失败，需重新批准"
}
