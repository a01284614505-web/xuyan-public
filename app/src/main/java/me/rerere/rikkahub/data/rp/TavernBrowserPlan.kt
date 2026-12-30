package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.Base64

internal data class TavernBrowserResource(val mime: String, val bytes: ByteArray)
internal data class TavernBrowserPlan(
    val html: String,
    val resources: Map<String, TavernBrowserResource>,
    val included: List<TavernBrowserAsset>,
    val warnings: List<String>,
    val hash: String,
) {
    /** Data-only snapshot is not interpolated as executable script. */
    fun frame(data: JsonObject, session: String, interactive: Boolean, bootstrap: String): Map<String, TavernBrowserResource> {
        val scoped = if (interactive) data else data - "preset" - "presetError"
        val envelope = scoped + mapOf("session" to JsonPrimitive(session), "interactive" to JsonPrimitive(interactive))
        var payload = JsonObject(envelope).toString().encodeToByteArray()
        if (payload.size > 1_700_000 && "preset" in envelope) {
            payload = JsonObject(envelope - "preset" + ("presetError" to JsonPrimitive("页面含预设数据超过 1.7 MB")))
                .toString().encodeToByteArray()
        }
        require(payload.size <= 1_700_000)
        val encoded = Base64.getEncoder().encodeToString(payload)
        val doc = Jsoup.parse(html)
        doc.outputSettings(Document.OutputSettings().prettyPrint(false))
        doc.head().prepend("""<script type="application/json" id="xuyan-browser-data">$encoded</script><script src="./bootstrap.js"></script>""")
        val result = resources + mapOf(
            "frame.html" to TavernBrowserResource("text/html", doc.outerHtml().encodeToByteArray()),
            "bootstrap.js" to TavernBrowserResource("text/javascript", bootstrap.encodeToByteArray()),
        )
        require(result.values.sumOf { it.bytes.size.toLong() } <= 17_000_000)
        return result
    }
}

/** Resolve exact approved aliases to in-memory local resources, not to an HTTP client. */
internal object TavernBrowserPlanner {
    private val importText = Regex("""(?m)(?:\bfrom\s*|\bimport\s*\(\s*|\bimport\s+)['"]([^'"\r\n]{1,512})['"]""")
    private val relativeAsset = Regex("""\./[A-Za-z0-9._@/-]+""")
    private fun extension(kind: TavernAssetKind) = when(kind) {
        TavernAssetKind.CLASSIC -> "js"; TavernAssetKind.MODULE -> "mjs"; TavernAssetKind.CSS -> "css"
    }
    private fun mime(kind: TavernAssetKind) = if (kind == TavernAssetKind.CSS) "text/css" else "text/javascript"

