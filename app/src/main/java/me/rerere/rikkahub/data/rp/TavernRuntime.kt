package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.security.MessageDigest

/** Only conversation-owned JSON, never source code, model credentials or host capabilities. */
@Serializable
data class TavernRuntimeState(
    val variables: Map<String, JsonObject> = emptyMap(),
    val initialized: Set<String> = emptySet(),
    val once: Map<String, Set<String>> = emptyMap(),
    val buttons: Map<String, List<String>> = emptyMap(),
    val sourceHashes: Map<String, String> = emptyMap(),
    val buttonDefinitions: Map<String, List<TavernRuntimeButton>> = emptyMap(),
    val registeredSchemas: Map<String, JsonObject> = emptyMap(),
) {
    /** Registry deletion removes the removed script's own private variables and event state. */
    fun retainScripts(ids: Set<String>): TavernRuntimeState = copy(
        variables = variables.filterKeys { !it.startsWith("script:") || it.removePrefix("script:") in ids },
        initialized = initialized.intersect(ids),
        once = once.filterKeys { it in ids },
        buttons = buttons.filterKeys { it in ids },
        sourceHashes = sourceHashes.filterKeys { it in ids },
        buttonDefinitions = buttonDefinitions.filterKeys { it in ids },
        registeredSchemas = registeredSchemas.filterKeys { it in ids },
    )

    /** Explicit prompt macro lookup exposes only bounded primitive chat variables. */
    fun promptBindings(): Map<String, String> = buildMap {
        fun collect(value: JsonElement, path: String, depth: Int) {
            if (size >= 128 || depth > 8 || path.length > 160) return
            when (value) {
                is JsonObject -> value.forEach { (key, child) ->
                    if (key.isNotBlank() && key !in forbiddenKeys && key.none { it.isISOControl() || it in "{}" })
                        collect(child, if (path.isEmpty()) key else "$path.$key", depth + 1)
                }
                is JsonPrimitive -> if (value != JsonNull && path.isNotEmpty()) put(path, value.content.take(2048))
                else -> Unit
            }
        }
        variables["chat"]?.let { collect(it, "", 0) }
    }
}

@Serializable
data class TavernRuntimeButton(val name: String, val visible: Boolean = true)

data class TavernScriptMessage(val id: String, val role: String, val message: String, val name: String = "")

internal data class TavernRuntimeResult(
    val state: TavernRuntimeState,
    val errors: Map<String, String> = emptyMap(),
    val buttons: Map<String, List<String>> = state.buttons,
    val replyDraft: String? = null,
    val nativeMvuState: JsonObject? = null,
    val mvuDiagnostics: List<String> = emptyList(),
    val mvuAborted: Boolean = false,
    val nativeMessageContent: String? = null,
    // Proposed current conversation preset; published with the same durable event as variables.
    val preset: RpPreset? = null,
)

/** A real, successfully replayed model update; previous state is an immutable reference snapshot. */
internal data class TavernMvuPhase(val floorId: String, val previous: JsonObject, val swipeIndex: Int = 0,
    val plan: RpMvu.AdvancedPlan? = null, val initializeScripts: Set<String>? = null)

private val forbiddenKeys = setOf("__proto__", "prototype", "constructor")
private const val MAX_SCOPE_BYTES = 32 * 1024
private const val MAX_STATE_BYTES = 256 * 1024
private const val MAX_HISTORY_BYTES = 128 * 1024
private const val MAX_NATIVE_BYTES = 384 * 1024
private const val MAX_HISTORY_MESSAGES = 128
private const val MAX_EVENT_MS = 5_000L
private const val MAX_SCRIPTS_PER_EVENT = 32

/** A fresh bounded standalone QuickJS sandbox per script/event; no network, DOM or host bridge. */
internal object TavernRuntime {
    const val INIT = "app_ready"
    const val MESSAGE_RECEIVED = "message_received"
    const val MESSAGE_SENT = "message_sent"
    const val MESSAGE_EDITED = "message_edited"
    const val MESSAGE_UPDATED = "message_updated"
    const val MESSAGE_SWIPED = "message_swiped"
    const val MESSAGE_DELETED = "message_deleted"
    const val CHAT_CHANGED = "chat_id_changed"
    const val CHARACTER_RENDERED = "character_message_rendered"
    const val USER_RENDERED = "user_message_rendered"
    const val MVU_INITIALIZED = "mag_variable_initialized"
    const val MVU_UPDATE_STARTED = "mag_variable_update_started"
    const val MVU_COMMAND_PARSED = "mag_command_parsed"
    const val MVU_SINGLE_UPDATED = "mag_variable_updated"
    private const val MVU_SCHEMA_VALIDATE = "xuyan_mvu_schema_validate"
    internal const val MVU_PAGE_VALIDATE = "xuyan_mvu_page_validate"
    const val MVU_UPDATE_ENDED = "mag_variable_update_ended"
    const val MVU_BEFORE_MESSAGE_UPDATE = "mag_before_message_update"
    private const val BUTTON_PREFIX = "xuyan_button:"
    private val events = setOf(INIT, MESSAGE_RECEIVED, MESSAGE_SENT, MESSAGE_EDITED, MESSAGE_UPDATED,
        MESSAGE_SWIPED, MESSAGE_DELETED, CHAT_CHANGED, USER_RENDERED, CHARACTER_RENDERED)
    private val baseScopes = setOf("chat", "character", "global", "preset")
    fun buttonEvent(name: String) = BUTTON_PREFIX + name

