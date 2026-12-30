package me.rerere.rikkahub.data.rp.tavern

import me.rerere.rikkahub.data.rp.TavernSchemaSource
import me.rerere.rikkahub.data.rp.RpTavernImporter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Inspection only. Never executes JavaScript, fetches a URL, extracts paths to disk or follows
 * manifest lifecycle hooks. The compatibility report is intentionally conservative, NOT a sandbox.
 * The shared bounded TavernHelper runtime must independently enforce capabilities at execution.
 */
data class TavernExtensionImportResult(
    val identifier: String,
    val name: String,
    val author: String?,
    val version: String?,
    /** Non-null only when the local, standalone JavaScript entry passed the compatibility screen. */
    val source: String?,
    val notices: List<String>,
    val blockingReasons: List<String>,
) {
    val supported: Boolean get() = source != null && blockingReasons.isEmpty()
    val report: String get() = (blockingReasons.map { "不兼容：$it" } + notices).joinToString("\n")
}

/**
 * Manifest reference: https://docs.sillytavern.app/for-contributors/writing-extensions/
 * Reads the SillyTavern UI-extension manifest format, not Node server plugins or TavernHelper
 * JSON exports. A separate manifest can be inspected but cannot locate sibling files on Android;
 * use a ZIP containing manifest.json and its local JS entry to import the extension.
 */
object TavernExtensionImporter {
    const val MAX_JS_BYTES = RpTavernImporter.MAX_SOURCE_BYTES
    const val MAX_MANIFEST_BYTES = 64 * 1024
    const val MAX_ZIP_BYTES = 2 * 1024 * 1024
    const val MAX_ZIP_EXPANDED_BYTES = 4 * 1024 * 1024
    const val MAX_ZIP_ENTRY_BYTES = 1024 * 1024
    const val MAX_ZIP_ENTRIES = 64

    fun inspect(input: InputStream, fileName: String): TavernExtensionImportResult {
        val shortName = fileName.substringAfterLast('/').substringAfterLast('\\').take(240)
        return when (shortName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "js" -> {
                val bytes = readBounded(input, MAX_JS_BYTES, "JS 文件 $shortName 超过 ${MAX_JS_BYTES / 1024} KiB 上限")
                inspectSource(shortName.substringBeforeLast('.').ifBlank { "SillyTavern JS" }, null, null,
                    text(bytes), bytes, emptyList(), emptyList())
            }
            "json" -> {
                val bytes = readBounded(input, MAX_MANIFEST_BYTES, "manifest.json 过大")
                inspectManifest(bytes, null, null)
            }
            "zip" -> inspectZip(readBounded(input, MAX_ZIP_BYTES, "ZIP 文件过大"))
            else -> throw IllegalArgumentException("请选择本地 .js、manifest.json 或 ZIP 文件")
        }
    }

