import os
from dataclasses import dataclass
from functools import lru_cache


def _required(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise RuntimeError(f"Missing required environment variable {name}")
    return value


@dataclass(frozen=True)
class Settings:
    database_url: str
    spotify_client_id: str
    public_url: str          # e.g. https://music.example.ts.net
    base_path: str           # path prefix Caddy strips, e.g. /sync
    token_key: str           # Fernet key for refresh-token encryption
    sync_interval_hours: float

    @property
    def redirect_uri(self) -> str:
        return f"{self.public_url}{self.base_path}/auth/callback"

    def url(self, path: str = "/") -> str:
        """Browser-facing path (includes the prefix Caddy strips)."""
        return f"{self.base_path}{path}"


@lru_cache
def get_settings() -> Settings:
    return Settings(
        database_url=_required("DATABASE_URL"),
        spotify_client_id=_required("SPOTIFY_CLIENT_ID"),
        public_url=_required("PUBLIC_URL").rstrip("/"),
        base_path=os.environ.get("BASE_PATH", "/sync").rstrip("/"),
        token_key=_required("TOKEN_ENCRYPTION_KEY"),
        sync_interval_hours=float(os.environ.get("SYNC_INTERVAL_HOURS", "6")),
    )
