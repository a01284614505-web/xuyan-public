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
    // A grant belongs to a particular conversation ID. Copying presets or starting
    // a fork cannot silently grant tools in the new conversation.
    val askUserConversation: String? = null,
    val presetSampling: Boolean = false,
    val bindings: Map<String, String> = emptyMap(),
    // Conversation-owned script registry. No import grants execution permission.
    val tavernScripts: List<RpTavernScript> = emptyList(),
    // Read/write preset authority for explicitly approved interactive tail pages in this conversation.
    val tavernPagePresetConversation: String? = null,
    val tavernRuntimeState: TavernRuntimeState = TavernRuntimeState(),
    val tavernCheckpoints: List<TavernCheckpoint> = emptyList(),
    val mvu: RpMvuOptions = RpMvuOptions(),
    val presetMacroCheckpoints: List<RpPresetMacroCheckpoint> = emptyList(),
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
    // Only auto-staged display rules have a source slot. Manual/reviewed rules stay independent.
    val autoVisualSource: String? = null,
    // Large/JS-bearing HTML source is reviewed, but never evaluated by regex display/request paths.
    val browserOnly: Boolean = false,
)

data class RpImport<T>(val accepted: List<T>, val issues: List<String>)
data class RpView(val text: String, val status: String?, val warnings: List<String>)

/**
 * Source import and per-conversation registry are different limits. A card and a preset
 * may each carry a full source registry; activating display rules does not grant their
 * request/interactive counterparts. The separate regex work, output and JS budgets
 * remain unchanged.
 */
internal object RpRegexLimits {
    const val MAX_SOURCE_RULES = 64
    const val MAX_REGISTRY_RULES = 2 * MAX_SOURCE_RULES
    const val MAX_DISPLAY_RULES = MAX_REGISTRY_RULES
    const val MAX_REQUEST_RULES = 64

