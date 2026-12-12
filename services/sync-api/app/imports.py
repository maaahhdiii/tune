"""Playlist import from files the user supplies, and from pasted Spotify playlist links.

Supported files (detected from content, not only the extension):
  * Spotify account-data export: my_spotify_data.zip, or Playlist1.json / YourLibrary.json from it
  * CSV: Exportify, TuneMyMusic/Soundiiz-style ("Playlist name" column) or any CSV with a title column
  * JSON: {"name", "tracks": [...]}, a list of those, {"playlists": [...]}, or a Web API playlist object
  * M3U / M3U8 (#EXTINF "Artist - Title") and plain text ("Artist - Title" per line)

Imported tracks go into the same tables as synced Spotify data (spotify_tracks / spotify_playlists /
spotify_playlist_tracks), so matching, search, the missing-music dashboard and "save to library"
all work the same. Nothing is invented: a track keeps only the fields the file contained.
Importing the same playlist again replaces its contents (no duplicate playlists); repeated
songs inside one playlist are dropped and counted.
"""
from __future__ import annotations

import csv
import hashlib
import io
import json
import logging
import re
import zipfile
from dataclasses import dataclass, field
from typing import Any

from fastapi import APIRouter, Depends, File, Form, HTTPException, Request, UploadFile
from fastapi.responses import RedirectResponse
from pydantic import BaseModel

from . import db, matching
from .auth import Principal, rate_limit, require_admin
from .normalize import clean_artist, clean_title, fold, norm_key

log = logging.getLogger("imports")
router = APIRouter(prefix="/library", tags=["imports"])

MAX_FILE = 20 * 1024 * 1024
MAX_UNZIPPED = 80 * 1024 * 1024
MAX_TRACKS = 10_000
_SPOTIFY_ID = re.compile(r"(?:spotify:track:|open\.spotify\.com/(?:intl-[a-z]{2}/)?track/)?([A-Za-z0-9]{22})\b")
_PLAYLIST_LINK = re.compile(r"(?:spotify:playlist:|open\.spotify\.com/(?:intl-[a-z]{2}/)?(?:user/[^/]+/)?playlist/)([A-Za-z0-9]{22})")


class ImportFormatError(ValueError):
    pass


@dataclass
class ImportedTrack:
    title: str
    artists: list[str]
    album: str | None = None
    isrc: str | None = None
    spotify_id: str | None = None
    duration_ms: int | None = None

    def key(self) -> str:
        if self.spotify_id:
            return "sp:" + self.spotify_id
        return norm_key(self.artists[0] if self.artists else "", self.title)


@dataclass
class ImportedPlaylist:
    name: str
    tracks: list[ImportedTrack] = field(default_factory=list)
    duplicates_removed: int = 0
    skipped: int = 0              # rows without a usable title (podcasts, empty lines...)


# ---------------------------------------------------------------- field helpers

def _spotify_id(value: Any) -> str | None:
    if not value or not isinstance(value, str):
        return None
    v = value.strip()
    if v.startswith("spotify:") and not v.startswith("spotify:track:"):
        return None                                   # episode/local URIs
    m = _SPOTIFY_ID.search(v)
    return m.group(1) if m else None


def _artists(value: Any) -> list[str]:
    if value is None:
        return []
    if isinstance(value, list):
        out = []
        for a in value:
            name = a.get("name") if isinstance(a, dict) else a
            if isinstance(name, str) and name.strip():
                out.append(name.strip())
        return out
    if isinstance(value, dict):
        return _artists([value])
    text = str(value).strip()
    if not text:
        return []
    sep = ";" if ";" in text else ("," if "," in text and not re.search(r",\s*the\b", text, re.I) else None)
    return [p.strip() for p in text.split(sep)] if sep else [text]


def _duration(value: Any, unit_hint: str = "") -> int | None:
    if value in (None, ""):
        return None
    try:
        if isinstance(value, str) and ":" in value:            # m:ss
            parts = [int(p) for p in value.split(":")]
            secs = 0
            for p in parts:
                secs = secs * 60 + p
            return secs * 1000
        n = float(value)
    except (TypeError, ValueError):
        return None
    if n <= 0:
        return None
    return int(n) if ("ms" in unit_hint or n > 20_000) else int(n * 1000)


