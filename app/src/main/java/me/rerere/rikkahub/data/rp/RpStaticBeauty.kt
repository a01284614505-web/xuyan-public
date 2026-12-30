package me.rerere.rikkahub.data.rp

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist
import java.util.Base64

/** Display-only HTML, sanitized after substitutions; no effect on stored or outgoing messages. */
internal object RpStaticBeauty {
    const val LANGUAGE = "rp-static-html"
    private const val MAX_CHARS = 65536
    private const val MAX_BLOCKS = 12
    private const val MAX_BYTES = 100_000
    private val markup = Regex("(?i)<(?:style|div|span|section|article|header|footer|main|aside|figure|figcaption|html|body|progress|meter|table|svg)\\b|<[^<>]{0,512}\\bstyle\\s*=")
    private val active = Regex(
        "(?i)<\\s*/?\\s*(?:script|iframe|object|embed|button|form|input|textarea|select|meta|link|base|foreignObject|use|image|animate|set|math|video|audio|canvas|template)\\b" +
            "|\\bon[a-z]+\\s*="
    )
    private val safeTags = arrayOf(
        "div", "span", "section", "article", "header", "footer", "main", "aside",
        "figure", "figcaption", "details", "summary", "p", "br", "hr",
        "h1", "h2", "h3", "h4", "h5", "h6", "b", "strong", "i", "em",
        "u", "s", "del", "ins", "small", "mark", "sub", "sup", "blockquote",
        "ul", "ol", "li", "dl", "dt", "dd", "pre", "code",
        "table", "thead", "tbody", "tfoot", "tr", "th", "td", "progress", "meter", "img",
    )
    private val safelist = RpStaticSvg.register(Safelist.none().addTags(*safeTags)
        .addAttributes(":all", "class", "style", "id", "title")
        .addAttributes("details", "open")
        .addAttributes("img","src","alt","width","height")
        .addAttributes("ol", "start")
        .addAttributes("th", "colspan", "rowspan")
        .addAttributes("td", "colspan", "rowspan")
        .addAttributes("progress", "value", "max")
        .addAttributes("meter", "value", "min", "max", "low", "high", "optimum"))
    private val cssProps = setOf(
        "color", "background", "background-color", "background-image", "background-size", "background-position",
        "border", "border-color", "border-style", "border-width", "border-radius",
        "border-top", "border-right", "border-bottom", "border-left", "outline", "outline-color", "outline-width",
        "box-shadow", "text-shadow", "text-align", "text-indent", "text-decoration", "text-decoration-color",
        "font", "font-family", "font-size", "font-style", "font-weight", "font-variant",
        "letter-spacing", "word-spacing", "line-height", "white-space", "word-break", "overflow-wrap",
        "padding", "padding-top", "padding-bottom", "padding-left", "padding-right",
        "margin", "margin-top", "margin-bottom", "margin-left", "margin-right",
        "display", "flex", "flex-direction", "flex-wrap", "align-items", "align-self", "justify-content",
        "gap", "row-gap", "column-gap", "grid-template-columns", "grid-template-rows",
        "width", "min-width", "max-width", "height", "min-height", "max-height", "box-sizing",
        "vertical-align", "list-style", "list-style-type", "cursor", "opacity", "content",
        "fill", "stroke", "stroke-width", "fill-opacity", "stroke-opacity",
        "flex-basis", "flex-grow", "flex-shrink", "align-content", "justify-items",
        "grid-column", "grid-row", "place-items", "text-overflow", "text-transform",
        "border-collapse", "border-spacing", "table-layout", "list-style-position",
        "border-top-left-radius", "border-top-right-radius", "border-bottom-left-radius", "border-bottom-right-radius",
        "overflow", "overflow-x", "overflow-y", "position", "top", "right", "bottom", "left",
        "transform", "transform-origin",
        "aspect-ratio","object-fit","object-position","grid-area","grid-template-areas","order","place-content","place-self",
        "justify-self","inline-size","min-inline-size","max-inline-size","block-size","font-feature-settings","font-variant-numeric",
    )
    private val cssValue = Regex("""[\p{L}\p{N}\s#.,%+\-()'"/:!]+""")
    private val cssSelector = Regex("""[a-zA-Z0-9_ .#,:>+~*=\[\]'"()\s\-]+""")
    private val cssMedia = Regex("""(?i)@media\s+\((?:prefers-color-scheme\s*:\s*(?:light|dark)|(?:min|max)-width\s*:\s*[0-9]{1,4}px)\)""")
    private val cssNumber = Regex("""[-+]?(?:[0-9]+\.[0-9]+|[0-9]+)(?:[eE][-+]?[0-9]+)?""")
    private val hexColor = Regex("""#[0-9a-fA-F]{3,8}\b""")
    private val cssUnit = Regex("""([-+]?[0-9]+(?:\.[0-9]+)?)(px|em|rem|vh|vw|%)""", RegexOption.IGNORE_CASE)
    private val cssFunction = Regex("""([a-zA-Z\-]+)\s*\(""")
    private val functions = setOf("rgb", "rgba", "hsl", "hsla", "linear-gradient", "radial-gradient", "repeating-linear-gradient",
        "min", "max", "clamp", "calc", "repeat", "minmax",
        "translate", "translatex", "translatey", "scale", "scalex", "scaley", "rotate", "skew", "matrix", "var")
    private val importRule = Regex("""(?is)@import\b[^{};]*;""")
    private val comment = Regex("""(?s)/\*.*?\*/""")

