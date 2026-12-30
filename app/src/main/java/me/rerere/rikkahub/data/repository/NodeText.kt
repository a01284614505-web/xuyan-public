package me.rerere.rikkahub.data.repository

/** SQLite length and substr on TEXT count Unicode code points, with a one-based start. */
internal suspend fun readNodeText(chars: Int, slice: suspend (Int, Int) -> String?): String {
    require(chars > 0)
    val result = StringBuilder()
    var consumed = 0
    while (consumed < chars) {
        val size = minOf(32 * 1024, chars - consumed)
        val part = checkNotNull(slice(consumed + 1, size)) { "Missing message node" }
        check(part.codePointCount(0, part.length) == size) { "Incomplete message node" }
        result.append(part)
        consumed += size
    }
    return result.toString()
}
