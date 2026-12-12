"""Spotify's playlist extras that Navidrome doesn't have, shared by the phone and the PC.

  * Cover images: the owner uploads a picture (the apps shrink it to a JPEG first). It is served
    at /library/covers/<sha256>, without sign-in, so <img> tags and image loaders can show it; the
    address is the picture's hash, so it can't be guessed and never changes (cached for good).
  * Collaborative playlists: the owner lets other Tune users add and remove songs. Navidrome only
    lets the owner change a playlist, so the server makes those changes with the owner's own
    signed-in session. Only songs can change that way: never the name, details or the playlist itself.
  * Your Library's arrangement: pinned items and folders, one JSON per user.
"""
from __future__ import annotations

import hashlib
import json
import logging
import re

from fastapi import APIRouter, Depends, HTTPException, Request, Response
from psycopg.types.json import Jsonb
from pydantic import BaseModel, Field

from . import db, navidrome
from .auth import Principal, current_user, rate_limit
from .crypto import decrypt

log = logging.getLogger("playlists")
router = APIRouter(prefix="/library", tags=["playlists"])

COVER_MAX = 700 * 1024
MAX_PINS = 4                     # Spotify lets you pin 4 things
MAX_FOLDERS = 200
MAX_KEYS = 2000
_KEY = re.compile(r"^[A-Za-z0-9:_\-.]{1,200}$")
_ID = re.compile(r"^[A-Za-z0-9_\-]{1,100}$")


def _mime(data: bytes) -> str | None:
    if data[:3] == b"\xff\xd8\xff":
        return "image/jpeg"
    if data[:8] == b"\x89PNG\r\n\x1a\n":
        return "image/png"
    if data[:4] == b"RIFF" and data[8:12] == b"WEBP":
        return "image/webp"
    return None


def _playlist(playlist_id: str, auth: dict) -> dict:
    if not _ID.match(playlist_id):
        raise HTTPException(404, "Playlist not found")
    try:
        return navidrome.call("getPlaylist", auth, {"id": playlist_id}).get("playlist") or {}
    except navidrome.NavidromeError:
        raise HTTPException(404, "Playlist not found")


def _own(playlist_id: str, user: Principal) -> dict:
    p = _playlist(playlist_id, user.subsonic)
    if p.get("owner") != user.username:
        raise HTTPException(403, "Only the playlist's owner can change this")
    return p


# ---------------------------------------------------------------- what the apps show

@router.get("/playlists/extras")
def extras(user: Principal = Depends(current_user)):
    """Covers ({playlistId: url path}) and which playlists are collaborative ({playlistId: owner})."""
    with db.conn() as c:
        covers = {r["playlist_id"]: f"library/covers/{r['sha']}" for r in c.execute("SELECT playlist_id, sha FROM playlist_covers")}
        collab = {r["playlist_id"]: r["owner"] for r in c.execute("SELECT playlist_id, owner FROM playlist_collab")}
    return {"covers": covers, "collaborative": collab}


@router.get("/covers/{sha}")
def cover(sha: str):
    if not re.fullmatch(r"[0-9a-f]{64}", sha):
        raise HTTPException(404, "No such picture")
    with db.conn() as c:
        r = c.execute("SELECT mime, data FROM playlist_covers WHERE sha = %s", (sha,)).fetchone()
    if not r:
        raise HTTPException(404, "No such picture")
    return Response(bytes(r["data"]), media_type=r["mime"], headers={
        "Cache-Control": "public, max-age=31536000, immutable",
        "X-Content-Type-Options": "nosniff",
        "Content-Security-Policy": "default-src 'none'; sandbox",
        "Access-Control-Allow-Origin": "*",
    })


# ---------------------------------------------------------------- cover image

