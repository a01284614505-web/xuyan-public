package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ToolResultArchive
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.ToolArchivePreferences
import me.rerere.rikkahub.ui.components.ui.CardGroup
import java.util.Locale

@Composable
internal fun ToolArchiveSettingsCard() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var capacity by remember { mutableStateOf(ToolArchivePreferences.capacityMiB(context)) }
    var draft by remember { mutableStateOf(capacity.toString()) }
    var usage by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        usage = withContext(Dispatchers.IO) { ToolArchivePreferences.bytesUsed(context) }
    }
    fun changeCapacity(value: Int) {
        busy = true
        scope.launch {
            usage = withContext(Dispatchers.IO) {
                ToolArchivePreferences.setCapacityMiB(context, value)
                ToolArchivePreferences.bytesUsed(context)
            }
            capacity = value
            draft = value.toString()
            busy = false
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.tool_archive_clear)) },
            text = { Text(stringResource(R.string.tool_archive_clear_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    busy = true
                    scope.launch {
                        usage = withContext(Dispatchers.IO) { ToolArchivePreferences.clear(context) }
                        busy = false
                    }
                }) { Text(stringResource(R.string.common_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    CardGroup(title = { Text(stringResource(R.string.tool_archive_title)) }) {
        formItem {
            Text(stringResource(R.string.tool_archive_explanation))
            Text(stringResource(R.string.tool_archive_usage,
                usage?.let { String.format(Locale.ROOT, "%.2f", it.toDouble() / ToolResultArchive.MIB) } ?: "—",
                capacity))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(32, 64, 128).forEach { size ->
                    TextButton(onClick = { changeCapacity(size) }, enabled = !busy && capacity != size) {
                        Text("$size MiB")
                    }
                }
            }
            OutlinedTextField(
                value = draft,
                onValueChange = { value -> draft = value.filter(Char::isDigit).take(3) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                label = { Text(stringResource(R.string.tool_archive_custom_limit)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val value = draft.toIntOrNull()
                TextButton(onClick = { value?.let(::changeCapacity) }, enabled = !busy && value != null && value in 8..512 && value != capacity) {
                    Text(stringResource(R.string.common_confirm))
                }
                TextButton(onClick = {
                    busy = true
                    scope.launch {
                        usage = withContext(Dispatchers.IO) { ToolArchivePreferences.bytesUsed(context) }
                        busy = false
                    }
                }, enabled = !busy) { Text(stringResource(R.string.tool_archive_refresh)) }
                TextButton(onClick = { confirm = true }, enabled = !busy && (usage ?: 0) > 0) {
                    Text(stringResource(R.string.tool_archive_clear))
                }
            }
        }
    }
}
