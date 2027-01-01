"""Read-only retrieval on exact authorized versions. Index hits are locators only."""

import json
from uuid import UUID

from pymilvus import MilvusClient

from .embedding import MODEL, REVISION

DOCUMENTS = f"insurepulse_documents_m3_{REVISION[:12]}_v1"
DOCUMENT_INDEX = "insurepulse_documents_smartcn_v1"
FEEDBACK = f"insurepulse_feedback_m3_{REVISION[:12]}_v1"
FEEDBACK_INDEX = "insurepulse_feedback_smartcn_v1"


def connect(settings):
    return MilvusClient(
        uri=f"http://127.0.0.1:{settings.milvus_port}",
        user="root",
        password=settings.milvus_root_password.get_secret_value(),
        timeout=15,
    )


def document_vectors(db, vector, tenant, base, versions: dict[str, int], limit=10):
    # Only IDs and locators. The caller must recheck current version, publication
    # and document ACL in PostgreSQL before resolving any text.
    if not versions:
        return []
    allowed = " or ".join(
        f'(document == "{UUID(document)}" and version == {int(version)})'
        for document, version in versions.items()
    )
    scope = (
        f'tenant == "{UUID(tenant)}" and base == "{UUID(base)}" and model == "{MODEL}"'
    )
    return db.search(
        DOCUMENTS,
        [vector.tolist()],
        anns_field="dense",
        filter=f"{scope} and ({allowed})",
        limit=limit,
        search_params={"metric_type": "COSINE", "params": {"ef": max(64, limit)}},
        output_fields=["document", "version", "ordinal", "page", "first", "last"],
        consistency_level="Strong",
        timeout=20,
    )[0]


def document_terms(client, text, tenant, base, versions: dict[str, int], limit=10):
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
        index=DOCUMENT_INDEX,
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


def message_id(tenant, feedback, revision):
    if type(revision) is not int or not 1 <= revision <= 2147483647:
        raise ValueError("Invalid feedback revision")
    return f"{UUID(tenant)}:{UUID(feedback)}:{revision}"


def authorized_keys(tenant, revisions):
    # Only use an authorization snapshot from PostgreSQL, never model-supplied IDs.
    return [message_id(tenant, feedback, rev) for feedback, rev in revisions.items()]


def feedback_vectors(db, vector, tenant, revisions, limit=10):
    keys = authorized_keys(tenant, revisions)
    if not keys:
        return []
    return db.search(
        FEEDBACK,
        [vector.tolist()],
        anns_field="dense",
        filter=f'model == "{MODEL}" and message_id in {json.dumps(keys)}',
        limit=limit,
        search_params={"metric_type": "COSINE", "params": {"ef": max(64, limit)}},
        output_fields=["feedback", "revision"],
        consistency_level="Strong",
        timeout=20,
    )[0]


def feedback_terms(client, text, tenant, revisions, limit=10):
    keys = authorized_keys(tenant, revisions)
    if not keys or not text.strip():
        return []
    result = client.search(
        index=FEEDBACK_INDEX,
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
