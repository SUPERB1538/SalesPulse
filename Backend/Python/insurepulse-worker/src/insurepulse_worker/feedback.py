"""Index confirmed sales feedback separately from knowledge documents."""

import json
import logging
from contextlib import closing
from uuid import UUID

import requests
from insurepulse_search.probes import open_search
from insurepulse_search.settings import SearchSettings

from . import search, vectors
from .embedding import MODEL, REVISION, DenseEncoder
from .ingest import IngestClient

COLLECTION = f"insurepulse_feedback_m3_{REVISION[:12]}_v1"
INDEX = "insurepulse_feedback_smartcn_v1"
LABELS = ("product", "stage", "intent", "objection")
FIELDS = ("tenant", "feedback", "model", *LABELS)
MAPPING = {
    "dynamic": "strict",
    "properties": {
        **{field: {"type": "keyword"} for field in (*FIELDS, "message_id")},
        "revision": {"type": "integer"},
        "body": {"type": "text", "analyzer": "smartcn", "similarity": "BM25"},
    },
}
logger = logging.getLogger("insurepulse.feedback")


def prepare(client, db):
    vectors.prepare_collection(db, COLLECTION, "message_id", FIELDS, ("revision",))
    search.prepare(client, INDEX, MAPPING)


def message_id(tenant, feedback, revision):
    if type(revision) is not int or not 1 <= revision <= 2147483647:
        raise ValueError("Invalid feedback revision")
    return f"{UUID(tenant)}:{UUID(feedback)}:{revision}"


def vector_rows(db, key):
    return db.get(
        COLLECTION,
        ids=[key],
        output_fields=["message_id", *FIELDS, "revision"],
        consistency_level="Strong",
        timeout=20,
    )


def synchronize(client, db, encoder, job):
    if job["model"] != MODEL or type(job["purge"]) is not bool:
        raise ValueError("Unexpected feedback job")
    key = message_id(job["tenant"], job["feedback"], job["revision"])
    if job["purge"]:
        # Exact primary key only. A late cleanup must never touch a newer revision.
        client.delete(index=INDEX, id=key, refresh=True, ignore=[404])
        db.delete(COLLECTION, ids=[key], timeout=30)
        if client.exists(index=INDEX, id=key) or vector_rows(db, key):
            raise RuntimeError("Incomplete feedback cleanup")
        return key

    summary = job["summary"]
    action = job.get("nextAction") or ""
    if not summary.strip() or len(summary) > 2000 or len(action) > 500:
        raise ValueError("Invalid confirmed text")
    body = "\n".join(filter(None, (summary, action)))
    meta = {
        "message_id": key,
        "tenant": str(UUID(job["tenant"])),
        "feedback": str(UUID(job["feedback"])),
        "revision": job["revision"],
        "model": MODEL,
        **{name: job.get(name) or "" for name in LABELS},
    }
    vector = encoder.encode([body], max_length=4096)[0]
    result = db.upsert(COLLECTION, [dict(meta, dense=vector.tolist())], timeout=60)
    if result["upsert_count"] != 1:
        raise RuntimeError("Incomplete feedback vector write")
    if [dict(row) for row in vector_rows(db, key)] != [meta]:
        raise RuntimeError("Feedback vector readback mismatch")
    document = dict(meta, body=body)
    written = client.index(index=INDEX, id=key, body=document, refresh=True)
    if (
        written["_shards"]["failed"]
        or client.get(index=INDEX, id=key)["_source"] != document
    ):
        raise RuntimeError("Feedback text readback mismatch")
    return key


def authorized_keys(tenant, revisions):
    # Only use an authorization snapshot from PostgreSQL, never model-supplied IDs.
    return [message_id(tenant, feedback, rev) for feedback, rev in revisions.items()]


def vector_candidates(db, vector, tenant, revisions, limit=10):
    keys = authorized_keys(tenant, revisions)
    if not keys:
        return []
    return db.search(
        COLLECTION,
        [vector.tolist()],
        anns_field="dense",
        filter=f'model == "{MODEL}" and message_id in {json.dumps(keys)}',
        limit=limit,
        search_params={"metric_type": "COSINE", "params": {"ef": max(64, limit)}},
        output_fields=["feedback", "revision"],
        consistency_level="Strong",
        timeout=20,
    )[0]


def lexical_candidates(client, text, tenant, revisions, limit=10):
    keys = authorized_keys(tenant, revisions)
    if not keys or not text.strip():
        return []
    result = client.search(
        index=INDEX,
        body={
            "size": limit,
            "_source": ["feedback", "revision"],
            "query": {
                "bool": {
                    "must": [{"match": {"body": text}}],
                    "filter": [{"term": {"model": MODEL}}, {"ids": {"values": keys}}],
                }
            },
        },
    )
    if result["timed_out"] or result["_shards"]["failed"]:
        raise RuntimeError("Incomplete feedback search")
    return result["hits"]["hits"]


def process_one(api, client, db, encoder):
    root = api.url + "/feedback"
    response = api.session.post(root + "/claim", allow_redirects=False, timeout=(3, 30))
    if response.status_code == 204:
        return False
    if response.status_code != 200:
        raise RuntimeError("Feedback claim failed")
    job = response.json()
    url = root + "/" + str(UUID(job["lease"]))
    try:
        key = synchronize(client, db, encoder, job)
    except search.ERRORS:
        api.session.post(url + "/retry", allow_redirects=False, timeout=(3, 15))
        raise
    response = api.session.post(
        url + "/result",
        json={"key": key, "model": MODEL, "purge": job["purge"]},
        allow_redirects=False,
        timeout=(3, 30),
    )
    if response.status_code == 409:
        logger.warning("Discarded stale feedback result")
    elif response.status_code != 204:
        raise RuntimeError("Feedback confirmation failed")
    return True


def run_feedback(stop, once):
    api = IngestClient.load()
    settings = SearchSettings.load()
    encoder = DenseEncoder()
    logger.info("model=%s device=%s", MODEL, encoder.device)
    with (
        closing(open_search(settings, timeout=60)) as client,
        closing(vectors.connect(settings)) as db,
    ):
        prepared = False
        while not stop.is_set():
            try:
                if not prepared:
                    prepare(client, db)
                    prepared = True
                worked = process_one(api, client, db, encoder)
            except (*search.ERRORS, requests.RequestException) as exc:
                logger.error("Feedback indexing failed (%s)", type(exc).__name__)
                if once:
                    raise SystemExit(1) from None
                prepared = False
                stop.wait(10)
                continue
            if once:
                logger.info("claimed=%s", worked)
                return
            if not worked:
                stop.wait(3)
