package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.rp.*

/** One replay per selected history, shared by all visible rows. Never reuse another branch's floors. */
@Composable
internal fun rememberStoryReplay(conversation: Conversation, loading: Boolean): RpMvuReplay? {
    val config = conversation.config?.rp ?: return null
    if (loading || !config.enabled || !config.extensions.statusEnabled || !config.extensions.mvu.enabled) return null
    return key(config, conversation.messageNodes) {
        produceState<RpMvuReplay?>(null) {
            value = withContext(Dispatchers.Default) { RpMvu.replay(config, conversation.currentMessages) }
        }.value
    }
}

@Composable
internal fun StoryStatus(cards: List<String>, floor: JsonObject?, rules: JsonObject?) {
    val fields = remember(cards, floor, rules) {
        val variables = floor?.get("stat_data") as? JsonObject
        val live = variables?.let { StoryFields.variables(it, rules) }.orEmpty()
        val labels = live.map { it.label }.toSet()
        (live + cards.take(4).flatMap { StoryFields.static(it) }.filterNot { it.label in labels }).take(16)
    }
    if (fields.isEmpty()) return
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            fields.forEach { field ->
                if (field.label.isNotEmpty()) {
                    Text(field.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                Text(field.value, style = MaterialTheme.typography.bodyMedium)
                field.progress?.let { fraction ->
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun StoryRuleEditor(options: RpMvuOptions, update: (RpMvuOptions) -> Unit) {
    var draft by remember(options.constraints) { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    TextButton(onClick = {
        draft = options.constraints?.toString() ?: "{}"
        error = false
    }) { Text(stringResource(R.string.rp_native_rules)) }
    draft?.let { text ->
        AlertDialog(
            onDismissRequest = { draft = null },
            title = { Text(stringResource(R.string.rp_native_rules)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.rp_native_rule_help), style = MaterialTheme.typography.bodySmall)
                    Text("""{"/HP":{"type":"integer","min":0,"max":100}}""", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = text,
                        onValueChange = { if (it.length <= 8192) draft = it },
                        isError = error,
                        minLines = 3,
                        maxLines = 6,
                    )
                    if (error) Text(stringResource(R.string.rp_native_invalid), color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val rules = runCatching { RpMvu.constraints(text) }.getOrNull()
                    if (rules == null) error = true else {
                        update(options.copy(constraints = rules.takeIf { it.isNotEmpty() }))
                        draft = null
                    }
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { draft = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}
