// Production helper, synthetic DOM events and clock. No browser, SDK or network.
import test from "node:test";
import assert from "node:assert/strict";
import {readFileSync} from "node:fs";
import {createContext,runInContext} from "node:vm";
const source=readFileSync("app/src/main/assets/tavern-browser/bootstrap.js","utf8");
const expected=JSON.parse(readFileSync("app/src/test/resources/tavern-208-proposal.json","utf8"));
const row=(id,name,enabled,content)=>({id,name,enabled,content,position:{type:"relative"},role:"system"});
const preset={prompts:[row("old","Old",true,"OLD TEXT"),row("new","New",false,"NEW TEXT"),
  row("chatHistory","History",true)],prompts_unused:[],settings:{},extensions:{}};
function page(data){
  const listeners={},records=[];
  let now=1,id=0;
  const timers=new Map();
  const tick=(ms=1100)=>{
    now+=ms;
    for(const [key,{fn,due}] of timers)if(due<=now){timers.delete(key);fn();}
  };
  class LocalEventTarget {
    addEventListener(key,fn){listeners[key]=fn;}
    removeEventListener(key,fn){if(listeners[key]===fn)delete listeners[key];}
  }
  const parent={postMessage:text=>records.push(JSON.parse(text))};
  const input={session:"fixture",index:0,role:"assistant",chat:{},...data};
  const api={TextDecoder,TextEncoder,atob,parent,window:Object.assign(new LocalEventTarget(),{PointerEvent:class {}}),EventTarget:LocalEventTarget,queueMicrotask,Element:class {},getComputedStyle:el=>el.style,performance:{now:()=>now},
    document:Object.assign(new LocalEventTarget(),{getElementById:()=>({textContent:Buffer.from(JSON.stringify(input)).toString("base64"),remove(){}})}),
    setTimeout:(fn,ms)=>{timers.set(++id,{fn,due:now+ms});return id},clearTimeout:key=>timers.delete(key)};
  let current;
  Object.defineProperty(api.window,"event",{get:()=>current});
  const context=createContext(api),run=code=>runInContext(code,context);
  run(source);
  return {api,records,run,leave:()=>current=undefined,
    click:()=>listeners.click(current={type:"click",isTrusted:true,composedPath:()=>[]}),
    tick,listeners,ack:seq=>listeners.message({source:parent,origin:"https://xuyan-tavern.invalid",
      isTrusted:true,data:{kind:"draft-accepted",session:"fixture",seq}})};
}
test("wire proposal, limits, late updater, grants, draft ACK and storage",async()=>{
  const a=page({interactive:true,preset});
  assert.throws(()=>a.api.replaceVariables({route:2}));
  a.click();
  a.api.replaceVariables({route:2});
  await a.api.updatePresetWith("in_use",async p=>{
    const [old,next,history]=p.prompts;
    old.enabled=false;next.enabled=true;next.content="EDITED TEXT";
    p.prompts=[next,old,history];return p;
  });
  await a.api.triggerSlash("/send Continue | /trigger");
  a.tick();
  assert.deepEqual(a.records,[expected]);
  a.ack(1);a.click();
  assert.throws(()=>a.api.triggerSlash("/send Repeat | /trigger"));
  const b=page({interactive:true,preset});
  b.click();
  let finish;
  const delayed=b.api.updatePresetWith("in_use",p=>new Promise(resolve=>{finish=()=>{p.prompts[0].content="late";resolve(p)}}));
  b.tick();finish();
  await assert.rejects(delayed);
  assert.deepEqual(b.records.map(r=>r.kind),["notice"]);
  b.click();
  await assert.rejects(b.api.setPreset("in_use",{settings:{temperature:2}}));
  b.click();await assert.rejects(b.api.updatePresetWith("in_use",p=>{p.prompts[0].content="界".repeat(74000);return p}));
  b.tick();assert.deepEqual(b.records.map(r=>r.kind),["notice"]);
  for(const interactive of [true,false]){
    const c=page({interactive});
    assert.throws(()=>c.api.getPreset());
    c.click();await assert.rejects(c.api.replacePreset("in_use",preset));
    c.api.localStorage.route=1;
    assert.equal(c.api.localStorage.getItem("route"),"1");
    assert.equal(c.api.sessionStorage.length,0);
    assert.throws(()=>c.api.localStorage.setItem("big","x".repeat(32768)));
    assert.throws(()=>c.api.triggerSlash("/setinput Same failed gesture"));
    c.click();await c.api.triggerSlash("/setinput First");c.tick();
    await new Promise(setImmediate); // physical click enters a new event-loop task
    c.ack(2);c.click();assert.throws(()=>c.api.triggerSlash("/setinput Stale"));
    await new Promise(setImmediate);
    c.ack(1);c.click();await c.api.triggerSlash("/setinput Second");c.tick();
    assert.deepEqual(c.records.map(x=>[x.seq,x.draft]),[[1,"First"],[2,"Second"]]);
  }
});
const proposals=p=>p.records.filter(r=>r.kind==="proposal");
test("timeout rolls back even earlier variables and fences late completion",async()=>{
  const p=page({interactive:true,preset});
  p.click();
  p.api.replaceVariables({level:2});
  let finish;
  const pending=p.api.updatePresetWith("in_use",v=>new Promise(resolve=>{finish=()=>resolve(v)}));
  p.tick();
  assert.deepEqual(proposals(p),[]);
  assert.equal(p.api.getVariables().level,undefined);
  p.click();finish();await assert.rejects(pending);
  p.click();await p.api.triggerSlash("/setinput Retry");p.tick();
  assert.deepEqual(proposals(p),[{v:1,kind:"proposal",session:"fixture",seq:1,draft:"Retry"}]);
});
test("bad slash tail cancels send and previous writes",()=>{
  const p=page({interactive:true});
  p.click();p.api.replaceVariables({level:2});
  assert.throws(()=>p.api.STscript("/send Choose | /trigger | /invalid"));
  p.tick();assert.deepEqual(proposals(p),[]);
  assert.equal(p.api.getVariables().level,undefined);
});
test("parallel preset edits conflict atomically, sequential edits compose",async()=>{
  const p=page({interactive:true,preset});
  const change=i=>p.api.updatePresetWith("in_use",async v=>{v.prompts[i].enabled=!v.prompts[i].enabled;return v});
  p.click();p.api.replaceVariables({level:2});
  const results=await Promise.allSettled([change(0),change(1)]);
  p.tick();assert.deepEqual(proposals(p),[]);
  assert.ok(results.some(r=>r.status==="rejected"));
  assert.equal(p.api.getPreset().prompts[0].enabled,true);
  p.click();await change(0);await change(1);p.tick();
  assert.deepEqual(proposals(p).map(r=>r.mutation),[{preset:{order:[
    {id:"old",enabled:false},{id:"new",enabled:true},{id:"chatHistory",enabled:true}]}}]);
});
test("touch scrolling survives pointercancel, reports boundary, releases on end",()=>{
  const {api,listeners:l,tick,records}=page({});
  const pane=Object.assign(new api.Element(),{style:{overflowY:"auto"},scrollTop:10,clientHeight:100,scrollHeight:900});
  const event={isTrusted:true,target:pane,pointerType:"touch"};
  const check=(up,down)=>assert.deepEqual([records.at(-1).up,records.at(-1).down],[up,down]);
  l.pointerdown(event);l.touchstart?.(event);check(true,true);
  l.pointercancel(event);tick(60);check(true,true);
  pane.scrollTop=800;l.scroll();tick(60);check(true,false);
  l.touchend({isTrusted:true,touches:[]});tick(60);check(false,false);
  l.touchstart(event);l.pointercancel(event);l.touchcancel({touches:[]});tick(60);check(false,false);
});
test("caught async failure rolls back MVU, draft, variables and preset",async()=>{
  const p=page({interactive:true,preset,native:{stat_data:{hp:5}}});
  p.click();
  await p.api.Mvu.replaceMvuData({stat_data:{hp:4}});
  await p.api.triggerSlash("/setinput go");
  await p.api.updatePreset("in_use",v=>{v.prompts[0].enabled=false;return v});
  p.api.replaceVariables({hp:4});
  await assert.rejects(p.api.updateVariablesWith(async()=>{throw Error("cancel")}),/cancel/);
  p.tick();
  assert.deepEqual(proposals(p),[]);
  assert.equal(p.api.Mvu.getCurrentMvuData().stat_data.hp,5);
  assert.equal(p.api.getPreset().prompts[0].enabled,true);
  assert.equal(p.api.getVariables().hp,undefined);
});
test("bounded gesture replay checks failure recovery, duplicate clicks and ACK sequence",async()=>{
  const seed=208;
  let state=seed,seq=0;
  const p=page({interactive:true,preset});
  const expected=[];
  for(let step=0;step<32;step++){
    state=(Math.imul(1664525,state)+1013904223)>>>0;
    const op=state>>>30;
    const label="seed="+seed+" step="+step+" op="+op;
    await new Promise(setImmediate); // separate physical gesture, after the prior microtasks
    p.click();
    if(op===0){
      await p.api.triggerSlash("/setinput Route "+step);
      expected.push({v:1,session:"fixture",seq:++seq,kind:"proposal",draft:"Route "+step});
    }else{
      p.api.replaceVariables({step});
      await p.api.triggerSlash("/send Choose");
      if(op===2){
        p.click();
        assert.throws(()=>p.api.triggerSlash("/send Again | /trigger"),label);
      }
      if(op===3)await assert.rejects(p.api.setPreset("in_use",{settings:{temperature:9}}),label);
    }
    p.tick();
    assert.deepEqual(proposals(p),expected,label);
    if(op===0)p.ack(seq);
    assert.equal(p.api.getVariables().step,undefined,label);
  }
});

