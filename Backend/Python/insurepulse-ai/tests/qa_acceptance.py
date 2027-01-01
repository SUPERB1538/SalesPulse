"""Exercise the actual FastAPI graph against Spring and both real local search engines."""

import asyncio
import json
import os
import re
import sys

import httpx
import uvicorn

from insurepulse_ai.main import app
from insurepulse_ai.qa import PATH


async def main():
    if not re.fullmatch("insurepulse_w4_[a-f0-9]{32}", os.environ["POSTGRES_DB"]):
        raise ValueError("Requires an isolated acceptance database")
    data = json.loads(sys.stdin.readline())
    async with httpx.AsyncClient(
        transport=httpx.ASGITransport(app=app), base_url="http://test"
    ) as client:

        async def ask(actor, question):
            session = data[actor]
            response = await client.post(
                PATH.format(thread=session["thread"], version=session["version"]),
                headers={
                    "X-QA-Key": os.environ["QA_TOOL_PASSWORD"],
                    "X-QA-Grant": session["grant"],
                },
                json={"question": question},
            )
            assert response.status_code == 200, response.status_code
            assert response.headers["cache-control"] == "no-store"
            result = response.json()
            assert result["status"] == "verified"
            assert (
                "rawMessage" not in response.text and "customerRef" not in response.text
            )
            return result

        for actor in ("sales", "lead"):
            latest = await ask(actor, "最新跟进记录")
            assert latest["intent"] == "latest"
            assert latest["evidence"][0]["source"]["revision"] == 2
            assert len(latest["evidence"]) == (1 if actor == "sales" else 2)
            hits = await ask(actor, "境外旅行保险的客户反馈")
            assert hits["intent"] == "feedback"
            for hit in hits["evidence"]:
                row = hit["source"]
                if row["id"] == data["own"]:
                    assert row["revision"] == 2
                else:
                    assert actor == "lead" and row["id"] == data["other"]
            if actor == "lead":
                top = hits["evidence"][0]
                assert top["source"]["id"] == data["other"]
                assert top["ranks"] == {"feedback.bm25": 1, "feedback.dense": 1}
        hits = await ask("sales", "住院医疗保险免赔额的反馈")
        assert hits["evidence"][0]["source"]["summary"] == "住院医疗保险免赔额"
        assert hits["evidence"][0]["ranks"] == {"feedback.bm25": 1, "feedback.dense": 1}
        mixed = await ask("sales", "对照条款和客户反馈，住院医疗保险免赔额是多少？")
        assert mixed["intent"] == "mixed"
        by_kind = {hit["kind"]: hit for hit in mixed["evidence"]}
        assert set(by_kind) == {"document", "feedback"}
        doc = by_kind["document"]
        assert doc["ranks"] == {"documents.dense": 1, "documents.bm25": 1}
        assert doc["source"]["documentId"] == os.environ["TEST_DOCUMENT"]
        assert doc["source"]["body"] == "演示条款规定住院医疗保险免赔额为一千元。"
        assert by_kind["feedback"]["source"]["id"] == data["own"]
        print("W5 mixed retrieval: published document and current feedback verified")
    print(
        "W5 FastAPI + LangGraph: latest SQL, A0/A1 isolation, RRF and revised evidence passed"
    )

    if os.environ.get("QA_SSE_TEST") == "1":
        server = uvicorn.Server(
            uvicorn.Config(
                app,
                host="127.0.0.1",
                port=int(os.environ["AI_PORT"]),
                access_log=False,
                log_level="warning",
            )
        )
        task = asyncio.create_task(server.serve())
        while not server.started:
            if task.done():
                raise RuntimeError("Test server failed")
            await asyncio.sleep(0.05)
        print("QA_READY", flush=True)
        try:
            await asyncio.to_thread(sys.stdin.readline)
        finally:
            server.should_exit = True
            await task


if __name__ == "__main__":
    asyncio.run(main())
