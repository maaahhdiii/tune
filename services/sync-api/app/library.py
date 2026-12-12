"""Tune's view of the Spotify mirror joined with the local library.

Every endpoint needs an authenticated user (auth.py). Things a user owns in Navidrome
(playlists, stars) are created with *their* credentials; re-running matching needs an admin.
A Spotify item is only reported as playable when it matched a song that exists in Navidrome.
"""
from __future__ import annotations

import logging
import unicodedata
from difflib import SequenceMatcher

from fastapi import APIRouter, Depends, HTTPException, Query

from . import catalog, db, matching, navidrome
from .auth import Principal, current_user, rate_limit, require_admin
from .normalize import album_title_key, clean_artist, clean_title, fold, plain_text

log = logging.getLogger("library")
router = APIRouter(prefix="/library", tags=["library"])


async def user_auth(user: Principal = Depends(current_user)) -> dict:
    """The caller's Navidrome credentials (u, t, s), for acting as them in Navidrome."""
    return user.subsonic


# ---------------------------------------------------------------- shaping

_TRACK_SQL = """
SELECT st.spotify_id, st.title, st.artist_names, st.artist_ids, st.album_name, st.album_id AS spotify_album_id, st.duration_ms,
       st.isrc, coalesce(st.image_url, sa.image_url) AS image, st.track_number, st.disc_number,
       (lk.track_id IS NOT NULL) AS liked,
       coalesce(tm.status, 'unmatched') AS status, tm.confidence, tm.method, tm.duplicate_ids, tm.candidates,
       lt.song_id, lt.title AS l_title, lt.artist AS l_artist, lt.album AS l_album, lt.album_id AS l_album_id,
       lt.artist_id AS l_artist_id, lt.cover_art AS l_cover, lt.duration_s AS l_duration, lt.track AS l_track,
       lt.year AS l_year
FROM spotify_tracks st
LEFT JOIN spotify_albums sa ON sa.spotify_id = st.album_id
LEFT JOIN spotify_liked_tracks lk ON lk.track_id = st.spotify_id
LEFT JOIN track_matches tm ON tm.spotify_id = st.spotify_id
LEFT JOIN library_tracks lt ON lt.song_id = tm.song_id
"""


def _track_out(r: dict) -> dict:
    status = r["status"]
    # Only "matched" with an existing local song is playable; ambiguous is a suggestion only.
    local = None
    if r.get("song_id"):
        local = {"id": r["song_id"], "title": r["l_title"], "artist": r["l_artist"], "album": r["l_album"],
                 "albumId": r["l_album_id"], "artistId": r["l_artist_id"], "coverArt": r["l_cover"],
                 "duration": r["l_duration"], "track": r["l_track"], "year": r["l_year"]}
    from .missing import state_fields
    return state_fields(r) | {
        "spotifyId": r["spotify_id"], "title": r["title"], "artists": r["artist_names"] or [],
        "artistIds": r.get("artist_ids") or [], "trackNumber": r.get("track_number"), "discNumber": r.get("disc_number"),
        "album": r["album_name"], "spotifyAlbumId": r["spotify_album_id"], "durationMs": r["duration_ms"],
        "isrc": r["isrc"], "image": r["image"], "liked": bool(r["liked"]),
        "status": status, "playable": status == "matched" and local is not None,
        "confidence": r["confidence"], "method": r["method"],
        "duplicates": len(r["duplicate_ids"] or []),
        "candidates": (r.get("candidates") or []) if status == "ambiguous" else [],
        "local": local if status in ("matched", "ambiguous") else None,
    }


def song_key(t: dict) -> tuple:
    """One song, whatever the release: "X", "X - Remastered 2011", "X (feat. Y)" by the same main artist."""
    return (clean_title(t["title"]) or fold(t["title"]), clean_artist((t["artists"] or [""])[0]))


def dedupe_tracks(tracks: list[dict]) -> list[dict]:
    """Spotify often has the same song several times (single, album, remaster, explicit and clean).
    Keep one per song, where the first one was, preferring the playable, then the liked, version."""
    best: dict[tuple, int] = {}
    out: list[dict] = []
    for t in tracks:
        key = song_key(t)
        rank = (t["playable"], t["liked"])
        if key in best:
            i = best[key]
            if rank > (out[i]["playable"], out[i]["liked"]):
                out[i] = t
            continue
        best[key] = len(out)
        out.append(t)
    return out


