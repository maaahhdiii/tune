"""Lyrics for a song: the ones embedded in the file (Navidrome) first, otherwise LRCLIB.

LRCLIB (https://lrclib.net) is a free public lyrics database. Only the song's title, artist, album and
length are sent to it, with a generic User-Agent; nothing about the user. What it returns is kept in
song_lyrics, so a song is looked up once (songs it doesn't know are tried again after RETRY_DAYS).
The administrator can turn the lookups off with the lyrics_online setting.

GET /library/lyrics/{song_id} -> {"synced", "line": [{"start" (ms, synced only), "value"}],
                                  "source": "embedded" | "lrclib" | "none", "instrumental"}
which is the OpenSubsonic structuredLyrics shape both apps already read.
"""
from __future__ import annotations

import logging
import re
import threading
import time
from datetime import datetime, timedelta, timezone

import httpx
from fastapi import APIRouter, Depends, HTTPException
from psycopg.types.json import Jsonb

from . import appsettings, db, navidrome
from .auth import Principal, current_user, rate_limit

log = logging.getLogger("lyrics")
router = APIRouter(prefix="/library", tags=["lyrics"])

API = "https://lrclib.net/api"
USER_AGENT = "TuneSync/1.0 (self-hosted music player)"
RETRY_DAYS = 14
LENGTH_SLACK = 3          # seconds a found song's length may differ from ours
MIN_INTERVAL = 0.25       # between two LRCLIB requests
_lock = threading.Lock()
_last = 0.0

_TAG = re.compile(r"\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]")
_EXTRA = re.compile(r"\s*[\(\[][^)\]]*(remaster|live|version|edit|mono|stereo|deluxe|bonus|feat\.?|ft\.)[^)\]]*[\)\]]", re.I)
_DASH = re.compile(r"\s+-\s+.*(remaster|live|version|edit|mono|stereo|mix).*$", re.I)
_FEAT = re.compile(r"(\s*[,/]\s*|\s+(feat\.?|ft\.?|featuring|&|x|with)\s+).*$", re.I)


# ---------------------------------------------------------------- parsing (pure)

def parse_lrc(text: str) -> list[dict]:
    """[mm:ss.xx] lines -> [{"start": ms, "value"}] in time order. A line may carry several tags."""
    out = []
    for raw in (text or "").splitlines():
        tags = list(_TAG.finditer(raw))
        if not tags or tags[0].start() != 0:
            continue
        value = raw[tags[-1].end():].strip()
        for t in tags:
            frac = t.group(3) or "0"
            ms = int(t.group(1)) * 60000 + int(t.group(2)) * 1000 + int(frac.ljust(3, "0")[:3])
            out.append({"start": ms, "value": value})
    out.sort(key=lambda l: l["start"])
    return out


def parse_plain(text: str) -> list[dict]:
    lines = [l.rstrip() for l in (text or "").replace("\r\n", "\n").split("\n")]
    while lines and not lines[0].strip():
        lines.pop(0)
    while lines and not lines[-1].strip():
        lines.pop()
    return [{"value": l} for l in lines]


def from_record(rec: dict) -> dict | None:
    """An LRCLIB record -> our answer, or None if it carries no lyrics."""
    if rec.get("instrumental"):
        return {"synced": False, "line": [], "instrumental": True}
    synced = parse_lrc(rec.get("syncedLyrics") or "")
    if synced:
        return {"synced": True, "line": synced, "instrumental": False}
    plain = parse_plain(rec.get("plainLyrics") or "")
    if plain:
        return {"synced": False, "line": plain, "instrumental": False}
    return None


def simple_title(title: str) -> str:
    """'Song (Remastered 2011)' / 'Song - Live at X' -> 'Song'."""
    return _DASH.sub("", _EXTRA.sub("", title or "")).strip() or (title or "").strip()


def main_artist(artist: str) -> str:
    """'A feat. B' / 'A & B' / 'A, B' -> 'A'."""
    return _FEAT.sub("", artist or "").strip() or (artist or "").strip()


def best_match(results: list[dict], duration: int | None) -> dict | None:
    """From a search: records with lyrics, close enough in length; synced ones and the closest length first."""
    good = []
    for r in results or []:
        if not (r.get("syncedLyrics") or r.get("plainLyrics") or r.get("instrumental")):
            continue
        length = r.get("duration")
        off = abs(float(length) - duration) if duration and length else 0.0
        if duration and length and off > LENGTH_SLACK:
            continue
        good.append((0 if r.get("syncedLyrics") else 1, off, r))
    good.sort(key=lambda g: (g[0], g[1]))
    return good[0][2] if good else None


