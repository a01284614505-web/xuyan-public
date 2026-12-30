package me.rerere.rikkahub.data.rp

import kotlinx.serialization.json.*

/**
 * Conversation-local adapter for the Tavern Helper PresetPrompt contract.
 * It projects the current selected order, never provider credentials, other presets,
 * extension source code or global settings. Mutations are data-only, validate against
 * the same saved snapshot and preserve original metadata/other order definitions.
 */
internal object TavernPresetBridge {
    const val MAX_SNAPSHOT_BYTES = 1_000_000
    const val MAX_PATCH_BYTES = 220_000
    private const val MAX_ENTRIES = 2_000
    private val placeholders = setOf("worldInfoBefore", "worldInfoAfter", "personaDescription",
        "charDescription", "charPersonality", "scenario", "dialogueExamples", "chatHistory")
    private val reserved = setOf("__proto__", "prototype", "constructor")
    private val settingKeys = setOf("temperature", "frequency_penalty", "presence_penalty", "top_p",
        "repetition_penalty", "min_p", "top_k", "top_a", "seed", "squash_system_messages")
    private fun bytes(value: JsonElement) = value.toString().encodeToByteArray().size

    fun pageSnapshot(config: RpConfig, conversationId: String): JsonObject? =
        if (conversationId.isNotBlank() && config.enabled && config.extensions.interactiveHtml &&
            config.extensions.tavernPagePresetConversation == conversationId)
            snapshot(config.preset ?: basicRpPreset())
        else null

    fun snapshot(preset: RpPreset): JsonObject {
        val order = preset.orders.singleOrNull { it.id == preset.selectedOrder } ?: error("请先选择有效且唯一的当前预设顺序")
        require(preset.entries.size <= MAX_ENTRIES) { "预设条目超过支持范围" }
        val byId = preset.entries.associateBy { it.identifier }
        require(byId.size == preset.entries.size && order.items.map { it.identifier }.toSet().size == order.items.size) { "当前预设条目或顺序包含重复 ID" }
        val active = order.items.mapNotNull { item -> byId[item.identifier]?.let { it to item.enabled } }
        val activeIds = active.mapTo(hashSetOf()) { it.first.identifier }
        val raw = rawPrompts(preset)
        fun row(entry: RpEntry, enabled: Boolean) = buildJsonObject {
            put("id", entry.identifier); put("name", entry.name); put("enabled", enabled); put("role", entry.role)
            put("position", buildJsonObject {
                when (entry.position) {
                    0 -> put("type", "relative")
                    1 -> { put("type", "in_chat"); put("depth", entry.depth); put("order", entry.injectionOrder) }
                    else -> put("type", "unsupported")
                }
            })
            if (!entry.marker) put("content", entry.content)
            // This field is inert user-owned per-prompt metadata, not extension code.
            (raw[entry.identifier]?.get("extra") as? JsonObject)?.let { put("extra", RpImporter.redact(it)) }
        }
        return buildJsonObject {
            put("prompts", JsonArray(active.map { (entry, enabled) -> row(entry, enabled) }))
            put("prompts_unused", JsonArray(preset.entries.filterNot { it.identifier in activeIds }.map { row(it, false) }))
            // Existing numeric sampling is readable but not granted write authority.
            put("settings", JsonObject(preset.source.filter { (key, value) ->
                key in settingKeys && value is JsonPrimitive && !value.isString && value.doubleOrNull?.isFinite() != false
            }))
            put("extensions", JsonObject(emptyMap()))
        }.also { require(bytes(it) <= MAX_SNAPSHOT_BYTES) { "当前预设投影超过 1 MB，无法安全载入脚本" } }
    }

