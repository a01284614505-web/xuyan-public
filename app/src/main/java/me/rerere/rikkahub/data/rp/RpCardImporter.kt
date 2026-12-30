package me.rerere.rikkahub.data.rp

import java.io.InputStream
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import java.util.Base64
import java.util.zip.CRC32
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Local data parser. No image decoding, network access, script execution or unbounded reads. */
object RpCardImporter {
    // The PNG container is streamed (CRC only, never inflate pixels); metadata has
    // its own heap budget. This matches the existing standalone world JSON budget.
    const val MAX_FILE_BYTES = 128 * 1024 * 1024
    const val MAX_JSON_BYTES = 8 * 1024 * 1024
    private const val MAX_ENCODED_BYTES = ((MAX_JSON_BYTES + 2) / 3) * 4
    private const val MAX_PNG_CHUNKS = 65536
    private val pngSignature = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)

    fun readBounded(stream: InputStream, limit: Int = MAX_JSON_BYTES, checkCancelled: () -> Unit = {}): ByteArray {
        val result = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            checkCancelled()
            val count = stream.read(buffer)
            if (count < 0) break
            if (count == 0) {
                val one = stream.read()
                if (one < 0) break
                require(result.size() < limit) { "文件超过大小限制（${limit / 1024} KiB）" }
                result.write(one)
            } else {
                require(count <= limit - result.size()) { "文件超过大小限制（${limit / 1024} KiB）" }
                result.write(buffer, 0, count)
            }
        }
        return result.toByteArray()
    }

    internal data class Document(val root: JsonObject, val isPng: Boolean)

    fun importCard(bytes: ByteArray): RpCharacterCard = importCard(ByteArrayInputStream(bytes))
    fun importCard(input: InputStream, checkCancelled: () -> Unit = {}): RpCharacterCard =
        importRoot(parseRoot(input, checkCancelled))

    internal fun parseRoot(bytes: ByteArray): JsonObject = parseRoot(ByteArrayInputStream(bytes))
    internal fun parseRoot(input: InputStream, checkCancelled: () -> Unit = {}): JsonObject =
        parseDocument(input, checkCancelled).root

    /** Caller owns the stream. Sniff the content, not filename/MIME. */
    internal fun parseDocument(
        input: InputStream,
        checkCancelled: () -> Unit = {},
        pngCopy: (() -> OutputStream)? = null,
    ): Document {
        val stream = BufferedInputStream(input)
        stream.mark(pngSignature.size)
        val prefix = ByteArray(pngSignature.size)
        var length = 0
        while (length < prefix.size) {
            checkCancelled()
            val next = stream.read()
            if (next < 0) break
            prefix[length++] = next.toByte()
        }
        require(length > 0) { "角色卡文件为空" }
        val isPng = length == prefix.size && prefix.contentEquals(pngSignature)
        val text = if (isPng) {
            try {
                if (pngCopy == null) pngText(DataInputStream(stream), checkCancelled)
                else pngCopy().use { copy ->
                    copy.write(prefix)
                    // Only the assistant-background route requests this optional disk
                    // copy. The exact CRC-validated bytes are captured, never reread.
                    val tee = object : FilterInputStream(stream) {
                        override fun read(): Int = super.read().also { if (it >= 0) copy.write(it) }
                        override fun read(b: ByteArray, off: Int, len: Int): Int =
                            super.read(b, off, len).also { if (it > 0) copy.write(b, off, it) }
                    }
                    pngText(DataInputStream(tee), checkCancelled)
                }
            } catch (e: EOFException) {
                throw IllegalArgumentException("PNG 块截断或缺少结束块", e)
            }
        } else {
            stream.reset()
            decodeMetadata(readBounded(stream, MAX_JSON_BYTES, checkCancelled))
        }
        checkCancelled()
        val root = try {
            RpImportPreflight.parse(text, limit = MAX_JSON_BYTES) as? JsonObject ?: error("角色卡必须是 JSON 对象")
        } catch (e: kotlinx.serialization.SerializationException) {
            throw IllegalArgumentException("角色卡 JSON 格式错误", e)
        }
        checkCancelled()
        return Document(root, isPng)
    }

    private fun decodeMetadata(bytes: ByteArray): String {
        require(bytes.size <= MAX_JSON_BYTES) { "角色卡 JSON 超过 8 MiB 数据预算" }
        return try {
            bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("角色卡元数据不是有效 UTF-8", e)
        }
    }

    internal fun importRoot(root: JsonObject): RpCharacterCard {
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
            warnings += "角色 system_prompt / post_history_instructions 已保留；覆盖语义需在角色页分别确认启用，并预览实际发送。"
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
        val redacted = RpImporter.redact(root) as JsonObject
        val retained = (data["character_book"] as? JsonObject)?.let { book ->
            val safeBook = WorldImporter.redactedSource(book)
            if (data === root) JsonObject(redacted + ("character_book" to safeBook))
            else JsonObject(redacted + ("data" to JsonObject(
                ((redacted["data"] as? JsonObject) ?: JsonObject(emptyMap())) + ("character_book" to safeBook),
            )))
        } ?: redacted
        require(retained.toString().encodeToByteArray().size <= MAX_JSON_BYTES) {
            "角色卡保留数据超过 8 MiB 预算"
        }
        return RpCharacterCard(
            version = version,
            profile = RpProfile(character = data.string("name"), description = data.string("description"), personality = data.string("personality"), scenario = data.string("scenario"), persona = data.string("persona")),
            firstMessage = data.string("first_mes"),
            alternateGreetings = greetings,
            examples = data.string("mes_example"),
            source = retained,
            warnings = warnings + "源 JSON 保留未知字段；凭据字段按预设相同规则过滤，不执行资源中的指令。",
        )
    }

    /** Read and validate every PNG chunk, retaining only bounded chara/ccv3 text. */
    private fun pngText(input: DataInputStream, checkCancelled: () -> Unit): String {
        var used = pngSignature.size.toLong()
        var chunks = 0
        var headerSeen = false
        val seen = mutableSetOf<String>()
        var selected: String? = null
        var haveCcv3 = false
        val scratch = ByteArray(32 * 1024)
        while (true) {
            checkCancelled()
            require(++chunks <= MAX_PNG_CHUNKS) { "PNG 块数超过安全处理预算" }
            val count = input.readInt().toLong() and 0xffffffffL
            require(count <= Int.MAX_VALUE && count <= MAX_FILE_BYTES.toLong() - used - 12L) {
                "PNG 块长度错误或容器超过 128 MiB 流式读取预算"
            }
            used += 12L + count
            val typeBytes = ByteArray(4)
            input.readFully(typeBytes)
            require(typeBytes.all { it.toInt() in 65..90 || it.toInt() in 97..122 }) { "PNG 块类型无效" }
            val type = typeBytes.toString(Charsets.ISO_8859_1)
            require(headerSeen || (type == "IHDR" && count == 13L)) { "PNG 缺少有效首部" }
            if (type == "IHDR") {
                require(!headerSeen && count == 13L) { "PNG 首部重复或长度错误" }
                headerSeen = true
            }
            if (type == "IEND") require(count == 0L) { "PNG 结束块长度错误" }
            val crc = CRC32().apply { update(typeBytes, 0, typeBytes.size) }
            var remaining = count.toInt()
            var metadata: Pair<String, ByteArray>? = null
            fun consume(buffer: ByteArray, offset: Int, size: Int) {
                require(size in 0..remaining)
                var pos = offset
                var left = size
                while (left > 0) {
                    checkCancelled()
                    val n = minOf(left, scratch.size)
                    input.readFully(buffer, pos, n)
                    crc.update(buffer, pos, n)
                    remaining -= n
                    pos += n
                    left -= n
                }
            }
            if (type == "IHDR") {
                val header = ByteArray(13)
                consume(header, 0, header.size)
                val dimensions = DataInputStream(ByteArrayInputStream(header))
                require(dimensions.readInt() > 0 && dimensions.readInt() > 0) { "PNG 图片尺寸无效" }
                val bits = dimensions.readUnsignedByte()
                val color = dimensions.readUnsignedByte()
                val validBits = when (color) {
                    0 -> bits in setOf(1, 2, 4, 8, 16)
                    2, 4, 6 -> bits == 8 || bits == 16
                    3 -> bits in setOf(1, 2, 4, 8)
                    else -> false
                }
                require(validBits && dimensions.readUnsignedByte() == 0 &&
                    dimensions.readUnsignedByte() == 0 && dimensions.readUnsignedByte() in 0..1) {
                    "PNG 首部格式无效"
                }
            } else if (type == "tEXt" && remaining > 0) {
                // PNG keyword length is at most 79. Scan only its bounded prefix;
                // unrelated text/images are checked and discarded, not buffered.
                val prefix = ByteArray(minOf(remaining, 80))
                consume(prefix, 0, prefix.size)
                val zero = prefix.indexOf(0.toByte())
                val key = if (zero > 0) prefix.copyOfRange(0, zero).toString(Charsets.ISO_8859_1) else ""
                if (key == "chara" || key == "ccv3") {
                    require(seen.add(key)) { "PNG 存在重复角色元数据" }
                    val saved = prefix.size - zero - 1
                    val encodedSize = saved.toLong() + remaining
                    require(encodedSize in 1L..MAX_ENCODED_BYTES.toLong()) { "PNG 角色元数据超过 8 MiB 解码预算" }
                    val encoded = ByteArray(encodedSize.toInt())
                    prefix.copyInto(encoded, 0, zero + 1)
                    consume(encoded, saved, remaining)
                    metadata = key to encoded
                }
            }
            while (remaining > 0) consume(scratch, 0, minOf(remaining, scratch.size))
            require(crc.value == (input.readInt().toLong() and 0xffffffffL)) { "PNG 校验失败" }
            metadata?.let { (key, encoded) ->
                checkCancelled()
                val decoded = try {
                    Base64.getDecoder().decode(encoded)
                } catch (e: IllegalArgumentException) {
                    throw IllegalArgumentException("PNG 角色数据 Base64 错误", e)
                }
                val text = decodeMetadata(decoded)
                if (key == "ccv3" || !haveCcv3) selected = text
                if (key == "ccv3") haveCcv3 = true
            }
            if (type == "IEND") {
                require(input.read() < 0) { "PNG 结束块后含多余数据" }
                break
            }
        }
        return selected ?: error("PNG 缺少 chara/ccv3 tEXt 角色数据；压缩文本/iTXt 暂不支持")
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
