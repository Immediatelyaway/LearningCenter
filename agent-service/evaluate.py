"""End-to-end decision graph benchmark. All data is synthetic. No production credentials."""
import argparse
import json
import os
from pathlib import Path
import secrets
import statistics
import tempfile
import time

import httpx
from fastapi.testclient import TestClient
from lingua_agent.service import create_app
from lingua_agent.model import encode

# A fixture pairs a deterministic model trace with expected outcomes and tool evidence.
# The optional live runner uses the assertions and fixture tools, never the scripted model replies.
def action(tool, **args):
    return encode(dict(tool=tool, args=args))


CASES = [
    dict(name="word", goal="abandon", replies=["放弃、遗弃。"], expected=[], answer="放弃"),
    dict(name="phrase", goal="steer clear of", replies=["避开，远离。"], expected=[], answer="避"),
    dict(name="scene", goal="为什么这里用 would？", scene={"caption":"Would you mind opening the window?"},
         replies=[action("SCENE"),"语气更委婉。"], required="Would you mind", expected=[], answer="委婉"),
    dict(name="follow-up", goal="把它加入生词本", history=[dict(role="USER",text="abandon")],
         replies=[action("SAVE_WORD",word="abandon"),"已收藏 abandon。"], expected=["SAVE_WORD"],
         required="abandon", args={"SAVE_WORD":{"word":"abandon"}}, answer="abandon"),
    dict(name="authorized-path",goal="帮我生成英文字幕",scene={"videoId":"5","title":"English.mp4"},
         replies=[action("VIDEO_DETAILS",resourceId="5"),action("RECOGNIZE_VIDEO",resourceId="5",language="en"),
                  "已提交识别。"],expected=["VIDEO_DETAILS","RECOGNIZE_VIDEO"],
         args={"RECOGNIZE_VIDEO":{"resourceId":"5","language":"en"}},answer="提交"),
    dict(name="recover",goal="上次识别的字幕里有哪些生词？",
         replies=[action("LAST_RECOGNITION"),action("VIDEO_VOCABULARY",resourceId="5"),
                  action("READ_SUBTITLES",resourceId="5"),"abandon 指放弃。"],
         expected=["LAST_RECOGNITION","VIDEO_VOCABULARY","READ_SUBTITLES"],
         required="词频统计不可用",answer="abandon",fail=True),
    dict(name="review",goal="生成英文字幕，再查不确定的台词并整理生词",scene={"videoId":"5","title":"English.mp4"},
         replies=[action("VIDEO_DETAILS",resourceId="5"),action("RECOGNIZE_VIDEO",resourceId="5",language="en"),
                  action("WAIT_RECOGNITION"),action("REVIEW_CUES",resourceId="5"),
                  action("VIDEO_VOCABULARY",resourceId="5"),"识别完成。注意 abandon。"],
         expected=["VIDEO_DETAILS","RECOGNIZE_VIDEO","WAIT_RECOGNITION","REVIEW_CUES","VIDEO_VOCABULARY"],
         required="confidence=0.26",answer="abandon"),
    dict(name="clarify",goal="把视频加进计划",replies=[action("ASK",question="需要哪个视频和计划？"),"收到，第一课。"],
         expected=["ASK"],answer="第一课",required="第一课"),
]
TOOLS = dict(SAVE_WORD="已收藏 abandon", VIDEO_DETAILS="视频 5 可读取，无字幕", RECOGNIZE_VIDEO="任务 7 已提交",
             LAST_RECOGNITION="视频 5 识别完成", WAIT_RECOGNITION="字幕已生成", REVIEW_CUES="confidence=0.26 abandon",
             VIDEO_VOCABULARY="abandon 3 次", READ_SUBTITLES="Don't abandon your plans.", ASK="第一课")


def live(step, url, model):
    # Dedicated evaluation configuration. No actual tools can modify the user's workspace.
    key=os.getenv("LINGUA_EVAL_KEY")
    messages=[{"role":"user" if m["role"]=="human" else m["role"],"content":m["content"]} for m in step["messages"]]
    response=httpx.post(url.rstrip("/")+"/chat/completions", headers={"Authorization":"Bearer "+key} if key else {},
                        json={"model":model,"messages":messages,"max_tokens":step["maxOutput"],"temperature":0},
                        timeout=60,trust_env=False)
    response.raise_for_status()
    data=response.json()
    return dict(ok=True,text=data["choices"][0]["message"]["content"],tokens=data.get("usage",{}).get("total_tokens",0))


def trial(client, case, args):
    started=time.perf_counter()
    ids={"user":"1","chat":"2","run":secrets.token_hex(10)}
    context={k:case[k] for k in ("goal","scene","history") if k in case}
    payload=dict(**ids,start=dict(model="1",**context))
    calls=[]
    provided=[]
    replies=iter(case["replies"])
    valid=True
    while True:
        response=client.post("/v1/step",json=payload)
        response.raise_for_status()
        step=response.json()
        if step["kind"]=="done":
            break
        if step["kind"]=="model":
            provided.append(step["messages"][1]["content"])
            result=live(step,args.url,args.model) if args.url else dict(ok=True,text=next(replies))
        else:
            name=step["name"]
            calls.append(name)
            valid &= all(step["args"].get(k)==v for k,v in case.get("args",{}).get(name,{}).items())
            result=dict(ok=name in TOOLS,text=TOOLS.get(name,"测试资源不可用"))
            if case.get("fail") and name=="VIDEO_VOCABULARY":
                result=dict(ok=False,text="词频统计不可用")
        payload=dict(**ids,expected=step["expected"],result=result)
    latency=round((time.perf_counter()-started)*1000,1)
    client.post("/v1/step",json=dict(**ids,cancel=True)).raise_for_status()
    matched=case["answer"] in step["text"] and case.get("required","") in "\n".join(provided)
    return dict(case=case["name"],passed=matched and calls==case["expected"] and valid,
                tools=calls,unexpected_question="ASK" in calls and "ASK" not in case["expected"],
                latency_ms=latency,**step["stats"])


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--url",help="Optional OpenAI-compatible test base URL. Sends synthetic examples only.")
    parser.add_argument("--model")
    parser.add_argument("--out",type=Path)
    args=parser.parse_args()
    if bool(args.url)!=bool(args.model):
        parser.error("Specify --url and --model together")
    if args.url and not (args.url.startswith("https://") or args.url.startswith("http://127.0.0.1:")):
        parser.error("Use HTTPS or local loopback")
    token=secrets.token_hex(32)
    with tempfile.TemporaryDirectory() as work:
        with TestClient(create_app(Path(work),token),headers={"Authorization":"Bearer "+token}) as client:
            results=[trial(client,c,args) for c in CASES]
    summary=dict(model=args.model or "scripted",completion=statistics.mean(r["passed"] for r in results),
                 unexpected_question_rate=statistics.mean(r["unexpected_question"] for r in results),
                 median_ms=round(statistics.median(r["latency_ms"] for r in results),1),
                 total_tokens_or_estimate=sum(r["tokens"] for r in results))
    print(encode(summary))
    if args.out:
        args.out.write_text(json.dumps(dict(summary=summary,results=results),indent=2)+"\n",encoding="utf8")
    if summary["completion"]<1:
        raise SystemExit(1)


if __name__=="__main__":
    main()
