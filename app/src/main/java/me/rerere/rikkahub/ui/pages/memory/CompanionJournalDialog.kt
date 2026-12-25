package me.rerere.rikkahub.ui.pages.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.ai.tools.safeMemoryText
import me.rerere.rikkahub.data.ai.WeeklyDream
import me.rerere.rikkahub.data.ai.weeklyRoute
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.model.memoryEvidenceHash
import me.rerere.rikkahub.data.model.withCorePersona
import me.rerere.rikkahub.data.repository.JournalKind
import me.rerere.rikkahub.data.repository.JournalRecord
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import me.rerere.rikkahub.data.repository.journalRecord
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.data.repository.saveJournal
import me.rerere.rikkahub.ui.components.ui.CardGroup
import org.koin.compose.koinInject

@Composable
fun CompanionJournalDialog(conversation: Conversation, assistant: Assistant, onDismiss: () -> Unit) {
    val settings by koinInject<SettingsStore>().settingsFlow.collectAsStateWithLifecycle()
    val persona = settings.withCorePersona().corePersona
    val graph = koinInject<MemoryGraphRepository>()
    val repository = koinInject<MemoryRepository>()
    val database = koinInject<AppDatabase>()
    val id = assistant.memoryId
    if (conversation.isolatedStory || assistant.id != conversation.assistantId ||
        !assistant.enableMemory || !graph.canRead(settings, id, assistant.id)
    ) {
        AlertDialog(onDismissRequest = onDismiss, title = { Text("陪伴手记") },
            text = { Text("仅在已开启记忆的普通聊天中可用。") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } })
        return
    }
    key(conversation.id, assistant.id, id) {
        val plan = koinInject<WeeklyDream>()
        var active by remember { mutableStateOf(plan.active(conversation.id)) }
        val model = settings.findModelById(settings.memoryModelId)
        val provider = model?.findProvider(settings.providers)
        val records by remember(settings.assistants) {
            database.invalidationTracker.createFlow("memory_file", "conversationentity", "message_node").map {
                graph.modelFiles(id, assistant.id).mapNotNull { it.journalRecord() }
                    .sortedByDescending { it.file.updatedAt }
            }
        }.collectAsStateWithLifecycle(initialValue = emptyList())
        val sources = remember(conversation.messageNodes) {
            conversation.currentMessages.filter {
                it.role == MessageRole.USER && !it.isSynthetic && safeMemoryText(it.toText()).isNotBlank()
            }.asReversed()
        }
        var sourceId by remember { mutableStateOf(sources.firstOrNull()?.id) }
        val message = sources.find { it.id == sourceId }
        val index = sources.indexOfFirst { it.id == sourceId }
        var kind by remember { mutableStateOf(JournalKind.REFLECTION) }
        var edit by remember { mutableStateOf<JournalRecord?>(null) }
        var text by remember { mutableStateOf("") }
        var selected by remember { mutableStateOf(setOf<String>()) }
        var ignore by remember { mutableStateOf<JournalRecord?>(null) }
        var status by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val scroll = rememberScrollState()
        val existing = edit
        val quote = existing?.evidence?.quote ?: message?.toText()?.trim()?.take(240).orEmpty()
        val date = existing?.date ?: message?.createdAt?.date?.toString().orEmpty()
        fun reset() {
            edit = null
            ignore = null
            text = ""
            kind = JournalKind.REFLECTION
        }
        LaunchedEffect(message?.toText()) {
            if (edit == null) text = ""
        }
        LaunchedEffect(records) {
            if (edit != null && records.none { it == edit }) reset()
            if (records.none { it == ignore }) ignore = null
        }
        fun runAction(success: String, block: suspend () -> Unit) {
            if (busy) return
            busy = true
            scope.launch {
                try {
                    block()
                    reset()
                    status = success
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "未保存。请核对原话、权限、敏感内容或已绑定的关系，重新打开后再试。"
                } finally {
                    busy = false
                }
            }
        }

        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("陪伴手记") },
            text = {
                Column(Modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("用户设定 · ${persona?.name.orEmpty().ifBlank { assistant.name }}")
                    Text(persona?.prompt.orEmpty().take(160).ifBlank { "未设置核心人格" },
                        style = MaterialTheme.typography.bodySmall)
                    Text(if (assistant.useGlobalMemory) "全局记忆 · 开启共享的助手可见" else "当前助手 · 普通聊天共享")
                    if (active) {
                        Text("每周整理 · ${plan.status(conversation.id)}")
                        TextButton(enabled = !busy, onClick = {
                            runAction("已取消，恢复助手原有整理策略") {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { plan.stop(conversation.id) }
                                active = false
                            }
                        }) { Text("取消本会话每周整理") }
                    } else if (model != null && provider != null && provider.enabled) {
                        Text("仅整理本会话待处理内容，每 7 天最多一批 12 轮，包含尚未整理的旧轮次，替代本会话原整理策略。无新增不请求，可能收费。更换专用模型须重新批准。")
                        TextButton(enabled = !busy, onClick = {
                            runAction("已开启，系统可能延迟执行") {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    plan.start(conversation.id, weeklyRoute(assistant, model, provider))
                                }
                                active = true
                            }
                        }) { Text("批准每周整理 · ${provider.name} / ${model.displayName.ifBlank { model.modelId }}") }
                    } else Text("每周整理未开启。请先在模型设置选择专用记忆整理模型。")
                    Text("保存后锁定。每类最近两条可随普通请求发送，完成的目标不再主动续接。")
                    Text(if (quote.isEmpty()) "暂无可用的用户原话" else "$date · 用户原话摘录\n$quote")
                    if (existing == null) {
                        FlowRow {
                            TextButton(enabled = !busy && index + 1 < sources.size, onClick = {
                                sourceId = sources[index + 1].id
                                text = ""
                            }) { Text("更早") }
                            TextButton(enabled = !busy && index > 0, onClick = {
                                sourceId = sources[index - 1].id
                                text = ""
                            }) { Text("更新") }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        JournalKind.entries.filter {
                            when (existing?.kind) {
                                null -> it != JournalKind.DONE
                                JournalKind.GOAL, JournalKind.DONE -> it == JournalKind.GOAL || it == JournalKind.DONE
                                else -> it == existing?.kind
                            }
                        }.forEach { option ->
                            FilterChip(selected = kind == option, enabled = !busy,
                                onClick = { kind = option }, label = { Text(option.label) })
                        }
                    }
                    if (existing == null && message != null) {
                        TextButton(enabled = !busy, onClick = {
                            val reply = conversation.currentMessages.dropWhile { it.id != message.id }.drop(1)
                                .takeWhile { it.role != MessageRole.USER }
                                .firstOrNull { it.role == MessageRole.ASSISTANT && !it.isSynthetic && it.toText().isNotBlank() }
                            val excerpt = safeMemoryText(reply?.toText().orEmpty()).trim()
                            text = when (kind) {
                                JournalKind.REFLECTION -> if (excerpt.isBlank()) "可能值得继续关注：$quote" else excerpt.take(320)
                                else -> quote
                            }
                            status = if (kind == JournalKind.REFLECTION && excerpt.isNotBlank())
                                "来自对应 AI 回复的摘录，请核对后改写为观察。" else "仅根据原话在本地起草。"
                        }) { Text("从本轮起草") }
                    }
                    OutlinedTextField(value = text, onValueChange = { text = it.take(320) },
                        label = { Text("${kind.label} · ${text.length}/320") },
                        modifier = Modifier.fillMaxWidth(), enabled = !busy, maxLines = 6)
                    if (existing != null || text.isNotEmpty()) {
                        TextButton(enabled = !busy, onClick = { reset() }) { Text("放弃修改") }
                    }
                    if (status.isNotEmpty()) Text(status, color = MaterialTheme.colorScheme.primary)
                    val review = records.filter { it.file.version in selected }
                    Text("阶段回顾 · 只摘录勾选的可见手记")
                    if (review.isEmpty()) Text("未选中可回顾的记录。")
                    review.sortedBy { it.date }.forEach { Text("${it.evidence.text}\n原话：${it.evidence.quote}") }
                    records.forEach { record ->
                        val version = record.file.version
                        CardGroup {
                            formItem {
                                Column {
                                    Text(record.evidence.text)
                                    Text("原话：${record.evidence.quote}", style = MaterialTheme.typography.bodySmall)
                                    FlowRow {
                                        FilterChip(selected = version in selected, onClick = {
                                            selected = if (version in selected) selected - version else selected + version
                                        }, label = { Text("回顾") })
                                        TextButton(enabled = !busy && text.isEmpty(), onClick = {
                                            edit = record
                                            kind = record.kind
                                            text = record.text
                                            scope.launch { scroll.scrollTo(0) }
                                        }) { Text(if (record.kind == JournalKind.GOAL) "续接 / 完成" else "纠正") }
                                        TextButton(enabled = !busy && text.isEmpty(), onClick = { ignore = record }) {
                                            Text("忽略")
                                        }
                                    }
                                    if (ignore == record) {
                                        Text("归档后，与这句原话同源的记录也会暂停引用，可在记忆页恢复。")
                                        TextButton(enabled = !busy, onClick = {
                                            runAction("已归档") {
                                                check(repository.archiveFile(id, record.file.path, version) is MemoryWriteResult.Success)
                                            }
                                        }) { Text("确认归档") }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && text.isNotBlank() && quote.isNotBlank(), onClick = {
                    val source = existing?.evidence?.source ?: MemorySource(conversation.id.toString(), checkNotNull(message).id.toString())
                    val hash = existing?.evidence?.sourceHash ?: memoryEvidenceHash(checkNotNull(message).toText())
                    runAction("已保存到记忆库") {
                        repository.saveJournal(graph, assistant, kind, date, text, source, hash, quote, existing)
                    }
                }) { Text("确认保存") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
        )
    }
}
