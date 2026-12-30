package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser

internal data class TavernPage(val title: String, val html: String, val reviewedSource: String? = null) {
    /** Raw page approval covers all HTML, script types, event attributes and JS URLs.
     * For a reviewed regex template, only inert text-node captures may vary.
     */
    fun sourceKey(): String = browserSha((reviewedSource ?: html).encodeToByteArray())
}
internal data class TavernPages(val pages: List<TavernPage>, val issues: List<String>)

internal object TavernPageReader {
    private val fence = Regex("(?ims)^ {0,3}(\u0060{3,64}|~{3,64})[ \\t]*(?:html?|svg)?[ \\t]*\\r?\\n(.*?)^ {0,3}\\1[ \\t]*\\r?$")
    private val capture = Regex("""\$(?:[0-9]{1,3}|&|<[A-Za-z0-9_]+>)|\{\{(?:match|char|user)\}\}""", RegexOption.IGNORE_CASE)

    private fun RpRule.signature() = copy(enabled = false, autoVisualSource = null)

    fun hasUnreviewedBrowserTemplates(config: RpConfig): Boolean {
        val reviewed = config.extensions.rules.mapTo(hashSetOf()) { it.signature() }
        return listOfNotNull(config.card?.source, config.preset?.source).any { source ->
            val root = source["data"] as? JsonObject ?: source
            val ext = root["extensions"] as? JsonObject
            val rules = (ext?.get("regex_scripts") ?: root["regex_scripts"]) as? JsonArray ?: return@any false
            rules.take(RpRegexLimits.MAX_SOURCE_RULES).any { rule ->
                val item = rule as? JsonObject ?: return@any false
                val template = (item["replaceString"] as? JsonPrimitive)?.content.orEmpty()
                if (item["disabled"] == JsonPrimitive(true) || !RpStaticBeauty.hasActiveMarkup(template)) return@any false
                val parsed=runCatching { RpExtensionImporter.rules(JsonArray(listOf(item)),readOnlyProjection=true)
                    .accepted.singleOrNull() }.getOrNull()
                parsed==null || parsed.signature() !in reviewed
            }
        }
    }

    private fun overlaps(range: IntRange, others: List<IntRange>) =
        others.any { it.first <= range.last && range.first <= it.last }

    /** Ignore code shown as examples; extract only complete raw HTML islands and adjacent
     * script/style siblings outside Markdown fences. Never hand the entire mixed message
     * to an executable browser page. Tracked source positions keep exact original bytes. */
    internal fun rawIslands(source: String, excluded: List<IntRange> = emptyList()): List<String> {
        val masked=RpReadableMarkup.maskMarkdownCode(source)
        val doc=Jsoup.parse(masked,"",Parser.htmlParser().setTrackPosition(true))
        require(doc.getAllElements().size<=8192) { "HTML 元素过多" }
        val roots=setOf("html","body","div","section","article","main","aside","header","footer","figure",
            "details","table","svg","script","style","button","form","input","textarea","select","canvas","template",
            "a","span","p","label","li","ul","ol","nav","progress","meter",
            "iframe","object","embed","video","audio","img","link","meta")
        val void=setOf("input","img","link","meta","embed")
        val candidates=doc.getAllElements().mapNotNull { el ->
            if(el.normalName() !in roots || !el.sourceRange().isTracked) return@mapNotNull null
            // Jsoup tracks zero-width ranges for implied html/body and omitted
            // end tags too. Only explicit source tags may delimit executable HTML.
            if(el.sourceRange().isImplicit)return@mapNotNull null
            val start=el.sourceRange().startPos()
            val end=if(el.normalName() in void)el.sourceRange().endPos() else {
                if(!el.endSourceRange().isTracked || el.endSourceRange().isImplicit)return@mapNotNull null
                el.endSourceRange().endPos()
            }
            if(start<0||end<=start||end>source.length||overlaps(start until end,excluded))null
            else start until end
        }.sortedWith(compareBy<IntRange>{it.first}.thenByDescending{it.last})
        val ranges=mutableListOf<IntRange>()
        for(range in candidates){
            val previous=ranges.lastOrNull()
            if(previous!=null&&range.first<=previous.last)continue
            if(previous!=null&&source.substring(previous.last+1,range.first).isBlank())
                ranges[ranges.lastIndex]=previous.first..range.last
            else ranges+=range
        }
        return ranges.map{source.substring(it.first,it.last+1)}.filter(RpStaticBeauty::hasActiveMarkup)
    }


