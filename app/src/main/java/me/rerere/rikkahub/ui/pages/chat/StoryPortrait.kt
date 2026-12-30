package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.rp.RpConfig

@Composable
internal fun StoryPortrait(story: String, rp: RpConfig?, refresh: Boolean) {
    if (rp?.enabled != true) return
    val binding = remember(story, rp.profile.character, rp.card) {
        portraitKey(story, rp.profile.character, rp.card?.source?.toString().orEmpty())
    }
    key(binding) { PortraitDisplayPanel(binding, refresh) }
}

@Composable
private fun PortraitDisplayPanel(binding: String, refresh: Boolean) {
    val context = LocalContext.current
    val store = remember { PortraitStore(context.applicationContext, binding) }
    var config by remember { mutableStateOf<PortraitConfig?>(null) }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var collapsed by rememberSaveable { mutableStateOf(false) }
    // The RP editor writes the same local store. Reload when it closes (and when
    // this story/role changes); never allocate/decode an image for disabled portraits.
    LaunchedEffect(refresh) {
        val (saved, image) = withContext(Dispatchers.IO) {
            val next = store.load()
            next to if (next.enabled) store.read(next.selected)?.asImageBitmap() else null
        }
        config = saved
        bitmap = image
    }
    val display = portraitDisplay(true, config, bitmap != null, collapsed)
    if (display == PortraitDisplay.Hidden) return
    val label = checkNotNull(config).let { it.labels[it.selected] }
    TextButton(onClick = { collapsed = !collapsed }, modifier = Modifier.fillMaxWidth()) {
        Text("立绘 · $label · " + if (collapsed) "展开" else "收起", maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (display == PortraitDisplay.Expanded) bitmap?.let { image ->
        Image(image, label, Modifier.fillMaxWidth().height(104.dp))
    }
}

/** Configuration exists only inside current-conversation RP settings. Keep the same
 * on-disk key as 206 so installed image slots and labels are not migrated or lost. */
@Composable
internal fun PortraitSettings(story: String, rp: RpConfig) {
    val name = rp.profile.character
    val binding = remember(story, name, rp.card) { portraitKey(story, name, rp.card?.source?.toString().orEmpty()) }
    key(binding) { PortraitPanel(binding, name) }
}

@Composable
private fun PortraitPanel(binding: String, name: String) {
    val context = LocalContext.current
    val store = remember { PortraitStore(context.applicationContext, binding) }
    var config by remember { mutableStateOf<PortraitConfig?>(null) }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var pending by rememberSaveable { mutableIntStateOf(-1) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun update(action: () -> Unit) {
        if (busy) return
        busy = true
        error = false
        scope.launch {
            try {
                val (next, image) = withContext(Dispatchers.IO) {
                    action()
                    val saved = store.load()
                    saved to if (saved.enabled || editing) store.read(saved.selected)?.asImageBitmap() else null
                }
                config = next
                bitmap = image
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = true
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(LocalPortraitPicker()) { uri ->
        val slot = pending
        pending = -1
        if (uri != null && slot in portraitDefaults.indices) {
            update { store.importImage(context, slot, uri) }
        }
    }
    LaunchedEffect(Unit) { update {} }
    val current = config ?: return
    val slot = current.selected
    val label = current.labels[slot]
    val preview = bitmap
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("角色立绘", style = MaterialTheme.typography.titleMedium)
                Text(if (current.enabled) "已启用 · " + (if (preview == null) "当前表情暂无图片" else label) else "未启用 · 不占聊天空间", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = current.enabled, enabled = !busy && pending == -1,
                onCheckedChange = { enabled -> update { store.save(current.copy(enabled = enabled)) } })
            TextButton(enabled = !busy, onClick = { editing = true; update {} }) { Text("配置") }
        }
        Text("仅本会话，本机保存；立绘单独即时保存，不需要再保存 RP 草稿。", style = MaterialTheme.typography.bodySmall)
    }
    if (!editing) return
    var draft by remember(slot, label) { mutableStateOf(label) }
    val ready = !busy && pending == -1
    AlertDialog(
        onDismissRequest = { if (!busy) editing = false },
        title = { Text("立绘 · " + name.ifBlank { "当前角色" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("仅存本机，绑定当前故事与角色，不随备份导出。")
                current.labels.forEachIndexed { index, value ->
                    TextButton(
                        onClick = { update { store.save(current.copy(selected = index)) } },
                        enabled = ready,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (index == slot) "✓ $value" else value) }
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.length <= 16 && it.none(Char::isISOControl)) draft = it },
                    singleLine = true,
                    label = { Text("表情名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = { update { store.save(current.rename(draft)) } },
                    enabled = ready && draft.isNotBlank() && draft.trim() != label,
                ) { Text("保存名称") }
                if (preview == null) Text("此表情暂无图片")
                else Image(preview, label, Modifier.fillMaxWidth().height(128.dp))
                Text("PNG / JPEG / WebP，最大 4 MiB、800 万像素，单边 ≤ 4096。")
                if (error) Text("操作失败，请检查图片格式、大小或存储空间。", color = MaterialTheme.colorScheme.error)
                TextButton(enabled = ready, onClick = {
                    pending = slot
                    try {
                        picker.launch(arrayOf("image/png", "image/jpeg", "image/webp"))
                    } catch (_: Exception) {
                        pending = -1
                        error = true
                    }
                }) { Text(if (preview == null) "选择本地图片" else "替换图片") }
                if (preview != null) {
                    TextButton(enabled = ready, onClick = { update { store.remove(slot) } }) { Text("移除本机副本") }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy && pending == -1, onClick = { editing = false }) { Text("完成") } },
    )
}
