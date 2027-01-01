"""Internal evidence workflow. No model calls, persistent graph state or generated answers."""

import os
import re
import secrets
import unicodedata
from functools import lru_cache
from pathlib import Path
from typing import Literal, TypedDict
from uuid import UUID

import httpx
from dotenv import dotenv_values
from fastapi import APIRouter, HTTPException, Request, Response
from langgraph.graph import END, START, StateGraph
from langgraph.runtime import Runtime
from langsmith import tracing_context
from pydantic import AwareDatetime, Field, SecretStr, ValidationError
from starlette.concurrency import run_in_threadpool

from .qa_search import fuse, retrieve
from .qa_tools import Contract, Fact, Passage, Scope, ToolError, Tools

router = APIRouter()
PATH = "/internal/v1/qa/threads/{thread}/versions/{version}/retrieve"
Intent = Literal["documents", "feedback", "mixed", "latest", "unsupported"]


class Config(Contract):
    api_port: int = Field(ge=1, le=65535)
    password: SecretStr


@lru_cache
def config():
    root = next(
        (p for p in Path(__file__).resolve().parents if (p / "compose.yaml").is_file()),
        Path.cwd(),
    )
    local = dotenv_values(root / ".env", interpolate=False)
    return Config(
        api_port=int(os.getenv("API_PORT", local.get("API_PORT") or "8080")),
        password=SecretStr(
            os.getenv("QA_TOOL_PASSWORD", local.get("QA_TOOL_PASSWORD") or "").strip()
        ),
    )


class Question(Contract):
    question: str = Field(min_length=1, max_length=500)


class Evidence(Contract):
    kind: Literal["document", "feedback"]
    source: Fact | Passage
    ranks: dict[str, int]
    rrf: float | None


class Result(Contract):
    intent: Intent
    status: Literal["verified", "no_evidence", "unsupported"]
    asOf: AwareDatetime
    evidence: list[Evidence]


class State(TypedDict, total=False):
    question: str
    intent: Intent
    scope: Scope
    lanes: dict[str, list[str]]
    ranked: list[tuple[str, float, dict[str, int]]]
    result: Result


def classify(text: str) -> Intent:
    if re.search(
        r"统计|总数|多少条|多少个客户|几条|排名|导出|全公司|其他部门|所有部门", text
    ):
        return "unsupported"
    docs = re.search(
        r"条款|文件|文档|合同|等待期|免责|官方|保障范围|产品说明|理赔材料", text
    )
    feedback = re.search(
        r"反馈|跟进|回访|异议|顾虑|担心|团队观察|销售记录|客户.{0,6}关注", text
    )
    if docs and feedback:
        return "mixed"
    if docs:
        return "documents"
    if feedback:
        # SQL lists records by date only. Keep topical qualifiers on the search path.
        if re.fullmatch(
            r"(?:请)?(?:查看|查询|看看|列出|显示)?(?:我|团队|我们团队)?的?"
            r"(?:最新|最近)的?(?:我|团队|客户)?的?(?:跟进|反馈|回访|销售记录)"
            r"(?:记录|情况)?(?:有哪些|是什么)?[?？。]?",
            text,
        ):
            return "latest"
        return "feedback"
    return "mixed"


def route(state: State):
    return {"intent": classify(state["question"])}


def scope(state: State, runtime: Runtime[Tools]):
    return {"scope": runtime.context.scope()}


def latest(state: State, runtime: Runtime[Tools]):
    data = runtime.context.latest()
    rows = [
        Evidence(kind="feedback", source=fact, ranks={}, rrf=None)
        for fact in data.feedback
    ]
    return {
        "result": Result(
            intent="latest",
            asOf=data.asOf,
            evidence=rows,
            status="verified" if rows else "no_evidence",
        )
    }


def search(state: State):
    lanes = retrieve(state["scope"], state["question"], state["intent"])
    return {"lanes": lanes}


def rank(state: State):
    return {"ranked": fuse(state["lanes"])}


