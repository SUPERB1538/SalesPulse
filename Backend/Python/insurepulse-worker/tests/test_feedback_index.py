import json
from pathlib import Path
from unittest.mock import Mock

import numpy as np
import pytest
from insurepulse_worker import feedback as fb
from insurepulse_worker.embedding import DIM


@pytest.fixture
def case():
    path = Path(__file__).resolve().parents[3] / "contracts/feedback-index.json"
    fixture = json.loads(path.read_text(encoding="utf-8"))
    job = fixture["job"]
    key = fixture["result"]["key"]
    api, client, db, encoder = Mock(), Mock(), Mock(), Mock()
    api.url = "http://127.0.0.1/internal/v1/ingest"
    claim = Mock(status_code=200)
    claim.json.return_value = job
    api.session.post.side_effect = [claim, Mock(status_code=204)]
    encoder.encode.return_value = np.ones((1, DIM))
    meta = {name: job[name] for name in (*fb.FIELDS, "revision")}
    meta["message_id"] = key
    db.upsert.return_value = {"upsert_count": 1}
    db.get.return_value = [meta]
    client.index.return_value = {"_shards": {"failed": 0}}
    client.get.return_value = {"_source": dict(meta, body="确认后的保费说明\n电话回访")}
    return api, client, db, encoder, fixture


def test_shared_contract_and_only_confirmed_fields(case):
    api, client, db, encoder, fixture = case
    fixture["job"].update(
        rawMessage="私有原文", suggestion="未确认的内容", customerRef="不进入索引"
    )
    assert fb.process_one(api, client, db, encoder)
    claim, result = api.session.post.call_args_list
    assert claim.args == (api.url + "/feedback/claim",)
    assert result.args == (
        api.url + "/feedback/" + fixture["job"]["lease"] + "/result",
    )
    assert result.kwargs["json"] == fixture["result"]
    assert not claim.kwargs["allow_redirects"] and not result.kwargs["allow_redirects"]
    assert encoder.encode.call_args.args[0] == ["确认后的保费说明\n电话回访"]
    row = db.upsert.call_args.args[1][0]
    assert set(row) == {*fb.FIELDS, "message_id", "revision", "dense"}
    body = client.index.call_args.kwargs["body"]
    assert body == client.get.return_value["_source"]
    assert body["message_id"] == row["message_id"] == fixture["result"]["key"]


@pytest.mark.parametrize("fault", ["vector", "locator", "text", "shards", "readback"])
def test_partial_write_retries_without_acknowledgement(case, fault):
    api, client, db, encoder, fixture = case
    if fault == "vector":
        db.upsert.return_value["upsert_count"] = 0
    elif fault == "locator":
        db.get.return_value[0]["revision"] = 2
    elif fault == "text":
        client.index.side_effect = RuntimeError("unavailable")
    elif fault == "shards":
        client.index.return_value["_shards"]["failed"] = 1
    else:
        client.get.return_value["_source"]["body"] = "旧版"
    with pytest.raises(RuntimeError):
        fb.process_one(api, client, db, encoder)
    assert api.session.post.call_count == 2
    assert api.session.post.call_args.args == (
        api.url + "/feedback/" + fixture["job"]["lease"] + "/retry",
    )
    if fault in ("vector", "locator"):
        client.index.assert_not_called()


def test_cleanup_uses_the_exact_key_and_requires_both_deletions(case):
    api, client, db, encoder, fixture = case
    fixture["job"]["purge"] = True
    client.exists.return_value = False
    with pytest.raises(RuntimeError):
        fb.process_one(api, client, db, encoder)
    assert api.session.post.call_args.args[0].endswith("/retry")
    encoder.encode.assert_not_called()
    db.get.return_value = []
    key = fb.synchronize(client, db, encoder, fixture["job"])
    assert client.delete.call_args.kwargs["id"] == key
    assert db.delete.call_args.kwargs["ids"] == [key]


@pytest.mark.parametrize(
    "change",
    [{"model": "other"}, {"revision": 0}, {"summary": " "}, {"purge": "false"}],
)
def test_invalid_payload_never_written(case, change):
    _, client, db, encoder, fixture = case
    with pytest.raises(ValueError):
        fb.synchronize(client, db, encoder, dict(fixture["job"], **change))
    assert not db.mock_calls and not client.mock_calls


def test_empty_scope_and_invalid_ids_never_query_indexes(case):
    _, client, db, _, fixture = case
    tenant = fixture["job"]["tenant"]
    assert not fb.lexical_candidates(client, "保险", tenant, {})
    assert not fb.vector_candidates(db, None, tenant, {})
    with pytest.raises(ValueError):
        fb.vector_candidates(db, None, tenant, {"unknown": 1})
    assert not db.mock_calls and not client.mock_calls
