import asyncio
import json
from pathlib import Path
from unittest.mock import AsyncMock
from uuid import uuid4

import httpx
import pytest

from insurepulse_ai import feedback
from insurepulse_ai.main import app

CONTRACT = json.loads(
    (
        Path(__file__).resolve().parents[3] / "contracts/feedback-suggestion.json"
    ).read_text("utf-8")
)
SECRET = uuid4().hex
NOTE = CONTRACT["note"]


@pytest.fixture(autouse=True)
def offline(monkeypatch):
    config = feedback.Settings(feedback_ai_password=SECRET)
    monkeypatch.setattr(feedback, "settings", lambda: config)
    # Never send a real network request from any test.
    monkeypatch.setattr(
        httpx.AsyncHTTPTransport,
        "handle_async_request",
        AsyncMock(side_effect=AssertionError("unexpected network")),
    )
    return config


def post(data, secret=SECRET):
    async def run():
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app), base_url="http://test"
        ) as client:
            return await client.post(
                feedback.PATH, json=data, headers={"X-Feedback-Key": secret}
            )

    return asyncio.run(run())


def test_java_contract():
    response = post(NOTE)
    assert response.status_code == 200
    assert response.headers["cache-control"] == "no-store"
    assert response.json() == CONTRACT["suggestion"]


def test_auth_before_validation():
    assert post({"rawMessage": "private"}, "").status_code == 403
    assert post(NOTE, "wrong").status_code == 403


@pytest.mark.parametrize(
    "changes",
    [
        {"rawMessage": " "},
        {"rawMessage": "a" * 4001},
        {"nextAction": "x" * 501},
        {"publish": True},
        {"ownerId": "another"},
        {"savedAt": "2027-01-01T01:00:00"},
    ],
)
def test_rejects_invalid_data_without_echo(changes):
    response = post({**NOTE, **changes})
    assert response.status_code == 400
    assert NOTE["rawMessage"] not in response.text


@pytest.mark.parametrize(
    "note",
    [
        "电话 １３８ ００００ １１１１",
        "银行卡号已核对",
        "a@example.invalid",
        "号码 1234-5678-9012-3456",
    ],
)
def test_blocks_sensitive_content_before_model(monkeypatch, offline, note):
    monkeypatch.setattr(
        feedback,
        "settings",
        lambda: offline.model_copy(update={"feedback_provider": "model"}),
    )
    response = post({**NOTE, "nextAction": note})
    assert response.status_code == 422
    assert note not in response.text


def test_multiple_times_are_not_resolved_to_one_deadline():
    result = post(
        {
            **NOTE,
            "nextAction": None,
            "rawMessage": "希望周五前提供正式说明，下周一再次回访。",
        }
    ).json()
    assert result["nextActionDueAt"] is None
    assert result["dueText"] == "周五前、下周一"
    assert "nextActionDueAt" in result["uncertainFields"]


@pytest.mark.parametrize(
    "when", ["周五", "明天", "2027-02-30 12:00", "今天 00:01", "明天 28:00"]
)
def test_ambiguous_impossible_or_past_due(when):
    result = post({**NOTE, "nextAction": when + "回访"}).json()
    assert result["nextActionDueAt"] is None
    assert "nextActionDueAt" in result["uncertainFields"]


def test_no_unsupported_facts_or_completed_actions():
    result = post(
        {
            **NOTE,
            "rawMessage": "还未成交，不担心价格，意向一般，购买意向较强，已完成回访。",
            "nextAction": None,
        }
    ).json()
    for field in [
        "customerStage",
        "objectionCode",
        "intentLevel",
        "suggestedNextAction",
        "nextActionDueAt",
    ]:
        assert result[field] is None
        assert field in result["uncertainFields"]


@pytest.fixture
def fake_model(monkeypatch):
    config = feedback.Settings(
        feedback_ai_password=SECRET,
        feedback_provider="model",
        llm_model="test-only",
        llm_base_url="http://127.0.0.1:1/v1",
    )
    monkeypatch.setattr(feedback, "settings", lambda: config)
    values = {
        name: CONTRACT["suggestion"][name] for name in feedback.Candidates.model_fields
    }
    http = AsyncMock()
    monkeypatch.setattr(httpx.AsyncHTTPTransport, "handle_async_request", http)
    return http, values


def completion(data):
    return httpx.Response(
        200, json={"choices": [{"message": {"content": json.dumps(data)}}]}
    )


def test_model_gets_minimal_input_and_cannot_replace_user_action(fake_model):
    http, values = fake_model
    http.return_value = completion({**values, "suggestedNextAction": "模型改写"})
    result = post(NOTE).json()
    assert result["provider"] == "model" and result["modelVersion"] == "test-only"
    assert result["suggestedNextAction"] == NOTE["nextAction"]
    assert "summary" in result["uncertainFields"]
    outbound = http.call_args.args[0]
    assert outbound.url.path == "/v1/chat/completions"
    assert "X-Feedback-Key" not in outbound.headers
    assert json.loads(json.loads(outbound.content)["messages"][1]["content"]) == {
        "rawMessage": NOTE["rawMessage"],
        "nextAction": NOTE["nextAction"],
    }


@pytest.mark.parametrize(
    "bad",
    [
        {"intentLevel": "E"},
        {"publish": True},
        {"summary": " "},
        {"suggestedNextAction": "凭空安排"},
    ],
)
def test_model_contract_is_enforced(fake_model, bad):
    http, values = fake_model
    http.return_value = completion({**values, **bad})
    result = post({**NOTE, "nextAction": None})
    assert result.status_code == 503
    assert NOTE["rawMessage"] not in result.text


def test_model_failure_is_safe(fake_model):
    http, _ = fake_model
    http.side_effect = httpx.ReadTimeout("private error")
    response = post(NOTE)
    assert response.status_code == 503
    assert "private error" not in response.text


def test_incomplete_model_config_never_falls_back_silently(offline, monkeypatch):
    monkeypatch.setattr(
        feedback,
        "settings",
        lambda: offline.model_copy(update={"feedback_provider": "model"}),
    )
    assert post(NOTE).status_code == 503