# ---------------------------------------------------------------- LRCLIB

def _get(path: str, params: dict) -> httpx.Response:
    global _last
    with _lock:
        wait = _last + MIN_INTERVAL - time.monotonic()
        if wait > 0:
            time.sleep(wait)
        _last = time.monotonic()
    return httpx.get(f"{API}{path}", params=params, timeout=15,
                     headers={"User-Agent": USER_AGENT, "Accept": "application/json"})


def lookup(title: str, artist: str, album: str, duration: int | None) -> dict | None:
    """The best LRCLIB record for a song, or None. Raises httpx errors when LRCLIB can't be reached."""
    exact = {"track_name": title, "artist_name": artist}
    if album:
        exact["album_name"] = album
    if duration:
        exact["duration"] = duration
    r = _get("/get", exact)
    if r.status_code == 200 and from_record(r.json()):
        return r.json()
    if r.status_code not in (200, 404):
        r.raise_for_status()
    tried = set()
    for t, a in ((title, artist), (simple_title(title), main_artist(artist))):
        if (t, a) in tried or not t:
            continue
        tried.add((t, a))
        r = _get("/search", {"track_name": t, "artist_name": a})
        r.raise_for_status()
        hit = best_match(r.json(), duration)
        if hit:
            return hit
    return None


# ---------------------------------------------------------------- endpoint

def _embedded(song_id: str, auth: dict) -> dict | None:
    try:
        body = navidrome.call("getLyricsBySongId", auth, {"id": song_id})
    except navidrome.NavidromeError:
        return None
    for s in (body.get("lyricsList") or {}).get("structuredLyrics") or []:
        lines = [l for l in s.get("line") or [] if l.get("value") is not None]
        if any((l.get("value") or "").strip() for l in lines):
            return {"synced": bool(s.get("synced")), "line": lines, "instrumental": False}
    return None


def _cached(song_id: str) -> dict | None:
    with db.conn() as c:
        row = c.execute("SELECT source, synced, instrumental, lines, fetched_at FROM song_lyrics WHERE song_id = %s",
                        (song_id,)).fetchone()
    if not row:
        return None
    if row["source"] == "none" and row["fetched_at"] < datetime.now(timezone.utc) - timedelta(days=RETRY_DAYS):
        return None
    return {"synced": row["synced"], "line": row["lines"], "source": row["source"], "instrumental": row["instrumental"]}


def _store(song_id: str, found: dict | None, rec: dict | None) -> None:
    with db.conn() as c:
        c.execute("""INSERT INTO song_lyrics (song_id, source, synced, instrumental, lines, lrclib_id, fetched_at)
                     VALUES (%s, %s, %s, %s, %s, %s, now())
                     ON CONFLICT (song_id) DO UPDATE SET source = EXCLUDED.source, synced = EXCLUDED.synced,
                       instrumental = EXCLUDED.instrumental, lines = EXCLUDED.lines,
                       lrclib_id = EXCLUDED.lrclib_id, fetched_at = now()""",
                  (song_id, "lrclib" if found else "none", bool(found and found["synced"]),
                   bool(found and found["instrumental"]), Jsonb(found["line"] if found else []),
                   (rec or {}).get("id") if found else None))


NONE = {"synced": False, "line": [], "source": "none", "instrumental": False}


@router.get("/lyrics/{song_id}", dependencies=[Depends(rate_limit("lyrics", 600, 3600))])
def lyrics(song_id: str, _: Principal = Depends(current_user)):
    if not song_id or len(song_id) > 200:
        raise HTTPException(400, "Bad song id")
    auth = navidrome.service_auth()
    emb = _embedded(song_id, auth)
    if emb:
        return emb | {"source": "embedded"}
    hit = _cached(song_id)
    if hit:
        return hit
    if not appsettings.get("lyrics_online"):
        return NONE
    try:
        song = navidrome.call("getSong", auth, {"id": song_id}).get("song") or {}
    except navidrome.NavidromeError:
        raise HTTPException(404, "No such song")
    title, artist = song.get("title") or "", song.get("artist") or ""
    if not title or not artist:
        return NONE
    try:
        rec = lookup(title, artist, song.get("album") or "", song.get("duration"))
    except (httpx.HTTPError, ValueError) as e:
        log.info("LRCLIB lookup failed: %s", type(e).__name__)
        return NONE                                   # not remembered: tried again next time
    found = from_record(rec) if rec else None
    _store(song_id, found, rec)
    return (found | {"source": "lrclib"}) if found else NONE
