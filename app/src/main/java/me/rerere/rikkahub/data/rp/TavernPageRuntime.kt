package me.rerere.rikkahub.data.rp

import com.dokar.quickjs.quickJs
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.jsoup.Jsoup

internal data class PageFrame(
    val encoded: String?,
    val choices: List<String>,
    val draft: String?,
    val warnings: List<String>,
    val readingText: List<String>,
    val send: StAction.Send? = null,
    val mutation: TavernPageMutation? = null,
)

/** One bounded VM per authorised page. The sole bound function is a budgeted inert HTML fragment parser. */
internal const val TAVERN_FRAME_RENDERED = -1
internal suspend fun runTavernPage(input: JsonObject, choose: suspend (PageFrame) -> Int?) =
    withContext(Dispatchers.Default) {
        quickJs(Dispatchers.Default) {
            memoryLimit = 48L * 1024 * 1024
            maxStackSize = 384L * 1024
            evaluationTimeoutMillis = 750L
            val fragments = TavernDynamicMarkup()
            function("__xuyanTavernFragment") { args -> fragments.parse(args.single() as String) }
            val raw = input.toString()
            require(raw.length <= 1500000) { "页面数据过大" }
            evaluate<String>(pageRuntime + "(" + JsonPrimitive(raw) + ")")
            var click: Int? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                val index = click
                if (index == TAVERN_FRAME_RENDERED) evaluate<String>("__pageRendered()")
                else if (index != null) evaluate<String>("__page($index)")
                val result = evaluate<String>("__page()")
                require(result.length <= 524288) { "页面输出超过 512K 字符" }
                val frame = Json.parseToJsonElement(result).jsonObject
                val html = frame.getValue("html").jsonPrimitive.content
                val choices = frame.getValue("choices").jsonArray.map { it.jsonPrimitive.content }
                require(choices.size <= 48 && choices.all { it.isNotBlank() && it.length <= 200 }) { "选项过多、过长或没有名称" }
                val draft = frame["draft"]?.jsonPrimitive?.content
                require(draft == null || (index != null && index >= 0 && draft.length in 1..4096 && draft.isNotBlank() &&
                    !draft.trimStart().startsWith("/") && draft.none(Char::isISOControl))) { "草稿无效" }
                val sendRaw = (frame["send"] as? JsonPrimitive)?.content
                val send = sendRaw?.let { parseStAction(it) as? StAction.Send ?: error("Invalid story send") }
                val mutation = (frame["mutation"] as? JsonObject)?.let { TavernPageMutation.parse(it) }
                require((send == null && mutation == null) || index != null && index >= 0 && input["interactive"] == JsonPrimitive(true)) {
                    "Only an authorised inline click may write story state or send"
                }
                val warnings = input.getValue("warnings").jsonArray.map { "MVU · " + it.jsonPrimitive.content }.toMutableList()
                // Preserve the existing WebView ceilings. Long documents remain readable and
                // selectable in native lazy paragraphs without creating a fleet of WebViews.
                val long = html.length > 65536 || html.encodeToByteArray().size > 100000
                val reading = if (long) {
                    warnings += "排版超出静态视图上限，改用分段纯文本，选项仍可操作。"
                    val body = Jsoup.parseBodyFragment(html).body()
                    body.select("script,style,iframe,object,embed,template").remove()
                    body.wholeText().chunked(2048)
                } else emptyList()
                val encoded = if (long || html.isBlank()) null else RpStaticBeauty.encodeDirect(html)
                require(encoded != null || reading.isNotEmpty() || choices.isNotEmpty() || draft != null || send != null || mutation != null) { "没有可显示的页面内容" }
                click = choose(PageFrame(encoded, choices, draft, warnings, reading, send, mutation)) ?: break
                require(click == TAVERN_FRAME_RENDERED && index == null || click in choices.indices) { "选项已失效" }
            }
        }
    }

