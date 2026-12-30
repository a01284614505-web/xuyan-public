package me.rerere.rikkahub.data.rp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.rp.tavern.TavernExtensionImporter
import java.util.UUID

/** A local identity is distinct from the source ID. Every import starts disabled. */
@Serializable
data class RpTavernButton(val name: String, val visible: Boolean = true)

@Serializable
data class RpTavernScript(
    val id: String = UUID.randomUUID().toString(),
    val sourceId: String? = null,
    val name: String,
    val content: String,
    val info: String = "",
    val enabled: Boolean = false,
    val buttonsEnabled: Boolean = true,
    val buttons: List<RpTavernButton> = emptyList(),
    val data: JsonObject = JsonObject(emptyMap()),
    val folder: String? = null,
    val folderSourceId: String? = null,
    val folderEnabled: Boolean? = null,
    val exportData: Boolean = true,
    val exportButtons: Boolean = true,
    val sourceEnabled: Boolean = false,
    val sourceFormat: String = "tavern-helper",
    val blockedReasons: List<String> = emptyList(),
    // Bound to the granting conversation. Copying/importing the script never grants it elsewhere.
    val presetEditConversation: String? = null,
)

/** Only a saved, explicitly enabled RP conversation may expose scripts to the runtime. */
fun RpConfig.enabledTavernScripts(): List<RpTavernScript> =
    if (!enabled || runCatching { RpTavernImporter.validateRegistry(extensions.tavernScripts) }.isFailure) emptyList()
    else extensions.tavernScripts.filter {
        it.enabled && it.blockedReasons.isEmpty()
    }.take(RpTavernImporter.MAX_SCRIPTS)

/**
 * Adapter for N0VI028/JS-Slash-Runner script trees, including the older top-level buttons
 * and legacy folder/value format. See src/type/scripts.ts, src/type/backward.ts and
 * src/panel/script/Toolbar.vue. This adapter neither runs nor downloads code.
 */
object RpTavernImporter {
    const val MAX_PACKAGE_BYTES = 1024 * 1024
    // Individual source is bounded separately from package, aggregate and execution budgets.
    const val MAX_SOURCE_BYTES = 256 * 1024
    const val MAX_DATA_BYTES = 32 * 1024
    const val MAX_SCRIPTS = 32
    const val MAX_BUTTONS = 24
    const val MAX_BUTTON_NAME_LENGTH = 80
    private const val MAX_TOTAL_BYTES = 512 * 1024
    private const val MAX_DEPTH = 48

    private fun bytes(value: String) = value.toByteArray(Charsets.UTF_8).size

    private fun scriptLabel(name: String) = "脚本“" + name.take(128).filterNot(Char::isISOControl) + "”"

    /** Exact UTF-8 budget used by import, durable registry and runtime; never execute source here. */
    internal fun validateSource(content: String, name: String): Int {
        val size = bytes(content)
        require(content.isNotBlank()) { "${scriptLabel(name)}：源码为空" }
        require(size <= MAX_SOURCE_BYTES) {
            "${scriptLabel(name)}：源码 $size 字节，超过每个脚本上限 $MAX_SOURCE_BYTES 字节（${MAX_SOURCE_BYTES / 1024} KiB）"
        }
        return size
    }

    /** Check nesting before JSON decoding: never trust an unbounded recursive parser. */
    private fun checkDepth(text: String) {
        var depth = 0
        var inString = false
        var escape = false
        for (char in text) {
            if (inString) {
                when {
                    escape -> escape = false
                    char == '\\' -> escape = true
                    char == '"' -> inString = false
                }
            } else when (char) {
                '"' -> inString = true
                '{', '[' -> require(++depth <= MAX_DEPTH) { "脚本 JSON 嵌套过深" }
                '}', ']' -> depth--
            }
        }
    }

    data class Result(val scripts: List<RpTavernScript>, val warnings: List<String>)

    fun parse(source: String): Result {
        require(bytes(source) <= MAX_PACKAGE_BYTES) { "脚本包不能超过 1 MiB" }
        val text = source.removePrefix("\uFEFF")
        checkDepth(text)
        return parse(Json.parseToJsonElement(text))
    }

