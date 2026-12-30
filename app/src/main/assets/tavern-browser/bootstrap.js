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
  let seq=0, deadline=0, timer=0, changes=Object.create(null), send, draft, pendingSend, closed=false, notices=0;
  let chat=copy(input.chat||{}), vars=copy(input.messageVariables||{}), native=copy(input.native);
  let localSchema;
  const obj=v=>v!==null&&typeof v==='object'&&!Array.isArray(v);
  const own=(o,k)=>Object.prototype.hasOwnProperty.call(o,k);
  const safeKey=k=>typeof k==='string'&&k.length>0&&k.length<=256&&!['__proto__','constructor','prototype'].includes(k);
  const refuse=why=>{throw Error('Xuyan Helper · '+why);};
  const notify=text=>{
    if(notices++>=8)return;
    post(stringify({v:1,session:input.session,kind:'notice',text:String(text).slice(0,240)}),'*');
  };
  const emitProposal=()=>{
    clearTimeout(timer);timer=0;
    if(closed||performance.now()>deadline){deadline=0;return;}
    deadline=0;
    if(pendingSend&&!send){notify('发送必须与 /trigger 在同一次卡片操作中完成');pendingSend=undefined;}
    if(!Object.keys(changes).length&&send===undefined&&draft===undefined)return;
    const proposal={v:1,session:input.session,kind:'proposal',seq:++seq};
    if(Object.keys(changes).length)proposal.mutation=copy(changes);
    if(send!==undefined)proposal.send=send;
    if(draft!==undefined)proposal.draft=draft;
    let text;
    try{text=stringify(proposal);}catch(e){notify('无效的页面数据');return;}
    if(text.length>262144){notify('页面操作超过 256K 上限');return;}
    closed=true;
    post(text,'*');
  };
  // Browser trust is only an early gate; the native gesture ticket and separate
  // confirmation are authoritative. Timers/initialization cannot commit.
  const begin=e=>{
    if(!e.isTrusted||closed)return;
    if(e.type==='submit')e.preventDefault();
    if(deadline>performance.now())return;
    deadline=performance.now()+1400;
    changes=Object.create(null);send=undefined;draft=undefined;pendingSend=undefined;
    timer=setTimeout(emitProposal,1100);
  };
  for(const type of ['click','change','submit'])document.addEventListener(type,begin,true);
  const writable=()=>{if(!input.interactive||closed||!deadline||performance.now()>deadline)refuse('写入仅限已授权的卡片点击');};
  const readableDraft=()=>{if(closed||!deadline||performance.now()>deadline)refuse('输入草稿需要卡片点击');};
  const checked=v=>{
    if(!obj(v))refuse('需要 JSON 对象');
    const text=stringify(v);
    if(typeof text!=='string'||text.length>131072)refuse('变量超出容量');
    return parse(text);
  };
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
    const next=fn(getVariables(opt));
    return next&&typeof next.then==='function'?next.then(v=>replaceVariables(v,opt)):replaceVariables(next,opt);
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
    getVariables,replaceVariables,updateVariablesWith,insertOrAssignVariables,insertVariables,deleteVariable,
    getWorldbookNames:()=>Object.keys(books()),
    getChatWorldbookName:name=>{if(name!=='current')refuse('其他聊天不可读');return books().current?'current':null;},
    getWorldbook:async name=>{if(name!=='current'||!books().current)refuse('未绑定世界书');return copy(books().current);},
    triggerSlash,
  });
  const mvu=Object.freeze({events:mvuEvents,getMvuData,getCurrentMvuData:()=>getMvuData(),replaceMvuData});
  Object.assign(globalThis,helper,{
    TavernHelper:helper,STscript:triggerSlash,Mvu:mvu,registerMvuSchema,
    eventOn:(e,f)=>register(e,f),eventOnce:(e,f)=>register(e,f,true),eventMakeFirst:(e,f)=>register(e,f,false,true),
    eventMakeLast:(e,f)=>register(e,f),eventRemoveListener:(e,f)=>listeners.filter(x=>x.kind===e&&x.fn===f).forEach(x=>x.stopped=true),
    tavern_events:eventTypes,event_types:eventTypes,
    waitGlobalInitialized:async name=>{if(!['Mvu','TavernHelper'].includes(name)||name==='Mvu'&&!native)refuse('全局对象尚未初始化 '+name);},
  });
  window.addEventListener('error',e=>notify(e.message||'脚本或资源无法加载'));
  window.addEventListener('unhandledrejection',e=>notify(e.reason?.message||'页面异步脚本失败'));
  const ready=()=>{
    post(stringify({v:1,session:input.session,kind:'ready'}),'*');
    requestAnimationFrame(async()=>{
      await emit(eventTypes.APP_READY);
      await emit(input.role==='assistant'?eventTypes.CHARACTER_MESSAGE_RENDERED:eventTypes.USER_MESSAGE_RENDERED,input.index,'normal');
    });
  };
  if(document.readyState==='complete')ready();else window.addEventListener('load',ready,{once:true});
})();
