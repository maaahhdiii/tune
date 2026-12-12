"""The whole Spotify catalog: search, album and artist pages for anything, not only the imported library.

Uses the connected Spotify account's token (Spotify Web API: /search, /albums, /artists, /tracks, /playlists).
What the user sees is stored with origin 'catalog' so the rest of Tune (availability, matching,
downloads) works on it like on imported songs. Catalog items stay out of the "missing" list and of the
library search index unless the user downloads them.
"""
from __future__ import annotations

import logging
import threading
import time

import httpx

from . import db, matching
from .normalize import norm_key, plain_text
from .spotify.oauth import API_URL, TokenManager, connection_info

log = logging.getLogger("catalog")
SEARCH_TTL = 600
PAGE_TTL = 6 * 3600

_cache: dict[str, tuple[float, object]] = {}
_cache_lock = threading.Lock()
_tokens: TokenManager | None = None


class CatalogError(Exception):
    pass


def connected() -> bool:
    try:
        return connection_info() is not None
    except Exception:  # noqa: BLE001
        return False


def _get(path: str, params: dict | None = None) -> dict:
    """One interactive Spotify call: short timeout, no long waits (a search must answer fast)."""
    global _tokens
    _tokens = _tokens or TokenManager()
    for refresh in (False, True):
        try:
            r = httpx.get(API_URL + path, params=params, timeout=10,
                          headers={"Authorization": f"Bearer {_tokens.access_token(force_refresh=refresh)}"})
        except httpx.HTTPError as e:
            raise CatalogError(f"Spotify didn't answer ({type(e).__name__})") from e
        if r.status_code == 401 and not refresh:
            continue
        if r.status_code == 429:
            raise CatalogError("Spotify is rate limiting; try again in a minute")
        if r.status_code >= 400:
            raise CatalogError(f"Spotify said {r.status_code}: {r.text[:150]}")
        return r.json()
    raise CatalogError("Spotify refused the token")


def _cached(key: str, ttl: float, fn):
    now = time.monotonic()
    with _cache_lock:
        hit = _cache.get(key)
        if hit and hit[0] > now:
            return hit[1]
    val = fn()
    with _cache_lock:
        if len(_cache) > 2000:
            _cache.clear()
        _cache[key] = (now + ttl, val)
    return val


def _image(obj: dict | None) -> str | None:
    images = (obj or {}).get("images") or []
    return images[0]["url"] if images else None


# ---------------------------------------------------------------- storing what was seen

def _upsert_album(c, a: dict | None) -> str | None:
    if not a or not a.get("id"):
        return None
    c.execute("""
        INSERT INTO spotify_albums (spotify_id, name, artist_names, album_type, release_date, total_tracks, upc, image_url)
        VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
        ON CONFLICT (spotify_id) DO UPDATE SET
          album_type   = COALESCE(EXCLUDED.album_type, spotify_albums.album_type),
          release_date = COALESCE(EXCLUDED.release_date, spotify_albums.release_date),
          total_tracks = COALESCE(EXCLUDED.total_tracks, spotify_albums.total_tracks),
          upc          = COALESCE(EXCLUDED.upc, spotify_albums.upc),
          image_url    = COALESCE(EXCLUDED.image_url, spotify_albums.image_url)""",
        (a["id"], a.get("name") or "", [x.get("name") or "" for x in a.get("artists") or []], a.get("album_type"),
         a.get("release_date"), a.get("total_tracks"), (a.get("external_ids") or {}).get("upc"), _image(a)))
    return a["id"]


