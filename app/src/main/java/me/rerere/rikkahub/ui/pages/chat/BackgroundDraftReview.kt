package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.service.background.QuietProposal
import me.rerere.rikkahub.service.background.BackgroundPolicy
import me.rerere.rikkahub.service.background.BackgroundDraft
import me.rerere.rikkahub.service.background.BackgroundKind
import me.rerere.rikkahub.service.background.BackgroundTasks
import me.rerere.rikkahub.service.background.BackgroundStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Local-only consent surface. A tool result or chat message cannot invoke approval. */
@Composable
internal fun BackgroundDraftReview(conversation: Conversation, idle: Boolean) {
    val context = LocalContext.current
    val tasks = remember(context) { BackgroundTasks.get(context) }
    val state by tasks.state.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    var reviewed by remember(conversation.id) { mutableStateOf<BackgroundDraft?>(null) }
    var busy by remember(conversation.id) { mutableStateOf(false) }
    var error by remember(conversation.id) { mutableStateOf<String?>(null) }
    val snapshot = state
    val pending = snapshot?.drafts.orEmpty().filter {
        it.conversationId == conversation.id.toString() && it.conversationCreatedAt == conversation.createAt.toEpochMilli().toString()
    }
    if (snapshot?.enabled != true || snapshot.storageError) return
    snapshot.quietProposal?.takeIf {
        it.conversationId == conversation.id.toString() && it.createdAt == conversation.createAt.toEpochMilli().toString()
    }?.let { proposal -> QuietReview(tasks, proposal, idle) }
    if (pending.isEmpty()) return

    TextButton(
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy,
        onClick = { reviewed = pending.first(); error = null },
    ) { Text("待确认本地任务（${pending.size}）· 查看内容与时间") }

    val draft = reviewed ?: return
    var dependencyId by remember(draft.id) { mutableStateOf<String?>(null) }
    val candidates = snapshot.tasks.filter {
        it.conversationId == draft.conversationId && it.conversationCreatedAt == draft.conversationCreatedAt &&
            it.status in setOf(BackgroundStatus.QUEUED, BackgroundStatus.RUNNING, BackgroundStatus.COMMITTING, BackgroundStatus.DONE)
    }.sortedByDescending { it.approvedAt }.take(5)
    val dependencyValid = dependencyId == null || candidates.any { it.id == dependencyId }
    val valid = draft in pending && System.currentTimeMillis() < minOf(draft.dueAt, draft.expiresAt)
    fun act(approve: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (approve) tasks.approveDraft(draft, dependencyId) else tasks.dismissDraft(draft.id)
                reviewed = null
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "操作未完成。请先在本地任务页核对是否已批准，避免重复创建；草案也可能已过期、会话忙碌或授权变更。"
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) reviewed = null },
        title = { Text("批准这一次本地任务") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(if (draft.kind == BackgroundKind.REMINDER) "本地提醒 · 原文投递，不联网" else "陪伴消息 · 仅发送下列话题生成文本，禁用工具")
                Text(draft.text)
                Text("执行时间：${reviewTime(draft.dueAt)}（受系统调度、免打扰及频控限制）")
                Text("目标会话：${draft.conversationTitle.ifBlank { "未命名会话" }}")
                draft.modelLabel?.let { Text("模型：$it（可能产生费用）") }
                Text("仅一次，不重复。按上述时刻执行，旅行换时区不改时间。免打扰按设备当地 ${snapshot.quietStart}–${snapshot.quietEnd} 时（相同则关闭），每 24 小时最多 ${snapshot.dailyLimit} 次，间隔至少一小时。迟到仅在授权期内补发。")
                Text("可选的本地事件：只在你选中的前置任务成功保存消息后执行，且不早于上述时间。默认不监听事件。")
                FilterChip(selected = dependencyId == null, enabled = !busy,
                    onClick = { dependencyId = null }, label = { Text("不依赖其他任务") })
                candidates.forEach { parent ->
                    FilterChip(selected = dependencyId == parent.id, enabled = !busy,
                        onClick = { dependencyId = parent.id }, label = {
                            Text("等待前置任务成功\n${parent.text}\n${reviewTime(parent.dueAt)}")
                        })
                }
                if (!dependencyValid) Text("选中的前置任务已失效，请重新选择。")
                Text("授权到期：${reviewTime(draft.expiresAt)}。只允许本次投递；会话忙碌或删除时停止，不向陪伴模型发送聊天或记忆。可在本地提醒与陪伴页撤销。")
                if (!valid) Text("草案已过期或变更，不能批准。")
                if (!idle) Text("请等当前会话处理完成后批准。")
                error?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(enabled = valid && dependencyValid && idle && !busy, onClick = { act(true) }) {
                Text("我批准上述内容、时间、会话与依赖")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { act(false) }) { Text("拒绝草案") }
        },
    )
}

private fun reviewTime(at: Long): String = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss VV")
    .format(Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()))

@Composable
private fun QuietReview(tasks: BackgroundTasks, proposal: QuietProposal, idle: Boolean) {
    var open by remember(proposal) { mutableStateOf(false) }
    var busy by remember(proposal) { mutableStateOf(false) }
    var failed by remember(proposal) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun decide(approve: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                tasks.reviewQuietHours(proposal, approve)
                open = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    TextButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text("查看静默时间建议") }
    if (!open) return
    fun interval(start: Int, end: Int) = if (start == end) "关闭静默" else
        "${start}:00 至 ${if (start > end) "次日" else ""}${end}:00"
    val expiry = proposal.proposedAt + BackgroundPolicy.HOUR
    AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        title = { Text("调整本地提醒与陪伴") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("当前 · ${interval(proposal.oldStart, proposal.oldEnd)}")
                Text("建议 · ${interval(proposal.start, proposal.end)}")
                Text("按设备当地时间，影响所有会话已批准和以后的本地任务。静默期间推迟，超过授权期跳过。不会调整系统通知或更换模型。")
                Text("本次保存不调用模型。可在「本地提醒与陪伴」恢复原值。请在 ${reviewTime(expiry)} 前确认。")
                if (failed) Text("未能确认。建议可能已过期或设置已变动，请核对本地规则。")
            }
        },
        confirmButton = {
            TextButton(enabled = idle && !busy && System.currentTimeMillis() < expiry,
                onClick = { decide(true) }) { Text("确认保存") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = { decide(false) }) { Text("拒绝") } },
    )
}
