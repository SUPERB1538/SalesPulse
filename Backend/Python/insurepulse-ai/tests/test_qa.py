import asyncio
import json
from copy import deepcopy
from pathlib import Path
from unittest.mock import Mock
from uuid import uuid4

import httpx
import pytest
from pydantic import SecretStr

from insurepulse_ai import qa, qa_search
from insurepulse_ai.main import app
from insurepulse_ai.qa_tools import Scope, ToolError, Tools

DATA = json.loads(
    (Path(__file__).resolve().parents[3] / "contracts/qa-tools.json").read_text("utf-8")
)
THREAD = uuid4()
PATH = qa.PATH.format(thread=THREAD, version=2)
SECRET = uuid4().hex
GRANT = uuid4().hex + uuid4().hex
HEADERS = {"X-QA-Key": SECRET, "X-QA-Grant": GRANT}
DOC = DATA["passage"]["chunkId"]
MSG = f"{DATA['scope']['tenantId']}:{DATA['feedback']['id']}:2"


def post(text, headers=HEADERS, **extra):
    async def send():
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app), base_url="http://test"
        ) as client:
            return await client.post(
                PATH, headers=headers, json={"question": text, **extra}
            )

    return asyncio.run(send())


@pytest.fixture
def services(monkeypatch):
    cfg = qa.Config(api_port=8080, password=SecretStr(SECRET))
    monkeypatch.setattr(qa, "config", lambda: cfg)
    data = deepcopy(DATA)
    calls = []

    def java(request):
        assert request.headers["X-QA-Key"] == SECRET
        assert request.headers["X-QA-Grant"] == GRANT
        assert "authorization" not in request.headers
        assert request.url.host == "127.0.0.1"
        assert request.url.path.startswith(PATH.removesuffix("/retrieve") + "/")
        path = request.url.path
        calls.append(path)
        if "/feedback/" in path:
            assert path.endswith(f"/feedback/{DATA['feedback']['id']}/revisions/2")
            key = "feedback"
        elif "/documents/" in path:
            assert path.endswith(
                f"/documents/{DATA['passage']['documentId']}/versions/1/chunks/2"
            )
            key = "passage"
        else:
            key = path.split("/")[-1]
        result = data[key]
        if isinstance(result, int):
            return httpx.Response(result, text="private upstream error")
        return httpx.Response(200, json=result)

    original = httpx.Client
    monkeypatch.setattr(
        httpx,
        "Client",
        lambda **kwargs: original(**kwargs, transport=httpx.MockTransport(java)),
    )
    # Never load a model or contact either engine from a unit test.
    monkeypatch.setattr(qa_search.SearchSettings, "load", lambda: object())
    encoder = Mock()
    encoder.encode.return_value = [[1.0]]
    monkeypatch.setattr(qa_search, "_encoder", lambda: encoder)
    monkeypatch.setattr(qa_search, "open_search", lambda *args, **kwargs: Mock())
    monkeypatch.setattr(qa_search.candidates, "connect", lambda _: Mock())
    for name, key, field in (
        ("document", DOC, "chunk_id"),
        ("feedback", MSG, "message_id"),
    ):
        monkeypatch.setattr(
            qa_search.candidates,
            name + "_vectors",
            Mock(
                return_value=[
                    {field: key, "distance": 0.8},
                    {field: "foreign", "distance": 1.0},
                ]
            ),
        )
        monkeypatch.setattr(
            qa_search.candidates,
            name + "_terms",
            Mock(
                return_value=[
                    {
                        "_id": key,
                        "_score": 12,
                        "_source": {"body": "untrusted index body"},
                    }
                ]
            ),
        )
    return data, calls, encoder


@pytest.mark.parametrize(
    ("question", "intent"),
    [
        ("最新跟进记录", "latest"),
        ("团队最近的反馈有哪些？", "latest"),
        ("最近客户关注哪些异议？", "feedback"),
        ("最近境外旅行保险的反馈", "feedback"),
        ("请列出最新客户反馈", "latest"),
        ("保险合同的等待期是多少？", "documents"),
        ("对照条款看看客户的反馈", "mixed"),
        ("这周有多少条跟进？", "unsupported"),
    ],
)
def test_routes(question, intent):
    assert qa.classify(question) == intent


def test_rrf_is_deterministic_and_counts_each_lane_once():
    rows = qa_search.fuse({"vector": ["c", "c", "a"], "terms": ["b", "a"]})
    assert [r[0] for r in rows] == ["a", "b", "c"]
    assert rows[0][1] == pytest.approx(2 / 62)
    assert rows[2][1] == pytest.approx(1 / 61)
    assert rows[0][2] == {"vector": 2, "terms": 2}


def test_fastapi_accepts_only_a_question_and_internal_headers(services):
    _, calls, _ = services
    for headers in (
        {},
        {"X-QA-Key": SECRET},
        {**HEADERS, "Authorization": "Bearer test"},
        {**HEADERS, "X-QA-Key": "incorrect"},
    ):
        assert post("反馈", headers).status_code == 403
    for body in (
        {"tenantId": "forged"},
        {"scopeCode": "A1"},
        {"feedback": [MSG]},
        {"intent": "latest"},
    ):
        response = post("private question", **body)
        assert response.status_code == 400
        assert "private question" not in response.text
    assert post(" ").status_code == 400
    assert post("保" * 501).status_code == 400
    assert post("13800001111").status_code == 422
    assert post("x" * 9000).status_code == 413
    assert not calls


def test_latest_uses_sql_alone(services):
    _, calls, encoder = services
    response = post("我的最新跟进")
    assert response.status_code == 200
    assert response.headers["cache-control"] == "no-store"
    assert (
        response.json()["evidence"][0]["source"]["summary"]
        == DATA["feedback"]["summary"]
    )
    assert len(calls) == 1 and calls[0].endswith("/latest")
    encoder.encode.assert_not_called()