    /** [source] is also used for explicit extraction from the current card/preset. */
    fun parse(source: JsonElement): Result {
        val warnings = mutableListOf<String>()
        val scripts = mutableListOf<RpTavernScript>()
        val root = rootTree(source)
        fun add(script: RpTavernScript) {
            require(scripts.size < MAX_SCRIPTS) { "单次最多导入 $MAX_SCRIPTS 个脚本" }
            scripts += script
        }
        root.forEach { node ->
            val obj = node as? JsonObject ?: error("脚本或文件夹应为 JSON 对象")
            val type = obj.str("type")
            if (type == "folder") {
                val folder = boundedName(obj.str("name"), "未命名文件夹")
                val folderId = obj.str("id")?.take(256)
                val children = (obj["scripts"] ?: obj["value"]) as? JsonArray ?: error("文件夹缺少 scripts")
                require(children.size <= MAX_SCRIPTS) { "文件夹脚本数量超过上限" }
                children.forEach { child ->
                    val childObj = child as? JsonObject ?: error("文件夹脚本应为对象")
                    require(childObj.str("type") != "folder") { "不支持嵌套脚本文件夹" }
                    add(readScript(childObj, warnings).copy(
                        folder = folder, folderSourceId = folderId, folderEnabled = obj.bool("enabled", false),
                    ))
                }
            } else add(readScript(obj, warnings))
        }
        require(scripts.isNotEmpty()) { "没有发现可导入的酒馆助手脚本" }
        validateRegistry(scripts)
        return Result(scripts, warnings.distinct().take(64))
    }

    /** Append without silently replacing existing scripts or reusing source IDs. */
    fun append(current: List<RpTavernScript>, incoming: List<RpTavernScript>): List<RpTavernScript> {
        val incomingDisabled = incoming.map { it.copy(id = UUID.randomUUID().toString(), enabled = false, presetEditConversation = null) }
        return (current + incomingDisabled).also(::validateRegistry)
    }

    fun validateRegistry(scripts: List<RpTavernScript>) {
        require(scripts.size <= MAX_SCRIPTS) { "每个 RP 对话最多 $MAX_SCRIPTS 个脚本" }
        require(scripts.map { it.id }.distinct().size == scripts.size) { "脚本本地 ID 冲突" }
        var total = 0L
        scripts.forEach { script ->
            val label = scriptLabel(script.name)
            require(script.id.length in 1..256 && script.name.length in 1..128 &&
                script.info.length <= 4096
            ) { "$label：脚本定义超过支持范围" }
            val contentSize = validateSource(script.content, script.name)
            val dataSize = bytes(script.data.toString())
            require(dataSize <= MAX_DATA_BYTES) { "$label：脚本数据 $dataSize 字节，超过 $MAX_DATA_BYTES 字节上限" }
            validateButtonNames(script.buttons.map { it.name })
            total += contentSize + dataSize + bytes(script.name) + bytes(script.info) +
                script.buttons.sumOf { bytes(it.name).toLong() }
            require(total <= MAX_TOTAL_BYTES) {
                "$label：加入后此对话脚本源码、数据、名称、说明及按钮合计 $total 字节，超过 $MAX_TOTAL_BYTES 字节（512 KiB）；整批未导入"
            }
        }
    }

    internal fun isValidButtonName(name: String): Boolean =
        name.isNotBlank() && name.length <= MAX_BUTTON_NAME_LENGTH && name.none(Char::isISOControl)

    internal fun validateButtonNames(names: List<String>) {
        require(names.size <= MAX_BUTTONS) { "每个脚本最多 $MAX_BUTTONS 个按钮" }
        require(names.all(::isValidButtonName)) { "按钮名称须为 1–$MAX_BUTTON_NAME_LENGTH 字符且不得含控制字符" }
        require(names.toSet().size == names.size) { "同一脚本的按钮名称不得重复" }
    }

