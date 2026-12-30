package me.rerere.rikkahub.data.rp

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

internal data class TavernPage(val title: String, val html: String, val reviewedSource: String? = null) {
    /** Raw page approval covers all HTML, script types, event attributes and JS URLs.
     * For a reviewed regex template, only inert text-node captures may vary.
     */
    fun sourceKey(): String = browserSha((reviewedSource ?: html).encodeToByteArray())
}
internal data class TavernPages(val pages: List<TavernPage>, val issues: List<String>)

internal object TavernPageReader {
    private val fence = Regex("(?ims)^ {0,3}(\u0060{3,64}|~{3,64})[ \\t]*(?:html)?[ \\t]*\\r?\\n(.*?)^ {0,3}\\1[ \\t]*\\r?$")
    private val capture = Regex("""\$(?:[0-9]{1,3}|&|<[A-Za-z0-9_]+>)|\{\{(?:match|char|user)}}""", RegexOption.IGNORE_CASE)

    fun hasUnreviewedBrowserTemplates(config: RpConfig): Boolean {
        if (config.extensions.rules.any { it.enabled && it.display && RpStaticBeauty.hasActiveMarkup(it.replacement) }) return false
        return listOfNotNull(config.card?.source, config.preset?.source).any { source ->
            val root = source["data"] as? JsonObject ?: source
            val ext = root["extensions"] as? JsonObject
            val rules = (ext?.get("regex_scripts") ?: root["regex_scripts"]) as? JsonArray ?: return@any false
            rules.take(64).any { rule ->
                val item = rule as? JsonObject ?: return@any false
                val template = (item["replaceString"] as? JsonPrimitive)?.content.orEmpty()
                item["disabled"] != JsonPrimitive(true) && RpStaticBeauty.hasActiveMarkup(template)
            }
        }
    }

