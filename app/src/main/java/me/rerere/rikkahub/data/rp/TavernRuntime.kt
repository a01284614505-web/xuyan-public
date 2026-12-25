package me.rerere.rikkahub.data.rp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.ai.tools.local.evaluateJavascript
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
) {
    /** Registry deletion removes the removed script's own private variables and event state. */
    fun retainScripts(ids: Set<String>): TavernRuntimeState = copy(
        variables = variables.filterKeys { !it.startsWith("script:") || it.removePrefix("script:") in ids },
        initialized = initialized.intersect(ids),
        once = once.filterKeys { it in ids },
        buttons = buttons.filterKeys { it in ids },
        sourceHashes = sourceHashes.filterKeys { it in ids },
        buttonDefinitions = buttonDefinitions.filterKeys { it in ids },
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
)

private val forbiddenKeys = setOf("__proto__", "prototype", "constructor")
private const val MAX_SCOPE_BYTES = 32 * 1024
private const val MAX_STATE_BYTES = 256 * 1024
private const val MAX_HISTORY_BYTES = 128 * 1024
private const val MAX_HISTORY_MESSAGES = 128
private const val MAX_EVENT_MS = 3_000L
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
    private const val BUTTON_PREFIX = "xuyan_button:"
    private val events = setOf(INIT, MESSAGE_RECEIVED, MESSAGE_SENT, MESSAGE_EDITED, MESSAGE_UPDATED,
        MESSAGE_SWIPED, MESSAGE_DELETED, CHAT_CHANGED)
    private val baseScopes = setOf("chat", "character", "global", "preset")
    fun buttonEvent(name: String) = BUTTON_PREFIX + name

    suspend fun dispatch(
        config: RpConfig,
        messages: List<TavernScriptMessage>,
        event: String,
        args: JsonArray = JsonArray(emptyList()),
        targetScriptId: String? = null,
        mvuData: Map<String, JsonObject> = emptyMap(),
        evaluator: suspend (String, Long) -> String = ::evaluateJavascript,
    ): TavernRuntimeResult {
        val old = config.extensions.tavernRuntimeState
        if (!config.enabled) return TavernRuntimeResult(old, buttons = emptyMap())
        require(event in events || event.startsWith(BUTTON_PREFIX)) { "不支持的脚本事件" }
        val isButton = event.startsWith(BUTTON_PREFIX)
        require(!isButton || targetScriptId != null) { "脚本按钮需要明确目标" }
        require(args.toString().encodeToByteArray().size <= 8192)
        val scripts = config.enabledTavernScripts().filter { targetScriptId == null || it.id == targetScriptId }
        if (scripts.isEmpty()) return TavernRuntimeResult(old, buttons = old.buttons.filterKeys { id ->
            config.enabledTavernScripts().any { it.id == id && it.buttonsEnabled }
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
        val errors = linkedMapOf<String, String>()
        val started = System.nanoTime()
        for (script in scripts.take(MAX_SCRIPTS_PER_EVENT)) {
            currentCoroutineContext().ensureActive()
            val budget = MAX_EVENT_MS - (System.nanoTime() - started) / 1_000_000
            if (budget <= 0) {
                errors[script.id] = "本次事件执行预算已用完，脚本未运行"
                continue
            }
            try {
                require(script.content.encodeToByteArray().size in 1..64 * 1024) { "脚本为空或过大" }
                require(!Regex("""(?m)^\s*(?:import|export)\s+|\bimport\s*\(""").containsMatchIn(script.content)) {
                    "不支持远程/ES Module 导入或导出；请使用独立 JS 脚本"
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
                var nativeBytes = MAX_HISTORY_BYTES
                for ((_, msg) in window.asReversed()) {
                    val data = mvuData[msg.id] ?: continue
                    val size = data.toString().encodeToByteArray().size
                    if (size > nativeBytes || size > MAX_SCOPE_BYTES) continue
                    nativeBytes -= size
                    nativeData[msg.id] = data
                }
                val payload = buildJsonObject {
                    put("scriptId", script.id)
                    put("scriptSourceId", script.sourceId ?: script.id)
                    put("scriptName", script.name.take(256))
                    put("scriptInfo", script.info.take(2048))
                    put("characterName", config.profile.character.take(256))
                    put("userName", config.profile.user.take(256))
                    put("event", event)
                    put("args", args)
                    put("initializing", initializing)
                    put("totalMessages", messages.size)
                    put("messages", buildJsonArray {
                        window.forEach { (index, msg) -> add(buildJsonObject {
                            put("id", msg.id)
                            put("message_id", index)
                            put("role", msg.role)
                            put("name", msg.name.take(256))
                            put("message", msg.message)
                        }) }
                    })
                    put("variables", JsonObject(selectedVariables))
                    put("mvu", JsonObject(nativeData))
                    put("once", buildJsonArray {
                        if (!initializing) state.once[script.id].orEmpty().sorted().take(128).forEach { add(JsonPrimitive(it)) }
                    })
                    put("buttons", JsonArray(currentButtons.map { buildJsonObject {
                        put("name", it.name); put("visible", it.visible)
                    } }))
                    put("buttonsEnabled", script.buttonsEnabled)
                    put("allowedEvents", buildJsonArray { events.sorted().forEach { add(JsonPrimitive(it)) } })
                }
                val code = TAVERN_JS + "(" + JsonPrimitive(payload.toString()) + "," + JsonPrimitive(script.content) + ")"
                val envelope = Json.parseToJsonElement(evaluator(code, budget)).jsonObject
                envelope["error"]?.let { error(it.jsonPrimitive.content.take(300)) }
                val result = Json.parseToJsonElement(envelope["result"]?.jsonPrimitive?.content ?: error("脚本未返回 JSON")).jsonObject
                val returned = result["variables"]?.jsonObject ?: error("脚本变量缺失")
                require(returned.keys.all { it in keys }) { "脚本试图越权修改变量作用域" }
                val changed = returned.mapValues { (_, value) -> value.jsonObject.also(::validateScope) }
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
                )
                require(candidate.variables.size <= 512)
                require(Json.encodeToString(candidate).encodeToByteArray().size <= MAX_STATE_BYTES) { "脚本变量总量超过上限" }
                state = candidate
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Individual script transaction fails closed; never apply partial variable/once/button changes.
                errors[script.id] = (e.message ?: "脚本执行失败").take(300)
            }
        }
        val enabledIds = config.enabledTavernScripts().filter { it.buttonsEnabled }.map { it.id }.toSet()
        return TavernRuntimeResult(state, errors, state.buttons.filterKeys { it in enabledIds })
    }

    private fun validateScope(scope: JsonObject) {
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
(function(raw, source) {
  'use strict';
  const parse = JSON.parse, stringify = JSON.stringify;
  const own = (o, k) => Object.prototype.hasOwnProperty.call(o, k);
  const clone = value => parse(stringify(value));
  const fail = what => { throw new Error('不支持或未授权：' + what); };
  const sync = value => {
    if (value && typeof value.then === 'function') fail('异步 Promise 回调');
    return value;
  };
  const input = parse(raw), variables = clone(input.variables), allowedKeys = new Set(Object.keys(variables));
  const once = new Set(input.once), callbacks = [], allowedEvents = new Set(input.allowedEvents);
  const buttonPrefix = 'xuyan_button:';
  let buttons = clone(input.buttons), writing = input.initializing;
  const plain = v => v !== null && typeof v === 'object' && !Array.isArray(v);
  const key = k => {
    k = String(k);
    if (k === '__proto__' || k === 'prototype' || k === 'constructor' || k.length > 256) fail('变量路径');
    return k;
  };
  const path = (o, p) => {
    if (Array.isArray(p)) return p.map(key);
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
      if (id !== undefined && id !== input.scriptId && id !== input.scriptSourceId) fail('跨脚本变量');
      return 'script:' + input.scriptId;
    }
    if (opt.type === 'message') return messageKey(rowAt(opt.message_id));
    fail('变量作用域');
  };
  const mvuAtKey = k => k.startsWith('message:') ? input.mvu[k.slice(8)] || {} : {};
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
    const next=sync(fn(getVariables(opt)));
    replaceVariables(next,opt);
    return getVariables(opt);
  };
  const insertOrAssignVariables=(value,opt)=>updateVariablesWith(v=>merge(v,value),opt);
  const insertVariables=(value,opt)=>updateVariablesWith(v=>defaultsDeep(v,value),opt);
  const deleteVariable=(p,opt)=>{
    let deleted=false;
    const values=updateVariablesWith(v=>{deleted=unset(v,p);return v;},opt);
    return {variables:values,delete_occurred:deleted};
  };
  const getScriptId=()=>input.scriptSourceId;
  const getCurrentMessageId=()=>Number.isInteger(input.args[0])?input.args[0]:last();
  const getChatMessages=(range, opt={})=>{
    if(opt.include_swipes===true) fail('未选中的消息版本');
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
    if(input.messages.length && low < input.messages[0].message_id && low < input.totalMessages)
      fail('历史消息超出本次读取预算');
    return input.messages.filter(r=>r.message_id>=low&&r.message_id<=high&&(!opt.role||opt.role==='all'||opt.role===r.role))
      .map(r=>({message_id:r.message_id, role:r.role, name:r.name, message:r.message, is_hidden:false,
        data:clone(readKey(messageKey(r))), extra:{}}));
  };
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
  const register=(event,fn,isOnce,order=0)=>{
    if(typeof event!=='string'||(!allowedEvents.has(event)&&!event.startsWith(buttonPrefix)))fail('事件 '+String(event));
    if(typeof fn!=='function'||callbacks.length>=128)fail('事件监听函数');
    const existing=callbacks.find(x=>x.event===event&&x.fn===fn&&!x.stopped);
    if(existing)return {stop:()=>{existing.stopped=true;}};
    const entry={event,fn,isOnce,order,stopped:false,id:event+':'+callbacks.length};
    callbacks.push(entry);
    return {stop:()=>{entry.stopped=true;}};
  };
  const eventOn=(event,fn)=>register(event,fn,false);
  const eventOnce=(event,fn)=>register(event,fn,true);
  const fire=(event,args)=>{
    writing=true;
    const handlers=callbacks.filter(x=>x.event===event&&!x.stopped).sort((a,b)=>a.order-b.order);
    for(const item of handlers){
      if(item.stopped||(item.isOnce&&once.has(item.id)))continue;
      sync(item.fn(...clone(args)));
      if(item.isOnce)once.add(item.id);
    }
  };
  const eventTypes=Object.freeze({
    APP_READY:'app_ready', MESSAGE_RECEIVED:'message_received',MESSAGE_SENT:'message_sent',
    MESSAGE_EDITED:'message_edited',MESSAGE_UPDATED:'message_updated',MESSAGE_SWIPED:'message_swiped',
    MESSAGE_DELETED:'message_deleted',CHAT_CHANGED:'chat_id_changed'
  });
  const eventSource=Object.freeze({on:eventOn,once:eventOnce,
    removeListener:(event,fn)=>{callbacks.filter(x=>x.event===event&&x.fn===fn).forEach(x=>x.stopped=true);}
  });
  const getContext=()=>Object.freeze({chat:getChatMessages(String(input.messages[0]?.message_id ?? 0)+'-{{lastMessageId}}').map(r=>({
    name:r.name,mes:r.message,is_user:r.role==='user',is_system:false,extra:r.extra,variables:[r.data]})),
    chatMetadata:{variables:getVariables({type:'chat'})},name1:input.userName,name2:input.characterName,eventSource,eventTypes});
  const silly=Object.freeze({getContext,eventSource,eventTypes,getCurrentCharacterName:()=>input.characterName});
  const getMvuData=(option={type:'message'})=>{
    if(option.type!=='message')fail('MVU 仅支持消息楼层');
    return clone(input.mvu[rowAt(option.message_id).id]||{});
  };
  const unsupported=name=>(...args)=>fail(name);
  const mvu=Object.freeze({getMvuData,getCurrentMvuData:()=>getMvuData(),
    replaceMvuData:unsupported('原生 MVU 变量只读'),parseMessage:unsupported('由原生 MVU 处理完整回复')});
  const helper=Object.freeze({
    getVariables,replaceVariables,updateVariablesWith,insertOrAssignVariables,insertVariables,deleteVariable,
    getAllVariables:()=>merge({},getVariables({type:'global'}),getVariables({type:'character'}),getVariables({type:'script'}),getVariables({type:'chat'})),
    getChatMessages,getLastMessageId:last,getCurrentMessageId,getScriptId,
    getButtonEvent,getScriptButtons,replaceScriptButtons,appendInexistentScriptButtons,
    appendInexistentScriptButton:appendInexistentScriptButtons,
    updateScriptButtonsWith:fn=>{replaceScriptButtons(sync(fn(getScriptButtons())));return getScriptButtons();},
    getScriptName:()=>input.scriptName,getScriptInfo:()=>input.scriptInfo,
    eventOn,eventOnce,eventMakeFirst:(e,f)=>register(e,f,false,-1),eventMakeLast:(e,f)=>register(e,f,false,1),
    eventOnButton:(name,fn)=>eventOn(getButtonEvent(name),fn),
    getCurrentCharacterName:()=>input.characterName,
    errorCatched:fn=>(...args)=>sync(fn(...args)),
    substitudeMacros:text=>String(text).replace(/\{\{(char|user|lastMessageId|currentMessageId)\}\}/g,(_,m)=>
      m==='char'?input.characterName:m==='user'?input.userName:m==='lastMessageId'?String(last()):String(getCurrentMessageId())),
    triggerSlash:unsupported('Slash 命令'),generate:unsupported('模型生成'),generateRaw:unsupported('模型生成'),
    setChatMessages:unsupported('改写聊天正文'),createChatMessages:unsupported('创建聊天消息'),
    deleteChatMessages:unsupported('删除聊天消息'),eventEmit:unsupported('发送宿主事件'),
    registerVariableSchema:unsupported('Zod 变量 UI schema'),
  });
  const jq=arg=>typeof arg==='function'?sync(arg()):fail('DOM/jQuery 操作');
  const globals={...helper,TavernHelper:helper,SillyTavern:silly,Mvu:mvu,_:lodash,tavern_events:eventTypes,eventTypes,eventSource,
    fetch:unsupported('网络'),XMLHttpRequest:unsupported('网络'),WebSocket:unsupported('网络'),
    require:unsupported('模块'),setTimeout:unsupported('定时器'),setInterval:unsupported('定时器'),
    alert:unsupported('网页弹窗'),prompt:unsupported('网页弹窗'),confirm:unsupported('网页弹窗')};
  globals['$']=jq;
  globals.jQuery=jq;
  globals.window=Object.freeze({...globals});
  for(const name of Object.keys(globals)) Object.defineProperty(globalThis,name,{value:globals[name],configurable:false,writable:false});
  const run=new Function(...Object.keys(globals), '"use strict";\n'+source);
  sync(run(...Object.values(globals)));
  if(input.initializing)fire('app_ready',[]);
  if(input.event!=='app_ready')fire(input.event,input.args);
  return {variables,once:Array.from(once),buttons};
})
""".trimIndent()
