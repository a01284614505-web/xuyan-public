package me.rerere.rikkahub.data.rp

import com.dokar.quickjs.quickJs
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.*

/**
 * Only this fixed program executes. Imported regex source/flags and chat text
 * are JSON data, never code or host callbacks. The native engine enforces a
 * wall-time, stack and heap budget, unlike unbounded JVM backtracking regex.
 */
internal object RpVisualRegex {
    private const val MATCHES = """
(data => {
  const re = new RegExp(data.source, data.flags);
  const matches = [];
  let cost = 0;
  for (;;) {
    const match = re.exec(data.text);
    if (match === null) break;
    if (!match[0].length || matches.length >= 512 || match.length > 129) throw Error("match budget");
    const groups = Array.from(match, v => v == null ? "" : v);
    const named = match.groups || {};
    cost += groups.reduce((total,v) => total+v.length,0) +
        Object.values(named).reduce((total,v)=>total+(v||"").length,0);
    if (cost > 131072) throw Error("capture budget");
    matches.push({start:match.index,end:match.index+match[0].length,groups,named});
    if (!re.global) break;
  }
  return JSON.stringify(matches);
})
"""
    private val roleMacro = Regex("\\{\\{(char|user)\\}\\}", RegexOption.IGNORE_CASE)

    suspend fun transform(
        rule: RpRule, profile: RpProfile, raw: String, marker: String,
        onMatch: (IntRange) -> Unit = {},
    ): String {
        require(rule.extendedVisual && rule.display && !rule.request && !rule.browserOnly && rule.expression.length in 1..2048)
        require(rule.flags.length <= 6 && rule.flags.all { it in "gimsuy" } && rule.flags.toSet().size == rule.flags.length)
        require(rule.replacement.length <= 32768)
        require(raw.length <= 65536 && rule.trimStrings.size <= 16)
        val rows = matches(rule, profile, raw, 65536)
        var cursor = 0
        val out = StringBuilder()
        for (row in rows) {
            val match = row.jsonObject
            val start = match.getValue("start").jsonPrimitive.int
            val end = match.getValue("end").jsonPrimitive.int
            require(start >= cursor && end > start && end <= raw.length)
            onMatch(start until end)
            val groups = match.getValue("groups").jsonArray
            val named = match.getValue("named").jsonObject
            out.append(raw, cursor, start)
            out.append(RpExtensionEngine.replaceMatch(rule, profile, marker) { id ->
                when {
                    id == "&" -> groups.firstOrNull()?.jsonPrimitive?.contentOrNull.orEmpty()
                    id.startsWith("<") -> named[id.drop(1).dropLast(1)]?.jsonPrimitive?.contentOrNull.orEmpty()
                    else -> id.toIntOrNull()?.let { groups.getOrNull(it) }?.jsonPrimitive?.contentOrNull.orEmpty()
                }
            })
            require(out.length <= 65536)
            cursor = end
        }
        require(out.length + raw.length - cursor <= 65536)
        return out.append(raw, cursor, raw.length).toString()
    }

    /** Browser discovery needs match ranges/captures only, not a duplicated copy of
     * a long message with marker replacements. Preserve the existing native regex
     * heap, per-rule timeout, row and capture budgets; allow the same 256K floor
     * which PageReader already accepts. */
    internal data class PageMatch(val range: IntRange, val groups: List<String>, val named: Map<String,String>)

    suspend fun pageMatches(rule: RpRule, profile: RpProfile, raw: String): List<PageMatch> {
        require(rule.display && !rule.request && rule.expression.length in 1..2048)
        var cursor=0
        return matches(rule,profile,raw,262144).map { row ->
            val match=row.jsonObject
            val start=match.getValue("start").jsonPrimitive.int
            val end=match.getValue("end").jsonPrimitive.int
            require(start>=cursor && end>start && end<=raw.length)
            cursor=end
            val groups=match.getValue("groups").jsonArray.map { it.jsonPrimitive.contentOrNull.orEmpty() }
            val named=match.getValue("named").jsonObject.mapValues { it.value.jsonPrimitive.contentOrNull.orEmpty() }
            PageMatch(start until end,groups,named)
        }
    }

    private suspend fun matches(rule: RpRule, profile: RpProfile, raw: String, maxChars: Int): JsonArray {
        require(raw.length <= maxChars && rule.flags.length<=6 && rule.flags.all{it in "gimsuy"} &&
            rule.flags.toSet().size==rule.flags.length)
        val source = if (rule.escapedFindMacros) roleMacro.replace(rule.expression) {
            val name = if (it.groupValues[1].equals("char", true)) profile.character else profile.user
            buildString {
                name.take(256).forEach { c ->
                    if (c in "\\^$.*+?()[]{}|/") append('\\')
                    append(c)
                }
            }
        } else rule.expression
        require(source.length <= 4096)
        val input = buildJsonObject {
            put("source", source)
            put("flags", rule.flags)
            put("text", raw)
        }.toString()
        val json = quickJs(Dispatchers.Default) {
            memoryLimit = 32L * 1024 * 1024
            maxStackSize = 512L * 1024
            evaluationTimeoutMillis = 250L
            evaluate<String>(MATCHES + "(" + input + ")")
        }
        require(json.length <= 1_048_576)
        val rows = Json.parseToJsonElement(json).jsonArray
        require(rows.size <= 512)
        return rows

    }
}
