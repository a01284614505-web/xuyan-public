package me.rerere.rikkahub.data.rp

import com.google.re2j.Pattern
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/** Explicit session settings. Nothing is enabled just by opening a card. */
@Serializable
data class RpExtensions(
    val statusEnabled: Boolean = false,
    val repliesEnabled: Boolean = false,
    val replies: List<RpReply> = emptyList(),
    val rules: List<RpRule> = emptyList(),
    val rulesEnabled: Boolean = false,
    val choicesEnabled: Boolean = false,
    val interactiveHtml: Boolean = false,
    val presetSampling: Boolean = false,
    val bindings: Map<String, String> = emptyMap(),
    // Conversation-owned script registry. No import grants execution permission.
    val tavernScripts: List<RpTavernScript> = emptyList(),
    val tavernRuntimeState: TavernRuntimeState = TavernRuntimeState(),
    val tavernCheckpoints: List<TavernCheckpoint> = emptyList(),
    val mvu: RpMvuOptions = RpMvuOptions(),
)

@Serializable
data class RpReply(val label: String, val message: String)

@Serializable
data class RpRule(
    val name: String,
    val expression: String,
    val replacement: String,
    val flags: String = "g",
    val user: Boolean = false,
    val assistant: Boolean = true,
    val display: Boolean = true,
    val request: Boolean = false,
    val enabled: Boolean = true,
    val minDepth: Int = 0,
    val maxDepth: Int = Int.MAX_VALUE,
    val runOnEdit: Boolean = true,
    val worldInfo: Boolean = false,
    val choiceTemplate: Boolean = false,
    val choiceSpeaker: String = "",
    val choiceDraft: Boolean = false,
    val extendedRequest: Boolean = false,
)

data class RpImport<T>(val accepted: List<T>, val issues: List<String>)
data class RpView(val text: String, val status: String?, val warnings: List<String>)

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.flag(key: String): Boolean = when (this[key]) {
    null, JsonPrimitive(false) -> false
    JsonPrimitive(true) -> true
    else -> error("开关格式错误：$key")
}

private fun RpRule.compile(): Pattern {
    require(expression.length in 1..384 && replacement.length <= 1024) { "表达式或替换文本过长" }
    require(flags.length <= 4 && flags.all { it in "gims" }) { "仅支持 g/i/m/s" }
    require(user || assistant) { "缺少作用对象" }
    require(display || request) { "缺少作用范围" }
    val options = flags.filterNot { it == 'g' }
    val pattern = Pattern.compile((if (options.isEmpty()) "" else "(?$options)") + expression)
    require(!pattern.matcher("").find()) { "不支持空匹配" }
    return pattern
}

/** Data-only adapter. The caller shows the draft before copying it into RpConfig. */
object RpExtensionImporter {
    private fun <T> parse(items: JsonArray, read: (JsonObject) -> T): RpImport<T> {
        require(items.size <= 64) { "单次最多导入 64 项" }
        val issues = mutableListOf<String>()
        val accepted = items.mapIndexedNotNull { i, item ->
            try {
                read(item as? JsonObject ?: error("应为对象"))
            } catch (e: RuntimeException) {
                issues += "第 " + (i + 1) + " 项：" + (e.message ?: "不支持").take(160)
                null
            }
        }
        return RpImport(accepted, issues)
    }

    fun replies(root: JsonObject): RpImport<RpReply> {
        val items = root["qrList"] as? JsonArray ?: error("缺少 qrList")
        return parse(items) { item ->
            val message = item.string("message") ?: error("缺少 message")
            require(message.isNotBlank() && message.length <= 4096) { "回复为空或过长" }
            require(message.lines().none { it.trimStart().startsWith("/") } &&
                item.keys.none { it.startsWith("executeOn") && item.flag(it) } &&
                !item.flag("isHidden") && !item.flag("automationOnly") && !item.flag("executeBeforeGeneration") &&
                item.string("automationId").isNullOrBlank()
            ) { "不导入命令、隐藏或自动执行项" }
            require(!Regex("\\{\\{(?!user\\}\\}|char\\}\\})", RegexOption.IGNORE_CASE).containsMatchIn(message)) {
                "只支持 user 和 char 宏"
            }
            RpReply(item.string("label").orEmpty().ifBlank { message }.take(48), message)
        }
    }

