package me.rerere.rikkahub.data.rp

import java.io.InputStream
import java.util.Base64
import java.util.zip.CRC32
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Local data parser. No image decoding, network access, script execution or unbounded reads. */
object RpCardImporter {
    const val MAX_FILE_BYTES = 8 * 1024 * 1024
    private const val MAX_JSON_BYTES = 2 * 1024 * 1024
    private val pngSignature = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)

    fun readBounded(stream: InputStream, limit: Int = MAX_FILE_BYTES): ByteArray {
        val result = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(result.size() + count <= limit) { "文件超过大小限制（${limit / 1024} KiB）" }
            result.write(buffer, 0, count)
        }
        return result.toByteArray()
    }

    fun importCard(bytes: ByteArray): RpCharacterCard {
        require(bytes.isNotEmpty()) { "角色卡文件为空" }
        require(bytes.size <= MAX_FILE_BYTES) { "角色卡文件不能超过 8 MiB" }
        val text = if (bytes.take(8).toByteArray().contentEquals(pngSignature)) pngText(bytes) else {
            require(bytes.size <= MAX_JSON_BYTES) { "角色卡 JSON 不能超过 2 MiB" }
            bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        }
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject ?: error("角色卡必须是 JSON 对象")
        } catch (e: kotlinx.serialization.SerializationException) {
            error("角色卡 JSON 格式错误")
        }
        val spec = root.string("spec")
        val version = when (spec) {
            "chara_card_v2", "chara_card_v3" -> root.string("spec_version").also {
                require(it.substringBefore('.') == (if (spec == "chara_card_v2") "2" else "3")) { "角色卡版本与 spec 不匹配" }
            }
            "" -> "1 (legacy)"
            else -> error("不支持的角色卡 spec：$spec")
        }
        val data = if (spec.isBlank()) {
            (root["data"] as? JsonObject)?.takeIf { it.string("name").isNotBlank() } ?: root
        } else root["data"] as? JsonObject ?: error("角色卡缺少 data 对象")
        require(data.string("name").isNotBlank()) { "角色卡缺少非空 name；请选择角色卡而非预设 JSON" }
        val warnings = mutableListOf("仅支持基础角色卡；不宣称大型世界卡兼容。PNG 图像未用作头像，角色 JSON 元数据保留在本地快照。")
        val extensions = data["extensions"] as? JsonObject
        if (data["character_book"] != null || extensions?.get("world") != null) warnings += "世界书需单独确认绑定，外部引用不会自动读取。"
        if (extensions != null && extensions.isNotEmpty()) warnings += "依赖缺失：extensions（局部正则、脚本、变量及插件）不执行；未知字段保留，需人工检查。"
        if (data.string("system_prompt").isNotBlank() || data.string("post_history_instructions").isNotBlank()) {
            warnings += "依赖缺失：角色 system_prompt / post_history_instructions 覆盖语义尚未实现，保留但未应用；请手动配置独立预设并预览请求。"
        }
        if (extensions?.get("depth_prompt") != null || data["depth_prompt"] != null) warnings += "依赖缺失：角色深度注 depth_prompt 保留但未应用。"
        val known = setOf("name", "description", "personality", "scenario", "persona", "first_mes", "alternate_greetings", "mes_example", "system_prompt", "post_history_instructions", "character_book", "extensions", "creator_notes", "tags", "creator", "character_version")
        if (spec.isNotBlank() && (root.keys - setOf("spec", "spec_version", "data")).isNotEmpty()) warnings += "卡片封装的未知字段保留，未应用"
        val greetings = when {
            data["alternate_greetings"] != null -> data.strings("alternate_greetings")
            data["alternateGreetings"] != null -> data.strings("alternateGreetings")
            else -> root.strings("alternate_greetings")
        }
        require(greetings.size <= 128) { "备选开场不能超过 128 条" }
        val openingTexts = listOf(data.string("first_mes")) + greetings
        val unsupportedOpeningMacros = openingTexts.flatMap { Regex("\\{\\{([^{}]+)\\}\\}").findAll(it).map { match -> match.groupValues[1] }.toList() }
            .filter { it.lowercase() !in setOf("user", "char") }.distinct()
        if (unsupportedOpeningMacros.isNotEmpty()) warnings += "依赖缺失：开场仅展开 user/char，其他宏保留原文：${unsupportedOpeningMacros.joinToString()}"
        if (listOf("description", "personality", "scenario", "first_mes", "mes_example").all { data.string(it).isBlank() }) warnings += "基础资料、主开场与示例均为空，请补充后预览请求。"
        val extra = data.keys - known
        if (extra.isNotEmpty()) warnings += "未应用字段（保留）：${extra.joinToString()}"
        return RpCharacterCard(
            version = version,
            profile = RpProfile(character = data.string("name"), description = data.string("description"), personality = data.string("personality"), scenario = data.string("scenario"), persona = data.string("persona")),
            firstMessage = data.string("first_mes"),
            alternateGreetings = greetings,
            examples = data.string("mes_example"),
            source = RpImporter.redact(root) as JsonObject,
            warnings = warnings + "源 JSON 保留未知字段；凭据字段按预设相同规则过滤，不执行资源中的指令。",
        )
    }

    private fun pngText(bytes: ByteArray): String {
        var offset = 8
        val candidates = mutableMapOf<String, String>()
        var ended = false
        var headerSeen = false
        while (offset < bytes.size) {
            require(bytes.size - offset >= 12) { "PNG 块截断" }
            fun uint(at: Int): Long = (0..3).fold(0L) { n, i -> (n shl 8) or (bytes[at + i].toLong() and 255) }
            val length = uint(offset)
            require(length <= bytes.size - offset - 12L) { "PNG 块长度错误" }
            val count = length.toInt()
            val type = bytes.copyOfRange(offset + 4, offset + 8).toString(Charsets.ISO_8859_1)
            require(headerSeen || (type == "IHDR" && count == 13)) { "PNG 缺少有效首部" }
            if (type == "IHDR") {
                require(!headerSeen && count == 13) { "PNG 首部重复或长度错误" }
                headerSeen = true
            }
            if (type == "IEND") require(count == 0) { "PNG 结束块长度错误" }
            val start = offset + 8
            val crc = CRC32().apply { update(bytes, offset + 4, count + 4) }.value
            require(crc == uint(start + count)) { "PNG 校验失败" }
            if (type == "tEXt") {
                val separator = (start until start + count).firstOrNull { bytes[it] == 0.toByte() }
                if (separator != null) {
                    val key = bytes.copyOfRange(start, separator).toString(Charsets.ISO_8859_1)
                    if (key == "chara" || key == "ccv3") {
                        require(key !in candidates) { "PNG 存在重复角色元数据" }
                        require(count <= MAX_JSON_BYTES * 4 / 3 + 128) { "PNG 角色数据过大" }
                        val encoded = bytes.copyOfRange(separator + 1, start + count).toString(Charsets.US_ASCII)
                        val decoded = try { Base64.getDecoder().decode(encoded) } catch (e: IllegalArgumentException) { error("PNG 角色数据 Base64 错误") }
                        require(decoded.size <= MAX_JSON_BYTES) { "PNG 角色 JSON 不能超过 2 MiB" }
                        candidates[key] = decoded.decodeToString(throwOnInvalidSequence = true)
                    }
                }
            }
            offset = start + count + 4
            if (type == "IEND") { ended = true; break }
        }
        require(ended && offset == bytes.size) { "PNG 缺少结束块或含多余数据" }
        return candidates["ccv3"] ?: candidates["chara"] ?: error("PNG 缺少 chara/ccv3 tEXt 角色数据；压缩文本/iTXt 暂不支持")
    }

    private fun JsonObject.string(key: String): String {
        val value = get(key) ?: return ""
        require(value is JsonPrimitive && value.isString) { "$key 必须是字符串" }
        return value.contentOrNull.orEmpty()
    }

    private fun JsonObject.strings(key: String): List<String> {
        val value = get(key)?.takeUnless { it is kotlinx.serialization.json.JsonNull } ?: return emptyList()
        require(value is JsonArray) { "$key 必须是数组" }
        return value.map {
            require(it is JsonPrimitive && it.isString) { "$key 条目必须是字符串" }
            it.content
        }
    }
}
