from hashlib import sha256
from io import BytesIO
from unittest.mock import Mock

import pytest
from docx import Document
from insurepulse_worker import ingest
from insurepulse_worker.ingest import IngestClient, parse_isolated
from insurepulse_worker.parser import DOCX
from reportlab.pdfgen.canvas import Canvas


def test_pdf_pages_and_source_order():
    stream = BytesIO()
    pdf = Canvas(stream)
    for text in ("First clause", "Second clause"):
        pdf.drawString(100, 700, text)
        pdf.showPage()
    pdf.save()
    result = parse_isolated("application/pdf", stream.getvalue())
    assert result["outcome"] == "PARSED"
    assert [(p["page"], p["paragraph"], p["text"]) for p in result["parts"]] == [
        (1, 1, "First clause"),
        (2, 2, "Second clause"),
    ]


def test_word_headings_tables_and_paragraphs():
    stream = BytesIO()
    doc = Document()
    doc.add_heading("投保条件", 1)
    doc.add_paragraph("第一条 保障期限")
    row = doc.add_table(rows=1, cols=2).rows[0]
    row.cells[0].text, row.cells[1].text = "期限", "一年"
    doc.save(stream)
    result = parse_isolated(DOCX, stream.getvalue())
    assert [(p["kind"], p["text"]) for p in result["parts"]] == [
        ("heading", "投保条件"),
        ("paragraph", "第一条 保障期限"),
        ("table", "期限\t一年"),
    ]
    assert all(p["page"] is None for p in result["parts"])


def test_txt_bom_and_empty_lines():
    result = parse_isolated("text/plain", "\ufeff演示\n\n第一条".encode())
    assert [part["text"] for part in result["parts"]] == ["演示", "第一条"]


def test_image_only_page_requires_review_instead_of_incomplete_text():
    stream = BytesIO()
    pdf = Canvas(stream)
    pdf.drawString(100, 700, "First")
    pdf.showPage()
    pdf.showPage()
    pdf.save()
    assert parse_isolated("application/pdf", stream.getvalue()) == {
        "outcome": "NEEDS_REVIEW",
        "parts": [],
    }


@pytest.mark.parametrize(
    "mime, data, outcome",
    [
        ("application/pdf", b"%PDF-1.7\n%%EOF", "PARSE_FAILED"),
        (DOCX, b"invalid", "PARSE_FAILED"),
        ("text/plain", b" " * 8, "NEEDS_REVIEW"),
        ("text/plain", b"a\n" * 4001, "NEEDS_REVIEW"),
        ("text/plain", b"\xff", "PARSE_FAILED"),
    ],
)
def test_unreadable_sources_do_not_return_partial_text(mime, data, outcome):
    assert parse_isolated(mime, data) == {"outcome": outcome, "parts": []}


@pytest.mark.parametrize("status", [204, 302, 403, 503, 200])
def test_no_parse_on_empty_failed_or_corrupted_claim(monkeypatch, status):
    client = IngestClient(8080, "test")
    parse = Mock()
    monkeypatch.setattr(ingest, "parse_isolated", parse)
    client.session.post = Mock(
        return_value=Mock(
            status_code=status,
            content=b"different",
            headers={"X-Source-Sha256": sha256(b"original").hexdigest()},
        )
    )
    if status == 204:
        assert not client.process_one()
    else:
        with pytest.raises(RuntimeError):
            client.process_one()
    parse.assert_not_called()
    assert client.session.post.call_count == 1
