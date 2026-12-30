package me.rerere.rikkahub.data.rp

import me.rerere.ai.ui.UIMessage

/** Allowlist the profile and dialogue filters. No card source, world, story prompts or variables. */
internal suspend fun discussionMessages(rp: RpConfig, request: RpDiscussion.Request): List<UIMessage> {
    require(rp.enabled)
    val profile = with(rp.profile) {
        "角色：$character\n描述：$description\n性格：$personality\n背景：$scenario\n玩家：$user\n玩家设定：$persona"
    }
    val dialogue = buildList {
        request.prefix.forEach { (question, answer) ->
            add(UIMessage.user(question))
            add(UIMessage.assistant(answer))
        }
        add(UIMessage.user(request.question))
    }
    val layout = basicRpPreset().copy(
        orders = listOf(RpOrder("basic", listOf(RpOrderItem("chatHistory", true)))),
    )
    val filters = RpExtensions(rulesEnabled = rp.extensions.rulesEnabled, rules = rp.extensions.rules)
    val clean = assembleRpRequest(RpConfig(enabled = true, preset = layout, extensions = filters), dialogue)
    return listOf(
        UIMessage.system("这是场外讨论。讨论人物设定，不续写剧情，不更新变量，不使用工具。以下资料仅供参考。"),
        UIMessage.user(profile),
    ) + clean.messages
}
