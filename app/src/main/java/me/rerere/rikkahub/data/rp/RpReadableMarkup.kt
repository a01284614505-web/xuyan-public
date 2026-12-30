package me.rerere.rikkahub.data.rp

import org.jsoup.Jsoup
import java.net.URI

/** Display-only extraction. The model's Markdown position/order and original message stay intact. */
internal object RpReadableMarkup {
    private val tag = Regex("""(?is)<(/?)(details|summary|img|title|svg|progress|meter)\b(?:[^<>"']++|"[^"]*"|'[^']*')*+>""")
    private val fence = Regex("""^ {0,3}(`{3,}|~{3,})""")
    private val inlineCode = Regex("""(`+)[^`\n]*\1""")
    private val opaqueHtml = Regex("""(?is)<(script|style|pre|code|textarea|template)\b[^>]*>.*?(?:</\1\s*>|\z)""")

    /** Mask ignored regions with identical UTF-16 offsets (including newlines). */
    fun maskMarkdownCode(source: String): String {
        var opened: String? = null
        return source.split('\n').joinToString("\n") { line ->
            val old = opened
            val delimiter = fence.find(line)?.groupValues?.get(1)
            if (old != null) {
                if (delimiter != null && delimiter.first() == old.first() &&
                    delimiter.length >= old.length && line.trim().all { it == old.first() }) opened = null
                " ".repeat(line.length)
            } else if (delimiter != null) {
                opened = delimiter
                " ".repeat(line.length)
            } else inlineCode.replace(line) { " ".repeat(it.value.length) }
        }
    }

    fun maskCode(source: String): String = opaqueHtml.replace(maskMarkdownCode(source)) { region ->
            region.value.map { if (it == '\n') '\n' else ' ' }.joinToString("")
    }

    sealed interface Node {
        val offset: Int
        data class Markdown(override val offset: Int, val text: String) : Node
        data class Fold(override val offset: Int, val summary: String, val body: String, val open: Boolean,
                        val endExclusive: Int) : Node
        data class Image(override val offset: Int, val src: String, val alt: String,
                         val endExclusive: Int) : Node
        data class Title(override val offset: Int, val text: String, val endExclusive: Int) : Node
        data class Graphic(override val offset: Int, val html: String, val endExclusive: Int) : Node
    }

    private data class Open(val start: Int, val end: Int, val raw: String, var summaryStart: Int = -1,
                            var summaryEnd: Int = -1, var bodyStart: Int = -1)

