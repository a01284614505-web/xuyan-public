package me.rerere.rikkahub.ui.components.message.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.data.ai.subagents.resolveSubagentMembers
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.subagents.SUBAGENT_TOOL
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.data.ai.subagents.SubagentControls
import me.rerere.rikkahub.data.ai.subagents.SubagentSnapshot
import me.rerere.rikkahub.data.ai.subagents.SubagentStatus
import me.rerere.rikkahub.data.ai.subagents.subagentJson
import me.rerere.rikkahub.data.ai.subagents.truncateSubagentResult

internal object SubagentToolUI : ToolUIRenderer {
    override val toolName = SUBAGENT_TOOL

    @Composable
    override fun title(context: ToolUIContext): String {
        val result = context.tool.clientProgress?.let {
            runCatching { subagentJson.decodeFromString<SubagentSnapshot>(it) }.getOrNull()
        } ?: context.content?.let {
            runCatching { subagentJson.decodeFromString<SubagentSnapshot>(it.toString()) }.getOrNull()
        }
        val count = result?.tasks?.size ?: ((context.arguments as? JsonObject)?.get("tasks") as? JsonArray)?.size
        return when {
            result != null -> stringResource(R.string.subagents_progress_count,
                result.tasks.count { it.status !in setOf(SubagentStatus.RUNNING, SubagentStatus.QUEUED) }, result.tasks.size)
            count != null -> stringResource(R.string.subagents_batch_count, count)
            else -> stringResource(R.string.subagents_title)
        }
    }

    override fun hasSummary(context: ToolUIContext): Boolean = true

    @Composable
    override fun Summary(context: ToolUIContext) {
        val settings = LocalSettings.current
        val roster = remember(settings) { resolveSubagentMembers(settings) }
        val result = remember(context.tool, context.loading) {
            val parsed = (context.content?.toString()?.let {
                runCatching { subagentJson.decodeFromString<SubagentSnapshot>(it) }.getOrNull()
            } ?: context.tool.clientProgress?.let {
                runCatching { subagentJson.decodeFromString<SubagentSnapshot>(it) }.getOrNull()
            })
            if (!context.loading) parsed?.interrupted() else parsed
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            if (result == null) {
                Text(stringResource(R.string.subagents_approval_hint), style = MaterialTheme.typography.bodySmall)
                val arguments = context.arguments as? JsonObject
                val tasks = arguments?.get("tasks") as? JsonArray
                tasks?.forEach { item ->
                    val obj = item as? JsonObject
                    val key = obj.getStringContent("member")
                    val route = key?.let { roster[it] }
                    val member = when {
                        key == null -> stringResource(R.string.subagents_parent_member)
                        route == null -> stringResource(R.string.subagents_member_unavailable)
                        else -> "${route.label} · ${route.routeLabel}"
                    }
                    Text("$member — ${obj.getStringContent("id").orEmpty()}: ${obj.getStringContent("goal").orEmpty().take(250)}",
                        style = MaterialTheme.typography.bodySmall)
                }
            } else {
                result.tasks.forEach { task ->
                    val label = stringResource(when (task.status) {
                        SubagentStatus.QUEUED -> R.string.subagents_queued
                        SubagentStatus.RUNNING -> R.string.subagents_running
                        SubagentStatus.SUCCEEDED -> R.string.subagents_succeeded
                        SubagentStatus.FAILED -> R.string.subagents_failed
                        SubagentStatus.SKIPPED -> R.string.subagents_skipped
                        SubagentStatus.INTERRUPTED -> R.string.subagents_interrupted
                        SubagentStatus.CANCELLED -> R.string.subagents_cancelled
                    })
                    Text("${task.id}: $label" + (task.elapsedMs?.let { " · ${it} ms" } ?: ""), style = MaterialTheme.typography.labelLarge)
                    task.memberLabel?.let { Text(it + (task.modelLabel?.let { model -> " · $model" } ?: ""), style = MaterialTheme.typography.bodySmall) }
                    task.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    val runId = result.runId
                    if (context.loading && runId != null && task.status in setOf(SubagentStatus.QUEUED, SubagentStatus.RUNNING)) {
                        TextButton(onClick = { SubagentControls.cancel(runId, task.id) }) { Text(stringResource(R.string.subagents_cancel_task)) }
                    }
                    task.result?.let {
                        val preview = truncateSubagentResult(it, 300)
                        Text(preview.text + if (preview.truncated || task.truncated) "…" else "", style = MaterialTheme.typography.bodySmall)
                    }
                }
                val failed = result.tasks.filter { it.status in setOf(SubagentStatus.FAILED, SubagentStatus.SKIPPED, SubagentStatus.INTERRUPTED, SubagentStatus.CANCELLED) }
                if (!context.loading && failed.isNotEmpty()) {
                    val ids = failed.joinToString(", ") { it.id }
                    val prompt = stringResource(R.string.subagents_retry_prompt, ids, context.tool.toolCallId.take(128))
                    val clipboard = LocalClipboardManager.current
                    Text(stringResource(R.string.subagents_retry_hint, ids), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { clipboard.setText(AnnotatedString(prompt)) }) {
                        Text(stringResource(R.string.subagents_copy_retry))
                    }
                }
            }
        }
    }
}