def test_two_sources_four_lanes_and_verified_body_only(services):
    _, calls, encoder = services
    result = post("结合文件和团队反馈")
    assert result.status_code == 200
    assert "untrusted index body" not in result.text
    assert "foreign" not in result.text
    rows = {row["kind"]: row for row in result.json()["evidence"]}
    assert set(rows) == {"document", "feedback"}
    assert rows["document"]["source"]["body"] == DATA["passage"]["body"]
    assert rows["document"]["ranks"] == {"documents.dense": 1, "documents.bm25": 1}
    assert rows["feedback"]["ranks"] == {"feedback.dense": 1, "feedback.bm25": 1}
    assert rows["document"]["rrf"] == pytest.approx(2 / 61)
    encoder.encode.assert_called_once()
    assert len(calls) == 3
    for fn in (
        qa_search.candidates.document_vectors,
        qa_search.candidates.document_terms,
    ):
        assert fn.call_args.args[2:5] == (
            DATA["scope"]["tenantId"],
            DATA["scope"]["baseId"],
            {DATA["passage"]["documentId"]: 1},
        )
    for fn in (
        qa_search.candidates.feedback_vectors,
        qa_search.candidates.feedback_terms,
    ):
        assert fn.call_args.args[2:4] == (
            DATA["scope"]["tenantId"],
            {DATA["feedback"]["id"]: 2},
        )


def test_empty_scope_and_unsupported_requests_never_search(services):
    data, _, encoder = services
    data["scope"].update(documents=[], feedback=[])
    assert post("条款").json()["status"] == "no_evidence"
    assert post("今日统计").json()["status"] == "unsupported"
    encoder.encode.assert_not_called()


@pytest.mark.parametrize("status", [401, 403, 404, 409, 503])
def test_scope_rejection_stops_before_search(services, status):
    data, _, encoder = services
    data["scope"] = status
    response = post("反馈")
    assert response.status_code == status
    assert "private" not in response.text
    encoder.encode.assert_not_called()


def test_stale_hit_is_removed_and_revocation_aborts_entire_response(services):
    data, _, _ = services
    data["feedback"] = 404
    assert post("客户反馈").json()["status"] == "no_evidence"
    assert post("反馈和条款").json()["evidence"][0]["kind"] == "document"
    data["feedback"] = 409
    response = post("反馈和条款")
    assert response.status_code == 409
    assert DATA["passage"]["body"] not in response.text


def test_wrong_locator_or_unexpected_raw_text_fails_closed(services):
    data, _, _ = services
    data["passage"]["ordinal"] = 999
    assert post("等待期").status_code == 503
    data["feedback"]["revision"] = 1
    assert post("反馈").status_code == 503
    data["feedback"].update(revision=2, rawMessage="private")
    response = post("反馈")
    assert response.status_code == 503
    assert "private" not in response.text


def test_index_error_cannot_return_partial_results_or_exception_text(services):
    qa_search.candidates.feedback_terms.side_effect = RuntimeError("private")
    response = post("反馈")
    assert response.status_code == 503
    assert "private" not in response.text


def test_cursor_does_not_reintroduce_completed_groups(services):
    scope = DATA["scope"]
    cursor = scope["feedback"][0]["id"]
    more = {"id": str(uuid4()), "version": 1}
    client = Mock()
    client.get.side_effect = [
        httpx.Response(200, json=dict(scope, nextFeedback=cursor)),
        httpx.Response(200, json=dict(scope, feedback=[more])),
    ]
    merged = Tools(client, THREAD, 1).scope()
    assert client.get.call_args.kwargs["params"] == {"afterFeedback": cursor}
    assert len(merged.feedback) == 2 and len(merged.documents) == 1
    client.get.side_effect = [
        httpx.Response(200, json=dict(scope, nextFeedback=cursor)),
        httpx.Response(200, json=dict(scope, baseId=str(uuid4()))),
    ]
    with pytest.raises(ToolError):
        Tools(client, THREAD, 1).scope()


def test_complete_pages_or_fail_closed():
    scope = DATA["scope"]
    rows = [{"id": str(uuid4()), "version": 1} for _ in range(51)]
    client = Mock()
    page = httpx.Response(
        200, json=dict(scope, feedback=rows[:50], nextFeedback=rows[49]["id"])
    )
    client.get.side_effect = [
        page,
        httpx.Response(200, json=dict(scope, feedback=rows[50:])),
    ]
    merged = Tools(client, THREAD, 1).scope()
    assert [str(ref.id) for ref in merged.feedback] == [row["id"] for row in rows]
    client.get.side_effect = [page] * 10
    with pytest.raises(ToolError) as error:
        Tools(client, THREAD, 1).scope()
    assert error.value.status == 503


def test_paginated_scores_are_ranked_globally_before_fusion(monkeypatch):
    scope = Scope.model_validate_json(json.dumps(DATA["scope"]))
    refs = [scope.feedback[0].model_copy(update={"id": uuid4()}) for _ in range(51)]
    first, last = [f"{scope.tenantId}:{r.id}:2" for r in (refs[0], refs[-1])]
    dense = Mock(
        side_effect=[
            [{"message_id": first, "distance": 0.2}],
            [{"message_id": last, "distance": 0.95}],
        ]
    )
    monkeypatch.setattr(qa_search.candidates, "feedback_vectors", dense)
    hits = qa_search._lane(None, scope, refs, None, document=False, dense=True)
    assert hits == [last, first]
    assert [len(c.args[3]) for c in dense.call_args_list] == [50, 1]
