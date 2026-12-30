package me.rerere.rikkahub.data.ai

import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.rikkahub.data.ai.tools.local.buildAskUserTool
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.writingTools
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.ai.tools.local.buildChartDisplayTool
import me.rerere.rikkahub.data.ai.tools.local.buildTimeInfoTool

/** Explicit, conversation-bound grant; no shared tool factory or built-in tools. */
internal fun storyQuestionTools(conversation: Conversation, model: Model): List<Tool> {
    val rp = conversation.config?.rp ?: return emptyList()
    if (!rp.enabled || rp.extensions.askUserConversation != conversation.id.toString() ||
        ModelAbility.TOOL !in model.abilities || model.persistentReasoning
    ) return emptyList()
    return listOf(buildAskUserTool())
}

internal fun isolatedTools(conversation: Conversation, model: Model, assistant: Assistant): List<Tool> {
    if (conversation.config?.rp?.enabled == true || conversation.config?.writing == null) return storyQuestionTools(conversation, model)
    if (ModelAbility.TOOL !in model.abilities || model.persistentReasoning) return emptyList()
    return conversation.writingTools(assistant).mapNotNull {
        when (it) {
            LocalToolOption.AskUser -> buildAskUserTool()
            LocalToolOption.TimeInfo -> buildTimeInfoTool()
            LocalToolOption.ChartDisplay -> buildChartDisplayTool()
            else -> null
        }
    }
}
