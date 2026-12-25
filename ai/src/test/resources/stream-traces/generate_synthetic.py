#!/usr/bin/env python3
"""Write protocol-shaped synthetic SSE events only; never load old traces or call a provider.

Usage: python3 generate_synthetic.py /path/to/EMPTY/generated
The target must be absent or empty. The replay harness generates expected.json snapshots.
"""
import argparse
import base64
import json
from pathlib import Path

def event(payload, name=None, i=None):
    row = {"data": payload if isinstance(payload, str) else json.dumps(payload, ensure_ascii=False, separators=(",", ":"))}
    if name is not None:
        row["event"] = name
    if i is not None:
        row["id"] = f"fixture-{i}"
    return row

def query(i):
    return f"Synthetic topic {i}"

SIG = base64.b64encode(b"local-synthetic-signature").decode()
# JPEG SOI / EOI markers only; no actual image or copied media bytes.
JPEG = base64.b64encode(bytes([0xff, 0xd8, 0xff, 0xd9])).decode()

def claude(mixed=False):
    rows = []
    def push(kind, **fields):
        rows.append(event(dict(type=kind, **fields), kind, len(rows)))
    def start(i, **block):
        push("content_block_start", index=i, content_block=block)
    def delta(i, **d):
        push("content_block_delta", index=i, delta=d)
    def stop(i):
        push("content_block_stop", index=i)
    push("message_start", message={"id":"fixture-claude","model":"fixture-model","usage":{"input_tokens":12}})
    start(0,type="thinking",thinking="")
    delta(0,type="thinking_delta",thinking="Synthetic visible reasoning")
    delta(0,type="signature_delta",signature=SIG)
    stop(0)
    if mixed:
        start(1,type="tool_use",id="fixture-client-1",name="list_memories",input={})
        delta(1,type="input_json_delta",partial_json='{"topic":"Kotlin"}')
        stop(1)
        start(2,type="server_tool_use",id="fixture-server-1",name="web_search",input={"query":"Synthetic search"})
        stop(2)
        start(3,type="web_search_tool_result",tool_use_id="fixture-server-1",content=[{"type":"web_search_result","url":"https://example.invalid/synthetic","title":"Synthetic result","encrypted_content":"fixture-only"}])
        stop(3)
        push("message_delta",delta={"stop_reason":"tool_use"},usage={"output_tokens":7})
    else:
        for i in range(1,4):
            start(i,type="tool_use",id=f"fixture-tool-{i}",name="search_web",input={})
            delta(i,type="input_json_delta",partial_json=json.dumps({"query":query(i)}))
            stop(i)
        push("message_delta",delta={"stop_reason":"tool_use"},usage={"output_tokens":7})
    push("message_stop")
    return rows

def google(mode):
    rows = []
    def push(parts, finish=None, usage=False):
        candidate = {"content":{"role":"model","parts":parts}}
        if finish: candidate["finishReason"]=finish
        payload={"candidates":[candidate]}
        if usage: payload["usageMetadata"]={"promptTokenCount":12,"candidatesTokenCount":3,"thoughtsTokenCount":2,"totalTokenCount":17}
        rows.append(event(payload,i=len(rows)))
    push([{"text":"Synthetic visible reasoning","thought":True}])
    if mode == "function":
        push([{"functionCall":{"id":f"fixture-tool-{i}","name":"search_web","args":{"query":query(i)}}} for i in range(1,4)], "STOP", True)
    elif mode == "mixed":
        push([{"functionCall":{"id":"fixture-memory","name":"memory_read","args":{"path":"/topics/entertainment.md"}},"thoughtSignature":SIG}], "STOP", True)
    elif mode == "search":
        for i in range(2):
            push([{"toolCall":{"id":f"fixture-web-{i}","toolType":"GOOGLE_SEARCH_WEB","args":{"query":query(i)}},"thoughtSignature":base64.b64encode(f"fixture-call-{i}".encode()).decode()}])
            push([{"toolResponse":{"id":f"fixture-web-{i}","toolType":"GOOGLE_SEARCH_WEB","response":{"items":[{"title":"Synthetic example","url":"https://example.invalid"}]}},"thoughtSignature":base64.b64encode(f"fixture-response-{i}".encode()).decode()}])
        push([{"text":"Synthetic answer."}])
        push([{"text":"","thoughtSignature":base64.b64encode(b"fixture-final").decode()}],"STOP",True)
    elif mode == "image":
        push([{"inlineData":{"mimeType":"image/jpeg","data":JPEG},"thoughtSignature":SIG}],"STOP",True)
    # Google signature tests parse every event's data as JSON, so rely on onClosed.
    return rows

