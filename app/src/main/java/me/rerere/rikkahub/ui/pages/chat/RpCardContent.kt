package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.data.rp.RpCharacterCard

internal data class CardContentSection(val label: String, val text: String)

/** Imported data is previewed literally; never render HTML, invoke macros or execute scripts. */
internal fun RpCharacterCard.contentSections(): List<CardContentSection> = buildList {
    fun field(label: String, value: String) { if (value.isNotEmpty()) add(CardContentSection(label, value)) }
    field("描述", profile.description)
    field("角色", profile.character)
    field("性格", profile.personality)
    field("场景", profile.scenario)
    field("用户身份", profile.persona)
    field("主开场", firstMessage)
    if (alternateGreetings.isNotEmpty()) field("备选开场（${alternateGreetings.size} 条）", alternateGreetings.mapIndexed { i, value -> "#${i + 1}\n$value" }.joinToString("\n\n"))
    field("对话示例", examples)
    field("角色系统提示词（发送取决于会话设置）", systemPrompt)
    field("历史后指令（发送取决于会话设置）", postHistoryInstructions)
    field("兼容性提示", warnings.joinToString("\n"))
    field("源 JSON（已过滤，未执行）", source.toString())
}

internal const val CardContentPageSize = 6000
internal fun cardContentPageCount(text: String): Int = ((text.length + CardContentPageSize - 1) / CardContentPageSize).coerceAtLeast(1)
internal fun cardContentPage(text: String, page: Int): String {
    val index = page.coerceIn(0, cardContentPageCount(text) - 1)
    // Keep surrogate pairs in the same displayed page without losing or duplicating text.
    fun boundary(at: Int): Int = if (at in 1 until text.length && text[at].isLowSurrogate() && text[at - 1].isHighSurrogate()) at + 1 else at
    val start = boundary(index * CardContentPageSize)
    val end = boundary(minOf((index + 1) * CardContentPageSize, text.length))
    // start can move one code unit, but the next boundary uses the unshifted offset.
    return text.substring(start, end)
}
