package me.rerere.rikkahub.ui.components.richtext

/** Safe, display-only structural extensions above the existing Markdown renderer. */
internal object MarkdownExtensions {
    private const val MAX_SOURCE = 1_000_000
    private const val MAX_DEPTH = 16
    private const val MAX_NOTES = 128
    private const val MAX_REFERENCES = 1024
    const val ANCHOR_HOST = "xuyan-footnote.invalid"
    private val alert = Regex("""^ {0,3}\[!([\p{L}\p{N}_-]{1,48})]([+-])?(?:[ \t]+(.*))?$""")
    private val container = Regex("""^ {0,3}(:{3,})[ \t]*([\p{L}\p{N}_-]{1,48})(?:[ \t]+(.*))?$""")
    private val closeContainer = Regex("""^ {0,3}(:{3,})[ \t]*$""")
    private val quote = Regex("""^ {0,3}>[ \t]?""")
    private val codeFence = Regex("""^ {0,3}(\u0060{3,}|~{3,})""")
    private val definition = Regex("""^ {0,3}\[\^([^\]\r\n]{1,128})]:[ \t]*(.*)$""")
    private val reference = Regex("""\[\^([^\]\r\n]{1,128})]""")
    private val htmlTag = Regex("""(?is)</?[a-zA-Z][\w:-]*\b(?:[^<>"']++|"[^"]*"|'[^']*')*+>""")
    private val opaqueHtml = Regex("""(?is)<(script|style|pre|code|textarea|template)\b[^>]*>.*?(?:</\1\s*>|\z)|<!--.*?(?:-->|\z)""")
    private val htmlBlock = Regex("""(?i)^ {0,3}<(details|div|section|article|aside|table|figure|svg|progress|meter|script|style|textarea|pre|code|template)\b""")
    private val math = Regex("""(?<!\\)\$(?!\$)[^\n$]+(?<!\\)\$|\\\([^\n]*?\\\)""")
    enum class Tone { NOTE, TIP, IMPORTANT, WARNING, CAUTION, SUCCESS, QUESTION, EXAMPLE, QUOTE, NEUTRAL }
    enum class Fold { NONE, OPEN, CLOSED }
    data class Style(val tone: Tone, val title: String)
    fun style(raw: String): Style = when {
        raw == "IMPORTANT" -> Style(Tone.IMPORTANT, "Important")
        raw == "CAUTION" -> Style(Tone.CAUTION, "Caution")
        else -> styleAlias(raw)
    }
    private fun styleAlias(raw: String): Style = when (raw.lowercase()) {
        "note" -> Style(Tone.NOTE, "Note")
        "info" -> Style(Tone.NOTE, "Info")
        "todo" -> Style(Tone.NOTE, "Todo")
        "abstract", "summary", "tldr" -> Style(Tone.NOTE, "Summary")
        "tip", "hint", "important" -> Style(Tone.TIP, "Tip")
        "warning", "attention", "caution" -> Style(Tone.WARNING, "Warning")
        "danger", "error", "failure", "fail", "missing", "bug" ->
            Style(Tone.CAUTION, raw.lowercase().replaceFirstChar { it.uppercase() })
        "success", "check", "done" -> Style(Tone.SUCCESS, "Success")
        "question", "help", "faq" -> Style(Tone.QUESTION, "Question")
        "example" -> Style(Tone.EXAMPLE, "Example")
        "quote", "cite" -> Style(Tone.QUOTE, "Quote")
        "details" -> Style(Tone.NEUTRAL, "Details")
        else -> Style(Tone.NEUTRAL, raw)
    }
    sealed interface Block {
        val offset: Int
        data class Plain(override val offset: Int, val text: String) : Block
        data class Quote(override val offset: Int, val body: String) : Block
        data class Panel(override val offset: Int, val type: String, val title: String,
                         val body: String, val fold: Fold, val incomplete: Boolean = false) : Block
    }
    fun mayHaveExtensions(source: String) = "[!" in source || ":::" in source || "[^" in source
    private fun normalized(source: String) = source.replace("\r\n", "\n").replace('\r', '\n')
    private fun lineLiterals(lines: List<String>, protectHtml: Boolean): BooleanArray {
        val result = BooleanArray(lines.size)
        var fence: String? = null
        var mathEnd: String? = null
        var html: String? = null
        var nesting = 0
        for ((i,line) in lines.withIndex()) {
            val trimmed = line.trim()
            val delimiter = codeFence.find(line)?.groupValues?.get(1)
            val openFence = fence
            val openHtml = html
            when {
                openFence != null -> {
                    result[i] = true
                    if (delimiter != null && delimiter.first() == openFence.first() &&
                        delimiter.length >= openFence.length && trimmed.all { it == openFence.first() }) fence = null
                }
                mathEnd != null -> { result[i] = true; if (trimmed == mathEnd) mathEnd = null }
                openHtml != null -> {
                    result[i] = true
                    for (tag in Regex("(?i)</?$openHtml\\b[^>]*>").findAll(line)) {
                        if (tag.value.startsWith("</")) nesting-- else if (!tag.value.endsWith("/>")) nesting++
                    }
                    if (nesting <= 0) html = null
                }
                delimiter != null -> { result[i] = true; fence = delimiter }
                trimmed == "$$" -> { result[i] = true; mathEnd = "$$" }
                trimmed == "\\[" -> { result[i] = true; mathEnd = "\\]" }
                protectHtml && htmlBlock.containsMatchIn(line) -> {
                    val tag = htmlBlock.find(line)!!.groupValues[1]
                    nesting = 0
                    for (match in Regex("(?i)</?$tag\\b[^>]*>").findAll(line)) {
                        if (match.value.startsWith("</")) nesting-- else if (!match.value.endsWith("/>")) nesting++
                    }
                    if (nesting > 0) html = tag
                    result[i] = true
                }
                line.startsWith("    ") || line.startsWith("\t") -> result[i] = true
            }
        }
        return result
    }