    private data class FencedBlock(val range:IntRange,val html:String)
    /** Track all fenced languages, including unsupported ones, so a closing
     * delimiter of an ordinary JS/code example can never be mistaken for a
     * fresh, unlabeled interactive HTML fence. */
    private fun fencedBlocks(source:String):List<FencedBlock>{
        val opening=Regex("^ {0,3}(\u0060{3,64}|~{3,64})(.*)$")
        var marker:String?=null
        var start=0
        var bodyStart=0
        var accepted=false
        var offset=0
        val result=mutableListOf<FencedBlock>()
        for(line in source.split('\n')){
            val end=offset+line.length
            val token=opening.matchEntire(line.removeSuffix("\r"))
            val active=marker
            if(active==null&&token!=null){
                marker=token.groupValues[1]
                accepted=token.groupValues[2].trim().lowercase() in setOf("","html","htm","svg")
                start=offset;bodyStart=minOf(end+1,source.length)
            }else if(active!=null&&token!=null){
                val delim=token.groupValues[1]
                if(delim.first()==active.first()&&delim.length>=active.length&&token.groupValues[2].isBlank()){
                    if(accepted){
                        val body=source.substring(bodyStart,offset).trimEnd('\r','\n')
                        if(RpStaticBeauty.hasActiveMarkup(body))result+=FencedBlock(start until end,body)
                    }
                    marker=null
                }
            }
            offset=end+1
        }
        return result
    }

