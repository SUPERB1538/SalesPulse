import os
from pathlib import Path

from dotenv import dotenv_values
from pydantic import BaseModel, ConfigDict, Field, SecretStr


class SearchSettings(BaseModel):
    model_config = ConfigDict(hide_input_in_errors=True, frozen=True)

    ai_port: int = Field(default=8000, ge=1, le=65535)
    milvus_port: int = Field(default=19530, ge=1, le=65535)
    milvus_root_password: SecretStr = Field(min_length=1)
    opensearch_port: int = Field(default=9200, ge=1, le=65535)
    opensearch_admin_password: SecretStr = Field(min_length=1)
    opensearch_ca_file: Path

    @classmethod
    def load(cls, root: Path | None = None) -> "SearchSettings":
        # The local uv projects install this package in editable mode.
        if root is None:
            root = next(
                (
                    p
                    for p in Path(__file__).resolve().parents
                    if (p / "compose.yaml").is_file()
                ),
                Path.cwd(),
            )
        local = dotenv_values(root / ".env", interpolate=False)
        values = {"opensearch_ca_file": root / ".local" / "opensearch-ca.pem"}
        for field in cls.model_fields:
            key = field.upper()
            value = os.environ.get(key, local.get(key))
            if key == "OPENSEARCH_ADMIN_PASSWORD" and not value:
                initial = "OPENSEARCH_INITIAL_ADMIN_PASSWORD"
                value = os.environ.get(initial, local.get(initial))
            if value is not None:
                values[field] = value
        return cls.model_validate(values)
