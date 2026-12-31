import argparse
import logging
import signal
from threading import Event, Thread

import requests
from insurepulse_search.probes import check_search
from insurepulse_search.settings import SearchSettings

from .ingest import IngestClient

logger = logging.getLogger("insurepulse.worker")


def run(settings: SearchSettings, stop: Event, *, once: bool) -> int:
    while not stop.is_set():
        status = check_search(settings)
        logger.info(
            "milvus=%s opensearch=%s ready=%s",
            status.milvus,
            status.opensearch,
            status.ready,
        )
        if once:
            return 0 if status.ready else 1
        stop.wait(30 if status.ready else 5)
    return 0


def main() -> None:
    parser = argparse.ArgumentParser(description="InsurePulse background worker")
    parser.add_argument(
        "--once", action="store_true", help="Check dependencies once and exit"
    )
    parser.add_argument(
        "--ingest-once", action="store_true", help="Poll Java once for a scanned file"
    )
    parser.add_argument(
        "--vectors", action="store_true", help="Process vector jobs continuously"
    )
    parser.add_argument(
        "--vector-once", action="store_true", help="Poll for one parsed document"
    )
    parser.add_argument(
        "--search", action="store_true", help="Maintain both document indexes"
    )
    parser.add_argument(
        "--search-once", action="store_true", help="Poll for one index job"
    )
    parser.add_argument(
        "--feedback", action="store_true", help="Maintain confirmed feedback indexes"
    )
    parser.add_argument(
        "--feedback-once", action="store_true", help="Poll for one feedback revision"
    )
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    stop = Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, lambda *_: stop.set())
    if args.feedback or args.feedback_once:
        from .feedback import run_feedback

        run_feedback(stop, args.feedback_once)
        return
    if args.search or args.search_once:
        from .search import run_search

        run_search(stop, args.search_once)
        return
    if args.vectors or args.vector_once:
        from .vectors import run_vectors

        run_vectors(stop, args.vector_once)
        return
    if args.once:
        raise SystemExit(run(SearchSettings.load(), stop, once=True))
    client = IngestClient.load()
    if not args.ingest_once:
        Thread(
            target=run,
            args=(SearchSettings.load(), stop),
            kwargs={"once": False},
            daemon=True,
        ).start()
    while not stop.is_set():
        try:
            worked = client.process_one()
        except (requests.RequestException, RuntimeError, KeyError, OSError) as exc:
            logger.warning("Ingest unavailable (%s)", type(exc).__name__)
            if args.ingest_once:
                raise SystemExit(1)
            stop.wait(10)
            continue
        if args.ingest_once:
            logger.info("claimed=%s", worked)
            return
        if not worked:
            stop.wait(3)


if __name__ == "__main__":
    main()