    private fun rootTree(source: JsonElement): List<JsonElement> {
        if (source is JsonArray) {
            require(source.size <= MAX_SCRIPTS) { "脚本包项目超过上限" }
            return source
        }
        val obj = source as? JsonObject ?: error("不支持此脚本包格式")
        // Actual official single-script/folder exports, plus legacy bare single script.
        if (obj.str("type") == "script" || obj.str("type") == "folder" || (obj["content"] != null && obj["name"] != null)) return listOf(obj)
        // Explicit containers only. Never heuristically search arbitrary nested JSON for executable code.
        val card = obj["data"] as? JsonObject ?: obj
        val extensions = card["extensions"] as? JsonObject
        val helper = (extensions?.get("tavern_helper") ?: obj["tavern_helper"]) as? JsonObject
        val global = obj["script"] as? JsonObject
        val list = helper?.get("scripts") ?: obj["scripts"] ?: obj["script_trees"] ?: global?.get("scripts") ?: global?.get("scriptsRepository")
        require(list is JsonArray && list.size <= MAX_SCRIPTS) { "未发现酒馆助手脚本树" }
        return list
    }

    private fun readScript(raw: JsonObject, warnings: MutableList<String>): RpTavernScript {
        require(raw.str("type") == null || raw.str("type") == "script") { "不支持此脚本项目类型" }
        val obj = (raw["value"] as? JsonObject)?.takeIf { raw.str("type") == "script" } ?: raw
        val name = boundedName(obj.str("name"), "未命名脚本")
        val content = obj.str("content") ?: error("${scriptLabel(name)}：缺少 content")
        validateSource(content, name)
        val button = obj["button"]?.let { it as? JsonObject ?: error("button 应为对象") }
        val buttonValues = button?.get("buttons") ?: obj["buttons"] ?: JsonArray(emptyList())
        val array = buttonValues as? JsonArray ?: error("buttons 应为数组")
        require(array.size <= MAX_BUTTONS) { "每个脚本最多 $MAX_BUTTONS 个按钮" }
        val buttons = array.map { v ->
            val o = v as? JsonObject ?: error("按钮应为对象")
            val nameValue = o.str("name") ?: error("按钮缺少 name")
            RpTavernButton(nameValue, o.bool("visible", true))
        }
        validateButtonNames(buttons.map { it.name })
        val data = obj["data"]?.let { it as? JsonObject ?: error("data 应为对象") } ?: JsonObject(emptyMap())
        require(bytes(data.toString()) <= MAX_DATA_BYTES) { "脚本数据超过 32 KiB" }
        val safeData = RpImporter.redact(data) as JsonObject
        if (safeData != data) warnings += "$name：已移除可能含凭据的数据字段"
        val export = obj["export_with"] as? JsonObject
        warnings += TavernExtensionImporter.reviewHelper(content).map { "$name：$it" }
        val blocked = blockedReasons(content)
        if (blocked.isNotEmpty()) warnings += "$name：${blocked.joinToString("；")}"
        return RpTavernScript(
            sourceId = obj.str("id")?.take(256), name = name, content = content,
            info = obj.str("info").orEmpty().take(4096), enabled = false,
            buttonsEnabled = button?.bool("enabled", true) ?: true, buttons = buttons,
            data = safeData, exportData = export?.bool("data", true) ?: true,
            exportButtons = export?.bool("button", true) ?: true,
            sourceEnabled = obj.bool("enabled", false), blockedReasons = blocked,
        )
    }

    /** Recognize obviously external module loaders; runtime independently rejects unapproved APIs. */
    fun blockedReasons(content: String): List<String> =
        if (Regex("""(?im)\b(?:import|from)\s*(?:\(\s*)?['"](?:https?:|//|data:|blob:)""").containsMatchIn(TavernSchemaSource.localize(content)))
            listOf("远程模块不自动下载或执行，请使用自包含脚本") else emptyList()

    private fun boundedName(value: String?, fallback: String): String {
        val clean = value?.trim()?.ifBlank { null } ?: fallback
        require(clean.length <= 128 && clean.none { it.isISOControl() }) { "脚本或文件夹名称不合法" }
        return clean
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.bool(key: String, fallback: Boolean): Boolean = when (this[key]) {
        null -> fallback
        JsonPrimitive(true) -> true
        JsonPrimitive(false) -> false
        else -> error("$key 必须为布尔值")
    }
}
