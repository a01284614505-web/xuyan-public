package me.rerere.rikkahub.data.rp

/**
 * Bounded, data-only ST macro grammar. Parse original text, never evaluate generated
 * replacement text as new source. Nested arguments and selected scoped branches use
 * the same native variable transaction. Unknown/global macros remain verbatim.
 */
internal class RpMacroDialect(
    private val resolve: (String, List<String>, String) -> String?,
    private val allowMutation: Boolean,
    private val warnings: MutableSet<String>,
    private val outputLimit: Int = 2 * 1024 * 1024,
) {
    private data class Token(val start: Int, val end: Int, val body: String?, val raw: String)
    private data class Head(val name: String, val arguments: List<String>, val preserve: Boolean = false)
    private val namePattern = Regex("^[A-Za-z_][A-Za-z0-9_]*")
    private val shorthand = Regex("""(?s)^([.$])([a-zA-Z](?:[\w\-_]*[\w])?)(?:\s*(\?\?=|\|\|=|\?\?|\|\||\+\+|--|\+=|-=|==|!=|>=|<=|>|<|=)\s*(.*))?$""")
    private val mutations = setOf("setvar", "addvar", "incvar", "decvar", "deletevar", "flushvar", "setvarkey", "setvarindex")
    private val variables = mutations + setOf("getvar", "hasvar", "varexists", "getvarkey", "getvarindex", "xbgetvar", "get_message_variable")
    private val simple = setOf(
        "user", "char", "description", "personality", "scenario", "persona", "examples",
        "charDescription", "charPersonality", "charScenario", "charPrompt", "charInstruction",
        "mesExamplesRaw", "mesExamples", "charFirstMessage", "charVersion", "charCreatorNotes",
        "charDepthPrompt", "creatorNotes", "greeting", "version", "char_version", "group", "groupNotMuted", "charIfNotGroup", "notChar", "original", "model", "isMobile",
        "lastMessage", "lastUserMessage", "lastCharMessage", "lastMessageId", "firstIncludedMessageId",
        "lastSwipeId", "currentSwipeId", "allChatRange",
        "time", "date", "weekday", "isotime", "isodate", "idleDuration", "idle_duration", "datetimeformat", "timeDiff",
        "outlet", "space", "newline", "noop", "reverse", "trim", "random", "pick", "roll", "if", "else"
    ).mapTo(hashSetOf()) { it.lowercase() }
    private val known = simple + variables
    private val zeroArg = simple - setOf("outlet", "reverse", "datetimeformat", "timediff", "roll", "random", "pick", "if", "else", "trim")
    private var remainingNodes = 8192
    // Work bound allows nested evaluation of large imported cards without unlimited re-scanning.
    private var remainingScan = 32L * 1024 * 1024
    private var overflow = false

    private fun tokens(text: String): List<Token> {
        remainingScan -= text.length
        if (remainingScan < 0) { overflow = true; return emptyList() }
        val output = mutableListOf<Token>()
        var cursor = 0
        while (cursor < text.length) {
            val start = text.indexOf("{{", cursor)
            if (start < 0) break
            if (--remainingNodes < 0) { overflow = true; return emptyList() }
            var position = start + 2
            // Single ordinary braces (notably JSON object values) are balanced
            // separately from nested macro delimiters. This keeps {"a":1}}}
            // from losing the object's closing brace.
            data class Frame(val comment: Boolean, var braces: Int = 0, var brackets: Int = 0,
                             var quote: Char? = null, var escaped: Boolean = false)
            fun frameAt(offset: Int): Frame {
                var i = offset
                while (i < text.length && text[i].isWhitespace()) i++
                return Frame(text.startsWith("//", i))
            }
            val frames = ArrayDeque<Frame>()
            frames.addLast(frameAt(start + 2))
            while (position < text.length && frames.isNotEmpty()) {
                val frame = frames.last()
                val c = text[position]
                when {
                    text.startsWith("{{", position) && !frame.escaped -> {
                        frames.addLast(frameAt(position + 2)); position += 2
                        if (frames.size > 32) { overflow = true; return emptyList() }
                    }
                    frame.quote != null -> {
                        if (frame.escaped) frame.escaped = false
                        else if (c == '\\') frame.escaped = true
                        else if (c == frame.quote) frame.quote = null
                        position++
                    }
                    (frame.braces > 0 || frame.brackets > 0) && c == '"' -> { frame.quote = c; position++ }
                    frame.braces > 0 && c == '}' -> { frame.braces--; position++ }
                    frame.brackets > 0 && c == ']' -> { frame.brackets--; position++ }
                    frame.braces == 0 && frame.brackets == 0 && text.startsWith("}}", position) -> { frames.removeLast(); position += 2 }
                    !frame.comment && c == '{' -> { frame.braces++; position++ }
                    !frame.comment && c == '[' -> { frame.brackets++; position++ }
                    else -> position++
                }
            }
            if (frames.isNotEmpty()) {
                output += Token(start, text.length, null, text.substring(start))
                break
            }
            output += Token(start, position, text.substring(start + 2, position - 2), text.substring(start, position))
            cursor = position
        }
        return output
    }

    /** Split arguments only at a top-level delimiter, not inside nested macro syntax. */
    private fun split(body: String, separator: String, limit: Int = Int.MAX_VALUE): List<String> {
        val out = mutableListOf<String>()
        var start = 0
        var i = 0
        var depth = 0
        while (i < body.length) {
            when {
                body.startsWith("{{", i) -> { depth++; i += 2 }
                body.startsWith("}}", i) && depth > 0 -> { depth--; i += 2 }
                separator == "," && body[i] == '\\' && body.getOrNull(i + 1) == ',' -> i += 2
                depth == 0 && out.size < limit - 1 && body.startsWith(separator, i) -> {
                    out += body.substring(start, i)
                    i += separator.length; start = i
                }
                else -> i++
            }
        }
        out += body.substring(start)
        return out
    }

    private fun head(body: String): Head? {
        val trimmed = body.trim()
        if (trimmed.startsWith("//")) return Head(trimmed, emptyList())
        if (trimmed.startsWith("/")) return Head(trimmed.lowercase(), emptyList())
        val preserve = trimmed.startsWith("#")
        val value = if (preserve) trimmed.drop(1).trimStart() else trimmed
        val match = namePattern.find(value) ?: return null
        val name = match.value.lowercase()
        val tail = value.substring(match.value.length)
        if (tail.isEmpty()) return Head(name, emptyList(), preserve)
        val rest = when {
            tail.startsWith("::") -> tail.drop(2)
            tail.startsWith(":") -> tail.drop(1)
            tail.first().isWhitespace() -> tail.trimStart()
            else -> return null
        }
        val args = when (name) {
            "random", "pick" -> {
                val fields = split(rest, "::")
                if (fields.size > 1) fields else split(rest, ",").map { it.replace("\\,", ",") }
            }
            "setvar", "addvar", "setglobalvar", "addglobalvar" -> {
                val fields = split(rest, "::", 2)
                if (fields.size > 1) fields else {
                    val key = rest.indexOfFirst(Char::isWhitespace)
                    if (key < 0) listOf(rest) else listOf(rest.take(key), rest.substring(key).trimStart())
                }
            }
            "setvarkey", "setvarindex", "setglobalvarkey" -> {
                val fields = split(rest, "::", 3)
                if (fields.size > 1) fields else rest.trimStart().split(Regex("""\s+"""), limit = 3)
            }
            "getvarkey", "getvarindex", "getglobalvarkey" -> {
                val fields = split(rest, "::", 2)
                if (fields.size > 1) fields else rest.trimStart().split(Regex("""\s+"""), limit = 2)
            }
            "if" -> split(rest, "::", 2)
            "timediff" -> split(rest, "::", 2)
            else -> listOf(rest)
        }
        return Head(name, args, preserve)
    }

    private fun scoped(h: Head?): Boolean = h != null && when (h.name) {
        "if" -> h.arguments.size == 1
        "trim", "reverse" -> h.arguments.isEmpty()
        "setvar", "addvar", "setglobalvar", "addglobalvar" -> h.arguments.size == 1
        "//" -> true
        else -> false
    }

    private data class Scope(val end: Int, val otherwise: Int?)
    private fun findScope(all: List<Token>, start: Int, limit: Int, name: String): Scope? {
        var depth = 1
        var otherwise: Int? = null
        var i = start + 1
        while (i < limit) {
            if (--remainingScan < 0) { overflow = true; return null }
            val h = all[i].body?.let(::head)
            if (h == null) { i++; continue }
            // Scoped comments are opaque even while locating a surrounding if/end.
            // A literal {{else}} or {{/if}} written in a comment is never a control token.
            if (name != "//" && h.name == "//") {
                val comment = findScope(all, i, limit, "//")
                if (comment != null) { i = comment.end + 1; continue }
            }
            if (h.name == name && (scoped(h) || name !in known)) depth++
            else if (h.name == (if (name == "//") "///" else "/$name")) {
                if (--depth == 0) return Scope(i, otherwise)
            } else if (name == "if" && h.name == "else" && depth == 1 && otherwise == null) otherwise = i
            i++
        }
        return null
    }

    private fun truth(value: String): Boolean = value.trim().lowercase() !in setOf("", "false", "off", "0")
    private fun number(value: String): Double? = value.trim().ifEmpty { "0" }.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun shorthandValue(raw: String, depth: Int): String? {
        val m = shorthand.matchEntire(raw.trim()) ?: return null
        if (m.groupValues[1] != ".") return null // Explicitly unsupported global scope.
        val key = m.groupValues[2]
        if (key.length > 128) return null
        val op = m.groupValues[3]
        if (!allowMutation && op in setOf("=", "+=", "-=", "++", "--", "||=", "??=")) return null
        val rhs by lazy(LazyThreadSafetyMode.NONE) { expandPart(m.groupValues[4].trim(), depth + 1) }
        fun call(name: String, vararg args: String) = resolve(name, args.toList(), raw)
        fun get(): String = call("__localget", key).orEmpty()
        fun has(): Boolean = call("hasvar", key) == "true"
        return when (op) {
            "" -> get()
            "++" -> if (m.groupValues[4].isBlank()) call("incvar", key) else null
            "--" -> if (m.groupValues[4].isBlank()) call("decvar", key) else null
            "=" -> call("setvar", key, rhs)
            "+=" -> call("addvar", key, rhs)
            "-=" -> number(rhs)?.let { call("addvar", key, (-it).toString()) }
            "||" -> get().let { if (truth(it)) it else rhs }
            "??" -> if (has()) get() else rhs
            "||=" -> get().let { if (truth(it)) it else rhs.let { value -> if (call("setvar", key, value) != null) value else null } }
            "??=" -> if (has()) get() else rhs.let { value -> if (call("setvar", key, value) != null) value else null }
            "==" -> (get() == rhs).toString()
            "!=" -> (get() != rhs).toString()
            ">", "<", ">=", "<=" -> {
                val a = number(get()); val b = number(rhs)
                if (a == null || b == null) "false" else when (op) {
                    ">" -> a > b; "<" -> a < b; ">=" -> a >= b; else -> a <= b
                }.toString()
            }
            else -> null
        }
    }

    private fun condition(raw: String, depth: Int): Boolean? {
        var text = raw.trim()
        val inverted = text.startsWith("!")
        if (inverted) text = text.drop(1).trimStart()
        val value = when {
            text.startsWith("$") -> return null
            shorthand.matches(text) -> shorthandValue(text, depth) ?: return null
            "{{" in text -> expandPart(text, depth + 1)
            text.lowercase() in zeroArg ->
                resolve(text.lowercase(), emptyList(), text) ?: return null
            else -> text
        }
        // An unresolved nested command is not a truthy substitute for an unknown permission.
        if ("{{" in value && "{{" in text) return null
        return truth(value) != inverted
    }

    private fun call(h: Head, raw: String, depth: Int): String? {
        if (h.name !in known || (!allowMutation && h.name in mutations)) return null
        if (h.name == "if") {
            if (h.arguments.size != 2) return null
            return branch(h.arguments[0], h.arguments[1], depth, h.preserve)
        }
        // Validate supported arity before evaluating any nested argument.
        val n = h.arguments.size
        val valid = when (h.name) {
            "setvar", "addvar", "getvarkey", "getvarindex", "timediff" -> n == 2
            "setvarkey", "setvarindex" -> n == 3
            in variables -> n == 1
            "random", "pick" -> n >= 1
            "outlet", "roll", "reverse", "datetimeformat" -> n == 1
            "space", "newline", "time", "charfirstmessage", "greeting" -> n <= 1
            else -> n == 0
        }
        if (!valid) return null
        val args = h.arguments.map { expandPart(it, depth + 1) }
        if (overflow) return null
        return resolve(h.name, args, raw)
    }

    private fun branch(rawCondition: String, content: String, depth: Int, preserve: Boolean): String? {
        val choose = condition(rawCondition, depth) ?: return null
        val all = tokens(content)
        if (overflow) return null
        var nesting = 0
        var otherwise: Token? = null
        var i = 0
        while (i < all.size) {
            val token = all[i]
            val h = token.body?.let(::head)
            if (h == null) { i++; continue }
            if (h.name == "//") {
                val comment = findScope(all, i, all.size, "//")
                if (comment != null) { i = comment.end + 1; continue }
            }
            if (h.name == "if" && scoped(h)) nesting++
            else if (h.name == "/if" && nesting > 0) nesting--
            else if (h.name == "else" && nesting == 0) { otherwise = token; break }
            i++
        }
        val chosen = if (choose) content.substring(0, otherwise?.start ?: content.length)
            else otherwise?.let { content.substring(it.end) }.orEmpty()
        val expanded = expandPart(chosen, depth + 1)
        return if (preserve) expanded else expanded.trimIndent().trim()
    }

    private fun warn(raw: String, body: String?) {
        if (body == null) warnings += "预设宏或注释未闭合，剩余内容原样保留，不展开内部宏"
        else if (body.trimStart().startsWith("$") || body.trimStart().lowercase().startsWith("setglobal") ||
            body.trimStart().lowercase().contains("globalvar")) warnings += "全局宏未获独立作用域授权，保留原文、不执行"
        else {
            val label = if (namePattern.containsMatchIn(body.trimStart()) || body.startsWith(".")) "未支持的宏" else "未识别的模板标记"
            warnings += "$label（保留原文、不执行）：${raw.take(160)}"
        }
    }

    // Remove directly nested inline comments from an otherwise unknown macro without
    // evaluating anything or parsing the newly joined text as a command (legacy behavior).
    private fun stripInlineComments(raw: String, body: String): String {
        if ("{{//" !in body) return raw
        val inner = tokens(body)
        if (overflow) return raw
        val out = StringBuilder("{{")
        var cursor = 0
        for (token in inner) {
            out.append(body, cursor, token.start)
            if (token.body == null || !token.body.startsWith("//") || token.body.startsWith("///")) out.append(token.raw)
            cursor = token.end
        }
        return out.append(body.substring(cursor)).append("}}").toString()
    }

    private fun expandPart(text: String, depth: Int): String {
        if (depth > 32) { overflow = true; return text }
        if ("{{" !in text) return text
        val all = tokens(text)
        if (overflow) return text
        val out = StringBuilder()
        var cursor = 0
        var index = 0
        var trimAfter = false
        val closingNames = all.mapNotNull { it.body?.let(::head)?.name?.takeIf { n -> n.startsWith("/") } }.toSet()
        fun append(value: String) {
            val v = if (trimAfter) value.trimStart('\r', '\n') else value
            trimAfter = false
            if (out.length + v.length > outputLimit) overflow = true else out.append(v)
        }
        while (index < all.size && !overflow) {
            val token = all[index]
            append(text.substring(cursor, token.start))
            val body = token.body
            if (body == null) { warn(token.raw, null); append(token.raw); cursor = token.end; break }
            val h = head(body)
            val scope = if (scoped(h) || h != null && h.name !in known && "/${h.name}" in closingNames)
                findScope(all, index, all.size, h!!.name) else null
            if (scope != null && h != null) {
                val closing = all[scope.end]
                val content = text.substring(token.end, closing.start)
                val result = when (h.name) {
                    "//" -> ""
                    "if" -> branch(h.arguments.single(), content, depth, h.preserve)
                    "trim" -> expandPart(content, depth + 1).let { if (h.preserve) it else it.trimIndent().trim() }
                    "reverse" -> resolve("reverse", listOf(expandPart(content, depth + 1)), token.raw)
                    "setvar", "addvar" -> if (allowMutation) resolve(h.name,
                        listOf(expandPart(h.arguments.single(), depth + 1), expandPart(content, depth + 1).let { if (h.preserve) it else it.trimIndent().trim() }), token.raw) else null
                    else -> null
                }
                if (result == null) { warn(token.raw, body); append(text.substring(token.start, closing.end)) }
                else append(result)
                cursor = closing.end; index = scope.end + 1; continue
            }
            if (h?.name == "if" && h.arguments.size == 1) {
                // Unclosed conditional: preserve tail, never execute its possibly unchosen body.
                warn(token.raw, null); append(text.substring(token.start)); cursor = text.length; break
            }
            if (body.trimStart().startsWith("//") && !body.trimStart().startsWith("///")) { cursor = token.end; index++; continue }
            if (h?.name == "trim" && h.arguments.isEmpty()) {
                while (out.isNotEmpty() && out.last() in "\r\n") out.setLength(out.length - 1)
                trimAfter = true; cursor = token.end; index++; continue
            }
            val result = if (shorthand.matches(body.trim())) shorthandValue(body, depth) else h?.let { call(it, token.raw, depth) }
            if (result == null) {
                val literal = stripInlineComments(token.raw, body)
                if (literal == token.raw) warn(token.raw, body)
                else warnings += "注释相邻文本按原文保留，不重新解析为宏"
                append(literal)
            } else append(result)
            cursor = token.end; index++
        }
        if (!overflow) append(text.substring(cursor))
        return out.toString()
    }

    fun expand(text: String): String? {
        if (text.length > outputLimit) return null
        val result = expandPart(text, 0)
        if (overflow || result.length > outputLimit) {
            warnings += "宏解析或输出达到安全边界，未发送不完整请求"
            return null
        }
        return result
    }
}