def _pick(row: dict, *names: str):
    for n in names:
        if n in row and row[n] not in (None, ""):
            return row[n]
    return None


def _track_from_dict(d: dict) -> ImportedTrack | None:
    if not isinstance(d, dict):
        return None
    inner = d.get("track") if isinstance(d.get("track"), dict) else (d.get("item") if isinstance(d.get("item"), dict) else None)
    if inner is not None:                                     # {"track": {...}} wrappers (Spotify export / Web API)
        return _track_from_dict(inner)
    low = {str(k).lower().replace(" ", "").replace("_", ""): v for k, v in d.items()}
    title = _pick(low, "trackname", "title", "name", "track", "song", "songname")
    if not isinstance(title, str) or not title.strip():
        return None
    album = _pick(low, "albumname", "album", "release")
    if isinstance(album, dict):
        album = album.get("name")
    isrc = _pick(low, "isrc") or (d.get("external_ids") or {}).get("isrc")
    sid = _spotify_id(_pick(low, "trackuri", "spotifyuri", "uri", "spotifyid", "id", "spotifyurl", "url"))
    dur_key = next((k for k in ("durationms", "trackduration(ms)", "duration", "length") if k in low), "")
    return ImportedTrack(title.strip(), _artists(_pick(low, "artistname", "artistnames", "artistname(s)", "artists",
                                                         "artist", "creator", "performer")),
                         album.strip() if isinstance(album, str) and album.strip() else None,
                         isrc.strip().upper() if isinstance(isrc, str) and isrc.strip() else None,
                         sid, _duration(low.get(dur_key), dur_key))


def _finish(p: ImportedPlaylist) -> ImportedPlaylist:
    seen, out = set(), []
    for t in p.tracks:
        k = t.key()
        if k in seen:
            p.duplicates_removed += 1
            continue
        seen.add(k)
        out.append(t)
    p.tracks = out[:MAX_TRACKS]
    return p


def _from_entries(name: str, entries: list) -> ImportedPlaylist:
    p = ImportedPlaylist(name.strip() or "Imported playlist")
    for e in entries:
        if isinstance(e, dict) and (e.get("episode") or e.get("localTrack")) and not e.get("track"):
            p.skipped += 1
            continue
        t = _track_from_dict(e)
        if t is None:
            p.skipped += 1
        else:
            p.tracks.append(t)
    return _finish(p)


# ---------------------------------------------------------------- format parsers (pure)

def parse_json(data: Any, fallback_name: str) -> tuple[str, list[ImportedPlaylist]]:
    if isinstance(data, dict) and isinstance(data.get("playlists"), list):
        pls = data["playlists"]
        spotify_export = any(isinstance(p, dict) and "items" in p and "lastModifiedDate" in p for p in pls)
        out = []
        for i, p in enumerate(pls):
            if not isinstance(p, dict):
                continue
            entries = p.get("items") if isinstance(p.get("items"), list) else p.get("tracks") or []
            if isinstance(entries, dict):
                entries = entries.get("items") or []
            out.append(_from_entries(str(p.get("name") or f"{fallback_name} {i + 1}"), entries))
        return ("spotify-export" if spotify_export else "json"), out
    if isinstance(data, dict) and isinstance(data.get("tracks"), list) and not data.get("name") and \
            any(isinstance(t, dict) and "uri" in t and "track" in t for t in data["tracks"][:5]):
        # YourLibrary.json from the Spotify export: {"tracks": [{"artist","album","track","uri"}]}
        return "spotify-export", [_from_entries("Liked Songs (Spotify export)", data["tracks"])]
    if isinstance(data, dict) and (isinstance(data.get("tracks"), (list, dict)) or isinstance(data.get("items"), (list, dict))):
        entries = data.get("tracks") if data.get("tracks") is not None else data.get("items")
        if isinstance(entries, dict):                     # Web API playlist object: {"tracks": {"items": [...]}}
            entries = entries.get("items") or []
        return "json", [_from_entries(str(data.get("name") or fallback_name), entries)]
    if isinstance(data, list) and data and all(isinstance(p, dict) and ("tracks" in p or "items" in p) for p in data):
        return "json", [parse_json(p, f"{fallback_name} {i + 1}")[1][0] for i, p in enumerate(data)]
    if isinstance(data, list):
        return "json", [_from_entries(fallback_name, data)]
    raise ImportFormatError("This JSON file has no playlist or track list Tune recognizes.")


