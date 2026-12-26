package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ai.provider.RequestBudgetDecision
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.RequestBudgetPromptBroker
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

/** One foreground dialog above navigation; pending generation is independent of the open chat. */
@Composable
fun RequestBudgetDialog(broker: RequestBudgetPromptBroker = koinInject()) {
    val owner = LocalLifecycleOwner.current
    val host = remember { Uuid.random() }
    DisposableEffect(owner, host, broker) {
        fun update() {
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) broker.resumeHost(host)
            else broker.pauseHost(host)
        }
        val observer = LifecycleEventObserver { _, _ -> update() }
        owner.lifecycle.addObserver(observer)
        update()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            broker.pauseHost(host)
        }
    }
    val presentation by broker.presentation.collectAsStateWithLifecycle()
    if (presentation.host != host) return
    val current = presentation.queue.firstOrNull()
    if (current == null) {
        presentation.notices.firstOrNull()?.let { notice ->
            key(notice.id) { BudgetReminderPopup(notice) { broker.dismissNotice(host, notice.id) } }
        }
        return
    }
    val prompt = current.prompt
    val source = prompt.source
    fun choose(decision: RequestBudgetDecision) { broker.answer(host, prompt.sessionId, current.id, decision) }
    key(current.id) {
    AlertDialog(
        onDismissRequest = { choose(RequestBudgetDecision.CANCEL) },
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.request_budget_source_conversation,
                    source?.conversationTitle?.ifBlank { null } ?: stringResource(R.string.request_budget_source_unnamed)),
                    modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.request_budget_source_assistant,
                    source?.assistantName?.ifBlank { null } ?: stringResource(R.string.request_budget_source_unknown_assistant)),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                source?.modelName?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (presentation.queue.size > 1) Text(stringResource(R.string.request_budget_queue_count, presentation.queue.size - 1),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.request_budget_alert_title))
            }
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.request_budget_alert_message, prompt.actualTokens, prompt.limit))
                Text(stringResource(R.string.request_budget_alert_preserve))
                if (prompt.modelWindow != null && prompt.outputReserve != null) Text(
                    stringResource(R.string.request_budget_model_window, prompt.modelWindow!!, prompt.outputReserve!!),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (prompt.timeoutSeconds > 0) Text(stringResource(R.string.request_budget_timeout_info, prompt.timeoutSeconds), style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(modifier = Modifier.fillMaxWidth(), enabled = prompt.canRemoveSearch,
                    onClick = { choose(RequestBudgetDecision.REMOVE_SEARCH) }) {
                    Text(stringResource(R.string.request_budget_remove_search))
                }
                if (!prompt.canRemoveSearch) Text(stringResource(R.string.request_budget_no_search), style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(modifier = Modifier.fillMaxWidth(), enabled = prompt.canRemoveTools,
                    onClick = { choose(RequestBudgetDecision.REMOVE_TOOLS) }) {
                    Text(stringResource(R.string.request_budget_remove_tools))
                }
                if (!prompt.canRemoveTools) Text(stringResource(R.string.request_budget_no_tools), style = MaterialTheme.typography.bodySmall)
                FilledTonalButton(modifier = Modifier.fillMaxWidth(), enabled = prompt.canSendOnce,
                    onClick = { choose(RequestBudgetDecision.SEND_ONCE) }) {
                    Text(stringResource(R.string.request_budget_send_once))
                }
                if (prompt.canSendTurn) TextButton(modifier = Modifier.fillMaxWidth(), onClick = { choose(RequestBudgetDecision.SEND_TURN) }) {
                    Text(stringResource(R.string.request_budget_send_turn), style = MaterialTheme.typography.bodySmall)
                }
                if (prompt.canSendTurn) prompt.nextReminderAbove?.let {
                    Text(stringResource(R.string.request_budget_next_reminder, it), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { choose(RequestBudgetDecision.CANCEL) }) { Text(stringResource(R.string.cancel)) }
        },
    )
    }
}


/** A non-focusable banner above navigation; it neither interrupts nor approves generation. */
@Composable
private fun BudgetReminderPopup(notice: RequestBudgetPromptBroker.Notice, dismiss: () -> Unit) {
    val observation = notice.observation
    val source = observation.source
    LaunchedEffect(notice.id) {
        delay(9000)
        dismiss()
    }
    Box(
        modifier = Modifier.fillMaxWidth().statusBarsPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Card(
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp).widthIn(max = 480.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.request_budget_source_conversation,
                        source?.conversationTitle?.ifBlank { null } ?: stringResource(R.string.request_budget_source_unnamed)),
                    maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    stringResource(R.string.request_budget_source_assistant,
                        source?.assistantName?.ifBlank { null } ?: stringResource(R.string.request_budget_source_unknown_assistant)),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                )
                source?.modelName?.takeIf(String::isNotBlank)?.let {
                    Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    stringResource(if (observation.approachingModelWindow) R.string.request_budget_window_notice
                        else R.string.request_budget_notice_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    stringResource(R.string.request_budget_alert_message, observation.actualTokens ?: 0L, observation.limit),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (observation.modelWindow != null && observation.outputReserve != null) Text(
                    stringResource(R.string.request_budget_model_window, observation.modelWindow!!, observation.outputReserve!!),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(stringResource(R.string.request_budget_notice_continues), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = dismiss, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.request_budget_notice_dismiss))
                }
            }
        }
    }
}
