package me.rerere.ai.provider

import me.rerere.ai.ui.UIMessagePart

/** The actual client tool-return boundary. Non-text parts and original small output stay intact. */
fun archiveToolOutput(
    output: List<UIMessagePart>,
    toolName: String,
    archive: ToolResultArchive,
): List<UIMessagePart> {
    // Memory tool receipts are revision-bound and deliberately expire when a source,
    // memory, or permission changes. A generic local ID would bypass that policy;
    // preserve the existing memory-specific JSON and never archive it here.
    if (toolName.startsWith("memory_")) return output
    val texts = output.filterIsInstance<UIMessagePart.Text>()
    val total = texts.sumOf { it.text.length.toLong() } + (texts.size - 1).coerceAtLeast(0)
    if (total <= ToolResultArchive.INLINE_LIMIT_CHARACTERS &&
        texts.sumOf { it.text.toByteArray(Charsets.UTF_8).size.toLong() } + (texts.size - 1).coerceAtLeast(0) <=
            ToolResultArchive.INLINE_LIMIT_CHARACTERS) return output
    val reference = if (total <= ToolResultArchive.MAX_SOURCE_CODE_UNITS)
        archive.store(toolName, texts.joinToString("\n") { it.text }) else null
    val preview = buildString {
        for (part in texts) {
            if (length >= 4096) break
            if (isNotEmpty()) append('\n')
            val count = minOf((4096 - length).coerceAtLeast(0), part.text.length)
            val end = if (count > 0 && count < part.text.length && part.text[count - 1].isHighSurrogate()) count - 1 else count
            append(part.text, 0, end)
        }
    }
    val summary = buildString {
        appendLine("[Client tool output preview; original length $total UTF-16 code units]")
        if (reference != null) {
            appendLine("Stored result ID: ${reference.id}")
            appendLine("Use read_tool_result with id and offset (Unicode characters) for more; pages are local, no network.")
        } else {
            appendLine("Full result could not be retained within local storage limits. Only this preview is available; do not invent missing content or automatically repeat the tool.")
        }
        appendLine()
        append(preview)
    }
    var emitted = false
    return output.mapNotNull {
        if (it !is UIMessagePart.Text) it
        else if (emitted) null
        else {
            emitted = true
            it.copy(text = summary)
        }
    }
}