def parse_csv(text: str, fallback_name: str) -> tuple[str, list[ImportedPlaylist]]:
    sample = text[:4096]
    try:
        dialect = csv.Sniffer().sniff(sample, delimiters=",;\t")
    except csv.Error:
        dialect = csv.excel
    rows = list(csv.DictReader(io.StringIO(text), dialect=dialect))
    if not rows:
        raise ImportFormatError("The CSV file is empty.")
    headers = {h.lower().strip() for h in rows[0].keys() if h}
    if not headers & {"track name", "title", "name", "track", "song", "song name", "trackname"}:
        raise ImportFormatError("The CSV file needs a column with the song title (for example \"Track Name\" or \"Title\").")
    group_col = next((h for h in rows[0].keys() if h and h.lower().strip() in ("playlist", "playlist name", "playlistname")), None)
    groups: dict[str, list] = {}
    for r in rows:
        clean = {k.strip(): v for k, v in r.items() if k}
        name = (clean.pop(group_col.strip(), None) if group_col else None) or fallback_name
        groups.setdefault(name, []).append(clean)
    fmt = "csv-exportify" if "track uri" in headers else "csv"
    return fmt, [_from_entries(n, entries) for n, entries in groups.items()]


_EXTINF = re.compile(r"#EXTINF:\s*(-?\d+)[^,]*,(.*)")


def _split_artist_title(text: str) -> tuple[list[str], str] | None:
    for sep in (" - ", " – ", " — "):
        if sep in text:
            artist, title = text.split(sep, 1)
            if artist.strip() and title.strip():
                return _artists(artist), title.strip()
    return None


def parse_m3u(text: str, fallback_name: str) -> tuple[str, list[ImportedPlaylist]]:
    p = ImportedPlaylist(fallback_name)
    pending: tuple[int, str] | None = None
    for line in text.splitlines():
        line = line.strip().lstrip("﻿")
        if not line:
            continue
        if line.upper().startswith("#PLAYLIST:"):
            p.name = line.split(":", 1)[1].strip() or p.name
        elif m := _EXTINF.match(line):
            pending = (int(m.group(1)), m.group(2).strip())
        elif line.startswith("#"):
            continue
        else:
            label = pending[1] if pending else re.sub(r"\.[a-z0-9]{2,4}$", "", line.replace("\\", "/").rsplit("/", 1)[-1], flags=re.I)
            label = re.sub(r"^\d{1,3}[\s.\-_]+", "", label) if not pending else label
            at = _split_artist_title(label)
            if at:
                p.tracks.append(ImportedTrack(at[1], at[0], duration_ms=pending[0] * 1000 if pending and pending[0] > 0 else None))
            else:
                p.skipped += 1
            pending = None
    if not p.tracks and not p.skipped:
        raise ImportFormatError("No songs found in this playlist file.")
    return "m3u", [_finish(p)]


def parse_text(text: str, fallback_name: str) -> tuple[str, list[ImportedPlaylist]]:
    p = ImportedPlaylist(fallback_name)
    for line in text.splitlines():
        line = line.strip().lstrip("﻿")
        if not line or line.startswith("#"):
            continue
        at = _split_artist_title(line)
        if at:
            p.tracks.append(ImportedTrack(at[1], at[0]))
        else:
            p.skipped += 1
    if not p.tracks:
        raise ImportFormatError("No \"Artist - Title\" lines found in this text file.")
    return "text", [_finish(p)]