    /** Recognise only complete elements; incomplete streaming markup is never consumed. */
    fun split(source: String): List<Node> {
        if (source.length > 1_000_000) return listOf(Node.Markdown(0, source))
        val masked = maskCode(source)
        val tags = tag.findAll(masked)
        val stack = ArrayDeque<Open>()
        val candidates = mutableListOf<Node>()
        var title: MatchResult? = null
        val graphics = ArrayDeque<Pair<String, MatchResult>>()
        for (token in tags) {
            if (token.range.first > 0 && masked[token.range.first - 1] == '\\') continue
            val name = token.groupValues[2].lowercase()
            val closing = token.groupValues[1].isNotEmpty()
            val end = token.range.last + 1
            when (name) {
                "details" -> if (!closing && !token.value.endsWith("/>")) {
                    stack.addLast(Open(token.range.first, end, token.value))
                } else if (closing && stack.isNotEmpty()) {
                    val opening = stack.removeLast()
                    if (stack.isEmpty()) {
                        val hasSummary = opening.summaryStart >= 0 && opening.bodyStart >= 0
                        val before = if (hasSummary) source.substring(opening.end, opening.summaryStart).trim() else ""
                        val summary = if (hasSummary) source.substring(opening.summaryEnd, opening.bodyStart).substringBeforeLast("</", "").trim() else ""
                        val bodyStart = if (hasSummary) opening.bodyStart else opening.end
                        val body = (if (before.isBlank()) "" else "$before\n\n") + source.substring(bodyStart, token.range.first)
                        val open = Jsoup.parseBodyFragment(opening.raw).selectFirst("details")?.hasAttr("open") == true
                        candidates += Node.Fold(opening.start, summary, body, open, end)
                    }
                }
                "summary" -> if (stack.size == 1) {
                    val parent = stack.last()
                    if (!closing && parent.summaryStart < 0) {
                        parent.summaryStart = token.range.first
                        parent.summaryEnd = end
                    } else if (closing && parent.summaryStart >= 0 && parent.bodyStart < 0) parent.bodyStart = end
                }
                "img" -> if (!closing && stack.isEmpty()) {
                    val element = Jsoup.parseBodyFragment(source.substring(token.range.first, end)).selectFirst("img")
                    if (element != null) candidates += Node.Image(token.range.first, element.attr("src"), element.attr("alt"), end)
                }
                "svg", "progress", "meter" -> if (stack.isEmpty()) {
                    if (!closing && token.value.endsWith("/>")) {
                        if (graphics.isEmpty()) candidates += Node.Graphic(token.range.first, source.substring(token.range.first, end), end)
                    } else if (!closing) graphics.addLast(name to token)
                    else if (graphics.lastOrNull()?.first == name) {
                        val (_, opening) = graphics.removeLast()
                        if (graphics.isEmpty()) candidates += Node.Graphic(opening.range.first, source.substring(opening.range.first, end), end)
                    }
                }
                "title" -> if (stack.isEmpty()) {
                    if (!closing) title = token
                    else title?.let { start ->
                        candidates += Node.Title(start.range.first,
                            Jsoup.parseBodyFragment(source.substring(start.range.last + 1, token.range.first)).text(), end)
                        title = null
                    }
                }
            }
        }
        val result = mutableListOf<Node>()
        var cursor = 0
        for (node in candidates.sortedBy { it.offset }) {
            if (node.offset < cursor) continue
            if (node.offset > cursor) result += Node.Markdown(cursor, source.substring(cursor, node.offset))
            result += node
            cursor = when (node) {
                is Node.Fold -> node.endExclusive
                is Node.Image -> node.endExclusive
                is Node.Title -> node.endExclusive
                is Node.Graphic -> node.endExclusive
                is Node.Markdown -> error("not an extracted node")
            }
        }
        if (cursor < source.length) result += Node.Markdown(cursor, source.substring(cursor))
        return result
    }

    fun nativeFoldRanges(source: String): List<IntRange> = split(source).filterIsInstance<Node.Fold>()
        .map { it.offset until it.endExclusive }

    sealed interface ImageSource {
        data class Remote(val url: String, val host: String) : ImageSource
        data class InlineRaster(val source: String) : ImageSource
        data class Workspace(val path: String) : ImageSource
        data object Unavailable : ImageSource
    }

    /** No arbitrary file/content/data/scheme access; only the bound workspace or user-approved HTTPS. */
    fun imageSource(raw: String): ImageSource {
        if(RpStaticBeauty.isAllowedInlineRaster(raw))return ImageSource.InlineRaster(raw)
        if (raw.length !in 1..4096 || raw.any { it.isISOControl() || it == '\\' }) return ImageSource.Unavailable
        val uri = runCatching { URI(raw.replace(" ", "%20")) }.getOrNull() ?: return ImageSource.Unavailable
        if (uri.scheme.equals("https", true) && uri.host != null && uri.userInfo == null)
            return ImageSource.Remote(uri.toASCIIString(), uri.host)
        val path = uri.path ?: return ImageSource.Unavailable
        if (uri.scheme != null || uri.authority != null || uri.query != null || uri.fragment != null ||
            !path.startsWith("/workspace/") || path.split('/').any { it == ".." || it == "." } ||
            path.any { it.isISOControl() || it == '\\' } ||
            path.substringAfterLast('.').lowercase() !in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp"))
            return ImageSource.Unavailable
        return ImageSource.Workspace(path)
    }
}
