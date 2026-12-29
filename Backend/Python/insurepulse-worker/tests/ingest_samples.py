"""Produce deterministic synthetic API fixtures in memory, including ZIP timestamps."""

import base64
import json
from io import BytesIO
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

from docx import Document
from reportlab.pdfgen.canvas import Canvas


def word():
    doc = Document()
    doc.add_heading("投保说明", 1)
    doc.add_paragraph("保障期限为一年。")
    table = doc.add_table(rows=1, cols=2)
    table.cell(0, 0).text = "缴费方式"
    table.cell(0, 1).text = "年缴"
    raw, output = BytesIO(), BytesIO()
    doc.save(raw)
    with ZipFile(raw) as source, ZipFile(output, "w") as result:
        for name in source.namelist():
            result.writestr(
                ZipInfo(name), source.read(name), compress_type=ZIP_DEFLATED
            )
    return output.getvalue()


def pdf():
    stream = BytesIO()
    document = Canvas(stream, invariant=1)
    for text in ("Sample coverage", "Exclusions"):
        document.drawString(100, 700, text)
        document.showPage()
    document.save()
    return stream.getvalue()


if __name__ == "__main__":
    files = {"pdf": pdf(), "docx": word(), "txt": "投保须知\n演示文本".encode()}
    print(json.dumps({k: base64.b64encode(v).decode() for k, v in files.items()}))