@router.put("/playlists/{playlist_id}/cover", dependencies=[Depends(rate_limit("pl-cover", 60, 3600))])
async def set_cover(playlist_id: str, request: Request, copy_from: str | None = None, user: Principal = Depends(current_user)):
    """The body is the picture; or ?copy_from=<playlist id> reuses that playlist's cover (Duplicate)."""
    if copy_from:
        _playlist(copy_from, user.subsonic)                     # you can see the one you copy
        with db.conn() as c:
            src = c.execute("SELECT data FROM playlist_covers WHERE playlist_id = %s", (copy_from,)).fetchone()
        if not src:
            raise HTTPException(404, "That playlist has no picture")
        data = bytes(src["data"])
    else:
        data = await request.body()
    if len(data) > COVER_MAX:
        raise HTTPException(413, "That picture is too big (700 KB at most)")
    mime = _mime(data)
    if not mime:
        raise HTTPException(415, "Use a JPEG, PNG or WebP picture")
    _own(playlist_id, user)
    sha = hashlib.sha256(data).hexdigest()
    with db.conn() as c:
        # the same picture on two playlists: the hash is unique, so make the second one distinct
        if c.execute("SELECT 1 FROM playlist_covers WHERE sha = %s AND playlist_id <> %s", (sha, playlist_id)).fetchone():
            sha = hashlib.sha256(data + playlist_id.encode()).hexdigest()
        c.execute("""INSERT INTO playlist_covers (playlist_id, owner, sha, mime, data) VALUES (%s,%s,%s,%s,%s)
                     ON CONFLICT (playlist_id) DO UPDATE SET owner = EXCLUDED.owner, sha = EXCLUDED.sha,
                     mime = EXCLUDED.mime, data = EXCLUDED.data, updated_at = now()""",
                  (playlist_id, user.username, sha, mime, data))
    return {"cover": f"library/covers/{sha}"}


@router.delete("/playlists/{playlist_id}/cover")
def remove_cover(playlist_id: str, user: Principal = Depends(current_user)):
    _own(playlist_id, user)
    with db.conn() as c:
        c.execute("DELETE FROM playlist_covers WHERE playlist_id = %s", (playlist_id,))
    return {"ok": True}


# ---------------------------------------------------------------- collaborative

class CollabBody(BaseModel):
    on: bool


@router.put("/playlists/{playlist_id}/collaborative", dependencies=[Depends(rate_limit("pl-collab", 60, 3600))])
def set_collaborative(playlist_id: str, body: CollabBody, user: Principal = Depends(current_user)):
    _own(playlist_id, user)
    with db.conn() as c:
        if body.on:
            c.execute("INSERT INTO playlist_collab (playlist_id, owner) VALUES (%s,%s) ON CONFLICT (playlist_id) DO NOTHING",
                      (playlist_id, user.username))
        else:
            c.execute("DELETE FROM playlist_collab WHERE playlist_id = %s", (playlist_id,))
    if body.on:
        # the others can only see it if it's public
        try:
            navidrome.call("updatePlaylist", user.subsonic, {"playlistId": playlist_id, "public": "true"})
        except navidrome.NavidromeError as e:
            raise HTTPException(502, str(e))
    return {"collaborative": body.on}


def owner_auth(owner: str) -> dict:
    """The owner's Navidrome credentials from their most recent live session."""
    with db.conn() as c:
        rows = c.execute("""SELECT subsonic FROM auth_sessions WHERE username = %s AND revoked_at IS NULL
                            AND expires_at > now() ORDER BY last_used_at DESC LIMIT 3""", (owner,)).fetchall()
    for r in rows:
        creds = json.loads(decrypt(r["subsonic"]))
        try:
            navidrome.call("ping", creds)
            return creds
        except navidrome.NavidromeError:
            continue
    raise HTTPException(409, f"{owner} needs to open Tune once before others can change this playlist")


class Removal(BaseModel):
    index: int = Field(ge=0)
    id: str                           # the song expected at that position (the list may have changed)


class SongsBody(BaseModel):
    add: list[str] = Field(default_factory=list, max_length=500)
    remove: list[Removal] = Field(default_factory=list, max_length=500)