def _decode(raw: bytes) -> str:
    for enc in ("utf-8-sig", "utf-16"):
        try:
            return raw.decode(enc)
        except UnicodeDecodeError:
            continue
    return raw.decode("latin-1")


def parse_file(filename: str, raw: bytes, name: str | None = None) -> tuple[str, list[ImportedPlaylist]]:
    """Detects the format and returns (format, playlists). Raises ImportFormatError with a user-facing reason."""
    if len(raw) > MAX_FILE:
        raise ImportFormatError("The file is larger than 20 MB.")
    base = re.sub(r"\.[a-z0-9]{2,5}$", "", (filename or "playlist").replace("\\", "/").rsplit("/", 1)[-1], flags=re.I)
    fallback = (name or "").strip() or base or "Imported playlist"
    lower = (filename or "").lower()
    if raw[:2] == b"PK":
        return _parse_zip(raw, fallback)
    text = _decode(raw)
    stripped = text.lstrip()
    if lower.endswith(".json") or stripped[:1] in ("{", "["):
        try:
            data = json.loads(stripped)
        except json.JSONDecodeError as e:
            raise ImportFormatError(f"The JSON file is not valid ({e.msg}, line {e.lineno}).")
        fmt, pls = parse_json(data, fallback)
        if name and len(pls) == 1:
            pls[0].name = name.strip()
        return fmt, pls
    if lower.endswith((".m3u", ".m3u8")) or stripped.startswith("#EXTM3U"):
        return parse_m3u(text, fallback)
    if lower.endswith((".csv", ".tsv")) or ("," in stripped.split("\n", 1)[0] and not lower.endswith(".txt")):
        return parse_csv(text, fallback)
    return parse_text(text, fallback)


def _parse_zip(raw: bytes, fallback: str) -> tuple[str, list[ImportedPlaylist]]:
    try:
        z = zipfile.ZipFile(io.BytesIO(raw))
    except zipfile.BadZipFile:
        raise ImportFormatError("The ZIP file is damaged.")
    infos = [i for i in z.infolist() if not i.is_dir()]
    if len(infos) > 500 or sum(i.file_size for i in infos) > MAX_UNZIPPED:
        raise ImportFormatError("The ZIP file is too large to import.")
    out, fmts = [], set()
    for info in infos:
        n = info.filename.rsplit("/", 1)[-1]
        low = n.lower()
        if not (re.match(r"playlist\d*\.json$", low) or low == "yourlibrary.json" or low.endswith((".csv", ".m3u", ".m3u8"))):
            continue                      # the export also holds streaming history, account data... not needed, not read
        try:
            fmt, pls = parse_file(n, z.read(info))
        except ImportFormatError:
            continue
        fmts.add(fmt)
        out.extend(pls)
    if not out:
        raise ImportFormatError("No playlists found in this ZIP. A Spotify data export contains Playlist1.json.")
    return ("spotify-export" if "spotify-export" in fmts else "+".join(sorted(fmts))), out


# ---------------------------------------------------------------- storing

def _file_track_id(t: ImportedTrack) -> str:
    if t.spotify_id:
        return t.spotify_id
    key = f"{clean_artist(t.artists[0] if t.artists else '')}|{clean_title(t.title)}|{fold(t.album or '')}"
    return "file:" + hashlib.sha1(key.encode()).hexdigest()[:20]


