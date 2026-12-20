import contextlib
import hashlib
import json
import os
import secrets
import sqlite3
import threading
import time
from pathlib import Path

from fastapi import Depends, FastAPI, Header, HTTPException
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from langgraph.checkpoint.sqlite import SqliteSaver
from langgraph.types import Command
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import SimpleSpanProcessor, SpanExporter, SpanExportResult
from pydantic import BaseModel, ConfigDict, Field, model_validator

from .graph import compile_graph


class Start(BaseModel):
    model_config=ConfigDict(extra="forbid")
    goal: str=Field(min_length=1,max_length=20000)
    model: str=Field(min_length=1,max_length=64)
    history: list[dict]=Field(default_factory=list,max_length=24)
    scene: dict=Field(default_factory=dict)
    files: list[dict]=Field(default_factory=list,max_length=200)
    steps: int=Field(9,ge=1,le=24)
    budget: int=Field(65536,ge=512,le=512000)
    capacity: int=Field(32768,ge=4096,le=256000)
    output_limit: int=Field(2048,ge=128,le=16000)
    native: bool=False
    temperature: float | None=Field(None,ge=0,le=2,allow_inf_nan=False)

    def initial(self):
        return dict(self.model_dump(exclude={"steps","budget"}),observed_at=time.time(),
                    plan=[],observations=[],remaining=self.steps,tokens_left=self.budget,
                    tokens=0,failures=0,calls=0,action={},receipt={},status="new",
                    answer="",seen=[],pending={})


class Step(BaseModel):
    model_config=ConfigDict(extra="forbid")
    user: str=Field(pattern=r"^[1-9]\d{0,18}$")
    chat: str=Field(pattern=r"^[1-9]\d{0,18}$")
    run: str=Field(pattern=r"^[a-zA-Z0-9_-]{8,96}$")
    start: Start | None=None
    expected: str | None=None
    result: dict | None=None
    cancel: bool=False

    @model_validator(mode="after")
    def check(self):
        if sum([self.start is not None,self.result is not None,self.cancel])!=1 or (
                self.result is not None and not self.expected):
            raise ValueError("Invalid step")
        return self


class Metrics(SpanExporter):
    """Local only. Never persist model inputs, tool parameters, IDs or exception text in traces."""
    def __init__(self,path):
        self.path=path
        self.lock=threading.Lock()

    def export(self,spans):
        with self.lock:
            if self.path.exists() and self.path.stat().st_size>4_000_000:
                self.path.replace(self.path.with_suffix(".old"))
            with self.path.open("a",encoding="utf8") as file:
                for span in spans:
                    file.write(json.dumps(dict(trace=format(span.context.trace_id,"032x"),
                        ms=(span.end_time-span.start_time)/1e6,**dict(span.attributes)))+"\n")
        return SpanExportResult.SUCCESS


def create_app(directory:Path,secret:str):
    if len(secret)<32:
        raise ValueError("Set a private application token")
    directory.mkdir(parents=True,exist_ok=True)
    locks=[threading.Lock() for _ in range(32)]
    provider=TracerProvider()
    provider.add_span_processor(SimpleSpanProcessor(Metrics(directory/"metrics.jsonl")))
    tracer=provider.get_tracer("lingua.graph")

    @contextlib.asynccontextmanager
    async def lifespan(app):
        with contextlib.closing(sqlite3.connect(directory/"checkpoints.sqlite3",
                                               check_same_thread=False,timeout=20)) as db:
            db.execute("PRAGMA secure_delete=ON")
            saver=SqliteSaver(db)
            saver.setup()
            db.execute("CREATE TABLE IF NOT EXISTS expiry (thread TEXT PRIMARY KEY,until INTEGER)")
            expired=db.execute("SELECT thread FROM expiry WHERE until < ?",(time.time(),)).fetchall()
            for (key,) in expired:
                saver.delete_thread(key)
            db.execute("DELETE FROM expiry WHERE until < ?",(time.time(),))
            db.commit()
            app.state.saver=saver
            app.state.graph=compile_graph(saver)
            yield
        provider.shutdown()

    def authenticate(authorization:str=Header("")):
        if not secrets.compare_digest(authorization.encode(),("Bearer "+secret).encode()):
            raise HTTPException(403,"Forbidden")

    app=FastAPI(lifespan=lifespan,docs_url=None,openapi_url=None,redoc_url=None,
                dependencies=[Depends(authenticate)])

    @app.exception_handler(RequestValidationError)
    async def invalid(request,exc):
        return JSONResponse({"detail":"Invalid input"},422)

    @app.post("/v1/step")
    def step(req:Step):
        key=hashlib.sha256(f"{req.user}:{req.chat}:{req.run}".encode()).hexdigest()
        config={"configurable":{"thread_id":key},"recursion_limit":100}
        with locks[int(key[:2],16)%len(locks)],tracer.start_as_current_span("advance") as span:
            graph=app.state.graph
            saver=app.state.saver
            if req.cancel:
                saver.delete_thread(key)
                with saver.cursor() as cur:
                    cur.execute("DELETE FROM expiry WHERE thread=?",(key,))
                return {"kind":"cancelled"}
            before=graph.get_state(config)
            if req.start is not None:
                # Retried opens may retrieve the same boundary, never reset or fork it.
                if not before.values:
                    with saver.cursor() as cur:
                        cur.execute("INSERT OR REPLACE INTO expiry VALUES (?,?)",(key,int(time.time())+7*86400))
                    graph.invoke(req.start.initial(),config)
            else:
                if not before.interrupts or before.interrupts[0].id!=req.expected:
                    raise HTTPException(409,"Stale or unknown interrupt")
                if req.result.get("inspect") is True:
                    return {"kind":"ready"}
                graph.invoke(Command(resume=req.result),config)
            state=graph.get_state(config)
            values=state.values
            stats={k:values[k] for k in ("remaining","tokens","calls","failures")}
            span.set_attributes(stats)
            if state.interrupts:
                current=state.interrupts[0]
                span.set_attribute("boundary",current.value.get("name",current.value["kind"]))
                return {**current.value,"expected":current.id,"stats":stats}
            if state.next:
                raise HTTPException(409,"Interrupted outside boundary")
            span.set_attribute("boundary","done")
            return {"kind":"done","text":values["answer"],"stats":stats}

    return app