@router.post("/playlists/{playlist_id}/songs", dependencies=[Depends(rate_limit("pl-songs", 600, 3600))])
def change_songs(playlist_id: str, body: SongsBody, user: Principal = Depends(current_user)):
    """Adds and removes songs: the owner's own playlist, or a collaborative one someone else owns."""
    p = _playlist(playlist_id, user.subsonic)
    owner = p.get("owner")
    if owner == user.username:
        auth = user.subsonic
    else:
        with db.conn() as c:
            ok = c.execute("SELECT 1 FROM playlist_collab WHERE playlist_id = %s AND owner = %s", (playlist_id, owner)).fetchone()
        if not ok:
            raise HTTPException(403, "This playlist isn't collaborative")
        auth = owner_auth(owner)
    entries = [e.get("id") for e in (_playlist(playlist_id, auth).get("entry") or [])]
    gone = sorted({r.index for r in body.remove if r.index < len(entries) and entries[r.index] == r.id}, reverse=True)
    if len(gone) != len({r.index for r in body.remove}):
        raise HTTPException(409, "The playlist changed: reload it and try again")
    params: list[tuple[str, str]] = [("playlistId", playlist_id)]
    params += [("songIdToAdd", s) for s in body.add if _ID.match(s)]
    params += [("songIndexToRemove", str(i)) for i in gone]
    if len(params) > 1:
        try:
            navidrome.call("updatePlaylist", auth, params, post=True)
        except navidrome.NavidromeError as e:
            raise HTTPException(502, str(e))
    if owner != user.username:
        log.info("%s changed %s's collaborative playlist %s (+%d -%d)", user.username, owner, playlist_id, len(body.add), len(gone))
    return {"added": len(body.add), "removed": len(gone)}


# ---------------------------------------------------------------- Your Library: pins and folders

class Folder(BaseModel):
    id: str = Field(pattern=r"^[A-Za-z0-9_\-]{1,40}$")
    name: str = Field(min_length=1, max_length=100)
    items: list[str] = Field(default_factory=list)


class Layout(BaseModel):
    pins: list[str] = Field(default_factory=list)
    folders: list[Folder] = Field(default_factory=list)


def _clean(layout: Layout) -> dict:
    keys = [*layout.pins, *(k for f in layout.folders for k in f.items)]
    if len(layout.pins) > MAX_PINS:
        raise HTTPException(422, f"You can pin up to {MAX_PINS} things")
    if len(layout.folders) > MAX_FOLDERS or len(keys) > MAX_KEYS:
        raise HTTPException(422, "Too many folders or items")
    if any(not _KEY.match(k) for k in keys):
        raise HTTPException(422, "Bad library key")
    folder_keys = {f"folder:{f.id}" for f in layout.folders}
    pins = [k for k in dict.fromkeys(layout.pins) if not k.startswith("folder:") or k in folder_keys]
    seen: set[str] = set()
    folders = []
    for f in layout.folders:
        items = [k for k in dict.fromkeys(f.items) if k not in seen and not k.startswith("folder:")]
        seen.update(items)
        folders.append({"id": f.id, "name": f.name.strip() or "Folder", "items": items})
    return {"pins": pins, "folders": folders}


@router.get("/layout")
def get_layout(user: Principal = Depends(current_user)):
    with db.conn() as c:
        r = c.execute("SELECT layout FROM library_layout WHERE username = %s", (user.username,)).fetchone()
    return r["layout"] if r else {"pins": [], "folders": []}


@router.put("/layout", dependencies=[Depends(rate_limit("layout", 600, 3600))])
def put_layout(body: Layout, user: Principal = Depends(current_user)):
    layout = _clean(body)
    with db.conn() as c:
        c.execute("""INSERT INTO library_layout (username, layout) VALUES (%s,%s)
                     ON CONFLICT (username) DO UPDATE SET layout = EXCLUDED.layout, updated_at = now()""",
                  (user.username, Jsonb(layout)))
    return layout