def store_playlists(playlists: list[ImportedPlaylist], fmt: str) -> list[dict]:
    results = []
    for p in playlists:
        if not p.tracks:
            results.append({"name": p.name, "action": "skipped", "reason": "No songs with a title in this playlist.",
                            "tracks": 0, "duplicatesRemoved": p.duplicates_removed, "skipped": p.skipped})
            continue
        with db.conn() as c:
            existing = c.execute("""SELECT spotify_id, contents_status, source FROM spotify_playlists
                                    WHERE NOT deleted AND lower(name) = lower(%s)
                                    ORDER BY (source = 'library') DESC LIMIT 1""", (p.name,)).fetchone()
            if existing and existing["source"] in ("library", "link") and existing["contents_status"] in ("ok", "partial", "empty"):
                results.append({"name": p.name, "playlistId": existing["spotify_id"], "action": "skipped",
                                "reason": "This playlist is already synced from Spotify; its songs come from Spotify.",
                                "tracks": 0, "duplicatesRemoved": p.duplicates_removed, "skipped": p.skipped})
                continue
            if existing and existing["source"] in ("library", "link"):
                pid, action = existing["spotify_id"], "filled"          # Spotify couldn't share it: fill from the file
                c.execute("""UPDATE spotify_playlists SET contents_available = true, contents_status = 'file',
                             contents_error = coalesce(contents_error, '') || CASE WHEN contents_error IS NULL THEN '' ELSE ' ' END
                                              || 'Songs imported from your file.',
                             contents_checked_at = now(), skipped_items = %s, import_format = %s, total_items = %s
                             WHERE spotify_id = %s""", (p.skipped, fmt, len(p.tracks), pid))
            else:
                pid = "file:" + hashlib.sha1(fold(p.name).encode()).hexdigest()[:16]
                action = "updated" if existing else "created"
                c.execute("""INSERT INTO spotify_playlists (spotify_id, name, owner_id, owner_name, snapshot_id,
                                 contents_available, contents_status, total_items, source, import_format, skipped_items,
                                 contents_checked_at)
                             VALUES (%s, %s, 'file', 'Imported file', %s, true, 'file', %s, 'file', %s, %s, now())
                             ON CONFLICT (spotify_id) DO UPDATE SET name = EXCLUDED.name, snapshot_id = EXCLUDED.snapshot_id,
                               total_items = EXCLUDED.total_items, import_format = EXCLUDED.import_format,
                               skipped_items = EXCLUDED.skipped_items, deleted = false, contents_checked_at = now(),
                               updated_at = now()""",
                          (pid, p.name, hashlib.sha1(repr([t.key() for t in p.tracks]).encode()).hexdigest(),
                           len(p.tracks), fmt, p.skipped))
            c.execute("DELETE FROM spotify_playlist_tracks WHERE playlist_id = %s", (pid,))
            new_tracks = 0
            for pos, t in enumerate(p.tracks):
                tid = _file_track_id(t)
                if not t.spotify_id:
                    # same artist + title (+ album when known) already known from Spotify or another file: reuse it
                    nk = norm_key(t.artists[0] if t.artists else "", t.title)
                    same = c.execute("""SELECT spotify_id FROM spotify_tracks WHERE norm_key = %s
                                        AND (%s::text IS NULL OR lower(coalesce(album_name, '')) = lower(%s))
                                        ORDER BY (origin = 'spotify') DESC LIMIT 1""", (nk, t.album, t.album or "")).fetchone()
                    if same:
                        tid = same["spotify_id"]
                inserted = c.execute("""
                    INSERT INTO spotify_tracks (spotify_id, isrc, title, artist_names, album_name, duration_ms, norm_key, origin)
                    VALUES (%s, %s, %s, %s, %s, %s, %s, 'file')
                    ON CONFLICT (spotify_id) DO UPDATE SET
                      isrc = coalesce(spotify_tracks.isrc, EXCLUDED.isrc),
                      duration_ms = coalesce(spotify_tracks.duration_ms, EXCLUDED.duration_ms)
                    RETURNING (xmax = 0) AS inserted""",
                    (tid, t.isrc, t.title, t.artists, t.album, t.duration_ms,
                     norm_key(t.artists[0] if t.artists else "", t.title))).fetchone()["inserted"]
                new_tracks += int(inserted)
                c.execute("INSERT INTO spotify_playlist_tracks (playlist_id, position, track_id) VALUES (%s, %s, %s)",
                          (pid, pos, tid))
        results.append({"name": p.name, "playlistId": pid, "action": action, "tracks": len(p.tracks),
                         "newTracks": new_tracks, "duplicatesRemoved": p.duplicates_removed, "skipped": p.skipped})
    return results


