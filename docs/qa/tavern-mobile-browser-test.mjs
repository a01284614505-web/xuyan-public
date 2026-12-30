// Synthetic browser integration test. Runs production bootstrap.js in a real,
// opaque sandboxed iframe through local Chrome DevTools Protocol. No private
// presets, account, model, external network, Android APK or host mutations.
import {spawn} from "node:child_process";
import {mkdtemp,readFile,rm} from "node:fs/promises";
import {tmpdir} from "node:os";
import {join} from "node:path";
import assert from "node:assert/strict";

const bootstrap=await readFile("app/src/main/assets/tavern-browser/bootstrap.js","utf8");
const profile=await mkdtemp(join(tmpdir(),"xuyan-mobile-"));
const origin="https://xuyan-tavern.invalid",session="12345678-1234-1234-1234-123456789abc";
const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
async function until(check,label,limit=12000){
  const deadline=Date.now()+limit;
  while(Date.now()<deadline){
    const result=await check();
    if(result)return result;
    await sleep(70);
  }
  throw Error("Timed out: "+label);
}
const chrome=spawn(process.env.CHROME_BIN||"google-chrome",[
  "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1","--no-proxy-server","--headless=new","--no-sandbox","--disable-dev-shm-usage","--disable-background-networking",
  "--disable-extensions","--disable-sync","--no-first-run","--no-default-browser-check",
  "--remote-debugging-port=0","--user-data-dir="+profile,"about:blank"
],{stdio:["ignore","ignore","pipe"]});
let chromeLog="";
chrome.stderr.on("data",chunk=>{chromeLog+=String(chunk);if(chromeLog.length>4000)chromeLog=chromeLog.slice(-4000);});
let ws;
try{
 const port=await until(async()=>{
   try{return Number((await readFile(join(profile,"DevToolsActivePort"),"utf8")).split("\n")[0]);}catch{return 0;}
 },"Chrome debugging port");
 const target=await fetch("http://127.0.0.1:"+port+"/json/new?about:blank",{method:"PUT"}).then(r=>r.json());
 ws=new WebSocket(target.webSocketDebuggerUrl);
 await new Promise((resolve,reject)=>{ws.addEventListener("open",resolve,{once:true});ws.addEventListener("error",reject,{once:true});});
 let next=0;
 const pending=new Map();
 const call=(method,params={})=>new Promise((resolve,reject)=>{
   const id=++next;pending.set(id,{resolve,reject});ws.send(JSON.stringify({id,method,params}));
 });
 const encoded=s=>Buffer.from(s).toString("base64");
 let interactive=true,editEntry=false;
 let width=341;
 const snapshot=()=>({
   v:1,session,interactive,index:0,role:"assistant",name:"Synthetic",message:"Example",
   rows:[],chat:{},messageVariables:{},
   ...(interactive?{preset:{prompts:[{id:"a",name:"A",enabled:true,role:"system",position:{type:"relative"},content:"A"}],
     prompts_unused:[{id:"b",name:"B",enabled:false,role:"user",position:{type:"relative"},content:"B"}],settings:{},extensions:{}}}:{})
 });
 const shell=()=>[
   '<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">',
   '<style>html,body{margin:0}iframe{display:block;width:100%;height:400px;border:0}</style>',
   '<iframe sandbox="allow-scripts allow-forms"></iframe><script>',
   'window.records=[];window.fixtureCase=location.search;const frame=document.querySelector("iframe");',
   'window.addEventListener("message",e=>{if(e.source===frame.contentWindow&&e.origin==="null"&&typeof e.data==="string") {try{records.push(JSON.parse(e.data));}catch(_){}}});',
   'window.ack=seq=>frame.contentWindow.postMessage({kind:"draft-accepted",session:"'+session+'",seq},"*");',
   'frame.srcdoc=new TextDecoder().decode(Uint8Array.from(atob("'+encoded(frame())+'"),c=>c.charCodeAt(0)));</script>'
 ].join("");
 const frame=()=>[
   '<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">',
   '<style>body{margin:0;font:16px sans-serif}.row{display:flex;gap:5px}button{width:100px;height:44px}summary{height:36px}#nested{height:60px;overflow:auto}#nested div{height:450px}#tall{height:650px;}</style>',
   '<script id="xuyan-browser-data" type="application/json">'+encoded(JSON.stringify(snapshot()))+'</script>',
   '<script>'+bootstrap.replace(/<\/script/gi,'<\\/script')+'</script>',
   '<div class="row"><button id="draft">Draft</button><button id="preset">Preset</button><button id="bad">Denied</button></div>',
   '<details id="details"><summary>Expand</summary><div id="tall">Long card</div></details>',
   '<div id="nested"><div>Nested scroll</div></div><output id="output"></output>',
   '<script>document.getElementById("draft").onclick=()=>{const count=Number(localStorage.getItem("route")||0)+1;localStorage.setItem("route",count);triggerSlash("/setinput Route "+count);};',
   'document.getElementById("preset").onclick=async()=>{if('+editEntry+')await updatePresetWith("in_use",async p=>{p.prompts[0].enabled=false;const b=p.prompts_unused.pop();b.content="Edited";b.enabled=true;p.prompts.unshift(b);return p;});else{const p=getPreset("in_use");p.prompts[0].enabled=false;await replacePreset("in_use",p);}triggerSlash("/send Continue | /trigger");};',
   'document.getElementById("bad").onclick=async()=>{try{const p=getPreset("in_use");p.settings.temperature=2;await replacePreset("in_use",p);}catch(e){document.getElementById("output").textContent=e.message;}};',
   'setTimeout(()=>{try{triggerSlash("/send timer | /trigger")}catch(e){document.getElementById("output").textContent="timer denied";}},30);</script>'
 ].join("");
 ws.addEventListener("message",e=>{
   const value=JSON.parse(e.data);
   if(value.id){const p=pending.get(value.id);if(p){pending.delete(value.id);value.error?p.reject(Error(JSON.stringify(value.error))):p.resolve(value.result);}return;}
   if(value.method==="Fetch.requestPaused"){
     const p=value.params,url=p.request.url;
     let body,type;
     if(url.startsWith(origin+"/shell.html?")){body=shell();type="text/html"}
     else if(url===origin+"/frame.html"){body=frame();type="text/html"}
     else if(url===origin+"/bootstrap.js"){body=bootstrap;type="text/javascript"}
     else {void call("Fetch.failRequest",{requestId:p.requestId,errorReason:"BlockedByClient"});return;}
     void call("Fetch.fulfillRequest",{requestId:p.requestId,responseCode:200,responseHeaders:[
       {name:"Content-Type",value:type+"; charset=utf-8"},{name:"Cache-Control",value:"no-store"}
     ],body:encoded(body)});
   }
 });
 await call("Page.enable");
 await call("Runtime.enable");
 await call("Fetch.enable",{patterns:[{urlPattern:"*",requestStage:"Request"}]});
 const evaluate=async expression=>{try{return (await call("Runtime.evaluate",{expression,returnByValue:true,awaitPromise:true})).result.value;}catch{return undefined;}};
 const records=async kind=>await evaluate("Array.isArray(window.records)?records.filter(x=>x.kind==="+JSON.stringify(kind)+"):[]")||[];
 const press=(x,y,type,buttons)=>call("Input.dispatchMouseEvent",{type,x,y,button:"left",buttons,clickCount:1});
 async function click(x,y){await press(x,y,"mousePressed",1);await press(x,y,"mouseReleased",0);}
 async function load(w,mode){
   width=w;interactive=mode;
   await call("Emulation.setDeviceMetricsOverride",{width:w,height:640,deviceScaleFactor:1,mobile:true});
   const id="?fixture="+w+"-"+mode+"-"+Date.now();
   await call("Page.navigate",{url:origin+"/shell.html"+id});
   await until(async()=>await evaluate("window.fixtureCase===" + JSON.stringify(id))&&(await records("ready")).length===1,"iframe ready");
   await until(async()=>(await records("layout")).length>0,"layout report");
   await sleep(300);
   assert.deepEqual(await records("proposal"),[],"initialization/timer cannot submit");
 }
 for(const w of [320,341,411,600]){
   await load(w,true);
   const before=(await records("layout")).at(-1).height;
   assert.ok(before<400,"short card should report natural height, got "+before+" at "+w);
   await click(40,62);
   await until(async()=>(await records("layout")).some(x=>x.height>before+300),"expanded details height");
   await click(40,62);
   await until(async()=>(await records("layout")).at(-1)?.height<before+30,"collapsed details height");
   await press(25,105,"mousePressed",1);
   await until(async()=>(await records("layout")).some(x=>x.down),"nested scroll affordance");
   await press(25,105,"mouseReleased",0);
   await click(45,20);
   let proposals=await until(async()=>{const p=await records("proposal");return p.length===1?p:null;},"first trusted draft");
   assert.equal(proposals[0].draft,"Route 1");assert.equal(proposals[0].seq,1);
   await evaluate("window.ack(99)");
   await sleep(100);
   assert.equal((await records("proposal")).length,1,"stale ack cannot release another action");
   await evaluate("window.ack(1)");
   await sleep(100);
   await click(45,20);
   proposals=await until(async()=>{const p=await records("proposal");return p.length===2?p:null;},"second trusted draft");
   assert.equal(proposals[1].draft,"Route 2");assert.equal(proposals[1].seq,2);
   await evaluate("window.ack(2)");
   await sleep(100);
   // A host settings write must fail despite an actual user click.
   await click(245,20);await sleep(1500);
   assert.equal((await records("proposal")).length,2);
   await click(145,20);
   proposals=await until(async()=>{const p=await records("proposal");return p.length===3?p:null;},"typed preset delta");
   assert.deepEqual(proposals[2].mutation.preset,{order:[{id:"a",enabled:false}]});
   assert.equal(proposals[2].send,"/send Continue");
   editEntry=true;
   await load(w,true);
   await click(145,20);
   const edited=await until(async()=> (await records("proposal"))[0],"edited preset delta");
   editEntry=false;
   assert.deepEqual(edited.mutation.preset,{order:[{id:"b",enabled:true},{id:"a",enabled:false}],entries:[{id:"b",name:"B",role:"user",position:{type:"relative"},content:"Edited"}]});
   assert.equal(edited.send,"/send Continue");
   console.log("ACTUAL_BROWSER_MOBILE_PASS",w,"details/nested scroll/page-local storage/two draft acknowledgements/preset delta");
 }
 await load(341,false);
 await click(145,20);await sleep(1500);
 assert.equal((await records("proposal")).length,0,"read-only page has no preset authority");
 await click(45,20);
 const drafts=await until(async()=>{const p=await records("proposal");return p.length===1?p:null;},"read-only deliberate draft");
 assert.equal(drafts[0].draft,"Route 1");
 assert.equal(drafts[0].mutation,undefined);
 console.log("ACTUAL_BROWSER_READ_ONLY_PASS");
}catch(e){
 console.error(e,chromeLog);process.exitCode=1;
}finally{
 ws?.close();chrome.kill("SIGTERM");
 await sleep(300);await rm(profile,{recursive:true,force:true}).catch(()=>{});
}
