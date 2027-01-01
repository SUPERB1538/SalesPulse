"""Read-only Java calls. User JWTs and caller-provided search filters never enter this client."""

from typing import Literal
from uuid import UUID

import httpx
from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, PositiveInt


class Contract(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True, hide_input_in_errors=True)


class Ref(Contract):
    id: UUID
    version: PositiveInt


class Scope(Contract):
    tenantId: UUID
    baseId: UUID
    scopeCode: Literal["A0", "A1"] | None
    asOf: AwareDatetime
    documents: list[Ref] = Field(max_length=500)
    feedback: list[Ref] = Field(max_length=500)
    nextDocument: UUID | None
    nextFeedback: UUID | None


class ScopePage(Scope):
    documents: list[Ref] = Field(max_length=50)
    feedback: list[Ref] = Field(max_length=50)


class Fact(Contract):
    id: UUID
    revision: PositiveInt
    recordedAt: AwareDatetime
    confirmedAt: AwareDatetime
    productCode: str | None
    summary: str = Field(min_length=1, max_length=2000)
    customerStage: str | None
    intentLevel: str | None
    objectionCode: str | None
    nextAction: str | None = Field(max_length=500)
    dueAt: AwareDatetime | None


class Latest(Contract):
    asOf: AwareDatetime
    feedback: list[Fact] = Field(max_length=10)


class Passage(Contract):
    documentId: UUID
    version: PositiveInt
    filename: str
    validFrom: AwareDatetime
    validUntil: AwareDatetime | None
    chunkId: str
    ordinal: PositiveInt
    page: PositiveInt | None
    firstParagraph: PositiveInt
    lastParagraph: PositiveInt
    startOffset: int
    endOffset: int
    body: str = Field(min_length=1, max_length=512)


class ToolError(Exception):
    def __init__(self, status: int = 503):
        self.status = status
        super().__init__("QA tool unavailable")


class Tools:
    def __init__(self, client: httpx.Client, thread: UUID, version: int):
        self.client = client
        self.root = f"/internal/v1/qa/threads/{thread}/versions/{version}"

    def _get(self, suffix, params=None, *, hit=False):
        response = self.client.get(self.root + suffix, params=params)
        if response.status_code == 404 and hit:
            return None
        if response.status_code != 200:
            code = response.status_code
            raise ToolError(code if code in (401, 403, 404, 409) else 503)
        return response.content

    def latest(self) -> Latest:
        return Latest.model_validate_json(self._get("/latest", {"limit": 10}))

    def scope(self) -> Scope:
        # The two independent cursors finish at different times. Never restart a finished lane.
        first = ScopePage.model_validate_json(self._get("/scope"))
        documents, feedback = list(first.documents), list(first.feedback)
        doc, msg = first.nextDocument, first.nextFeedback
        for _ in range(9):
            if doc is None and msg is None:
                break
            params = {}
            if doc:
                params["afterDocument"] = str(doc)
            if msg:
                params["afterFeedback"] = str(msg)
            page = ScopePage.model_validate_json(self._get("/scope", params))
            if (first.tenantId, first.baseId, first.scopeCode) != (
                page.tenantId,
                page.baseId,
                page.scopeCode,
            ):
                raise ToolError(409)
            if doc:
                documents.extend(page.documents)
                doc = page.nextDocument
            if msg:
                feedback.extend(page.feedback)
                msg = page.nextFeedback
        if doc or msg:
            raise ToolError()  # refuse incomplete allowlists
        for refs in (documents, feedback):
            if len({ref.id for ref in refs}) != len(refs):
                raise ToolError(409)
        if feedback and first.scopeCode is None:
            raise ToolError(409)
        return Scope(
            tenantId=first.tenantId,
            baseId=first.baseId,
            scopeCode=first.scopeCode,
            asOf=first.asOf,
            documents=documents,
            feedback=feedback,
            nextDocument=None,
            nextFeedback=None,
        )

    def resolve(self, tenant: UUID, key: str) -> Fact | Passage | None:
        # A primary key is checked against the Java allowlist before ranking.
        prefix, identifier, version, *tail = key.split(":")
        identity, number = UUID(identifier), int(version)
        if prefix != str(tenant):
            raise ToolError()
        if not tail:
            data = self._get(f"/feedback/{identity}/revisions/{number}", hit=True)
            if data is None:
                return None
            fact = Fact.model_validate_json(data)
            if (fact.id, fact.revision) != (identity, number):
                raise ToolError()
            return fact
        ordinal = int(tail[0])
        data = self._get(
            f"/documents/{identity}/versions/{number}/chunks/{ordinal}", hit=True
        )
        if data is None:
            return None
        passage = Passage.model_validate_json(data)
        if (passage.documentId, passage.version, passage.ordinal, passage.chunkId) != (
            identity,
            number,
            ordinal,
            key,
        ):
            raise ToolError()
        return passage
