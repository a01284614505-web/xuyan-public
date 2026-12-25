package me.rerere.rikkahub.ui.pages.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.model.MemoryEntity
import me.rerere.rikkahub.data.model.MemoryEntityType
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.model.MemoryStyleContext
import me.rerere.rikkahub.data.model.MemoryTier
import me.rerere.rikkahub.data.model.SemanticMemoryRelation
import me.rerere.rikkahub.data.model.SemanticRelationType
import me.rerere.rikkahub.data.model.metadataOrNull
import me.rerere.rikkahub.data.repository.VerifiedMemoryEntry
import me.rerere.rikkahub.data.repository.VerifiedMemoryRelation
import me.rerere.rikkahub.ui.components.ui.CardGroup

@Composable
internal fun MemoryEvidenceSection(
    file: MemoryFile,
    entries: List<VerifiedMemoryEntry>,
    relations: List<VerifiedMemoryRelation>,
    onOpenSource: (MemorySource) -> Unit,
    onRevokeEntry: (String) -> Unit,
    onStyleContext: (String, MemoryStyleContext?) -> Unit,
    onRevokeRelation: (String) -> Unit,
    onSaveRelation: (SemanticMemoryRelation, String, () -> Unit) -> Unit,
) {
    var editor by remember(file.path) { mutableStateOf<VerifiedMemoryRelation?>(null) }
    var editorVersion by remember { mutableStateOf("") }
    LaunchedEffect(relations) {
        if (editor != null && relations.none { it.relation == editor?.relation }) editor = null
    }
    if (file.archived) return
    CardGroup(title = { Text("条目证据与实体关系") }) {
        if (entries.isEmpty()) {
            item(headlineContent = { Text("暂无有效的条目级证据") }, supportingContent = {
                Text("旧文件仍可阅读。新证据需核对原用户消息；编辑、分支变化、归档、删除或撤权会使其失效。")
            })
        }
        entries.forEach { verified ->
            val entry = verified.evidence
            formItem {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(entry.text)
                    Text("原文摘录：${entry.quote}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { onOpenSource(entry.source) }) { Text("查看此条来源") }
                    if (file.tier == MemoryTier.OBSERVATION) {
                        Text("选择哪些情境可使用这条原文作为文风偏好：", style = MaterialTheme.typography.bodySmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilterChip(selected = entry.styleContext == null, onClick = { onStyleContext(entry.id, null) }, label = { Text("不注入") })
                            MemoryStyleContext.entries.forEach { context ->
                                FilterChip(selected = entry.styleContext == context.name,
                                    onClick = { onStyleContext(entry.id, context) }, label = { Text(context.label) })
                            }
                        }
                    }
                    TextButton(onClick = { onRevokeEntry(entry.id) }) { Text("撤销此条证据及其关系") }
                }
            }
        }
        relations.forEach { verified ->
            val relation = verified.relation
            formItem {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${relation.subject.name} · ${relation.predicate.label} · ${relation.target.name}")
                    Text("用户确认的解释；依据：${verified.evidence.quote}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { editorVersion = file.version; editor = verified }) { Text("编辑关系") }
                    TextButton(onClick = { onRevokeRelation(relation.id) }) { Text("撤销关系") }
                }
            }
        }
        // Invalid records can be revoked without exposing their old content through graph results.
        val invalid = file.metadataOrNull?.relations.orEmpty().filter { relation ->
            !relation.revoked && relations.none { it.relation.id == relation.id }
        }
        invalid.forEachIndexed { index, relation ->
            item(headlineContent = { Text("失效关系 ${index + 1} · 点击撤销") }, onClick = { onRevokeRelation(relation.id) })
        }
    }
    editor?.let { verified ->
        SemanticRelationEditor(verified, onDismiss = { editor = null }) { updated ->
            onSaveRelation(updated, editorVersion) { editor = null }
        }
    }
}

@Composable
private fun SemanticRelationEditor(
    verified: VerifiedMemoryRelation,
    onDismiss: () -> Unit,
    onSave: (SemanticMemoryRelation) -> Unit,
) {
    val initial = verified.relation
    var subject by remember(initial) { mutableStateOf(initial.subject.name) }
    var target by remember(initial) { mutableStateOf(initial.target.name) }
    var subjectType by remember(initial) { mutableStateOf(initial.subject.type) }
    var targetType by remember(initial) { mutableStateOf(initial.target.type) }
    var predicate by remember(initial) { mutableStateOf(initial.predicate) }
    val canSave = listOf(subject, target).all { it.isNotBlank() && verified.evidence.quote.contains(it) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑有证据的关系") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("这是一条由你确认的解释。实体名称必须来自这段原文：${verified.evidence.quote}")
                OutlinedTextField(subject, { subject = it.take(80) }, label = { Text("主体") }, modifier = Modifier.fillMaxWidth())
                EntityTypePicker(subjectType) { subjectType = it }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SemanticRelationType.entries.forEach { type ->
                        FilterChip(selected = predicate == type, onClick = { predicate = type }, label = { Text(type.label) })
                    }
                }
                OutlinedTextField(target, { target = it.take(80) }, label = { Text("客体") }, modifier = Modifier.fillMaxWidth())
                EntityTypePicker(targetType) { targetType = it }
            }
        },
        confirmButton = {
            TextButton(enabled = canSave, onClick = {
                onSave(initial.copy(subject = MemoryEntity(subject, subjectType), target = MemoryEntity(target, targetType), predicate = predicate))
            }) { Text("确认并保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun EntityTypePicker(selected: MemoryEntityType, onSelect: (MemoryEntityType) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        MemoryEntityType.entries.forEach { type ->
            FilterChip(selected = selected == type, onClick = { onSelect(type) }, label = { Text(type.label) })
        }
    }
}

private val MemoryEntityType.label: String get() = when (this) {
    MemoryEntityType.PERSON -> "人物"
    MemoryEntityType.ORGANIZATION -> "组织"
    MemoryEntityType.PROJECT -> "项目"
    MemoryEntityType.PLACE -> "地点"
    MemoryEntityType.TOPIC -> "主题"
    MemoryEntityType.WORK -> "作品"
}

private val SemanticRelationType.label: String get() = when (this) {
    SemanticRelationType.WORKS_ON -> "参与"
    SemanticRelationType.MEMBER_OF -> "属于组织"
    SemanticRelationType.LOCATED_IN -> "位于"
    SemanticRelationType.PREFERS -> "偏好"
    SemanticRelationType.CREATED -> "创作"
    SemanticRelationType.KNOWS -> "认识"
    SemanticRelationType.RELATED_TO -> "相关"
}