    private fun inspectZip(bytes: ByteArray): TavernExtensionImportResult {
        val files = linkedMapOf<String, ByteArray>()
        val seen = hashSetOf<String>()
        var expanded = 0
        var count = 0
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(++count <= MAX_ZIP_ENTRIES) { "ZIP 条目过多" }
                    val path = localPath(if (entry.isDirectory) entry.name.removeSuffix("/") else entry.name)
                    require(seen.add(path.lowercase(Locale.ROOT))) { "ZIP 含重名或大小写冲突路径" }
                    val limit = minOf(MAX_ZIP_ENTRY_BYTES, MAX_ZIP_EXPANDED_BYTES - expanded)
                    require(entry.size < 0 || entry.size <= limit) { "ZIP 解压大小超限" }
                    val entryBytes = readBounded(zip, limit, "ZIP 解压大小超限")
                    expanded += entryBytes.size
                    require(expanded <= MAX_ZIP_EXPANDED_BYTES) { "ZIP 解压大小超限" }
                    if (entry.isDirectory) require(entryBytes.isEmpty()) { "ZIP 目录包含非空数据" }
                    else files[path] = entryBytes
                    zip.closeEntry()
                }
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (_: Exception) {
            throw IllegalArgumentException("ZIP 无法读取或损坏")
        }
        require(count > 0) { "ZIP 为空或格式无效" }
        require(files.keys.none { key -> key.split('/').dropLast(1).runningReduce { a, b -> "$a/$b" }.any { it in files } }) {
            "ZIP 文件与目录路径冲突"
        }
        val manifests = files.keys.filter { it.substringAfterLast('/') == "manifest.json" }
        require(manifests.size == 1) { "ZIP 必须包含且仅包含一个 manifest.json" }
        val manifest = manifests.single()
        require(manifest.count { it == '/' } <= 1) { "manifest.json 必须位于 ZIP 根目录或唯一的外层目录" }
        val prefix = manifest.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        require(files.keys.all { it.startsWith(prefix) }) { "ZIP 含扩展目录外文件" }
        val bytesOfManifest = files.getValue(manifest)
        require(bytesOfManifest.size <= MAX_MANIFEST_BYTES) { "manifest.json 过大" }
        return inspectManifest(bytesOfManifest, files, prefix)
    }

    private fun inspectManifest(
        bytes: ByteArray,
        files: Map<String, ByteArray>?,
        prefix: String?,
    ): TavernExtensionImportResult {
        val manifest = try {
            Json.parseToJsonElement(text(bytes)) as? JsonObject
                ?: throw IllegalArgumentException("manifest.json 必须是 JSON 对象")
        } catch (_: Exception) {
            throw IllegalArgumentException("manifest.json 无法解析")
        }
        val name = readField(manifest, "display_name", 128, required = true)!!
        val author = readField(manifest, "author", 256, required = true)
        val version = readField(manifest, "version", 64)
        val jsPath = localPath(readField(manifest, "js", 240, required = true)!!)
        val reasons = mutableListOf<String>()
        val notices = mutableListOf<String>()
        if (!jsPath.endsWith(".js", ignoreCase = true)) reasons += "仅支持本地独立 .js 入口，不支持 .mjs、TypeScript 或服务器插件"
        fun present(key: String) = hasMaterial(manifest[key])
        if (present("css")) reasons += "CSS／浏览器页面资源"
        if (present("i18n")) reasons += "外置国际化资源"
        if (present("requires") || present("dependencies")) reasons += "必须安装的其他扩展或 Extras 模块"
        if (present("hooks")) reasons += "SillyTavern 扩展安装、启用等生命周期 hooks"
        if (present("generate_interceptor")) reasons += "生成拦截器"
        if (present("main") || present("server") || (manifest["type"] as? JsonPrimitive)?.content == "module") reasons += "Node.js 服务器或模块入口"
        if (present("optional")) notices += "可选依赖不会加载；实际脚本如使用仍可能不兼容。"
        if (present("minimum_client_version")) notices += "不比较 SillyTavern 客户端版本，续演只提供本地 API 子集。"
        if (present("auto_update") || present("homePage")) notices += "自动更新和主页仅作元数据，不访问任何远程地址。"
        if (files == null || prefix == null) {
            reasons += "只收到 manifest.json，没有本地 JS 入口；请打包为 ZIP 后导入"
            return inspectSource(name, author, version, null, bytes, notices, reasons)
        }
        val entryPath = "$prefix$jsPath"
        val sourceBytes = files[entryPath]
        if (sourceBytes == null) {
            reasons += "ZIP 缺少 manifest 指定的 JS 入口"
            return inspectSource(name, author, version, null, bytes, notices, reasons)
        }
        if (sourceBytes.size > MAX_JS_BYTES) {
            reasons += "JS 入口 $jsPath：${sourceBytes.size} 字节，超过 ${MAX_JS_BYTES / 1024} KiB 上限"
            return inspectSource(name, author, version, null, bytes, notices, reasons)
        }
        val unused = files.keys.filter { it != entryPath && it != "${prefix}manifest.json" }
        if (unused.isNotEmpty()) notices += "ZIP 内其余 ${unused.size} 个文件不会提取、执行或作为资源加载。"
        // No filesystem extraction even for supported packages. Only the one JS source survives.
        return inspectSource(name, author, version, text(sourceBytes), sourceBytes, notices, reasons)
    }

    private fun inspectSource(
        name: String,
        author: String?,
        version: String?,
        original: String?,
        fingerprint: ByteArray,
        initialNotices: List<String>,
        initialReasons: List<String>,
    ): TavernExtensionImportResult {
        val reasons = initialReasons.toMutableList()
        val notices = initialNotices.toMutableList()
        val source = original?.takeIf(String::isNotBlank)
        if (original != null && source == null) reasons += "JS 入口为空"
        if (source != null) {
            val scanned = withoutComments(source)
            reasons += incompatibilities(scanned)
            notices += capabilities(scanned)
            if (Regex("""\b(?:async|await|Promise)\b""").containsMatchIn(scanned))
                notices += "支持受限本地 Promise 回调；等待宿主定时器、网络或无限挂起将失败。"
            if (Regex("""\b(?:SillyTavern|TavernHelper|getVariables|eventOn|eventOnce)\b""").containsMatchIn(scanned)) {
                notices += "脚本使用本地兼容 API；仅续演提供的变量、消息、按钮、事件、授权当前预设及只读上下文子集可用。"
            }
        }
        notices += "静态兼容检查不保证运行成功；仅在用户单独启用并确认后由受限运行时执行。"
        return TavernExtensionImportResult(
            identifier = "st-extension:" + sha256(fingerprint),
            name = name.filterNot { it.isISOControl() }.take(128).ifBlank { "SillyTavern JS" },
            author = author,
            version = version,
            source = source.takeIf { reasons.isEmpty() },
            notices = notices.distinct(),
            blockingReasons = reasons.distinct(),
        )
    }

    private fun readField(obj: JsonObject, key: String, maximum: Int, required: Boolean = false): String? {
        val element = obj[key]
        if (element == null || element == JsonNull) {
            require(!required) { "manifest 缺少 $key" }
            return null
        }
        val result = (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        require(result != null && result.length <= maximum && result.none { it.isISOControl() }) { "manifest 的 $key 无效" }
        require(!required || result.isNotBlank()) { "manifest 的 $key 为空" }
        return result.takeIf(String::isNotBlank)
    }

    private fun hasMaterial(value: JsonElement?): Boolean = when (value) {
        null, JsonNull -> false
        is JsonArray -> value.isNotEmpty()
        is JsonObject -> value.isNotEmpty()
        is JsonPrimitive -> if (value.isString) value.content.isNotBlank() else value.content != "false"
    }

    /** Reject path aliases, absolute locations, URI references and traversal before any lookup. */
    private fun localPath(raw: String): String {
        require(raw.isNotEmpty() && raw.length <= 240 && raw == raw.trim() &&
            raw.none { it.isISOControl() || it in "\\:$?#" } &&
            raw.split('/').all { part -> part.isNotBlank() && part == part.trim() && part != "." && part != ".." }
        ) { "扩展包含非本地或不安全路径" }
        return raw
    }

    private fun readBounded(input: InputStream, limit: Int, error: String): ByteArray {
        require(limit >= 0) { error }
        val out = ByteArrayOutputStream(minOf(limit, 8192))
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size() + 1))
            if (n == -1) break
            if (n == 0) {
                val single = input.read()
                if (single == -1) break
                require(out.size() < limit) { error }
                out.write(single)
            } else {
                require(n <= limit - out.size()) { error }
                out.write(buffer, 0, n)
            }
        }
        return out.toByteArray()
    }

    private fun text(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF").also { result ->
                require(result.none { it.isISOControl() && it !in "\n\r\t" }) { "扩展文件含非文本控制字符" }
            }
    } catch (_: Exception) {
        throw IllegalArgumentException("扩展文件必须是有效 UTF-8 文本")
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it) }

    /** Keep string literals (including resource paths/template expressions), skip normal JS comments. */
    private fun withoutComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var quote: Char? = null
        while (i < source.length) {
            val ch = source[i]
            if (quote != null) {
                out.append(ch)
                i++
                if (ch == '\\' && i < source.length) out.append(source[i++])
                else if (ch == quote) quote = null
            } else if (ch == '\'' || ch == '"' || ch == '`') {
                quote = ch
                out.append(ch)
                i++
            } else if (ch == '/' && source.getOrNull(i + 1) == '/') {
                out.append(' ')
                i += 2
                while (i < source.length && source[i] !in "\r\n") i++
            } else if (ch == '/' && source.getOrNull(i + 1) == '*') {
                val end = source.indexOf("*/", i + 2)
                if (end < 0) {
                    out.append(source.substring(i))
                    break
                }
                out.append(' ')
                i = end + 2
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }

    internal fun reviewHelper(source: String): List<String> {
        val scanned = withoutComments(TavernSchemaSource.localize(source))
        // Approved local Helper now supports async callbacks and actual Zod registration.
        val remaining = scanned.replace(Regex("""\b(?:async|await|Promise|registerVariableSchema|registerMvuSchema)\b"""), " ")
        return incompatibilities(remaining).map { "可能不兼容：$it" } + capabilities(scanned)
    }

    private fun capabilities(code: String) = buildList {
        if ("triggerSlash" in code) add("仅同步支持单条本地变量命令及按钮 /qr 草稿，不发送消息。")
        if ("_RENDERED" in code || "_rendered" in code) add("渲染事件仅限聊天列表实际显示的新末条消息，不提供 DOM。")
        if ("getAllVariables" in code || "getChatMessages" in code) add("仅读取当前分支选中版本，历史受 128 条和 128 KiB 限制。")
        if (Regex("""\b(?:getPreset|getLoadedPresetName|getPresetNames|replacePreset|updatePresetWith|updatePreset|setPreset)\b""").containsMatchIn(code))
            add("当前预设接口需脚本单独授权；仅支持 in_use 的提示词、启用、顺序、内容与位置，修改随当前会话持久保存，不授予模型设置或其他预设权限。")
    }

    private fun incompatibilities(code: String) = buildList {
        unsupported.forEach { (pattern, label) -> if (pattern.containsMatchIn(code)) add(label) }
        val calls = Regex("""\btriggerSlash\s*\(\s*['"\x60]\s*/([\w-]+)""")
        for (match in calls.findAll(code)) {
            if (!localCommand.matches(match.groupValues[1])) {
                add("未授权的 Slash 命令")
                break
            }
        }
        if (Regex("""\b(?:tavern_events|eventTypes|event_types)\s*\.\s*([A-Z_]+)\b""")
                .findAll(code).any { it.groupValues[1] !in supportedEvents }) add("依赖未接入的宿主事件")
    }

    private val localCommand = Regex("""qr|(?:get|set|inc|dec|flush)(?:global)?var""", RegexOption.IGNORE_CASE)
    private val supportedEvents = setOf(
        "APP_READY", "MESSAGE_RECEIVED", "MESSAGE_SENT", "MESSAGE_EDITED", "MESSAGE_UPDATED",
        "MESSAGE_SWIPED", "MESSAGE_DELETED", "CHAT_CHANGED", "USER_MESSAGE_RENDERED", "CHARACTER_MESSAGE_RENDERED",
    )

    // Conservative feature screening (not a JavaScript parser). The runtime has no browser,
    // network, native/Node/module loader or arbitrary filesystem bridges regardless of this scan.
    private val unsupported = listOf(
        Regex("""\bimport\b\s*(?:\(|\.|['"{*]|[A-Za-z_$])|\bexport\b\s*(?:default|const|let|var|function|class|\{|\*)""") to "ES module 静态/动态导入导出；请提供独立脚本",
        Regex("""\brequire\s*\(|\bmodule\s*\.\s*exports\b|\bexports\s*\.|\b(?:process|Buffer|__dirname|__filename)\b""") to "Node.js／CommonJS 依赖",
        Regex("""\b(?:document|navigator|location|history|localStorage|sessionStorage|indexedDB|HTMLElement|MutationObserver|ResizeObserver|DOMParser|addEventListener|removeEventListener)\b|(?:\bjQuery|\$)\s*\((?!\s*(?:function\b|\(\s*\)\s*=>|[a-zA-Z_]\w*\s*\)))|\bwindow\b(?!\s*\.\s*(?:SillyTavern|TavernHelper)\b)""") to "浏览器 DOM、存储或 jQuery API",
        Regex("""\b(?:setChatMessages|createChatMessages|deleteChatMessages|eventEmit|eventEmitAndWait|registerVariableSchema|replaceScriptInfo)\s*\(|\binclude_swipes\s*:\s*true""") to "改写消息、未选版本或未实现的宿主接口",
        Regex("""\b(?:fetch|XMLHttpRequest|WebSocket|EventSource|Worker|SharedWorker|ServiceWorker|importScripts|sendBeacon)\b""") to "网络、远程资源或浏览器 Worker",
        Regex("""\b(?:setTimeout|setInterval|requestAnimationFrame|clearTimeout|clearInterval|cancelAnimationFrame)\b""") to "异步宿主定时器",
        Regex("""\beval\s*\(|\b(?:new\s+Function|WebAssembly)\b""") to "动态代码生成或 WebAssembly",
        Regex("""\b(?:loadPreset|createPreset|createOrReplacePreset|deletePreset|renamePreset)\s*\(""") to "其他命名或全局预设管理未授权",
        Regex("""\b(?:generateRaw|generateQuietPrompt|sendMessage|sendSystemMessage|renderExtensionTemplate(?:Async)?|getRequestHeaders|saveSettingsDebounced|saveChat|extensionSettings|extension_settings|SlashCommand|SlashCommandParser|executeSlashCommands|callGenericPopup|registerFunctionTool|unregisterFunctionTool|registerMacro|unregisterMacro|loadWorldInfo|saveWorldInfo)\b""") to "未实现的 SillyTavern 客户端生成、UI、设置、工具或资源 API",
        Regex("""['"][^'"\r\n]+\.(?:css|html|wasm|mjs|json)(?:[?#][^'"\r\n]*)?['"]""") to "引用外置样式、模板或数据资源",
    )
}
