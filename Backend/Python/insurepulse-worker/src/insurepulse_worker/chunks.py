"""Stable, lossless spans into the ordered Day 2 parts."""

from dataclasses import dataclass

MAX_CHARS = 512


@dataclass(frozen=True)
class Chunk:
    first: int
    last: int
    start: int
    end: int
    page: int | None
    text: str

    def span(self):
        return {
            "first": self.first,
            "last": self.last,
            "start": self.start,
            "end": self.end,
        }


def _pieces(text):
    start = 0
    while start < len(text):
        end = min(start + MAX_CHARS, len(text))
        if end < len(text):
            # Prefer a sentence boundary in the second half, never drop separators.
            cut = max(
                text.rfind(char, start + MAX_CHARS // 2, end)
                for char in "。！？；.!?;\n"
            )
            if cut >= 0:
                end = cut + 1
        yield start, end
        start = end


def embedding_text(chunk: Chunk, parts: list[dict]) -> str:
    """Give a table row its nearest same-page introduction, keeping its citation exact."""
    if parts[chunk.first - 1]["kind"] == "table":
        for index in range(chunk.first - 2, -1, -1):
            previous = parts[index]
            if previous["page"] != chunk.page:
                break
            if previous["kind"] != "table":
                return previous["text"][-128:] + "\n" + chunk.text
    return chunk.text


def chunk_parts(parts: list[dict]) -> list[Chunk]:
    result = []
    pending = None
    for number, part in enumerate(parts, 1):
        text, page, kind = part["text"], part["page"], part["kind"]
        if not text or part["paragraph"] != number:
            raise ValueError("Missing or unordered source paragraph")
        for start, end in _pieces(text):
            piece = text[start:end]
            if pending and (
                page != pending.page
                or kind in ("heading", "table")
                or start
                or len(pending.text) + 1 + len(piece) > MAX_CHARS
            ):
                result.append(pending)
                pending = None
            if pending:
                pending = Chunk(
                    pending.first,
                    number,
                    pending.start,
                    end,
                    page,
                    pending.text + "\n" + piece,
                )
            else:
                pending = Chunk(number, number, start, end, page, piece)
            if kind == "table":
                result.append(pending)
                pending = None
    if pending:
        result.append(pending)
    if not 1 <= len(result) <= 10_000:
        raise ValueError("Invalid chunk count")
    return result
