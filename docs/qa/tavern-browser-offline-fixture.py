"""Generate an isolated synthetic DOM/Helper fixture; no network, no browser launch.
Usage: python docs/qa/tavern-browser-offline-fixture.py --output <temporary.html>
Open the generated file in an offline disposable browser profile.
This exercises production browser bootstrap code only; outer host records inert proposals.
No Android, no real account, no actual RP card, no model, no host state writes.
"""
import argparse
import base64
import json
from pathlib import Path

def b64(value):
    return base64.b64encode(value.encode("utf-8")).decode("ascii")

def generate(root):
    bootstrap = (root / "app/src/main/assets/tavern-browser/bootstrap.js").read_text(encoding="utf-8")
    snapshot = {
        "session": "12345678-1234-1234-1234-123456789abc", "interactive": True,
        "index": 0, "role": "assistant", "name": "Fixture", "message": "Synthetic",
        "rows": [{"index": 0, "role": "assistant", "name": "Fixture", "message": "Synthetic", "data": {}}],
        "chat": {"visits": 1}, "messageVariables": {},
        "native": {"stat_data": {"points": 1}, "display_data": {"points": 1}},
    }
    inner = """<!doctype html><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'; style-src 'unsafe-inline'; connect-src 'none'; form-action 'none'; base-uri 'none'">
<style>#card { display:grid; grid-template-columns:1fr 1fr; gap:8px; padding:12px; } #output {color:rgb(12,34,56)}</style>
<script id="xuyan-browser-data" type="application/json">""" + b64(json.dumps(snapshot)) + "</script><script>" + bootstrap.replace("</script", "<\\/script") + """</script>
<div id="card">
<label>Points <input type="number" id="points" value="4"></label>
<label>Path <select id="route"><option>Left</option><option>Right</option></select></label>
<button id="local">DOM-only change</button><button id="submit">Propose MVU and next turn</button>
<div id="output">Initial</div>
</div>
<script>
document.getElementById('local').addEventListener('click',()=>{
 const output=document.getElementById('output');
 const node=document.createElement('span');node.textContent=getComputedStyle(output).color+' / '+document.getElementById('route').value;
 output.replaceChildren(node);
});
document.getElementById('submit').addEventListener('click',async()=>{
 const step=Mvu.getMvuData();
 step.stat_data.points=Number(document.getElementById('points').value);
 await Mvu.replaceMvuData(step);
 triggerSlash('/send Continue on '+document.getElementById('route').value+' | /trigger');
});
// This timer must not be able to propose/send without actual user input.
setTimeout(()=>{try{triggerSlash('/send timer | /trigger')}catch(e){document.getElementById('output').textContent='Timer denied';}},20);
</script>"""
    return """<!doctype html><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-src about:; connect-src 'none'">
<h1>Xuyan synthetic browser fixture</h1><p>Wait: Timer denied, zero proposals. Change controls and click DOM-only: RGB value/path. Click Propose: exactly one inert proposal, not a host write.</p>
<iframe sandbox="allow-scripts allow-forms" style="width:100%;height:260px;border:1px solid gray"></iframe>
<p id="count">Proposals: 0</p><pre id="out"></pre>
<script>
const frame=document.querySelector('iframe');let count=0;
window.addEventListener('message',e=>{
 if(e.source!==frame.contentWindow||e.origin!=='null'||typeof e.data!=='string'||e.data.length>262144)return;
 let obj;try{obj=JSON.parse(e.data)}catch(_){return;}
 if(obj.session!=='12345678-1234-1234-1234-123456789abc'||obj.v!==1)return;
 if(obj.kind==='proposal'){count++;document.getElementById('count').textContent='Proposals: '+count;document.getElementById('out').textContent=JSON.stringify(obj,null,2);}
});
frame.srcdoc=new TextDecoder().decode(Uint8Array.from(atob('""" + b64(inner) + """'),c=>c.charCodeAt(0)));
</script>"""

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    project = Path(__file__).resolve().parents[2]
    if args.output.exists():
        raise SystemExit("Refusing to overwrite an existing file")
    args.output.write_text(generate(project), encoding="utf-8")
    print(args.output)