// Reproduce the independent review against the actual page realm, including
// callbacks which have never called a helper before the second gesture.
for(const kind of ["timeout","then","await","event"])test("late "+kind+" cannot replace the next click",async()=>{
  const p=page({interactive:true});
  p.click();
  p.run(`
    const late=()=>{try{replaceVariables({old:1})}catch(e){globalThis.denied=e.message}};
    ${{
      timeout:"setTimeout(late,1300)",
      then:"new Promise(r=>globalThis.release=r).then(late)",
      await:"(async()=>{await new Promise(r=>globalThis.release=r);late()})()",
      event:"window.addEventListener('delayed',late)"
    }[kind]}
  `);
  p.leave();p.tick(1100);
  p.click();p.api.replaceVariables({new:2});
  if(kind!=="then")p.leave();
  if(kind==="timeout")p.tick(200);
  else if(kind==="event")p.listeners.delayed({type:"delayed",isTrusted:false});
  else {p.api.release();await Promise.resolve();}
  p.leave();p.tick(kind==="timeout"?900:1100);
  assert.deepEqual(proposals(p).map(r=>r.mutation),[{chat:{new:2}}]);
  assert.match(p.api.denied,/点击|交互/);
});
for(const [name,expression] of Object.entries({
  preset:"getPreset()",scope:"getVariables({type:'global'})",
  storage:"localStorage.setItem('big','x'.repeat(32768))",
  worldbook:"await getWorldbook('current')",mvu:"Mvu.getCurrentMvuData()"
}))test("caught "+name+" denial cancels staged mutation and send",async()=>{
  const p=page({interactive:true});
  p.click();
  await p.run(`(async()=>{
    replaceVariables({first:1});
    await triggerSlash('/send First | /trigger');
    try{${expression}}catch(e){return e.message}
  })()`).then(message=>assert.match(message,/Xuyan Helper/));
  p.leave();p.tick();
  assert.deepEqual(proposals(p),[]);
  assert.equal(p.api.getVariables().first,undefined);
  p.click();await p.api.triggerSlash("/send Retry | /trigger");p.leave();p.tick();
  p.ack(1);p.click();assert.throws(()=>p.api.triggerSlash("/send Duplicate | /trigger"));p.tick();
  assert.deepEqual(proposals(p),[{v:1,kind:"proposal",session:"fixture",seq:1,send:"/send Retry"}]);
});
