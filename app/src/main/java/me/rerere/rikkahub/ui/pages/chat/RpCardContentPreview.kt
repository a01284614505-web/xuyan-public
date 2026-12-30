package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.data.rp.RpCharacterCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shared read-only card content: all fields reachable, parent owns vertical scrolling. */
@Composable
internal fun RpCardContentPreview(card: RpCharacterCard) {
    var sections by remember(card) { mutableStateOf(emptyList<CardContentSection>()) }
    LaunchedEffect(card) { sections = withContext(Dispatchers.Default) { card.contentSections() } }
    var selected by remember(card) { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var page by remember(card, selected) { mutableIntStateOf(0) }
    val section = sections.getOrNull(selected) ?: run { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val count = cardContentPageCount(section.text)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box {
            TextButton(onClick = { menu = true }, modifier = Modifier.fillMaxWidth()) {
                Text(section.label + " · 选择查看内容", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                sections.forEachIndexed { index, item -> DropdownMenuItem(text = { Text(item.label) }, onClick = { selected = index; menu = false }) }
            }
        }
        if (count > 1) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { page-- }, enabled = page > 0) { Text("上一页") }
            Text("${page + 1}/$count", Modifier.weight(1f))
            TextButton(onClick = { page++ }, enabled = page + 1 < count) { Text("下一页") }
        }
        SelectionContainer { Text(cardContentPage(section.text, page), style = MaterialTheme.typography.bodyMedium) }
    }
}
