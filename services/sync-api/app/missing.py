"""Missing music: what's not in the library, and where its download stands.

Each Spotify track gets one state, computed only from facts Tune can check:
  in_library        matched to a song that exists in Navidrome (the only playable state)
  needs_review      a possible match exists; the user must approve or reject it
  missing           not on the server, no download yet (Download gets it from Soulseek or YouTube)
  queued            a download is waiting (song sources, see songs.py)
  searching         Soulseek / YouTube is being searched
  downloading       the file is downloading (real progress)
  scanning          the file was saved; waiting for Navidrome to scan it
  imported          a file was saved but couldn't be matched to this song
  unavailable       no source had this song
  failed            the download failed (reason shown)

Downloads are per song (songs.py). Nothing is ever substituted: a track becomes playable only when the
matcher finds that recording among Navidrome's songs. Songs only seen in a Spotify search or album page
(origin 'catalog') aren't listed here unless someone downloads them.
"""
from __future__ import annotations

import logging
from collections import defaultdict

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel

from . import db, matching
from .auth import Principal, current_user, require_admin
from .normalize import clean_artist, clean_title, fold

log = logging.getLogger("missing")
router = APIRouter(prefix="/missing", tags=["missing"])


def album_key(artist: str | None, album: str | None) -> str:
    return f"{clean_artist(artist or '')}|{clean_title(album or '')}"


# ---------------------------------------------------------------- state computation

_ROWS_SQL = """
SELECT st.spotify_id, st.title, st.artist_names, st.album_name, st.album_id, st.duration_ms, st.isrc, st.origin,
       st.mb_release_group_id, st.mb_status, coalesce(st.image_url, sa.image_url) AS image,
       (lk.track_id IS NOT NULL) AS liked, coalesce(tm.status, 'missing') AS match_status, tm.confidence, tm.method,
       tm.duplicate_ids, tm.candidates, (lt.song_id IS NOT NULL) AS local_exists, tm.song_id
FROM spotify_tracks st
LEFT JOIN spotify_albums sa ON sa.spotify_id = st.album_id
LEFT JOIN spotify_liked_tracks lk ON lk.track_id = st.spotify_id
LEFT JOIN track_matches tm ON tm.spotify_id = st.spotify_id
LEFT JOIN library_tracks lt ON lt.song_id = tm.song_id
"""


def _load(include_catalog: bool = False) -> list[dict]:
    where = "" if include_catalog else (" WHERE st.origin <> 'catalog' OR EXISTS "
                                        "(SELECT 1 FROM song_jobs j WHERE j.spotify_id = st.spotify_id)")
    with db.conn() as c:
        return c.execute(_ROWS_SQL + where).fetchall()


def track_state(r: dict) -> tuple[str, str | None]:
    if r["match_status"] == "matched" and r["local_exists"]:
        return "in_library", None
    if r["match_status"] == "ambiguous":
        return "needs_review", "A similar song is in your library. Confirm or reject the match."
    from . import songs
    job = songs.job_for_track(r)
    state = songs.job_state(job) if job else None
    if state:
        return state
    return "missing", "Not on your server yet. Download gets it from Soulseek or YouTube."


def state_fields(r: dict) -> dict:
    """Availability fields for any track row with title/artist_names/album_name, match status and local song."""
    row = {"match_status": r.get("match_status") or r.get("status") or "missing", "spotify_id": r.get("spotify_id"),
           "local_exists": bool(r.get("song_id")), "album_name": r.get("album_name"), "artist_names": r.get("artist_names"),
           "title": r.get("title"), "duration_ms": r.get("duration_ms")}
    st, detail = track_state(row)
    from . import songs
    job = songs.job_for_track(row)
    return {"state": st, "detail": detail, "albumKey": album_key((r.get("artist_names") or [""])[0], r.get("album_name")),
            "songJobId": job["id"] if job else None,
            "progress": job["progress"] if job and st == "downloading" else None}


def _track_out(r: dict, state: str, detail: str | None) -> dict:
    return {"spotifyId": r["spotify_id"], "title": r["title"], "artists": r["artist_names"] or [],
            "album": r["album_name"], "spotifyAlbumId": r["album_id"], "image": r["image"], "durationMs": r["duration_ms"],
            "isrc": r["isrc"], "liked": bool(r["liked"]), "origin": r["origin"], "state": state, "detail": detail,
            "playable": state == "in_library", "confidence": r["confidence"], "method": r["method"],
            "duplicates": len(r["duplicate_ids"] or []), "candidates": r["candidates"] or [],
            "songId": r["song_id"] if state in ("in_library", "needs_review") else None,
            "albumKey": album_key((r["artist_names"] or [""])[0], r["album_name"])}


STATES = ("in_library", "needs_review", "missing", "queued", "searching", "downloading", "scanning", "imported",
          "unavailable", "failed")


# ---------------------------------------------------------------- read endpoints

@router.get("/summary")
def summary(_: Principal = Depends(current_user)):
    rows = _load()
    counts = {s: 0 for s in STATES}
    for r in rows:
        counts[track_state(r)[0]] += 1
    counts["not_checked"] = counts["missing"]        # older apps read this name
    with db.conn() as c:
        extra = c.execute("""SELECT
            (SELECT count(*) FROM track_matches WHERE cardinality(duplicate_ids) > 0) AS with_duplicates,
            (SELECT count(*) FROM library_tracks) AS library_songs""").fetchone()
        run = c.execute("SELECT trigger, started_at, finished_at, status, stats FROM match_runs ORDER BY id DESC LIMIT 1").fetchone()
    missing_albums = {album_key((r["artist_names"] or [""])[0], r["album_name"]) for r in rows
                      if r["album_name"] and not (r["match_status"] == "matched" and r["local_exists"])}
    return {"tracks": len(rows), "states": counts, "matched": counts["in_library"],
            "missing": len(rows) - counts["in_library"], "duplicates": extra["with_duplicates"],
            "librarySongs": extra["library_songs"], "missingAlbums": len(missing_albums), "lastMatch": run,
            "source": "Soulseek and YouTube"}


