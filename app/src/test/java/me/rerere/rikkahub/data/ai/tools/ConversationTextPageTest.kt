package me.rerere.rikkahub.data.ai.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationTextPageTest {
    @Test
    fun pagesReassembleOriginalIncludingEmojiAndNewlines() {
        val text = "中文🙂\n  `code` " + "长".repeat(12_000)
        var next: Int? = 0
        val actual = StringBuilder()
        while (next != null) {
            val page = conversationTextPage(text, next, 3)
            actual.append(page.text)
            next = page.nextOffset
        }
        assertEquals(text, actual.toString())
    }

    @Test
    fun offsetInsideEmojiKeepsUnicodeValid() {
        assertEquals("🙂", conversationTextPage("🙂!", 1, 2).text)
        assertEquals("", conversationTextPage("hi", Int.MAX_VALUE, 2).text)
        assertNull(conversationTextPage("hi", Int.MAX_VALUE, 2).nextOffset)
    }
}