    fun rules(items: JsonArray): RpImport<RpRule> = parse(items) { item ->
        val raw = item.string("findRegex") ?: error("缺少 findRegex")
        val slash = raw.lastIndexOf('/').takeIf { raw.startsWith('/') && it > 0 }
        val placement = item["placement"] as? JsonArray ?: error("缺少 placement")
        require(placement.isNotEmpty() && placement.all { it == JsonPrimitive(1) || it == JsonPrimitive(2) || it == JsonPrimitive(5) }) { "仅适配用户、助手及世界书" }
        fun depth(key: String, fallback: Int): Int {
            val rawDepth = item[key] ?: return fallback
            if (rawDepth == JsonNull) return fallback
            val value = (rawDepth as? JsonPrimitive)?.intOrNull ?: error("深度格式错误")
            require(value >= -1) { "深度不可小于 -1" }
            return if (value == -1) fallback else value
        }
        val minimum = depth("minDepth", 0)
        val maximum = depth("maxDepth", Int.MAX_VALUE)
        require(minimum <= maximum) { "深度范围错误" }
        val replace = item.string("replaceString") ?: error("缺少 replaceString")
        val choice = raw.contains("<small>", true) && raw.contains("tips") &&
            (1..4).all { raw.contains(it.toString() + "️⃣") } &&
            (replace.contains("/trigger") || replace.contains("/setinput ")) && replace.contains("option-btn")
        val speaker = if (choice) Regex("/sendas +name=([^\\s|$]{1,64}) +compact=true").find(replace)?.groupValues?.get(1).orEmpty() else ""
        require((item["trimStrings"] == null || item["trimStrings"] == JsonArray(emptyList())) &&
            (choice || item["substituteRegex"] == null || item["substituteRegex"] == JsonPrimitive(0))
        ) { "未支持裁剪或动态表达式" }
        val visual = item.flag("markdownOnly")
        val prompt = item.flag("promptOnly")
        require(visual || prompt) { "暂不支持修改原始存档的规则" }
        require(choice || !Regex("(?i)<(?:script|iframe|style|html|body|div|button)\\b").containsMatchIn(replace)) {
            "交互式模板需要单独适配，未执行"
        }
        val expression = if (slash == null) raw else raw.substring(1, slash)
        val flags = if (slash == null) "" else raw.substring(slash + 1)
        val extended = prompt && !visual && listOf("(?=", "(?!", "(?<=", "(?<!").any { it in expression }
        require(expression.length <= 2048 && flags.length <= 4 && flags.all { it in "gims" }) { "表达式或标志不支持" }
        require(choice || (!replace.contains("{{") && !Regex("\\$(?![0-9&$])").containsMatchIn(replace))) { "替换宏不兼容" }
        RpRule(
            name = item.string("scriptName").orEmpty().take(80),
            expression = expression,
            replacement = if (choice) "" else replace,
            flags = flags,
            worldInfo = JsonPrimitive(5) in placement,
            choiceTemplate = choice, choiceSpeaker = speaker, extendedRequest = extended,
            choiceDraft = choice && replace.contains("/setinput ") && !replace.contains("/sendas "),
            user = JsonPrimitive(1) in placement, assistant = JsonPrimitive(2) in placement,
            display = visual, request = prompt, enabled = !item.flag("disabled"),
            minDepth = minimum, maxDepth = maximum, runOnEdit = item.flag("runOnEdit"),
        ).also {
            if (!extended && !choice) it.compile()
            if (extended) require(replace.length <= 1024) { "替换过长" }
        }
    }

