package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*
import kotlinx.serialization.SerializationException
import java.io.InputStream
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.CharacterCodingException

/** Structural evidence only: does not run scripts, resolve external resources, or change a draft. */
internal object RpImportPreflight {
    enum class Kind(val label: String) {
        CARD("角色卡"), PRESET("预设"), WORLD("世界书"), SCRIPT("酒馆助手脚本"),
        REPLIES("快捷回复"), REGEX("正则"), CHAT("聊天记录"), PLUGIN("扩展 manifest")
    }

    class ReviewRequired(message: String) : IllegalArgumentException(message)

    data class Match(val kind: Kind, val count: Int, val evidence: String, val weak: Boolean = false)

    data class Report(val root: List<Match>, val attachments: List<Match>) {
        /** A confirmed single-file import is the only path for weak or mixed resources. */
        fun requireSelection(kind: Kind) {
            val strong = root.filterNot { it.weak }
            require(root.any { it.kind == kind && (!it.weak || strong.isEmpty()) } ||
                attachments.any { it.kind == kind }) {
                "所选入口不符合文件结构。请切换到对应入口。\n" + describe()
            }
        }

        fun requireBatchCard() {
            require(root.isNotEmpty()) { "未识别到任何资源" }
            if (!root.any { it.kind == Kind.CARD && !it.weak } ||
                root.any { it.kind != Kind.CARD }) {
                throw ReviewRequired("文件不是明确的角色卡，或含同级多种资源。请用单文件预览选择。\n" + describe())
            }
        }

        fun describe(): String = buildString {
            if (root.isEmpty()) appendLine("未识别到独立资源。")
            else appendLine("文件候选：" + root.joinToString("；") {
                "${it.kind.label} ${it.count} (${it.evidence}${if (it.weak) "，弱特征" else ""})"
            })
            if (attachments.isNotEmpty()) appendLine("内嵌附件：" + attachments.joinToString("；") {
                "${it.kind.label} ${it.count} (${it.evidence})"
            })
            if (root.size > 1) appendLine("存在同级多种候选；本次确认仅应用所选入口对应的资源，其余不自动导入。")
            else if (root.any { it.weak }) appendLine("旧格式特征不足：确认前核对名称和资料，不自动应用。")
            if (root.any { match -> !match.weak && attachments.any { it.kind == match.kind } })
                appendLine("同类型根级资源优先；同类型内嵌附件可通过原卡/预设的读取入口单独导入。")
            if (attachments.isNotEmpty()) appendLine("附件需单独选择和确认；脚本不会因载入而执行。")
        }.trim()
    }

    /** Bound input before recursive kotlinx JSON parsing (not merely after redaction). */
    fun parse(text: String, limit: Int = RpImporter.MAX_SMALL_RESOURCE_BYTES, maxDepth: Int = 64): JsonElement {
        require(text.toByteArray(Charsets.UTF_8).size <= limit) { "JSON 文件超出大小限制" }
        data class Frame(val close: Char, val keys: MutableSet<String>?)
        val frames = ArrayDeque<Frame>()
        var inString = false
        var escape = false
        var stringStart = 0
        text.forEachIndexed { i, c ->
            if (inString) when {
                escape -> escape = false
                c == '\\' -> escape = true
                c == '"' -> {
                    inString = false
                    val keys = frames.lastOrNull()?.keys
                    if (keys != null) {
                        var next = i + 1
                        while (next < text.length && text[next].isWhitespace()) next++
                        if (text.getOrNull(next) == ':') {
                            // Decode escaping before comparison ("name" and "\u006eame" collide).
                            val rawName = text.substring(stringStart + 1, i)
                            val name = if ('\\' in rawName) {
                                Json.parseToJsonElement(text.substring(stringStart, i + 1)).jsonPrimitive.content
                            } else rawName
                            require(keys.add(name)) { "检测到同一对象中的重复 JSON 字段；请检查拼接内容" }
                        }
                    }
                }
            } else when (c) {
                '"' -> { inString = true; stringStart = i }
                '{', '[' -> {
                    require(frames.size < maxDepth) { "JSON 嵌套过深（最多 $maxDepth 层）" }
                    frames.addLast(if (c == '{') Frame('}', hashSetOf()) else Frame(']', null))
                }
                '}', ']' -> {
                    require(frames.isNotEmpty() && frames.removeLast().close == c) { "JSON 括号不匹配" }
                }
            }
        }
        require(frames.isEmpty() && !inString) { "JSON 截断或括号不匹配" }
        return Json.parseToJsonElement(text.removePrefix("\uFEFF"))
    }

