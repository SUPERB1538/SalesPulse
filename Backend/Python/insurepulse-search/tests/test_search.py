from unittest.mock import patch

import pytest
from insurepulse_search import probes
from insurepulse_search.settings import SearchSettings
from pydantic import ValidationError


@pytest.fixture
def settings(tmp_path, monkeypatch):
    for field in SearchSettings.model_fields:
        monkeypatch.delenv(field.upper(), raising=False)
    monkeypatch.delenv("OPENSEARCH_INITIAL_ADMIN_PASSWORD", raising=False)
    (tmp_path / ".env").write_text(
        "MILVUS_ROOT_PASSWORD=example-vector\n"
        "OPENSEARCH_INITIAL_ADMIN_PASSWORD=example-search\n"
        "POSTGRES_PASSWORD=unrelated\n"
        "MILVUS_PORT=19531\n",
        encoding="utf-8",
    )
    monkeypatch.setenv("MILVUS_PORT", "19532")
    return SearchSettings.load(tmp_path)


def test_settings_prioritize_environment_and_hide_secrets(settings):
    assert settings.milvus_port == 19532
    assert settings.milvus_root_password.get_secret_value() == "example-vector"
    assert settings.opensearch_admin_password.get_secret_value() == "example-search"
    assert "example-vector" not in repr(settings)
    assert "example-search" not in settings.model_dump_json()
    assert "postgres_password" not in settings.model_dump()


def test_rotated_password_takes_precedence(settings, tmp_path, monkeypatch):
    with (tmp_path / ".env").open("a", encoding="utf-8") as env:
        env.write("OPENSEARCH_ADMIN_PASSWORD=rotated-example\n")
    rotated = SearchSettings.load(tmp_path)
    assert rotated.opensearch_admin_password.get_secret_value() == "rotated-example"
    assert "rotated-example" not in rotated.model_dump_json()
    monkeypatch.setenv("OPENSEARCH_ADMIN_PASSWORD", "runtime-example")
    current = SearchSettings.load(tmp_path)
    assert current.opensearch_admin_password.get_secret_value() == "runtime-example"


@pytest.mark.parametrize(
    "overrides", [{"milvus_port": 65536}, {"milvus_root_password": ""}]
)
def test_reject_invalid_settings(settings, overrides):
    with pytest.raises(ValidationError) as exc:
        SearchSettings.model_validate({**settings.model_dump(), **overrides})
    assert "example-search" not in str(exc.value)


def test_empty_milvus_and_single_node_search_are_ready(settings):
    with (
        patch.object(probes, "MilvusClient") as milvus,
        patch.object(probes, "OpenSearch") as os,
    ):
        milvus.return_value.list_collections.return_value = []
        os.return_value.cluster.health.return_value = {"status": "yellow"}
        os.return_value.indices.analyze.return_value = {"tokens": [{"token": "保险"}]}
        assert probes.check_search(settings).ready
        assert os.call_args.kwargs["verify_certs"] is True
        assert os.call_args.kwargs["ca_certs"] == str(settings.opensearch_ca_file)
        assert (
            os.return_value.indices.analyze.call_args.kwargs["body"]["analyzer"]
            == "smartcn"
        )
        milvus.return_value.close.assert_called_once()
        os.return_value.close.assert_called_once()


def test_failure_keeps_other_probe_independent_and_does_not_log_secrets(
    settings, caplog
):
    with (
        patch.object(probes, "MilvusClient") as milvus,
        patch.object(probes, "check_opensearch", return_value=True),
    ):
        milvus.return_value.list_collections.side_effect = TimeoutError(
            "example-vector"
        )
        assert probes.check_search(settings) == probes.SearchStatus(False, True)
        milvus.return_value.close.assert_called_once()
    assert "TimeoutError" in caplog.text
    assert "example-vector" not in caplog.text


@pytest.mark.parametrize("status", ["red", "green"])
def test_red_cluster_or_missing_tokens_are_not_ready(settings, status):
    with patch.object(probes, "OpenSearch") as os:
        os.return_value.cluster.health.return_value = {"status": status}
        os.return_value.indices.analyze.return_value = {"tokens": []}
        assert not probes.check_opensearch(settings)
        os.return_value.close.assert_called_once()
