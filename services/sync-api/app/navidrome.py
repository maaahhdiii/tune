"""Navidrome (OpenSubsonic) client.

Two kinds of credentials:
  * the service account (NAVIDROME_USER / NAVIDROME_PASSWORD, non-admin) used to read the
    library for matching, in the background;
  * the app user's own token (u, t, s from the request) for anything that must belong to
    that user, such as creating playlists or starring songs.
"""
from __future__ import annotations

import hashlib
import os
import secrets

import httpx

NAVIDROME_URL = os.environ.get("NAVIDROME_URL", "http://navidrome:4533").rstrip("/")
SERVICE_USER = os.environ.get("NAVIDROME_USER", "").strip()
SERVICE_PASSWORD = os.environ.get("NAVIDROME_PASSWORD", "").strip()


class NavidromeError(RuntimeError):
    pass


def service_configured() -> bool:
    return bool(SERVICE_USER and SERVICE_PASSWORD)


def service_auth() -> dict:
    if not service_configured():
        raise NavidromeError("NAVIDROME_USER / NAVIDROME_PASSWORD are not set for sync-api")
    salt = secrets.token_hex(6)
    return {"u": SERVICE_USER, "t": hashlib.md5((SERVICE_PASSWORD + salt).encode()).hexdigest(), "s": salt}


def call(endpoint: str, auth: dict, params: list[tuple[str, str]] | dict | None = None, post: bool = False) -> dict:
    base = {"v": "1.16.1", "c": "tune-sync", "f": "json", **auth}
    items = list(base.items()) + (list(params.items()) if isinstance(params, dict) else list(params or []))
    url = f"{NAVIDROME_URL}/rest/{endpoint}"
    try:
        r = httpx.post(url, data=items, timeout=60) if post else httpx.get(url, params=items, timeout=60)
    except httpx.HTTPError as e:
        raise NavidromeError(f"Navidrome unreachable: {e}") from e
    body = r.json().get("subsonic-response", {})
    if body.get("status") != "ok":
        err = body.get("error") or {}
        raise NavidromeError(f"Navidrome error {err.get('code')}: {err.get('message')}")
    return body


def all_songs(page: int = 500) -> list[dict]:
    """Every song in the library (search3 with an empty query pages through everything)."""
    auth = service_auth()
    out, offset = [], 0
    while True:
        res = call("search3", auth, {"query": "", "songCount": page, "songOffset": offset,
                                     "artistCount": 0, "albumCount": 0}).get("searchResult3") or {}
        songs = res.get("song") or []
        out.extend(songs)
        if len(songs) < page:
            return out
        offset += page


def scan_status() -> dict:
    """{"scanning", "count", "lastScan", ...} from Navidrome (service account)."""
    return call("getScanStatus", service_auth()).get("scanStatus") or {}
