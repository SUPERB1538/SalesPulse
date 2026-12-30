import logging
from contextlib import closing
from dataclasses import dataclass

from opensearchpy import OpenSearch
from opensearchpy.exceptions import ImproperlyConfigured, OpenSearchException
from pymilvus import MilvusClient
from pymilvus.exceptions import MilvusException

from .settings import SearchSettings

logger = logging.getLogger(__name__)
TIMEOUT = 3


@dataclass(frozen=True)
class SearchStatus:
    milvus: bool
    opensearch: bool

    @property
    def ready(self) -> bool:
        return self.milvus and self.opensearch


def check_milvus(settings: SearchSettings) -> bool:
    with closing(
        MilvusClient(
            uri=f"http://127.0.0.1:{settings.milvus_port}",
            user="root",
            password=settings.milvus_root_password.get_secret_value(),
            timeout=TIMEOUT,
        )
    ) as client:
        # An empty database is valid on a fresh installation.
        return isinstance(client.list_collections(timeout=TIMEOUT), list)


def open_search(settings: SearchSettings, timeout=TIMEOUT):
    return OpenSearch(
        hosts=[{"host": "127.0.0.1", "port": settings.opensearch_port}],
        http_auth=(
            "admin",
            settings.opensearch_admin_password.get_secret_value(),
        ),
        use_ssl=True,
        verify_certs=True,
        ca_certs=str(settings.opensearch_ca_file),
        timeout=timeout,
        max_retries=0,
    )


def check_opensearch(settings: SearchSettings) -> bool:
    with closing(open_search(settings)) as client:
        if client.cluster.health()["status"] not in ("green", "yellow"):
            return False
        result = client.indices.analyze(
            body={"analyzer": "smartcn", "text": "保险销售"}
        )
        return bool(result["tokens"])


def check_search(settings: SearchSettings) -> SearchStatus:
    def probe(name, check):
        try:
            return check(settings)
        except (
            MilvusException,
            OpenSearchException,
            ImproperlyConfigured,
            OSError,
            ValueError,
            KeyError,
            TypeError,
        ) as error:
            # Do not put SDK exception bodies, credentials or index names in health reports.
            logger.warning("%s check failed (%s)", name, type(error).__name__)
            return False

    return SearchStatus(
        probe("milvus", check_milvus), probe("opensearch", check_opensearch)
    )
