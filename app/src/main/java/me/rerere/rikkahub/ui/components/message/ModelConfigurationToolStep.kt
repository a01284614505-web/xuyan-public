package me.rerere.rikkahub.ui.components.message

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.ModelConfigurationTools
import me.rerere.rikkahub.ui.components.ui.ChainOfThoughtScope
import org.koin.compose.koinInject

@Composable
internal fun ChainOfThoughtScope.ModelConfigurationToolStep(
    tool: UIMessagePart.Tool,
    onToolApproval: ((String, Boolean, String) -> Unit)?,
) {
    val configuration = koinInject<ModelConfigurationTools>()
    val review = configuration.review(tool.inputAsJson())
    ChainOfThoughtStep(
        label = { Text(if (review?.memory == true) "专用记忆整理模型草案" else "模型配置草案") },
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (tool.isPending) {
                    if (review != null) {
                        Text("当前模型　${review.current ?: "未配置"}")
                        Text("目标模型　${review.target}")
                        Text("提供商　${review.provider}")
                        Text("连接主机　${review.host}")
                        if (review.memory) Text("仅切换专用整理模型，后续整理可能发送记忆资料至上述服务。不启用整理或修改聊天模型。批准后发送一次连接测试，可能收费，可在模型设置撤销。")
                        else Text("批准后将发送一条连接测试请求，可能产生少量费用。测试通过后用于跟随默认设置的新对话。可在模型设置撤销。")
                        FilledTonalButton(
                            enabled = onToolApproval != null,
                            onClick = {
                                val ticket = configuration.issueApproval(
                                    tool.inputAsJson(),
                                    tool.toolCallId,
                                    review,
                                )
                                if (ticket != null) onToolApproval?.invoke(tool.toolCallId, true, ticket)
                            },
                        ) { Text("批准测试并切换") }
                    } else {
                        Text("草案已过期或配置已变化，请拒绝后重新发现可选模型。")
                    }
                    TextButton(onClick = { onToolApproval?.invoke(tool.toolCallId, false, "") }) {
                        Text("拒绝")
                    }
                } else {
                    Text(
                        tool.output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                            .ifBlank { "等待处理" },
                    )
                }
            }
        },
    )
}
