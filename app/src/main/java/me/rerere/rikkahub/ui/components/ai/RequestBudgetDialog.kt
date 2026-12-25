package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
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

/** Only the active conversation's own screen may present the pending decision. */
@Composable
fun RequestBudgetDialog(conversationId: Uuid, broker: RequestBudgetPromptBroker = koinInject()) {
    val id = conversationId.toString()
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, id, broker) {
        var open = false
        fun update() {
            val active = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (active != open) {
                open = active
                if (active) broker.openConversation(id) else broker.closeConversation(id)
            }
        }
        val observer = LifecycleEventObserver { _, _ -> update() }
        owner.lifecycle.addObserver(observer)
        update()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            if (open) broker.closeConversation(id)
        }
    }
    val pending by broker.pending.collectAsStateWithLifecycle()
    val current = pending[id] ?: return
    val prompt = current.prompt
    fun choose(decision: RequestBudgetDecision) { broker.answer(id, current.id, decision) }
    AlertDialog(
        onDismissRequest = { choose(RequestBudgetDecision.CANCEL) },
        title = { Text(stringResource(R.string.request_budget_alert_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.request_budget_alert_message, prompt.estimated, prompt.limit))
                Text(stringResource(R.string.request_budget_alert_preserve))
                FilledTonalButton(modifier = Modifier.fillMaxWidth(), enabled = prompt.canRemoveSearch,
                    onClick = { choose(RequestBudgetDecision.REMOVE_SEARCH) }) {
                    Text(stringResource(R.string.request_budget_remove_search))
                }
                FilledTonalButton(modifier = Modifier.fillMaxWidth(), enabled = prompt.canRemoveTools,
                    onClick = { choose(RequestBudgetDecision.REMOVE_TOOLS) }) {
                    Text(stringResource(R.string.request_budget_remove_tools))
                }
                if (!prompt.canSendOnce) Text(stringResource(R.string.request_budget_hard_limit))
                FilledTonalButton(modifier = Modifier.fillMaxWidth(), enabled = prompt.canSendOnce,
                    onClick = { choose(RequestBudgetDecision.SEND_ONCE) }) {
                    Text(stringResource(R.string.request_budget_send_once))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { choose(RequestBudgetDecision.CANCEL) }) { Text(stringResource(R.string.cancel)) }
        },
    )
}
