"""Build the lexical index and confirm both projections against Java's chunk manifest."""

import logging
from contextlib import closing
from uuid import UUID

import requests
from insurepulse_search.probes import open_search
from insurepulse_search.settings import SearchSettings
from opensearchpy.exceptions import OpenSearchException
from pymilvus.exceptions import MilvusException

from .embedding import MODEL
from .ingest import IngestClient
from .vectors import COLLECTION, FIELDS, NUMBERS, connect, metadata

INDEX = "insurepulse_documents_smartcn_v1"
KEYS = (*FIELDS, "classification", "model", "chunk_id")
MAPPING = {
    "dynamic": "strict",
    "properties": {
        **{key: {"type": "keyword"} for key in KEYS},
        **{key: {"type": "integer"} for key in NUMBERS},
        "body": {"type": "text", "analyzer": "smartcn", "similarity": "BM25"},
    },
}
logger = logging.getLogger("insurepulse.search")


def prepare(client, index=INDEX, mapping=MAPPING):
    if not client.indices.exists(index=index):
        client.indices.create(
            index=index,
            body={
                "settings": {"number_of_shards": 1, "number_of_replicas": 0},
                "mappings": mapping,
            },
        )
    actual = client.indices.get_mapping(index=index)[index]["mappings"]
    if actual != mapping:
        raise ValueError("Unexpected lexical schema")


def scope(job):
    tenant, doc = str(UUID(job["tenant"])), str(UUID(job["document"]))
    version = int(job["version"])
    if version < 1:
        raise ValueError("Invalid version")
    expr = f'tenant == "{tenant}" and document == "{doc}" and version == {version}'
    query = {
        "bool": {
            "filter": [
                {"term": {"tenant": tenant}},
                {"term": {"document": doc}},
                {"term": {"version": version}},
            ]
        }
    }
    return expr, query


def vector_count(db, expr):
    return db.query(
        COLLECTION,
        filter=expr,
        output_fields=["count(*)"],
        consistency_level="Strong",
        timeout=20,
    )[0]["count(*)"]


def lexical_count(client, query):
    result = client.count(index=INDEX, body={"query": query})
    if result["_shards"]["failed"]:
        raise RuntimeError("Partial lexical count")
    return result["count"]


def synchronize(client, db, job):
    expr, query = scope(job)
    if job["purge"]:
        result = client.delete_by_query(
            index=INDEX, body={"query": query}, refresh=True
        )
        if result["failures"] or result["timed_out"] or lexical_count(client, query):
            raise RuntimeError("Incomplete lexical cleanup")
        if db.has_collection(COLLECTION):
            db.delete(COLLECTION, filter=expr, timeout=30)
            if vector_count(db, expr):
                raise RuntimeError("Incomplete vector cleanup")
        return []

    meta = metadata(job)
    chunks = job["chunks"]
    if not chunks or vector_count(db, expr) != len(chunks):
        raise RuntimeError("Unexpected vector count")
    ids = []
    for start in range(0, len(chunks), 128):
        expected = {}
        for n, chunk in enumerate(chunks[start : start + 128], start + 1):
            key = f"{meta['tenant']}:{meta['document']}:{meta['version']}:{n}"
            if chunk["id"] != key or chunk["ordinal"] != n:
                raise ValueError("Invalid chunk sequence")
            expected[key] = dict(
                meta, chunk_id=key, **{k: chunk[k] for k in NUMBERS if k != "version"}
            )
        rows = db.get(
            COLLECTION,
            ids=list(expected),
            output_fields=[*KEYS, *NUMBERS],
            consistency_level="Strong",
            timeout=20,
        )
        if {row["chunk_id"]: dict(row) for row in rows} != expected:
            raise RuntimeError("Vector locator mismatch")
        operations = []
        for (key, row), chunk in zip(
            expected.items(), chunks[start : start + 128], strict=True
        ):
            row["body"] = chunk["body"]
            operations.extend([{"index": {"_id": key}}, row])
        result = client.bulk(index=INDEX, body=operations, refresh=True)
        if result["errors"] or len(result["items"]) != len(expected):
            raise RuntimeError("Partial lexical write")
        docs = client.mget(index=INDEX, body={"ids": list(expected)})["docs"]
        if {doc["_id"]: doc["_source"] for doc in docs if doc.get("found")} != expected:
            raise RuntimeError("Lexical readback mismatch")
        ids.extend(expected)
    if lexical_count(client, query) != len(ids):
        raise RuntimeError("Unexpected lexical count")
    return ids


def candidates(client, text, tenant, base, versions: dict[str, int], limit=10):
    """Only locators leave the index. Re-authorize every hit through Java."""
    if not versions or not text.strip():
        return []
    allowed = [
        {
            "bool": {
                "filter": [
                    {"term": {"document": str(UUID(doc))}},
                    {"term": {"version": int(version)}},
                ]
            }
        }
        for doc, version in versions.items()
    ]
    result = client.search(
        index=INDEX,
        body={
            "size": limit,
            "_source": ["document", "version", "ordinal", "page", "first", "last"],
            "query": {
                "bool": {
                    "must": [{"match": {"body": text}}],
                    "filter": [
                        {"term": {"tenant": str(UUID(tenant))}},
                        {"term": {"base": str(UUID(base))}},
                        {"term": {"model": MODEL}},
                        {"bool": {"should": allowed, "minimum_should_match": 1}},
                    ],
                }
            },
        },
    )
    if result["timed_out"] or result["_shards"]["failed"]:
        raise RuntimeError("Incomplete lexical search")
    return result["hits"]["hits"]


ERRORS = (
    OpenSearchException,
    MilvusException,
    RuntimeError,
    ValueError,
    KeyError,
    OSError,
    TypeError,
)


def process_one(api, client, db):
    root = api.url + "/search"
    response = api.session.post(root + "/claim", allow_redirects=False, timeout=(3, 30))
    if response.status_code == 204:
        return False
    if response.status_code != 200:
        raise RuntimeError("Search claim failed")
    job = response.json()
    url = root + "/" + str(UUID(job["lease"]))
    try:
        prepare(client)
        ids = synchronize(client, db, job)
    except ERRORS:
        api.session.post(url + "/retry", allow_redirects=False, timeout=(3, 15))
        raise
    result = api.session.post(
        url + "/result", json={"ids": ids}, allow_redirects=False, timeout=(3, 60)
    )
    if result.status_code == 409:
        logger.warning("Discarded expired or superseded result")
    elif result.status_code != 204:
        raise RuntimeError("Search confirmation failed")
    else:
        logger.info("Confirmed both indexes chunks=%d purge=%s", len(ids), job["purge"])
    return True


def run_search(stop, once):
    api = IngestClient.load()
    settings = SearchSettings.load()
    with (
        closing(open_search(settings, timeout=60)) as client,
        closing(connect(settings)) as db,
    ):
        while not stop.is_set():
            try:
                worked = process_one(api, client, db)
            except (*ERRORS, requests.RequestException) as exc:
                logger.error("Search indexing failed (%s)", type(exc).__name__)
                if once:
                    raise SystemExit(1) from None
                stop.wait(10)
                continue
            if once:
                logger.info("claimed=%s", worked)
                return
            if not worked:
                stop.wait(3)