    fun canAppend(current: List<RpRule>, incoming: List<RpRule>): Boolean =
        current.size.toLong() + incoming.size <= MAX_REGISTRY_RULES &&
            current.count { it.request } + incoming.count { it.request } <= MAX_REQUEST_RULES
}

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
    require(expression.length in 1..2048 && replacement.length <=
        (if (browserOnly && display && !request && staticHtml) 262144 else if (display && !request) 32768 else 1024)) {
        "表达式或替换文本过长"
    }
    require(!staticHtml || display && !request) { "HTML 美化只能应用于显示" }
    require(browserOnly || Regex("\\$[0-9&$<]|\\{\\{").findAll(replacement).take(129).count() <= 128) { "替换捕获次数超限" }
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
    private fun <T> parse(items: JsonArray, maxItems: Int = 64, read: (JsonObject) -> T): RpImport<T> {
        require(items.size <= maxItems) { "单次最多导入 $maxItems 项" }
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

    fun rules(items: JsonArray, readOnlyProjection: Boolean = false): RpImport<RpRule> = parse(items, RpRegexLimits.MAX_SOURCE_RULES) { item ->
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
        require(raw.length <= 2058 && replace.length <= 262144) { "规则过长" }
        val choice = raw.contains("<small>", true) && raw.contains("tips") &&
            (1..4).all { raw.contains(it.toString() + "️⃣") } &&
            (replace.contains("/trigger") || replace.contains("/setinput ")) && replace.contains("option-btn")
        val speaker = if (choice) Regex("/sendas +name=([^\\s|$]{1,64}) +compact=true").find(replace)?.groupValues?.get(1).orEmpty() else ""
        val prompt = item.flag("promptOnly")
        // In the upstream format, neither flag means a general regex. An explicitly
        // selected card/preset can project that rule for display only, never for requests.
        val visual = item.flag("markdownOnly") || (readOnlyProjection && !prompt)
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
        val staticHtml = !choice && (RpStaticBeauty.isTemplate(replace) ||
            readOnlyProjection && visual && !prompt && RpStaticBeauty.hasActiveMarkup(replace))
        require(choice || !RpStaticBeauty.hasActiveMarkup(replace) ||
            (readOnlyProjection && staticHtml && visual && !prompt)) { "主动脚本、页面导航或互动模板未执行" }
        require(!staticHtml || visual && !prompt) { "HTML 美化只接受仅显示规则，不会送给模型" }
        val expression = if (slash == null) raw else raw.substring(1, slash)
        val flags = if (slash == null) "" else raw.substring(slash + 1)
        val lookaround = listOf("(?=", "(?!", "(?<=", "(?<!").any { it in expression }
        val backref = Regex("\\\\(?:[1-9]|k<)").containsMatchIn(expression)
        val extended = prompt && !visual && lookaround
        val extendedVisual = visual && !prompt && (lookaround || backref || flags.any { it in "uy" })
        require(expression.length in 1..2048 && flags.length <= 6 && flags.toSet().size == flags.length &&
            flags.all { it in if (extendedVisual) "gimsuy" else "gims" }) { "表达式或标志不支持" }
        val extraVisual = visual && !prompt
        // Browser-only templates retain literal JS/Vue syntax and all handlers.
        // Match the regex with an inert capture probe; never substitute script/attribute text.
        val browserOnly = readOnlyProjection && staticHtml && extraVisual && RpStaticBeauty.hasActiveMarkup(replace) &&
            (!RpStaticBeauty.isTemplate(replace) || replace.length > 32768 || anyMacro.findAll(replace).any { !roleMacro.matches(it.value) && !it.value.equals("{{match}}", true) } ||
                Regex("\\$(?![0-9&$]|<[a-zA-Z0-9_]+>)").containsMatchIn(replace))
        require(browserOnly || replace.length <= 32768) { "替换过长" }
        val replacement = if (extraVisual && !browserOnly) replace.replace(Regex("\\{\\{match\\}\\}", RegexOption.IGNORE_CASE)) { "\$0" } else replace
        require(choice || browserOnly || (if (extraVisual) {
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
            staticHtml = staticHtml, trimStrings = trims, escapedFindMacros = escapedMacros, extendedVisual = extendedVisual, browserOnly = browserOnly,
        ).also {
            if (!extended && !extendedVisual && !choice) it.compile()
            if (extended || extendedVisual) require(replace.length <= if (browserOnly) 262144 else if (visual && !prompt) 32768 else 1024) { "替换过长" }
        }
    }

    fun fromSource(source: JsonObject, readOnlyProjection: Boolean = false): RpImport<RpRule> {
        val root = source["data"] as? JsonObject ?: source
        val ext = root["extensions"] as? JsonObject
        val items = ext?.get("regex_scripts") ?: root["regex_scripts"] ?: return RpImport(emptyList(), emptyList())
        return rules(items as? JsonArray ?: error("regex_scripts 应为数组"), readOnlyProjection)
    }
}

/** Explicit full replacement from the import review, including approved request rules. */
internal fun RpExtensions.replaceReviewedRules(result: RpImport<RpRule>): RpExtensions {
    require(result.accepted.isNotEmpty())
    return copy(rules = result.accepted, rulesEnabled = true, visualRulesEnabled = true,
        ruleImportIssues = result.issues.take(64),
        choicesEnabled = result.accepted.any { it.enabled && it.choiceTemplate })
}

/** Stage bounded, display-only rules using the same engine as the normal chat renderer.
 * No request/world-info/action rules are granted, including for advanced regex patterns.
 */
internal fun RpExtensions.withPresetCards(source: JsonObject, sourceSlot: String = "preset"): RpExtensions {
    val parsed = try {
        RpExtensionImporter.fromSource(source, readOnlyProjection = true)
    } catch (error: RuntimeException) {
        RpImport<RpRule>(emptyList(), listOf(error.message ?: "美化规则解析失败"))
    }
    val candidates = parsed.accepted.filter {
        it.display && !it.request && !it.choiceTemplate && !it.extendedRequest && !it.worldInfo
    }
    return replaceVisualSlot(sourceSlot, candidates, parsed.issues, parsed.accepted.size > candidates.size)
}

// Keep the existing serialized single-slot values readable. A shared rule executes just once.
private const val SHARED_VISUAL = "card+preset"

internal fun RpRule.belongsTo(slot: String) = autoVisualSource == slot || autoVisualSource == SHARED_VISUAL

internal fun RpExtensions.replaceVisualSlot(
    sourceSlot: String,
    candidates: List<RpRule>,
    issues: List<String> = emptyList(),
    skipped: Boolean = false,
): RpExtensions {
    fun RpRule.signature() = copy(enabled = false, autoVisualSource = null)
    val other = if (sourceSlot == "card") "preset" else "card"
    val previous = rules.filter { it.belongsTo(sourceSlot) }.associateBy { it.signature() }
    val incoming = candidates.mapTo(mutableSetOf()) { it.signature() }
    val retained = rules.mapNotNull { rule ->
        when {
            rule.autoVisualSource == sourceSlot -> null
            rule.belongsTo(other) -> rule.copy(autoVisualSource = if (rule.signature() in incoming) SHARED_VISUAL else other)
            else -> rule
        }
    }
    val first = rules.indexOfFirst { it.autoVisualSource == sourceSlot }
    val insertion = if (first < 0) retained.size else first
    val seen = retained.mapTo(mutableSetOf()) { it.signature() }
    val duplicate = mutableListOf<RpRule>()
    val added = candidates.mapNotNull { rule ->
        if (!seen.add(rule.signature())) {
            duplicate += rule
            null
        } else (previous[rule.signature()] ?: rule).copy(autoVisualSource = sourceSlot)
    }
    val capacity = (RpRegexLimits.MAX_REGISTRY_RULES - retained.size).coerceAtLeast(0)
    val accepted = added.take(capacity)
    val overflow = added.drop(capacity)
    val prefix = "[$sourceSlot] "
    fun RpRule.label() = name.ifBlank { expression.take(80) }
    val currentIssues = buildList {
        if (overflow.isNotEmpty()) {
            add("规则总数预算为 ${RpRegexLimits.MAX_REGISTRY_RULES}，${overflow.size} 条未加入；原始源数据仍保留")
            overflow.forEach { add("未加入：${it.label()}") }
        }
        if (duplicate.isNotEmpty()) {
            add("${duplicate.size} 条相同规则已登记，未重复执行；原始源数据仍保留")
            duplicate.forEach { add("重复规则：${it.label()}") }
        }
        if (skipped) add("仅补入显示美化与待确认的浏览器模板；请求规则需从当前角色卡或预设单独审查。")
        if (accepted.any { RpStaticBeauty.hasActiveMarkup(it.replacement) })
            add("含脚本/活动控件的模板只保存已审核源；仅在楼层另行确认后才可启动隔离浏览器。")
        addAll(issues)
    }.map { prefix + it }
    val otherIssues = ruleImportIssues.filterNot { it.startsWith(prefix) || it.startsWith("规则总数上限为 64，") }
    return copy(
        rules = retained.take(insertion) + accepted + retained.drop(insertion),
        rulesEnabled = rulesEnabled || (rules.isEmpty() && visualRulesEnabled && accepted.any { it.enabled }),
        ruleImportIssues = (currentIssues + otherIssues).distinct().take(RpRegexLimits.MAX_REGISTRY_RULES * 2),
    )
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

    private class Pipeline(config: RpConfig, private val request: Boolean, val warnings: MutableSet<String>,
        private val htmlMarker: String = java.util.UUID.randomUUID().toString(), private val finalizeHtml: Boolean = true) {
        private val profile = config.profile
        private val rules = config.extensions.rules.filter {
            config.extensions.rulesEnabled && it.enabled && !it.browserOnly && !it.choiceTemplate && !it.extendedRequest && !it.extendedVisual &&
                (if (request) it.request && !it.staticHtml else it.display && config.extensions.visualRulesEnabled)
        }.let {
            val limit = if (request) RpRegexLimits.MAX_REQUEST_RULES else RpRegexLimits.MAX_DISPLAY_RULES
            // A reviewed request filter must not disappear merely because the registry grew.
            require(!request || it.size <= limit) { "请求正则超过 $limit 条，未发送，请减少启用规则" }
            if (it.size > limit) warnings += "仅运行前 $limit 条显示正则，其余 ${it.size - limit} 条未运行"
            it.take(limit)
        }.mapNotNull {
            try {
                it to it.compile(profile)
            } catch (error: RuntimeException) {
                if (request) throw IllegalStateException("请求正则「${it.name}」无效，未发送；请在 RP 美化扩展中检查或关闭该规则", error)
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
                    if (request) throw IllegalStateException("请求正则「${rule.name}」超过单段 65536 字符或整次请求处理预算，未发送；请调整启用规则或上下文")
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
                } catch (error: RuntimeException) {
                    if (request) throw IllegalStateException("请求正则「${rule.name}」替换失败或超过匹配/输出预算，未发送；请检查该规则", error)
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
        if (config.extensions.interactiveHtml && depth == 0 && config.extensions.rules.any { it.enabled && it.browserOnly }) {
            // Only the displayed selected floor receives an inert marker.
            // The browser reader separately matches the original raw floor and reviewed source.
            val presentation = config.extensions.rules.map {
                if (it.browserOnly) it.copy(browserOnly = false, staticHtml = false, replacement = "〔本楼层互动页面〕")
                else it
            }
            return viewCompatible(config.copy(extensions = config.extensions.copy(rules = presentation)), raw, user, complete, depth, editing)
        }
        val eligible = config.extensions.rules.filter {
            it.enabled && it.display && !it.browserOnly && !it.choiceTemplate && !it.extendedRequest &&
                depth in it.minDepth..it.maxDepth && (!editing || it.runOnEdit) && (if (user) it.user else it.assistant)
        }
        val rules = eligible.take(RpRegexLimits.MAX_DISPLAY_RULES)
        if (rules.none { it.extendedVisual }) return view(config, raw, user, complete, depth, editing)
        val warnings = linkedSetOf<String>()
        if (eligible.size > rules.size) warnings += "仅运行前 ${rules.size} 条显示正则，其余 ${eligible.size - rules.size} 条未运行"
        val marker = java.util.UUID.randomUUID().toString()
        // At most eight bounded JS evaluations per displayed part. The linear
        // engine is still used for ordinary expressions, preserving import order.
        var jsBudget = 8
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

    data class Choices(val text: String, val heading: String, val options: List<String>, val tips: String, val native: Boolean = false)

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
        if (!RpNativeStory.safe(options)) return null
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
        val tail = text.trimEnd()
        val tag = listOf("status", "statusbar", "stat_data").firstOrNull { tail.endsWith("</$it>", true) }
            ?: return RpView(text, null, warnings.toList())
        val start = tail.lastIndexOf("<$tag>", ignoreCase = true)
        val end = tail.length - tag.length - 3
        val body = start + tag.length + 2
        if (start < 0 || end - body !in 1..4096) return RpView(text, null, warnings.toList())
        val status = tail.substring(body, end).trim()
        // A title is ordinary display content, not a persisted variable or executable tag.
        // Leave unknown markup intact for imported presentation rules / native rendering.
        val normalized = Regex("(?is)<title(?:\\s[^>]*)?>(.*?)</title\\s*>")
            .replace(status) { it.groupValues[1] + "\n" }.trim()
        if ('<' in normalized || '>' in normalized || StoryFields.static(normalized).isEmpty())
            return RpView(text, null, warnings.toList())
        return RpView(text.take(start).trimEnd(), normalized, warnings.toList())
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