def _upsert_track(c, t: dict | None, album: dict | None = None) -> str | None:
    """Adds a catalog track; an imported track keeps its data and origin (only a missing ISRC is filled in)."""
    if not t or not t.get("id") or t.get("is_local") or t.get("type", "track") != "track":
        return None
    album = t.get("album") or album
    album_id = _upsert_album(c, album)
    artists = t.get("artists") or []
    names = [a.get("name") or "" for a in artists]
    c.execute("""
        INSERT INTO spotify_tracks (spotify_id, isrc, title, artist_names, artist_ids, album_id, album_name, disc_number,
                                    track_number, duration_ms, explicit, image_url, norm_key, origin)
        VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, 'catalog')
        ON CONFLICT (spotify_id) DO UPDATE SET isrc = COALESCE(spotify_tracks.isrc, EXCLUDED.isrc)""",
        (t["id"], (t.get("external_ids") or {}).get("isrc"), t.get("name") or "", names,
         [a.get("id") for a in artists if a.get("id")], album_id, (album or {}).get("name"), t.get("disc_number"),
         t.get("track_number"), t.get("duration_ms") or 0, t.get("explicit"), _image(album),
         norm_key(names[0] if names else "", t.get("name") or "")))
    return t["id"]


def _upsert_artist(c, a: dict | None) -> str | None:
    if not a or not a.get("id"):
        return None
    c.execute("""INSERT INTO spotify_artists (spotify_id, name, genres, image_url) VALUES (%s, %s, %s, %s)
                 ON CONFLICT (spotify_id) DO UPDATE SET genres = COALESCE(EXCLUDED.genres, spotify_artists.genres),
                                                        image_url = COALESCE(EXCLUDED.image_url, spotify_artists.image_url)""",
              (a["id"], a.get("name") or "", a.get("genres"), _image(a)))
    return a["id"]


def store_tracks(tracks: list[dict], album: dict | None = None) -> list[str]:
    with db.conn() as c:
        ids = [i for t in tracks if (i := _upsert_track(c, t, album))]
    matching.match_new(ids)
    return ids


def _fill_isrcs(ids: list[str]) -> None:
    """Album pages list tracks without ISRCs; fetch the full tracks (best effort, 50 per call)."""
    for i in range(0, len(ids), 50):
        try:
            full = _get("/tracks", {"ids": ",".join(ids[i:i + 50])}).get("tracks") or []
        except CatalogError as e:
            log.info("no ISRCs for album tracks: %s", e)
            return
        with db.conn() as c:
            for t in full:
                if t and t.get("id") and (t.get("external_ids") or {}).get("isrc"):
                    c.execute("UPDATE spotify_tracks SET isrc = %s WHERE spotify_id = %s AND isrc IS NULL",
                              (t["external_ids"]["isrc"], t["id"]))


# ---------------------------------------------------------------- reads used by the API

SEARCH_PAGE = 10  # the most Spotify's /search returns per call (it answers 400 "Invalid limit" above)


def search(q: str, offset: int = 0, pages: int = 2) -> dict:
    """Spotify ids for q, in Spotify's order, stored so pages and downloads work. The first call (offset 0)
    also returns albums and artists. Several pages of songs are fetched at once (Spotify gives 10 per call).
    "next" is the offset of the following page, None at the end."""
    key = q.strip().lower()

    def page(n: int, first: bool):
        def run():
            data = _get("/search", {"q": q, "type": "track,album,artist,playlist" if first else "track",
                                    "limit": SEARCH_PAGE, "offset": n})
            tracks = [t for t in (data.get("tracks") or {}).get("items") or [] if t]
            playlists = [playlist_card(p) for p in (data.get("playlists") or {}).get("items") or [] if p and p.get("id")]
            albums = [a for a in (data.get("albums") or {}).get("items") or [] if a]
            artists = [a for a in (data.get("artists") or {}).get("items") or [] if a]
            ids = store_tracks(tracks)
            with db.conn() as c:
                album_ids = [i for a in albums if (i := _upsert_album(c, a))]
                artist_ids = [i for a in artists if (i := _upsert_artist(c, a))]
            total = (data.get("tracks") or {}).get("total") or 0
            return {"tracks": ids, "albums": album_ids, "artists": artist_ids, "playlists": playlists,
                    "more": len(tracks) == SEARCH_PAGE and n + SEARCH_PAGE < min(total, 1000)}
        return _cached(f"search:{key}:{n}:{first}", SEARCH_TTL, run)

    offsets = [offset + i * SEARCH_PAGE for i in range(max(1, pages))]
    results: list = [None] * len(offsets)
    errors: list[Exception] = []

    def work(i: int, n: int):
        try:
            results[i] = page(n, first=(n == 0))
        except Exception as e:  # noqa: BLE001 - re-raised below when the first page failed
            errors.append(e)

    threads = [threading.Thread(target=work, args=(i, n), daemon=True) for i, n in enumerate(offsets)]
    for t in threads:
        t.start()
    for t in threads:
        t.join(20)
    if results[0] is None:
        raise errors[0] if errors else CatalogError("Spotify search timed out")
    out = {"tracks": [], "albums": results[0]["albums"], "artists": results[0]["artists"],
           "playlists": results[0].get("playlists") or [], "next": None}
    for n, r in zip(offsets, results):
        if r is None:  # a later page failed: show what came, and let "more" retry from there
            out["next"] = n
            break
        out["tracks"] += [i for i in r["tracks"] if i not in out["tracks"]]
        out["next"] = n + SEARCH_PAGE if r["more"] else None
        if not r["more"]:
            break
    return out


