package me.rerere.rikkahub.ui.pages.chat

import kotlin.uuid.Uuid

internal data class StoryExcerpt(
    val source: Uuid,
    val order: Int,
    val text: String,
    val precedingWhitespace: String,
)

private val storyLineBreak = Regex("\\r\\n|[\\r\\n]")

internal fun storyExcerpts(source: Uuid, original: String): List<StoryExcerpt> = buildList {
    var lineStart = 0
    var previousEnd = 0
    fun addLine(end: Int) {
        val text = original.substring(lineStart, end)
        if (text.isNotBlank()) {
            add(StoryExcerpt(source, size, text, original.substring(previousEnd, lineStart)))
            previousEnd = end
        }
    }
    for (separator in storyLineBreak.findAll(original)) {
        addLine(separator.range.first)
        lineStart = separator.range.last + 1
    }
    addLine(original.length)
}

internal fun assembleStoryExcerpts(picks: List<StoryExcerpt>): String = buildString {
    var previous: StoryExcerpt? = null
    for (pick in picks) {
        previous?.let {
            append(if (it.source == pick.source && it.order + 1 == pick.order) pick.precedingWhitespace else "\n\n")
        }
        append(pick.text)
        previous = pick
    }
}
