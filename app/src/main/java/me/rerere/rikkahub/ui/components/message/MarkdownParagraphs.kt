package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.ui.components.richtext.MarkdownExtensions

private val ListMarkerRegex = Regex("^ {0,3}([-*+]|\\d{1,9}[.)])\\s")
private val DetailsTagRegex = Regex("(?i)</?details\\b[^>]*>")
private val FenceRegex = Regex("^ {0,3}(`{3,}|~{3,})")

/**
 * 把 Markdown 按空行拆成段落，用于把一条助手回复拆成多个气泡显示。
 *
 * 代码块、`$$`/`\[` 公式块里的空行不拆；空行后缩进的内容是上一个列表项的延续，并回上一段。
 * 每段内容原样保留。
 */
fun splitMarkdownParagraphs(text: String): List<String> {
    // Document-level footnotes and nested container blocks must share one renderer.
    // Ordinary paragraphs keep the user's existing split-bubble preference.
    if (text.isNotBlank() && MarkdownExtensions.mayHaveExtensions(text))
        return listOf(text)
    val chunks = mutableListOf<MutableList<String>>()
    var current: MutableList<String>? = null
    // 当前所在代码块的围栏，比如 ``` 或 ~~~~
    var fence: String? = null
    var mathEnd: String? = null
    var detailsDepth = 0

    fun trackDetails(line: String) {
        DetailsTagRegex.findAll(line).forEach { tag ->
            if (tag.value.startsWith("</")) detailsDepth = (detailsDepth - 1).coerceAtLeast(0)
            else if (!tag.value.endsWith("/>")) detailsDepth++
        }
    }

    for (line in text.lines()) {
        val trimmed = line.trim()
        when {
            fence != null -> {
                if (trimmed.startsWith(fence) && trimmed.all { it == fence[0] }) fence = null
            }

            mathEnd != null -> {
                if (trimmed == mathEnd) mathEnd = null
            }

            detailsDepth > 0 -> {
                FenceRegex.find(line)?.let { fence = it.groupValues[1] }
                when (trimmed) {
                    "$$" -> mathEnd = "$$"
                    "\\[" -> mathEnd = "\\]"
                }
                if (fence == null && mathEnd == null) trackDetails(line)
            }

            trimmed.isEmpty() -> {
                current = null
                continue
            }

            else -> {
                FenceRegex.find(line)?.let { fence = it.groupValues[1] }
                if (fence == null && trimmed.startsWith("<details", ignoreCase = true)) trackDetails(line)
                when (trimmed) {
                    "$$" -> mathEnd = "$$"
                    "\\[" -> mathEnd = "\\]"
                }
            }
        }

        val chunk = current ?: run {
            val previous = chunks.lastOrNull()
            val continuesList = previous != null &&
                (line.startsWith(" ") || line.startsWith("\t")) &&
                previous.any { ListMarkerRegex.containsMatchIn(it) }
            if (continuesList) {
                previous.add("")
                previous
            } else {
                mutableListOf<String>().also { chunks.add(it) }
            }
        }
        chunk.add(line)
        current = chunk
    }
    return chunks.map { it.joinToString("\n") }
}

/** Join only adjacent metadata-free display Text when a document extension crosses chunks.
 * Tool, reasoning, attachment and provider metadata boundaries remain independent.
 */
internal fun coalesceMarkdownDisplayParts(parts: List<UIMessagePart>, rp: Boolean): List<UIMessagePart> = buildList {
    var index = 0
    while (index < parts.size) {
        val first = parts[index++]
        if (first !is UIMessagePart.Text || first.metadata != null) {
            add(first)
            continue
        }
        val start = index - 1
        while (index < parts.size) {
            val next = parts[index] as? UIMessagePart.Text ?: break
            if (next.metadata != null) break
            index++
        }
        if (index == start + 1) { add(first); continue }
        val run = parts.subList(start, index)
        val combined = run.joinToString("") { (it as UIMessagePart.Text).text }
        if (rp || MarkdownExtensions.mayHaveExtensions(combined)) add(first.copy(text = combined))
        else addAll(run)
    }
}