def chat_completions(structured=False):
    rows=[]
    def push(delta, finish=None, usage=None):
        body={"id":"fixture-completion","model":"fixture-model","choices":[{"index":0,"delta":delta,"finish_reason":finish}]}
        if usage: body["usage"]=usage
        rows.append(event(body, i=len(rows)))
    reasoning={"reasoning_content":"Synthetic visible reasoning"}
    if structured:
        reasoning["reasoning_details"]=[{"type":"reasoning.text","index":0,"format":"anthropic-claude-v1","id":"fixture-reasoning","text":"Synthetic visible reasoning","signature":SIG}]
    push(reasoning)
    push({"tool_calls":[{"index":i,"id":f"fixture-tool-{i}","type":"function","function":{"name":"search_web","arguments":json.dumps({"query":query(i)})}} for i in range(3)]},"tool_calls")
    push({},"tool_calls",{"prompt_tokens":12,"completion_tokens":5,"total_tokens":17})
    rows.append(event("[DONE]"))
    return rows

def responses(server=False):
    rows=[]
    def push(kind,**fields):
        rows.append(event(dict(type=kind,**fields),kind,len(rows)))
    push("response.output_item.added",output_index=0,item={"type":"reasoning","id":"fixture-reasoning","summary":[]})
    push("response.reasoning_summary_text.delta",item_id="fixture-reasoning",summary_index=0,delta="Synthetic visible")
    push("response.reasoning_summary_text.done",item_id="fixture-reasoning",summary_index=0,text="Synthetic visible reasoning")
    push("response.output_item.done",item={"type":"reasoning","id":"fixture-reasoning","encrypted_content":"fixture-only","summary":[{"type":"summary_text","text":"Synthetic visible reasoning"}]})
    if server:
        for index,status in enumerate(("completed","failed"),1):
            item={"type":"web_search_call","id":f"fixture-web-{index}","status":"in_progress","action":{"type":"search","query":query(index)}}
            push("response.output_item.added",output_index=index,item=item)
            push("response.web_search_call.searching",item_id=item["id"])
            push("response.output_item.done",output_index=index,item=dict(item,status=status))
    else:
        for index in range(1,4):
            item={"type":"function_call","id":f"fixture-fc-{index}","call_id":f"fixture-call-{index}","name":"search_web","arguments":""}
            push("response.output_item.added",output_index=index,item=item)
            args=json.dumps({"query":query(index)})
            push("response.function_call_arguments.delta",item_id=item["id"],delta=args[:5])
            push("response.function_call_arguments.delta",item_id=item["id"],delta=args[5:])
            push("response.function_call_arguments.done",item_id=item["id"],arguments=args)
            push("response.output_item.done",output_index=index,item=dict(item,arguments=args))
    push("response.completed",response={"id":"fixture-response","model":"fixture-model","status":"completed","usage":{"input_tokens":12,"output_tokens":5,"total_tokens":17}})
    return rows

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output",type=Path)
    target=parser.parse_args().output
    if target.exists() and (not target.is_dir() or any(target.iterdir())):
        raise SystemExit("Refusing non-empty target; use a fresh, isolated directory.")
    cases={
        "claude/deepseek-anthropic-tool":claude(True),
        "claude/openrouter-claude-tool":claude(),
        "google-generateContent/gemini-tool":google("function"),
        "google-generateContent/gemini-search-tool":google("mixed"),
        "google-generateContent/gemini-search-continue":google("search"),
        "google-generateContent/gemini-image":google("image"),
        "openai-chat/deepseek-chat-tool":chat_completions(),
        "openai-chat/openrouter-completions-tool":chat_completions(True),
        "openai-responses/deepseek-responses-tool":responses(),
        "openai-responses/deepseek-responses-server-tool":responses(True),
        "openai-responses/openai-responses-tool":responses(),
        "openai-responses/openrouter-gpt-responses-tool":responses(),
    }
    for name,rows in cases.items():
        directory=target/name
        directory.mkdir(parents=True,exist_ok=True)
        (directory/"events.jsonl").write_text("\n".join(json.dumps(r,ensure_ascii=False,separators=(",",":")) for r in rows)+"\n",encoding="utf-8")
    print(f"Wrote {len(cases)} synthetic cases; expected snapshots must be created and reviewed offline.")

if __name__=="__main__":
    main()