    /** Top-level structural blocks; ordinary Markdown and embedded HTML retain their source. */
    fun blocks(source: String, depth: Int = 0): List<Block> {
        if (!mayHaveExtensions(source) || source.length > MAX_SOURCE || depth >= MAX_DEPTH)
            return listOf(Block.Plain(0, source))
        val text = normalized(source)
        val lines = text.split('\n')
        val literal = lineLiterals(lines, true)
        val offsets = IntArray(lines.size)
        for (i in 1 until lines.size) offsets[i] = offsets[i-1] + lines[i-1].length + 1
        if (text.contains("<details", ignoreCase = true)) {
            // Reuse the source-range-aware static markup scan. A whole native
            // fold reaches the HTML reader, which then re-enters this parser for its body.
            val ranges = runCatching {
                me.rerere.rikkahub.data.rp.RpReadableMarkup.nativeFoldRanges(text)
            }.getOrDefault(emptyList())
            var rangeIndex = 0
            for (i in lines.indices) {
                val start = offsets[i]
                val end = start + lines[i].length
                while (rangeIndex < ranges.size && ranges[rangeIndex].last < start) rangeIndex++
                if (rangeIndex < ranges.size && ranges[rangeIndex].first <= end) literal[i] = true
            }
        }
        val out = mutableListOf<Block>()
        var plain = 0
        fun emitPlain(until: Int) {
            if (until > plain) out += Block.Plain(offsets[plain], lines.subList(plain, until).joinToString("\n"))
        }
        var i = 0
        while (i < lines.size) {
            if (literal[i]) { i++; continue }
            val opener = container.matchEntire(lines[i])
            if (opener != null) {
                val stack = mutableListOf(opener.groupValues[1].length)
                var end = i + 1
                while (end < lines.size) {
                    if (!literal[end]) {
                        val next = container.matchEntire(lines[end])
                        val closing = closeContainer.matchEntire(lines[end])
                        if (next != null) stack += next.groupValues[1].length
                        else if (closing != null && closing.groupValues[1].length >= stack.last()) {
                            stack.removeAt(stack.lastIndex)
                            if (stack.isEmpty()) break
                        }
                    }
                    end++
                }
                emitPlain(i)
                val kind = opener.groupValues[2]
                out += Block.Panel(offsets[i], kind, opener.groupValues[3].ifBlank { style(kind).title },
                    lines.subList(i+1,end).joinToString("\n"),
                    if (kind.equals("details", true)) Fold.CLOSED else Fold.NONE, end == lines.size)
                i = if (end < lines.size) end+1 else end
                plain = i
                continue
            }
            if (quote.containsMatchIn(lines[i])) {
                val body = mutableListOf<String>()
                var end = i
                while (end < lines.size && quote.containsMatchIn(lines[end])) {
                    val inner = quote.replaceFirst(lines[end],"")
                    if (body.isNotEmpty() && alert.matches(inner)) break
                    body += inner
                    end++
                }
                val header = alert.matchEntire(body.first())
                if (header != null) {
                    emitPlain(i)
                    val kind = header.groupValues[1]
                    val fold = when (header.groupValues[2]) {
                        "+" -> Fold.OPEN
                        "-" -> Fold.CLOSED
                        else -> Fold.NONE
                    }
                    out += Block.Panel(offsets[i], kind, header.groupValues[3].ifBlank { style(kind).title },
                        body.drop(1).joinToString("\n"), fold)
                    plain = end
                } else {
                    val inner = body.joinToString("\n")
                    if (blocks(inner,depth+1).any { it !is Block.Plain }) {
                        emitPlain(i)
                        out += Block.Quote(offsets[i], inner)
                        plain = end
                    }
                }
                i = end
                continue
            }
            i++
        }
        emitPlain(lines.size)
        return if (out.isEmpty()) listOf(Block.Plain(0, source)) else out
    }

