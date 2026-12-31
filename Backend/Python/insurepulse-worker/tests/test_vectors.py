from unittest.mock import Mock
from uuid import uuid4

import numpy as np
import pytest
from insurepulse_worker.chunks import chunk_parts, embedding_text
from insurepulse_worker.embedding import DIM, MODEL, model_path, normalized
from insurepulse_worker.vectors import FIELDS, candidates, index_document, process_one


def test_model_directory_precedence(tmp_path, monkeypatch):
    monkeypatch.delenv("BGE_M3_DIR", raising=False)
    settings = tmp_path / ".env"
    settings.write_text("BGE_M3_DIR=\n", encoding="utf-8")
    assert model_path(tmp_path) == tmp_path / ".local" / "bge-m3"
    settings.write_text("BGE_M3_DIR=models/BGE-M3\n", encoding="utf-8")
    assert model_path(tmp_path) == tmp_path / "models" / "BGE-M3"
    other = tmp_path.parent / "shared models" / "BGE-M3"
    settings.write_text(f"BGE_M3_DIR={other.as_posix()}\n", encoding="utf-8")
    assert model_path(tmp_path) == other
    monkeypatch.setenv("BGE_M3_DIR", str(tmp_path))
    assert model_path(tmp_path) == tmp_path


def part(number, text, page=None, kind="paragraph"):
    return {"page": page, "paragraph": number, "text": text, "kind": kind}


def job():
    return {
        **{key: str(uuid4()) for key in FIELDS},
        "lease": str(uuid4()),
        "classification": "INTERNAL",
        "model": MODEL,
        "version": 2,
        "parts": [part(1, "第一条", 1), part(2, "第二条", 2)],
    }


def test_sections_and_tables_do_not_cross_pages():
    chunks = chunk_parts(
        [
            part(1, "第一部分", 1, "heading"),
            part(2, "第一条", 1),
            part(3, "第二部分", 1, "heading"),
            part(4, "期限\t一年", 1, "table"),
            part(5, "第二条", 1),
            part(6, "第三条", 2),
        ]
    )
    assert [c.text for c in chunks] == [
        "第一部分\n第一条",
        "第二部分",
        "期限\t一年",
        "第二条",
        "第三条",
    ]
    assert [c.page for c in chunks] == [1, 1, 1, 1, 2]
    assert chunks[0].span() == {"first": 1, "last": 2, "start": 0, "end": 3}


def test_table_context_is_only_for_embedding_and_never_crosses_pages():
    parts = [
        part(1, "产品说明", 1),
        part(2, "方式\t年缴", 1, "table"),
        part(3, "币种\t人民币", 1, "table"),
        part(4, "另一页", 2, "table"),
    ]
    chunks = chunk_parts(parts)
    assert embedding_text(chunks[2], parts) == "产品说明\n币种\t人民币"
    assert chunks[2].text == "币种\t人民币"
    assert embedding_text(chunks[3], parts) == "另一页"


def test_long_paragraph_is_lossless_and_reproducible():
    text = "保" * 300 + "。" + "𠀀" * 580
    chunks = chunk_parts([part(1, text)])
    assert chunks == chunk_parts([part(1, text)])
    assert chunks[0].end == 301
    assert "".join(c.text for c in chunks) == text
    assert all(
        0 < len(c.text) <= 512 and text[c.start : c.end] == c.text for c in chunks
    )


@pytest.mark.parametrize("parts", [[], [part(2, "gap")], [part(1, "")]])
def test_invalid_source_is_rejected(parts):
    with pytest.raises(ValueError):
        chunk_parts(parts)


@pytest.mark.parametrize(
    "values", [np.zeros((1, DIM)), np.ones((1, 768)), np.full((1, DIM), np.nan)]
)
def test_vector_shape_and_values(values):
    with pytest.raises(ValueError):
        normalized(values, 1)


def test_idempotent_keys_and_acl_reference_without_text():
    db, encoder, task = Mock(), Mock(), job()
    encoder.encode.return_value = normalized(np.ones((2, DIM)), 2)
    db.upsert.return_value = {"upsert_count": 2}
    assert index_document(db, encoder, task) == index_document(db, encoder, task)
    assert db.upsert.call_args_list[0] == db.upsert.call_args_list[1]
    rows = db.upsert.call_args.args[1]
    assert len({row["chunk_id"] for row in rows}) == 2
    assert rows[0]["chunk_id"] == f"{task['tenant']}:{task['document']}:2:1"
    for row in rows:
        assert all(row[key] == task[key] for key in FIELDS)
        assert row["model"] == MODEL and row["version"] == 2
        assert "text" not in row and "body" not in row
        assert np.isclose(np.linalg.norm(row["dense"]), 1)


def test_wrong_model_is_never_indexed():
    db = Mock()
    with pytest.raises(ValueError):
        index_document(db, Mock(), {**job(), "model": "other"})
    db.upsert.assert_not_called()


def test_incomplete_write_never_reports_success():
    client, db, encoder = Mock(url="http://127.0.0.1"), Mock(), Mock()
    client.session.post.return_value.status_code = 200
    client.session.post.return_value.json.return_value = job()
    encoder.encode.return_value = np.ones((2, DIM))
    db.upsert.return_value = {"upsert_count": 1}
    with pytest.raises(RuntimeError, match="Incomplete"):
        process_one(client, db, encoder)
    assert client.session.post.call_args.args[0].endswith("/retry")


def test_candidate_search_requires_tenant_and_base():
    db, task = Mock(), job()
    db.search.return_value = [[]]
    versions = {task["document"]: 2}
    assert candidates(db, np.ones(DIM), task["tenant"], task["base"], {}) == []
    db.search.assert_not_called()
    candidates(db, np.ones(DIM), task["tenant"], task["base"], versions)
    scope = db.search.call_args.kwargs["filter"]
    assert all(value in scope for value in (task["tenant"], task["base"], MODEL))
    with pytest.raises(ValueError):
        candidates(db, np.ones(DIM), "", task["base"], versions)