def ensure_artists(ids: list[str]) -> None:
    """Stores name and picture of artists known only from songs (search results), in parallel, best effort."""
    if not ids:
        return
    with db.conn() as c:
        have = {r["spotify_id"] for r in c.execute(
            "SELECT spotify_id FROM spotify_artists WHERE spotify_id = ANY(%s) AND image_url IS NOT NULL", (ids,)).fetchall()}

    def one(i: str):
        try:
            a = _cached(f"artist:{i}", PAGE_TTL, lambda: _get(f"/artists/{i}"))
            with db.conn() as c:
                _upsert_artist(c, a)
        except Exception as e:  # noqa: BLE001 - the card shows without a picture
            log.info("artist %s not fetched: %s", i, e)

    threads = [threading.Thread(target=one, args=(i,), daemon=True) for i in ids if i not in have]
    for t in threads:
        t.start()
    for t in threads:
        t.join(10)


def ensure_track(track_id: str) -> bool:
    with db.conn() as c:
        if c.execute("SELECT 1 FROM spotify_tracks WHERE spotify_id = %s", (track_id,)).fetchone():
            return True
    try:
        t = _get(f"/tracks/{track_id}")
    except CatalogError as e:
        log.info("track %s not fetched: %s", track_id, e)
        return False
    return bool(store_tracks([t]))


def ensure_album(album_id: str) -> bool:
    """Stores the album and its full track list (once every few hours). False when Spotify doesn't have it."""
    def run():
        try:
            a = _get(f"/albums/{album_id}")
        except CatalogError as e:
            log.info("album %s not fetched: %s", album_id, e)
            return False
        items = list((a.get("tracks") or {}).get("items") or [])
        nxt = (a.get("tracks") or {}).get("next")
        while nxt and len(items) < 500:
            try:
                page = _get(nxt.removeprefix(API_URL))
            except CatalogError:
                break
            items += page.get("items") or []
            nxt = page.get("next")
        with db.conn() as c:
            _upsert_album(c, a)
            c.execute("UPDATE spotify_albums SET image_url = COALESCE(image_url, %s) WHERE spotify_id = %s",
                      (_image(a), album_id))
        ids = store_tracks([t for t in items if t], album=a)
        _fill_isrcs(ids)
        return True
    return _cached(f"album:{album_id}", PAGE_TTL, run)


