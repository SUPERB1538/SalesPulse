"""Read-only recall check on the synthetic Day 2 corpus visible to the signed-in lead."""

import json
import sys
from contextlib import closing
from uuid import uuid4

from insurepulse_search.settings import SearchSettings
from insurepulse_worker.embedding import DIM, DenseEncoder
from insurepulse_worker.vectors import COLLECTION, candidates, connect


def main():
    scope = json.load(sys.stdin)
    tenant, base = scope["tenant"], scope["base"]
    files = {f["filename"]: f for f in scope["files"]}
    versions = {f["documentId"]: f["version"] for f in files.values()}
    assert set(files) == {"demo.pdf", "demo.docx", "demo.txt", "sample.txt"}
    encoder = DenseEncoder()
    probes = [
        ("保费多久交一次？", "demo.docx", 2, 0, 3),
        ("What does the policy exclude?", "demo.pdf", 2, 2, 2),
        ("保险保障有多长时间？", "demo.docx", 1, 0, 1),
    ]
    vectors = encoder.encode([probe[0] for probe in probes])
    assert vectors.shape == (len(probes), DIM)
    with closing(connect(SearchSettings.load())) as db:
        index = db.describe_index(COLLECTION, "dense_hnsw")
        assert index["index_type"] == "HNSW" and index["metric_type"] == "COSINE"
        print(encoder.device, DIM, index["index_type"], index["metric_type"])
        for vector, (_, filename, ordinal, page, first) in zip(
            vectors, probes, strict=True
        ):
            hits = candidates(db, vector, tenant, base, versions)
            assert len(hits) == 6, "Expected six current demo chunks"
            best = hits[0]
            entity = best["entity"]
            doc = files[filename]
            print(
                filename,
                "top-1",
                best["chunk_id"],
                "score",
                round(best["distance"], 4),
                flush=True,
            )
            assert (
                best["chunk_id"]
                == f"{tenant}:{doc['documentId']}:{doc['version']}:{ordinal}"
            )
            assert entity["page"] == page and entity["first"] == first
        assert not candidates(db, vectors[0], str(uuid4()), base, versions)
        assert not candidates(db, vectors[0], tenant, str(uuid4()), versions)
        assert not candidates(
            db, vectors[0], tenant, base, {files["sample.txt"]["documentId"]: 1}
        )
        print("Tenant, base and superseded-version filters passed.")


if __name__ == "__main__":
    main()
