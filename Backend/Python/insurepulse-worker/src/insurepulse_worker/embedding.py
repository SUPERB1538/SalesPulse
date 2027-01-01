"""Worker entry point for fetching and verifying the shared local encoder."""

from insurepulse_search.embedding import (
    DIM,
    MODEL,
    REVISION,
    DenseEncoder,
    model_path,
    normalized,
    verify_model,
)

__all__ = [
    "DIM",
    "MODEL",
    "REVISION",
    "DenseEncoder",
    "model_path",
    "normalized",
    "verify_model",
]

if __name__ == "__main__":
    folder = verify_model(download=True)
    print(f"Verified {MODEL} in {folder}")
