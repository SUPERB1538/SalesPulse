"""One scanned original per subprocess. stdin and stdout never contain credentials."""

import json
import sys
from io import BytesIO
from zipfile import ZipFile

from docx import Document
from docx.table import Table
from pypdf import PdfReader

DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"


class ReviewRequired(Exception):
    pass


def _docx(data: bytes):
    # Word pagination depends on the renderer. Retain logical order, never guess pages.
    with ZipFile(BytesIO(data)) as archive:
        if (
            len(archive.infolist()) > 2048
            or sum(entry.file_size for entry in archive.infolist()) > 50 * 1024 * 1024
        ):
            raise ValueError("Invalid archive size")
        for entry in archive.infolist():
            name = entry.filename.lower()
            if name.endswith("vbaproject.bin"):
                raise ValueError("Macros not supported")
            if name.endswith((".xml", ".rels")):
                xml = archive.read(entry).replace(b"\0", b"").upper()
                if b"<!DOCTYPE" in xml or b"<!ENTITY" in xml:
                    raise ValueError("Unsafe XML")
    for block in Document(BytesIO(data)).iter_inner_content():
        if isinstance(block, Table):
            for row in block.rows:
                yield None, "table", "\t".join(cell.text.strip() for cell in row.cells)
        else:
            style = block.style.name if block.style else ""
            heading = style.startswith(("Heading", "Title", "标题"))
            yield None, "heading" if heading else "paragraph", block.text


def _blocks(media_type: str, data: bytes):
    if media_type == "text/plain":
        for line in data.decode("utf-8-sig").splitlines():
            yield None, "paragraph", line
    elif media_type == DOCX:
        yield from _docx(data)
    elif media_type == "application/pdf":
        reader = PdfReader(BytesIO(data), strict=True)
        if reader.is_encrypted or not 1 <= len(reader.pages) <= 500:
            raise ReviewRequired
        for page_no, page in enumerate(reader.pages, 1):
            text = page.extract_text()
            if not text.strip():
                raise ReviewRequired
            for line in text.splitlines():
                yield page_no, "paragraph", line
    else:
        raise ValueError("Unsupported media type")


def parse(media_type: str, data: bytes) -> dict:
    parts = []
    total = 0
    for page, kind, raw in _blocks(media_type, data):
        text = raw.strip()
        if not text:
            continue
        length = len(text.encode("utf-16-le")) // 2  # Java String length
        total += length
        if len(parts) >= 4000 or length > 32000 or total > 1_000_000 or "\0" in text:
            raise ReviewRequired
        parts.append(
            {"page": page, "paragraph": len(parts) + 1, "kind": kind, "text": text}
        )
    if not parts:
        raise ReviewRequired
    return {"outcome": "PARSED", "parts": parts}


def main() -> None:
    if sys.platform == "linux":
        import resource

        resource.setrlimit(resource.RLIMIT_AS, (768 * 1024**2,) * 2)
    try:
        result = parse(sys.argv[1], sys.stdin.buffer.read())
    except ReviewRequired:
        result = {"outcome": "NEEDS_REVIEW", "parts": []}
    sys.stdout.buffer.write(json.dumps(result, ensure_ascii=False).encode())


if __name__ == "__main__":
    main()