    fun fromSource(source: JsonObject): RpImport<RpRule> {
        val root = source["data"] as? JsonObject ?: source
        val ext = root["extensions"] as? JsonObject
        val items = ext?.get("regex_scripts") ?: root["regex_scripts"] ?: return RpImport(emptyList(), emptyList())
        return rules(items as? JsonArray ?: error("regex_scripts 应为数组"))
    }
}

object RpExtensionEngine {
    private val macro = Regex("\\{\\{(user|char)\\}\\}", RegexOption.IGNORE_CASE)
    private val reference = Regex("\\$([0-9]{1,2}|&|\\$)")

    /** Returns text only. No dispatch, input injection, HTML rendering or script evaluation. */
    fun draft(config: RpConfig, index: Int): String? {
        if (!config.enabled || !config.extensions.repliesEnabled) return null
        val value = config.extensions.replies.getOrNull(index)?.message ?: return null
        return macro.replace(value) {
            if (it.groupValues[1].equals("char", true)) config.profile.character.take(256)
            else config.profile.user.take(256)
        }.take(16384)
    }

    private class Pipeline(config: RpConfig, request: Boolean, val warnings: MutableSet<String>) {
        private val rules = config.extensions.rules.filter {
            config.extensions.rulesEnabled && it.enabled && !it.choiceTemplate && !it.extendedRequest && (if (request) it.request else it.display)
        }.let {
            if (it.size > 32) warnings += "仅运行前 32 条正则"
            it.take(32)
        }.mapNotNull {
            try {
                it to it.compile()
            } catch (_: RuntimeException) {
                warnings += "无效正则，已跳过：" + it.name
                null
            }
        }
        private var work = 2_000_000

        fun transform(raw: String, user: Boolean, depth: Int, editing: Boolean = false): String {
            var value = raw
            for ((rule, pattern) in rules) {
                if (depth !in rule.minDepth..rule.maxDepth || (editing && !rule.runOnEdit)) continue
                if (!(if (user) rule.user else rule.assistant)) continue
                if (value.length > 65536 || work < value.length + 1) {
                    warnings += "超过正则处理上限，保留原文"
                    return raw
                }
                work -= value.length + 1
                try {
                    val m = pattern.matcher(value)
                    val out = StringBuilder()
                    var last = 0
                    var matches = 0
                    while (m.find()) {
                        require(++matches <= 512 && m.end() > m.start())
                        out.append(value, last, m.start())
                        var begin = 0
                        for (token in reference.findAll(rule.replacement)) {
                            out.append(rule.replacement, begin, token.range.first)
                            val id = token.groupValues[1]
                            when (id) {
                                "$" -> out.append('$')
                                "&" -> out.append(m.group())
                                else -> out.append(m.group(id.toInt()).orEmpty())
                            }
                            require(out.length <= 65536)
                            begin = token.range.last + 1
                        }
                        out.append(rule.replacement, begin, rule.replacement.length)
                        require(out.length <= 65536)
                        last = m.end()
                        if ('g' !in rule.flags) break
                    }
                    if (matches > 0) {
                        require(out.length + value.length - last <= 65536)
                        value = out.append(value, last, value.length).toString()
                    }
                } catch (_: RuntimeException) {
                    warnings += "替换失败或超过上限，已跳过：" + rule.name
                }
            }
            return value
        }
    }

    internal fun request(config: RpConfig, history: List<UIMessage>, warnings: MutableSet<String>): List<UIMessage> {
        if (!config.enabled || !config.extensions.rulesEnabled) return history
        val pipeline = Pipeline(config, true, warnings)
        fun dialogue(msg: UIMessage) = !msg.isContextCheckpoint && (!msg.isSynthetic || msg.isRpOpening) &&
            (msg.role == MessageRole.USER || msg.role == MessageRole.ASSISTANT)
        var depth = history.count(::dialogue)
        return history.map { msg ->
            if (!dialogue(msg)) return@map msg
            depth--
            val parts = msg.parts.map { part ->
                if (part !is UIMessagePart.Text) part else {
                    val text = pipeline.transform(part.text, msg.role == MessageRole.USER, depth)
                    if (text == part.text) part else part.copy(text = text)
                }
            }
            if (parts == msg.parts) msg else msg.copy(parts = parts)
        }
    }