    fun inspect(input: JsonElement): Report {
        val root = mutableListOf<Match>()
        val attachments = mutableListOf<Match>()
        fun MutableList<Match>.add(kind: Kind, value: JsonElement?, path: String) {
            val count = when (value) {
                is JsonArray -> value.size
                is JsonObject -> value.size
                else -> return
            }
            add(Match(kind, count, path))
        }
        if (input is JsonArray) {
            val scripts = scriptRows(input)
            val regex = input.count { (it as? JsonObject)?.containsKey("findRegex") == true }
            if (scripts.isNotEmpty()) root.add(Match(Kind.SCRIPT, scripts.size, "数组脚本",
                weak = scripts.none { explicitScriptItem(it) }))
            if (regex > 0) root.add(Match(Kind.REGEX, regex, "数组 findRegex"))
            val chats = input.count { v ->
                val o = v as? JsonObject
                o != null && (chatHistory(o) || chatMessage(o))
            }
            if (chats > 0) root.add(Match(Kind.CHAT, chats, "数组对话/消息"))
            return Report(root, attachments)
        }
        val obj = input as? JsonObject ?: return Report(root, attachments)
        if (obj.string("archiveType") == "operit_chat_archive") {
            root.add(Match(Kind.CHAT, (obj["chats"] as? JsonArray)?.size ?: 0, "Operit archiveType/chats"))
        } else if (chatHistory(obj) || chatMessage(obj)) {
            root.add(Match(Kind.CHAT, ((obj["messageNodes"] ?: obj["messages"]) as? JsonArray)?.size ?: 1,
                "会话/消息结构（不表示当前入口支持导入）"))
        }
        if (!obj.string("display_name").isNullOrBlank() && obj["js"] is JsonPrimitive) {
            root.add(Match(Kind.PLUGIN, 1, "SillyTavern display_name/js"))
        }
        val data = (obj["data"] as? JsonObject)?.takeIf { !it.string("name").isNullOrBlank() } ?: obj
        val named = !data.string("name").isNullOrBlank()
        val spec = obj.string("spec") in setOf("chara_card_v2", "chara_card_v3")
        val cardFields = setOf("description", "personality", "scenario", "first_mes", "mes_example",
            "alternate_greetings", "alternateGreetings", "character_book", "system_prompt", "post_history_instructions")
        val cardStrong = spec || named && data.keys.any { it in cardFields }
        if (cardStrong || named) root.add(Match(Kind.CARD, 1, if (spec) "spec" else if (cardStrong) "角色字段" else "name", !cardStrong))
        root.add(Kind.PRESET, obj["prompts"], "prompts")
        root.add(Kind.WORLD, obj["entries"], "entries")
        root.add(Kind.REPLIES, obj["qrList"], "qrList")
        val strongScript = scriptEvidence(obj)
        val weakScript = legacyScript(obj)
        if (strongScript || weakScript) root.add(Match(Kind.SCRIPT,
            ((obj["scripts"] ?: obj["script_trees"] ?: (obj["tavern_helper"] as? JsonObject)?.get("scripts")) as? JsonArray)?.size ?: 1,
            if (strongScript) "脚本容器/type" else "name + content", !strongScript))
        if ("findRegex" in obj) root.add(Match(Kind.REGEX, 1, "findRegex"))
        if (data !== obj) root.add(Kind.REGEX, obj["regex_scripts"], "根级 regex_scripts")
        // When a primary card or preset contains extensions, these are distinct attachments.
        // A stand-alone regex export may use the same regex_scripts container.
        val ext = data["extensions"] as? JsonObject
        val primary = cardStrong || root.any { it.kind == Kind.PRESET }
        val nestedBook = data["character_book"] as? JsonObject
        attachments.add(Kind.WORLD, nestedBook?.get("entries"), "character_book.entries")
        val nestedScripts = (ext?.get("tavern_helper") as? JsonObject)?.get("scripts")
        (if (primary) attachments else root).add(Kind.SCRIPT, nestedScripts, "extensions.tavern_helper.scripts")
        (if (primary) attachments else root).add(Kind.REGEX,
            ext?.get("regex_scripts") ?: data["regex_scripts"], "regex_scripts")
        return Report(root.distinctBy { it.kind }, attachments.distinctBy { it.kind })
    }

