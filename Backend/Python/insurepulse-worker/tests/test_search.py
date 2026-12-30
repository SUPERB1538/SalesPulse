from unittest.mock import Mock
from uuid import uuid4

import pytest
from insurepulse_worker import search
from insurepulse_worker.embedding import MODEL
from insurepulse_worker.vectors import FIELDS


@pytest.fixture
def case():
    client, db = Mock(), Mock()
    meta = {field: str(uuid4()) for field in FIELDS}
    meta.update(model=MODEL, classification="INTERNAL", version=3)
    key = f"{meta['tenant']}:{meta['document']}:3:1"
    locator = {"ordinal": 1, "page": 2, "first": 3, "last": 3, "start": 0, "end": 4}
    chunk = dict(locator, id=key, body="保险责任")
    job = dict(meta, purge=False, chunks=[chunk], lease=str(uuid4()))
    row = dict(meta, **locator, chunk_id=key)
    client.indices.get_mapping.return_value = {
        search.INDEX: {"mappings": search.MAPPING}
    }
    db.query.return_value = [{"count(*)": 1}]
    db.get.return_value = [row]
    client.bulk.return_value = {"errors": False, "items": [{}]}
    client.mget.return_value = {
        "docs": [{"found": True, "_id": key, "_source": dict(row, body=chunk["body"])}]
    }
    client.count.return_value = {"count": 1, "_shards": {"failed": 0}}
    return client, db, job


def test_exact_manifest_and_replay(case):
    client, db, job = case
    key = job["chunks"][0]["id"]
    for _ in range(2):
        assert search.synchronize(client, db, job) == [key]
    assert client.bulk.call_args.kwargs["body"][0]["index"]["_id"] == key
    assert (
        client.bulk.call_args.kwargs["body"][1]
        == client.mget.return_value["docs"][0]["_source"]
    )
    assert search.MAPPING["properties"]["body"] == {
        "type": "text",
        "analyzer": "smartcn",
        "similarity": "BM25",
    }


@pytest.mark.parametrize(
    "error",
    [
        "count",
        "wrong_page",
        "wrong_owner",
        "bad_id",
        "partial",
        "wrong_body",
        "stale",
        "shard",
    ],
)
def test_any_drift_retries_without_success_report(case, error):
    client, db, job = case
    if error == "count":
        db.query.return_value = [{"count(*)": 2}]
    if error == "wrong_page":
        db.get.return_value[0]["page"] = 4
    if error == "wrong_owner":
        db.get.return_value[0]["owner"] = str(uuid4())
    if error == "bad_id":
        job["chunks"][0]["id"] = "foreign"
    if error == "partial":
        client.bulk.return_value["errors"] = True
    if error == "wrong_body":
        client.mget.return_value["docs"][0]["_source"]["body"] = "changed"
    if error == "stale":
        client.count.return_value["count"] = 2
    if error == "shard":
        client.count.return_value["_shards"]["failed"] = 1
    api = Mock(url="http://127.0.0.1:8080/internal/v1/ingest")
    api.session.post.return_value.status_code = 200
    api.session.post.return_value.json.return_value = job
    with pytest.raises((RuntimeError, ValueError)):
        search.process_one(api, client, db)
    assert [
        call.args[0].split("/")[-1] for call in api.session.post.call_args_list
    ] == ["claim", "retry"]


def test_cleanup_scoped_to_one_version_and_only_confirmed_when_both_empty(case):
    client, db, job = case
    job.update(purge=True, chunks=[])
    client.delete_by_query.return_value = {"timed_out": False, "failures": []}
    with pytest.raises(RuntimeError, match="lexical cleanup"):
        search.synchronize(client, db, job)
    db.delete.assert_not_called()
    client.count.return_value["count"] = 0
    with pytest.raises(RuntimeError, match="vector cleanup"):
        search.synchronize(client, db, job)
    db.query.return_value = [{"count(*)": 0}]
    assert search.synchronize(client, db, job) == []
    expr, query = search.scope(job)
    assert job["tenant"] in expr and job["document"] in expr and "version == 3" in expr
    assert db.delete.call_args.kwargs["filter"] == expr
    assert client.delete_by_query.call_args.kwargs["body"] == {"query": query}
    assert query["bool"]["filter"] == [
        {"term": {k: job[k]}} for k in ("tenant", "document", "version")
    ]


def test_no_scope_no_search_and_no_text_in_candidates(case):
    client, _, job = case
    tenant, base, doc = job["tenant"], job["base"], job["document"]
    assert not search.candidates(client, "责任", tenant, base, {})
    client.search.assert_not_called()
    client.search.return_value = {
        "hits": {"hits": []},
        "timed_out": False,
        "_shards": {"failed": 0},
    }
    search.candidates(client, "责任", tenant, base, {doc: 3})
    body = client.search.call_args.kwargs["body"]
    assert "body" not in body["_source"]
    filters = body["query"]["bool"]["filter"]
    assert filters[:3] == [
        {"term": {key: job[key]}} for key in ("tenant", "base", "model")
    ]
    assert filters[3]["bool"]["minimum_should_match"] == 1
    assert filters[3]["bool"]["should"][0]["bool"]["filter"] == [
        {"term": {"document": doc}},
        {"term": {"version": 3}},
    ]
