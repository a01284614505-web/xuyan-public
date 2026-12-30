package me.rerere.rikkahub.data.draft

import kotlinx.serialization.Serializable
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation

@Serializable
data class ReplyQuote(val conversation: String, val message: String, val body: String) {
    fun render(reply: String) = "回复以下引用：\n" + body.prependIndent("> ") + "\n\n" + reply

    fun resolve(source: Conversation, parts: List<UIMessagePart>): List<UIMessagePart>? {
        if (source.id.toString() != conversation) return null
        val selected = source.currentMessages.firstOrNull { it.id.toString() == message } ?: return null
        if (from(source, selected) != this) return null
        val first = parts.firstOrNull() as? UIMessagePart.Text
        return if (first == null) listOf(UIMessagePart.Text(render(""))) + parts
        else listOf(first.copy(text = render(first.text))) + parts.drop(1)
    }

    companion object {
        fun from(source: Conversation, selected: UIMessage): ReplyQuote? {
            val text = selected.parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }.trim()
            if (text.isBlank() || selected.isContextCheckpoint) return null
            return ReplyQuote(source.id.toString(), selected.id.toString(), text)
        }
    }
}
