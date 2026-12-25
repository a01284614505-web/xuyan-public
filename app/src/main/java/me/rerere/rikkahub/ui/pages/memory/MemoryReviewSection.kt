package me.rerere.rikkahub.ui.pages.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import me.rerere.rikkahub.ui.components.ui.CardGroup
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId

@Composable
fun MemoryReviewSection(memoryId: String, onOpenMemory: (String) -> Unit) {
    val graph: MemoryGraphRepository = koinInject()
    var days by remember(memoryId) { mutableStateOf(7) }
    val review by remember(memoryId, days) { graph.observeReview(memoryId, days) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("阶段回顾 · 真实记录摘录")
        Text("仅汇总仍有有效条目证据的手记与经历，不生成新事实。日期是来源消息的记录日期，未必是事件发生日期。最多显示最近 100 条。")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(7, 30, 90).forEach { period ->
                FilterChip(selected = days == period, onClick = { days = period }, label = { Text("最近 $period 天") })
            }
        }
        val groups = review.groupBy { Instant.ofEpochMilli(it.recordedAt).atZone(ZoneId.systemDefault()).toLocalDate() }
        if (groups.isEmpty()) Text("此时间段没有可验证的手记或经历条目。旧文件仍可在记忆页阅读。")
        groups.forEach { (date, entries) ->
            CardGroup(title = { Text(date.toString()) }) {
                entries.forEach { record ->
                    item(
                        headlineContent = { Text(record.entry.evidence.text) },
                        supportingContent = { Text("原文摘录：${record.entry.evidence.quote}\n${record.entry.path}") },
                        onClick = { onOpenMemory(record.entry.path) },
                    )
                }
            }
        }
    }
}
