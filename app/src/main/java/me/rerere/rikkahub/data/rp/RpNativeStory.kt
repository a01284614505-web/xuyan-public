package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import kotlin.uuid.Uuid

/** Parse original assistant text only. A display rule cannot manufacture a native action. */
object RpNativeStory {
    private val tag = Regex("""(?i)<(choices|options)>([^<>]{1,8192})</\1>\s*$""")
    private val bullet = Regex("""^(?:[-*•]|\d{1,2}[.)、])\s+""")
    private val unsafe = Regex("""(?i)[\p{Cc}\p{Cf}\p{Zl}\p{Zp}<>|{}]|(?:javascript|data|file|intent|https?):""")
    private val placeholder = Regex("""(?i)<StatusPlaceHolderImpl\s*/>\s*$""")

    internal fun safe(options: List<String>) = options.size in 2..8 &&
        options.distinct().size == options.size && options.all {
            it.length in 1..256 && it.isNotBlank() && it == it.trim() && !it.startsWith('/') && !unsafe.containsMatchIn(it)
        }

    fun choices(text: String): RpExtensionEngine.Choices? {
        if (text.length > 65536) return null
        val match = tag.find(text) ?: return null
        val body = text.take(match.range.first).trimEnd()
        if (listOf("~~~", "\u0060\u0060\u0060", "<think", "<choices", "<options", "<script").any {
                body.contains(it, ignoreCase = true)
            }) return null
        val raw = match.groupValues[2].trim()
        val lines = if (raw.startsWith("[")) {
            val array = runCatching { RpMvu.strictLiteral(raw) }.getOrNull() as? JsonArray ?: return null
            array.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }
        } else raw.lines().map { it.trim().replaceFirst(bullet, "").trim() }
        if (!safe(lines) || lines.any { it in listOf("-", "*", "•") }) return null
        return RpExtensionEngine.Choices(body, "", lines, "", native = true)
    }

    fun eligible(message: UIMessage) = message.role == MessageRole.ASSISTANT &&
        !message.isContextCheckpoint && (!message.isSynthetic || message.isRpOpening) && !message.isRpDirection

    fun stripPlaceholder(text: String) = if (text.length <= 65536) placeholder.replace(text, "").trimEnd() else text

    fun accepts(config: RpConfig?, selected: List<UIMessage>, branch: List<Uuid>, option: String): Boolean {
        if (config?.enabled != true || !config.extensions.choicesEnabled ||
            selected.map { it.id } != branch) return false
        val last = selected.lastOrNull()?.takeIf(::eligible) ?: return false
        val raw = (last.parts.lastOrNull() as? UIMessagePart.Text)?.text ?: return false
        return option in choices(stripPlaceholder(raw))?.options.orEmpty()
    }
}

/** Per-row tap latch. A refused send leaves the current options usable. */
internal class StoryTap(private val options: List<String>) {
    private var submitted = false

    fun select(option: String, send: (String) -> Boolean): Boolean {
        if (submitted || option !in options || !RpNativeStory.safe(options)) return false
        submitted = true
        submitted = send(option)
        return submitted
    }
}

internal data class StoryField(val label: String, val value: String, val progress: Float? = null)

internal object StoryFields {
    private val ratio = Regex("""(\d{1,9}(?:\.\d{1,4})?)\s*(%|/\s*\d{1,9}(?:\.\d{1,4})?)""")
    private val unsafe = Regex("""[<>\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")

    private fun field(label: String, text: String): StoryField? {
        if (label.length > 96 || text.length !in 1..256 || text.isBlank() ||
            unsafe.containsMatchIn(label + text)) return null
        val progress = ratio.matchEntire(text)?.let {
            val max = if (it.groupValues[2] == "%") 100f else it.groupValues[2].drop(1).trim().toFloat()
            if (max > 0) (it.groupValues[1].toFloat() / max).coerceIn(0f, 1f) else null
        }
        return StoryField(label, text, progress)
    }

    fun variables(state: JsonObject, rules: JsonObject? = null): List<StoryField> {
        val fields = mutableListOf<StoryField>()
        fun visit(obj: JsonObject, prefix: String, pointer: String) {
            for ((name, value) in obj) {
                if (fields.size >= 16) return
                if (name.startsWith('$') || name.startsWith('_') || name.isBlank()) continue
                val path = pointer + "/" + name.replace("~", "~0").replace("/", "~1")
                val label = prefix + name
                val item = if (value is JsonArray && value.size == 2 &&
                    (value[1] as? JsonPrimitive)?.isString == true) value[0] else value
                if (item is JsonObject) {
                    if (item.keys == setOf("value", "max") && item.values.all { it is JsonPrimitive && !it.isString }) {
                        field(label, item["value"].toString() + "/" + item["max"])?.takeIf { it.progress != null }?.let(fields::add)
                    } else visit(item, "$label · ", path)
                } else if (item is JsonPrimitive && item != JsonNull) {
                    val rule = rules?.get(path) as? JsonObject
                    val max = (rule?.get("max") as? JsonPrimitive)?.doubleOrNull
                    val min = (rule?.get("min") as? JsonPrimitive)?.doubleOrNull ?: 0.0
                    val number = item.takeUnless { it.isString }?.doubleOrNull
                    val progress = if (number != null && max != null && max > min)
                        ((number - min) / (max - min)).toFloat().coerceIn(0f, 1f) else null
                    field(label, item.content)?.let { fields += if (progress == null) it else it.copy(progress = progress) }
                }
            }
        }
        visit(state, "", "")
        return fields
    }

    fun static(raw: String): List<StoryField> {
        if (raw.length > 4096) return emptyList()
        if (raw.startsWith("{")) {
            val obj = runCatching { RpMvu.strictLiteral(raw) }.getOrNull() as? JsonObject ?: return emptyList()
            return variables(obj["stat_data"] as? JsonObject ?: obj)
        }
        return raw.lines().filter { it.isNotBlank() }.take(16).mapNotNull {
            val parts = it.split(':', '：', limit = 2)
            field(if (parts.size > 1) parts.first().trim() else "", parts.last().trim())
        }
    }
}