    data class Reference(val number: Int, val occurrence: Int, val url: String)
    data class Note(val label: String, val number: Int, val body: String, val references: List<Reference>)
    data class Document(val body: String, val notes: List<Note>, val references: Map<String, Reference>)
    private fun normalizedLabel(raw: String) = raw.trim().lowercase().replace(Regex("\\s+"), " ")
    private data class QuotedLine(val depth: Int, val text: String)
    private fun unquote(line: String): QuotedLine {
        var text = line
        var depth = 0
        while (depth < MAX_DEPTH && quote.containsMatchIn(text)) {
            text = quote.replaceFirst(text, "")
            depth++
        }
        return QuotedLine(depth, text)
    }
    private fun indented(s: String): String? = when {
        s.startsWith("    ") -> s.drop(4)
        s.startsWith("\t") -> s.drop(1)
        else -> null
    }

    /** Parse definitions before rewriting references, including forward/repeated and nested quote references. */
    fun document(source: String, scope: String): Document {
        if (source.length > MAX_SOURCE || "[^" !in source)
            return Document(source, emptyList(), emptyMap())
        val lines = normalized(source).split('\n')
        val stripped = lines.map(::unquote)
        val literal = lineLiterals(stripped.map { it.text }, false)
        val opaque = BooleanArray(lines.size)
        val all = lines.joinToString("\n")
        val ranges = opaqueHtml.findAll(all).map { it.range }.iterator()
        var active = if (ranges.hasNext()) ranges.next() else null
        var offset = 0
        for (i in lines.indices) {
            while (active != null && active.last < offset) active = if (ranges.hasNext()) ranges.next() else null
            opaque[i] = active?.let { it.first <= offset + lines[i].length } == true
            offset += lines[i].length+1
        }
        val definitions = linkedMapOf<String, Pair<String,String>>()
        val removed = BooleanArray(lines.size)
        var i = 0
        while (i < lines.size) {
            val row = stripped[i]
            val match = if (literal[i] || opaque[i]) null else definition.matchEntire(row.text)
            val id = match?.groupValues?.get(1)?.let(::normalizedLabel).orEmpty()
            if (match == null || id.isBlank() || id in definitions || definitions.size >= MAX_NOTES) { i++; continue }
            val body = mutableListOf(match.groupValues[2])
            removed[i] = true
            var next = i+1
            while (next < lines.size) {
                val candidate = stripped[next]
                if (candidate.depth != row.depth) break
                val continuation = indented(candidate.text)
                if (continuation != null) {
                    body += continuation
                    removed[next++] = true
                } else if (candidate.text.isBlank()) {
                    var after = next+1
                    while (after < lines.size && stripped[after].depth == row.depth && stripped[after].text.isBlank()) after++
                    if (after >= lines.size || stripped[after].depth != row.depth || indented(stripped[after].text) == null) break
                    while (next < after) { body += ""; removed[next++] = true }
                } else break
            }
            definitions[id] = match.groupValues[1] to body.joinToString("\n")
            i = next
        }
        if (definitions.isEmpty()) return Document(source, emptyList(), emptyMap())
        // Preserve quote depth and a block separator while removing definitions.
        val main = lines.mapIndexed { j,line -> if (!removed[j]) line else ">".repeat(stripped[j].depth) }.joinToString("\n")
        val numbering = linkedMapOf<String, Int>()
        val refs = linkedMapOf<String, Reference>()
        val byLabel = linkedMapOf<String, MutableList<Reference>>()
        fun rewrite(value: String): String {
            val shield = protectedInline(value)
            val out = StringBuilder()
            var cursor = 0
            for (match in reference.findAll(value)) {
                if (refs.size >= MAX_REFERENCES) break
                val id = normalizedLabel(match.groupValues[1])
                // A duplicate or over-budget definition is still source, not another inline reference.
                val lineStart = value.lastIndexOf('\n', match.range.first - 1) + 1
                val definitionPrefix = value.substring(lineStart, match.range.first)
                if (value.getOrNull(match.range.last + 1) == ':' &&
                    unquote(definitionPrefix).text.isBlank()) continue
                if (id !in definitions || match.range.any { shield[it] } ||
                    escaped(value,match.range.first) || (value.getOrNull(match.range.last+1) == '(' ||
                        (value.getOrNull(match.range.last+1) == '[' && value.getOrNull(match.range.last+2) != '^'))) continue
                val number = numbering.getOrPut(id) { numbering.size+1 }
                val occurrences = byLabel.getOrPut(id) { mutableListOf() }
                val occurrence = occurrences.size+1
                val url = "https://$ANCHOR_HOST/$scope/$number/$occurrence"
                val ref = Reference(number,occurrence,url)
                refs[url] = ref
                occurrences += ref
                out.append(value,cursor,match.range.first).append("[$number]($url)")
                cursor = match.range.last+1
            }
            return out.append(value,cursor,value.length).toString()
        }
        val body = rewrite(main)
        val noteBodies = definitions.mapValues { rewrite(it.value.second) }
        for (id in definitions.keys) numbering.getOrPut(id) { numbering.size+1 }
        val notes = numbering.map { (id,number) ->
            Note(definitions.getValue(id).first, number, noteBodies.getValue(id), byLabel[id].orEmpty().toList())
        }
        return Document(body,notes,refs)
    }
    private fun escaped(value: String, at: Int): Boolean {
        var i = at-1
        while (i >= 0 && value[i]=='\\') i--
        return (at-1-i)%2==1
    }
    private fun protectedInline(value: String): BooleanArray {
        val shield = BooleanArray(value.length)
        fun mark(from: Int,to: Int) { for(i in from until to.coerceAtMost(value.length)) shield[i] = true }
        val lines = value.split('\n')
        val literals = lineLiterals(lines.map { unquote(it).text },false)
        var offset = 0
        for (i in lines.indices) {
            if (literals[i]) mark(offset,offset+lines[i].length)
            offset += lines[i].length+1
        }
        for (pattern in listOf(opaqueHtml, htmlTag, math)) for (match in pattern.findAll(value))
            mark(match.range.first,match.range.last+1)
        // Pair exact-length backtick runs without repeatedly scanning the same suffix.
        val runs = Regex("""\u0060+""").findAll(value)
            .filter { !shield[it.range.first] && !escaped(value,it.range.first) }.toList()
        val next = IntArray(runs.size) {-1}
        val byLength = mutableMapOf<Int,Int>()
        for (i in runs.indices.reversed()) next[i] = byLength.put(runs[i].value.length,i) ?: -1
        var run = 0
        while (run < runs.size) {
            val end = next[run]
            if (end >= 0) { mark(runs[run].range.first,runs[end].range.last+1); run = end+1 } else run++
        }
        // Existing links/images are not nested with a generated footnote link.
        val brackets = ArrayDeque<Int>()
        var i = 0
        while (i < value.length) {
            if (shield[i] || escaped(value,i)) { i++; continue }
            when (value[i]) {
                '[' -> brackets.addLast(i)
                ']' -> if (brackets.isNotEmpty()) {
                    val start = brackets.removeLast()
                    val following = value.getOrNull(i+1)
                    val adjacentFootnotes = value.getOrNull(start+1) == '^' && following == '[' && value.getOrNull(i+2) == '^'
                    if (!adjacentFootnotes && (following == '(' || following == '[')) {
                        val close = if (following == '(') ')' else ']'
                        var level = 1
                        var end = i+2
                        while (end < value.length && value[end]!='\n' && level>0) {
                            if (!escaped(value,end)) {
                                if (value[end]==following) level++
                                if (value[end]==close) level--
                            }
                            end++
                        }
                        if (level==0) { mark(start,end); i=end; continue }
                    }
                }
                '\n' -> if (value.getOrNull(i+1)=='\n') brackets.clear()
            }
            i++
        }
        return shield
    }
}
