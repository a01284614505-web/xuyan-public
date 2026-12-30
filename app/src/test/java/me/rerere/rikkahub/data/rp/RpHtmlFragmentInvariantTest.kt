package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.runBlocking
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.ui.pages.chat.renderStory
import org.junit.Assert.*
import org.junit.Test

class RpHtmlFragmentInvariantTest {
    @Test fun directMarkupIndependentOfAdjacentTextCuts() = runBlocking {
        val raw = "<div style='color:red'>HELLO</div>"
        val config = RpConfig(enabled = true, extensions = RpExtensions(directMarkup = true))
        val message = UIMessage.assistant(raw)
        val expected = checkNotNull(renderStory(config, message, 0))
        for (cut in 0..raw.length) {
            val input = message.copy(parts = listOf(UIMessagePart.Text(raw.substring(0,cut)),
                UIMessagePart.Text(raw.substring(cut))))
            val result = checkNotNull(renderStory(config, input, 0))
            assertEquals("cut=$cut", expected.parts, result.parts)
            assertEquals(raw, input.parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text })
        }
    }
}
