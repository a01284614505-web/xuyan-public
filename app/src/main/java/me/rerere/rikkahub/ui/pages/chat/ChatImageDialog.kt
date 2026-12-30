package me.rerere.rikkahub.ui.pages.chat

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.ImageGenSize
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.UsageRecorder
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.service.*
import org.koin.compose.koinInject

internal val LocalChatImage = compositionLocalOf<((UIMessage?, String) -> Unit)?> { null }

private data class Preview(val chat: Conversation, val target: ImageTarget?, val text: String?)

@Composable
internal fun ChatImageHost(chat: Conversation, settings: Settings, content: @Composable () -> Unit) {
    var preview by remember(chat.id) { mutableStateOf<Preview?>(null) }
    val open: (UIMessage?, String) -> Unit = { message, draft ->
        val text = if (message == null) draft else chat.currentMessages.firstOrNull { it.id == message.id }
            ?.parts?.filterIsInstance<UIMessagePart.Text>()?.joinToString("\n") { it.text }
        preview = Preview(chat, settings.chatImageTarget(), text)
    }
    CompositionLocalProvider(LocalChatImage provides open) { content() }
    preview?.let { ChatImageDialog(it) { preview = null } }
}

@Composable
private fun ChatImageDialog(preview: Preview, close: () -> Unit) {
    val target = preview.target
    val chat = preview.chat
    val initial = preview.text
    if (target == null || initial == null) {
        AlertDialog(
            onDismissRequest = close,
            text = { Text(stringResource(if (target == null) R.string.chat_image_unavailable else R.string.chat_image_changed)) },
            confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
        )
        return
    }

    val service = koinInject<ChatService>()
    val manager = koinInject<ProviderManager>()
    val usage = koinInject<UsageRecorder>()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("chat_image_presets", Context.MODE_PRIVATE) }
    val presetKey = target.presetKey
    var preset by remember {
        mutableStateOf(ImagePreset(
            prefs.getString("$presetKey.style", "").orEmpty(),
            prefs.getString("$presetKey.positive", "").orEmpty(),
            ImageGenSize.entries.firstOrNull { target.supportsSize && it.value == prefs.getString("$presetKey.size", null) }
                ?: ImageGenSize.AUTO,
        ))
    }
    var text by remember { mutableStateOf(initial) }
    var character by remember { mutableStateOf("") }
    var scene by remember { mutableStateOf("") }
    val rp = chat.config?.rp
    val description = rp?.profile?.description.orEmpty().ifBlank { rp?.card?.profile?.description.orEmpty() }
    val scenario = rp?.profile?.scenario.orEmpty().ifBlank { rp?.card?.profile?.scenario.orEmpty() }
    val prompt = preset.prompt(text, character, scene)
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableIntStateOf(0) }
    var reviewing by remember { mutableStateOf(false) }
    val idle = job == null
    val cancel = {
        job?.cancel()
        close()
    }

    AlertDialog(
        onDismissRequest = { if (idle) close() },
        title = { Text(stringResource(R.string.chat_image_generate)) },
        text = {
            Column(Modifier.verticalScroll(key(reviewing) { rememberScrollState() }), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${target.provider.name} · ${target.host}\n${target.model.displayName} · ${target.model.modelId}")
                Text(stringResource(R.string.chat_image_notice))
                if (error != 0) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                if (!reviewing) {
                    ImageField(R.string.chat_image_prompt, text) { text = it }
                    if (description.isNotBlank() && character.isEmpty()) {
                        TextButton(onClick = { character = description }) { Text(stringResource(R.string.chat_image_character)) }
                    } else ImageField(R.string.chat_image_character, character) { character = it }
                    if (scenario.isNotBlank() && scene.isEmpty()) {
                        TextButton(onClick = { scene = scenario }) { Text(stringResource(R.string.chat_image_scene)) }
                    } else ImageField(R.string.chat_image_scene, scene) { scene = it }
                    ImageField(R.string.chat_image_style, preset.style) { preset = preset.copy(style = it) }
                    ImageField(R.string.chat_image_positive, preset.positive) { preset = preset.copy(positive = it) }
                    if (target.supportsSize) {
                        var expanded by remember { mutableStateOf(false) }
                        TextButton(onClick = { expanded = true }) {
                            Text(stringResource(R.string.chat_image_size) + " · " + preset.size.value)
                            DropdownMenu(expanded, { expanded = false }) {
                                ImageGenSize.entries.forEach { size ->
                                    DropdownMenuItem(text = { Text(size.value) }, onClick = {
                                        preset = preset.copy(size = size)
                                        expanded = false
                                    })
                                }
                            }
                        }
                    }
                    var saved by remember(preset) { mutableStateOf(false) }
                    TextButton(onClick = {
                        prefs.edit().putString("$presetKey.style", preset.style).putString("$presetKey.positive", preset.positive)
                            .putString("$presetKey.size", preset.size.value).apply()
                        saved = true
                    }) { Text(stringResource(if (saved) R.string.chat_image_saved else R.string.chat_image_save)) }
                } else {
                    if (!idle) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.chat_image_size) + " · " + preset.size.value)
                    Text(stringResource(R.string.chat_image_preview), style = MaterialTheme.typography.titleSmall)
                    Text(prompt)
                }
            }
        },
        dismissButton = {
            if (reviewing && idle) {
                TextButton(onClick = {
                    reviewing = false
                    error = 0
                }) { Text(stringResource(R.string.edit)) }
            } else TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) }
        },
        confirmButton = {
            Button(enabled = idle && prompt.isNotBlank(), onClick = {
                if (job != null) return@Button
                if (!reviewing) {
                    reviewing = true
                    return@Button
                }
                error = 0
                val size = preset.size
                job = scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            service.generateChatImage(chat, target, prompt, size, manager, usage)
                        }
                        close()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = when (e) {
                            is ImageChatChanged -> R.string.chat_image_changed
                            is InvalidImageResult -> R.string.chat_image_invalid
                            else -> R.string.chat_image_failed
                        }
                    } finally {
                        job = null
                    }
                }
            }) { Text(stringResource(if (reviewing) R.string.chat_image_generate else R.string.chat_image_review)) }
        },
    )
}

@Composable
private fun ImageField(label: Int, value: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, maxLines = 5)
}
