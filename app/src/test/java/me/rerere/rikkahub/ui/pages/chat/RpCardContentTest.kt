package me.rerere.rikkahub.ui.pages.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.data.rp.RpCharacterCard
import me.rerere.rikkahub.data.rp.RpProfile
import org.junit.Assert.*
import org.junit.Test

class RpCardContentTest {
    @Test fun everyByteOfLiteralPreviewIsReachableWithoutSplittingSurrogates() {
        val text = "x".repeat(CardContentPageSize - 1) + "🐉" + "z".repeat(CardContentPageSize * 2) + "尾"
        val pages = (0 until cardContentPageCount(text)).map { cardContentPage(text, it) }
        assertEquals(text, pages.joinToString(""))
        assertTrue(pages.none { it.firstOrNull()?.isLowSurrogate() == true || it.lastOrNull()?.isHighSurrogate() == true })
    }

    @Test fun previewIncludesOriginalFieldsAndLiteralScriptsWithoutExecutingOrMutating() {
        val source = Json.parseToJsonElement("""{"name":"fixture","system_prompt":"{{char}}","post_history_instructions":"<script>fixture</script>","extensions":{"js":"alert(1)"}}""").jsonObject
        val card = RpCharacterCard("3", RpProfile(character = "fixture", description = "desc"), "hello", listOf("A", "B"), "examples", source)
        val sections = card.contentSections()
        assertTrue(sections.any { it.text == "{{char}}" })
        assertTrue(sections.any { it.text == "<script>fixture</script>" && it.label.contains("发送取决于会话设置") })
        assertTrue(sections.any { it.text.contains("#1\nA") && it.text.contains("#2\nB") })
        assertEquals(source.toString(), sections.last().text)
        assertEquals(source, card.source)
    }
}