def dedupe_albums(albums: list[dict]) -> list[dict]:
    """One card per album name: "X", "X (Deluxe)", "X - Single", explicit/clean releases, and other artists'
    albums called the same, show once. Keeps the first (Spotify's best) unless a later one has songs you can play."""
    best: dict[str, int] = {}
    out: list[dict] = []
    for a in albums:
        key = album_title_key(a["name"]) or fold(a["name"])
        if key in best:
            i = best[key]
            if a["playableTracks"] > out[i]["playableTracks"]:
                out[i] = a
            continue
        best[key] = len(out)
        out.append(a)
    return out


def _main_artists(tracks: list[dict]) -> list[str]:
    """Spotify ids of the main artist of each track, in order, once."""
    if not tracks:
        return []
    with db.conn() as c:
        rows = {r["spotify_id"]: r["artist_ids"] for r in c.execute(
            "SELECT spotify_id, artist_ids FROM spotify_tracks WHERE spotify_id = ANY(%s)",
            ([t["spotifyId"] for t in tracks],)).fetchall()}
    return list(dict.fromkeys(rows[t["spotifyId"]][0] for t in tracks if rows.get(t["spotifyId"])))


def _other_script(text: str) -> bool:
    """Japanese, Arabic, Cyrillic... Spotify may have matched a transliteration we can't check."""
    return any(ch.isalpha() and not unicodedata.name(ch, "LATIN").startswith("LATIN") for ch in text)


_STOP = {"the", "and", "feat", "with", "for", "von", "les", "des", "del", "los", "las", "une", "the"}


def _word_hit(w: str, parts: list[str]) -> bool:
    """A word of the result starts with w ("ado" -> "adore"), or is w misspelled (same length, give or take one)."""
    for p in parts:
        if p.startswith(w):
            return True
        if len(w) >= 4 and abs(len(p) - len(w)) <= 1 and SequenceMatcher(None, w, p).ratio() >= 0.8:
            return True
    return False


def relevant(q: str, *texts: str | None, rank: int = 0, any_word: bool = False) -> bool:
    """Spotify pads small result pages with popular songs that have nothing to do with the query. A result is
    kept when its title, artists or album have the query's words: one is enough for a one- or two-word
    query, half of them for longer ones. Results in another script (Japanese, Arabic...) can't be checked
    (Spotify may have matched a transliteration): they're kept when Spotify ranks them in its top 3."""
    words = fold(q).split()
    sig = [w for w in words if len(w) >= 3 and w not in _STOP] or words
    if not sig:
        return True
    text = " ".join(t for t in texts if t)
    parts = fold(text).split()
    hits = sum(1 for w in sig if _word_hit(w, parts))
    need = 1 if any_word or len(sig) <= 2 else (len(sig) + 1) // 2
    if hits >= need:
        return True
    return rank < 3 and _other_script(text)


def only_relevant(q: str, items: list[dict], texts) -> list[dict]:
    kept = [i for n, i in enumerate(items) if relevant(q, *texts(i), rank=n)]
    return kept or items  # never filter everything away: then Spotify knows better than the words


def dedupe_artists(artists: list[dict]) -> list[dict]:
    seen: set[str] = set()
    out = []
    for a in artists:
        k = fold(a["name"])
        if k not in seen:
            seen.add(k)
            out.append(a)
    return out


def _search_ids(kind: str, q: str, limit: int, offset: int) -> list[str]:
    """Ids of Spotify items whose folded text contains every query word; falls back to fuzzy word similarity."""
    words = [w for w in fold(q).split() if w]
    if not words:
        return []
    likes = [f"%{w}%" for w in words]
    folded = " ".join(words)
    with db.conn() as c:
        rows = c.execute("""
            SELECT spotify_id FROM spotify_search
            WHERE kind = %(kind)s AND (text LIKE ALL(%(likes)s) OR word_similarity(%(q)s, text) >= 0.55)
            ORDER BY (text LIKE ALL(%(likes)s)) DESC,
                     (text LIKE %(prefix)s) DESC,
                     word_similarity(%(q)s, text) DESC, spotify_id
            LIMIT %(limit)s OFFSET %(offset)s""",
            {"kind": kind, "likes": likes, "q": folded, "prefix": folded + "%", "limit": limit, "offset": offset}).fetchall()
    return [r["spotify_id"] for r in rows]


def _tracks_by_ids(ids: list[str]) -> list[dict]:
    if not ids:
        return []
    with db.conn() as c:
        rows = c.execute(_TRACK_SQL + " WHERE st.spotify_id = ANY(%s)", (ids,)).fetchall()
    order = {i: n for n, i in enumerate(ids)}
    return [_track_out(r) for r in sorted(rows, key=lambda r: order[r["spotify_id"]])]


