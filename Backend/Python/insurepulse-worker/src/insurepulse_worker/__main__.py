import argparse
import logging
import signal
from threading import Event

from insurepulse_search.probes import check_search
from insurepulse_search.settings import SearchSettings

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
        # Java task leasing and version checks will precede any indexing work.
        stop.wait(30 if status.ready else 5)
    return 0


def main() -> None:
    parser = argparse.ArgumentParser(description="InsurePulse background worker")
    parser.add_argument(
        "--once", action="store_true", help="Check dependencies once and exit"
    )
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    stop = Event()
    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, lambda *_: stop.set())
    raise SystemExit(run(SearchSettings.load(), stop, once=args.once))


if __name__ == "__main__":
    main()
