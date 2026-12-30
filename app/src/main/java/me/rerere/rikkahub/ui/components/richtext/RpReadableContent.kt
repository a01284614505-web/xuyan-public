package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import coil3.compose.AsyncImage
import me.rerere.rikkahub.data.rp.RpReadableMarkup
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.context.LocalWorkspaceId
import me.rerere.rikkahub.ui.pages.chat.LocalDirectRpMarkup
import me.rerere.rikkahub.ui.pages.chat.LocalInteractiveStory
import org.koin.compose.koinInject

internal val LocalRpReadableMarkup = staticCompositionLocalOf { false }

/** Native collapsible reading regions, not a separate scrollable WebView. */
@Composable
internal fun RpReadableContent(
    source: String,
    modifier: Modifier,
    renderMarkdown: @Composable (String, Modifier) -> Unit,
    depth: Int = 0,
    renderNested: (@Composable (String, Modifier) -> Unit)? = null,
) {
    val nodes = remember(source, depth) {
        if (depth >= 12) listOf(RpReadableMarkup.Node.Markdown(0, source))
        else RpReadableMarkup.split(source)
    }
    if (nodes.all { it is RpReadableMarkup.Node.Markdown }) {
        renderMarkdown(source, modifier)
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (node in nodes) when (node) {
            is RpReadableMarkup.Node.Markdown -> if (node.text.isNotBlank()) {
                key(node.offset) { renderMarkdown(node.text, Modifier.fillMaxWidth()) }
            }
            is RpReadableMarkup.Node.Fold -> key(node.offset, node.summary, node.open) {
                var expanded by rememberSaveable(node.open) { mutableStateOf(node.open) }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(8.dp)) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(role = Role.Button) { expanded = !expanded }
                                .semantics { stateDescription=if(expanded)"已展开" else "已折叠" }.padding(6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(if (expanded) "▾" else "▸")
                            Column(Modifier.weight(1f)) {
                                CompositionLocalProvider(LocalInteractiveStory provides null, LocalDirectRpMarkup provides false) {
                                    if (node.summary.isBlank()) Text("详细内容")
                                    else renderMarkdown(node.summary, Modifier.fillMaxWidth())
                                }
                            }
                        }
                        if (expanded) CompositionLocalProvider(LocalDirectRpMarkup provides false) {
                            val foldedModifier = Modifier.fillMaxWidth().padding(start = 5.dp, top = 4.dp)
                            if (renderNested != null) renderNested(node.body, foldedModifier)
                            else RpReadableContent(node.body, foldedModifier, renderMarkdown, depth + 1)
                        }
                    }
                }
            }
            is RpReadableMarkup.Node.Image -> key(node.offset, node.src, node.alt) {
                RpSafeImage(node.src, node.alt, Modifier.fillMaxWidth())
            }
            is RpReadableMarkup.Node.Title -> key(node.offset) {
                Text(node.text, style = MaterialTheme.typography.titleSmall)
            }
            is RpReadableMarkup.Node.Graphic -> key(node.offset, node.html) {
                // The existing static card has a deny-all WebView, no script or host bridge.
                me.rerere.rikkahub.ui.pages.chat.RpDirectMarkupCard(node.html, Modifier.fillMaxWidth())
            }
        }
    }
}

/** An external image never reaches the loader until this exact URL is approved. */
@Composable
internal fun RpSafeImage(raw: String, alt: String?, modifier: Modifier = Modifier) {
    val source = remember(raw) { RpReadableMarkup.imageSource(raw) }
    val workspace = LocalWorkspaceId.current
    val label = alt?.takeIf { it.isNotBlank() } ?: "图片"
    if(source is RpReadableMarkup.ImageSource.InlineRaster){
        val safeAlt=label.take(160).replace("&","&amp;").replace("<","&lt;").replace("\"","&quot;")
        me.rerere.rikkahub.ui.pages.chat.RpDirectMarkupCard("<img src=\""+source.source+"\" alt=\""+safeAlt+"\">",modifier)
        return
    }
    var approved by remember(raw, workspace) { mutableStateOf(false) }
    val model: String? = when (source) {
        is RpReadableMarkup.ImageSource.Remote -> source.url.takeIf { approved }
        is RpReadableMarkup.ImageSource.Workspace -> if (workspace != null) {
            val repository: WorkspaceRepository = koinInject()
            produceState<String?>(null, workspace, source.path) {
                value = repository.resolveAbsoluteFile(workspace, source.path)?.absolutePath
            }.value
        } else null
        is RpReadableMarkup.ImageSource.InlineRaster, RpReadableMarkup.ImageSource.Unavailable -> null
    }
    var failed by remember(model) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            model != null && !failed -> AsyncImage(
                model = model,
                contentDescription = label,
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp, max = 360.dp),
                onError = { failed = true },
            )
            model != null -> Text("$label · 图片无法读取", style = MaterialTheme.typography.bodySmall)
            source is RpReadableMarkup.ImageSource.Remote && !approved -> {
                Text("$label · 外部图片（${source.host}）", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { approved = true }) { Text("允许加载此图片") }
            }
            else -> Text("$label · 图片尚不可用或不属于当前工作区", style = MaterialTheme.typography.bodySmall)
        }
    }
}
