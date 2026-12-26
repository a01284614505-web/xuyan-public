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
    val visualRulesEnabled: Boolean = true,
    val directMarkup: Boolean = false,
    val ruleImportIssues: List<String> = emptyList(),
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
    val staticHtml: Boolean = false,
    val trimStrings: List<String> = emptyList(),
    val escapedFindMacros: Boolean = false,
    val extendedVisual: Boolean = false,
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

private val roleMacro = Regex("\\{\\{(user|char)\\}\\}", RegexOption.IGNORE_CASE)
private val anyMacro = Regex("\\{\\{[^{}]*\\}\\}")
private fun RpProfile.expandRole(name: String) = if (name.equals("char", true)) character.take(256) else user.take(256)

private fun RpRule.compile(profile: RpProfile = RpProfile("user", "char")): Pattern {
    require(expression.length in 1..2048 && replacement.length <= (if (staticHtml && display && !request) 32768 else 1024)) {
        "表达式或替换文本过长"
    }
    require(!staticHtml || display && !request) { "HTML 美化只能应用于显示" }
    require(Regex("\\$[0-9&$<]|\\{\\{").findAll(replacement).take(129).count() <= 128) { "替换捕获次数超限" }
    require(trimStrings.size <= 16 && trimStrings.all { it.isNotEmpty() && it.length <= 256 }) { "裁剪文本超限" }
    require(flags.length <= 4 && flags.all { it in "gims" }) { "仅支持 g/i/m/s" }
    require(user || assistant) { "缺少作用对象" }
    require(display || request) { "缺少作用范围" }
    val options = flags.filterNot { it == 'g' }
    require(!escapedFindMacros || display && !request) { "动态查找宏只支持仅显示规则" }
    val source = if (escapedFindMacros) roleMacro.replace(expression) {
        Pattern.quote(profile.expandRole(it.groupValues[1]))
    } else expression
    require(source.length <= 4096) { "展开后的表达式过长" }
    val pattern = Pattern.compile((if (options.isEmpty()) "" else "(?$options)") + source)
    // SillyTavern commonly wraps/removes an entire non-empty message.
    // Whitelist the exact anchored form, not arbitrary zero-width matches.
    require(!pattern.matcher("").find() || expression == "^([\\s\\S]*)$") { "不支持空匹配" }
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
        require(raw.length <= 2058 && replace.length <= 32768) { "规则过长" }
        val choice = raw.contains("<small>", true) && raw.contains("tips") &&
            (1..4).all { raw.contains(it.toString() + "️⃣") } &&
            (replace.contains("/trigger") || replace.contains("/setinput ")) && replace.contains("option-btn")
        val speaker = if (choice) Regex("/sendas +name=([^\\s|$]{1,64}) +compact=true").find(replace)?.groupValues?.get(1).orEmpty() else ""
        val visual = item.flag("markdownOnly")
        val prompt = item.flag("promptOnly")
        require(visual || prompt) { "未限定显示或请求的规则会修改原始存档，未导入" }
        val trims = when (val rawTrims = item["trimStrings"]) {
            null -> emptyList()
            is JsonArray -> rawTrims.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                ?: error("trimStrings 必须为字符串数组") }
            else -> error("trimStrings 格式错误")
        }
        require(trims.size <= 16 && trims.all { it.isNotEmpty() && it.length <= 256 &&
            anyMacro.findAll(it).all { token -> roleMacro.matches(token.value) } }) { "裁剪文本超限或包含未知宏" }
        require(!prompt || trims.isEmpty()) { "请求规则暂不支持裁剪字符串" }
        val escapedMacros = item["substituteRegex"] == JsonPrimitive(2)
        require(choice || item["substituteRegex"] == null || item["substituteRegex"] == JsonPrimitive(0) ||
            escapedMacros && visual && !prompt) {
            "未支持请求宏或未转义动态查找表达式"
        }
        if (escapedMacros) require(anyMacro.findAll(raw).all { roleMacro.matches(it.value) }) { "查找表达式含未知宏" }
        val staticHtml = !choice && RpStaticBeauty.isTemplate(replace)
        require(choice || !RpStaticBeauty.hasActiveMarkup(replace)) { "主动脚本、页面导航或互动模板未执行" }
        require(!staticHtml || visual && !prompt) { "HTML 美化只接受仅显示规则，不会送给模型" }
        val expression = if (slash == null) raw else raw.substring(1, slash)
        val flags = if (slash == null) "" else raw.substring(slash + 1)
        val lookaround = listOf("(?=", "(?!", "(?<=", "(?<!").any { it in expression }
        val backref = Regex("\\\\(?:[1-9]|k<)").containsMatchIn(expression)
        val extended = prompt && !visual && lookaround
        val extendedVisual = visual && !prompt && (lookaround || backref || flags.any { it in "uy" })
        require(expression.length in 1..2048 && flags.length <= 6 && flags.toSet().size == flags.length &&
            flags.all { it in if (extendedVisual) "gimsuy" else "gims" }) { "表达式或标志不支持" }
        val replacement = if (visual && !prompt) replace.replace(Regex("\\{\\{match}}", RegexOption.IGNORE_CASE)) { "\$0" } else replace
        val extraVisual = visual && !prompt
        require(choice || (if (extraVisual) {
            anyMacro.findAll(replacement).all { roleMacro.matches(it.value) } &&
                !Regex("\\$(?![0-9&$]|<[a-zA-Z0-9_]+>)").containsMatchIn(replacement)
        } else !replacement.contains("{{") && !Regex("\\$(?![0-9&$])").containsMatchIn(replacement))) {
            "替换宏不兼容"
        }
        RpRule(
            name = item.string("scriptName").orEmpty().take(80),
            expression = expression,
            replacement = if (choice) "" else replacement,
            flags = flags,
            worldInfo = JsonPrimitive(5) in placement,
            choiceTemplate = choice, choiceSpeaker = speaker, extendedRequest = extended,
            choiceDraft = choice && replace.contains("/setinput ") && !replace.contains("/sendas "),
            user = JsonPrimitive(1) in placement, assistant = JsonPrimitive(2) in placement,
            display = visual, request = prompt, enabled = !item.flag("disabled"),
            minDepth = minimum, maxDepth = maximum, runOnEdit = item.flag("runOnEdit"),
            staticHtml = staticHtml, trimStrings = trims, escapedFindMacros = escapedMacros, extendedVisual = extendedVisual,
        ).also {
            if (!extended && !extendedVisual && !choice) it.compile()
            if (extended || extendedVisual) require(replace.length <= if (staticHtml) 32768 else 1024) { "替换过长" }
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
    private val reference = Regex("\\$([0-9]{1,3}|&|\\$|<[a-zA-Z0-9_]+>)|\\{\\{(user|char)\\}\\}", RegexOption.IGNORE_CASE)

    /** Returns text only. No dispatch, input injection, HTML rendering or script evaluation. */
    fun draft(config: RpConfig, index: Int): String? {
        if (!config.enabled || !config.extensions.repliesEnabled) return null
        val value = config.extensions.replies.getOrNull(index)?.message ?: return null
        return macro.replace(value) {
            if (it.groupValues[1].equals("char", true)) config.profile.character.take(256)
            else config.profile.user.take(256)
        }.take(16384)
    }

    private class Pipeline(config: RpConfig, request: Boolean, val warnings: MutableSet<String>,
        private val htmlMarker: String = java.util.UUID.randomUUID().toString(), private val finalizeHtml: Boolean = true) {
        private val profile = config.profile
        private val rules = config.extensions.rules.filter {
            config.extensions.rulesEnabled && it.enabled && !it.choiceTemplate && !it.extendedRequest && !it.extendedVisual &&
                (if (request) it.request && !it.staticHtml else it.display && config.extensions.visualRulesEnabled)
        }.let {
            if (it.size > 64) warnings += "仅运行前 64 条正则"
            it.take(64)
        }.mapNotNull {
            try {
                it to it.compile(profile)
            } catch (_: RuntimeException) {
                warnings += "无效正则，已跳过：" + it.name
                null
            }
        }
        private var work = 2_000_000

        fun transform(raw: String, user: Boolean, depth: Int, editing: Boolean = false): String {
            // Do not synthesize messages or apply zero-width matches to empty input.
            if (raw.isEmpty()) return raw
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
                    if (value.isEmpty()) continue
                    val out = StringBuilder()
                    var matches = 0
                    for ((part, opaque) in RpStaticBeauty.parts(value, htmlMarker)) {
                        if (opaque || ('g' !in rule.flags && matches > 0)) {
                            out.append(part)
                            continue
                        }
                        val m = pattern.matcher(part)
                        var last = 0
                        while (m.find()) {
                            require(++matches <= 512 && m.end() > m.start())
                            out.append(part, last, m.start())
                            out.append(replaceMatch(rule, profile, htmlMarker) { id ->
                                when {
                                    id == "&" -> m.group()
                                    id.startsWith("<") -> runCatching { m.group(id.drop(1).dropLast(1)) }.getOrNull().orEmpty()
                                    else -> id.toIntOrNull()?.takeIf { it <= m.groupCount() }?.let { m.group(it) }.orEmpty()
                                }
                            })
                            require(out.length <= 65536)
                            last = m.end()
                            if ('g' !in rule.flags) break
                        }
                        out.append(part, last, part.length)
                        require(out.length <= 65536)
                    }
                    if (matches > 0) value = out.toString()
                } catch (_: RuntimeException) {
                    warnings += "替换失败或超过上限，已跳过：" + rule.name
                }
            }
            return if (finalizeHtml && rules.any { it.first.staticHtml }) {
                try {
                    RpStaticBeauty.toMarkdown(value, htmlMarker)
                } catch (_: RuntimeException) {
                    warnings += "HTML 美化超限或结构不兼容，保留原文"
                    raw
                }
            } else value
        }
    }

    /** Shared replacement semantics; the regex matcher supplies captured values only. */
    internal fun replaceMatch(rule: RpRule, profile: RpProfile, marker: String, capture: (String) -> String): String {
        val replaced = StringBuilder()
        var begin = 0
        for (token in reference.findAll(rule.replacement)) {
            replaced.append(rule.replacement, begin, token.range.first)
            val id = token.groupValues[1]
            val macroName = token.groupValues[2]
            if (id == "$") replaced.append('$') else {
                val group = if (macroName.isNotEmpty()) profile.expandRole(macroName) else capture(id)
                val trimmed = if (macroName.isNotEmpty()) group else rule.trimStrings.fold(group) { current, trim ->
                    val literal = roleMacro.replace(trim) { profile.expandRole(it.groupValues[1]) }
                    if (literal.isEmpty()) current else current.replace(literal, "")
                }
                replaced.append(if (rule.staticHtml) RpStaticBeauty.escapeCapture(rule.replacement, token.range.first, trimmed) else trimmed)
            }
            require(replaced.length <= 65536)
            begin = token.range.last + 1
        }
        replaced.append(rule.replacement, begin, rule.replacement.length)
        require(replaced.length <= 65536)
        return if (rule.staticHtml) RpStaticBeauty.mark(replaced.toString(), marker) else replaced.toString()
    }

    /** Advanced ECMAScript rules run only as data in the pre-bounded regex engine. */
    suspend fun viewCompatible(config: RpConfig, raw: String, user: Boolean = false,
        complete: Boolean = true, depth: Int = 0, editing: Boolean = false): RpView {
        if (!config.enabled || !complete || !config.extensions.rulesEnabled || !config.extensions.visualRulesEnabled) {
            return view(config, raw, user, complete, depth, editing)
        }
        val rules = config.extensions.rules.filter {
            it.enabled && it.display && !it.choiceTemplate && !it.extendedRequest &&
                depth in it.minDepth..it.maxDepth && (!editing || it.runOnEdit) && (if (user) it.user else it.assistant)
        }.take(64)
        if (rules.none { it.extendedVisual }) return view(config, raw, user, complete, depth, editing)
        val warnings = linkedSetOf<String>()
        val marker = java.util.UUID.randomUUID().toString()
        // At most four bounded JS evaluations per displayed part. The linear
        // engine is still used for ordinary expressions, preserving import order.
        var jsBudget = 4
        var work = 2_000_000
        var value = raw
        for (rule in rules) {
            if (value.isEmpty()) break
            work -= value.length + 1
            if (work < 0 || value.length > 65536) {
                warnings += "超过正则处理上限，保留原文"
                return finishView(config, raw, user, warnings)
            }
            if (rule.extendedVisual) {
                try {
                    val out = StringBuilder()
                    var changed = false
                    for ((part, opaque) in RpStaticBeauty.parts(value, marker)) {
                        if (opaque || part.isEmpty() || ('g' !in rule.flags && changed)) {
                            out.append(part)
                            continue
                        }
                        if (jsBudget-- <= 0) {
                            warnings += "高级显示正则超出单条消息预算，已跳过：" + rule.name
                            out.append(part)
                            continue
                        }
                        val result = RpVisualRegex.transform(rule, config.profile, part, marker)
                        changed = changed || result != part
                        out.append(result)
                        require(out.length <= 65536)
                    }
                    value = out.toString()
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { warnings += "高级显示正则不兼容或超时，已跳过：" + rule.name }
            } else {
                val ext = config.extensions.copy(rules = listOf(rule))
                value = Pipeline(config.copy(extensions = ext), false, warnings, marker, false).transform(value, user, depth, editing)
            }
        }
        val text = try { RpStaticBeauty.toMarkdown(value, marker) }
        catch (_: RuntimeException) { warnings += "HTML 美化超限或结构不兼容，保留原文"; raw }
        return finishView(config, text, user, warnings)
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
            (!config.extensions.rulesEnabled || !config.extensions.visualRulesEnabled ||
                config.extensions.rules.none { it.enabled && it.choiceTemplate })) return null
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
        return finishView(config, text, user, warnings)
    }

    private fun finishView(config: RpConfig, text: String, user: Boolean, warnings: Set<String>): RpView {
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