def ensure_artist(artist_id: str) -> list[str]:
    """Stores the artist, their top tracks, and returns their albums and singles (newest first)."""
    def run():
        try:
            a = _get(f"/artists/{artist_id}")
        except CatalogError as e:
            log.info("artist %s not fetched: %s", artist_id, e)
            return []
        with db.conn() as c:
            _upsert_artist(c, a)
        try:
            store_tracks(_get(f"/artists/{artist_id}/top-tracks").get("tracks") or [])
        except CatalogError as e:
            log.info("no top tracks for %s: %s", artist_id, e)
        albums = []
        try:
            albums = [x for x in _get(f"/artists/{artist_id}/albums",
                                      {"include_groups": "album,single", "limit": 10}).get("items") or [] if x]
        except CatalogError as e:
            log.info("no albums for %s: %s", artist_id, e)
        if not albums:        # some Spotify apps can't list an artist's albums: use a search instead
            try:
                albums = [x for x in (_get("/search", {"q": f'artist:"{a.get("name")}"', "type": "album", "limit": 10})
                                      .get("albums") or {}).get("items") or []
                          if x and any(ar.get("id") == artist_id for ar in x.get("artists") or [])]
            except CatalogError:
                pass
        with db.conn() as c:
            ids = [i for x in albums if (i := _upsert_album(c, x))]
        return ids
    return _cached(f"artist:{artist_id}", PAGE_TTL, run)


# ---------------------------------------------------------------- other people's playlists

PLAYLIST_TTL = 1800
PLAYLIST_MAX = 1000           # songs read from one playlist (50 per call, read in parallel)


def playlist_card(p: dict) -> dict:
    """A playlist from Spotify's search, in the app's playlist shape (it isn't stored until someone opens it)."""
    owner = p.get("owner") or {}
    return {"spotifyId": p["id"], "name": p.get("name") or "", "description": plain_text(p.get("description")),
            "owner": owner.get("display_name") or owner.get("id"), "image": _image(p),
            "total": (p.get("items") or p.get("tracks") or {}).get("total"), "source": "catalog",
            "contentsAvailable": True}


def _why(e: CatalogError) -> CatalogError:
    text = str(e)
    if " 404" in text:
        return CatalogError("Spotify doesn't have this playlist any more, or it's private.")
    if " 403" in text:
        return CatalogError("Spotify doesn't let apps read this playlist (Spotify's own playlists and mixes are closed to apps).")
    return e


def playlist(playlist_id: str) -> dict:
    """Any public playlist: its details and songs in order (stored as catalog songs, so they stay out of the
    Missing list unless downloaded). Cached for half an hour."""
    def run():
        try:
            p = _get(f"/playlists/{playlist_id}", {"fields": "id,name,description,owner(id,display_name),images,"
                                                             "items(total),tracks(total)"})
        except CatalogError as e:
            raise _why(e) from e
        total = min((p.get("items") or p.get("tracks") or {}).get("total") or 0, PLAYLIST_MAX)
        pages: list[list] = [[] for _ in range(max(1, -(-total // 50)))]
        errors: list[Exception] = []

        def one(n: int):
            try:
                pages[n] = _get(f"/playlists/{playlist_id}/items", {"limit": 50, "offset": n * 50}).get("items") or []
            except Exception as e:  # noqa: BLE001
                errors.append(e)

        for start in range(0, len(pages), 6):          # a few calls at a time: Spotify rate-limits bursts
            threads = [threading.Thread(target=one, args=(n,), daemon=True) for n in range(start, min(start + 6, len(pages)))]
            for t in threads:
                t.start()
            for t in threads:
                t.join(20)
        if errors and not any(pages):
            e = errors[0]
            raise _why(e) if isinstance(e, CatalogError) else CatalogError("Spotify didn't send the playlist's songs")
        entries = [e for page in pages for e in page if e]
        items = [e.get("item") or e.get("track") for e in entries]
        tracks = [t for t in items if t and t.get("id") and not t.get("is_local") and t.get("type", "track") == "track"]
        ids = store_tracks(tracks)
        return playlist_card(p) | {"tracks": list(dict.fromkeys(ids)), "skipped": len(entries) - len(tracks),
                                   "partial": bool(errors)}
    return _cached(f"playlist:{playlist_id}", PLAYLIST_TTL, run)
