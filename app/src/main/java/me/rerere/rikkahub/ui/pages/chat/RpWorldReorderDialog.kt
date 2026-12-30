package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.rikkahub.data.rp.RpWorld
import me.rerere.rikkahub.ui.components.ui.longPressReorder
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** In-app pick-up-and-move list: no ClipData or cross-app drag/drop. */
@Composable
internal fun RpWorldReorderDialog(basis: RpWorld, onDismiss: () -> Unit, onConfirm: (List<Int>) -> Unit) {
    var order by remember(basis) { mutableStateOf(basis.rows.indices.toList()) }
    val listState = rememberLazyListState()
    fun move(from: Int, to: Int) {
        order = moveWorldRowOrder(order, from, to)
    }
    val reorder = rememberReorderableLazyListState(listState) { from, to ->
        move(order.indexOf(from.key as? Int ?: -1), order.indexOf(to.key as? Int ?: -1))
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.85f), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("排序世界书词条", style = MaterialTheme.typography.titleLarge)
                Text("长按拖柄拖动 · ${order.size} 条 · 确认后更新当前草稿", style = MaterialTheme.typography.bodySmall)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(order, key = { _, original -> original }) { index, original ->
                        val row = basis.rows[original]
                        ReorderableItem(reorder, key = original) { dragging ->
                            Surface(
                                color = if (dragging) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                                shape = MaterialTheme.shapes.medium,
                            ) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(48.dp).then(longPressReorder(dragging)).semantics {
                                        customActions = buildList {
                                            if (index > 0) add(CustomAccessibilityAction("上移") { move(index, index - 1); true })
                                            if (index < order.lastIndex) add(CustomAccessibilityAction("下移") { move(index, index + 1); true })
                                        }
                                    }, contentAlignment = Alignment.Center) {
                                        Icon(HugeIcons.Menu03, "长按移动词条", modifier = Modifier.size(18.dp))
                                    }
                                    Column(Modifier.weight(1f).padding(vertical = 8.dp, horizontal = 4.dp)) {
                                        Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                                        Text(row.text.take(160), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                    }
                                    Text("${index + 1}", modifier = Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    TextButton(onClick = { onConfirm(order) }) { Text("确认排序") }
                }
            }
        }
    }
}