private val pageRuntime = """
(function(raw) {
  'use strict';
  const input = JSON.parse(raw), stringify = JSON.stringify, copy = x => JSON.parse(stringify(x));
  const parseFragment=globalThis.__xuyanTavernFragment;
  delete globalThis.__xuyanTavernFragment;
  const record = Object.create, setPrototype = Object.setPrototypeOf, isArray = Array.isArray;
  const fail = msg => { throw Error('互动预览不支持或未授权 · ' + msg); };
  const esc = s => String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');
  const ready = [], load = [], events=[];
  const eventTypes=Object.freeze({APP_READY:'app_ready',MESSAGE_RECEIVED:'message_received',MESSAGE_SENT:'message_sent',
    MESSAGE_EDITED:'message_edited',MESSAGE_UPDATED:'message_updated',MESSAGE_SWIPED:'message_swiped',MESSAGE_DELETED:'message_deleted',
    CHAT_CHANGED:'chat_id_changed',USER_MESSAGE_RENDERED:'user_message_rendered',CHARACTER_MESSAGE_RENDERED:'character_message_rendered'});
  const mvuEvents=Object.freeze({VARIABLE_UPDATE_ENDED:'mag_variable_update_ended',BEFORE_MESSAGE_UPDATE:'mag_before_message_update'});
  const allowedEvents=new Set([...Object.values(eventTypes),...Object.values(mvuEvents)]);
  const register=(kind,fn,once=false,first=false)=>{
    if(!allowedEvents.has(kind)||typeof fn!=='function'||events.length>=128)fail('Page event: '+kind);
    const entry={kind,fn,once,stopped:false};if(first)events.unshift(entry);else events.push(entry);return {stop:()=>entry.stopped=true};
  };
  const eventOn=(e,f)=>register(e,f),eventOnce=(e,f)=>register(e,f,true),eventMakeFirst=(e,f)=>register(e,f,false,true),eventMakeLast=(e,f)=>register(e,f);
  const eventRemoveListener=(e,f)=>events.filter(x=>x.kind===e&&x.fn===f).forEach(x=>x.stopped=true);
  const emitRendered=async()=>{const kind=input.role==='assistant'?eventTypes.CHARACTER_MESSAGE_RENDERED:eventTypes.USER_MESSAGE_RENDERED;
    for(const e of events.slice())if(e.kind===kind&&!e.stopped){if(e.once)e.stopped=true;await e.fn(input.index,'normal');}};
  let rendered=false;
  let controls = [], draft, send, pendingSend, pending = 0, failure, clicking=false;
  let chat=copy(input.chat||{}), messageVars=copy(input.messageVariables||{}), native=input.native?copy(input.native):undefined;
  let changes=Object.create(null);
  const own=(o,k)=>Object.prototype.hasOwnProperty.call(o,k);
  const safeKey=k=>typeof k==='string'&&k.length>0&&k.length<=256&&!['__proto__','constructor','prototype'].includes(k);
  const obj=v=>v!==null&&typeof v==='object'&&!Array.isArray(v);
  const checked=v=>{if(!obj(v))fail('JSON object required');return copy(v);};
  const writable=()=>{if(!input.interactive||!clicking)fail('Write requires an authorised inline click');};
  function track(value) {
    if (value && typeof value.then === 'function') {
      pending++;
      Promise.resolve(value).then(()=>pending--, e=>{ failure=String(e); pending--; });
    }
  }
  function listen(type, fn) {
    if (type === 'DOMContentLoaded') ready.push(fn);
    else if (type === 'load') load.push(fn);
    else fail(type);
  }
  class Node {
    constructor({tag, attrs={}, children=[]}) {
      this.tagName = tag.toUpperCase();
      this.attrs = Object.assign(Object.create(null), attrs);
      this.nodes = [];
      this.listeners = new Set();
      if (attrs.onclick) this.onclick = new Function('event', attrs.onclick);
      for (const child of children) this.append(typeof child==='string'?child:new Node(child));
    }
    get id(){return this.attrs.id||''}
    set id(v){this.attrs.id=String(v)}
    get className(){return this.attrs.class||''}
    set className(v){this.attrs.class=String(v)}
    get style(){
      const declarations=()=> (this.attrs.style||'').split(';').map(x=>x.trim()).filter(Boolean);
      const css=k=>String(k).replace(/[A-Z]/g,c=>'-'+c.toLowerCase());
      const matches=(x,k)=>x.split(':')[0].trim().toLowerCase()===css(k);
      return new Proxy({},{
        get:(_,k)=>k==='cssText'?this.attrs.style||'':
          (declarations().reverse().find(x=>matches(x,k))||'').split(':').slice(1).join(':').trim(),
        set:(_,k,v)=>{
          if(k==='cssText')this.attrs.style=String(v);
          else {
            const rest=declarations().filter(x=>!matches(x,k));
            if(v!=='')rest.push(css(k)+':'+v);
            this.attrs.style=rest.join(';');
          }
          return true;
        }
      });
    }
    get classList(){
      const names=()=>new Set(this.className.split(/\s+/).filter(Boolean));
      const change=(k,v)=>{const s=names();if(v)s.add(k);else s.delete(k);this.className=[...s].join(' ');return v;};
      return {contains:k=>names().has(k),add:(...ks)=>ks.forEach(k=>change(k,true)),
        remove:(...ks)=>ks.forEach(k=>change(k,false)),toggle:(k,v)=>change(k,v??!names().has(k))};
    }
    get dataset(){
      const data=Object.create(null);
      for(const k of Object.keys(this.attrs))if(k.startsWith('data-'))
        data[k.slice(5).replace(/-([a-z])/g,(_,c)=>c.toUpperCase())]=this.attrs[k];
      return Object.freeze(data);
    }
    getAttribute(k){return this.attrs[k]??null}
    setAttribute(k,v){if(!/^[a-z][\w-]*$/i.test(k)||/^on/i.test(k))fail(k);this.attrs[k]=String(v)}
    removeAttribute(k){delete this.attrs[k]}
    get hidden(){return 'hidden' in this.attrs}
    set hidden(v){if(v)this.attrs.hidden='';else delete this.attrs.hidden}
    get disabled(){return 'disabled' in this.attrs}
    set disabled(v){if(v)this.attrs.disabled='';else delete this.attrs.disabled}
    get children(){return this.nodes.filter(x=>x instanceof Node)}
    get parentNode(){return this.parentElement??null}
    get firstElementChild(){return this.children[0]??null}
    get lastElementChild(){return this.children[this.children.length-1]??null}
    get childNodes(){return this.nodes.slice()}
    get value(){return this.attrs.value||''} set value(v){this.attrs.value=String(v??'')}
    get checked(){return own(this.attrs,'checked')} set checked(v){if(v)this.attrs.checked='';else delete this.attrs.checked;}
    get title(){return this.attrs.title||''} set title(v){this.attrs.title=String(v??'')}
    get previousElementSibling(){const siblings=this.parentElement?.children||[];return siblings[siblings.indexOf(this)-1]??null;}
    get nextElementSibling(){const siblings=this.parentElement?.children||[];return siblings[siblings.indexOf(this)+1]??null;}
    get textContent(){return this.nodes.map(x=>typeof x==='string'?x:x.textContent).join('')}
    set textContent(v){this.replaceChildren(String(v??''))}
    get innerText(){return this.textContent}
    set innerText(v){this.textContent=v}
    get innerHTML(){return this.nodes.map(x=>typeof x==='string'?esc(x):x.render(false)).join('')}
    set innerHTML(v){this.replaceChildren(...fragmentNodes(v))}
    get outerHTML(){return this.render(false)}
    set outerHTML(v){const parent=this.parentElement;if(parent){this.before(...fragmentNodes(v));this.remove();}}
    insertAdjacentHTML(position,html){const nodes=fragmentNodes(html);switch(String(position).toLowerCase()){
      case 'beforebegin':this.before(...nodes);break;case 'afterbegin':this.prepend(...nodes);break;
      case 'beforeend':this.append(...nodes);break;case 'afterend':this.after(...nodes);break;default:fail('Insert position');}}
    insertAt(index,...xs){
      for(const x of xs){
        if(x instanceof Node){if(x.tagName==='FRAGMENT'){const children=x.nodes.slice();this.insertAt(index,...children);index+=children.length;x.nodes=[];continue;}
          for(let p=this;p;p=p.parentElement)if(p===x)fail('DOM cycle');
          if(x.parentElement===this&&this.nodes.indexOf(x)<index)index--;
          x.remove();x.parentElement=this;this.nodes.splice(index++,0,x);
        }else this.nodes.splice(index++,0,String(x));
      }
    }
    appendChild(x){this.insertAt(this.nodes.length,x);return x}
    append(...xs){this.insertAt(this.nodes.length,...xs)}
    prepend(...xs){this.insertAt(0,...xs)}
    before(...xs){const p=this.parentElement;if(p)p.insertAt(p.nodes.indexOf(this),...xs)}
    after(...xs){const p=this.parentElement;if(p)p.insertAt(p.nodes.indexOf(this)+1,...xs)}
    replaceChildren(...xs){for(const n of this.children)n.parentElement=null;this.nodes=[];this.append(...xs);}
    remove(){const p=this.parentElement;if(p)p.nodes=p.nodes.filter(x=>x!==this);this.parentElement=null}
    matches(s){
      if(typeof s!=='string'||s.length>256)fail('Selector length');
      if(s.includes(','))return s.split(',').some(x=>this.matches(x.trim()));
      const words=s.trim().split(/\s+/);
      if(words.length>1){if(!this.matches(words.pop()))return false;let el=this.parentElement;
        while(words.length){const wanted=words.pop();while(el&&!el.matches(wanted))el=el.parentElement;if(!el)return false;el=el.parentElement;}return true;}
      const tokens=s.match(/(?:^[a-zA-Z][\w-]*|^\*|[.#][\w-]+|\[[\w-]+(?:=(?:"[^"\]]*"|'[^'\]]*'|[\w-]+))?\])/g)||[];
      if(tokens.join('')!==s||!tokens.length)fail('Unsupported selector '+s);
      return tokens.every(t=>{
        if(t==='*')return true;
        if(t[0]==='#')return this.id===t.slice(1);
        if(t[0]==='.')return this.classList.contains(t.slice(1));
        if(t[0]==='['){const [k,v]=t.slice(1,-1).split('=');return own(this.attrs,k)&&(v===undefined||this.attrs[k]===v.replace(/^["']|["']$/g,''));}
        return this.tagName===t.toUpperCase();
      });
    }
    closest(s){let el=this;while(el&&!el.matches(s))el=el.parentElement;return el??null;}
    querySelectorAll(s){return this.children.flatMap(x=>x.matches(s)?[x,...x.querySelectorAll(s)]:x.querySelectorAll(s));}
    querySelector(s){return this.querySelectorAll(s)[0]??null}
    addEventListener(type,fn,options){if(type!=='click'||options)fail(type);this.listeners.add(fn)}
    removeEventListener(type,fn){if(type!=='click')fail(type);this.listeners.delete(fn)}
    hasDelegatedClick(){let parent=this.parentElement;while(parent){if([...parent.listeners].some(fn=>fn.delegate&&this.closest(fn.delegate)===this))return true;parent=parent.parentElement;}return false;}
    render(collect){
      if(this.hidden || /display\s*:\s*none/i.test(this.attrs.style||''))return '';
      if(collect && (this.onclick || [...this.listeners].some(fn=>!fn.delegate) || this.hasDelegatedClick())){
        if(!this.disabled)controls.push(this);
        return '';
      }
      if(this.tagName==='FRAGMENT')return this.nodes.map(x=>typeof x==='string'?esc(x):x.render(collect)).join('');
      const tag=this.tagName==='BODY'?'div':this.tagName.toLowerCase();
      const attrs=Object.keys(this.attrs).filter(k=>['style','id','class','open','colspan','rowspan','value','max'].includes(k))
        .map(k=>' '+k+'="'+esc(this.attrs[k])+'"').join('');
      const html=this.nodes.map(x=>typeof x==='string'?esc(x):x.render(collect)).join('');
      return '<'+tag+attrs+'>'+html+'</'+tag+'>';
    }
  }
  const fragmentNodes=html=>JSON.parse(parseFragment(String(html??''))).map(x=>typeof x==='string'?x:new Node(x));
  const body=new Node(input.tree);
  const document={body,addEventListener:(type,fn)=>type==='click'?body.addEventListener(type,fn):listen(type,fn),createElement:tag=>{tag=String(tag).toLowerCase();if(!/^[a-z][a-z0-9-]{0,40}$/.test(tag)||/^(script|iframe|object|embed|link|base|meta|form)$/i.test(tag))fail('Unsafe dynamic element');return new Node({tag});},
    createDocumentFragment:()=>new Node({tag:'fragment'}),createTextNode:v=>String(v),
    getElementById:id=>body.querySelector('#'+id),
    querySelector:s=>body.querySelector(s),querySelectorAll:s=>body.querySelectorAll(s)};
  const current=id=>id===input.index||id===String(input.index)||id===-1||id==='-1'||
    id==='{{lastMessageId}}'||id==='latest'||id===undefined;
  const normalizeId=id=>{
    if(current(id))return input.index;
    const n=Number(id);if(!Number.isInteger(n))fail('Message floor');return n<0?input.index+1+n:n;
  };
  const rowAt=id=>{
    const i=normalizeId(id);
    if(i===input.index)return {index:i,role:input.role,name:input.name,message:input.message,data:getVariables({type:'message'}),native};
    const row=(input.rows||[]).find(x=>x.index===i);if(!row)fail('Floor outside local read budget');return row;
  };
  const scope=({type='chat',message_id}={})=>{
    if(type==='chat')return 'chat';
    if(type==='message'&&current(message_id))return 'message';
    fail('Only current chat/message writes');
  };
  const getVariables=(opt={type:'chat'})=>{
    if(opt.type==='message'&&!current(opt.message_id))return copy(rowAt(opt.message_id).data);
    return copy(scope(opt)==='chat'?chat:Object.assign({},messageVars,native||{}));
  };
  const replaceVariables=(value,opt)=>{
    writable();const kind=scope(opt);value=checked(value);
    if(kind==='chat'){chat=value;changes.chat=copy(chat);}
    else {
      for(const k of ['stat_data','display_data','delta_data','initialized_lorebooks'])if(own(value,k)){
        if(!native||stringify(value[k])!==stringify(native[k]))fail('Use Mvu.replaceMvuData for native values');
        delete value[k];
      }
      messageVars=value;changes.message=copy(messageVars);
    }
  };
  const updateVariablesWith=(fn,opt)=>{
    const before=getVariables(opt),next=fn(before);
    const apply=v=>{replaceVariables(v,opt);return getVariables(opt);};
    return next&&typeof next.then==='function'?next.then(apply):apply(next);
  };
  const mergeVariables=(before,patch,overwrite)=>{
    for(const k of Object.keys(checked(patch))){if(!safeKey(k))fail('Variable key');
      if(obj(patch[k])&&obj(before[k]))before[k]=mergeVariables(before[k],patch[k],overwrite);
      else if(overwrite||!own(before,k))before[k]=copy(patch[k]);
    }return before;
  };
  const insertOrAssignVariables=(patch,opt)=>{const next=mergeVariables(getVariables(opt),patch,true);replaceVariables(next,opt);return getVariables(opt);};
  const insertVariables=(patch,opt)=>{const next=mergeVariables(getVariables(opt),patch,false);replaceVariables(next,opt);return getVariables(opt);};
  const deleteVariable=(path,opt)=>{
    const value=getVariables(opt),keys=String(path).replace(/\[(\d+)\]/g,'.$1').split('.');
    if(!keys.every(safeKey))fail('Variable path');let target=value;
    for(const k of keys.slice(0,-1)){if(!obj(target)||!own(target,k))return {variables:getVariables(opt),delete_occurred:false};target=target[k];}
    const k=keys[keys.length-1];if(!obj(target)||!own(target,k))return {variables:getVariables(opt),delete_occurred:false};
    delete target[k];replaceVariables(value,opt);return {variables:getVariables(opt),delete_occurred:true};
  };
  const books=()=>input.books??fail('请单独允许读取世界书');
  const helper=Object.freeze({
    getCurrentMessageId:()=>input.index,getLastMessageId:()=>input.index,
    getChatMessages:(id,opt={})=>{
      if(opt.include_swipes!==undefined&&opt.include_swipes!==false)fail('Unselected swipes');
      if(opt.hide_state==='hidden')return [];
      if(opt.role!==undefined&&!['all','assistant','user','system'].includes(opt.role))fail('Role filter');
      let lo,hi;
      if(typeof id==='string'&&!current(id)){
        const m=/^(-?\d+)\s*-\s*(-?\d+)$/.exec(id.replace(/\{\{lastMessageId\}\}/g,String(input.index)));
        if(m){lo=normalizeId(m[1]);hi=normalizeId(m[2]);}else lo=hi=normalizeId(id);
      }else if(id===undefined){lo=0;hi=input.index;}else lo=hi=normalizeId(id);
      if(hi<lo||hi<0||lo>input.index)return [];
      lo=Math.max(0,lo);hi=Math.min(input.index,hi);if(hi-lo>=64)fail('History read budget');
      const rows=[];for(let i=lo;i<=hi;i++){const row=rowAt(i);if(!opt.role||opt.role==='all'||opt.role===row.role)
        rows.push({message_id:i,name:row.name,message:row.message,role:row.role,data:copy(row.data),extra:{},is_hidden:false});}
      return rows;
    },
    getVariables,replaceVariables,updateVariablesWith,insertOrAssignVariables,insertVariables,deleteVariable,
    getWorldbookNames:()=>Object.keys(books()),
    getChatWorldbookName:name=>{
      if(name!=='current')fail('其他聊天');
      return books().current?'current':null;
    },
    getWorldbook:async name=>{
      if(name!=='current'||!books().current)fail('未绑定的世界书');
      return copy(books().current);
    },
    triggerSlash:cmd=>{
      if(typeof cmd!=='string'||cmd.length>4096||/[\x00-\x1f]/.test(cmd)||!clicking)fail('Slash command requires click');
      for(const raw of cmd.split('|')){
        const line=raw.trim();
        if(/^\/setinput +.+$/i.test(line)&&draft===undefined&&send===undefined&&!pendingSend)draft=line.slice(10).trim();
        else if(input.interactive&&/^\/send(?:as)? +.+$/i.test(line)&&draft===undefined&&send===undefined&&!pendingSend)pendingSend=line;
        else if(input.interactive&&line==='/trigger'&&pendingSend&&send===undefined){send=pendingSend;pendingSend=undefined;}
        else fail('Unsupported slash command or multiple sends');
      }return '';
    }
  });
  const getMvuData=({type='message',message_id}={})=>{
    if(type!=='message')fail('Native MVU message scope');
    const data=current(message_id)?native:rowAt(message_id).native;
    if(!data)fail('Native MVU unavailable');return copy(data);
  };
  const replaceMvuData=async (data,opt={type:'message'})=>{
    writable();if(scope(opt)!=='message')fail('Only current MVU floor');getMvuData(opt);data=checked(data);
    if(!obj(data.stat_data))fail('MVU stat_data required');
    native=Object.assign({},native,{stat_data:copy(data.stat_data),display_data:copy(data.stat_data)});
    changes.statData=copy(data.stat_data);
  };
  const jq=x=>{
    if(typeof x==='function'){ready.push(x);return;}
    const list=typeof x==='string'?(x.trimStart().startsWith('<')?fragmentNodes(x).filter(n=>n instanceof Node):body.querySelectorAll(x)):x===document?[body]:Array.isArray(x)?x:[x];
    const api={on:(t,selector,fn)=>{
        if(typeof selector==='function')list.forEach(n=>n.addEventListener(t,selector));
        else {if(t!=='click'||typeof fn!=='function')fail('Delegated event');
          list.forEach(n=>{const wrap=function(e){const match=e.target.closest(selector);if(match)return fn.call(match,e);};wrap.delegate=selector;n.addEventListener(t,wrap);});}
        return api;},
      text:v=>{if(v===undefined)return list.map(n=>n.textContent).join('');list.forEach(n=>n.textContent=v);return api;},
      attr:(name,value)=>{if(value===undefined)return list[0]?.getAttribute(name);list.forEach(n=>n.setAttribute(name,value));return api;},
      addClass:name=>{list.forEach(n=>n.classList.add(...String(name).split(/\s+/)));return api;},
      removeClass:name=>{list.forEach(n=>n.classList.remove(...String(name).split(/\s+/)));return api;},
      show:()=>{list.forEach(n=>n.style.display='');return api;},hide:()=>{list.forEach(n=>n.style.display='none');return api;},
      html:v=>{if(v===undefined)return list[0]?.innerHTML;list.forEach(n=>n.innerHTML=v);return api;},
      append:v=>{list.forEach((n,i)=>n.append(...(typeof v==='string'?fragmentNodes(v):i===0?[v]:[])));return api;},
      prepend:v=>{list.forEach((n,i)=>n.prepend(...(typeof v==='string'?fragmentNodes(v):i===0?[v]:[])));return api;},
      empty:()=>{list.forEach(n=>n.replaceChildren());return api;},find:s=>jq(list.flatMap(n=>n.querySelectorAll(s))),
      closest:s=>jq(list.map(n=>n.closest(s)).filter(Boolean)),
      val:v=>{if(v===undefined)return list[0]?.value;list.forEach(n=>n.value=v);return api;},
      css:(k,v)=>{if(v===undefined)return list[0]?.style[k];list.forEach(n=>n.style[k]=v);return api;},
      each:fn=>{list.forEach((n,i)=>fn.call(n,i,n));return api;},ready:fn=>{ready.push(fn);return api;},
      data:name=>list[0]?.dataset[name],get:i=>list[i],length:list.length};
    return api;
  };
  const splitPath=(obj,path)=>{
    const parts=Array.isArray(path)?path.map(String):own(obj||{},String(path))?[String(path)]:String(path).replace(/\[(?:"([^"]*)"|'([^']*)'|(\d+))\]/g,(_,a,b,c)=>'.'+(a??b??c)).split('.');
    if(parts.length>32||!parts.every(safeKey))fail('Variable path');return parts;
  };
  const get=(obj,path,fallback)=>{
    for(const k of splitPath(obj,path)){if(obj==null||!own(Object(obj),k))return fallback;obj=obj[k];}
    return obj===undefined?fallback:obj;
  };
  const set=(target,path,value)=>{
    const steps=splitPath(target,path);let node=target;
    if(!node||typeof node!=='object')fail('Variable object');
    for(let i=0;i<steps.length-1;i++){const k=steps[i];if(!own(node,k)||node[k]===null||typeof node[k]!=='object')node[k]=/^\d+$/.test(steps[i+1])&&Number(steps[i+1])<4096?[]:{};node=node[k];}
    node[steps[steps.length-1]]=value;return target;
  };
  const unset=(target,path)=>{const p=splitPath(target,path),key=p.pop();let node=target;for(const k of p){if(!node||!own(node,k))return false;node=node[k];}if(!node||!own(node,key))return false;delete node[key];return true;};
  const lodash=Object.freeze({get,set,unset,update:(o,p,f)=>set(o,p,f(get(o,p))),cloneDeep:copy,has:(o,p)=>get(o,p)!==undefined,
    clamp:(n,lo,hi)=>Math.min(Math.max(Number(n),Number(lo)),Number(hi)),isArray:Array.isArray,isPlainObject:obj,
    isEmpty:o=>o==null||Object.keys(o).length===0,merge:(o,...xs)=>{for(const x of xs)mergeVariables(o,x,true);return o;},
    defaultsDeep:(o,...xs)=>{for(const x of xs)mergeVariables(o,x,false);return o;},forEach:(o,f)=>{for(const k of Object.keys(o||{}))f(o[k],k);return o;},map:(o,f)=>Object.keys(o||{}).map(k=>f(o[k],k))});
  Object.assign(globalThis,helper,{document,window:globalThis,addEventListener:listen,eventOn,eventOnce,eventMakeFirst,eventMakeLast,eventRemoveListener,tavern_events:eventTypes,event_types:eventTypes,
    _:lodash,
    TavernHelper:helper,STscript:helper.triggerSlash,Mvu:Object.freeze({events:mvuEvents,getMvuData,getCurrentMvuData:()=>getMvuData(),replaceMvuData}),
    waitGlobalInitialized:async name=>{if(!['Mvu','TavernHelper'].includes(name)||name==='Mvu'&&!native)fail('Global unavailable: '+name);},
    jQuery:jq,'$':jq});
  Object.defineProperty(globalThis,'__pageRendered',{value:()=>{if(rendered)fail('Render callback already sent');rendered=true;clicking=false;track(emitRendered());return 'rendered';}});
  Object.defineProperty(globalThis,'__page',{value:index=>{
    if(failure!==undefined)fail(failure);
    if(pending)fail('异步处理尚未完成');
    if(index!==undefined){
      const n=controls[index];
      if(!n||(!n.onclick&&!n.listeners.size&&!n.hasDelegatedClick()))fail('没有点击处理程序');
      draft=undefined;send=undefined;pendingSend=undefined;changes=Object.create(null);clicking=true;
      let stopped=false;
      const event={type:'click',target:n,currentTarget:n,preventDefault:()=>{},stopPropagation:()=>{stopped=true;}};
      for(let el=n;el&&!stopped;el=el.parentElement){event.currentTarget=el;if(el.onclick)track(el.onclick(event));
        for(const fn of [...el.listeners])if(el.listeners.has(fn))track(fn.call(el,event));}

      return 'clicked';
    }
    clicking=false;
    controls=[];
    const html=(input.styles?'<style>'+input.styles+'</style>':'')+body.render(true);
    // Only serialize primitive fields. Never pass a script-defined object graph to the host parser.
    const choices=[];
    setPrototype(choices,null);
    if(!isArray(controls)||controls.length>48)fail('选项超过 48 个');
    for(let i=0;i<controls.length;i++){
      const n=controls[i], label=n.textContent.trim()||n.attrs['aria-label']||'';
      if(typeof label!=='string')fail('选项名称');
      choices[i]=label;
    }
    if(typeof html!=='string'||(draft!==undefined&&typeof draft!=='string'))fail('页面输出');
    const frame=record(null);
    frame.html=html;frame.choices=choices;frame.draft=draft;frame.send=send;
    if(Object.keys(changes).length)frame.mutation=changes;
    if(pendingSend!==undefined)fail('A send must be followed by trigger in the same click');
    const out=stringify(frame);
    if(typeof out!=='string'||out.length>524288)fail('页面输出过大');
    return out;
  }});
  const AsyncFunction=Object.getPrototypeOf(async function(){}).constructor;
  track((async()=>{
    await new AsyncFunction(input.source)();
    for(const fn of ready)await fn.call(document,{type:'DOMContentLoaded',target:document});
    for(const fn of load)await fn.call(globalThis,{type:'load',target:document});
  })());
  return 'ready';
})
""".trimIndent()
