import uvicorn

from .main import app, get_settings


def main() -> None:
    settings = get_settings()
    uvicorn.run(app, host="127.0.0.1", port=settings.ai_port)


if __name__ == "__main__":
    main()