    fun isTemplate(replacement: String): Boolean = markup.containsMatchIn(replacement)
    fun hasActiveMarkup(replacement: String): Boolean = active.containsMatchIn(replacement)

    fun escapeCapture(template: String, offset: Int, text: String): String {
        val prefix = template.substring(0, offset)
        val inTag = prefix.lastIndexOf('<') > prefix.lastIndexOf('>')
        val inStyle = prefix.lastIndexOf("<style", ignoreCase = true) > prefix.lastIndexOf("</style", ignoreCase = true)
        // Attribute/CSS captures may only supply inert numeric or identifier values.
        if (inTag || inStyle) require(text.matches(Regex("[a-zA-Z0-9_.#%+\\- ]{1,80}"))) {
            "HTML 属性或 CSS 捕获值不受支持"
        }
        return escapeText(text)
    }

    private fun escapeText(text: String): String = buildString {
        text.forEach {
            append(when (it) {
                '&' -> "&amp;"
                '<' -> "&lt;"
                '>' -> "&gt;"
                '"' -> "&quot;"
                '\'' -> "&#39;"
                else -> it.toString()
            })
        }
    }

    private fun start(id: String) = "<!--rp-visual-$id:start-->"
    private fun end(id: String) = "<!--rp-visual-$id:end-->"
    fun mark(fragment: String, id: String): String {
        val trimmed = fragment.trim()
        // Common regex replacements wrap a static HTML fragment in a Markdown fence.
        val lines = trimmed.lines()
        val opening = lines.firstOrNull().orEmpty().lowercase()
        val fenced = opening == "~~~html" || opening == "~~~" ||
            opening == "\u0060\u0060\u0060html" || opening == "\u0060\u0060\u0060"
        val body = if (fenced && lines.size >= 3 &&
            lines.last() == opening.take(3)) lines.drop(1).dropLast(1).joinToString("\n") else fragment
        return start(id) + body + end(id)
    }