def _albums_by_ids(ids: list[str]) -> list[dict]:
    if not ids:
        return []
    with db.conn() as c:
        rows = c.execute("""
            SELECT a.spotify_id, a.name, a.artist_names, a.image_url, a.saved, a.release_date, a.total_tracks, a.album_type,
                   count(st.spotify_id) AS known,
                   count(st.spotify_id) FILTER (WHERE tm.status = 'matched' AND lt.song_id IS NOT NULL) AS playable
            FROM spotify_albums a
            LEFT JOIN spotify_tracks st ON st.album_id = a.spotify_id
            LEFT JOIN track_matches tm ON tm.spotify_id = st.spotify_id
            LEFT JOIN library_tracks lt ON lt.song_id = tm.song_id
            WHERE a.spotify_id = ANY(%s) GROUP BY a.spotify_id""", (ids,)).fetchall()
        out = []
        for r in rows:
            local = _local_album(c, r["name"], r["artist_names"] or [])
            out.append({"spotifyId": r["spotify_id"], "name": r["name"], "artists": r["artist_names"] or [],
                        "image": r["image_url"], "saved": r["saved"], "year": (r["release_date"] or "")[:4] or None,
                        "releaseDate": r["release_date"], "albumType": r["album_type"],
                        "totalTracks": r["total_tracks"], "local": local,
                        "knownTracks": r["known"], "playableTracks": r["playable"]})
    order = {i: n for n, i in enumerate(ids)}
    return sorted(out, key=lambda a: order[a["spotifyId"]])


def _local_album(c, name: str, artists: list[str]) -> dict | None:
    from .normalize import clean_artist
    keys = [clean_artist(a) for a in artists]
    r = c.execute("""SELECT album_id, album, max(cover_art) AS cover, count(*) AS tracks FROM library_tracks
                     WHERE album_key = %s AND artist_keys && %s GROUP BY album_id, album LIMIT 1""",
                  (fold(name), keys)).fetchone()
    return {"id": r["album_id"], "name": r["album"], "coverArt": r["cover"], "tracks": r["tracks"]} if r else None


def _artists_by_ids(ids: list[str]) -> list[dict]:
    if not ids:
        return []
    from .normalize import clean_artist
    with db.conn() as c:
        rows = c.execute("SELECT spotify_id, name, image_url, followed, genres FROM spotify_artists WHERE spotify_id = ANY(%s)", (ids,)).fetchall()
        out = []
        for r in rows:
            loc = c.execute("""SELECT artist_id, artist, count(*) AS tracks FROM library_tracks WHERE %s = ANY(artist_keys)
                               GROUP BY artist_id, artist ORDER BY count(*) DESC LIMIT 1""", (clean_artist(r["name"]),)).fetchone()
            out.append({"spotifyId": r["spotify_id"], "name": r["name"], "image": r["image_url"], "followed": r["followed"],
                        "genres": r["genres"] or [],
                        "local": {"id": loc["artist_id"], "name": loc["artist"], "tracks": loc["tracks"]} if loc else None})
    order = {i: n for n, i in enumerate(ids)}
    return sorted(out, key=lambda a: order[a["spotifyId"]])


_PLAYLIST_SQL = """
SELECT p.spotify_id, p.name, p.description, p.owner_name, p.image_url, p.total_items, p.contents_available,
       p.source, p.contents_status, p.contents_error, p.contents_checked_at, p.skipped_items,
       count(pt.track_id) AS stored,
       count(pt.track_id) FILTER (WHERE tm.status = 'matched') AS matched,
       count(pt.track_id) FILTER (WHERE tm.status = 'matched' AND lt.song_id IS NOT NULL) AS playable,
       count(pt.track_id) FILTER (WHERE tm.status = 'ambiguous') AS ambiguous,
       count(pt.track_id) FILTER (WHERE coalesce(tm.status, 'missing') = 'missing') AS missing,
       max(pi.navidrome_playlist_id) AS imported_id, max(pi.imported_at) AS imported_at
FROM spotify_playlists p
LEFT JOIN spotify_playlist_tracks pt ON pt.playlist_id = p.spotify_id
LEFT JOIN track_matches tm ON tm.spotify_id = pt.track_id
LEFT JOIN library_tracks lt ON lt.song_id = tm.song_id
LEFT JOIN playlist_imports pi ON pi.spotify_playlist_id = p.spotify_id AND pi.navidrome_user = %(user)s
WHERE NOT p.deleted {where}
GROUP BY p.spotify_id
"""