@router.get("/tracks")
def tracks(state: str | None = Query(None), q: str | None = None, liked: bool = False, playlist: str | None = None,
           album: str | None = None, only_missing: bool = False, limit: int = Query(100, ge=1, le=500),
           offset: int = Query(0, ge=0), _: Principal = Depends(current_user)):
    rows = _load()
    if playlist:
        with db.conn() as c:
            order = {r["track_id"]: r["position"] for r in c.execute(
                "SELECT track_id, position FROM spotify_playlist_tracks WHERE playlist_id = %s", (playlist,))}
        rows = sorted([r for r in rows if r["spotify_id"] in order], key=lambda r: order[r["spotify_id"]])
    words = fold(q or "").split()
    out = []
    for r in rows:
        st, detail = track_state(r)
        if state and st != state:
            continue
        if only_missing and st == "in_library":
            continue
        if liked and not r["liked"]:
            continue
        if album and album_key((r["artist_names"] or [""])[0], r["album_name"]) != album:
            continue
        if words:
            text = fold(" ".join([r["title"], *(r["artist_names"] or []), r["album_name"] or ""]))
            if not all(w in text for w in words):
                continue
        out.append(_track_out(r, st, detail))
    if not playlist:
        out.sort(key=lambda t: (not t["liked"], fold(t["artists"][0] if t["artists"] else ""), fold(t["album"] or ""), fold(t["title"])))
    return {"total": len(out), "items": out[offset:offset + limit]}


def _grouped(by: str):
    groups: dict[str, dict] = {}
    for r in _load():
        st, _ = track_state(r)
        artist = (r["artist_names"] or ["Unknown artist"])[0]
        key = album_key(artist, r["album_name"]) if by == "album" else clean_artist(artist)
        g = groups.setdefault(key, {"key": key, "artist": artist, "album": r["album_name"] if by == "album" else None,
                                    "spotifyAlbumId": r["album_id"] if by == "album" else None,
                                    "image": r["image"], "tracks": 0, "missing": 0, "states": defaultdict(int),
                                    "albums": set(), "liked": 0})
        g["tracks"] += 1
        g["states"][st] += 1
        g["liked"] += int(bool(r["liked"]))
        g["albums"].add(r["album_name"] or "")
        if st != "in_library":
            g["missing"] += 1
        if not g["image"] and r["image"]:
            g["image"] = r["image"]
    out = []
    for g in groups.values():
        states = dict(g.pop("states"))
        albums = g.pop("albums")
        if by != "album":
            g["albumCount"] = len(albums)
        g["states"] = states
        g["state"] = max(states, key=lambda s: (s != "in_library", states[s])) if states else "missing"
        out.append(g)
    return out


@router.get("/albums")
def albums(state: str | None = None, q: str | None = None, only_missing: bool = True,
           limit: int = Query(100, ge=1, le=500), offset: int = Query(0, ge=0), _: Principal = Depends(current_user)):
    out = _grouped("album")
    words = fold(q or "").split()
    out = [g for g in out if (not only_missing or g["missing"]) and (not state or g["states"].get(state))
           and all(w in fold(f"{g['artist']} {g['album'] or ''}") for w in words)]
    out.sort(key=lambda g: (-g["liked"], -g["missing"], fold(g["artist"])))
    return {"total": len(out), "items": out[offset:offset + limit]}


@router.get("/artists")
def artists(q: str | None = None, only_missing: bool = True, limit: int = Query(100, ge=1, le=500),
            offset: int = Query(0, ge=0), _: Principal = Depends(current_user)):
    out = [g for g in _grouped("artist") if not only_missing or g["missing"]]
    words = fold(q or "").split()
    out = [g for g in out if all(w in fold(g["artist"]) for w in words)]
    out.sort(key=lambda g: (-g["missing"], fold(g["artist"])))
    return {"total": len(out), "items": out[offset:offset + limit]}


# ---------------------------------------------------------------- decisions (ambiguous matches)

class Decision(BaseModel):
    songId: str
    decision: str          # approve | reject


@router.post("/tracks/{spotify_id}/decision")
def decide(spotify_id: str, body: Decision, user: Principal = Depends(require_admin)):
    if body.decision not in ("approve", "reject"):
        raise HTTPException(422, "decision must be approve or reject")
    with db.conn() as c:
        if not c.execute("SELECT 1 FROM library_tracks WHERE song_id = %s", (body.songId,)).fetchone():
            raise HTTPException(404, "That song is not in the library")
        if not c.execute("SELECT 1 FROM spotify_tracks WHERE spotify_id = %s", (spotify_id,)).fetchone():
            raise HTTPException(404, "Unknown track")
        if body.decision == "approve":
            c.execute("DELETE FROM match_decisions WHERE spotify_id = %s AND decision = 'approved'", (spotify_id,))
        c.execute("""INSERT INTO match_decisions (spotify_id, song_id, decision, decided_by) VALUES (%s,%s,%s,%s)
                     ON CONFLICT (spotify_id, song_id) DO UPDATE SET decision = EXCLUDED.decision,
                     decided_by = EXCLUDED.decided_by, decided_at = now()""",
                  (spotify_id, body.songId, "approved" if body.decision == "approve" else "rejected", user.username))
    started = matching.trigger("decision")
    return {"saved": True, "rematching": started}
