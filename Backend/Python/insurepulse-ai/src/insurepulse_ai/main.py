from functools import lru_cache
from typing import Annotated, Literal

from fastapi import Depends, FastAPI, Response
from insurepulse_search.probes import check_search
from insurepulse_search.settings import SearchSettings
from pydantic import BaseModel

from .feedback import router as feedback_router
from .qa import router as qa_router
from .qa_answer import router as qa_answer_router

app = FastAPI(title="InsurePulse AI", version="0.1.0")
app.include_router(feedback_router)
app.include_router(qa_router)
app.include_router(qa_answer_router)


class Readiness(BaseModel):
    status: Literal["UP", "DOWN"]
    milvus: bool
    opensearch: bool


@lru_cache
def get_settings() -> SearchSettings:
    return SearchSettings.load()


@app.get("/health/liveness")
def liveness() -> dict[str, str]:
    return {"status": "UP"}


@app.get("/health/readiness", responses={503: {"model": Readiness}})
def readiness(
    response: Response, settings: Annotated[SearchSettings, Depends(get_settings)]
) -> Readiness:
    result = check_search(settings)
    if not result.ready:
        response.status_code = 503
    return Readiness(
        status="UP" if result.ready else "DOWN",
        milvus=result.milvus,
        opensearch=result.opensearch,
    )
