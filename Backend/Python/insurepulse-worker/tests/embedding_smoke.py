"""Offline BGE-M3 inference and round trip through a disposable Milvus collection."""

from contextlib import closing
from unittest.mock import patch
from uuid import uuid4

import numpy as np
from insurepulse_search import candidates
from insurepulse_search.settings import SearchSettings
from insurepulse_worker import vectors
from insurepulse_worker.embedding import DIM, MODEL, DenseEncoder, model_path

PROBES = [
    ("保费多久交一次？", "缴费方式为年缴，每年支付一次保险费。"),
    ("申请理赔需要准备什么？", "理赔材料包括诊断证明、住院病历和医疗费用发票。"),
    ("合同能保障多长时间？", "本产品的保险期间为二十年，期满后保障终止。"),
]


def main():
    print(f"Loading {MODEL} from {model_path()}", flush=True)
    encoder = DenseEncoder()
    questions = encoder.encode([query for query, _ in PROBES])
    assert questions.shape == (len(PROBES), DIM)
    assert np.allclose(np.linalg.norm(questions, axis=1), 1, atol=1e-5)
    print(f"Device: {encoder.device}, dimensions: {DIM}", flush=True)
    task = {
        **{key: str(uuid4()) for key in vectors.FIELDS},
        "classification": "INTERNAL",
        "model": MODEL,
        "version": 1,
        "parts": [
            {"page": i, "paragraph": i, "text": text, "kind": "paragraph"}
            for i, (_, text) in enumerate(PROBES, 1)
        ],
    }
    scratch = "insurepulse_bge_probe_" + uuid4().hex
    with (
        closing(vectors.connect(SearchSettings.load())) as db,
        patch.object(vectors, "COLLECTION", scratch),
        patch.object(candidates, "DOCUMENTS", scratch),
    ):
        if db.has_collection(scratch):
            raise RuntimeError("Probe collection already exists")
        try:
            vectors.prepare(db)
            vectors.index_document(db, encoder, task)
            scope = {task["document"]: 1}
            for i, query in enumerate(questions, 1):
                hits = vectors.candidates(
                    db, query, task["tenant"], task["base"], scope
                )
                assert len(hits) == len(PROBES)
                assert hits[0]["entity"]["page"] == i
                print(f"Probe {i}: top-1 page {i}, cosine {hits[0]['distance']:.4f}")
            assert not vectors.candidates(
                db, questions[0], str(uuid4()), task["base"], scope
            )
            assert not vectors.candidates(
                db, questions[0], task["tenant"], task["base"], {task["document"]: 2}
            )
            print("Tenant and version filters passed.")
        finally:
            if db.has_collection(scratch):
                db.drop_collection(scratch)
                assert not db.has_collection(scratch)
                print("Probe collection removed.")


if __name__ == "__main__":
    main()
