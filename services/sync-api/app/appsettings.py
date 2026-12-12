"""Settings the administrator can change from the app, stored in Postgres (app_settings)."""
from __future__ import annotations

from psycopg.types.json import Jsonb

from . import db
from .config import get_settings


def defaults() -> dict:
    return {"sync_interval_hours": get_settings().sync_interval_hours,
            # downloads (songs.py): automatic mode, pace, and which sources in which order
            "songs_auto": True, "songs_per_hour": 40, "song_sources": ["soulseek", "youtube"], "soulseek_prefer": "mp3",
            # instrument separation (stems.py): off until the server has been checked to have room for it
            "stems_enabled": False,
            # lyrics (lyrics.py): look songs up on LRCLIB when the file has none
            "lyrics_online": True}


LIMITS = {"sync_interval_hours": (1.0, 168.0), "songs_per_hour": (1, 200)}
INTEGER = {"songs_per_hour"}
SONG_SOURCES = ("soulseek", "youtube")


def _valid(k: str, v):
    """Non-numeric settings: None when the value isn't acceptable (it's then left unchanged)."""
    if k == "song_sources":
        if not isinstance(v, list):
            return None
        out = [s for i, s in enumerate(v) if s in SONG_SOURCES and s not in v[:i]]
        return out or None
    if k == "soulseek_prefer":
        return v if v in ("mp3", "flac") else None
    if k in ("songs_auto", "stems_enabled", "lyrics_online"):
        return bool(v)
    return v


def all_settings() -> dict:
    out = defaults()
    with db.conn() as c:
        for r in c.execute("SELECT key, value FROM app_settings"):
            if r["key"] in out:
                out[r["key"]] = r["value"]
    return out


def get(key: str):
    return all_settings()[key]


def put(values: dict, by: str) -> dict:
    allowed = defaults()
    with db.conn() as c:
        for k, v in values.items():
            if k not in allowed or v is None:
                continue
            v = _valid(k, v)
            if v is None:
                continue
            if k in LIMITS:
                lo, hi = LIMITS[k]
                v = min(max(float(v), lo), hi)
                if k in INTEGER:
                    v = int(v)
            c.execute("""INSERT INTO app_settings (key, value, updated_by) VALUES (%s, %s, %s)
                         ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_by = EXCLUDED.updated_by,
                         updated_at = now()""", (k, Jsonb(v), by))
    return all_settings()


# Internal state the workers keep between runs (not user settings): keys start with "state:".
def state_get(key: str, default=None):
    with db.conn() as c:
        r = c.execute("SELECT value FROM app_settings WHERE key = %s", ("state:" + key,)).fetchone()
    return r["value"] if r else default


def state_put(key: str, value) -> None:
    with db.conn() as c:
        c.execute("""INSERT INTO app_settings (key, value, updated_by) VALUES (%s, %s, 'tune')
                     ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()""",
                  ("state:" + key, Jsonb(value)))
