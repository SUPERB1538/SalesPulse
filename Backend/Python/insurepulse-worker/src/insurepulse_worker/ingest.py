import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path

import requests
from dotenv import dotenv_values


def parse_isolated(media_type: str, data: bytes) -> dict:
    env = {k: os.environ[k] for k in ("SYSTEMROOT", "TEMP", "TMP") if k in os.environ}
    try:
        run = subprocess.run(
            [sys.executable, "-I", "-m", "insurepulse_worker.parser", media_type],
            input=data,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            timeout=45,
            env=env,
            check=True,
        )
        return json.loads(run.stdout)
    except (subprocess.SubprocessError, ValueError):
        return {"outcome": "PARSE_FAILED", "parts": []}


class IngestClient:
    def __init__(self, port: int, key: str):
        self.url = f"http://127.0.0.1:{port}/internal/v1/ingest"
        self.session = requests.Session()
        self.session.trust_env = False
        self.session.headers["X-Worker-Key"] = key

    @classmethod
    def load(cls):
        root = next(
            (
                p
                for p in Path(__file__).resolve().parents
                if (p / "compose.yaml").is_file()
            ),
            Path.cwd(),
        )
        local = dotenv_values(root / ".env", interpolate=False)
        key = os.environ.get(
            "INGEST_WORKER_PASSWORD", local.get("INGEST_WORKER_PASSWORD")
        )
        if not key or len(key) < 32:
            raise ValueError("Set INGEST_WORKER_PASSWORD in the local environment")
        port = int(os.environ.get("API_PORT", local.get("API_PORT") or "8080"))
        return cls(port, key)

    def process_one(self) -> bool:
        response = self.session.post(
            self.url + "/claim", allow_redirects=False, timeout=(3, 70)
        )
        if response.status_code == 204:
            return False
        if response.status_code != 200:
            raise RuntimeError(f"Claim failed ({response.status_code})")
        data = response.content
        if (
            not 0 < len(data) <= 10 * 1024 * 1024
            or hashlib.sha256(data).hexdigest() != response.headers["X-Source-Sha256"]
        ):
            raise RuntimeError("Invalid source")
        lease = response.headers["X-Lease-Id"]
        result = parse_isolated(response.headers["X-Source-Type"], data)
        report = self.session.post(
            self.url + "/" + lease + "/result",
            json=result,
            allow_redirects=False,
            timeout=(3, 15),
        )
        if report.status_code not in (204, 409):
            raise RuntimeError(f"Report failed ({report.status_code})")
        return True
