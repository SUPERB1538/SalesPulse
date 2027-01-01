"""Milvus is a derived candidate index. It contains no raw document text."""

import logging
from contextlib import closing
from threading import Event
from uuid import UUID

import requests
from insurepulse_search.candidates import DOCUMENTS as COLLECTION
from insurepulse_search.candidates import connect
from insurepulse_search.candidates import document_vectors as candidates
from insurepulse_search.settings import SearchSettings
from pymilvus import DataType
from pymilvus.exceptions import MilvusException

from .chunks import chunk_parts, embedding_text
from .embedding import DIM, MODEL, DenseEncoder
from .ingest import IngestClient

__all__ = ["candidates", "connect"]
BATCH = 32
FIELDS = ("tenant", "base", "department", "owner", "document")
NUMBERS = ("version", "ordinal", "page", "first", "last", "start", "end")
logger = logging.getLogger("insurepulse.vectors")


def prepare(db):
    prepare_collection(
        db, COLLECTION, "chunk_id", (*FIELDS, "classification", "model"), NUMBERS
    )


def prepare_collection(db, collection, primary, strings, numbers):
    if not db.has_collection(collection):
        schema = db.create_schema(auto_id=False, enable_dynamic_field=False)
        schema.add_field(primary, DataType.VARCHAR, max_length=128, is_primary=True)
        for field in strings:
            schema.add_field(field, DataType.VARCHAR, max_length=96)
        for field in numbers:
            schema.add_field(field, DataType.INT32)
        schema.add_field("dense", DataType.FLOAT_VECTOR, dim=DIM)
        indexes = db.prepare_index_params()
        indexes.add_index(
            field_name="dense",
            index_name="dense_hnsw",
            index_type="HNSW",
            metric_type="COSINE",
            params={"M": 16, "efConstruction": 200},
        )
        db.create_collection(
            collection, schema=schema, index_params=indexes, consistency_level="Strong"
        )
    fields = {
        field["name"]: field for field in db.describe_collection(collection)["fields"]
    }
    index = db.describe_index(collection, "dense_hnsw")
    if (
        fields["dense"]["params"]["dim"] != DIM
        or not fields[primary]["is_primary"]
        or index["index_type"] != "HNSW"
        or index["metric_type"] != "COSINE"
    ):
        raise ValueError("Incompatible Milvus collection")
    db.load_collection(collection, timeout=60)


def metadata(job):
    if job["model"] != MODEL or job["classification"] != "INTERNAL":
        raise ValueError("Unexpected model or classification")
    identifiers = {field: str(UUID(job[field])) for field in FIELDS}
    return dict(
        identifiers,
        model=MODEL,
        version=int(job["version"]),
        classification=job["classification"],
    )


def index_document(db, encoder, job):
    meta = metadata(job)
    chunks = chunk_parts(job["parts"])
    for start in range(0, len(chunks), BATCH):
        batch = chunks[start : start + BATCH]
        vectors = encoder.encode([embedding_text(c, job["parts"]) for c in batch])
        rows = []
        for n, (chunk, vector) in enumerate(
            zip(batch, vectors, strict=True), start + 1
        ):
            key = f"{meta['tenant']}:{meta['document']}:{meta['version']}:{n}"
            rows.append(
                dict(
                    meta,
                    **chunk.span(),
                    chunk_id=key,
                    ordinal=n,
                    page=chunk.page or 0,
                    dense=vector.tolist(),
                )
            )
        result = db.upsert(COLLECTION, rows, timeout=60)
        if result["upsert_count"] != len(rows):
            raise RuntimeError("Incomplete vector write")
    return [c.span() for c in chunks]


def process_one(client, db, encoder):
    root = client.url + "/vectors"
    response = client.session.post(
        root + "/claim", allow_redirects=False, timeout=(3, 30)
    )
    if response.status_code == 204:
        return False
    if response.status_code != 200:
        raise RuntimeError(f"Vector claim failed ({response.status_code})")
    job = response.json()
    url = root + "/" + str(UUID(job["lease"]))
    try:
        spans = index_document(db, encoder, job)
    except (MilvusException, ValueError, RuntimeError, KeyError, OSError):
        client.session.post(url + "/retry", allow_redirects=False, timeout=(3, 15))
        raise
    report = client.session.post(
        url + "/result",
        json={"model": MODEL, "spans": spans},
        allow_redirects=False,
        timeout=(3, 60),
    )
    if report.status_code == 409:
        logger.warning("Discarded expired or superseded vector result")
    elif report.status_code != 204:
        raise RuntimeError(f"Vector report failed ({report.status_code})")
    else:
        logger.info("Stored %s vectors for version %s", len(spans), job["version"])
    return True


def run_vectors(stop: Event, once: bool):
    client = IngestClient.load()
    encoder = DenseEncoder()
    logger.info("model=%s device=%s", MODEL, encoder.device)
    with closing(connect(SearchSettings.load())) as db:
        prepare(db)
        while not stop.is_set():
            try:
                worked = process_one(client, db, encoder)
            except (
                requests.RequestException,
                MilvusException,
                RuntimeError,
                OSError,
                KeyError,
                ValueError,
            ) as exc:
                logger.error("Vector indexing failed (%s)", type(exc).__name__)
                if once:
                    raise SystemExit(1) from None
                stop.wait(10)
                continue
            if once:
                logger.info("claimed=%s", worked)
                return
            if not worked:
                stop.wait(3)
