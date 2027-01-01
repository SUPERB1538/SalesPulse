"""Scoped retrieval. Only authorized primary keys and ranks survive the index boundary."""

from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from functools import lru_cache
from itertools import batched
from math import isfinite
from threading import Lock

from insurepulse_search import candidates
from insurepulse_search.embedding import DenseEncoder
from insurepulse_search.probes import open_search
from insurepulse_search.settings import SearchSettings

from .qa_tools import Scope, ToolError

TOP_K = 10
_encoder_lock = Lock()


@lru_cache(maxsize=1)
def _encoder():
    return DenseEncoder()


def _rank(rows, allowed, *, document, dense):
    scores = {}
    for row in rows:
        primary = "chunk_id" if document else "message_id"
        key = row[primary if dense else "_id"]
        if document:
            ref, _, ordinal = key.rpartition(":")
            if ref not in allowed or not ordinal.isascii() or not ordinal.isdecimal():
                continue
            if (
                len(ordinal) > 10
                or ordinal.startswith("0")
                or int(ordinal) > 2147483647
            ):
                continue
        elif key not in allowed:
            continue
        score = float(row["distance" if dense else "_score"])
        if not isfinite(score):
            raise ToolError()
        scores[key] = max(scores.get(key, score), score)
    return sorted(scores, key=lambda key: (-scores[key], key))[:TOP_K]


def _lane(client, scope, refs, query, *, document, dense):
    tenant = str(scope.tenantId)
    allowed = {f"{tenant}:{ref.id}:{ref.version}" for ref in refs}
    hits = []
    # Preserve each ID/version pair and merge page scores within this one index only.
    for batch in batched(refs, 50):
        versions = {str(ref.id): ref.version for ref in batch}
        if document:
            search = candidates.document_vectors if dense else candidates.document_terms
            rows = search(client, query, tenant, str(scope.baseId), versions, TOP_K)
        else:
            search = candidates.feedback_vectors if dense else candidates.feedback_terms
            rows = search(client, query, tenant, versions, TOP_K)
        hits.extend(rows)
    return _rank(hits, allowed, document=document, dense=dense)


def retrieve(scope: Scope, question: str, intent: str) -> dict[str, list[str]]:
    groups = {}
    if intent in ("documents", "mixed") and scope.documents:
        groups["documents"] = scope.documents
    if intent in ("feedback", "mixed") and scope.feedback:
        groups["feedback"] = scope.feedback
    if not groups:
        return {}
    settings = SearchSettings.load()

    def lexical():
        with closing(open_search(settings, timeout=5)) as client:
            return {
                name + ".bm25": _lane(
                    client,
                    scope,
                    refs,
                    question,
                    document=name == "documents",
                    dense=False,
                )
                for name, refs in groups.items()
            }

    with ThreadPoolExecutor(max_workers=1) as pool:
        terms = pool.submit(lexical)
        with _encoder_lock:
            vector = _encoder().encode([question])[0]
        with closing(candidates.connect(settings)) as db:
            dense = {
                name + ".dense": _lane(
                    db, scope, refs, vector, document=name == "documents", dense=True
                )
                for name, refs in groups.items()
            }
        return dense | terms.result()


def fuse(lanes: dict[str, list[str]]) -> list[tuple[str, float, dict[str, int]]]:
    # Reciprocal rank fusion. Repeated hits in the same list contribute only once.
    ranks = defaultdict(dict)
    for name, keys in sorted(lanes.items()):
        for rank, key in enumerate(dict.fromkeys(keys), start=1):
            ranks[key][name] = rank
    fused = [
        (key, sum(1 / (60 + rank) for rank in sources.values()), sources)
        for key, sources in ranks.items()
    ]
    return sorted(fused, key=lambda row: (-row[1], min(row[2].values()), row[0]))
