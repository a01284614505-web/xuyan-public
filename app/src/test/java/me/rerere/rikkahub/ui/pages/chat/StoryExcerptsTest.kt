package me.rerere.rikkahub.ui.pages.chat

import kotlin.uuid.Uuid
import org.junit.Assert.assertEquals
import org.junit.Test

class StoryExcerptsTest {
    @Test
    fun consecutiveExcerptsPreserveMarkdownAndOriginalLineEndings() {
        val original = "```kotlin\r\n  val a = 1\r\n\t \r\n  val b = 2\r\n```"
        val picks = storyExcerpts(Uuid.random(), original)
        assertEquals(4, picks.size)
        assertEquals(original, assembleStoryExcerpts(picks))
    }

    @Test
    fun nonconsecutiveAndCrossSourceExcerptsRemainSeparate() {
        val a = storyExcerpts(Uuid.random(), "first\nignored\nthird")
        val b = storyExcerpts(Uuid.random(), "fourth\nfifth")
        assertEquals("first\n\nthird\n\nfourth\nfifth", assembleStoryExcerpts(listOf(a[0], a[2]) + b))
    }
}