def _playlist_out(r: dict) -> dict:
    return {"spotifyId": r["spotify_id"], "name": r["name"], "description": plain_text(r["description"]), "owner": r["owner_name"],
            "image": r["image_url"], "total": r["total_items"], "contentsAvailable": r["contents_available"],
            "stored": r["stored"], "matched": r["matched"], "playable": r["playable"], "ambiguous": r["ambiguous"], "missing": r["missing"],
            "importedPlaylistId": r["imported_id"],
            "importedAt": r["imported_at"].isoformat() if r["imported_at"] else None,
            # where the playlist came from (library | link | file) and whether its songs could be read, with the reason
            "source": r["source"], "contentsStatus": r["contents_status"], "contentsReason": r["contents_error"],
            "skipped": r["skipped_items"] or 0,
            "checkedAt": r["contents_checked_at"].isoformat() if r["contents_checked_at"] else None}


def _playlists_by_ids(ids: list[str], user: str) -> list[dict]:
    if not ids:
        return []
    with db.conn() as c:
        rows = c.execute(_PLAYLIST_SQL.format(where="AND p.spotify_id = ANY(%(ids)s)"), {"ids": ids, "user": user}).fetchall()
    order = {i: n for n, i in enumerate(ids)}
    return [_playlist_out(r) for r in sorted(rows, key=lambda r: order[r["spotify_id"]])]


# ---------------------------------------------------------------- endpoints

def _merge_ids(first: list[str], then: list[str]) -> list[str]:
    return list(dict.fromkeys([*first, *then]))