    data class Choices(val text: String, val heading: String, val options: List<String>, val tips: String)

    // Native alternative to a four-choice HTML/JS template. Never evaluate imported markup.
    private val choicesPattern = Pattern.compile(
        "(?is)<small>\\s*(.*?)\\s*1️⃣\\s*(.*?)\\s*2️⃣\\s*(.*?)\\s*3️⃣\\s*(.*?)\\s*4️⃣\\s*(.*?)\\s*tips[:：]\\s*(.*?)\\s*</small>\\s*$"
    )

    fun choices(config: RpConfig, raw: String, complete: Boolean = true): Choices? {
        if (!config.enabled || !config.extensions.choicesEnabled || !complete || raw.length > 65536) return null
        if (config.extensions.rules.any { it.choiceTemplate } &&
            (!config.extensions.rulesEnabled || config.extensions.rules.none { it.enabled && it.choiceTemplate })) return null
        val start = raw.lastIndexOf("<small>", ignoreCase = true)
        if (start < 0) return null
        val close = raw.indexOf("</small>", start, ignoreCase = true)
        if (close < 0 || close - start > 8192) return null
        val end = close + "</small>".length
        val match = choicesPattern.matcher(raw.substring(start, end))
        if (!match.matches()) return null
        val fields = (1..6).map { match.group(it).trim() }
        if (fields.any { '<' in it || '>' in it }) return null
        val options = fields.subList(1, 5)
        if (options.any { it.isBlank() || it.length > 1024 || it.startsWith("/") }) return null
        return Choices((raw.take(start) + raw.substring(end)).trimEnd(), fields.first(), options, fields.last())
    }

    fun choiceLine(config: RpConfig, text: String): String {
        val template = config.extensions.rules.firstOrNull { it.enabled && it.choiceTemplate }
        val speaker = template?.choiceSpeaker.orEmpty()
        val cleaned = text.replace("|", "").replace(Regex("[\\r\\n]+"), " ").trim()
        return if (speaker.isBlank()) cleaned else "$speaker: $cleaned"
    }

    /** Call with the original text, never a previously rendered streaming fragment. */
    fun view(config: RpConfig, raw: String, user: Boolean = false, complete: Boolean = true, depth: Int = 0, editing: Boolean = false): RpView {
        if (!config.enabled || !complete) return RpView(raw, null, emptyList())
        val warnings = linkedSetOf<String>()
        val text = Pipeline(config, false, warnings).transform(raw, user, depth, editing)
        if (!config.extensions.statusEnabled || user) return RpView(text, null, warnings.toList())
        val start = text.lastIndexOf("<status>")
        val end = if (start < 0) -1 else text.indexOf("</status>", start + 8)
        if (start < 0 || end < 0 || end - start !in 9..1032 || text.substring(end + 9).isNotBlank())
            return RpView(text, null, warnings.toList())
        val status = text.substring(start + 8, end).trim()
        if (status.isBlank() || '<' in status || '>' in status) return RpView(text, null, warnings.toList())
        return RpView(text.take(start).trimEnd(), status, warnings.toList())
    }
}

internal data class RpSampling(val temperature: Float?, val topP: Float?, val maxTokens: Int?)

internal fun RpPreset.sampling(): RpSampling? {
    fun number(key: String) = (source[key] as? JsonPrimitive)?.takeUnless { it.isString }
    val temp = number("temperature")?.floatOrNull?.takeIf { it in 0f..2f }
    val top = number("top_p")?.floatOrNull?.takeIf { it in 0f..1f }
    val limit = number("openai_max_tokens")?.intOrNull?.takeIf { it in 1..131072 }
    return if (temp == null && top == null && limit == null) null else RpSampling(temp, top, limit)
}
