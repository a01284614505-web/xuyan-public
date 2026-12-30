/* Xuyan browser-side scoped Helper facade; real browser DOM by WebView.
 * This does not bind Android objects or grant host authority. All writes are
 * transaction proposals requiring an independent native gesture and confirmation.
 */
(() => {
  'use strict';
  const node=document.getElementById('xuyan-browser-data');
  const input=JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(node.textContent), c=>c.charCodeAt(0))));
  node.remove();
  const stringify=JSON.stringify, parse=JSON.parse, copy=v=>v===undefined?undefined:parse(stringify(v));
  const post=parent.postMessage.bind(parent);
  let gesture=0, seq=0, deadline=0, timer=0, changes=Object.create(null), send, draft, pendingSend, closed=false, notices=0;
  let chat=copy(input.chat||{}), vars=copy(input.messageVariables||{}), native=copy(input.native);
  let localSchema;
  let presetBase=copy(input.preset), preset=copy(input.preset);
  const obj=v=>v!==null&&typeof v==='object'&&!Array.isArray(v);
  const own=(o,k)=>Object.prototype.hasOwnProperty.call(o,k);
  const safeKey=k=>typeof k==='string'&&k.length>0&&k.length<=256&&!['__proto__','constructor','prototype'].includes(k);
  // A deadline limits a transaction's lifetime, never grants ambient authority.
  // Capture the browser getter before page scripts can shadow window.event.
  const currentEvent=Object.getOwnPropertyDescriptor(window,'event')?.get?.bind(window);
  let activeEvent,task,returned=false;
  const owner=()=>task??(!returned&&activeEvent&&currentEvent?.()===activeEvent?gesture:0);
  const refuse=why=>{
    if(deadline&&owner()===gesture)abort();
    throw Error('Xuyan Helper · '+why);
  };
  // A deferred reaction can be released *inside* a later trusted handler.
  // Preserve its registration ticket (including no ticket) across that call.
  const bindTask=(fn,ticket=owner())=>typeof fn!=='function'?fn:function(...args){
    const previous=task;
    task=ticket;
    try{return Reflect.apply(fn,this,args);}finally{task=previous;}
  };
  const then=Promise.prototype.then;
  Promise.prototype.then=function(ok,fail){
    return then.call(this,bindTask(ok),bindTask(fail));
  };
  const schedule=setTimeout;
  globalThis.setTimeout=(fn,...args)=>schedule(bindTask(fn),...args);
  // Native await skips Promise.prototype.then. For helper results only, give
  // the immediate await reaction its ticket. Both fences and the reaction are
  // queued synchronously in FIFO order. Never leave a ticket across a task.
  const enqueue=globalThis.queueMicrotask;
  const continuation=(promise,ticket)=>{
    const result=Object.create(null);
    const resume=fn=>typeof fn!=='function'?fn:value=>{
      enqueue(()=>{task=ticket;});
      try{return bindTask(fn,ticket)(value);}finally{enqueue(()=>{task=undefined;});}
    };
    result.then=(ok,fail)=>then.call(promise,resume(ok),resume(fail));
    result.catch=fail=>result.then(undefined,fail);
    result.finally=fn=>promise.finally(bindTask(fn,ticket));
    return result;
  };
  const notify=text=>{
    if(notices++>=8)return;
    post(stringify({v:1,session:input.session,kind:'notice',text:String(text).slice(0,240)}),'*');
  };
  const resetStaged=()=>{
    chat=copy(input.chat||{});vars=copy(input.messageVariables||{});native=copy(input.native);
    preset=copy(presetBase);changes=Object.create(null);send=undefined;draft=undefined;pendingSend=undefined;
  };
  // Sandboxed frames cannot access actual browser storage. Provide a bounded,
  // page-memory Storage-shaped object so local UI controls can work without
  // granting disk, cross-card state or host storage. Reload intentionally resets it;
  // durable story state must use the typed native variable/preset transaction.
  const memoryStorage=()=>{
    const data=new Map(), target=Object.create(null), encoder=new TextEncoder();
    const string=value=>String(value);
    const reserved=new Set(['length','key','getItem','setItem','removeItem','clear']);
    const set=(key,value)=>{
      key=string(key);value=string(value);
      if(key.length>256||value.length>32768||(!data.has(key)&&data.size>=128))refuse('页面本地存储超过容量');
      let size=encoder.encode(key+value).length;
      for(const [k,v] of data)if(k!==key)size+=encoder.encode(k+v).length;
      if(size>32768)refuse('页面本地存储超过32KiB');
      data.set(key,value);
    };
    Object.defineProperties(target,{
      length:{get:()=>data.size,configurable:true},
      key:{value:index=>[...data.keys()][Number(index)]??null,configurable:true},
      getItem:{value:key=>data.get(string(key))??null,configurable:true},
      setItem:{value:set,configurable:true},
      removeItem:{value:key=>data.delete(string(key)),configurable:true},
      clear:{value:()=>data.clear(),configurable:true}
    });
    return new Proxy(target,{
      get(t,key){if(typeof key!=='string'||reserved.has(key))return Reflect.get(t,key);return data.get(key);},
      set(t,key,value){if(typeof key!=='string'||reserved.has(key))return false;set(key,value);return true;},
      deleteProperty(t,key){if(typeof key!=='string'||reserved.has(key))return false;data.delete(key);return true;},
      ownKeys(t){return [...Reflect.ownKeys(t),...[...data.keys()].filter(k=>!reserved.has(k))];},
      getOwnPropertyDescriptor(t,key){return Reflect.getOwnPropertyDescriptor(t,key)||
        (typeof key==='string'&&data.has(key)?{value:data.get(key),writable:true,enumerable:true,configurable:true}:undefined);}
    });
  };
  for(const name of ['localStorage','sessionStorage']){
    try{Object.defineProperty(globalThis,name,{value:memoryStorage(),configurable:false,writable:false});}
    catch(e){notify(name+' 不可用；可使用已授权的聊天变量接口');}
  }
  // Keep the existing native ticket window. A failed operation invalidates
  // every staged write, even when card code catches the helper exception.
  let pending=0;
  const abort=()=>{
    if(!deadline)return;
    clearTimeout(timer);timer=deadline=0;activeEvent=undefined;
    gesture++;
    resetStaged();
  };
  const transaction=fn=>(...args)=>{
    const ticket=owner();
    if(!ticket||ticket!==gesture||!deadline||closed)refuse('写入需要当前可信点击，异步交互已过期');
    const fail=error=>{if(ticket===gesture)abort();throw error;};
    try{
      const result=fn(...args);
      if(!result||typeof result.then!=='function')return result;
      pending++;
      const completion=Promise.resolve(result).then(value=>{
        pending--;
        if(ticket!==gesture||!deadline)refuse('卡片操作已取消');
        return value;
      },error=>{pending--;return fail(error);});
      return continuation(completion,ticket);
    }catch(error){return fail(error);}
  };
  const emitProposal=()=>{
    clearTimeout(timer);timer=0;
    if(!deadline||closed)return;
    if(pending||performance.now()>deadline){abort();notify('卡片操作超时，已取消全部修改');return;}
    if(pendingSend){abort();notify('发送必须与 /trigger 在同一次卡片操作中完成');return;}
    deadline=0;activeEvent=undefined;
    if(!Object.keys(changes).length&&send===undefined&&draft===undefined)return;
    const proposal={v:1,session:input.session,kind:'proposal',seq:++seq};
    if(Object.keys(changes).length)proposal.mutation=copy(changes);
    if(send!==undefined)proposal.send=send;
    if(draft!==undefined)proposal.draft=draft;
    let text;
    try{text=stringify(proposal);}catch(e){notify('无效的页面数据');resetStaged();return;}
    if(new TextEncoder().encode(text).length>262144){notify('页面操作超过 256K 上限');resetStaged();return;}
    closed=true;
    post(text,'*');
  };
  // Browser trust is only an early gate; the native gesture ticket and separate
  // confirmation are authoritative. Timers/initialization cannot commit.
  // Chromium can still expose window.event during a microtask checkpoint.
  // Only the synchronous invocation of a trusted listener owns dispatch.
  const handlers=new WeakMap();
  const handler=fn=>{
    if(!fn||!['object','function'].includes(typeof fn))return fn;
    if(handlers.has(fn))return handlers.get(fn);
    const registered=owner();
    const wrapped=function(e){
      const trusted=e===activeEvent&&currentEvent?.()===e&&e.isTrusted;
      const ticket=trusted?registered||gesture:0;
      try{
        return typeof fn==='function'?bindTask(fn,ticket).call(this,e):bindTask(fn.handleEvent,ticket).call(fn,e);
      }finally{if(trusted)returned=true;}
    };
    handlers.set(fn,wrapped);handlers.set(wrapped,wrapped);
    return wrapped;
  };
  const interactions=['click','change','submit'];
  const begin=e=>{
    if(!e.isTrusted||closed||currentEvent?.()!==e)return;
    if(e.type==='submit')e.preventDefault();
    for(const target of e.composedPath()){
      const key='on'+e.type;
      if(typeof target[key]==='function')target[key]=handler(target[key]);
    }
    returned=false;
    if(deadline>performance.now()){activeEvent=e;return;}
    abort();
    // An expired updater can itself call other helpers before it returns.
    // Never lend it a fresh gesture while it is still running.
    if(pending){notify('上次操作尚未结束，请稍后重试或重新打开页面');return;}
    gesture++;
    activeEvent=e;
    deadline=performance.now()+1400;
    changes=Object.create(null);send=undefined;draft=undefined;pendingSend=undefined;
    timer=setTimeout(emitProposal,1100);
  };
  for(const type of interactions)document.addEventListener(type,begin,true);
  const events=EventTarget.prototype;
  const add=events.addEventListener,remove=events.removeEventListener;
  events.addEventListener=function(type,fn,options){
    return add.call(this,type,interactions.includes(type)?handler(fn):fn,options);
  };
  events.removeEventListener=function(type,fn,options){
    return remove.call(this,type,interactions.includes(type)?handlers.get(fn)||fn:fn,options);
  };
  const writable=()=>{if(!input.interactive||closed||!deadline||performance.now()>deadline)refuse('写入仅限已授权的卡片点击');};
  const readableDraft=()=>{if(closed||!deadline||performance.now()>deadline)refuse('输入草稿需要卡片点击');};
  const checked=v=>{
    if(!obj(v))refuse('需要 JSON 对象');
    const text=stringify(v);
    if(typeof text!=='string'||text.length>131072)refuse('变量超出容量');
    return parse(text);
  };
  // Scoped in-use preset bridge. A delta, rather than the entire preset, keeps the
  // IPC budget meaningful for large presets. Native validates this again, and no
  // setting or global preset name is accepted by this page.
  const canonical=v=>Array.isArray(v)?v.map(canonical):obj(v)?
    Object.fromEntries(Object.keys(v).sort().map(k=>[k,canonical(v[k])])):v;
  const equal=(a,b)=>stringify(canonical(a))===stringify(canonical(b));
  const requirePresetName=name=>{
    if(!presetBase)refuse(typeof input.presetError==='string'?input.presetError.slice(0,180):'需单独授权当前预设编辑接口');
    if(name!=='in_use')refuse('只允许当前活动预设 in_use');
  };
  const validatePreset=value=>{
    if(!obj(value)||Object.keys(value).some(k=>!['prompts','prompts_unused','settings','extensions'].includes(k))||
       !Array.isArray(value.prompts)||!Array.isArray(value.prompts_unused)||
       !equal(value.settings,presetBase.settings)||!equal(value.extensions,presetBase.extensions))
      refuse('仅允许修改当前预设提示词，模型设置与扩展配置不可写');
    const rows=[...value.prompts,...value.prompts_unused];
    if(rows.length>2000)refuse('预设提示词数量超限');
    const ids=new Set();
    for(const row of rows){
      if(!obj(row)||!safeKey(row.id)||ids.has(row.id)||typeof row.enabled!=='boolean'||
         typeof row.name!=='string'||!['system','user','assistant'].includes(row.role)||
         Object.keys(row).some(k=>!['id','name','enabled','role','position','content','extra'].includes(k)))
        refuse('预设提示词或 ID 无效/重复');
      ids.add(row.id);
    }
    const text=stringify(value);
    if(text.length>1700000)refuse('预设快照超过页面容量');
    return parse(text);
  };
  const presetDelta=(before,after)=>{
    const map=value=>new Map([...value.prompts,...value.prompts_unused].map(row=>[row.id,row]));
    const a=map(before),b=map(after);
    const entry=row=>{const value=copy(row);delete value.enabled;return value;};
    const order=value=>value.prompts.map(row=>({id:row.id,enabled:row.enabled}));
    const entries=[...b.values()].filter(row=>!a.has(row.id)||!equal(entry(row),entry(a.get(row.id)))).map(entry);
    const remove=[...a.keys()].filter(id=>!b.has(id));
    const nextOrder=order(after),delta={};
    if(!equal(order(before),nextOrder))delta.order=nextOrder;
    if(entries.length)delta.entries=entries;
    if(remove.length)delta.remove=remove;
    return delta;
  };
  const getPreset=(name='in_use')=>{requirePresetName(name);return copy(preset);};
  const replacePreset=async(name,value)=>{
    writable();requirePresetName(name);
    const next=validatePreset(value),delta=presetDelta(presetBase,next);
    if(new TextEncoder().encode(stringify(delta)).length>220000)refuse('单次预设修改过大，请分次操作');
    preset=next;
    if(Object.keys(delta).length)changes.preset=delta;else delete changes.preset;
  };
  const updatePresetWith=async(name,updater)=>{
    if(typeof updater!=='function')refuse('需要预设修改函数');
    writable();
    const ticket=gesture,base=preset;
    const next=await updater(getPreset(name));
    if(ticket!==gesture)refuse('预设修改来自过期点击');
    if(base!==preset)refuse('预设已被另一操作修改，请依次更新');
    await bindTask(replacePreset,ticket)(name,next);
    return getPreset(name);
  };
  const setPreset=async(name,partial)=>{
    if(!obj(partial))refuse('需要预设修改对象');
    const prior=getPreset(name);
    // Partial arrays replace arrays. Object values are merged, then fully checked.
    const mergePreset=(before,patch,depth=0)=>{
      if(depth>40||!obj(patch))refuse('预设修改结构无效');
      for(const key of Object.keys(patch)){
        if(!safeKey(key))refuse('预设字段无效');
        before[key]=obj(patch[key])&&obj(before[key])?mergePreset(before[key],patch[key],depth+1):copy(patch[key]);
      }
      return before;
    };
    const next=mergePreset(prior,partial);
    await replacePreset(name,next);
    return getPreset(name);
  };
  const updatePreset=(name,value)=>typeof value==='function'?updatePresetWith(name,value):setPreset(name,value);
  const getPresetNames=()=>presetBase?['in_use']:[];
  const getLoadedPresetName=()=>{requirePresetName('in_use');return 'in_use';};
  const createOrReplacePreset=async(name,value)=>{await replacePreset(name,value);return false;};
  const current=id=>id===undefined||id===input.index||id===String(input.index)||id===-1||id==='-1'||id==='latest'||id==='{{lastMessageId}}';
  const normalizeId=id=>{
    if(current(id))return input.index;
    const n=Number(id);
    if(!Number.isInteger(n))refuse('无效楼层');
    return n<0?input.index+1+n:n;
  };
  const rowAt=id=>{
    const i=normalizeId(id);
    if(i===input.index)return {index:i,role:input.role,name:input.name,message:input.message,data:Object.assign({},vars,native||{}),native};
    const row=(input.rows||[]).find(x=>x.index===i);
    if(!row)refuse('楼层不在本次可读范围');
    return row;
  };
  const scope=({type='chat',message_id}={})=>{
    if(type==='chat')return 'chat';
    if(type==='message'&&current(message_id))return 'message';
    refuse('仅限当前聊天及所选楼层');
  };
  const getVariables=(opt={type:'chat'})=>{
    if(opt.type==='message'&&!current(opt.message_id))return copy(rowAt(opt.message_id).data);
    return copy(scope(opt)==='chat'?chat:Object.assign({},vars,native||{}));
  };
  const replaceVariables=(value,opt)=>{
    writable();const kind=scope(opt);value=checked(value);
    if(kind==='chat'){chat=value;changes.chat=copy(chat);}
    else{
      for(const k of ['stat_data','display_data','delta_data','initialized_lorebooks'])if(own(value,k)){
        if(!native||stringify(value[k])!==stringify(native[k]))refuse('原生 MVU 使用 replaceMvuData');
        delete value[k];
      }
      vars=value;changes.message=copy(vars);
    }
    return getVariables(opt);
  };
  const updateVariablesWith=(fn,opt)=>{
    if(typeof fn!=='function')refuse('需要变量函数');
    writable();
    const ticket=gesture,kind=scope(opt);
    const currentScope=()=>kind==='chat'?chat:vars;
    const base=currentScope();
    const next=fn(getVariables(opt));
    const apply=value=>{
      if(ticket!==gesture)refuse('变量修改来自过期点击');
      if(base!==currentScope())refuse('变量已被另一操作修改，请依次更新');
      return replaceVariables(value,opt);
    };
    return next&&typeof next.then==='function'?next.then(apply):apply(next);
  };
  const merge=(before,patch,overwrite)=>{
    for(const k of Object.keys(checked(patch))){
      if(!safeKey(k))refuse('变量键无效');
      if(obj(patch[k])&&obj(before[k]))before[k]=merge(before[k],patch[k],overwrite);
      else if(overwrite||!own(before,k))before[k]=copy(patch[k]);
    }return before;
  };
  const insertOrAssignVariables=(patch,opt)=>replaceVariables(merge(getVariables(opt),patch,true),opt);
  const insertVariables=(patch,opt)=>replaceVariables(merge(getVariables(opt),patch,false),opt);
  const deleteVariable=(path,opt)=>{
    const value=getVariables(opt),keys=String(path).replace(/\[(\d+)\]/g,'.$1').split('.');
    if(keys.length>32||!keys.every(safeKey))refuse('变量路径无效');let target=value;
    for(const key of keys.slice(0,-1)){if(!obj(target)||!own(target,key))return {variables:value,delete_occurred:false};target=target[key];}
    const key=keys[keys.length-1];
    if(!obj(target)||!own(target,key))return {variables:value,delete_occurred:false};
    delete target[key];return {variables:replaceVariables(value,opt),delete_occurred:true};
  };
  const getChatMessages=(id,opt={})=>{
    if(opt.include_swipes!==undefined&&opt.include_swipes!==false)refuse('未选择的候选消息不可读');
    if(opt.hide_state==='hidden')return [];
    if(opt.role!==undefined&&!['all','assistant','user','system'].includes(opt.role))refuse('角色筛选无效');
    let lo,hi;
    if(typeof id==='string'&&!current(id)){
      const m=/^(-?\d+)\s*-\s*(-?\d+)$/.exec(id.replace(/\{\{lastMessageId\}\}/g,String(input.index)));
      if(m){lo=normalizeId(m[1]);hi=normalizeId(m[2]);}else lo=hi=normalizeId(id);
    }else if(id===undefined){lo=(input.rows||[])[0]?.index??input.index;hi=input.index;}else lo=hi=normalizeId(id);
    if(hi<lo||hi<0||lo>input.index)return [];
    lo=Math.max(0,lo);hi=Math.min(input.index,hi);if(hi-lo>=64)refuse('超出读取楼层上限');
    const result=[];
    for(let i=lo;i<=hi;i++){const row=rowAt(i);if(!opt.role||opt.role==='all'||opt.role===row.role)
      result.push({message_id:i,name:row.name,message:row.message,role:row.role,data:copy(row.data),extra:{},is_hidden:false});}
    return result;
  };
  const books=()=>input.books??refuse('需单独授权读取世界书');
  const getMvuData=({type='message',message_id}={})=>{
    if(type!=='message')refuse('MVU 仅限消息变量');
    const value=current(message_id)?native:rowAt(message_id).native;
    if(!value)refuse('本楼层尚无 MVU 数据');return copy(value);
  };
  const replaceMvuData=async (value,opt={type:'message'})=>{
    writable();if(scope(opt)!=='message')refuse('仅限当前 MVU 楼层');
    getMvuData(opt);value=checked(value);
    if(!obj(value.stat_data))refuse('MVU stat_data 必须为对象');
    if(localSchema){
      const result=localSchema.safeParse(value.stat_data);
      if(!result?.success)refuse('本地 schema 校验未通过');
      value.stat_data=checked(result.data);
    }
    native=Object.assign({},native,{stat_data:copy(value.stat_data),display_data:copy(value.stat_data)});
    changes.statData=copy(value.stat_data);
  };
  const registerMvuSchema=schema=>{
    if(!schema||typeof schema.safeParse!=='function')refuse('无效本地 Zod schema');
    localSchema=schema; // Browser-local validation only; native lifecycle remains authoritative.
  };
  const triggerSlash=cmd=>{
    if(typeof cmd!=='string'||cmd.length>4096||/[\x00-\x1f]/.test(cmd))refuse('无效的剧情指令');
    readableDraft();
    for(const raw of cmd.split('|')){
      const line=raw.trim();
      if(/^\/setinput +.+$/i.test(line)&&draft===undefined&&send===undefined&&!pendingSend)draft=line.slice(10).trim();
      else if(input.interactive&&/^\/send(?:as)? +.+$/i.test(line)&&draft===undefined&&send===undefined&&!pendingSend)pendingSend=line;
      else if(input.interactive&&line==='/trigger'&&pendingSend&&send===undefined){send=pendingSend;pendingSend=undefined;}
      else refuse('不支持的命令或重复发送');
    }
    return Promise.resolve('');
  };
  const eventTypes=Object.freeze({APP_READY:'app_ready',MESSAGE_RECEIVED:'message_received',MESSAGE_SENT:'message_sent',
    MESSAGE_EDITED:'message_edited',MESSAGE_UPDATED:'message_updated',MESSAGE_SWIPED:'message_swiped',MESSAGE_DELETED:'message_deleted',
    CHAT_CHANGED:'chat_id_changed',USER_MESSAGE_RENDERED:'user_message_rendered',CHARACTER_MESSAGE_RENDERED:'character_message_rendered'});
  const mvuEvents=Object.freeze({VARIABLE_INITIALIZED:'mag_variable_initialized',COMMAND_PARSED:'mag_command_parsed',
    VARIABLE_UPDATE_ENDED:'mag_variable_update_ended',BEFORE_MESSAGE_UPDATE:'mag_before_message_update'});
  const allowedEvents=new Set([...Object.values(eventTypes),...Object.values(mvuEvents)]);
  const listeners=[];
  const register=(kind,fn,once=false,first=false)=>{
    if(!allowedEvents.has(kind)||typeof fn!=='function'||listeners.length>=128)refuse('不支持页面事件 '+kind);
    const record={kind,fn,once,stopped:false};if(first)listeners.unshift(record);else listeners.push(record);
    return {stop:()=>record.stopped=true};
  };
  const emit=async (kind,...args)=>{
    for(const e of listeners.slice())if(e.kind===kind&&!e.stopped){if(e.once)e.stopped=true;try{await e.fn(...args);}catch(ex){notify(ex?.message||'页面事件失败');}}
  };
  const helper=Object.freeze({
    getCurrentMessageId:()=>input.index,getLastMessageId:()=>input.index,getChatMessages,
    getVariables,replaceVariables:transaction(replaceVariables),updateVariablesWith:transaction(updateVariablesWith),
    insertOrAssignVariables:transaction(insertOrAssignVariables),insertVariables:transaction(insertVariables),
    deleteVariable:transaction(deleteVariable),
    getPreset,getPresetNames,getLoadedPresetName,replacePreset:transaction(replacePreset),
    updatePresetWith:transaction(updatePresetWith),setPreset:transaction(setPreset),
    updatePreset:transaction(updatePreset),createOrReplacePreset:transaction(createOrReplacePreset),
    getWorldbookNames:()=>Object.keys(books()),
    getChatWorldbookName:name=>{if(name!=='current')refuse('其他聊天不可读');return books().current?'current':null;},
    getWorldbook:async name=>{if(name!=='current'||!books().current)refuse('未绑定世界书');return copy(books().current);},
    triggerSlash:transaction(triggerSlash),
  });
  const mvu=Object.freeze({events:mvuEvents,getMvuData,getCurrentMvuData:()=>getMvuData(),replaceMvuData:transaction(replaceMvuData)});
  Object.assign(globalThis,helper,{
    TavernHelper:helper,STscript:helper.triggerSlash,Mvu:mvu,registerMvuSchema,
    eventOn:(e,f)=>register(e,f),eventOnce:(e,f)=>register(e,f,true),eventMakeFirst:(e,f)=>register(e,f,false,true),
    eventMakeLast:(e,f)=>register(e,f),eventRemoveListener:(e,f)=>listeners.filter(x=>x.kind===e&&x.fn===f).forEach(x=>x.stopped=true),
    tavern_events:eventTypes,event_types:eventTypes,
    waitGlobalInitialized:async name=>{if(!['Mvu','TavernHelper'].includes(name)||name==='Mvu'&&!native)refuse('全局对象尚未初始化 '+name);},
  });
  // Layout information stays entirely separate from proposal timing/gesture authority.
  // Report content height and native-scrolling affordance, including nested scroll panes.
  // The host bounds both and never accepts a layout message as a user action.
  const measure=()=>{
    const root=document.documentElement,body=document.body;
    if(!root||!body)return 48;
    const rect=body.getBoundingClientRect(),style=getComputedStyle(body);
    const mt=parseFloat(style.marginTop)||0,mb=parseFloat(style.marginBottom)||0;
    // scrollHeight is often at least the viewport; only treat overflow above it
    // as a reason to enlarge the natural height, so short pages can also shrink.
    const viewport=window.innerHeight||root.clientHeight||0;
    const overflow=Math.max(root.scrollHeight,body.scrollHeight);
    const natural=Math.max(rect.height+mt+mb,body.offsetHeight+mt+mb,1);
    return Math.min(100000,Math.max(1,Math.ceil(Math.max(natural,overflow>viewport+2?overflow:0))));
  };
  let scrollTarget=null,layoutLast='',layoutTimer=0;
  const layoutReport=()=>{
    layoutTimer=0;
    const root=document.scrollingElement||document.documentElement;
    let up=false,down=false;
    const include=el=>{
      if(!el)return;
      up=up||el.scrollTop>1;
      down=down||el.scrollTop+el.clientHeight<el.scrollHeight-1;
    };
    for(let el=scrollTarget;el&&el!==document.body&&el!==document.documentElement;el=el.parentElement){
      const style=getComputedStyle(el);
      if(/auto|scroll|overlay/.test(style.overflowY)&&el.scrollHeight>el.clientHeight+1)include(el);
    }
    include(root);
    const control=!!scrollTarget?.closest?.('input,textarea,select,[contenteditable]:not([contenteditable="false"]),canvas');
    const message=stringify({v:1,session:input.session,kind:'layout',height:measure(),up,down,control});
    if(message!==layoutLast){layoutLast=message;post(message,'*');}
  };
  const scheduleLayout=()=>{
    if(!layoutTimer)layoutTimer=setTimeout(layoutReport,60);
  };
  const pointer=e=>{if(e.isTrusted){scrollTarget=e.target instanceof Element?e.target:null;clearTimeout(layoutTimer);layoutReport();}};
  const releasePointer=()=>{scrollTarget=null;scheduleLayout();};
  document.addEventListener('pointerdown',pointer,true);
  document.addEventListener('pointerup',releasePointer,true);
  // WebView cancels touch pointers when native scrolling takes over.
  // Keep reporting the pane's actual boundaries until the last finger lifts.
  document.addEventListener('pointercancel',e=>{
    if(e.pointerType==='mouse')releasePointer();
  },true);
  const touchEnd=e=>{if(!e.touches?.length)releasePointer();};
  document.addEventListener('touchstart',pointer,true);
  document.addEventListener('touchend',touchEnd,true);
  document.addEventListener('touchcancel',touchEnd,true);
  document.addEventListener('scroll',scheduleLayout,true);
  document.addEventListener('toggle',scheduleLayout,true);
  window.addEventListener('resize',scheduleLayout);
  window.addEventListener('load',()=>{
    if(typeof ResizeObserver==='function'){
      const observer=new ResizeObserver(scheduleLayout);
      observer.observe(document.body);
      observer.observe(document.documentElement);
    }
    if(typeof MutationObserver==='function'){
      new MutationObserver(scheduleLayout).observe(document.body,{childList:true,subtree:true,attributes:true,characterData:true});
    }
    document.fonts?.ready?.then(scheduleLayout);
    scheduleLayout();
  },{once:true});
  // A draft-only confirmed proposal has no durable mutation. Let the same DOM
  // keep its local disclosure/scroll state and accept another real user click.
  window.addEventListener('message',event=>{
    if(!event.isTrusted||event.source!==parent||event.origin!=='https://xuyan-tavern.invalid')return;
    const ack=event.data;
    if(!obj(ack)||ack.kind!=='draft-accepted'||ack.session!==input.session||ack.seq!==seq||!closed)return;
    if(draft===undefined||send!==undefined||Object.keys(changes).length)return;
    closed=false;deadline=0;resetStaged();
  });
  window.addEventListener('error',e=>{abort();notify(e.message||'脚本或资源无法加载');});
  window.addEventListener('unhandledrejection',e=>{abort();notify(e.reason?.message||'页面异步脚本失败');});
  const ready=()=>{
    post(stringify({v:1,session:input.session,kind:'ready'}),'*');
    scheduleLayout();
    requestAnimationFrame(async()=>{
      await emit(eventTypes.APP_READY);
      await emit(input.role==='assistant'?eventTypes.CHARACTER_MESSAGE_RENDERED:eventTypes.USER_MESSAGE_RENDERED,input.index,'normal');
    });
  };
  if(document.readyState==='complete')ready();else window.addEventListener('load',ready,{once:true});
})();
