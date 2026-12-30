package me.rerere.rikkahub.data.rp

import android.content.Context
import kotlinx.serialization.json.*
import java.io.File
import java.net.URI
import java.security.MessageDigest

internal enum class TavernAssetKind { CLASSIC, MODULE, CSS }
internal data class TavernBrowserAsset(
    val aliases: List<String>,
    val label: String,
    val license: String,
    val kind: TavernAssetKind,
    val source: String,
    val sha: String = browserSha(source.toByteArray(Charsets.UTF_8)),
    val builtin: Boolean = false,
)

internal fun browserSha(data: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(data).joinToString("") { "%02x".format(it.toInt() and 255) }

/** Offline inputs only. An alias is an identifier, never a filesystem path or a request URL. */
internal object TavernBrowserAssets {
    private const val MAX_ASSET = 3_000_000
    private const val MAX_TOTAL = 12_000_000
    private const val MAX_ENTRIES = 16
    private val safeName = Regex("""(?:\./)?[@A-Za-z0-9._-]+(?:/[@A-Za-z0-9._-]+)*""")
    fun validAlias(alias: String): Boolean {
        if (alias.length !in 1..512 || alias.startsWith("/") || alias.any { it.isISOControl() || it == '\\' }) return false
        if (safeName.matches(alias) && alias.removePrefix("./").split('/').none { it == ".." || it == "." }) return true
        val uri = runCatching { URI(alias) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) && uri.host != null && uri.userInfo == null && uri.fragment == null
    }

    /** The user explicitly chooses a JS/CSS file or a script-export JSON. Never execute on import. */
    fun decode(bytes: ByteArray, filename: String, kind: TavernAssetKind): String {
        require(bytes.size in 1..MAX_ASSET) { "依赖超过 3 MB" }
        val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        val source = if (filename.endsWith(".json", true) || text.trimStart().startsWith("{") && kind != TavernAssetKind.CSS) {
            val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            if (root == null && !filename.endsWith(".json", true)) text
            else {
                require(root != null && root["prompts"] == null && root["data"] == null) { "这是预设或角色卡，不是单个脚本依赖" }
                fun string(v: JsonElement?) = (v as? JsonPrimitive)?.takeIf { it.isString }?.content
                val script = root["script"]
                string(script) ?: (script as? JsonObject)?.let { string(it["content"]) ?: string(it["script"]) }
                ?: string(root["content"])?.takeIf {
                    string(root["type"])?.lowercase() in setOf("script", "javascript", "js", "mjs")
                } ?: error("JSON 中未找到明确的脚本内容")
            }
        } else text
        require(source.isNotBlank() && source.encodeToByteArray().size <= MAX_ASSET)
        return source
    }

    /** Verify bundled files against exact published package SHA-256 recorded at acquisition. */
    fun builtins(context: Context): List<TavernBrowserAsset> {
        val manifest = context.assets.open("tavern-browser/BUNDLED_ASSETS.json").bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonArray
        }
        fun load(file: String, aliases: List<String>, label: String, kind: TavernAssetKind): TavernBrowserAsset? {
            val record = manifest.mapNotNull { it as? JsonObject }.firstOrNull { it["file"]?.jsonPrimitive?.content == file } ?: return null
            val bytes = if (file.startsWith("lodash-")) {
                checkNotNull(TavernBrowserAssets::class.java.classLoader?.getResourceAsStream("tavern/$file")) {
                    "缺少共享 Lodash 依赖"
                }.use { it.readBytes() }
            } else context.assets.open("tavern-browser/$file").use { it.readBytes() }
            val sha = browserSha(bytes)
            require(sha == record.getValue("sha256").jsonPrimitive.content) { "内置依赖校验失败" }
            return TavernBrowserAsset(aliases, label, "MIT", kind, bytes.decodeToString(throwOnInvalidSequence = true), sha, true)
        }
        val assets = listOfNotNull(
            load("jquery-3.7.1.min.js", listOf("jquery-global", "jquery-global@3.7.1",
                "https://cdn.jsdelivr.net/npm/jquery@3/dist/jquery.min.js",
                "https://cdn.jsdelivr.net/npm/jquery/dist/jquery.min.js",
                "https://code.jquery.com/jquery-3.7.1.min.js",
                "https://cdn.jsdelivr.net/npm/jquery@3.7.1/dist/jquery.min.js",
                "https://cdnjs.cloudflare.com/ajax/libs/jquery/3.7.1/jquery.min.js"),
                "jQuery 3.7.1", TavernAssetKind.CLASSIC),
            load("lodash-4.17.21.min.js", listOf("lodash-global", "lodash-global@4.17.21",
                "https://cdn.jsdelivr.net/npm/lodash/lodash.min.js",
                "https://cdn.jsdelivr.net/npm/lodash@4.17.21/lodash.min.js",
                "https://cdnjs.cloudflare.com/ajax/libs/lodash.js/4.17.21/lodash.min.js"),
                "Lodash 4.17.21", TavernAssetKind.CLASSIC),
            load("vue-3.5.13.global.prod.js", listOf("vue-global", "vue-global@3.5.13",
                "https://cdn.jsdelivr.net/npm/vue@3/dist/vue.global.js",
                "https://cdn.jsdelivr.net/npm/vue@3/dist/vue.global.prod.js",
                "https://unpkg.com/vue@3/dist/vue.global.js",
                "https://cdn.jsdelivr.net/npm/vue@3.5.13/dist/vue.global.prod.js",
                "https://cdn.jsdelivr.net/npm/vue@3.5.13/dist/vue.global.js",
                "https://unpkg.com/vue@3.5.13/dist/vue.global.prod.js"),
                "Vue 3.5.13 global（生产版）", TavernAssetKind.CLASSIC),
            load("vue-3.5.13.esm-browser.prod.js", listOf("vue", "vue@3.5.13",
                "https://cdn.jsdelivr.net/npm/vue@3/dist/vue.esm-browser.prod.js",
                "https://cdn.jsdelivr.net/npm/vue@3.5.13/dist/vue.esm-browser.prod.js",
                "https://unpkg.com/vue@3.5.13/dist/vue.esm-browser.prod.js"),
                "Vue 3.5.13 ESM", TavernAssetKind.MODULE),
        )
        return assets
    }

    private fun directory(context: Context): File =
        File(context.applicationContext.filesDir, "tavern-browser-dependencies").apply { mkdirs() }
    private fun index(context: Context): File = File(directory(context), "index.json")
    private fun indexEntries(context: Context): List<JsonObject> {
        val file = index(context)
        val bytes = try { android.util.AtomicFile(file).openRead().use { it.readBytes() } }
            catch (_: java.io.FileNotFoundException) { return emptyList() }
        require(bytes.size <= 64_000)
        return Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonArray.map { it.jsonObject }.also {
            require(it.size <= MAX_ENTRIES)
        }
    }
    @Synchronized
    fun imported(context: Context): List<TavernBrowserAsset> {
        var total = 0
        return indexEntries(context).map { row ->
            val alias = row.getValue("alias").jsonPrimitive.content
            val sha = row.getValue("sha").jsonPrimitive.content
            require(validAlias(alias) && sha.matches(Regex("[a-f0-9]{64}")))
            val file = File(directory(context), "$sha.asset")
            require(file.length() in 1..MAX_ASSET.toLong())
            val bytes = file.readBytes()
            total += bytes.size
            require(total <= MAX_TOTAL && browserSha(bytes) == sha) { "本地依赖校验失败" }
            TavernBrowserAsset(listOf(alias), row.getValue("label").jsonPrimitive.content,
                row.getValue("license").jsonPrimitive.content,
                TavernAssetKind.valueOf(row.getValue("kind").jsonPrimitive.content),
                bytes.decodeToString(throwOnInvalidSequence = true), sha)
        }
    }

    /** Only called from the source review confirmation. The user-selected alias cannot escape this directory. */
    @Synchronized
    fun save(context: Context, alias: String, name: String, license: String, kind: TavernAssetKind, source: String) {
        require(validAlias(alias) && name.length in 1..160 && license.trim().length in 1..160)
        val bytes = source.encodeToByteArray()
        require(bytes.size in 1..MAX_ASSET)
        val sha = browserSha(bytes)
        val previous = imported(context)
        val current = previous.filterNot { alias in it.aliases }
        require(current.size < MAX_ENTRIES && current.sumOf { it.source.encodeToByteArray().size.toLong() } + bytes.size <= MAX_TOTAL)
        val file = File(directory(context), "$sha.asset")
        file.writeBytes(bytes)
        require(browserSha(file.readBytes()) == sha)
        val next = current + TavernBrowserAsset(listOf(alias), name, license.trim(), kind, source, sha)
        writeIndex(context, next)
        previous.filter { old -> next.none { it.sha == old.sha } }.forEach {
            File(directory(context), "${it.sha}.asset").delete()
        }
    }

    @Synchronized
    fun remove(context: Context, alias: String) {
        val current = imported(context)
        val next = current.filterNot { alias in it.aliases }
        writeIndex(context, next)
        current.filter { old -> next.none { it.sha == old.sha } }.forEach {
            File(directory(context), "${it.sha}.asset").delete()
        }
    }
    private fun writeIndex(context: Context, assets: List<TavernBrowserAsset>) {
        val json = buildJsonArray { assets.forEach { asset ->
            add(buildJsonObject {
                put("alias", asset.aliases.single()); put("label", asset.label)
                put("license", asset.license); put("kind", asset.kind.name); put("sha", asset.sha)
            })
        } }
        val target = android.util.AtomicFile(index(context))
        val out = target.startWrite()
        try { out.write(json.toString().encodeToByteArray()); target.finishWrite(out) }
        catch (e: Exception) { target.failWrite(out); throw e }
    }
}