    suspend fun dispatch(
        config: RpConfig,
        messages: List<TavernScriptMessage>,
        event: String,
        args: JsonArray = JsonArray(emptyList()),
        targetScriptId: String? = null,
        mvuData: Map<String, JsonObject> = emptyMap(),
        pluginAvailable: () -> Boolean = { true },
        evaluator: suspend (String, Long) -> String = ::evaluateTavernScript,
        mvuPhase: TavernMvuPhase? = null,
        nativeWritableId: String? = null,
        conversationId: String? = null,
    ): TavernRuntimeResult {
        val old = config.extensions.tavernRuntimeState
        if (!pluginAvailable() || !config.enabled) return TavernRuntimeResult(old, buttons = emptyMap())
        require(event in events || event == MVU_PAGE_VALIDATE || event.startsWith(BUTTON_PREFIX)) { "不支持的脚本事件" }
        val isButton = event.startsWith(BUTTON_PREFIX)
        require(!isButton || targetScriptId != null) { "脚本按钮需要明确目标" }
        require(args.toString().encodeToByteArray().size <= 8192)
        require(nativeWritableId == null || config.extensions.mvu.enabled && messages.lastOrNull()?.let {
            it.id == nativeWritableId && it.role == "assistant" && mvuData.containsKey(it.id)
        } == true && (event == MESSAGE_RECEIVED || event == CHARACTER_RENDERED || event == MVU_PAGE_VALIDATE || isButton || event == INIT && mvuPhase?.plan?.initialized == true))
        require(mvuPhase == null || (event == MESSAGE_RECEIVED || event == INIT && mvuPhase.plan?.initialized == true) && mvuPhase.floorId == nativeWritableId && mvuPhase.swipeIndex >= 0)
        val registry = config.extensions.tavernScripts
        try {
            RpTavernImporter.validateRegistry(registry)
        } catch (invalid: IllegalArgumentException) {
            // Never run part of a corrupt/restored over-budget registry or mutate its state.
            return TavernRuntimeResult(old, errors = mapOf("registry" to
                (invalid.message ?: "脚本注册表无效").take(300)), buttons = emptyMap())
        }
        val enabledScripts = registry.filter { it.enabled && it.blockedReasons.isEmpty() }
        val scripts = enabledScripts.filter { targetScriptId == null || it.id == targetScriptId }
        if (scripts.isEmpty()) return TavernRuntimeResult(old, buttons = old.buttons.filterKeys { id ->
            enabledScripts.any { it.id == id && it.buttonsEnabled }
        })
        // The caller supplies selected visible messages only. Enforce role/ID boundaries again.
        require(messages.all { it.role in setOf("assistant", "user") && it.id.length in 1..128 && it.id.none(Char::isISOControl) })
        require(messages.map { it.id }.toSet().size == messages.size)
        val window = mutableListOf<Pair<Int, TavernScriptMessage>>()
        var remaining = MAX_HISTORY_BYTES
        for ((index, message) in messages.withIndex().reversed().take(MAX_HISTORY_MESSAGES)) {
            val total = message.message.encodeToByteArray().size + message.name.encodeToByteArray().size + 256
            if (total > remaining) break
            remaining -= total
            window += index to message
        }
        window.reverse()
        var state = old
        val originalPreset = config.preset ?: basicRpPreset()
        var workingPreset = originalPreset
        var replyDraft: String? = null
        val advanced = mvuPhase?.plan
        val baselineNative = advanced?.before?.get("stat_data") as? JsonObject
        var nativeState: JsonObject? = baselineNative ?: if (event == MVU_PAGE_VALIDATE)
            nativeWritableId?.let { mvuData[it]?.get("stat_data") as? JsonObject } else null
        var commandArray = advanced?.commands ?: JsonArray(emptyList())
        var commandContext: JsonObject? = null
        var messageRewrite: String? = null
        var nativeWritesAllowed = true
        var aborted = false
        val diagnostics = mutableListOf<String>()
        val schemaScripts = scripts.filter { old.registeredSchemas[it.id]?.get("mvu") == JsonPrimitive(true) }.mapTo(linkedSetOf()) { it.id }
        val registrations = linkedMapOf<String, Set<String>>()
        val errors = linkedMapOf<String, String>()
        val started = System.nanoTime()
        // One native transaction uses explicit real stages. Only listeners registered by
        // approved source are invoked per-command, not every installed script repeatedly.
        var deadline = MAX_EVENT_MS + if (advanced == null) 0L else (advanced.commands.size * 350L).coerceAtMost(20_000L)
        suspend fun runStage(stage: String, stageScripts: List<RpTavernScript>): Boolean {
            var success = true
            for (script in stageScripts.take(MAX_SCRIPTS_PER_EVENT)) {
            currentCoroutineContext().ensureActive()
            if (!pluginAvailable()) return false
            val budget = deadline - (System.nanoTime() - started) / 1_000_000
            if (budget <= 0) {
                success = false
                errors[script.id] = "本次事件执行预算已用完，脚本未运行"
                continue
            }
            try {
                RpTavernImporter.validateSource(script.content, script.name)
                val source = TavernSchemaSource.localize(script.content)
                require(!Regex("""(?m)^\s*(?:import|export)\s+|\bimport\s*\(""").containsMatchIn(source)) {
                    "Only audited local schema imports are supported; remote modules are not fetched"
                }
                require(script.id.length in 1..128)
                val scriptKey = "script:" + script.id
                val keys = baseScopes + scriptKey + window.map { "message:" + it.second.id }
                val selectedVariables = keys.associateWith { key ->
                    state.variables[key] ?: if (key == scriptKey) script.data else JsonObject(emptyMap())
                }
                selectedVariables.values.forEach { validateScope(it) }
                val hash = MessageDigest.getInstance("SHA-256").digest(script.content.encodeToByteArray())
                    .joinToString("") { "%02x".format(it) }
                val initializing = script.id !in state.initialized || state.sourceHashes[script.id] != hash
                val initialButtons = script.buttons.map { TavernRuntimeButton(it.name, it.visible) }
                val currentButtons = if (initializing) initialButtons else state.buttonDefinitions[script.id] ?: initialButtons
                RpTavernImporter.validateButtonNames(currentButtons.map { it.name })
                if (isButton) {
                    require(script.buttonsEnabled && currentButtons.any { it.visible && buttonEvent(it.name) == event }) {
                        "按钮未启用或已失效"
                    }
                }
                // Use a bounded subset of the MVU snapshots; never persist it a second time.
                val nativeData = linkedMapOf<String, JsonObject>()
                val unavailable = mutableListOf<String>()
                var nativeBytes = MAX_NATIVE_BYTES
                for ((_, msg) in window.asReversed()) {
                    val original = if(msg.id == nativeWritableId && advanced != null) advanced.before else mvuData[msg.id] ?: continue
                    val data = if (msg.id == nativeWritableId && nativeState != null)
                        JsonObject(original + mapOf("stat_data" to nativeState!!, "display_data" to nativeState!!,
                            "delta_data" to RpMvu.deltaProjection(original["stat_data"] as? JsonObject ?: JsonObject(emptyMap()), nativeState!!))) else original
                    val size = data.toString().encodeToByteArray().size
                    if (size > nativeBytes) {
                        unavailable += msg.id
                        continue
                    }
                    nativeBytes -= size
                    nativeData[msg.id] = data
                }
                val presetGranted = conversationId != null && script.presetEditConversation == conversationId
                val presetWritable = presetGranted && stage == event && event != MVU_PAGE_VALIDATE
                val presetView = if (presetGranted) runCatching { TavernPresetBridge.snapshot(workingPreset) } else null
                val payload = buildJsonObject {
                    presetView?.getOrNull()?.let { put("preset", it) }
                    presetView?.exceptionOrNull()?.message?.let { put("presetError", it.take(160)) }
                    put("presetWritable", presetWritable)
                    put("scriptId", script.id)
                    put("scriptSourceId", script.sourceId ?: script.id)
                    put("scriptName", script.name.take(256))
                    put("scriptInfo", script.info.take(2048))
                    put("characterName", config.profile.character.take(256))
                    put("userName", config.profile.user.take(256))
                    put("event", stage)
                    put("replyCount", if (isButton && config.extensions.repliesEnabled) config.extensions.replies.size else 0)
                    put("args", args)
                    put("initializing", initializing && event != MVU_PAGE_VALIDATE)
                    put("totalMessages", messages.size)
                    put("messages", buildJsonArray {
                        window.forEach { (index, msg) -> add(buildJsonObject {
                            put("id", msg.id)
                            put("message_id", index)
                            put("role", msg.role)
                            put("name", msg.name.take(256))
                            put("message", if (msg.id == nativeWritableId) messageRewrite ?: msg.message else msg.message)
                        }) }
                    })
                    put("variables", JsonObject(selectedVariables))
                    put("mvu", JsonObject(nativeData))
                    put("unavailable", JsonArray(unavailable.map { JsonPrimitive(it) }))
                    if (nativeWritesAllowed && nativeWritableId != null && nativeWritableId in nativeData) {
                        put("nativeWritableId", nativeWritableId)
                        if (mvuPhase != null && stage in setOf(MVU_INITIALIZED, MVU_UPDATE_STARTED, MVU_COMMAND_PARSED, MVU_SINGLE_UPDATED, MVU_SCHEMA_VALIDATE, MVU_UPDATE_ENDED, MVU_BEFORE_MESSAGE_UPDATE)) {
                            require(mvuPhase.previous.toString().encodeToByteArray().size <= MAX_NATIVE_BYTES)
                            put("mvuPrevious", mvuPhase.previous)
                            put("mvuSwipeIndex", mvuPhase.swipeIndex)
                            if (advanced != null) { put("mvuMessageContent", advanced.messageContent); put("mvuCommands", commandArray); commandContext?.let { put("mvuCommandContext", it) } }
                        }
                    }
                    put("once", buildJsonArray {
                        if (!initializing) state.once[script.id].orEmpty().sorted().take(128).forEach { add(JsonPrimitive(it)) }
                    })
                    put("buttons", JsonArray(currentButtons.map { buildJsonObject {
                        put("name", it.name); put("visible", it.visible)
                    } }))
                    put("buttonsEnabled", script.buttonsEnabled)
                    put("allowedEvents", buildJsonArray { (events + setOf(MVU_INITIALIZED, MVU_UPDATE_STARTED, MVU_COMMAND_PARSED, MVU_SINGLE_UPDATED, MVU_UPDATE_ENDED, MVU_BEFORE_MESSAGE_UPDATE)).sorted().forEach { add(JsonPrimitive(it)) } })
                }
                val baseCode = TAVERN_JS + "(" + JsonPrimitive(payload.toString()) + "," + JsonPrimitive(source) + ")"
                val code = TavernLodashLibrary.wrap(if (TavernZodLibrary.needed(source)) TavernZodLibrary.wrap(baseCode) else baseCode)
                val evaluated = evaluator(code, budget)
                if (!pluginAvailable()) return false
                val envelope = Json.parseToJsonElement(evaluated).jsonObject
                envelope["error"]?.let { error(it.jsonPrimitive.content.take(300)) }
                val result = Json.parseToJsonElement(envelope["result"]?.jsonPrimitive?.content ?: error("脚本未返回 JSON")).jsonObject
                val returned = result["variables"]?.jsonObject ?: error("脚本变量缺失")
                require(returned.keys.all { it in keys }) { "脚本试图越权修改变量作用域" }
                val changed = returned.mapValues { (key, value) ->
                    val scope = value.jsonObject.also(::validateScope)
                    if (key.startsWith("message:")) {
                        val native = mvuData[key.removePrefix("message:")]
                        require(scope.keys.none { native?.containsKey(it) == true }) { "原生 MVU 变量只读" }
                    }
                    scope
                }
                val nextPreset = result["presetPatch"]?.let { value ->
                    require(presetWritable && presetView?.isSuccess == true) { "当前脚本/事件没有预设修改权限" }
                    TavernPresetBridge.apply(workingPreset, value as? JsonObject ?: error("预设修改格式无效"))
                }
                val proposedNative = result["nativeMvuState"]?.let { value ->
                    require(nativeWritesAllowed && nativeWritableId != null && nativeWritableId in nativeData) { "Native MVU is not writable for this event" }
                    (value as? JsonObject ?: error("Invalid MVU state")).also { if (advanced == null) RpMvu.validateInteractiveState(config, it) else RpMvu.validateNativeCandidate(it) }
                }
                val proposedCommands = result["commands"]?.let { value ->
                    require(advanced != null && stage == MVU_COMMAND_PARSED)
                    RpMvu.checkCommandArray(value as? JsonArray ?: error("Invalid rewritten MVU commands"))
                }
                val rewrite = result["rewrittenMessage"]?.let { value ->
                    require(advanced != null && stage == MVU_BEFORE_MESSAGE_UPDATE && nativeWritableId != null)
                    (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.also {
                        require(it.length <= 262144 && it.isNotBlank() && it.none { ch -> ch.isISOControl() && ch !in "\r\n\t" })
                    } ?: error("Invalid selected message rewrite")
                }
                val registered = (result["registeredEvents"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
                require(registered.size <= 128 && registered.all { it.length <= 160 })
                val schemaRegistered = result["mvuSchemaRegistered"]?.jsonPrimitive?.booleanOrNull == true
                val schemaMetadata = (result["schemas"] as? JsonObject)?.also { require(it.toString().encodeToByteArray().size <= 64 * 1024) }
                val draft = result["replyIndex"]?.let {
                    require(isButton && !it.jsonPrimitive.isString) { "快捷回复只限按钮" }
                    val index = it.jsonPrimitive.int
                    require(index in 0..999)
                    RpExtensionEngine.draft(config, index)?.also { text ->
                        require(text.isNotBlank() && text.lines().none { line -> line.trimStart().startsWith("/") })
                    } ?: error("快捷回复不可用")
                }
                val once = result["once"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet() ?: emptySet()
                require(once.size <= 128 && once.all { it.length in 1..160 && it.none(Char::isISOControl) })
                val definitions = result["buttons"]?.jsonArray?.map {
                    val item = it.jsonObject
                    TavernRuntimeButton(item["name"]?.jsonPrimitive?.content ?: error("按钮名称缺失"),
                        item["visible"]?.jsonPrimitive?.booleanOrNull ?: error("按钮可见性无效"))
                } ?: emptyList()
                RpTavernImporter.validateButtonNames(definitions.map { it.name })
                val candidate = state.copy(
                    variables = (state.variables - changed.keys) + changed.filter { it.key == scriptKey || it.value.isNotEmpty() },
                    initialized = state.initialized + script.id,
                    sourceHashes = state.sourceHashes + (script.id to hash),
                    once = state.once + (script.id to once),
                    buttons = state.buttons + (script.id to definitions.filter { script.buttonsEnabled && it.visible }.map { it.name }),
                    buttonDefinitions = state.buttonDefinitions + (script.id to definitions),
                    registeredSchemas = if (schemaMetadata == null || schemaMetadata.isEmpty()) state.registeredSchemas else state.registeredSchemas + (script.id to schemaMetadata),
                )
                require(candidate.variables.size <= 512)
                require(Json.encodeToString(candidate).encodeToByteArray().size <= MAX_STATE_BYTES) { "脚本变量总量超过上限" }
                state = candidate
                if (nextPreset != null) workingPreset = nextPreset
                if (proposedNative != null) nativeState = proposedNative
                if (proposedCommands != null) commandArray = proposedCommands
                if (rewrite != null) messageRewrite = rewrite
                registrations[script.id] = registered
                if (schemaRegistered) schemaScripts += script.id else schemaScripts -= script.id
                if (draft != null) replyDraft = draft
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Individual script transaction fails closed; never apply partial variable/once/button changes.
                success = false
                errors[script.id] = ("$stage: " + (e.message ?: "脚本执行失败")).take(300)
            }
        }
            return success
        }
        fun interested(kind: String) = scripts.filter { kind in registrations[it.id].orEmpty() }
        fun schemas() = scripts.filter { it.id in schemaScripts }
        suspend fun schemaCheck(): Boolean = schemas().let { it.isEmpty() || runStage(MVU_SCHEMA_VALIDATE, it) }
        if (event == MVU_PAGE_VALIDATE) {
            val validatorScripts = scripts.filter { script ->
                old.registeredSchemas[script.id]?.get("mvu") == JsonPrimitive(true) ||
                    Regex("""\bregisterMvuSchema\b""").containsMatchIn(TavernSchemaSource.localize(script.content))
            }
            if (validatorScripts.isNotEmpty()) {
                val success = runStage(MVU_SCHEMA_VALIDATE, validatorScripts)
                if (!success || !schemaScripts.containsAll(validatorScripts.map { it.id })) {
                    return TavernRuntimeResult(old, errors + ("schema" to "Authorised MVU schema could not validate the proposed floor"), mvuAborted = true)
                }
            }
            val validated = nativeState ?: error("Page MVU candidate missing")
            RpMvu.validateInteractiveState(config, validated)
            return TavernRuntimeResult(old, nativeMvuState = validated)
        }
        if (advanced != null) {
            // All prior-floor native state remains private until a completed transaction.
            val baseline = requireNotNull(baselineNative)
            try {
                require(advanced.parseError == null) { "Model MVU command parsing failed: ${advanced.parseError}" }
                if (advanced.resolveOnly) { /* no model commands, only clear the durable pending anchor */ }
                else if (advanced.initialized) {
                    val initializationIds = mvuPhase?.initializeScripts
                    require(runStage(MVU_INITIALIZED, scripts.filter { initializationIds == null || it.id in initializationIds })) { "MVU initialization hook failed" }
                    require(schemaCheck()) { "MVU initial schema validation failed" }
                } else {
                    require(runStage(MVU_UPDATE_STARTED, scripts)) { "MVU start hook failed" }
                    require(runStage(MVU_COMMAND_PARSED, scripts)) { "MVU command hook failed" }
                    RpMvu.checkCommandArray(commandArray)
                    deadline = MAX_EVENT_MS + (commandArray.size * 350L).coerceAtMost(20_000L)
                    require(schemaCheck()) { "MVU base schema validation failed" }
                    for ((index, command) in commandArray.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        val before = requireNotNull(nativeState)
                        val stateBefore = state
                        val errorsBefore = errors.toMap()
                        val schemasBefore = schemaScripts.toSet()
                        val registrationsBefore = registrations.toMap()
                        val applied = try { RpMvu.applyAdvancedCommand(before, command.jsonObject, schemaScripts.isNotEmpty()) } catch (e: Exception) {
                            diagnostics += "Command ${index + 1}: ${e.message.orEmpty().take(180)}"; continue
                        }
                        var accepted = false
                        for (candidate in applied.candidates) {
                            state = stateBefore; nativeState = candidate
                            schemaScripts.clear(); schemaScripts.addAll(schemasBefore)
                            registrations.clear(); registrations.putAll(registrationsBefore)
                            errors.clear(); errors.putAll(errorsBefore)
                            if (schemaCheck()) { accepted = true; break }
                            val freshErrors = errors.filter { (id, error) -> errorsBefore[id] != error }.values
                            if (freshErrors.isEmpty() || freshErrors.any { "Zod validation:" !in it }) error("MVU schema runtime failed")
                        }
                        if (!accepted) {
                            diagnostics += "Command ${index + 1}: schema rejected the candidate (${errors.values.lastOrNull().orEmpty().take(150)})"
                            state = stateBefore; nativeState = before; errors.clear(); errors.putAll(errorsBefore)
                            schemaScripts.clear(); schemaScripts.addAll(schemasBefore); registrations.clear(); registrations.putAll(registrationsBefore); continue
                        }
                        val changed = requireNotNull(nativeState)
                        if (changed != before) {
                            commandContext = buildJsonObject {
                                put("path", applied.path); put("old", applied.oldValue ?: JsonNull)
                                put("new", RpMvu.valueAtAdvancedPath(changed, applied.path) ?: JsonNull)
                            }
                            require(runStage(MVU_SINGLE_UPDATED, interested(MVU_SINGLE_UPDATED))) { "MVU per-command listener failed" }
                            if (nativeState != changed) require(schemaCheck()) { "MVU per-command listener violated schema" }
                        }
                    }
                    commandContext = null
                    val beforePost = nativeState
                    require(runStage(MVU_UPDATE_ENDED, interested(MVU_UPDATE_ENDED))) { "MVU post hook failed" }
                    if (nativeState != beforePost) require(schemaCheck()) { "MVU post hook violated schema" }
                    val beforeSave = nativeState
                    require(runStage(MVU_BEFORE_MESSAGE_UPDATE, interested(MVU_BEFORE_MESSAGE_UPDATE))) { "MVU before-save hook failed" }
                    if (nativeState != beforeSave) require(schemaCheck()) { "MVU before-save hook violated schema" }
                }
                RpMvu.validateInteractiveState(config, requireNotNull(nativeState))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                // Abort is durable: do not let later deterministic replay resurrect rejected commands.
                state = old; workingPreset = originalPreset; nativeState = baseline; messageRewrite = null; nativeWritesAllowed = false; aborted = true
                diagnostics += "MVU transaction rolled back: ${e.message.orEmpty().take(180)}"
            }
            // Receive really occurred even if variable updates rolled back. It may not write a
            // rejected MVU transaction; normal helper variables still have their own event boundary.
            val beforeReceive = nativeState
            runStage(event, scripts)
            if (!aborted && nativeState != beforeReceive && !schemaCheck()) { state = old; workingPreset = originalPreset; nativeState = baseline; messageRewrite = null; aborted = true; diagnostics += "Receive hook violated MVU schema" }
        } else {
            for (stage in if (mvuPhase == null) listOf(event) else listOf(MVU_UPDATE_ENDED, MVU_BEFORE_MESSAGE_UPDATE, event)) runStage(stage,scripts)
            if (nativeState != null && !schemaCheck()) { state = old; workingPreset = originalPreset; nativeState = null; messageRewrite = null; aborted = true; diagnostics += "MVU schema rejected direct floor edit" }
        }
        if (!pluginAvailable()) return TavernRuntimeResult(old, buttons = emptyMap())
        val enabledIds = enabledScripts.filter { it.buttonsEnabled }.map { it.id }.toSet()
        return TavernRuntimeResult(state, errors, state.buttons.filterKeys { it in enabledIds }, replyDraft, nativeState, diagnostics.take(64), aborted, messageRewrite,
            workingPreset.takeIf { it != originalPreset })
    }

    internal fun validateScope(scope: JsonObject) {
        require(scope.toString().encodeToByteArray().size <= MAX_SCOPE_BYTES) { "变量作用域过大" }
        var nodes = 0
        fun check(value: JsonElement, depth: Int) {
            require(depth <= 32 && ++nodes <= 8192) { "变量结构过大" }
            when (value) {
                is JsonObject -> value.forEach { (key, child) ->
                    require(key.length <= 256 && key !in forbiddenKeys && key.none(Char::isISOControl)) { "变量名无效" }
                    check(child, depth + 1)
                }
                is JsonArray -> value.forEach { check(it, depth + 1) }
                is JsonPrimitive -> if (value != JsonNull && !value.isString && value.booleanOrNull == null)
                    require(value.doubleOrNull?.isFinite() == true) { "变量数值无效" }
            }
        }
        check(scope, 0)
    }
}

/**
 * The only bridge is JSON in/out. A fresh QuickJS runtime cannot access Android/Node/network.
 * Re-register handlers each invocation; top-level variable writes happen once per source revision.
 * No async callbacks/Promises, imports, host message editing or executable HTML.
 */
private val TAVERN_JS = """
(async function(raw, source) {
  'use strict';
  const parse = JSON.parse, stringify = JSON.stringify;
  const own = (o, k) => Object.prototype.hasOwnProperty.call(o, k);
  const clone = value => parse(stringify(value, (k,v) => {
    if (typeof v==='undefined'||typeof v==='function'||typeof v==='symbol'||
        (typeof v==='number'&&!Number.isFinite(v))) throw new Error('变量必须是有效 JSON');
    return v;
  }));
  const fail = what => { throw new Error('不支持或未授权：' + what); };
  const sync = value => {
    if (value && typeof value.then === 'function') fail('异步 Promise 回调');
    return value;
  };
  const input = parse(raw), variables = clone(input.variables), allowedKeys = new Set(Object.keys(variables));
  const once = new Set(input.once), callbacks = [], allowedEvents = new Set(input.allowedEvents);
  const buttonPrefix = 'xuyan_button:';
  let buttons = clone(input.buttons), writing = input.initializing, nativeWriting=false;
  // Same local in_use projection as the browser; mutation is a compact typed delta.
  const presetName='in_use';
  let presetDraft=input.preset?clone(input.preset):undefined;
  const equalJson=(a,b)=>{
    if(a===b)return true;
    if(a===null||b===null||typeof a!==typeof b||typeof a!=='object')return false;
    if(Array.isArray(a)!==Array.isArray(b))return false;
    if(Array.isArray(a))return a.length===b.length&&a.every((v,i)=>equalJson(v,b[i]));
    const ka=Object.keys(a),kb=Object.keys(b);
    return ka.length===kb.length&&ka.every(k=>own(b,k)&&equalJson(a[k],b[k]));
  };
  const scopedPreset=name=>{
    if(name!==presetName||!presetDraft)fail(input.presetError||'仅支持已授权的当前预设 in_use');
    return presetDraft;
  };
  const getPreset=name=>clone(scopedPreset(name));
  const getPresetNames=()=>presetDraft?[presetName]:[];
  const getLoadedPresetName=()=>presetDraft?presetName:fail('当前预设未授权');
  const stripEnabled=row=>{const c=clone(row);delete c.enabled;return c;};
  const presetDelta=(base,next)=>{
    if(!base||!next||typeof next!=='object'||Array.isArray(next)||
      Object.keys(next).some(k=>!['prompts','prompts_unused','settings','extensions'].includes(k))||
      !Array.isArray(next.prompts)||!Array.isArray(next.prompts_unused)||
      !equalJson(base.settings,next.settings)||!equalJson(base.extensions,next.extensions))
      fail('仅支持修改当前提示词及其顺序，设置/扩展不得修改');
    const rows=doc=>{const map=new Map();
      for(const row of [...doc.prompts,...doc.prompts_unused]){
        if(!row||typeof row!=='object'||Array.isArray(row)||typeof row.id!=='string'||!row.id||
           row.id.length>256||map.has(row.id)||typeof row.enabled!=='boolean')fail('重复或无效的提示词 ID/开关');
        map.set(row.id,stripEnabled(row));
      }
      return map;
    };
    const before=rows(base),after=rows(next);
    const order=doc=>doc.prompts.map(row=>({id:row.id,enabled:row.enabled}));
    const oldOrder=order(base),newOrder=order(next),patch={};
    const entries=Array.from(after).filter(([id,row])=>!before.has(id)||!equalJson(before.get(id),row)).map(([,row])=>row);
    const remove=Array.from(before.keys()).filter(id=>!after.has(id));
    if(!equalJson(oldOrder,newOrder))patch.order=newOrder;
    if(entries.length)patch.entries=entries;
    if(remove.length)patch.remove=remove;
    return patch;
  };
  const draftPreset=(name,next)=>{
    const current=scopedPreset(name),candidate=clone(next);
    presetDelta(current,candidate); // validate even during registration-only invocation
    if(writing){if(!input.presetWritable)fail('当前 MVU 校验阶段不可修改预设');presetDraft=candidate;}
  };
  const replacePreset=(name,preset,options)=>{draftPreset(name,preset);return Promise.resolve();};
  const pendingPresetTasks=[];
  const updatePresetWith=(name,fn,options)=>{
    if(typeof fn!=='function')fail('预设更新回调');
    const basis=getPreset(name);
    const task=(async()=>{const next=await fn(clone(basis));
      if(!equalJson(basis,getPreset(name)))fail('预设已被另一回调修改；请串行更新');
      draftPreset(name,next);return getPreset(name);})();
    pendingPresetTasks.push(task);return task;
  };
  const setPreset=(name,patch,options)=>{
    if(!patch||typeof patch!=='object'||Array.isArray(patch))fail('预设更新格式');
    draftPreset(name,{...getPreset(name),...clone(patch)});return Promise.resolve(getPreset(name));
  };
  const updatePreset=(name,updater,options)=>typeof updater==='function'?updatePresetWith(name,updater,options):setPreset(name,updater,options);
  const isPresetSystemPrompt=p=>!!p&&['main','nsfw','jailbreak','enhanceDefinitions'].includes(p.id);
  const isPresetPlaceholderPrompt=p=>!!p&&['worldInfoBefore','worldInfoAfter','personaDescription','charDescription','charPersonality','scenario','dialogueExamples','chatHistory'].includes(p.id);
  const isPresetNormalPrompt=p=>!!p&&!isPresetSystemPrompt(p)&&!isPresetPlaceholderPrompt(p);

  const nativeDraft=input.nativeWritableId?clone(input.mvu[input.nativeWritableId]):undefined;
  const commands=input.mvuCommands?clone(input.mvuCommands):[];
  let rewrittenMessage;
  const z=globalThis.__xuyanLocalZod;
  if(z)delete globalThis.__xuyanLocalZod;
  const schemaMeta=Object.create(null), mvuSchemas=[];
  const requireSchema=schema=>{
    if(!z||!schema||typeof schema.safeParseAsync!=='function'||!schema._zod)fail('Actual local Zod schema required');
    return schema;
  };
  const registerVariableSchema=(schema,opt={type:'message'})=>{
    schema=requireSchema(schema);
    const type=opt.type;if(!['message','chat','character','preset','global'].includes(type))fail('Schema scope');
    try {const projected=z.toJSONSchema(schema,{unrepresentable:'any',cycles:'ref',reused:'ref'});schemaMeta[type]=stringify(projected).length<=48000?projected:{description:'Zod runtime schema; large JSON projection omitted'};}
    catch(e){schemaMeta[type]={description:'Zod runtime schema; JSON projection unavailable'};}
  };
  const registerMvuSchema=input=>{
    if(mvuSchemas.length>=8)fail('Too many MVU schemas');
    const factory=()=>{const schema=requireSchema(typeof input==='function'?input():input);
      return schema instanceof z.ZodObject&&typeof schema.loose==='function'?schema.loose():schema;};
    const schema=factory();mvuSchemas.push(factory);schemaMeta.mvu=true;registerVariableSchema(z.object({stat_data:schema}),{type:'message'});
  };
  const validateMvuSchemas=async()=>{
    if(mvuSchemas.length&&!nativeDraft)fail('MVU state unavailable');
    for(const factory of mvuSchemas){const parsed=await factory().safeParseAsync(nativeDraft.stat_data);
      if(!parsed.success)fail('Zod validation: '+parsed.error.issues.slice(0,8).map(i=>i.path.join('.')+':'+i.code).join(';'));
      if(!plain(parsed.data))fail('Zod MVU output must be an object');nativeDraft.stat_data=clone(parsed.data);}
  };
  const plain = v => v !== null && typeof v === 'object' && !Array.isArray(v);
  const key = k => {
    k = String(k);
    if (k === '__proto__' || k === 'prototype' || k === 'constructor' || k.length > 256) fail('变量路径');
    return k;
  };
  const path = (o, p) => {
    if (Array.isArray(p)) {
      if (!p.length || p.length>32) fail('变量路径');
      return p.map(key);
    }
    p = String(p);
    if (own(o, p)) return [key(p)];
    const parts = p.replace(/\[(?:"([^"]*)"|'([^']*)'|(\d+))\]/g, (_, a,b,c) => '.' + (a ?? b ?? c))
      .split('.').filter(x => x !== '').map(key);
    if (parts.length > 32 || parts.length === 0 || parts.some(x => x.includes('[') || x.includes(']'))) fail('变量路径');
    return parts;
  };
  const get = (o, p, fallback) => {
    for (const k of path(o ?? {}, p)) {
      if (o == null || !own(Object(o), k)) return fallback;
      o = o[k];
    }
    return o === undefined ? fallback : o;
  };
  const set = (o, p, v) => {
    if (!o || typeof o !== 'object') fail('变量对象');
    const steps = path(o, p);
    let current = o;
    for (let i=0; i<steps.length-1; i++) {
      const k=steps[i], next=steps[i+1];
      if (!own(current,k) || !current[k] || typeof current[k] !== 'object') {
        current[k] = /^\d+$/.test(next) && Number(next) < 4096 ? [] : {};
      }
      current = current[k];
    }
    current[steps[steps.length-1]] = v;
    return o;
  };
  const unset = (o,p) => {
    const s = path(o ?? {},p);
    const tail = s.pop();
    let current = o;
    for (const k of s) {
      if (!current || !own(current,k)) return false;
      current = current[k];
    }
    if (!current || !own(current,tail)) return false;
    return delete current[tail];
  };
  const merge = (dest,...sources) => {
    if (!plain(dest)) fail('变量对象');
    for (const src of sources) {
      if (!plain(src)) fail('变量对象');
      for (const prop of Object.keys(src)) {
        const k=key(prop), v=src[k];
        if (plain(v)) dest[k] = merge(own(dest,k) && plain(dest[k]) ? dest[k] : {},v);
        else dest[k]=clone(v);
      }
    }
    return dest;
  };
  const defaultsDeep = (dest,...sources) => {
    if (!plain(dest)) fail('变量对象');
    for (const src of sources) {
      if (!plain(src)) fail('变量对象');
      for (const prop of Object.keys(src)) {
        const k=key(prop);
        if (!own(dest,k) || dest[k] === undefined) dest[k]=clone(src[k]);
        else if (plain(dest[k]) && plain(src[k])) defaultsDeep(dest[k],src[k]);
      }
    }
    return dest;
  };
  const lodash = Object.freeze({
    get,set,unset,update:(o,p,fn)=>set(o,p,sync(fn(get(o,p)))),
    has:(o,p)=>get(o,p,undefined)!==undefined,cloneDeep:clone,merge,defaultsDeep,
    assign:(o,...src)=>{ for(const x of src) for(const k of Object.keys(x)) o[key(k)]=x[k]; return o; },
    isArray:Array.isArray,isPlainObject:plain,
    clamp:(n,lo,hi)=>Math.min(Math.max(Number(n),Number(lo)),Number(hi)),
    range:(a,b)=>{if(b===undefined){b=a;a=0;} if(!Number.isInteger(a)||!Number.isInteger(b)||b-a>4096)fail('range');return Array.from({length:Math.max(0,b-a)},(_,i)=>a+i);}
  });
  const last = () => input.totalMessages - 1;
  const normalize = id => {
    if (id === 'latest' || id === undefined) return last();
    if (!Number.isInteger(id)) fail('消息楼层');
    return id < 0 ? input.totalMessages + id : id;
  };
  const rowAt = id => {
    const index=normalize(id), row=input.messages.find(r=>r.message_id===index);
    if (!row) fail('不存在或超出本次可读取的消息楼层');
    return row;
  };
  const messageKey = row => 'message:' + row.id;
  const scope = opt => {
    opt = opt ?? {type:'chat'};
    if (['chat','character','global','preset'].includes(opt.type)) return opt.type;
    if (opt.type === 'script' || opt.type === 'extension') {
      const id=opt.type==='script' ? opt.script_id : opt.extension_id;
      if (opt.type==='extension' && id===undefined) fail('缺少扩展 ID');
      if (id !== undefined && id !== input.scriptId && id !== input.scriptSourceId) fail('跨脚本变量');
      return 'script:' + input.scriptId;
    }
    if (opt.type === 'message') return messageKey(rowAt(opt.message_id));
    fail('变量作用域');
  };
  const mvuAtKey = k => {
    if(!k.startsWith('message:'))return {};
    const id=k.slice(8);
    if(input.unavailable.includes(id))fail('MVU 楼层超出本次读取预算');
    return id===input.nativeWritableId&&nativeDraft?nativeDraft:input.mvu[id] || {};
  };
  const readKey = k => Object.assign(clone(variables[k] || {}), clone(mvuAtKey(k)));
  const getVariables = opt => clone(readKey(scope(opt)));
  const replaceVariables = (value,opt) => {
    const k=scope(opt);
    if (!plain(value) || !allowedKeys.has(k)) fail('变量对象或作用域');
    const next=clone(value), native=mvuAtKey(k);
    for(const name of Object.keys(native)) {
      if (own(next,name) && stringify(next[name]) !== stringify(native[name])) fail('原生 MVU 变量只读');
      delete next[name];
    }
    if (writing) variables[k]=next;
  };
  const updateVariablesWith=(fn,opt)=> {
    if(typeof fn!=='function') fail('变量更新函数');
    const next=fn(getVariables(opt));
    const apply=v=>{replaceVariables(v,opt);return getVariables(opt);};
    return next&&typeof next.then==='function'?next.then(apply):apply(next);
  };
  const insertOrAssignVariables=(value,opt)=>updateVariablesWith(v=>merge(v,value),opt);
  const insertVariables=(value,opt)=>updateVariablesWith(v=>defaultsDeep(v,value),opt);
  const deleteVariable=(p,opt)=>{
    let deleted=false;
    if (own(mvuAtKey(scope(opt)),path(getVariables(opt),p)[0])) fail('原生 MVU 变量只读');
    const values=updateVariablesWith(v=>{deleted=unset(v,p);return v;},opt);
    return {variables:values,delete_occurred:deleted};
  };
  const getScriptId=()=>input.scriptSourceId;
  const getCurrentMessageId=()=>Number.isInteger(input.args[0])?input.args[0]:last();
  const getChatMessages=(range, opt={})=>{
    if(opt.include_swipes!==undefined && opt.include_swipes!==false) fail('未选中的消息版本');
    if(opt.role!==undefined&&!['all','assistant','user','system'].includes(opt.role))fail('消息角色');
    if(opt.hide_state==='hidden') return [];
    if(opt.hide_state!==undefined&&!['all','unhidden'].includes(opt.hide_state))fail('隐藏消息');
    if(range===undefined) range='0-{{lastMessageId}}';
    let low,high;
    if(Number.isInteger(range)){low=high=normalize(range);}
    else {
      let s=String(range).replace(/\{\{lastMessageId\}\}/g,String(last()));
      let m=/^(-?\d+)(?:\s*-\s*(-?\d+))?$/.exec(s.trim());
      if(!m)fail('消息范围');
      low=normalize(Number(m[1]));high=normalize(Number(m[2]??m[1]));
    }
    if(!Number.isSafeInteger(low)||!Number.isSafeInteger(high)) fail('消息范围');
    if(high<0||low>=input.totalMessages||low>high) return [];
    if(Math.max(0,low) < (input.messages[0]?.message_id ?? input.totalMessages))
      fail('历史消息超出本次读取预算');
    return input.messages.filter(r=>r.message_id>=low&&r.message_id<=high&&(!opt.role||opt.role==='all'||opt.role===r.role))
      .map(r=>({message_id:r.message_id, role:r.role, name:r.name||(r.role==='user'?input.userName:input.characterName), message:r.message, is_hidden:false,
        data:clone(readKey(messageKey(r))), extra:{}}));
  };
  const getAllVariables=()=>{
    const all=merge({},getVariables({type:'global'}),getVariables({type:'character'}),getVariables({type:'script'}),getVariables());
    if(input.messages.length!==input.totalMessages) fail('历史消息超出本次读取预算');
    for(const row of input.messages) merge(all,readKey(messageKey(row)));
    return all;
  };
  let dispatchingButton=false;
  $tavernCommandsJs
  const validButtonName=name=>typeof name==='string'&&!!name.trim()&&name.length<=${RpTavernImporter.MAX_BUTTON_NAME_LENGTH}&&!/[\x00-\x1f\x7f-\x9f]/.test(name);
  const getButtonEvent=name=>{
    if(!validButtonName(name))fail('按钮名称');
    return buttonPrefix+name;
  };
  const checkedButtons=items=>{
    if(!Array.isArray(items)||items.length>${RpTavernImporter.MAX_BUTTONS})fail('脚本按钮列表');
    const result=[], names=new Set();
    for(const item of items){
      if(!plain(item)||!validButtonName(item.name)||
        typeof item.visible!=='boolean'||names.has(item.name))fail('脚本按钮');
      names.add(item.name);result.push({name:item.name,visible:item.visible});
    }
    return result;
  };
  const getScriptButtons=()=>clone(buttons);
  const replaceScriptButtons=items=>{const next=checkedButtons(items);if(writing)buttons=next;};
  const appendInexistentScriptButtons=items=>{
    const result=getScriptButtons();
    for(const item of checkedButtons(items)) if(!result.some(b=>b.name===item.name))result.push(item);
    replaceScriptButtons(result);
  };
  let firstOrder=0, lastOrder=0;
  const normalizeEvent=e=>e==='mag_variable_initiailized'?'mag_variable_initialized':e;
  const register=(event,fn,isOnce,order=0)=>{
    event=normalizeEvent(event);
    if(typeof event!=='string'||(!allowedEvents.has(event)&&!event.startsWith(buttonPrefix)))fail('事件 '+String(event));
    if(typeof fn!=='function'||callbacks.length>=128)fail('事件监听函数');
    const existing=callbacks.find(x=>x.event===event&&x.fn===fn&&!x.stopped);
    if(existing) {
      if(order) existing.order=order<0?--firstOrder:++lastOrder;
      return {stop:()=>{existing.stopped=true;}};
    }
    // makeLast moves to the current tail. Future registrations still append after it.
    order=order<0?--firstOrder:++lastOrder;
    const entry={event,fn,isOnce,order,stopped:false,id:event+':'+callbacks.length};
    callbacks.push(entry);
    return {stop:()=>{entry.stopped=true;}};
  };
  const eventOn=(event,fn)=>register(event,fn,false);
  const eventOnce=(event,fn)=>register(event,fn,true);
  const fire=async (event,args,live=false)=>{
    writing=true;
    dispatchingButton=event.startsWith(buttonPrefix);
    nativeWriting=!!nativeDraft&&event!=='app_ready';
    const handlers=callbacks.filter(x=>x.event===event&&!x.stopped).sort((a,b)=>a.order-b.order);
    if(dispatchingButton && !handlers.length) fail('按钮没有注册回调');
    for(const item of handlers){
      if(item.stopped||(item.isOnce&&once.has(item.id)))continue;
      await item.fn(...(live?args:clone(args)));
      if(item.isOnce)once.add(item.id);
    }
  };
  const eventTypes=Object.freeze({
    APP_READY:'app_ready', MESSAGE_RECEIVED:'message_received',MESSAGE_SENT:'message_sent',
    MESSAGE_EDITED:'message_edited',MESSAGE_UPDATED:'message_updated',MESSAGE_SWIPED:'message_swiped',
    MESSAGE_DELETED:'message_deleted',CHAT_CHANGED:'chat_id_changed',
    USER_MESSAGE_RENDERED:'user_message_rendered',CHARACTER_MESSAGE_RENDERED:'character_message_rendered'
  });
  const eventRemoveListener=(event,fn)=>{callbacks.filter(x=>x.event===normalizeEvent(event)&&x.fn===fn).forEach(x=>x.stopped=true);};
  const eventClearEvent=event=>{callbacks.filter(x=>x.event===normalizeEvent(event)).forEach(x=>x.stopped=true);};
  const eventClearListener=fn=>{callbacks.filter(x=>x.fn===fn).forEach(x=>x.stopped=true);};
  const eventClearAll=()=>{callbacks.forEach(x=>x.stopped=true);};
  const eventMakeFirst=(e,f)=>register(e,f,false,-1), eventMakeLast=(e,f)=>register(e,f,false,1);
  const eventSource=Object.freeze({on:eventOn,once:eventOnce,makeFirst:eventMakeFirst,makeLast:eventMakeLast,
    removeListener:eventRemoveListener,off:eventRemoveListener});
  const variableAccess=type=>Object.freeze({
    get:k=>get(getVariables({type}),k),
    has:k=>lodash.has(getVariables({type}),k),
    set:(k,v)=>updateVariablesWith(o=>set(o,k,v),{type}),
    delete:k=>deleteVariable(k,{type}).delete_occurred
  });
  const getContext=()=>Object.freeze({get chat(){return getChatMessages().map(r=>({
    name:r.name,mes:r.message,is_user:r.role==='user',is_system:false,extra:r.extra,variables:[r.data],swipe_id:0,
    swipes:[r.message],swipe_info:[{extra:{}}]}));},
    variables:{local:variableAccess('chat'),global:variableAccess('global')},
    chatMetadata:{variables:getVariables()},name1:input.userName,name2:input.characterName,eventSource,eventTypes,
    substituteParams:substitute});
  const silly=Object.freeze({getContext,eventSource,eventTypes,event_types:eventTypes,substituteParams:substitute,
    get chat(){return getContext().chat;},get chatMetadata(){return getContext().chatMetadata;},
    name1:input.userName,name2:input.characterName,
    getCurrentCharacterName:()=>input.characterName});
  const getMvuData=(option={type:'message'})=>{
    if(option.type!=='message')fail('MVU 仅支持消息楼层');
    const row=rowAt(option.message_id);
    const data=mvuAtKey(messageKey(row));
    if(!own(input.mvu,row.id))fail('当前楼层未启用 MVU 或没有快照');
    return clone(data);
  };
  const unsupported=name=>(...args)=>fail(name);
  const mvuEvents=Object.freeze({VARIABLE_INITIALIZED:'mag_variable_initialized',VARIABLE_UPDATE_STARTED:'mag_variable_update_started',COMMAND_PARSED:'mag_command_parsed',SINGLE_VARIABLE_UPDATED:'mag_variable_updated',VARIABLE_UPDATE_ENDED:'mag_variable_update_ended',BEFORE_MESSAGE_UPDATE:'mag_before_message_update'});
  const replaceMvuData=async (data,opt={type:'message'})=>{
    if(!nativeWriting||!nativeDraft||opt.type!=='message'||rowAt(opt.message_id).id!==input.nativeWritableId||!plain(data.stat_data))fail('MVU write outside selected completed message');
    nativeDraft.stat_data=clone(data.stat_data);nativeDraft.display_data=clone(data.stat_data);
  };
  const mvu=Object.freeze({events:mvuEvents,getMvuData,getCurrentMvuData:()=>getMvuData(),replaceMvuData,
    parseMessage:unsupported('Native parsing runs in the host'),parseMessages:unsupported('Native parsing runs in the host')});
  const helper=Object.freeze({
    getVariables,replaceVariables,updateVariablesWith,insertOrAssignVariables,insertVariables,deleteVariable,
    getPreset,getPresetNames,getLoadedPresetName,replacePreset,updatePresetWith,setPreset,updatePreset,
    isPresetNormalPrompt,isPresetSystemPrompt,isPresetPlaceholderPrompt,
    getAllVariables,getScriptWorldbookName:()=>null,getIframeName:()=> 'TH-script--'+input.scriptName+'--'+getScriptId(),
    getChatMessages,getLastMessageId:last,getCurrentMessageId,getScriptId,
    getButtonEvent,getScriptButtons,replaceScriptButtons,appendInexistentScriptButtons,
    appendInexistentScriptButton:appendInexistentScriptButtons,
    updateScriptButtonsWith:fn=>{replaceScriptButtons(sync(fn(getScriptButtons())));return getScriptButtons();},
    getScriptName:()=>input.scriptName,getScriptInfo:()=>input.scriptInfo,
    eventOn,eventOnce,eventMakeFirst,eventMakeLast,eventRemoveListener,eventClearEvent,eventClearListener,eventClearAll,
    eventOnButton:(name,fn)=>eventOn(name.startsWith(buttonPrefix)?name:getButtonEvent(name),fn),
    getCurrentCharacterName:()=>input.characterName,
    errorCatched:fn=>(...args)=>fn(...args),
    waitGlobalInitialized:async name=>{if(!["Mvu","TavernHelper","SillyTavern"].includes(name))fail("Global unavailable: "+name);},
    substitudeMacros:substitute,substituteMacros:substitute,triggerSlash,
    generate:unsupported('模型生成'),generateRaw:unsupported('模型生成'),
    setChatMessages:unsupported('改写聊天正文'),createChatMessages:unsupported('创建聊天消息'),
    deleteChatMessages:unsupported('删除聊天消息'),eventEmit:unsupported('发送宿主事件'),
    registerVariableSchema,registerMvuSchema,
  });
  const readyTasks=[];
  const jq=arg=>typeof arg==='function'?(readyTasks.push(Promise.resolve(arg())),readyTasks[readyTasks.length-1]):fail('DOM/jQuery 操作');
  const scriptLodash=globalThis.__xuyanLocalLodash||lodash;delete globalThis.__xuyanLocalLodash;
  const globals={...helper,z,zod:z,TavernHelper:helper,SillyTavern:silly,Mvu:mvu,_:scriptLodash,tavern_events:eventTypes,event_types:eventTypes,eventTypes,eventSource,
    fetch:unsupported('网络'),XMLHttpRequest:unsupported('网络'),WebSocket:unsupported('网络'),
    require:unsupported('模块'),setTimeout:unsupported('定时器'),setInterval:unsupported('定时器'),
    alert:unsupported('网页弹窗'),prompt:unsupported('网页弹窗'),confirm:unsupported('网页弹窗')};
  globals['$']=jq;
  globals.jQuery=jq;
  globals.window=Object.freeze({...globals});
  for(const name of Object.keys(globals)) Object.defineProperty(globalThis,name,{value:globals[name],configurable:false,writable:false});
  const AsyncFunction=Object.getPrototypeOf(async function(){}).constructor;
  const run=new AsyncFunction(...Object.keys(globals), '"use strict";\n'+source);
  await run(...Object.values(globals));
  await Promise.all(readyTasks);
  if(input.initializing)await fire('app_ready',[]);
  if(input.event===mvuEvents.VARIABLE_INITIALIZED&&nativeDraft){
    await fire(mvuEvents.VARIABLE_INITIALIZED,[nativeDraft,input.mvuSwipeIndex],true);
  } else if(input.event===mvuEvents.VARIABLE_UPDATE_STARTED&&nativeDraft){
    await fire(mvuEvents.VARIABLE_UPDATE_STARTED,[nativeDraft,false],true);
  } else if(input.event===mvuEvents.COMMAND_PARSED&&nativeDraft){
    await fire(mvuEvents.COMMAND_PARSED,[nativeDraft,commands,input.mvuMessageContent],true);
  } else if(input.event===mvuEvents.SINGLE_VARIABLE_UPDATED&&nativeDraft&&input.mvuCommandContext){
    const c=input.mvuCommandContext;
    await fire(mvuEvents.SINGLE_VARIABLE_UPDATED,[nativeDraft.stat_data,c.path,clone(c.old),clone(c.new)],true);
  } else if(input.event==='xuyan_mvu_schema_validate'){
    await validateMvuSchemas();
  } else if(input.event===mvuEvents.VARIABLE_UPDATE_ENDED&&input.mvuPrevious&&nativeDraft){
    await fire(mvuEvents.VARIABLE_UPDATE_ENDED,[nativeDraft,clone(input.mvuPrevious)],true);
  } else if(input.event===mvuEvents.BEFORE_MESSAGE_UPDATE&&input.mvuPrevious&&nativeDraft){
    const row=rowAt(last()), context={variables:nativeDraft,message_id:last(),swipe_id:input.mvuSwipeIndex,message_content:row.message};
    await fire(mvuEvents.BEFORE_MESSAGE_UPDATE,[context],true);
    if(context.variables!==nativeDraft||context.message_id!==last()||context.swipe_id!==input.mvuSwipeIndex)
      fail('MVU lifecycle cannot edit message identity');
    if(context.message_content!==row.message){if(typeof context.message_content!=='string')fail('Invalid message rewrite');rewrittenMessage=context.message_content;}
  } else if(input.event!=='app_ready')await fire(input.event,input.args);
  if(input.event==='message_edited')await fire('message_updated',input.args);
  const nativeMvuState=nativeDraft&&stringify(nativeDraft.stat_data)!==stringify(input.mvu[input.nativeWritableId].stat_data)?nativeDraft.stat_data:undefined;
  await Promise.all(pendingPresetTasks);
  const presetPatch=input.preset&&presetDraft?presetDelta(input.preset,presetDraft):undefined;
  return {variables,once:Array.from(once),buttons,replyIndex,nativeMvuState,rewrittenMessage,
    presetPatch:presetPatch&&Object.keys(presetPatch).length?presetPatch:undefined,
    commands:input.event===mvuEvents.COMMAND_PARSED?commands:undefined,
    schemas:schemaMeta,mvuSchemaRegistered:mvuSchemas.length>0,registeredEvents:callbacks.filter(x=>!x.stopped).map(x=>x.event)};
})
""".trimIndent()