    suspend fun discover(config: RpConfig, row: TavernScriptMessage): TavernPages {
        require(config.enabled && row.message.length <= 262144) { "未开启 RP 或楼层超过 256K 字符" }
        val pages = mutableListOf<TavernPage>()
        val issues = mutableListOf<String>()
        var remaining = 524288
        fun add(title: String, html: String, reviewedSource: String? = null) {
            require(pages.size < 24 && html.length <= remaining) { "互动页面超过 24 个或总计 512K 字符" }
            remaining -= html.length
            pages += TavernPage(title, html, reviewedSource)
        }
        val matchedRanges = mutableListOf<IntRange>()
        var rawDiscoveryUnsafe = false
        fun addRawPages() {
            if (rawDiscoveryUnsafe) return
            val blocks = fence.findAll(row.message)
                .filter { RpStaticBeauty.hasActiveMarkup(it.groupValues[2]) }.take(25).toList()
            // A separate raw fenced block is eligible if no reviewed rule consumed any
            // of it. Never construct a browser page from fragments surrounding a capture.
            blocks.filter { block ->
                matchedRanges.none { range -> range.first <= block.range.last && block.range.first <= range.last }
            }.forEachIndexed { i, block -> add("消息代码块 " + (i + 1), block.groupValues[2]) }
            if (blocks.isEmpty() && matchedRanges.isEmpty() && RpStaticBeauty.hasActiveMarkup(row.message))
                add("消息 HTML", row.message)
        }
        if (!config.extensions.rulesEnabled || !config.extensions.visualRulesEnabled) {
            addRawPages()
            return TavernPages(pages, issues)
        }
        var inspected = 0
        for ((origin, source) in listOf("角色卡" to config.card?.source, "预设" to config.preset?.source)) {
            if (source == null) continue
            val root = source["data"] as? JsonObject ?: source
            val ext = root["extensions"] as? JsonObject
            val rules = (ext?.get("regex_scripts") ?: root["regex_scripts"]) as? JsonArray ?: continue
            for (entry in rules) {
                val raw = entry as? JsonObject ?: continue
                val template = (raw["replaceString"] as? JsonPrimitive)?.content ?: continue
                if (!RpStaticBeauty.hasActiveMarkup(template) || raw["disabled"] == JsonPrimitive(true)) continue
                if (++inspected > 12) {
                    // Uninspected rules may own raw markup. Retain the pages already found.
                    return TavernPages(pages, issues + "只检查前 12 条互动规则")
                }
                try {
                    require(template.length <= 262144) { "互动模板过大" }
                    // Run only the matcher. Substitute captured data in parsed text nodes.
                    val nonce = UUID.randomUUID().toString()
                    val html = fence.matchEntire(template.trim())?.groupValues?.get(2) ?: template
                    val sourceDoc = Jsoup.parse(html)
                    // Only substitute text nodes. Vue interpolation and JS expressions
                    // in script/data/attributes are not regex captures and remain literal.
                    val literalRegions = setOf("script","style","textarea","noscript","xmp","plaintext","noembed","noframes","template","svg","math","foreignobject")
                    fun inertText(el: Element) = el.normalName() !in literalRegions && el.parents().none { it.normalName() in literalRegions }
                    val textNodes = sourceDoc.getAllElements().filter(::inertText).flatMap { it.textNodes() }
                    val tokens = textNodes.asSequence().flatMap { capture.findAll(it.wholeText).map { match -> match.value } }
                        .distinct().take(33).toList()
                    require(tokens.size <= 32) { "捕获种类过多" }
                    val placeholder = "<div>" + tokens.joinToString(nonce).ifEmpty { "matched" } + "</div>"
                    val inert = JsonObject(raw + ("replaceString" to JsonPrimitive(placeholder)))
                    val parsed = RpExtensionImporter.rules(JsonArray(listOf(inert)), readOnlyProjection = true)
                    val rule = parsed.accepted.singleOrNull() ?: error(parsed.issues.firstOrNull() ?: "不支持的规则")
                    if (!rule.enabled || 0 !in rule.minDepth..rule.maxDepth || !(if (row.role == "user") rule.user else rule.assistant)) continue
                    // Retained source is not an execution grant. Respect the currently reviewed rule enablement.
                    val reviewed = RpExtensionImporter.rules(JsonArray(listOf(raw)), readOnlyProjection = true).accepted.singleOrNull() ?: continue
                    if (config.extensions.rules.none { it.enabled && it.copy(enabled = false, autoVisualSource = null) ==
                            reviewed.copy(enabled = false, autoVisualSource = null) }) continue
                    require(rule.staticHtml && !rule.request)
                    val output = RpVisualRegex.transform(rule.copy(extendedVisual = true), config.profile, row.message, nonce) {
                        matchedRanges += it
                    }
                    for ((part, matched) in RpStaticBeauty.parts(output, nonce)) {
                        if (!matched) continue
                        val values = Jsoup.parseBodyFragment(part).selectFirst("div")!!.wholeText().split(nonce)
                        require(values.size == tokens.size.coerceAtLeast(1))
                        val doc = sourceDoc.clone()
                        doc.outputSettings().prettyPrint(false)
                        require(doc.getAllElements().size <= 4096) { "页面元素过多" }
                        // Native form controls are allowed. No capture is interpolated in RCDATA/raw-text
                        // elements, attributes or code; their static bytes were already reviewed.
                        require(doc.select("plaintext,xmp,noembed,noframes").isEmpty()) {
                            "不支持可能改变 HTML 解析模式的标签"
                        }
                        var budget = 262144
                        doc.getAllElements().forEach { el ->
                            if (!inertText(el)) return@forEach
                            el.textNodes().forEach { node ->
                                node.text(capture.replace(node.wholeText) {
                                    val value = values[tokens.indexOf(it.value)]
                                    budget -= value.length
                                    require(budget >= 0) { "捕获展开过大" }
                                    value
                                })
                            }
                        }
                        add("$origin · " + rule.name, doc.outerHtml(), rule.expression + "\u0000" + rule.flags + "\u0000" + template)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    rawDiscoveryUnsafe = true
                    issues += "$origin #$inspected · " + e.message.orEmpty().take(140)
                }
            }
        }
        // When a reviewed display template owns a message, never rediscover its raw captures as executable pages.
        addRawPages()
        return TavernPages(pages, issues)
    }

    fun input(page: TavernPage, config: RpConfig, history: List<UIMessage>, allowBook: Boolean): JsonObject {
        require(config.enabled && page.html.length <= 262144)
        val doc = Jsoup.parse(page.html)
        require(doc.getAllElements().size <= 2048) { "页面元素过多" }
        require(doc.select("iframe,object,embed,canvas,form,textarea,select,input,script[src],link,base").isEmpty()) {
            "不支持外部依赖、嵌入页面、画布或表单"
        }
        val scripts = doc.select("script").map {
            require(it.attr("type").lowercase() in setOf("", "text/javascript", "application/javascript", "module")) { "不支持模块或数据脚本" }
            val code = it.data()
            require(!Regex("""(?m)^\s*(?:import|export)\s+|\bimport\s*\(""").containsMatchIn(code)) { "External/module imports are not available in a local isolated page" }
            code
        }
        val styles = doc.select("style").joinToString("\n") { it.data() }
        doc.select("script,style").remove()
        fun tree(el: Element, depth: Int): JsonObject = buildJsonObject {
            require(depth <= 48) { "页面嵌套过深" }
            put("tag", el.normalName())
            put("attrs", buildJsonObject {
                for (attr in el.attributes()) {
                    require(!attr.key.startsWith("on") || attr.key == "onclick") { "不支持的页面事件 " + attr.key }
                    put(attr.key, attr.value)
                }
            })
            put("children", buildJsonArray {
                for (child in el.childNodes()) when (child) {
                    is TextNode -> add(JsonPrimitive(child.wholeText))
                    is Element -> add(tree(child, depth + 1))
                }
            })
        }
        return JsonObject(browserData(config, history, allowBook) + buildJsonObject {
            put("tree", tree(doc.body(), 0))
            put("styles", styles)
            put("source", scripts.joinToString("\n;\n"))
        })
    }

    /** Same selected visible history and scoped native state for either engine.
     * Browser rendering never passes through the miniDOM restrictions.
     */
    fun browserData(config: RpConfig, history: List<UIMessage>, allowBook: Boolean): JsonObject {
        require(config.enabled)
        val selected = config.tavernHistory(history)
        val row = selected.messages.last()
        val state = config.tavernState(history)
        val replay = RpMvu.replay(config, history)
        val native = replay.dataAtFloor(selected.sourceIndices.last())
        return buildJsonObject {
            put("index", selected.messages.lastIndex)
            put("role", row.role)
            put("message", row.message)
            put("name", row.name)
            put("warnings", JsonArray(replay.warnings.take(8).map { JsonPrimitive(it.take(180)) }))
            put("chat", state.variables["chat"] ?: JsonObject(emptyMap()))
            put("data", JsonObject(state.variables["message:" + row.id].orEmpty() + native.orEmpty()))
            put("messageVariables", state.variables["message:" + row.id] ?: JsonObject(emptyMap()))
            // Bounded selected visible history. Native read access never includes tools,
            // hidden reasoning, other candidates or another conversation.
            var textBudget = 131072
            var dataBudget = 196608
            val pageRows = mutableListOf<JsonObject>()
            for (i in selected.messages.indices.reversed().take(64)) {
                val item = selected.messages[i]
                val cost = item.message.encodeToByteArray().size + item.name.encodeToByteArray().size + 256
                if (cost > textBudget) break
                textBudget -= cost
                val vars = state.variables["message:" + item.id] ?: JsonObject(emptyMap())
                val floor = replay.dataAtFloor(selected.sourceIndices[i])
                // Current native data is already separately included, do not duplicate it here.
                val merged = if (i == selected.messages.lastIndex) vars else JsonObject(vars + floor.orEmpty())
                val size = merged.toString().encodeToByteArray().size
                if (size > dataBudget) break
                dataBudget -= size
                pageRows += buildJsonObject {
                    put("index", i); put("role", item.role); put("name", item.name); put("message", item.message)
                    put("data", merged)
                    if (i != selected.messages.lastIndex && floor != null) put("native", floor)
                }
            }
            put("rows", JsonArray(pageRows.asReversed()))
            if (native != null) put("native", native)
            if (allowBook) put("books", buildJsonObject {
                config.world?.takeIf { it.enabled }?.let { world ->
                    require(world.rows.size <= 1024) { "世界书超过 1024 条，请关闭读取权限" }
                    var budget = 262144
                    put("current", buildJsonArray {
                        world.rows.forEachIndexed { index, entry ->
                            budget -= entry.text.length + entry.name.length + entry.keys.sumOf { it.length } + entry.keys.size
                            require(budget >= 0) { "世界书超过 256K 字符，请关闭读取权限" }
                            add(buildJsonObject {
                                put("uid", index)
                                put("name", entry.name)
                                put("enabled", entry.enabled)
                                put("content", entry.text)
                                put("probability", entry.probability)
                                put("strategy", buildJsonObject {
                                    put("type", if (entry.constant) "constant" else "selective")
                                    put("keys", JsonArray(entry.keys.map { JsonPrimitive(it) }))
                                })
                            })
                        }
                    })
                }
            })
        }
    }
}
