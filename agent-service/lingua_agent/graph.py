"""Bounded, resumable decision loop. All node updates are pure JSON."""
import json
import time
from typing import TypedDict

from langgraph.graph import StateGraph, START, END
from pydantic import ValidationError

from .model import SpringChat, encode, estimate, messages
from .response import decode
from .tools import REGISTRY


class AgentState(TypedDict):
    goal: str
    history: list
    scene: dict
    observed_at: float
    files: list
    model: str
    native: bool
    temperature: float | None
    capacity: int
    output_limit: int
    plan: list
    observations: list
    remaining: int
    tokens_left: int
    tokens: int
    failures: int
    consecutive_errors: int
    calls: int
    action: dict
    receipt: dict
    status: str
    answer: str
    seen: list
    pending: dict


def expired(state):
    return time.time()-state["observed_at"]>300


def stop(text):
    return {"status":"done","answer":text,"pending":{}}


def recover(state, reason):
    streak=state.get("consecutive_errors",0)
    if streak>=2:
        return stop("暂时无法完成剩余步骤。"+reason[:300])
    return {"failures":state["failures"]+1, "consecutive_errors":streak+1, "status":"retry",
            "observations":state["observations"]+[{"error":reason[:500]}]}


def decide(s):
    if s["remaining"]<=0 or s["tokens_left"]<256:
        return stop("已达到本轮执行预算，未继续操作。"+s["receipt"].get("text","")[:500])
    try:
        prompt,cost=messages({**s,"scene":{} if expired(s) else s["scene"]})
    except ValueError:
        return stop("单次请求超过模型的上下文容量。请缩短选段或提高容量。")
    available=min(s["output_limit"],s["tokens_left"]-cost,s["capacity"]-cost)
    if available<64:
        return stop("剩余预算不足以进行下一次模型调用。"+s["receipt"].get("text","")[:500])
    llm=SpringChat(model_id=s["model"], temperature=s["temperature"], max_output=available)
    if s.get("native"):
        llm=llm.bind_tools(REGISTRY.values())
    result=llm.invoke(prompt,config={"callbacks":[]})
    text=result.content.strip()
    used=result.response_metadata["tokens"] or (cost+estimate(text))
    update={"remaining":s["remaining"]-1,"calls":s["calls"]+1,
            "tokens":s["tokens"]+used,"tokens_left":s["tokens_left"]-used}
    if result.response_metadata["failed"]:
        return update | stop("模型调用未完成。"+text[:250])
    if not text or "<think" in text.lower():
        return update | recover(s,"请直接给出最终回答或有效工具请求。")
    try:
        choice=decode(text)
        if choice is None:
            return update | stop(text[:9000])
        action=choice.model_dump()
        schema=REGISTRY[choice.tool].args_schema
        action["args"]=schema.model_validate(choice.args).model_dump(exclude_none=True)
        key=choice.tool+json.dumps(action["args"],sort_keys=True,ensure_ascii=False)
        if key in s["seen"] and choice.tool not in ("WAIT_RECOGNITION","ASK"):
            return update | recover(s,"本轮已执行该调用。使用结果或调整工具和参数。")
        return update | {"action":action,"plan":choice.plan or s["plan"],"seen":s["seen"]+[key],
                         "pending":action,"status":"tool"}
    except (ValidationError, ValueError, TypeError, RecursionError) as exc:
        error="格式无效，请只返回一个合法请求，或直接用自然语言回答。"
        if isinstance(exc,ValidationError):
            error+=str([(e["loc"],e["type"]) for e in exc.errors()[:3]])
        return update | recover(s,error)


def execute(s):
    action=s["action"]
    name=action["tool"]
    if name=="SCENE":
        if expired(s) or s["scene"].get("stale") or not s["scene"]:
            receipt={"ok":False,"text":"当前没有实时画面。可用历史引用查找上次视频。"}
        else:
            receipt={"ok":True,"text":encode(s["scene"])}
    else:
        receipt=REGISTRY[name].invoke(action["args"])
    return {"receipt":receipt,"pending":{},"status":"verify"}


def verify(s):
    rec=s["receipt"]
    if rec.get("cancelled"):
        return stop("已取消这一步，未继续执行。")
    if rec.get("terminal"):
        return stop(rec["text"][:9000])
    if not rec.get("ok"):
        return recover(s,rec.get("text") or "工具未能返回有效结果")
    action=s["action"]
    if action["finish"] and action["tool"] not in ("ASK","SCENE","PREFERENCES"):
        return stop(rec.get("text","")[:9000] or "步骤已结束。")
    observation={"tool":action["tool"],"result":rec.get("text","")[:4500],
                 "evidence":rec.get("evidence",{})}
    return {"status":"next","consecutive_errors":0,"observations":s["observations"]+[observation]}


def compile_graph(checkpointer):
    builder=StateGraph(AgentState)
    builder.add_node("decide",decide)
    builder.add_node("execute",execute)
    builder.add_node("verify",verify)
    builder.add_edge(START,"decide")
    builder.add_conditional_edges("decide",lambda s: s["status"],
                                  {"done":END,"tool":"execute","retry":"decide"})
    builder.add_edge("execute","verify")
    builder.add_conditional_edges("verify",lambda s:s["status"],
                                  {"done":END,"retry":"decide","next":"decide"})
    return builder.compile(checkpointer=checkpointer)
