package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

private const val EMPTY_ORDER_WARNING = "当前预设顺序方案没有启用且存在的条目；导入后不会发送预设提示词，请检查启用开关与方案。"

// An import snapshot can outlive edits and order switches. Re-evaluate only this derived warning.
internal fun RpPreset.currentImportWarnings(): List<String> {
    val fixed = importWarnings - EMPTY_ORDER_WARNING
    val active = orders.find { it.id == selectedOrder } ?: return fixed
    val ids = entries.mapTo(hashSetOf()) { it.identifier }
    return if (active.items.any { it.enabled && it.identifier in ids }) fixed else fixed + EMPTY_ORDER_WARNING
}

/** Parses data only. Does not evaluate extensions, follow URLs, or apply sampling/provider settings. */
object RpImporter {
    const val MAX_BYTES = 8 * 1024 * 1024
    // Smaller standalone extension JSON retains its independent input budget.
    const val MAX_SMALL_RESOURCE_BYTES = 2 * 1024 * 1024
    private val credential = Regex("(?i)(.*(api[_-]?key|secret|password|authorization|credential|cookie).*|key|token|.*[_-](key|token)|access[_-]?token|refresh[_-]?token)")

    fun importPreset(text: String): RpPreset {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "预设 JSON 超过 8 MiB 数据预算" }
        val root = RpImportPreflight.parse(text, limit = MAX_BYTES) as? JsonObject ?: error("预设必须是 JSON 对象")
        return importParsedPreset(root)
    }

    /** Only accept a root already checked by the bounded, duplicate-aware parser. */
    internal fun importParsedPreset(root: JsonObject): RpPreset {
        require(root.toString().toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "预设 JSON 超过 8 MiB 数据预算" }
        val warnings = mutableListOf<String>()
        val prompts = root["prompts"] as? JsonArray ?: error("缺少 prompts 数组")
        require(prompts.size <= 2000) { "条目不能超过 2000 条" }
        val entries = prompts.map { value ->
            val p = value as? JsonObject ?: error("prompts 条目必须是对象")
            val id = p.text("identifier") ?: error("条目缺少 identifier")
            require(id.isNotBlank()) { "identifier 不能为空" }
            val implemented = setOf("identifier", "name", "role", "content", "marker", "enabled", "injection_position", "injection_depth", "injection_order", "injection_trigger", "forbid_overrides")
            val unsupported = p.keys - implemented
            if (unsupported.isNotEmpty()) warnings += "$id：未应用字段 ${unsupported.joinToString()}（保留在源数据）"
            val triggers = p["injection_trigger"]
            require(triggers == null || triggers is JsonArray) { "$id：injection_trigger 必须是数组" }
            if (triggers is JsonArray && triggers.isNotEmpty()) {
                warnings += "$id：非空 injection_trigger 已保留在源数据；触发语义尚未实现，运行时暂不注入此条目"
            }
            RpEntry(
                identifier = id,
                name = p.text("name") ?: id,
                role = p.text("role") ?: "system",
                content = p.text("content") ?: "",
                marker = p.bool("marker"),
                position = p.integer("injection_position", 0),
                depth = p.integer("injection_depth", 4),
                injectionOrder = p.integer("injection_order", 100),
                hasTriggers = (triggers as? JsonArray)?.isNotEmpty() == true,
                forbidOverrides = p.bool("forbid_overrides"),
            )
        }
        val triggered = entries.count { it.hasTriggers }
        if (triggered > 0) warnings.add(0, "$triggered 条包含非空 injection_trigger：已保留但不按触发语义执行；即使开启也暂不注入请求")
        require(entries.map { it.identifier }.distinct().size == entries.size) { "存在重复 identifier，无法安全匹配" }
        val knownIdentifiers = entries.mapTo(hashSetOf()) { it.identifier }
        val orderData = root["prompt_order"]
        require(orderData == null || orderData is JsonArray) { "prompt_order 必须是数组" }
        val orders = (orderData as? JsonArray)?.mapIndexed { index, value ->
            val p = value as? JsonObject ?: error("顺序方案必须是对象")
            val id = p.orderId("character_id") ?: "方案${index + 1}"
            val extra = p.keys - setOf("character_id", "order")
            if (extra.isNotEmpty()) warnings += "方案 $id：未应用字段 ${extra.joinToString()}（保留在源数据）"
            val items = (p["order"] as? JsonArray ?: error("方案缺少 order 数组")).map { item ->
                val ref = item as? JsonObject ?: error("顺序条目必须是对象")
                val refExtra = ref.keys - setOf("identifier", "enabled")
                if (refExtra.isNotEmpty()) warnings += "方案 $id 的引用：未应用字段 ${refExtra.joinToString()}"
                RpOrderItem(ref.text("identifier") ?: error("顺序条目缺少 identifier"), ref.bool("enabled"))
            }
            require(items.map { it.identifier }.distinct().size == items.size) { "方案 $id 存在重复引用" }
            items.filter { ref -> ref.identifier !in knownIdentifiers }.forEach {
                warnings += "方案 $id 引用了不存在的条目：${it.identifier}（跳过）"
            }
            RpOrder(id, items)
        }.orEmpty().ifEmpty {
            warnings += "没有顺序方案：使用 prompts 顺序与条目 enabled 开关"
            listOf(RpOrder("prompts", prompts.mapIndexed { i, value ->
                RpOrderItem(entries[i].identifier, (value as JsonObject).bool("enabled"))
            }))
        }
        require(orders.map { it.id }.distinct().size == orders.size) { "顺序方案 ID 重复" }
        val selected = when {
            orders.any { it.id == "100001" } -> "100001"
            orders.size == 1 -> orders.single().id
            else -> null
        }
        if (selected == null) warnings += "存在多个顺序方案，请选择后启用；未合并方案"
        if (orders.size > 1 && selected == "100001") warnings += "按 Chat Completion 语义选择 100001；可手动切换"
        val topMetadata = root.keys - setOf("prompts", "prompt_order", "new_chat_prompt", "new_example_chat_prompt",
            "wi_format", "scenario_format", "personality_format", "extensions")
        if (topMetadata.isNotEmpty()) warnings += "顶层未应用字段：${topMetadata.joinToString()}"
        if (root["extensions"] != null) warnings += "extensions 已保留为数据；导入时不执行。请在扩展页确认规则和互动权限"
        warnings += "采样参数需在扩展页手动开启；模型、URL 和上下文上限继续使用本地配置；密钥字段已过滤"
        val preset = RpPreset(entries, orders, selected, redact(root) as JsonObject, warnings)
        return preset.copy(importWarnings = preset.currentImportWarnings())
    }

    internal fun redact(value: JsonElement, depth: Int = 0): JsonElement {
        require(depth <= 64) { "JSON 嵌套过深（最多 64 层）" }
        return when (value) {
            is JsonObject -> JsonObject(value.filterKeys { !credential.matches(it) }.mapValues { (name, child) ->
                // Standalone ST world files call their keyword list "key". Preserve only a
                // bounded list of strings in a world row, never a scalar key or nested secret.
                if (depth == 0 && name == "entries" && child is JsonObject) {
                    JsonObject(child.filterKeys { !credential.matches(it) }.mapValues { (_, raw) ->
                        val row = raw as? JsonObject
                        val keys = row?.get("key") as? JsonArray
                        val clean = redact(raw, depth + 2)
                        if (clean is JsonObject && row != null && "uid" in row && "content" in row &&
                            "keys" !in row && keys != null && keys.size <= 16 &&
                            keys.all { it is JsonPrimitive && it.isString && it.content.length <= 80 }
                        ) JsonObject(clean + ("keys" to keys)) else clean
                    })
                } else redact(child, depth + 1)
            })
            is JsonArray -> JsonArray(value.map { redact(it, depth + 1) })
            else -> value
        }
    }

    /** A stitched or malformed resource must not be silently converted to an empty prompt. */
    private fun JsonObject.text(key: String): String? {
        val value = get(key) ?: return null
        return (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: error("$key 应当是字符串")
    }

    // Standard ST character_id can be a number (e.g. 100001) or a named scheme.
    private fun JsonObject.orderId(key: String): String? {
        val value = get(key) ?: return null
        val id = (value as? JsonPrimitive)?.takeIf { it.isString || it.longOrNull != null }?.contentOrNull
            ?: error("$key 应当是字符串或整数")
        require(id.isNotBlank()) { "$key 不能为空" }
        return id
    }

    private fun JsonObject.bool(key: String): Boolean {
        val value = get(key) ?: return false
        return (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
            ?: error("$key 应当是布尔值")
    }
    private fun JsonObject.integer(key: String, default: Int): Int {
        val value = get(key) ?: return default
        return (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
            ?: error("$key 应当是整数")
    }
}