# ---------------------------------------------------------------- endpoints

@router.post("/imports", dependencies=[Depends(rate_limit("import", 20, 3600))])
async def import_file(request: Request, file: UploadFile = File(...), name: str | None = Form(None),
                      user: Principal = Depends(require_admin)):
    html = "text/html" in request.headers.get("accept", "")
    raw = await file.read(MAX_FILE + 1)
    try:
        fmt, playlists = parse_file(file.filename or "playlist", raw, name)
    except ImportFormatError as e:
        if html:
            return _dashboard(error=str(e))
        raise HTTPException(422, str(e))
    if not playlists:
        raise HTTPException(422, "No playlists found in this file.")
    results = store_playlists(playlists, fmt)
    with db.conn() as c:
        from psycopg.types.json import Jsonb
        c.execute("""INSERT INTO playlist_file_imports (file_name, file_sha256, format, playlists, tracks, duplicates_removed,
                                                        skipped, imported_by, details) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s)""",
                  ((file.filename or "")[:200], hashlib.sha256(raw).hexdigest(), fmt,
                   sum(1 for r in results if r["action"] != "skipped"), sum(r["tracks"] for r in results),
                   sum(r["duplicatesRemoved"] for r in results), sum(r["skipped"] for r in results), user.username,
                   Jsonb(results)))
    matching.trigger("after-import")      # statuses for the new tracks (search index is rebuilt by the run)
    log.info("playlist file imported", extra={"format": fmt, "playlists": len(results), "by": user.username})
    if html:
        done = [r for r in results if r["action"] != "skipped"]
        return _dashboard(msg=f"Imported {len(done)} playlist(s), {sum(r['tracks'] for r in done)} songs ({fmt}). "
                              "Matching against your library has started.")
    return {"format": fmt, "playlists": results}


def _dashboard(msg: str | None = None, error: str | None = None) -> RedirectResponse:
    from urllib.parse import urlencode
    from .config import get_settings
    q = urlencode({k: v for k, v in {"msg": msg, "error": error}.items() if v})
    return RedirectResponse(get_settings().url("/?" + q), 303)


@router.get("/imports")
def import_history(user: Principal = Depends(require_admin)):
    with db.conn() as c:
        return c.execute("""SELECT id, file_name, format, playlists, tracks, duplicates_removed, skipped, imported_by,
                            imported_at FROM playlist_file_imports ORDER BY id DESC LIMIT 50""").fetchall()


@router.delete("/playlists/{playlist_id}")
def delete_file_playlist(playlist_id: str, user: Principal = Depends(require_admin)):
    """Removes a playlist that came from a file (never a Spotify-synced one, never any music)."""
    with db.conn() as c:
        row = c.execute("DELETE FROM spotify_playlists WHERE spotify_id = %s AND source = 'file' RETURNING spotify_id",
                        (playlist_id,)).fetchone()
    if not row:
        raise HTTPException(404, "No imported-file playlist with this id")
    return {"deleted": True}


class LinkRequest(BaseModel):
    url: str


def parse_playlist_link(url: str) -> str | None:
    m = _PLAYLIST_LINK.search(url or "")
    return m.group(1) if m else None


@router.post("/playlists/link", dependencies=[Depends(rate_limit("link", 30, 3600))])
def import_link(req: LinkRequest, user: Principal = Depends(require_admin)):
    pid = parse_playlist_link(req.url)
    if not pid:
        raise HTTPException(422, "That isn't a Spotify playlist link (open.spotify.com/playlist/… or spotify:playlist:…).")
    from .spotify.client import SpotifyClient
    from .spotify.importer import Importer, Stats
    from .spotify.oauth import NotConnected
    client = SpotifyClient()
    try:
        me = client.get("/me")
        result = Importer(client, me["id"], Stats()).read_linked_playlist(pid)
    except NotConnected as e:
        raise HTTPException(409, str(e))
    finally:
        client.close()
    if result.get("playlistId"):
        matching.trigger("after-link")
    return result
