package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.subagents.SubagentConcurrency
import me.rerere.rikkahub.data.ai.subagents.SubagentSettings
import me.rerere.rikkahub.data.ai.subagents.recommendedSubagentConcurrency
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.ui.components.OutlinedNumberInput

@Composable
internal fun SubagentSettingsCard(value: SubagentSettings, settings: Settings, update: (SubagentSettings) -> Unit) {
    var showMembers by remember { mutableStateOf(false) }
    var showLimits by remember { mutableStateOf(false) }
    if (showMembers) {
        AlertDialog(
            onDismissRequest = { showMembers = false },
            title = { Text(stringResource(R.string.subagents_members)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.subagents_members_hint))
                    settings.assistants.forEach { assistant ->
                        val id = assistant.id.toString()
                        val model = settings.findModelById(assistant.chatModelId ?: settings.chatModelId)
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(assistant.name.ifBlank { id.take(8) })
                                Text(model?.let { it.displayName.ifBlank { it.modelId } } ?: stringResource(R.string.subagents_member_unavailable))
                            }
                            androidx.compose.material3.Switch(checked = id in value.memberAssistantIds, onCheckedChange = { enabled ->
                                update(value.copy(
                                    memberAssistantIds = if (enabled) value.memberAssistantIds + id else value.memberAssistantIds - id,
                                    memberClockIds = if (enabled) value.memberClockIds else value.memberClockIds - id,
                                ))
                            })
                        }
                        if (id in value.memberAssistantIds && LocalToolOption.TimeInfo in assistant.localTools) {
                            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Text(stringResource(R.string.subagents_clock_permission), modifier = Modifier.weight(1f))
                                androidx.compose.material3.Switch(checked = id in value.memberClockIds, onCheckedChange = { enabled ->
                                    update(value.copy(memberClockIds = if (enabled) value.memberClockIds + id else value.memberClockIds - id))
                                })
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showMembers = false }) { Text(stringResource(android.R.string.ok)) } },
        )
    }
    CardGroup(title = { Text(stringResource(R.string.subagents_title)) }) {
        switchItem(checked = value.enabled, onCheckedChange = { update(value.copy(enabled = it)) },
            headlineContent = { Text(stringResource(R.string.subagents_enable)) },
            supportingContent = { Text(stringResource(R.string.subagents_description)) })
        if (value.enabled) {
            formItem {
                TextButton(onClick = { showMembers = true }) {
                    Text(stringResource(R.string.subagents_member_count, value.memberAssistantIds.size))
                }
            }
            formItem {
                TextButton(onClick = { showLimits = !showLimits }) { Text(stringResource(R.string.subagents_limits)) }
            }
            if (showLimits) formItem {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.subagents_concurrency))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SubagentConcurrency.entries.forEach { mode ->
                            TextButton(
                                modifier = Modifier.semantics { selected = value.concurrency == mode },
                                enabled = value.concurrency != mode,
                                onClick = { update(value.copy(concurrency = mode)) },
                            ) {
                                Text(stringResource(when (mode) {
                                    SubagentConcurrency.AUTO -> R.string.subagents_auto
                                    SubagentConcurrency.CUSTOM -> R.string.subagents_custom
                                    SubagentConcurrency.UNLIMITED -> R.string.subagents_unlimited
                                }))
                            }
                        }
                    }
                    Text(stringResource(R.string.subagents_auto_hint, recommendedSubagentConcurrency()))
                    if (value.concurrency == SubagentConcurrency.CUSTOM) {
                        Text(stringResource(R.string.subagents_custom_count))
                        OutlinedNumberInput(value = value.customConcurrency, onValueChange = {
                            if (it > 0) update(value.copy(customConcurrency = it))
                        }, modifier = Modifier.fillMaxWidth())
                    }
                    Text(stringResource(R.string.subagents_task_count))
                    OutlinedNumberInput(value = value.tasksPerBatch, onValueChange = {
                        if (it > 0) update(value.copy(tasksPerBatch = it))
                    }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.subagents_timeout))
                    OutlinedNumberInput(value = value.taskTimeoutSeconds, onValueChange = {
                        if (it > 0) update(value.copy(taskTimeoutSeconds = it))
                    }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.subagents_input_limit))
                    OutlinedNumberInput(value = value.contextCharacters, onValueChange = {
                        if (it > 0) update(value.copy(contextCharacters = it))
                    }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.subagents_result_limit))
                    OutlinedNumberInput(value = value.resultCharacters, onValueChange = {
                        if (it > 0) update(value.copy(resultCharacters = it))
                    }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}
