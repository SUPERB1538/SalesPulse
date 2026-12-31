"""Pinned local BGE-M3 dense encoder. No model code or documents sent to a hub."""

import hashlib
import os
from pathlib import Path

import numpy as np
import requests
from dotenv import dotenv_values

REVISION = "5617a9f61b028005a4858fdac845db406aefb181"
MODEL = f"BAAI/bge-m3@{REVISION}"
DIM = 1024
FILES = {
    "pytorch_model.bin": "b5e0ce3470abf5ef3831aa1bd5553b486803e83251590ab7ff35a117cf6aad38",
    "config.json": "26159e7ad065073448460117eb24b7a4572f6f4e78eadff65dc0a11c052449fa",
    "tokenizer.json": "21106b6d7dab2952c1d496fb21d5dc9db75c28ed361a05f5020bbba27810dd08",
    "sentencepiece.bpe.model": "cfc8146abe2a0488e9e2a0c56de7952f7c11ab059eca145a0a727afce0db2865",
    "tokenizer_config.json": "a62b2b6784f990259fddef5f16388693a8043be4f69179e6a5257eeb3f9abac4",
    "special_tokens_map.json": "8c785abebea9ae3257b61681b4e6fd8365ceafde980c21970d001e834cf10835",
    "sparse_linear.pt": "45c93804d2142b8f6d7ec6914ae23a1eee9c6a1d27d83d908a20d2afb3595ad9",
    "colbert_linear.pt": "19bfbae397c2b7524158c919d0e9b19393c5639d098f0a66932c91ed8f5f9abb",
}


def model_path(root: Path | None = None) -> Path:
    if root is None:
        root = next(
            (
                p
                for p in Path(__file__).resolve().parents
                if (p / "compose.yaml").is_file()
            ),
            Path.cwd(),
        )
    override = os.getenv("BGE_M3_DIR")
    if override:
        return Path(override).expanduser()
    directory = dotenv_values(root / ".env", interpolate=False).get("BGE_M3_DIR")
    if directory:
        return root / Path(directory).expanduser()
    return root / ".local" / "bge-m3"


def verify_model(download=False):
    folder = model_path()
    if download:
        folder.mkdir(parents=True, exist_ok=True)
    for name, expected in FILES.items():
        path = folder / name
        candidate = path
        if not path.exists() and download:
            candidate = folder / (name + ".part")
            url = f"https://huggingface.co/BAAI/bge-m3/resolve/{REVISION}/{name}"
            with requests.get(url, stream=True, timeout=(15, 120)) as response:
                response.raise_for_status()
                with candidate.open("wb") as out:
                    for block in response.iter_content(1024 * 1024):
                        out.write(block)
        with candidate.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
                raise ValueError(f"Model file mismatch: {name}")
        if candidate != path:
            candidate.rename(path)
    return folder


class DenseEncoder:
    def __init__(self):
        folder = verify_model()
        os.environ["HF_HUB_OFFLINE"] = "1"
        os.environ["TRANSFORMERS_OFFLINE"] = "1"
        import torch
        from FlagEmbedding import BGEM3FlagModel

        self.device = os.getenv("BGE_DEVICE") or (
            "cuda:0" if torch.cuda.is_available() else "cpu"
        )
        self.model = BGEM3FlagModel(
            str(folder),
            devices=[self.device],
            use_fp16=self.device.startswith("cuda"),
            normalize_embeddings=True,
            return_dense=True,
            return_sparse=False,
            return_colbert_vecs=False,
        )

    def encode(self, texts, *, max_length=2048):
        result = self.model.encode(texts, batch_size=8, max_length=max_length)
        return normalized(result["dense_vecs"], len(texts))


def normalized(values, count):
    matrix = np.asarray(values, dtype=np.float32)
    if matrix.shape != (count, DIM) or not np.isfinite(matrix).all():
        raise ValueError("Invalid BGE-M3 output")
    lengths = np.linalg.norm(matrix, axis=1, keepdims=True)
    if not np.isfinite(lengths).all() or np.any(lengths == 0):
        raise ValueError("Invalid embedding length")
    return matrix / lengths


if __name__ == "__main__":
    folder = verify_model(download=True)
    print(f"Verified {MODEL} in {folder}")