    suspend fun discover(config: RpConfig, row: TavernScriptMessage, depth: Int = 0): TavernPages {
        require(config.enabled && row.message.length <= 262144 && depth>=0) { "未开启 RP 或楼层超过 256K 字符" }
        val pages = mutableListOf<TavernPage>()
        val issues = mutableListOf<String>()
        var remaining = 524288
        fun add(title: String, html: String, reviewedSource: String? = null): Boolean {
            if(pages.size>=24||html.length>remaining||html.length>262144){
                if(issues.none{it.startsWith("互动页面容量")})issues+="互动页面容量已满；其余页面未运行，原文保留。"
                return false
            }
            remaining -= html.length
            pages += TavernPage(title, html, reviewedSource)
            return true
        }
        val matchedRanges = mutableListOf<IntRange>()
        var rawDiscoveryUnsafe = false
        fun addRawPages() {
            if (rawDiscoveryUnsafe) return
            val blocks = fencedBlocks(row.message).take(25)
            blocks.filterNot{overlaps(it.range,matchedRanges)}.forEachIndexed { i, block ->
                add("消息代码块 " + (i + 1), block.html)
            }
            try {
                rawIslands(row.message,matchedRanges+blocks.map{it.range}).forEachIndexed { i, html ->
                    add("消息 HTML " + (i + 1),html)
                }
            }catch(e:RuntimeException){issues+="HTML 页面解析失败，原文保留："+e.message.orEmpty().take(120)}
        }
        if (!config.extensions.rulesEnabled || !config.extensions.visualRulesEnabled) {
            addRawPages()
            return TavernPages(pages, issues)
        }
        // Execute the current reviewed registry in its actual order. This supports manually
        // imported visual rules, not just those still inside card/preset raw JSON. A disabled,
        // request-only, world-info or unreviewed source cannot manufacture an active page.
        val eligible=config.extensions.rules.filter{
            it.enabled&&it.display&&!it.request&&!it.worldInfo&&!it.choiceTemplate&&it.staticHtml&&
                depth in it.minDepth..it.maxDepth&&(if(row.role=="user")it.user else it.assistant)&&
                RpStaticBeauty.hasActiveMarkup(it.replacement)
        }
        val deadline=System.nanoTime()+4_000_000_000L
        for((index,rule) in eligible.withIndex()){
            if(index>=RpRegexLimits.MAX_REGISTRY_RULES||System.nanoTime()>deadline){
                rawDiscoveryUnsafe=true
                issues+="互动规则处理达到时间或注册预算；未运行 "+(eligible.size-index)+" 条（原文保留）"
                break
            }
            val title=when(rule.autoVisualSource){"card"->"角色卡";"preset"->"预设";else->"美化规则"}+" · "+rule.name
            try {
                val template=rule.replacement
                require(template.length<=262144){"互动模板过大"}
                val html=fence.matchEntire(template.trim())?.groupValues?.get(2)?:template
                val sourceDoc=Jsoup.parse(html)
                require(sourceDoc.getAllElements().size<=4096){"页面元素过多"}
                require(sourceDoc.select("plaintext,xmp,noembed,noframes").isEmpty()){"不支持可能改变 HTML 解析模式的标签"}
                // Only text nodes get substituted; JS, attributes, SVG and raw-text elements
                // are never populated from model text. Template code is exactly reviewed.
                val literalRegions=setOf("script","style","textarea","noscript","xmp","plaintext","noembed","noframes","template","svg","math","foreignobject")
                fun inertText(el: Element)=el.normalName() !in literalRegions&&el.parents().none{it.normalName() in literalRegions}
                val nodes=sourceDoc.getAllElements().filter(::inertText).flatMap{it.textNodes()}
                val tokens=nodes.asSequence().flatMap{capture.findAll(it.wholeText).map{m->m.value}}.distinct().take(33).toList()
                require(tokens.size<=32){"捕获种类过多"}
                val values=RpVisualRegex.pageMatches(rule,config.profile,row.message)
                for(match in values){
                    if(overlaps(match.range,matchedRanges)){
                        if(issues.none{it=="$title · 匹配与前一互动规则重叠，保留已登记页面"})issues+="$title · 匹配与前一互动规则重叠，保留已登记页面"
                        continue
                    }
                    matchedRanges+=match.range
                    val doc=sourceDoc.clone()
                    doc.outputSettings().prettyPrint(false)
                    var budget=262144
                    var suspicious=false
                    fun roleMacro(value: String)=value.replace(Regex("\\{\\{(char|user)\\}\\}",RegexOption.IGNORE_CASE)){
                        if(it.groupValues[1].equals("char",true))config.profile.character.take(256)
                        else config.profile.user.take(256)
                    }
                    fun resolve(token: String): String {
                        val content=when{
                            token.equals("{{char}}",true)->config.profile.character.take(256)
                            token.equals("{{user}}",true)->config.profile.user.take(256)
                            token.equals("{{match}}",true)||token=="$&"->match.groups.firstOrNull().orEmpty()
                            token.startsWith("$<")->match.named[token.substring(2,token.length-1)].orEmpty()
                            else->token.drop(1).toIntOrNull()?.let{match.groups.getOrNull(it)}.orEmpty()
                        }
                        val result=if(token.equals("{{char}}",true)||token.equals("{{user}}",true))content else
                            rule.trimStrings.fold(content){current,trim->roleMacro(trim).let{if(it.isEmpty())current else current.replace(it,"")}}
                        budget-=result.length
                        require(budget>=0){"捕获展开过大"}
                        // A Vue/other template engine may interpret its own delimiters in a
                        // text node. Such data does not inherit source-only approval: show a
                        // new, exact rendered source review before allowing execution.
                        if(listOf("{{","<%","$"+"{","[[", "<#").any{it in result})suspicious=true
                        return result
                    }
                    doc.getAllElements().filter(::inertText).forEach{el->
                        el.textNodes().forEach{node->node.text(capture.replace(node.wholeText){resolve(it.value)})}
                    }
                    val reviewed=if(suspicious)null else rule.expression+"\u0000"+rule.flags+"\u0000"+template
                    if(!add(title,doc.outerHtml(),reviewed))break
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                rawDiscoveryUnsafe=true
                issues+="$title · "+e.message.orEmpty().take(140)
            }
        }
        addRawPages()
        return TavernPages(pages,issues.distinct())
    }

    /** Historical floors get only the selected prefix, never later dialogue, another
     * branch or hidden tool/reasoning parts. Depth is relative to the current selected
     * history so the same display regex depth conditions apply as in the chat list. */
    internal data class Floor(val row: TavernScriptMessage, val history: List<UIMessage>, val depth: Int)
    fun floor(config: RpConfig, history: List<UIMessage>, source: String): Floor? {
        val selected=config.tavernHistory(history)
        val index=selected.messages.indexOfLast{it.id==source}
        if(index<0)return null
        val end=selected.sourceIndices[index]
        return Floor(selected.messages[index],history.take(end+1),selected.messages.lastIndex-index)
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
    fun browserData(config: RpConfig, history: List<UIMessage>, allowBook: Boolean,
        interactive: Boolean = false, conversationId: String? = null): JsonObject {
        require(config.enabled)
        val selected = config.tavernHistory(history)
        val row = selected.messages.last()
        val state = config.tavernState(history)
        val replay = RpMvu.replay(config, history)
        val native = replay.dataAtFloor(selected.sourceIndices.last())
        return buildJsonObject {
            if (interactive && row.role == "assistant" && row.id == history.lastOrNull()?.id?.toString() &&
                !conversationId.isNullOrBlank()) {
                try {
                    TavernPresetBridge.pageSnapshot(config, conversationId)?.let { put("preset", it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    put("presetError", e.message?.take(180) ?: "当前预设无法载入")
                }
            }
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