    /**
     * Operit is the implemented direct chat-JSON importer. It has no per-resource preview,
     * so a mixed export must be split before any conversation write is attempted.
     * Other recognized chat structures are diagnostic only.
     */
    fun requirePureOperit(input: JsonElement): JsonObject {
        val obj = input as? JsonObject ?: error("This is not an Operit native chat archive.")
        require(obj.string("archiveType") == "operit_chat_archive" && obj["chats"] is JsonArray) {
            "This is not an Operit native chat archive. " + inspect(input).describe()
        }
        val report = inspect(obj)
        require(report.root.none { it.kind != Kind.CHAT && (!it.weak || it.kind == Kind.SCRIPT) }) {
            "聊天 JSON 含其他同级资源。请先拆分出仅包含 Operit 聊天记录的文件；未写入会话。\n" + report.describe()
        }
        return obj
    }

    fun world(input: JsonElement): Pair<JsonObject, Report> {
        val report = inspect(input)
        report.requireSelection(Kind.WORLD)
        val obj = input.jsonObject
        val selected = if (report.root.any { it.kind == Kind.WORLD }) selectedRoot(obj, report, Kind.WORLD) else {
            val data = obj["data"] as? JsonObject ?: obj
            data["character_book"] as? JsonObject ?: error("缺少内嵌世界书")
        }
        return selected to report
    }

    fun scripts(input: JsonElement, preferAttachment: Boolean = false): Pair<JsonElement, Report> {
        val report = inspect(input)
        report.requireSelection(Kind.SCRIPT)
        val rootScript = report.root.any { it.kind == Kind.SCRIPT && !it.weak }
        val scriptAttachment = report.attachments.any { it.kind == Kind.SCRIPT }
        val selected = if (input is JsonObject) {
            val data = input["data"] as? JsonObject ?: input
            val helper = (data["extensions"] as? JsonObject)?.get("tavern_helper") as? JsonObject
            val global = input["script"] as? JsonObject
            val rootContainer = input["scripts"] ?: input["script_trees"] ?:
                (input["tavern_helper"] as? JsonObject)?.get("scripts") ?:
                global?.get("scripts") ?: global?.get("scriptsRepository")
            when {
                preferAttachment && scriptAttachment -> helper?.get("scripts") ?: error("缺少内嵌脚本")
                rootScript && input.string("type") in setOf("script", "folder") -> input
                rootScript && rootContainer != null -> rootContainer
                rootScript || scriptAttachment -> helper?.get("scripts") ?: error("缺少脚本容器")
                else -> input
            }
        } else input
        // The selected script array may coexist with a transcript. Never pass named dialogue
        // objects to the legacy name/content script parser, even if an actual script is present.
        val scriptsOnly = if (selected is JsonArray) {
            JsonArray(scriptRows(selected)).also { require(it.isNotEmpty()) { "未发现明确脚本；聊天记录不会作为脚本导入" } }
        } else selected
        return scriptsOnly to report
    }

