"""Verify the signed-in reviewer's current publication in both real indexes."""

import json
import sys
from contextlib import closing
from uuid import uuid4

from insurepulse_search.probes import open_search
from insurepulse_search.settings import SearchSettings
from insurepulse_worker import search, vectors
from insurepulse_worker.embedding import DenseEncoder


def main():
    data = json.load(sys.stdin)
    tenant, base = data["tenant"], data["base"]
    versions = {p["documentId"]: p["version"] for p in data["published"]}
    settings = SearchSettings.load()
    query = "保障期限"
    vector = DenseEncoder().encode([query])[0]
    with (
        closing(open_search(settings)) as client,
        closing(vectors.connect(settings)) as db,
    ):
        hits = search.candidates(client, query, tenant, base, versions)
        dense = vectors.candidates(db, vector, tenant, base, versions)
        assert len(hits) == len(dense) == 1
        assert hits[0]["_id"] == dense[0]["chunk_id"] == data["expected"]
        assert "body" not in hits[0]["_source"]
        assert not search.candidates(client, query, str(uuid4()), base, versions)
        assert not search.candidates(client, query, tenant, str(uuid4()), versions)
        assert not search.candidates(client, query, tenant, base, {})
        print("BM25 + BGE-M3 matched publication", data["expected"])


if __name__ == "__main__":
    main()
