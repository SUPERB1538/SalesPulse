"""Run only against the isolated W4 acceptance database. No customer data or external LLM."""

import json
import os
import re
import sys
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from threading import Event, Lock
from uuid import UUID

from insurepulse_search.probes import open_search
from insurepulse_search.settings import SearchSettings
from insurepulse_worker import feedback as fb
from insurepulse_worker import search, vectors
from insurepulse_worker.embedding import MODEL, DenseEncoder
from insurepulse_worker.ingest import IngestClient
from insurepulse_worker.vectors import connect


def reply(payload):
    print(json.dumps(payload), flush=True)


def main():
    if not re.fullmatch("insurepulse_w4_[a-f0-9]{32}", os.environ["POSTGRES_DB"]):
        raise ValueError("An isolated acceptance database is required")
    tenant = str(UUID(os.environ["TEST_TENANT"]))
    document = str(UUID(os.environ["TEST_DOCUMENT"]))
    api = IngestClient.load()
    settings = SearchSettings.load()
    encoder = DenseEncoder()
    stop, lock = Event(), Lock()
    touched = set()

    def track(response, **kwargs):
        if response.status_code == 200 and response.url.endswith("/claim"):
            job = response.json()
            if job["tenant"] != tenant:
                raise ValueError("Unexpected tenant")
            if "feedback" in job:
                touched.add((job["feedback"], job["revision"]))
            elif job["document"] != document or job["version"] != 1:
                raise ValueError("Unexpected document")

    api.session.hooks["response"].append(track)
    with (
        closing(open_search(settings, timeout=60)) as client,
        closing(connect(settings)) as db,
        ThreadPoolExecutor(max_workers=1) as executor,
    ):
        fb.prepare(client, db)

        def consume():
            while not stop.is_set():
                with lock:
                    claimed = fb.process_one(api, client, db, encoder)
                if not claimed:
                    stop.wait(3)

        runner = executor.submit(consume)
        try:
            with lock:
                vectors.prepare(db)
                search.prepare(client)
                assert vectors.process_one(api, db, encoder)
                assert search.process_one(api, client, db)
            reply({"ready": True, "device": encoder.device})
            for line in sys.stdin:
                query = json.loads(line)
                if runner.done():
                    runner.result()
                versions = {item["id"]: item["revision"] for item in query["scope"]}
                with lock:
                    vector = encoder.encode([query["text"]])[0]
                    dense = fb.vector_candidates(db, vector, tenant, versions)
                    lexical = fb.lexical_candidates(
                        client, query["text"], tenant, versions
                    )
                reply(
                    {
                        "dense": [row["message_id"] for row in dense],
                        "lexical": [row["_id"] for row in lexical],
                    }
                )
        finally:
            stop.set()
            try:
                runner.result()
            finally:
                search.synchronize(
                    client,
                    db,
                    {
                        "tenant": tenant,
                        "document": document,
                        "version": 1,
                        "purge": True,
                    },
                )
                for feedback, revision in touched:
                    fb.synchronize(
                        client,
                        db,
                        encoder,
                        {
                            "tenant": tenant,
                            "feedback": feedback,
                            "revision": revision,
                            "model": MODEL,
                            "purge": True,
                        },
                    )
                print(
                    f"Cleaned one test document and {len(touched)} isolated revisions.",
                    file=sys.stderr,
                )


if __name__ == "__main__":
    main()