    /**
     * Card envelopes are not a generic multi-resource container. A nested peer resource
     * cannot be reliably separated by a root-level selection dialog, so require the
     * user to split it explicitly. Legitimate character_book and extensions remain
     * attachments, not peer resources.
     */
    private fun requireCardDataOnly(root: JsonObject) {
        val data = root["data"] as? JsonObject ?: return
        if (data.string("name").isNullOrBlank() &&
            root.string("spec") !in setOf("chara_card_v2", "chara_card_v3")) return
        val inner = inspect(data)
        require(inner.root.none { it.kind != Kind.CARD && !it.weak }) {
            "角色卡 data 中混有其他同级资源，请先拆分；没有修改角色卡。\n" + inner.describe()
        }
        val deeper = data["data"] as? JsonObject
        require(deeper?.string("name").isNullOrBlank()) {
            "角色卡存在多个 data 层级，请明确保留一个角色卡后再导入。"
        }
    }

    /** Entry points that immediately save (without a per-resource review) must reject mixed files. */
    fun standaloneCardRoot(root: JsonObject): Report {
        val report = inspect(root)
        report.requireBatchCard()
        requireCardDataOnly(root)
        return report
    }

    fun card(bytes: ByteArray, batch: Boolean = false): Pair<RpCharacterCard, Report> =
        card(ByteArrayInputStream(bytes), batch)

    fun card(input: InputStream, batch: Boolean = false, checkCancelled: () -> Unit = {}): Pair<RpCharacterCard, Report> {
        val root = RpCardImporter.parseRoot(input, checkCancelled)
        val report = inspect(root)
        if (batch) report.requireBatchCard() else report.requireSelection(Kind.CARD)
        requireCardDataOnly(root)
        checkCancelled()
        return RpCardImporter.importRoot(selectedRoot(root, report, Kind.CARD)).also { checkCancelled() } to report
    }

