import asyncio
from unittest.mock import Mock

import httpx
import pytest
from insurepulse_search.probes import SearchStatus

from insurepulse_ai import main


def get(path):
    async def request():
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=main.app), base_url="http://test"
        ) as client:
            return await client.get(path)

    return asyncio.run(request())


def test_liveness_needs_no_search_clients(monkeypatch):
    probe = Mock(side_effect=AssertionError("unexpected dependency check"))
    monkeypatch.setattr(main, "check_search", probe)
    response = get("/health/liveness")
    assert response.status_code == 200
    assert response.json() == {"status": "UP"}
    probe.assert_not_called()


@pytest.mark.parametrize(
    "milvus, opensearch", [(True, True), (True, False), (False, True), (False, False)]
)
def test_readiness_tracks_both_services(monkeypatch, milvus, opensearch):
    monkeypatch.setitem(
        main.app.dependency_overrides, main.get_settings, lambda: object()
    )
    monkeypatch.setattr(
        main, "check_search", lambda _: SearchStatus(milvus, opensearch)
    )
    response = get("/health/readiness")
    ready = milvus and opensearch
    assert response.status_code == (200 if ready else 503)
    assert response.json() == {
        "status": "UP" if ready else "DOWN",
        "milvus": milvus,
        "opensearch": opensearch,
    }


def test_readiness_failure_is_documented():
    doc = get("/openapi.json").json()
    assert "503" in doc["paths"]["/health/readiness"]["get"]["responses"]