    fun prepare(page: TavernPage, builtins: List<TavernBrowserAsset>, imported: List<TavernBrowserAsset>,
                common: Boolean, extraAliases: Set<String>, zod: String? = null): TavernBrowserPlan {
        require(page.html.length <= 262144)
        val warnings = linkedSetOf<String>()
        val doc = Jsoup.parse(page.html)
        doc.outputSettings(Document.OutputSettings().prettyPrint(false))
        require(doc.getAllElements().size <= 4096) { "页面元素过多" }
        // No content from the original page can establish an alternate base, refresh
        // or replace the native CSP. iframe/embed/object are deliberately not supported.
        for (selector in listOf("meta[http-equiv]", "base", "iframe", "object", "embed")) {
            val removed = doc.select(selector)
            if (removed.isNotEmpty()) warnings += "已隔离 $selector"
            removed.remove()
        }
        doc.select("#xuyan-browser-data").remove()
        // WebView otherwise defaults to a desktop-width layout viewport for pages without
        // a meta viewport. Scope these low-specificity defaults to the opaque iframe; the
        // author's own styles and responsive breakpoints still win.
        doc.select("meta[name=viewport]").remove()
        doc.head().prepend("""<meta name="viewport" content="width=device-width,initial-scale=1">
<style id="xuyan-mobile-defaults">
html{max-width:100%;overflow-x:auto}
body{margin:0;overflow-wrap:anywhere;box-sizing:border-box}
img,svg,video,canvas{max-width:100%;height:auto}
input,select,textarea{max-width:100%;box-sizing:border-box}
</style>""")
        val zodAssets = if (zod.isNullOrBlank()) emptyList() else listOf(
            TavernBrowserAsset(listOf("zod-global"), "Zod 4.1.11 本地 CJS", "MIT", TavernAssetKind.CLASSIC, zod, builtin = true),
            TavernBrowserAsset(listOf("zod","zod/v4","zod@4.1.11",
                "https://cdn.jsdelivr.net/npm/zod@4.1.11/+esm"),
                "Zod 4.1.11 ESM 入口", "MIT", TavernAssetKind.MODULE,
                """const z=globalThis.z;const {object,string,number,boolean,array,record,union,literal,enum:enumType,tuple,nullable,optional,coerce,any,unknown}=z;
export {z,object,string,number,boolean,array,record,union,literal,enumType as enum,tuple,nullable,optional,coerce,any,unknown};export default z;""",
                builtin = true),
        )
        val requested = linkedSetOf<String>()
        doc.select("script[src]").forEach { requested += it.attr("src") }
        doc.select("link[rel=stylesheet][href]").forEach { requested += it.attr("href") }
        val mapEntries = linkedMapOf<String,String>()
        doc.select("script[type=importmap]").forEach { script ->
            val map = runCatching { Json.parseToJsonElement(script.data()) as? JsonObject }.getOrNull()
            if (map == null) warnings += "不支持的 import map"
            else {
                if (map["scopes"] != null) warnings += "import map scopes 尚不支持"
                (map["imports"] as? JsonObject)?.forEach { (specifier,target) ->
                    val alias = (target as? JsonPrimitive)?.takeIf { it.isString }?.content
                    if (alias != null && TavernBrowserAssets.validAlias(specifier)) {
                        mapEntries[specifier] = alias; requested += alias
                    } else warnings += "不支持的 import map 项"
                }
            }
            script.remove()
        }
        doc.select("script").forEach { script -> importText.findAll(script.data()).forEach { requested += it.groupValues[1] } }
        requested += extraAliases
        // First-party compatibility facade for published schema registration imports;
        // no copy of the remote StageDog script and no remote lookup.
        val schemaAliases = requested.filter { Regex("""https://(?:testingcf|cdn)\.jsdelivr\.net/gh/StageDog/tavern_resource(?:@[A-Za-z0-9._-]+)?/dist/util/mvu_zod\.js""").matches(it) }
        val shims = listOfNotNull(
            TavernBrowserAsset(listOf("jquery","jquery@3.7.1"), "jQuery ESM facade", "Xuyan",
                TavernAssetKind.MODULE, "const jquery=globalThis.jQuery;export {jquery};export default jquery;", builtin = true)
                .takeIf { builtins.any { "jquery-global" in it.aliases } },
            TavernBrowserAsset(listOf("lodash","lodash@4.17.21"), "Lodash ESM facade", "Xuyan",
                TavernAssetKind.MODULE, "const lodash=globalThis._;export {lodash};export default lodash;", builtin = true)
                .takeIf { builtins.any { "lodash-global" in it.aliases } },
            if (schemaAliases.isNotEmpty()) TavernBrowserAsset(schemaAliases, "本地 MVU schema 注册接口（仅页面校验）", "Xuyan",
                TavernAssetKind.MODULE, "export const registerMvuSchema=schema=>globalThis.registerMvuSchema(schema);", builtin = true) else null,
        )
        val available = (builtins + zodAssets + shims + imported).flatMap { asset -> asset.aliases.map { it to asset } }.toMap()
        if (common) {
            requested += builtins.flatMap { it.aliases.take(1) }
            requested += zodAssets.flatMap { it.aliases.take(1) }
        }
        // Follow literal dependencies of reviewed local modules. Missing and computed
        // imports are still denied by the resource boundary at runtime.
        val selected = linkedSetOf<TavernBrowserAsset>()
        val queue = ArrayDeque(requested.take(128))
        val seen = mutableSetOf<String>()
        while (queue.isNotEmpty() && seen.size < 128) {
            val alias = queue.removeFirst()
            if (!seen.add(alias)) continue
            val asset = available[mapEntries[alias] ?: alias]
            if (asset == null) { warnings += "未登记的离线依赖：${alias.take(120)}"; continue }
            if (selected.add(asset) && asset.kind == TavernAssetKind.MODULE) {
                importText.findAll(asset.source).take(64).forEach { queue += it.groupValues[1] }
                if (asset.label.startsWith("Zod") && asset.kind == TavernAssetKind.MODULE) zodAssets.firstOrNull()?.let { selected += it }
                if (asset.label == "jQuery ESM facade") available["jquery-global"]?.let { selected += it }
                if (asset.label == "Lodash ESM facade") available["lodash-global"]?.let { selected += it }
            }
        }
        if (queue.isNotEmpty()) warnings += "依赖扫描达到上限；未登记资源不会加载"
        require(selected.size <= 32 && selected.sumOf { it.source.encodeToByteArray().size.toLong() } <= 14_000_000)
        val resources = linkedMapOf<String,TavernBrowserResource>()
        val locations = mutableMapOf<TavernBrowserAsset,String>()
        val imports = linkedMapOf<String,String>()
        for (asset in selected) {
            val relative = asset.aliases.firstOrNull { relativeAsset.matches(it) &&
                it.removePrefix("./").split('/').none { part -> part == ".." || part == "." } }
            val route = "assets/" + (relative?.removePrefix("./") ?: "${asset.sha}.${extension(asset.kind)}")
            require(route !in resources || locations[asset] == route) { "本地依赖路径冲突" }
            resources[route] = TavernBrowserResource(mime(asset.kind), asset.source.encodeToByteArray())
            locations[asset] = "./$route"
            if (asset.kind == TavernAssetKind.MODULE) asset.aliases.forEach { alias ->
                if (available[alias] == asset) imports[alias] = "./$route"
            }
        }
        for ((specifier,alias) in mapEntries) {
            val found = available[alias]
            if (found != null && found.kind == TavernAssetKind.MODULE && found in selected)
                imports[specifier] = locations.getValue(found)
            else warnings += "未登记的模块映射：${specifier.take(100)}"
        }
        for (script in doc.select("script[src]")) {
            val asset = available[script.attr("src")]?.takeIf { it in selected }
            val module = script.attr("type").equals("module",true)
            if (asset != null && asset.kind == (if (module) TavernAssetKind.MODULE else TavernAssetKind.CLASSIC)) {
                script.attr("src",locations.getValue(asset))
                // Integrity and crossorigin refer to the original network request; our bytes
                // were independently verified against the reviewed SHA.
                script.removeAttr("integrity").removeAttr("crossorigin").removeAttr("referrerpolicy")
            } else {
                warnings += "未加载脚本：${script.attr("src").take(120)}"
                script.remove()
            }
        }
        for (link in doc.select("link")) {
            val asset = available[link.attr("href")]?.takeIf { it in selected && it.kind == TavernAssetKind.CSS }
            if (asset != null && link.attr("rel").equals("stylesheet",true)) {
                link.attr("href",locations.getValue(asset)).removeAttr("integrity").removeAttr("crossorigin")
            } else {
                if (link.hasAttr("href")) warnings += "未加载样式或外链：${link.attr("href").take(120)}"
                link.remove()
            }
        }
        // Global browser packages are local, reviewed and available before card scripts.
        val existing = doc.select("script[src]").map { it.attr("src") }.toSet()
        val preload = selected.filter { asset ->
            asset.kind == TavernAssetKind.CLASSIC &&
                (asset.aliases.any { it in extraAliases } || common && asset.builtin ||
                    asset.label.startsWith("Zod") && selected.any { it.kind == TavernAssetKind.MODULE && it.label.startsWith("Zod") } ||
                    "jquery-global" in asset.aliases && selected.any { it.label == "jQuery ESM facade" } ||
                    "lodash-global" in asset.aliases && selected.any { it.label == "Lodash ESM facade" })
        }
        val importMap = if (imports.isEmpty()) "" else {
            val json = buildJsonObject { put("imports", buildJsonObject { imports.forEach { (key,value) -> put(key,value) } }) }
                .toString().replace("<","\\u003c")
            """<script type="importmap">$json</script>"""
        }
        val stylePreloads = selected.filter { it.kind == TavernAssetKind.CSS && it.aliases.any { alias -> alias in extraAliases } }
            .filter { asset -> doc.select("link[href]").none { it.attr("href") == locations.getValue(asset) } }
            .joinToString("") { """<link rel="stylesheet" href="${locations.getValue(it)}">""" }
        val prefixed = importMap + stylePreloads + preload.filter { locations.getValue(it) !in existing }.joinToString("") {
            """<script src="${locations.getValue(it)}"></script>"""
        }
        doc.head().prepend(prefixed)
        val fingerprint = browserSha(buildString {
            append("browser-v1\u0000").append(common).append('\u0000').append(page.sourceKey()).append('\u0000')
            selected.sortedBy { it.sha }.forEach { append(it.sha).append(':').append(it.aliases.joinToString("|")).append('\u0000') }
        }.encodeToByteArray())
        return TavernBrowserPlan(doc.outerHtml(),resources,selected.toList(),warnings.toList().take(32),fingerprint)
    }
}