    /** The picker may return any MIME type; only the bounded UTF-8 JSON content decides. */
    fun preset(input: InputStream, checkCancelled: () -> Unit = {}): Pair<RpPreset, Report> {
        val bytes = try {
            RpCardImporter.readBounded(input, RpImporter.MAX_BYTES, checkCancelled)
        } catch (e: IOException) {
            throw IllegalArgumentException("无法读取预设文件，请重新选择或先将文件下载到本机。", e)
        }
        val text = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("预设文件不是有效 UTF-8 文本，请选择原始 JSON 预设。", e)
        }
        checkCancelled()
        return preset(text).also { checkCancelled() }
    }

    fun preset(text: String): Pair<RpPreset, Report> {
        val root = try {
            parse(text, limit = RpImporter.MAX_BYTES)
        } catch (e: SerializationException) {
            throw IllegalArgumentException("预设 JSON 格式不完整或无效，请核对原文件；现有草稿未修改。", e)
        }
        val report = inspect(root)
        report.requireSelection(Kind.PRESET)
        val value = RpImporter.importParsedPreset(selectedRoot(root.jsonObject, report, Kind.PRESET))
        require(value.entries.isNotEmpty()) { "预设没有可用条目；现有预设未修改" }
        return value to report
    }

    /**
     * In a stitched export retain only the selected primary resource plus ordinary metadata and
     * its true nested attachments. Inert source snapshots must not retain another primary's
     * chat transcript, prompts, plugin source or a peer worldbook and expose them on a later
     * "read attachments" action. Shared metadata names remain subject to the review preview.
     */
    private fun selectedRoot(obj: JsonObject, report: Report, kind: Kind): JsonObject {
        val remove = hashSetOf<String>()
        report.root.filter {
            it.kind != kind && (!it.weak || it.kind == Kind.SCRIPT)
        }.forEach {
            when (it.kind) {
                Kind.CARD -> {
                    remove += setOf("spec", "spec_version", "description", "personality", "scenario",
                        "persona", "first_mes", "alternate_greetings", "alternateGreetings", "mes_example",
                        "system_prompt", "post_history_instructions", "character_book", "depth_prompt")
                    if (obj["data"] is JsonObject) remove += "data"
                }
                Kind.PRESET -> remove += setOf("prompts", "prompt_order", "new_chat_prompt",
                    "new_example_chat_prompt", "wi_format", "scenario_format", "personality_format")
                Kind.WORLD -> remove += "entries"
                Kind.SCRIPT -> {
                    remove += setOf("scripts", "script_trees", "script", "tavern_helper", "content",
                        "buttons", "button", "export_with")
                    if (obj.string("type") in setOf("script", "folder")) remove += "type"
                }
                Kind.REPLIES -> remove += "qrList"
                Kind.REGEX -> remove += setOf("regex_scripts", "findRegex", "replaceString", "placement")
                Kind.CHAT -> {
                    remove += setOf("archiveType", "formatVersion", "exportedAt",
                        "chats", "messages", "messageNodes", "assistantId", "selectedVariantIndex")
                    if (chatMessage(obj)) remove += setOf("role", "sender", "content")
                }
                Kind.PLUGIN -> remove += setOf("display_name", "js", "css", "loading_order", "main", "server",
                    "requires", "optional", "dependencies")
            }
        }
        return JsonObject(obj.filterKeys { it !in remove })
    }

    private fun scriptEvidence(obj: JsonObject): Boolean =
        obj.string("type") in setOf("script", "folder") || obj["scripts"] is JsonArray ||
            obj["script_trees"] is JsonArray || (obj["tavern_helper"] as? JsonObject)?.get("scripts") is JsonArray ||
            (obj["script"] as? JsonObject)?.let {
                it["scripts"] is JsonArray || it["scriptsRepository"] is JsonArray
            } == true

    private fun chatMessage(obj: JsonObject): Boolean =
        "content" in obj && (obj.string("role")?.lowercase() in setOf("user", "assistant", "system", "tool", "developer", "function", "human", "ai", "model") ||
            obj.string("sender")?.lowercase() in setOf("user", "assistant", "system", "tool", "human", "ai", "model"))

    private fun legacyScript(obj: JsonObject): Boolean =
        !chatMessage(obj) && !chatHistory(obj) && !obj.string("name").isNullOrBlank() && !obj.string("content").isNullOrBlank()

    /**
     * An untyped name/content record is a weak legacy script candidate only in a non-chat array.
     * A transcript mixed with an actual script must select only structurally identified scripts.
     */
    private fun scriptRows(array: JsonArray): List<JsonObject> {
        val objects = array.filterIsInstance<JsonObject>()
        val hasChat = objects.any { chatMessage(it) || chatHistory(it) }
        return objects.filter { explicitScriptItem(it) || (!hasChat && legacyScript(it)) }
    }

    // In an array the importer expects script/folder *items*, not stand-alone containers.
    // A dialogue record with a field called scripts must not become a legacy script item.
    private fun explicitScriptItem(obj: JsonObject): Boolean =
        obj.string("type") in setOf("script", "folder") ||
            (legacyScript(obj) && (obj["button"] is JsonObject || obj["export_with"] is JsonObject))

    private fun chatHistory(obj: JsonObject): Boolean =
        obj["messageNodes"] is JsonArray && (obj["assistantId"] != null || obj["id"] != null) ||
            obj["messages"] is JsonArray && (obj["id"] != null || obj["title"] != null) &&
            obj["messages"]!!.jsonArray.all { entry ->
                val row = entry as? JsonObject
                row != null && ("role" in row || "sender" in row || "baseMessage" in row)
            }

    private fun JsonObject.string(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
}


/** A selected resource remains inert until a one-shot confirmation against the same draft. */
internal class RpImportConfirmation<T : Any, S>(val value: T, val snapshot: S) {
    private var available = true

    @Synchronized
    fun consume(current: S): T? {
        if (!available) return null
        available = false
        return value.takeIf { current == snapshot }
    }

    @Synchronized
    fun cancel() { available = false }
}