    /** Generated cards are opaque to later regexes; only ordinary source text remains eligible. */
    fun parts(value: String, id: String): List<Pair<String, Boolean>> {
        val result = mutableListOf<Pair<String, Boolean>>()
        val start = start(id)
        val end = end(id)
        var cursor = 0
        var count = 0
        while (cursor < value.length) {
            val a = value.indexOf(start, cursor)
            if (a == -1) {
                require(value.indexOf(end, cursor) == -1)
                result += value.substring(cursor) to false
                break
            }
            val b = value.indexOf(end, a + start.length)
            require(b > a && ++count <= MAX_BLOCKS)
            if (a > cursor) result += value.substring(cursor, a) to false
            result += value.substring(a, b + end.length) to true
            cursor = b + end.length
        }
        return result
    }

    /** Keep ordinary text and insert isolated presentation blocks only where a rule matched. */
    fun toMarkdown(transformed: String, id: String): String {
        require(transformed.length <= MAX_CHARS)
        val start = start(id)
        val end = end(id)
        val result = StringBuilder()
        var cursor = 0
        var blocks = 0
        while (cursor < transformed.length) {
            val next = transformed.indexOf(start, cursor)
            val nextEnd = transformed.indexOf(end, cursor)
            if (next == -1) {
                require(nextEnd == -1)
                result.append(transformed, cursor, transformed.length)
                break
            }
            require(nextEnd > next && ++blocks <= MAX_BLOCKS)
            require(transformed.indexOf(start, next + start.length).let { it == -1 || it > nextEnd }) {
                "Nested presentation blocks are not supported"
            }
            result.append(transformed, cursor, next)
            val safe = sanitize(transformed.substring(next + start.length, nextEnd))
            require(safe.isNotBlank()) { "No safe presentation content remains" }
            val bytes = safe.toByteArray(Charsets.UTF_8)
            require(bytes.size <= MAX_BYTES)
            result.append("\n\n~~~").append(LANGUAGE).append("\n")
                .append(Base64.getEncoder().encodeToString(bytes))
                .append("\n~~~\n\n")
            cursor = nextEnd + end.length
        }
        require(result.length <= MAX_BYTES * 2)
        return result.toString()
    }

