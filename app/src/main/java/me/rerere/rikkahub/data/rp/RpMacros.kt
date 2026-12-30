package me.rerere.rikkahub.data.rp

import kotlin.random.Random
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/** One evaluation per assembly. No global or persisted script state, no nested evaluation of results. */
internal class RpMacros(history: List<UIMessage>, private val warnings: MutableSet<String>,
    private val bindings: Map<String, String> = emptyMap(),
    private val mvu: JsonObject? = null,
    seed: Int? = null,
    initial: Map<String, String> = emptyMap(),
    pickSeed: Int? = null,
    private val fullHistory: List<UIMessage> = history,
    private val nowMillis: Long = System.currentTimeMillis(),
) {
    private val variables = initial.takeIf(RpPresetMacroLimits::valid).orEmpty().toMutableMap()
    private var changed = false
    private var stateBytes = variables.entries.sumOf { (key, value) ->
        RpPresetMacroLimits.stringBytes(key) + RpPresetMacroLimits.stringBytes(value) + 2
    } + 2
    private fun put(key: String, value: String): Boolean {
        if (key.length !in 1..128 || value.length > 65536 || (variables.size >= 512 && key !in variables)) return false
        val old = variables[key]
        val delta = if (old == null) RpPresetMacroLimits.stringBytes(key) + RpPresetMacroLimits.stringBytes(value) + 2
            else RpPresetMacroLimits.stringBytes(value) - RpPresetMacroLimits.stringBytes(old)
        if (stateBytes + delta > RpPresetMacroLimits.MAX_BYTES - 1024) {
            warnings += "预设变量存储达到安全上限，已保留之前的值"
            return false
        }
        if (old != value) changed = true
        variables[key] = value
        stateBytes += delta
        return true
    }
    private fun remove(key: String) {
        val old = variables.remove(key) ?: return
        stateBytes -= RpPresetMacroLimits.stringBytes(key) + RpPresetMacroLimits.stringBytes(old) + 2
        changed = true
    }
    fun snapshot(): Map<String, String>? = if (changed || variables.isNotEmpty()) variables.toMap() else null
    private val oneArg = Regex("""(?is)^(getvar|incvar|decvar|hasvar|varexists|deletevar|flushvar)\s+(.+)$""")
    private fun arguments(raw: String): List<String> = oneArg.matchEntire(raw)?.let {
        listOf(it.groupValues[1], it.groupValues[2])
    } ?: raw.split("::", limit = 3)
    private val turns = history.filter {
        !it.isContextCheckpoint && (!it.isSynthetic || it.isRpOpening) &&
            (it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT)
    }
    private val random = Random(seed ?: turns.lastOrNull()?.id?.toString()?.hashCode() ?: 0)
    private val stablePickSeed = pickSeed ?: turns.firstOrNull()?.id?.toString()?.hashCode() ?: 0
    private var pickOrdinal = 0
    private val choiceMacro = Regex("""(?is)^(random|pick)(?:::|:|\s+)(.*)$""")
    private fun choices(body: String): List<String> {
        if ("::" in body) return body.split("::").map(String::trim)
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var offset = 0
        while (offset < body.length) {
            if (body[offset] == '\\' && body.getOrNull(offset + 1) == ',') {
                current.append(','); offset += 2; continue
            }
            if (body[offset] == ',') { result += current.toString().trim(); current.clear() }
            else current.append(body[offset])
            offset++
        }
        result += current.toString().trim()
        return result
    }
    private var remaining = 2 * 1024 * 1024
    private val diceFormula = Regex("""(?i)(?:([0-9]*)d([0-9]+)|([0-9]+))(?:\s*([+-])\s*([0-9]+))?""")

    fun localValue(name: String): String {
        val value = variables[name].orEmpty()
        if (value.length > remaining) {
            warnings += "变量展开达到 2 Mi 字符上限，已停止展开"
            return ""
        }
        remaining -= value.length
        return value
    }

    private fun last(role: MessageRole?): String {
        val msg = fullHistory.asSequence().filter { !it.isContextCheckpoint && (!it.isSynthetic || it.isRpOpening) &&
            it.role in setOf(MessageRole.USER, MessageRole.ASSISTANT) }.lastOrNull { role == null || it.role == role } ?: return ""
        return msg.parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
    }

    fun resolveMvu(raw: String, preferPresetLocal: Boolean = false): String? {
        val args = oneArg.matchEntire(raw)?.let { listOf(it.groupValues[1], it.groupValues[2]) }
            ?: raw.split("::", limit = 2)
        if (args.size != 2) return null
        return resolveMvuCall(args[0].lowercase(), args[1], preferPresetLocal)
    }

    fun resolveMvuCall(command: String, key: String, preferPresetLocal: Boolean = false): String? {
        if (command !in setOf("get_message_variable", "getvar")) return null
        if (preferPresetLocal && command == "getvar" && key.trim() in variables) return null
        val data = mvu ?: return null
        val result = RpMvu.variable(data, key.trim()) ?: return null
        if (result.length > remaining) {
            warnings += "变量展开达到 2 Mi 字符上限，已停止展开"
            return ""
        }
        remaining -= result.length
        return result
    }

    fun resolve(raw: String): String? {
        val args = arguments(raw)
        val choice = choiceMacro.matchEntire(raw)
        val command = choice?.groupValues?.get(1)?.lowercase() ?:
            if (raw.startsWith("roll ", ignoreCase = true)) "roll" else args.first().substringBefore(':').lowercase()
        val values = when {
            choice != null -> choices(choice.groupValues[2])
            command == "roll" -> listOf(raw.drop(4).trimStart(' ', ':').trim())
            else -> args.drop(1)
        }
        return resolveCall(command, values, raw)
    }

    private fun jsonValue(value: JsonElement?): String = when (value) {
        null, JsonNull -> ""
        is JsonPrimitive -> value.content
        else -> value.toString()
    }

    private fun keyedVariable(name: String, key: String, value: String? = null): String? {
        if (name.length !in 1..128 || key.isEmpty() || key.length > 256) return null
        // JSON data only, no property access or JS prototype semantics. Avoid an
        // adversarial sparse allocation and parse with the existing depth guard.
        val old = variables[name]
        val index = key.toIntOrNull()
        val element = if (old.isNullOrBlank()) null else runCatching {
            RpImportPreflight.parse(old, 65536, 32)
        }.getOrNull()
        if (value == null) return when (element) {
            is JsonObject -> jsonValue(element[key])
            is JsonArray -> jsonValue(index?.let { element.getOrNull(it) })
            else -> ""
        }
        if (old != null && old.isNotBlank() && element !is JsonObject && element !is JsonArray && element != JsonNull) return null
        val scalar = JsonPrimitive(value)
        val updated = when {
            element is JsonObject || (element == null || element == JsonNull) && index == null ->
                JsonObject((element as? JsonObject).orEmpty() + (key to scalar))
            element is JsonArray || (element == null || element == JsonNull) && index != null -> {
                val i = index?.takeIf { it in 0..4095 } ?: return null
                val list = (element as? JsonArray).orEmpty().toMutableList()
                while (list.size <= i) list += JsonNull
                list[i] = scalar
                JsonArray(list)
            }
            else -> return null
        }
        return if (put(name, updated.toString())) "" else null
    }

    fun resolveCall(command: String, values: List<String>, raw: String): String? {
        val args = listOf(command) + values
        val key = values.firstOrNull()?.trim().orEmpty()
        val result = when (command) {
            "lastmessage" -> last(null)
            "lastusermessage" -> last(MessageRole.USER)
            "lastcharmessage" -> last(MessageRole.ASSISTANT)
            "lastmessageid", "firstincludedmessageid", "allchatrange" -> {
                val full = fullHistory.filter { !it.isContextCheckpoint && (!it.isSynthetic || it.isRpOpening) &&
                    it.role in setOf(MessageRole.USER, MessageRole.ASSISTANT) }
                when (command) {
                    "lastmessageid" -> full.lastIndex.takeIf { it >= 0 }?.toString().orEmpty()
                    "firstincludedmessageid" -> turns.firstOrNull()?.let { first -> full.indexOfFirst { it.id == first.id }.takeIf { it >= 0 } }?.toString().orEmpty()
                    else -> if (full.isEmpty()) "" else "0-${full.lastIndex}"
                }
            }
            "noop" -> ""
            "space", "newline" -> {
                val count = (values.singleOrNull()?.trim() ?: "1").toIntOrNull()?.takeIf { it in 0..65536 } ?: return null
                (if (command == "space") " " else "\n").repeat(count)
            }
            "reverse" -> values.singleOrNull()?.let { text ->
                val reversed = StringBuilder(text.length)
                var end = text.length
                while (end > 0) { val cp = text.codePointBefore(end); reversed.appendCodePoint(cp); end -= Character.charCount(cp) }
                reversed.toString()
            }
            "time", "date", "weekday", "isotime", "isodate", "datetimeformat", "idleduration", "idle_duration", "timediff" ->
                RpMacroTime.resolve(command.lowercase(), values, nowMillis, fullHistory)
            "setvar", "addvar" -> {
                if (args.size != 3 || key.length !in 1..128 || (variables.size >= 512 && key !in variables)) return null
                val old = variables[key].orEmpty()
                val new = args[2]
                val sum = if (args[0].equals("setvar", true)) new else {
                    val array = if (old.trimStart().startsWith("[")) runCatching {
                        RpImportPreflight.parse(old, 65536, 32) as? JsonArray
                    }.getOrNull() else null
                    val a = old.ifBlank { "0" }.toDoubleOrNull()
                    val b = new.toDoubleOrNull()
                    if (array != null) JsonArray(array + JsonPrimitive(new)).toString()
                    else if (a != null && b != null && (a + b).isFinite()) (a + b).toString().removeSuffix(".0")
                    else old + new
                }
                if (!put(key, sum)) return null
                ""
            }
            "incvar", "decvar" -> {
                if (args.size != 2 || key.length !in 1..128) return null
                val old = variables[key].orEmpty()
                val delta = if (command == "incvar") 1 else -1
                val value = old.ifBlank { "0" }.toDoubleOrNull()
                val next = if (value != null && (value + delta).isFinite())
                    (value + delta).toString().removeSuffix(".0") else old + delta
                if (!put(key, next)) return null
                next
            }
            "hasvar", "varexists" -> {
                if (args.size != 2 || key.length !in 1..128) return null
                (key in variables).toString()
            }
            "deletevar", "flushvar" -> {
                if (args.size != 2 || key.length !in 1..128) return null
                remove(key)
                ""
            }
            "xbgetvar" -> {
                if (args.size != 2 || key.length !in 1..128) return null
                bindings[key]?.takeIf { it.length <= 8192 } ?: run {
                    warnings += "未绑定扩展变量，保留原文：" + key.take(80)
                    return null
                }
            }
            "getvarkey", "getvarindex" -> {
                if (values.size != 2) return null
                keyedVariable(key, values[1].trim())
            }
            "setvarkey", "setvarindex" -> {
                if (values.size != 3) return null
                keyedVariable(key, values[1].trim(), values[2])
            }
            "getvar" -> {
                if (args.size != 2 || key.isEmpty()) return null
                variables[key] ?: bindings[key]?.takeIf { it.length <= 8192 } ?: run {
                    warnings += "本轮未定义变量，取空值：" + key.take(80)
                    ""
                }
            }
            "random", "pick" -> {
                if (raw.length > 65536) return null
                if (values.isEmpty()) "" else if (command == "random") values.random(random)
                // ST pick is stable per chat and macro position, not tied to the
                // generation's random/roll seed. This is deterministic, not a JS RNG clone.
                else values.random(Random(31 * (31 * stablePickSeed + raw.hashCode()) + pickOrdinal++))
            }
            "roll" -> {
                // ST supports {{roll:6}}, {{roll 1d6}}, and simple signed modifiers.
                // Parse numeric data only: no evaluator, nested formulas or arbitrary code.
                val formula = values.singleOrNull()?.trim() ?: return null
                val dice = diceFormula.matchEntire(formula) ?: return null
                val n = dice.groupValues[1].ifEmpty { "1" }.toIntOrNull()?.takeIf { it in 1..100 } ?: return null
                val faces = (dice.groupValues[2].ifEmpty { dice.groupValues[3] })
                    .toIntOrNull()?.takeIf { it in 1..10000 } ?: return null
                val amount = dice.groupValues[5].ifEmpty { "0" }.toIntOrNull() ?: return null
                val modifier = if (dice.groupValues[4] == "-") -amount.toLong() else amount.toLong()
                ((1..n).sumOf { random.nextInt(1, faces + 1) }.toLong() + modifier).toString()
            }
            else -> return null
        } ?: return null
        if (result.length > remaining) {
            warnings += "变量展开达到 2 Mi 字符上限，已停止展开"
            return ""
        }
        remaining -= result.length
        return result
    }
}