    private fun rawPrompts(preset: RpPreset): Map<String, JsonObject> =
        (preset.source["prompts"] as? JsonArray).orEmpty().mapNotNull { raw ->
            val obj = raw as? JsonObject ?: return@mapNotNull null
            (obj["identifier"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { it to obj }
        }.toMap()

    /**
     * Patch contains only the changed definitions/order, not a full large prompt set.
     * Removing a prompt referenced by another order is rejected; only this selected order
     * can be changed. Known imported flags (marker, triggers, forbidOverrides) and unrelated
     * raw source metadata cannot be forged by a plugin.
     */
    fun apply(preset: RpPreset, patch: JsonObject): RpPreset {
        require(patch.isNotEmpty() && patch.keys.all { it in setOf("order", "entries", "remove") } &&
            bytes(patch) <= MAX_PATCH_BYTES) { "预设修改格式无效或超过 220 KB" }
        val currentOrder = preset.orders.firstOrNull { it.id == preset.selectedOrder } ?: error("当前预设顺序未选择")
        val before = preset.entries.associateBy { it.identifier }
        require(before.size == preset.entries.size && before.size <= MAX_ENTRIES)
        val raw = rawPrompts(preset)
        fun array(name: String): JsonArray? = patch[name]?.let { it as? JsonArray ?: error("$name 应为数组") }
            ?.also { require(it.size <= MAX_ENTRIES) }
        fun str(obj: JsonObject, field: String): String = (obj[field] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: error("$field 应为字符串")
        fun id(value: String): String = value.also {
            require(it.length in 1..256 && it !in reserved && it.none(Char::isISOControl)) { "提示词 ID 无效" }
        }
        val remove = array("remove").orEmpty().map {
            id((it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content ?: error("移除 ID 无效"))
        }.also { require(it.distinct().size == it.size && it.all(before::containsKey)) }
        require(preset.orders.filter { it.id != currentOrder.id }.none { order -> order.items.any { it.identifier in remove } }) {
            "该提示词也被另一顺序引用；请仅从当前顺序移除，而不是删除定义"
        }
        val changed = linkedMapOf<String, RpEntry>()
        val extra = linkedMapOf<String, JsonObject?>()
        array("entries").orEmpty().forEach { item ->
            val obj = item as? JsonObject ?: error("提示词定义无效")
            require(obj.keys.all { it in setOf("id", "name", "role", "position", "content", "extra", "enabled") })
            val identifier = id(str(obj, "id"))
            require(identifier !in changed && identifier !in remove) { "重复或冲突的提示词修改：$identifier" }
            val old = before[identifier]
            val marker = old?.marker ?: (identifier in placeholders)
            val name = str(obj, "name").also { require(it.length <= 512 && it.none(Char::isISOControl)) }
            val role = str(obj, "role").also { require(it in setOf("system", "user", "assistant")) }
            val position = obj["position"] as? JsonObject ?: if (obj["position"] == null &&
                identifier in setOf("main", "nsfw", "jailbreak", "enhanceDefinitions")) buildJsonObject { put("type", "relative") }
                else error("提示词插入位置无效")
            fun number(key: String): Int = (position[key] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                ?: error("插入位置 $key 无效")
            val pos: Int
            val depth: Int
            val injectionOrder: Int
            when (str(position, "type")) {
                "relative" -> {
                    require(position.keys == setOf("type")); pos = 0
                    depth = old?.depth ?: 4; injectionOrder = old?.injectionOrder ?: 100
                }
                "in_chat" -> {
                    require(position.keys == setOf("type", "depth", "order")); pos = 1
                    depth = number("depth"); injectionOrder = number("order")
                    require(depth in 0..Int.MAX_VALUE) { "插入深度无效" }
                }
                "unsupported" -> {
                    require(position.keys == setOf("type") && old != null && old.position !in 0..1) { "未知插入位置不可新增" }
                    pos = old.position; depth = old.depth; injectionOrder = old.injectionOrder
                }
                else -> error("未知插入位置")
            }
            val content = if (marker) {
                require(!obj.containsKey("content")) { "占位符不可改成普通提示词" }
                old?.content.orEmpty()
            } else str(obj, "content")
            val metadata = obj["extra"]?.let { it as? JsonObject ?: error("提示词 extra 必须是对象") }
            metadata?.let {
                TavernRuntime.validateScope(it)
                require(RpImporter.redact(it) == it) { "提示词 extra 包含未授权字段" }
            }
            obj["enabled"]?.let { require(it is JsonPrimitive && !it.isString && it.booleanOrNull != null) }
            changed[identifier] = RpEntry(identifier, name, role, content, marker, pos, depth, injectionOrder,
                old?.hasTriggers ?: false, old?.forbidOverrides ?: false)
            if ("extra" in obj) extra[identifier] = metadata
            else if (raw[identifier]?.containsKey("extra") == true) extra[identifier] = null
        }
        val nextEntries = preset.entries.filter { it.identifier !in remove }.map { changed[it.identifier] ?: it } +
            changed.values.filter { it.identifier !in before }
        require(nextEntries.size <= MAX_ENTRIES)
        val known = nextEntries.mapTo(hashSetOf()) { it.identifier }
        val nextItems = array("order")?.map { item ->
            val obj = item as? JsonObject ?: error("顺序条目无效")
            require(obj.keys == setOf("id", "enabled"))
            val identifier = id(str(obj, "id"))
            require(identifier in known) { "顺序引用不存在的提示词：$identifier" }
            val enabled = (obj["enabled"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                ?: error("提示词启用值无效")
            RpOrderItem(identifier, enabled)
        } ?: currentOrder.items.filterNot { it.identifier in remove }
        require(nextItems.map { it.identifier }.distinct().size == nextItems.size) { "顺序存在重复提示词" }
        val nextOrder = currentOrder.copy(items = nextItems)
        val nextOrders = preset.orders.map { if (it.id == currentOrder.id) nextOrder else it }
        if (nextEntries == preset.entries && nextOrders == preset.orders &&
            extra.all { (key, value) -> raw[key]?.get("extra") == value }) return preset
        // Keep original inert source payloads and unimplemented fields; only synchronize the
        // typed current preset fields so subsequent inspection/export sees the actual changes.
        val nextRaw = JsonArray(nextEntries.map { entry ->
            val previous = raw[entry.identifier]
            buildJsonObject {
                previous?.forEach { (key,value) -> if (key != "extra" || entry.identifier !in extra) put(key,value) }
                put("identifier",entry.identifier); put("name",entry.name); put("role",entry.role)
                put("content",entry.content); put("marker",entry.marker)
                put("injection_position",entry.position); put("injection_depth",entry.depth)
                put("injection_order",entry.injectionOrder); put("forbid_overrides",entry.forbidOverrides)
                if (entry.identifier in extra) {
                    val newExtra = extra[entry.identifier]
                    if (newExtra != null) put("extra",newExtra)
                }
                // Preserve source enabled flag for other/default setups; selected order is authoritative.
            }
        })
        val previousOrders = (preset.source["prompt_order"] as? JsonArray).orEmpty().mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            (obj["character_id"] as? JsonPrimitive)?.content?.let { it to obj }
        }.toMap()
        val orderRaw = JsonArray(nextOrders.map { order ->
            val oldOrder = previousOrders[order.id]
            if (order.id != currentOrder.id && oldOrder != null) oldOrder else {
                val refs = (oldOrder?.get("order") as? JsonArray).orEmpty().mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    (obj["identifier"] as? JsonPrimitive)?.content?.let { it to obj }
                }.toMap()
                buildJsonObject {
                    oldOrder?.forEach { (key,value) -> put(key,value) }
                    put("character_id",oldOrder?.get("character_id") ?: JsonPrimitive(order.id))
                    put("order",JsonArray(order.items.map { item -> buildJsonObject {
                        refs[item.identifier]?.forEach { (key,value) -> put(key,value) }
                        put("identifier",item.identifier); put("enabled",item.enabled)
                    } }))
                }
            }
        })
        val source = JsonObject(preset.source + mapOf("prompts" to nextRaw, "prompt_order" to orderRaw))
        require(bytes(source) <= RpImporter.MAX_BYTES) { "修改后预设超过 8 MiB 数据预算" }
        // Both script and page transactions must leave a readable in_use projection.
        return preset.copy(entries = nextEntries, orders = nextOrders, source = source).also { snapshot(it) }
    }

    /**
     * The same selected conversation was intentionally edited, not replaced by a new preset.
     * Re-key native preset macro checkpoints for that identity only, keeping existing branch
     * lineage and values. Later generation still stages/commits with its exact preset key.
     */
    fun install(config: RpConfig, preset: RpPreset): RpConfig {
        if (preset == (config.preset ?: basicRpPreset())) return config
        val oldKey = config.presetMacroKey()
        val next = config.copy(preset = preset)
        val newKey = next.presetMacroKey()
        return next.copy(extensions = next.extensions.copy(presetMacroCheckpoints =
            config.extensions.presetMacroCheckpoints.filter { it.presetKey == oldKey }.map { it.copy(presetKey = newKey) }))
    }
}