    fun encodeDirect(fragment: String): String {
        val safe = sanitize(fragment)
        require(safe.isNotBlank()) { "没有可显示的安全内容" }
        val bytes = safe.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES)
        return Base64.getEncoder().encodeToString(bytes)
    }

    /**
     * Find complete static HTML/SVG blocks in ordinary message text by tracked
     * HTML-parser source ranges. Keep everything else (including code fences,
     * inline code and surrounding Markdown) verbatim.
     */
    fun directMarkdown(source: String): String {
        require(source.length <= MAX_CHARS)
        val fencePattern = Regex("^ {0,3}([\\u0060]{3,}|~{3,})")
        val inlineCode = Regex("[\\u0060]+[^\\u0060\\n]*[\\u0060]+")
        var fence: String? = null
        val masked = source.split('\n').joinToString("\n") { line ->
            val old = fence
            val marker = fencePattern.find(line)?.groupValues?.get(1)
            if (old != null) {
                if (marker != null && marker.length >= old.length && marker.first() == old.first() &&
                    line.trim().all { it == marker.first() }) fence = null
                " ".repeat(line.length)
            } else if (marker != null) {
                fence = marker
                " ".repeat(line.length)
            } else inlineCode.replace(line) { " ".repeat(it.value.length) }
        }
        // Native disclosure blocks keep Markdown bodies and independent fold state.
        val readable = StringBuilder(masked)
        for (range in RpReadableMarkup.nativeFoldRanges(source)) {
            for (index in range) if (readable[index] != '\n') readable.setCharAt(index, ' ')
        }
        val parser = Parser.htmlParser().setTrackPosition(true)
        val doc = Jsoup.parse(readable.toString(), "", parser)
        require(doc.getAllElements().size <= 4096)
        val roots = setOf("style", "div", "section", "article", "main", "aside", "header", "footer",
            "figure", "table", "svg", "progress", "meter")
        val candidates = doc.getAllElements().mapNotNull { el ->
            if (el.normalName() !in roots || !el.sourceRange().isTracked || !el.endSourceRange().isTracked) return@mapNotNull null
            val start = el.sourceRange().startPos()
            val end = el.endSourceRange().endPos()
            if (start < 0 || end > source.length || end <= start || !masked.substring(el.endSourceRange().startPos(), end).startsWith("</")) null
            else start until end
        }.sortedWith(compareBy<IntRange> { it.first }.thenByDescending { it.last })
        val ranges = mutableListOf<IntRange>()
        for (range in candidates) {
            val previous = ranges.lastOrNull()
            if (previous != null && range.first <= previous.last) continue
            if (previous != null && source.substring(previous.last + 1, range.first).isBlank()) {
                ranges[ranges.lastIndex] = previous.first..range.last
            } else ranges += range
        }
        require(ranges.size <= MAX_BLOCKS)
        val marker = java.util.UUID.randomUUID().toString()
        val result = StringBuilder()
        var cursor = 0
        for (range in ranges) {
            val fragment = source.substring(range.first, range.last + 1)
            // A stylesheet by itself is not a message element.
            if (Jsoup.parseBodyFragment(fragment).body().children().all { it.normalName() == "style" }) continue
            result.append(source, cursor, range.first)
            result.append(mark(fragment, marker))
            cursor = range.last + 1
        }
        result.append(source, cursor, source.length)
        return toMarkdown(result.toString(), marker)
    }

    /** Never trust a fenced payload as sanitized, even if it appears locally generated. */
    fun decode(encoded: String): String {
        require(encoded.length <= MAX_BYTES * 2)
        val bytes = Base64.getDecoder().decode(encoded)
        require(bytes.size <= MAX_BYTES)
        return sanitize(bytes.decodeToString(throwOnInvalidSequence = true))
    }

    private fun declarations(raw: String): String =
        comment.replace(raw, "").split(';').take(64).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) return@mapNotNull null
            val property=line.take(colon).trim()
            val custom=Regex("--[A-Za-z0-9_-]{1,64}").matches(property)
            val name=if(custom)property else property.lowercase()
            val value = line.drop(colon + 1).trim()
            if ((!custom && name !in cssProps) || value.length !in 1..256 || !cssValue.matches(value) ||
                value.any { it.code in 0..8 || it.code in 11..31 || it == '\u007f' } ||
                cssFunction.findAll(value).any { it.groupValues[1].lowercase() !in functions }) return@mapNotNull null
            val lower = value.lowercase()
            if (cssNumber.findAll(hexColor.replace(value, "")).any { it.value.toDoubleOrNull()?.let { n -> !n.isFinite() || kotlin.math.abs(n) > 10000 } != false }) return@mapNotNull null
            if (cssUnit.findAll(value).any {
                val n = kotlin.math.abs(it.groupValues[1].toDouble())
                n > when (it.groupValues[2].lowercase()) { "px" -> 4096.0; "em", "rem" -> 64.0; else -> 1000.0 }
            }) return@mapNotNull null
            if (name == "position" && lower !in setOf("static", "relative", "absolute")) return@mapNotNull null
            if (name == "content" && lower !in setOf("none", "normal") &&
                !Regex("""(?:"[^"']{0,64}"|'[^"']{0,64}')""").matches(value)) return@mapNotNull null
            if (name == "display" && lower !in setOf("block", "inline", "inline-block", "flex", "inline-flex",
                    "grid", "inline-grid", "table", "table-row", "table-cell", "list-item", "none", "contents")) return@mapNotNull null
            if (name == "cursor" && lower !in setOf("pointer", "default", "auto", "text")) return@mapNotNull null
            if (listOf("http:", "https:", "javascript:", "data:", "file:", "expression", "url(", "image-set").any { it in lower }) {
                return@mapNotNull null
            }
            "$name:$value"
        }.joinToString(";")

    private fun stylesheet(raw: String, depth: Int = 0): String {
        if (raw.length > 8192 || depth > 1) return ""
        val css = importRule.replace(comment.replace(raw, ""), "")
        val out = StringBuilder()
        var start = 0
        var open = -1
        var nesting = 0
        var quote: Char? = null
        var count = 0
        for ((index, c) in css.withIndex()) {
            if (quote != null) {
                if (c == quote) quote = null
                continue
            }
            if (c == '\'' || c == '"') { quote = c; continue }
            when (c) {
                ';' -> if (nesting == 0) start = index + 1
                '{' -> {
                    if (nesting == 0) open = index
                    nesting++
                }
                '}' -> {
                    if (nesting == 0) { start = index + 1; continue }
                    if (--nesting != 0) continue
                    if (++count > 64) break
                    val head = css.substring(start, open).trim()
                    val body = css.substring(open + 1, index)
                    start = index + 1
                    if (head.length in 1..160 && cssSelector.matches(head) && '{' !in body && '}' !in body) {
                        val safe = declarations(body)
                        if (safe.isNotBlank()) out.append(head).append('{').append(safe).append("}\n")
                    } else if (depth == 0 && cssMedia.matches(head)) {
                        val safe = stylesheet(body, depth + 1)
                        if (safe.isNotBlank()) out.append(head).append('{').append(safe).append("}\n")
                    }
                    // Unknown at-rules: never flatten inner declarations into global style.
                }
            }
        }
        return out.toString()
    }


    /** Inline PNG/JPEG only, with strict base64 and bounded dimensions. No remote
     * URL, SVG/XML, data HTML or arbitrary resource scheme reaches the WebView. */
    internal fun isAllowedInlineRaster(source: String): Boolean {
        if(source.length !in 32..65536)return false
        val match=Regex("""^data:image/(png|jpeg);base64,([A-Za-z0-9+/]+={0,2})$""").matchEntire(source)?:return false
        val bytes=runCatching{Base64.getDecoder().decode(match.groupValues[2])}.getOrNull()?:return false
        if(bytes.size>48*1024)return false
        fun u(i:Int)=bytes[i].toInt() and 255
        fun u16(i:Int)=(u(i) shl 8) or u(i+1)
        fun u32(i:Int):Long=(u(i).toLong() shl 24) or (u(i+1).toLong() shl 16) or (u(i+2).toLong() shl 8) or u(i+3).toLong()
        fun dimensions(w:Long,h:Long)=w in 1L..2048L && h in 1L..2048L && w*h<=4_194_304
        if(match.groupValues[1]=="png"){
            if(bytes.size<33||listOf(137,80,78,71,13,10,26,10).indices.any{u(it)!=listOf(137,80,78,71,13,10,26,10)[it]}||
                u32(8)!=13L||bytes.copyOfRange(12,16).decodeToString()!="IHDR")return false
            if(!dimensions(u32(16),u32(20)))return false
            // No animated PNG chunks; bound and validate structure through IEND.
            var offset=8
            while(offset+12<=bytes.size){
                val length=u32(offset)
                if(length>bytes.size.toLong()-offset-12)return false
                val type=bytes.copyOfRange(offset+4,offset+8).decodeToString()
                if(type in setOf("acTL","fcTL","fdAT"))return false
                if(type=="IEND")return length==0L&&offset+12==bytes.size
                offset+=(length+12).toInt()
            }
            return false
        }
        if(bytes.size<12||u(0)!=255||u(1)!=216)return false
        var index=2
        // JPEG segment lengths include their own two-byte header. Stop at scan
        // data; only a supported frame header can establish dimensions.
        while(index+3<bytes.size){
            if(u(index)!=255)return false
            while(index<bytes.size&&u(index)==255)index++
            if(index>=bytes.size)return false
            val marker=u(index++)
            if(marker==0xd9||marker==0xda)return false
            if(marker==0x01||marker in 0xd0..0xd7)continue
            if(index+1>=bytes.size)return false
            val length=u16(index)
            if(length<2||index+length>bytes.size)return false
            if(marker in setOf(0xc0,0xc1,0xc2,0xc3,0xc5,0xc6,0xc7,0xc9,0xca,0xcb,0xcd,0xce,0xcf)){
                if(length<8)return false
                return dimensions(u16(index+5).toLong(),u16(index+3).toLong())
            }
            index+=length
        }
        return false
    }

    fun sanitize(fragment: String): String {
        require(fragment.length <= MAX_CHARS)
        val original = Jsoup.parseBodyFragment(fragment)
        require(original.getAllElements().size <= 2048)
        val css = original.select("style").take(8).joinToString("\n") { stylesheet(it.data()) }
        // Preserve bounded embedded raster art; external/unsupported images remain
        // explicit alt placeholders. Nothing here grants a network request.
        original.select("title").forEach { it.tagName("p") }
        var rasterCount=0
        original.select("img").forEach { image ->
            val candidate=image.attr("src")
            if(rasterCount<4&&isAllowedInlineRaster(candidate)){
                rasterCount++
                val alt=image.attr("alt").take(160)
                // Clean the URI explicitly; Cleaner handles all other attributes/styles.
                image.attr("src",candidate).attr("alt",alt)
            }else{
                image.after(org.jsoup.nodes.TextNode("[" + image.attr("alt").take(160).ifBlank { "图片" } + " · 图片未加载]"))
                image.remove()
            }
        }
        original.select("style,script,iframe,object,embed,math,canvas,video,audio,form,input,button,textarea,select,template,meta,link,base").remove()
        RpStaticSvg.prepare(original)
        val clean = Cleaner(safelist).clean(original)
        clean.outputSettings(Document.OutputSettings().prettyPrint(false))
        for (element in clean.getAllElements()) {
            if (element.hasAttr("style")) {
                val style = declarations(element.attr("style"))
                if (style.isBlank()) element.removeAttr("style") else element.attr("style", style)
            }
            for (key in listOf("id", "class")) if (element.attr(key).length > 128) element.removeAttr(key)
            if(element.normalName()=="img")for(key in listOf("width","height"))if(element.hasAttr(key)&&element.attr(key).toIntOrNull()?.let{it in 1..4096}!=true)element.removeAttr(key)
            for (key in listOf("start", "colspan", "rowspan", "min", "max", "low", "high", "optimum", "value")) {
                if (element.hasAttr(key) && element.attr(key).toDoubleOrNull()?.let { it.isFinite() && it in -10000.0..10000.0 } != true) {
                    element.removeAttr(key)
                }
            }
        }
        val html = (if (css.isBlank()) "" else "<style>$css</style>") + clean.body().html()
        require(html.length <= MAX_CHARS)
        return html
    }

    /** No script, navigation, remote resources, external fonts, storage, bridge or forms. */
    fun document(safeFragment: String, foreground: String, background: String, dark: Boolean): String {
        require(Regex("#[0-9a-fA-F]{6}").matches(foreground))
        require(Regex("#[0-9a-fA-F]{6}").matches(background))
        val mode = if (dark) "dark" else "light"
        val body = sanitize(safeFragment)
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'none'; style-src 'unsafe-inline'; font-src 'none'; img-src data:; connect-src 'none'; object-src 'none'; frame-src 'none'; base-uri 'none'; form-action 'none'">
<style>html,body{margin:0;padding:0;color:$foreground;background:$background;color-scheme:$mode;font:16px sans-serif;overflow-wrap:anywhere;word-break:break-word;}*{box-sizing:border-box;max-width:100%;}img{height:auto;object-fit:contain;}details>summary{cursor:pointer;}pre{white-space:pre-wrap;}</style>
</head><body>$body</body></html>"""
    }
}
