"""MusicBrainz identifiers for Spotify tracks, looked up by ISRC.

Gives each track its MusicBrainz recording ids (used by matching: files tagged with a recording id,
e.g. by Picard or beets, match on it) and its release group / artist ids.
MusicBrainz allows about one request per second; this runs in the background in small batches.
Only public identifiers (ISRCs) are sent. Tracks without an ISRC are marked "no_isrc".
"""
from __future__ import annotations

import logging
import threading
import time

import httpx

from . import db
from .normalize import fold

log = logging.getLogger("musicbrainz")

API = "https://musicbrainz.org/ws/2"
USER_AGENT = "TuneSync/1.0 (self-hosted music library sync)"
MIN_INTERVAL = 1.1
RECHECK_DAYS = 30
_lock = threading.Lock()
_last = 0.0


def _get(path: str, params: dict) -> httpx.Response:
    global _last
    wait = _last + MIN_INTERVAL - time.monotonic()
    if wait > 0:
        time.sleep(wait)
    _last = time.monotonic()
    return httpx.get(f"{API}{path}", params=params | {"fmt": "json"}, timeout=20,
                     headers={"User-Agent": USER_AGENT, "Accept": "application/json"})


def pick_ids(recordings: list[dict], album: str | None) -> dict:
    """From an ISRC lookup: all recording ids, plus the release group/artist best matching the Spotify album."""
    rec_ids = [r["id"] for r in recordings if r.get("id")]
    best_rg, best_artist, best_score = None, None, -1
    want = fold(album or "")
    for r in recordings:
        credits = r.get("artist-credit") or []
        artist_id = ((credits[0] if credits else {}).get("artist") or {}).get("id")
        for rel in r.get("releases") or []:
            rg = rel.get("release-group") or {}
            if not rg.get("id"):
                continue
            title = fold(rel.get("title") or rg.get("title") or "")
            score = (3 if want and title == want else 0) + (1 if rg.get("primary-type") == "Album" else 0) \
                + (1 if rel.get("status") == "Official" else 0)
            if score > best_score:
                best_rg, best_artist, best_score = rg["id"], artist_id, score
        if best_artist is None:
            best_artist = artist_id
    return {"recordings": rec_ids, "release_group": best_rg, "artist": best_artist}


def lookup_batch(limit: int = 40) -> dict:
    """Looks up the next tracks that need MusicBrainz ids. Returns counts."""
    if not _lock.acquire(blocking=False):
        return {"running": True}
    stats = {"found": 0, "not_found": 0, "error": 0, "no_isrc": 0}
    try:
        with db.conn() as c:
            c.execute("""UPDATE spotify_tracks SET mb_status = 'no_isrc', mb_checked_at = now()
                         WHERE isrc IS NULL AND mb_status IS NULL""")
            rows = c.execute("""SELECT spotify_id, isrc, album_name FROM spotify_tracks
                                WHERE isrc IS NOT NULL AND (mb_checked_at IS NULL
                                   OR (mb_status = 'error' AND mb_checked_at < now() - interval '1 hour')
                                   OR mb_checked_at < now() - make_interval(days => %s))
                                ORDER BY mb_checked_at NULLS FIRST LIMIT %s""", (RECHECK_DAYS, limit)).fetchall()
        for r in rows:
            try:
                # The search API returns release groups in one call (the /isrc lookup can't include them).
                resp = _get("/recording", {"query": f"isrc:{r['isrc']}", "limit": 10})
                if resp.status_code == 503:            # throttled: stop this batch, try later
                    stats["error"] += 1
                    break
                resp.raise_for_status()
                recs = [x for x in resp.json().get("recordings") or []
                        if r["isrc"].upper() in [i.upper() for i in x.get("isrcs") or []]]   # exact ISRC only
                ids = pick_ids(recs, r["album_name"])
                status = "found" if ids["recordings"] else "not_found"
            except (httpx.HTTPError, ValueError) as e:
                log.warning("musicbrainz lookup failed: %s", type(e).__name__)
                status, ids = "error", None
            with db.conn() as c:
                if ids is None:
                    c.execute("UPDATE spotify_tracks SET mb_status = 'error', mb_checked_at = now() WHERE spotify_id = %s",
                              (r["spotify_id"],))
                else:
                    c.execute("""UPDATE spotify_tracks SET mb_recording_ids = %s, mb_release_group_id = %s, mb_artist_id = %s,
                                 mb_status = %s, mb_checked_at = now() WHERE spotify_id = %s""",
                              (ids["recordings"], ids["release_group"], ids["artist"], status, r["spotify_id"]))
            stats[status] += 1
        return stats
    finally:
        _lock.release()


def progress() -> dict:
    with db.conn() as c:
        return c.execute("""SELECT count(*) AS total,
                                   count(*) FILTER (WHERE mb_status = 'found') AS found,
                                   count(*) FILTER (WHERE mb_status = 'not_found') AS not_found,
                                   count(*) FILTER (WHERE mb_status = 'no_isrc') AS no_isrc,
                                   count(*) FILTER (WHERE mb_status IS NULL OR mb_status = 'error') AS pending
                            FROM spotify_tracks""").fetchone()