def verify(state: State, runtime: Runtime[Tools]):
    evidence = []
    for key, score, ranks in state.get("ranked", [])[:10]:
        source = runtime.context.resolve(state["scope"].tenantId, key)
        if source is None:
            continue
        evidence.append(
            Evidence(
                kind="document" if isinstance(source, Passage) else "feedback",
                source=source,
                ranks=ranks,
                rrf=score,
            )
        )
        if len(evidence) == 5:
            break
    status = (
        "unsupported"
        if state["intent"] == "unsupported"
        else ("verified" if evidence else "no_evidence")
    )
    return {
        "result": Result(
            intent=state["intent"],
            status=status,
            asOf=state["scope"].asOf,
            evidence=evidence,
        )
    }


def build_graph():
    graph = StateGraph(State, context_schema=Tools)
    for node in (route, scope, latest, search, rank, verify):
        graph.add_node(node)
    graph.add_edge(START, "route")
    graph.add_conditional_edges(
        "route",
        lambda s: "latest" if s["intent"] == "latest" else "scope",
        ["latest", "scope"],
    )
    graph.add_conditional_edges(
        "scope",
        lambda s: "verify" if s["intent"] == "unsupported" else "search",
        ["verify", "search"],
    )
    graph.add_edge("search", "rank")
    graph.add_edge("rank", "verify")
    graph.add_edge("verify", END)
    graph.add_edge("latest", END)
    return graph.compile()


workflow = build_graph()


def invoke(thread, version, question, grant):
    cfg = config()
    # Keep credentials in the per-call runtime, never in the graph state or a shared session.
    with (
        tracing_context(enabled=False),
        httpx.Client(
            base_url=f"http://127.0.0.1:{cfg.api_port}",
            headers={"X-QA-Key": cfg.password.get_secret_value(), "X-QA-Grant": grant},
            timeout=5,
            trust_env=False,
            follow_redirects=False,
        ) as client,
    ):
        output = workflow.invoke(
            {"question": question}, context=Tools(client, thread, version)
        )
        return output["result"]


@router.post(PATH, include_in_schema=False)
async def query(
    thread: UUID, version: int, request: Request, response: Response
) -> Result:
    text, grant = await authorized_question(version, request, response)
    return await run(thread, version, text, grant)


def sensitive(text: str) -> bool:
    return bool(
        re.search(
            r"(?:\d[\s-]*){11}|[\w.+-]+@[\w.-]+\.\w+|身份证|银行卡号|病历号", text
        )
    )


async def authorized_question(version: int, request: Request, response: Response):
    secret = config().password.get_secret_value().encode()
    supplied = request.headers.get("X-QA-Key", "").encode()
    grant = request.headers.get("X-QA-Grant", "")
    if (
        len(secret) < 32
        or not secrets.compare_digest(secret, supplied)
        or not re.fullmatch("[0-9a-f]{64}", grant)
        or "authorization" in request.headers
    ):
        raise HTTPException(403)
    body = await request.body()
    if len(body) > 8192:
        raise HTTPException(413)
    try:
        text = unicodedata.normalize(
            "NFKC", Question.model_validate_json(body).question
        ).strip()
    except ValidationError:
        raise HTTPException(400, "invalid question") from None
    if not 0 < version <= 2147483647 or not text or len(text) > 500 or "\x00" in text:
        raise HTTPException(400, "invalid question")
    if sensitive(text):
        raise HTTPException(422, "redaction required")
    response.headers["Cache-Control"] = "no-store"
    return text, grant


async def run(thread, version, text, grant):
    try:
        return await run_in_threadpool(invoke, thread, version, text, grant)
    except ToolError as exc:
        raise HTTPException(exc.status, "QA tool rejected request") from None
    except Exception:  # noqa: BLE001 - never return raw graph or third-party errors
        # SDK diagnostics and validation exceptions can contain credentials and source text.
        raise HTTPException(503, "retrieval unavailable") from None