@router.get("/search")
def search(q: str = Query(..., min_length=1, max_length=100), limit: int = Query(20, ge=1, le=50),
           offset: int = Query(0, ge=0), auth: dict = Depends(user_auth)):
    """Searches the whole Spotify catalog, like Spotify, in Spotify's order. Every track says whether it
    plays now (you have it); the rest can be downloaded (POST /songs/requests). The same song or album
    released several times is shown once. Only when Spotify can't be searched does this fall back to your
    library. Paging: pass the previous answer's "next" as offset."""
    error = None
    if catalog.connected():
        try:
            cat = catalog.search(q, offset=offset, pages=max(1, min(5, -(-limit // catalog.SEARCH_PAGE))))
            tracks = dedupe_tracks(only_relevant(q, _tracks_by_ids(cat["tracks"]),
                                                 lambda t: (t["title"], " ".join(t["artists"] or []), t.get("album"))))
            first = offset == 0
            albums = only_relevant(q, _albums_by_ids(cat["albums"]), lambda a: (a["name"], " ".join(a["artists"] or [])))
            # the artists of the best songs first (Gorillaz for "feel good inc", Ado for "usseewa"; Spotify's
            # own artist results often miss them), then Spotify's artists named like a query word
            singers = _main_artists(tracks[:3]) if first else []
            catalog.ensure_artists(singers)
            artists = [a for n, a in enumerate(_artists_by_ids(cat["artists"]))
                       if relevant(q, a["name"], rank=n, any_word=True)]
            artists = _artists_by_ids(singers) + artists
            return {
                "query": q, "tracks": tracks,
                "albums": dedupe_albums(albums) if first else [],
                "artists": dedupe_artists(artists) if first else [],
                # people's playlists named like the query (Spotify pads these with loose matches too)
                "playlists": [x for n, x in enumerate(cat.get("playlists") or [])
                              if relevant(q, x["name"], x["owner"], rank=n, any_word=True)] if first else [],
                "catalog": True, "catalogError": None,
                "topTrackId": tracks[0]["spotifyId"] if first and tracks else None,
                "next": cat["next"],
            }
        except catalog.CatalogError as e:
            error = str(e)
        except Exception:  # noqa: BLE001 - fall back to the library
            log.exception("catalog search failed")
            error = "Spotify search failed"
    else:
        error = "Spotify isn't connected"
    # fallback: songs, albums and artists you have from Spotify
    ids = _search_ids("track", q, limit, offset)
    tracks = dedupe_tracks(_tracks_by_ids(ids))
    first = offset == 0
    return {
        "query": q, "tracks": tracks,
        "albums": dedupe_albums(_albums_by_ids(_search_ids("album", q, 10, 0))) if first else [],
        "artists": dedupe_artists(_artists_by_ids(_search_ids("artist", q, 10, 0))) if first else [],
        "playlists": [], "catalog": False, "catalogError": error,
        "topTrackId": tracks[0]["spotifyId"] if first and tracks else None,
        "next": offset + limit if len(ids) >= limit else None,
    }


@router.get("/summary")
def summary(auth: dict = Depends(user_auth)):
    with db.conn() as c:
        counts = c.execute("""SELECT
            (SELECT count(*) FROM spotify_tracks) AS spotify_tracks,
            (SELECT count(*) FROM track_matches WHERE status = 'matched') AS matched,
            (SELECT count(*) FROM track_matches WHERE status = 'ambiguous') AS ambiguous,
            (SELECT count(*) FROM track_matches WHERE status = 'missing') AS missing,
            (SELECT count(*) FROM track_matches WHERE cardinality(duplicate_ids) > 0) AS with_duplicates,
            (SELECT count(*) FROM library_tracks) AS library_songs,
            (SELECT count(*) FROM spotify_liked_tracks) AS liked,
            (SELECT count(*) FROM spotify_liked_tracks lk JOIN track_matches tm ON tm.spotify_id = lk.track_id
               WHERE tm.status = 'matched') AS liked_matched""").fetchone()
        run = c.execute("SELECT id, trigger, started_at, finished_at, status, stats, error FROM match_runs ORDER BY id DESC LIMIT 1").fetchone()
    return {"counts": counts, "lastRun": run, "running": matching.is_running(),
            "serviceAccount": navidrome.service_configured()}


@router.post("/match", dependencies=[Depends(rate_limit("match", 12, 3600))])
def match_now(_: Principal = Depends(require_admin)):
    if not navidrome.service_configured():
        raise HTTPException(503, "Matching needs NAVIDROME_USER/NAVIDROME_PASSWORD on the server")
    return {"started": matching.trigger("manual")}


@router.get("/tracks")
def tracks(status: str = Query("missing", pattern="^(missing|ambiguous|matched|all)$"), q: str | None = None,
           liked: bool = False, limit: int = Query(50, ge=1, le=200), offset: int = Query(0, ge=0),
           _: dict = Depends(user_auth)):
    """Spotify tracks by match status (the missing-tracks report)."""
    where, params = [], []
    if status != "all":
        where.append("coalesce(tm.status, 'missing') = %s")
        params.append(status)
    if liked:
        where.append("lk.track_id IS NOT NULL")
    if q:
        ids = _search_ids("track", q, 500, 0)
        where.append("st.spotify_id = ANY(%s)")
        params.append(ids)
    sql = _TRACK_SQL + (" WHERE " + " AND ".join(where) if where else "") + \
        " ORDER BY (lk.track_id IS NOT NULL) DESC, st.artist_names[1], st.album_name, st.track_number LIMIT %s OFFSET %s"
    with db.conn() as c:
        rows = c.execute(sql, (*params, limit, offset)).fetchall()
    return [_track_out(r) for r in rows]


@router.get("/spotify/playlists")
def spotify_playlists(auth: dict = Depends(user_auth)):
    with db.conn() as c:
        rows = c.execute(_PLAYLIST_SQL.format(where="") + " ORDER BY p.library_position NULLS LAST, lower(p.name)",
                         {"user": auth["u"]}).fetchall()
    return [_playlist_out(r) for r in rows]


@router.get("/spotify/playlists/{playlist_id}")
def spotify_playlist(playlist_id: str, auth: dict = Depends(user_auth)):
    with db.conn() as c:
        p = c.execute(_PLAYLIST_SQL.format(where="AND p.spotify_id = %(id)s"), {"id": playlist_id, "user": auth["u"]}).fetchone()
        if not p:
            return _catalog_playlist(playlist_id)
        rows = c.execute(_TRACK_SQL.replace("FROM spotify_tracks st", "FROM spotify_playlist_tracks pt JOIN spotify_tracks st ON st.spotify_id = pt.track_id")
                         + " WHERE pt.playlist_id = %s ORDER BY pt.position", (playlist_id,)).fetchall()
    return _playlist_out(p) | {"tracks": [_track_out(r) for r in rows]}


def _catalog_playlist(playlist_id: str) -> dict:
    """Someone else's public playlist (found with search): read from Spotify, not stored in your library."""
    if not catalog.connected():
        raise HTTPException(404, "Playlist not found")
    try:
        cp = catalog.playlist(playlist_id)
    except catalog.CatalogError as e:
        raise HTTPException(404, str(e))
    tracks = _tracks_by_ids(cp["tracks"])
    count = lambda pred: sum(1 for t in tracks if pred(t))  # noqa: E731
    notes = [f"{cp['skipped']} item(s) aren't songs Tune can get (podcast episodes, local files)." if cp["skipped"] else None,
             "Spotify sent only part of this playlist; open it again later for the rest." if cp["partial"] else None]
    return {k: v for k, v in cp.items() if k not in ("tracks", "partial")} | {
        "stored": len(tracks), "matched": count(lambda t: t["status"] == "matched"),
        "playable": count(lambda t: t["playable"]), "ambiguous": count(lambda t: t["status"] == "ambiguous"),
        "missing": count(lambda t: t["status"] not in ("matched", "ambiguous")), "importedPlaylistId": None, "importedAt": None,
        "contentsStatus": "partial" if cp["skipped"] or cp["partial"] else ("ok" if tracks else "empty"),
        "contentsReason": " ".join(n for n in notes if n) or None, "checkedAt": None, "tracks": tracks}


@router.get("/spotify/albums")
def spotify_albums(_: dict = Depends(user_auth)):
    with db.conn() as c:
        ids = [r["spotify_id"] for r in c.execute("SELECT spotify_id FROM spotify_albums WHERE saved ORDER BY saved_at DESC NULLS LAST")]
    return _albums_by_ids(ids)


@router.get("/spotify/artists")
def spotify_artists(_: dict = Depends(user_auth)):
    with db.conn() as c:
        ids = [r["spotify_id"] for r in c.execute("SELECT spotify_id FROM spotify_artists WHERE followed ORDER BY lower(name)")]
    return _artists_by_ids(ids)


_LIKED_COUNTS = """
SELECT count(*) AS total, count(*) FILTER (WHERE tm.status = 'matched' AND lt.song_id IS NOT NULL) AS playable
FROM spotify_liked_tracks lk
LEFT JOIN track_matches tm ON tm.spotify_id = lk.track_id
LEFT JOIN library_tracks lt ON lt.song_id = tm.song_id"""


@router.get("/spotify/liked")
def spotify_liked(limit: int = Query(100, ge=1, le=500), offset: int = Query(0, ge=0), _: dict = Depends(user_auth)):
    """Liked songs, newest first (Spotify's order), every one of them, playable or not."""
    with db.conn() as c:
        n = c.execute(_LIKED_COUNTS).fetchone()
        rows = c.execute(_TRACK_SQL + " WHERE lk.track_id IS NOT NULL ORDER BY lk.added_at DESC, st.spotify_id LIMIT %s OFFSET %s",
                         (limit, offset)).fetchall()
    return {"total": n["total"], "playable": n["playable"], "items": [_track_out(r) for r in rows]}


@router.get("/spotify/albums/{album_id}")
def spotify_album(album_id: str, _: dict = Depends(user_auth)):
    """An album with all its tracks (fetched from Spotify when needed), in disc/track order, with availability."""
    if catalog.connected() and not album_id.startswith("file:"):
        catalog.ensure_album(album_id)
    albums = _albums_by_ids([album_id])
    if not albums:
        raise HTTPException(404, "Album not found")
    with db.conn() as c:
        rows = c.execute(_TRACK_SQL + " WHERE st.album_id = %s ORDER BY st.disc_number NULLS LAST, st.track_number NULLS LAST, st.title",
                         (album_id,)).fetchall()
    return albums[0] | {"tracks": [_track_out(r) for r in rows]}


@router.get("/spotify/artists/{artist_id}")
def spotify_artist(artist_id: str, _: dict = Depends(user_auth)):
    """An artist: their songs (liked and playable first, then Spotify's top tracks) and their albums."""
    more_albums = catalog.ensure_artist(artist_id) if catalog.connected() else []
    with db.conn() as c:
        rows = c.execute(_TRACK_SQL + """ WHERE %s = ANY(st.artist_ids)
                         ORDER BY (lk.track_id IS NOT NULL) DESC, (tm.status = 'matched' AND lt.song_id IS NOT NULL) DESC,
                                  st.album_name, st.disc_number NULLS LAST, st.track_number NULLS LAST""", (artist_id,)).fetchall()
        album_ids = list(dict.fromkeys(r["spotify_album_id"] for r in rows if r["spotify_album_id"] and
                                       (r["artist_ids"] or [None])[0] == artist_id))
    found = _artists_by_ids([artist_id])
    if not found and not rows:
        raise HTTPException(404, "Artist not found")
    if found:
        artist = found[0]
    else:
        name = next((r["artist_names"][r["artist_ids"].index(artist_id)] for r in rows
                     if r["artist_ids"] and artist_id in r["artist_ids"] and len(r["artist_names"] or []) > r["artist_ids"].index(artist_id)), "")
        artist = {"spotifyId": artist_id, "name": name, "image": None, "followed": False, "genres": [], "local": None}
    tracks = dedupe_tracks([_track_out(r) for r in rows])
    albums = _albums_by_ids(_merge_ids(album_ids, more_albums))
    albums.sort(key=lambda a: a.get("releaseDate") or "", reverse=True)
    return artist | {"tracks": tracks, "albums": albums}


@router.get("/home")
def home(auth: dict = Depends(user_auth)):
    """Everything the home screen shows, in one request: Spotify library + what's being acquired."""
    with db.conn() as c:
        recent = [r["track_id"] for r in c.execute("""SELECT track_id FROM spotify_recent_plays GROUP BY track_id
                                                       ORDER BY max(played_at) DESC LIMIT 20""")]
        playlists = [_playlist_out(r) for r in c.execute(
            _PLAYLIST_SQL.format(where="AND p.source <> 'file'") + " ORDER BY p.library_position NULLS LAST, lower(p.name) LIMIT 20",
            {"user": auth["u"]})]
        album_ids = [r["spotify_id"] for r in c.execute(
            "SELECT spotify_id FROM spotify_albums WHERE saved ORDER BY saved_at DESC NULLS LAST LIMIT 20")]
        artist_ids = [r["spotify_id"] for r in c.execute("""
            SELECT a.spotify_id FROM spotify_artists a
            LEFT JOIN spotify_tracks st ON a.spotify_id = ANY(st.artist_ids)
            LEFT JOIN spotify_liked_tracks lk ON lk.track_id = st.spotify_id
            WHERE a.followed GROUP BY a.spotify_id ORDER BY count(lk.track_id) DESC, min(a.name) LIMIT 20""")]
        liked = c.execute(_LIKED_COUNTS).fetchone()
        acquiring = c.execute("""SELECT j.id, j.title, j.artists, j.album, j.status, j.progress, j.message,
                                        st.album_id, coalesce(st.image_url, sa.image_url) AS image
                                 FROM song_jobs j
                                 LEFT JOIN spotify_tracks st ON st.spotify_id = j.spotify_id
                                 LEFT JOIN spotify_albums sa ON sa.spotify_id = st.album_id
                                 WHERE j.status IN ('searching', 'downloading')
                                    OR (j.status = 'done' AND j.finished_at > now() - interval '2 days')
                                 ORDER BY (j.status = 'done'), j.updated_at DESC LIMIT 20""").fetchall()
    return {
        "recentlyPlayed": dedupe_tracks(_tracks_by_ids(recent)),
        "playlists": playlists,
        "albums": _albums_by_ids(album_ids),
        "artists": _artists_by_ids(artist_ids),
        "liked": {"total": liked["total"], "playable": liked["playable"]},
        # songs downloading now or saved recently ("album" is the song title, as the app's card shows it)
        "acquisitions": [{"id": a["id"], "artist": ", ".join(a["artists"] or []), "album": a["title"],
                          "status": "imported" if a["status"] == "done" else a["status"], "progress": a["progress"],
                          "message": a["message"], "spotifyAlbumId": a["album_id"], "image": a["image"]}
                         for a in acquiring],
    }


def _matched_song_ids(sql: str, params: tuple) -> tuple[list[str], int]:
    with db.conn() as c:
        rows = c.execute(sql, params).fetchall()
    ids, seen = [], set()
    for r in rows:
        if r["status"] == "matched" and r["song_id"] and r["song_id"] not in seen:
            ids.append(r["song_id"])
            seen.add(r["song_id"])
    return ids, len(rows)


def _add_by_link(playlist_id: str) -> None:
    from .spotify.client import SpotifyClient
    from .spotify.importer import Importer, Stats
    client = SpotifyClient()
    try:
        Importer(client, client.get("/me")["id"], Stats()).read_linked_playlist(playlist_id)
    except Exception as e:  # noqa: BLE001 - then "Playlist not found" below
        log.info("playlist %s not added: %s", playlist_id, e)
    finally:
        client.close()


@router.post("/spotify/playlists/{playlist_id}/import", dependencies=[Depends(rate_limit("pl-import", 120, 3600))])
def import_playlist(playlist_id: str, user: Principal = Depends(current_user)):
    """Creates (or refreshes) a Navidrome playlist with the matched songs, in Spotify order."""
    auth = user.subsonic
    with db.conn() as c:
        p = c.execute("SELECT name, description FROM spotify_playlists WHERE spotify_id = %s AND NOT deleted", (playlist_id,)).fetchone()
    if not p and catalog.connected() and user.admin:
        # someone else's playlist found with search: saving it adds it to Tune, as a pasted link would
        _add_by_link(playlist_id)
    with db.conn() as c:
        p = c.execute("SELECT name, description FROM spotify_playlists WHERE spotify_id = %s AND NOT deleted", (playlist_id,)).fetchone()
        prev = c.execute("SELECT navidrome_playlist_id FROM playlist_imports WHERE spotify_playlist_id = %s AND navidrome_user = %s",
                         (playlist_id, auth["u"])).fetchone()
    if not p:
        raise HTTPException(404, "Playlist not found")
    ids, total = _matched_song_ids("""SELECT tm.status, tm.song_id FROM spotify_playlist_tracks pt
                                      LEFT JOIN track_matches tm ON tm.spotify_id = pt.track_id
                                      WHERE pt.playlist_id = %s ORDER BY pt.position""", (playlist_id,))
    songs = [("songId", i) for i in ids]
    try:
        nd_id = None
        if prev:
            try:
                navidrome.call("getPlaylist", auth, {"id": prev["navidrome_playlist_id"]})
                navidrome.call("createPlaylist", auth, [("playlistId", prev["navidrome_playlist_id"]), *songs], post=True)
                nd_id = prev["navidrome_playlist_id"]
            except navidrome.NavidromeError:
                nd_id = None   # deleted in Navidrome: create it again
        if nd_id is None:
            res = navidrome.call("createPlaylist", auth, [("name", p["name"]), *songs], post=True)
            nd_id = (res.get("playlist") or {}).get("id")
            if not nd_id:
                raise HTTPException(502, "Navidrome did not return the new playlist")
            navidrome.call("updatePlaylist", auth, {"playlistId": nd_id, "comment": "Imported from Spotify by Tune"})
    except navidrome.NavidromeError as e:
        raise HTTPException(502, str(e))
    with db.conn() as c:
        c.execute("""INSERT INTO playlist_imports (spotify_playlist_id, navidrome_user, navidrome_playlist_id, matched, total)
                     VALUES (%s,%s,%s,%s,%s) ON CONFLICT (spotify_playlist_id, navidrome_user) DO UPDATE SET
                     navidrome_playlist_id = EXCLUDED.navidrome_playlist_id, matched = EXCLUDED.matched,
                     total = EXCLUDED.total, imported_at = now()""", (playlist_id, auth["u"], nd_id, len(ids), total))
    return {"playlistId": nd_id, "matched": len(ids), "total": total}


@router.post("/spotify/playlists/resync", dependencies=[Depends(rate_limit("pl-resync", 20, 3600))])
def resync_imports(auth: dict = Depends(user_auth)):
    """Re-applies every playlist this user imported (picks up new matches and Spotify order changes)."""
    with db.conn() as c:
        ids = [r["spotify_playlist_id"] for r in c.execute(
            "SELECT spotify_playlist_id FROM playlist_imports WHERE navidrome_user = %s", (auth["u"],))]
    done, failed = 0, []
    for pid in ids:
        try:
            import_playlist(pid, auth)
            done += 1
        except HTTPException as e:
            failed.append({"playlist": pid, "error": e.detail})
    return {"updated": done, "failed": failed}


@router.get("/spotify/liked/ids")
def spotify_liked_ids(_: dict = Depends(user_auth)):
    """The server's song ids of your Spotify Liked Songs (the matched ones), so the apps show them as liked."""
    ids, _total = _matched_song_ids(_LIKED_IDS_SQL, ())
    return {"ids": ids}


_LIKED_IDS_SQL = """SELECT tm.status, tm.song_id FROM spotify_liked_tracks lk
                    LEFT JOIN track_matches tm ON tm.spotify_id = lk.track_id
                    ORDER BY lk.added_at DESC"""


@router.post("/spotify/liked/import", dependencies=[Depends(rate_limit("liked-import", 20, 3600))])
def import_liked(auth: dict = Depends(user_auth)):
    """Stars (favorites) every matched Liked Song for this user in Navidrome."""
    ids, total = _matched_song_ids(_LIKED_IDS_SQL, ())
    try:
        for i in range(0, len(ids), 100):
            navidrome.call("star", auth, [("id", x) for x in ids[i:i + 100]], post=True)
    except navidrome.NavidromeError as e:
        raise HTTPException(502, str(e))
    return {"starred": len(ids), "total": total}
