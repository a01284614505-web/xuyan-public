package me.rerere.rikkahub.ui.pages.memory

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import me.rerere.rikkahub.ui.components.ui.CardGroup
import org.koin.compose.koinInject

@Composable
fun MemoryRecallSection(memoryId: String, onOpenMemory: (String) -> Unit) {
    val graph: MemoryGraphRepository = koinInject()
    var expanded by remember(memoryId) { mutableStateOf(false) }
    var query by remember(memoryId) { mutableStateOf("") }
    Column {
        TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "收起记忆检索" else "检索记忆（本地全文与语义）") }
        if (expanded) {
            val result by remember(memoryId, query) { graph.observeRecall(memoryId, query) }
                .collectAsStateWithLifecycle(initialValue = null)
            CardGroup {
                formItem {
                    OutlinedTextField(query, { query = it.take(500) }, label = { Text("查找记忆") }, modifier = Modifier.fillMaxWidth())
                }
                if (query.isNotBlank()) {
                    item(headlineContent = { Text(if (result?.semanticStatus == "local_lsa") "本地全文 + LSA 语义排序" else "全文结果 · 语义通道未就绪") },
                        supportingContent = { Text("LSA 从本地语料学习共现关系，能力受语料限制，不调用外部 embedding。语义分解最多 160 条，最多显示 15 条结果。") })
                    result?.hits?.forEach { hit ->
                        item(
                            headlineContent = { Text(hit.document.text) },
                            supportingContent = { Text(hit.document.path + if (hit.document.entryId != null) " · 条目来源" else " · 旧记录/文件来源") },
                            onClick = { onOpenMemory(hit.document.path) },
                        )
                    }
                    if (result?.hits?.isEmpty() == true) item(headlineContent = { Text("没有可读取的匹配记忆") })
                }
            }
        }
    }
}
