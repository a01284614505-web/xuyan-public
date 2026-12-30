package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/** The provider's last measurement is not an estimate of the next unsent request. */
internal fun rpBudgetFraction(measuredTokens: Long?, limit: Int): Float? =
    measuredTokens?.takeIf { it >= 0 && limit > 0 }
        ?.let { (it.toDouble() / limit).coerceIn(0.0, 1.0).toFloat() }

private fun rpBudgetModeLabel(budgetOverride: Int?, limit: Int): String = when (budgetOverride) {
    null -> if (limit > 0) "继承 · $limit tokens" else "继承 · 预算提醒关闭"
    0 -> "本会话预算提醒关闭"
    else -> "$limit tokens"
}

@Composable
internal fun RpContextBudgetSummary(
    measuredTokens: Long?,
    budgetOverride: Int?,
    globalBudget: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val limit = budgetOverride ?: globalBudget
    val fraction = rpBudgetFraction(measuredTokens, limit)
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("RP 上下文预算", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                Text("设置 ›", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
            }
            Box(
                Modifier.fillMaxWidth().heightIn(min = 26.dp).clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (fraction != null && fraction > 0f) {
                    Box(Modifier.matchParentSize().padding(2.dp)) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction)
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(MaterialTheme.colorScheme.secondaryContainer))
                    }
                }
                Text(
                    when {
                        measuredTokens == null -> "暂无实际用量 · ${rpBudgetModeLabel(budgetOverride, limit)}"
                        limit <= 0 -> "最近 ${measuredTokens} tokens · 预算提醒关闭"
                        else -> "最近 ${measuredTokens} / $limit tokens"
                    },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RpContextBudgetDialog(
    measuredTokens: Long?,
    budgetOverride: Int?,
    strictOverride: Boolean?,
    globalBudget: Int,
    globalStrict: Boolean,
    onBudgetChange: (Int?) -> Unit,
    onStrictChange: (Boolean?) -> Unit,
    onDismiss: () -> Unit,
) {
    val limit = budgetOverride ?: globalBudget
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("RP 上下文预算") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(rpBudgetModeLabel(budgetOverride, limit), style = MaterialTheme.typography.titleSmall)
                Text(
                    if (measuredTokens == null) "当前模型暂无实际上下文用量记录。"
                    else "最近一次模型测量：$measuredTokens tokens。",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("这是本机个人预算提醒，不是账号额度，也不是下一次未发送请求的用量估算。", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = budgetOverride == null, onClick = { onBudgetChange(null) }, label = { Text("继承") })
                    FilterChip(selected = budgetOverride == 0, onClick = { onBudgetChange(0) }, label = { Text("关闭") })
                    FilterChip(selected = (budgetOverride ?: 0) > 0,
                        onClick = { onBudgetChange(budgetOverride?.takeIf { it > 0 } ?: 128000) },
                        label = { Text("自定义") })
                }
                if ((budgetOverride ?: 0) > 0) {
                    me.rerere.ui.components.OutlinedNumberInput(
                        value = budgetOverride ?: 128000,
                        onValueChange = { onBudgetChange(it.coerceAtLeast(1)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(when (strictOverride ?: globalStrict) {
                    true -> "严格审批：超个人预算时暂停"
                    false -> "普通提醒：不暂停发送"
                })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = strictOverride == null, onClick = { onStrictChange(null) }, label = { Text("继承") })
                    FilterChip(selected = strictOverride == false, onClick = { onStrictChange(false) }, label = { Text("仅提醒") })
                    FilterChip(selected = strictOverride == true, onClick = { onStrictChange(true) }, label = { Text("严格审批") })
                }
                Text("修改仅保存至 RP 设置草稿，关闭此页后仍需点击顶部保存。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}
