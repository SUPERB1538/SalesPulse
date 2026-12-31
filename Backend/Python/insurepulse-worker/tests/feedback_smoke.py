"""Real BGE-M3 and both local indexes, using disposable synthetic UUIDs only."""

from contextlib import closing
from uuid import uuid4

from insurepulse_search.probes import open_search
from insurepulse_search.settings import SearchSettings
from insurepulse_worker import feedback as fb
from insurepulse_worker.embedding import MODEL, DenseEncoder
from insurepulse_worker.vectors import connect


def main():
    tenant, feedback = str(uuid4()), str(uuid4())
    old = {
        "tenant": tenant,
        "feedback": feedback,
        "revision": 1,
        "purge": False,
        "model": MODEL,
        "summary": "客户关注重疾保险费率",
        "nextAction": "提供保费测算",
        "product": "CI",
    }
    latest = dict(
        old,
        revision=2,
        summary="客户询问住院医疗保险的免赔额",
        nextAction="发送住院报销说明",
        product="MEDICAL",
    )
    settings = SearchSettings.load()
    encoder = DenseEncoder()
    text = "住院医疗保险免赔额"
    vector = encoder.encode([text])[0]
    with (
        closing(open_search(settings, timeout=60)) as client,
        closing(connect(settings)) as db,
    ):

        def hits(scope, revisions):
            dense = fb.vector_candidates(db, vector, scope, revisions)
            lexical = fb.lexical_candidates(client, text, scope, revisions)
            assert all("body" not in row["_source"] for row in lexical)
            return [row["message_id"] for row in dense], [row["_id"] for row in lexical]

        fb.prepare(client, db)
        try:
            fb.synchronize(client, db, encoder, old)
            key = fb.synchronize(client, db, encoder, latest)
            assert fb.synchronize(client, db, encoder, latest) == key
            assert hits(tenant, {feedback: 2}) == ([key], [key])
            assert hits(str(uuid4()), {feedback: 2}) == ([], [])
            assert hits(tenant, {feedback: 3}) == ([], [])
            assert hits(tenant, {}) == ([], [])
            for _ in range(2):
                fb.synchronize(client, db, encoder, dict(old, purge=True))
            assert hits(tenant, {feedback: 1}) == ([], [])
            assert hits(tenant, {feedback: 2}) == ([key], [key])
            print(
                encoder.device, len(vector), "dual recall, replay and isolation passed"
            )
        finally:
            for job in (old, latest):
                fb.synchronize(client, db, encoder, dict(job, purge=True))
        assert hits(tenant, {feedback: 2}) == ([], [])
        print("Both synthetic revisions removed from both indexes.")


if __name__ == "__main__":
    main()
