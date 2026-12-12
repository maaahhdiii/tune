"""Instrument separation: the apps' mixer plays a song as separate stems (vocals, drums, bass, guitar, piano,
other) that you can turn up, down, off or solo while it plays.

The splitting itself runs in its own container (services/stems-worker, compose profile "stems") with its
own memory cap, so a split can never take memory from Navidrome, Postgres or this API. This module only:
  - queues a split when someone asks for one (one waiting/working job per song, see migration 012),
  - says what state a song is in (no stems / queued / splitting n% / ready / failed / cancelled),
  - serves the finished stems (content-addressed by the file's SHA-256, so they can be cached forever),
  - keeps each person's mixer settings per song and their presets,
  - lets an admin see and delete the cache, and switch the feature on or off.

Nothing leaves the server: the model runs locally on the CPU (ONNX Runtime), no cloud service is used.
"""
from __future__ import annotations

import datetime as dt
import logging
import os
import re
import shutil
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, Path as PathParam
from fastapi.responses import FileResponse
from psycopg.types.json import Jsonb
from pydantic import BaseModel, Field

from . import appsettings, db
from .auth import Principal, current_user, rate_limit, require_admin

log = logging.getLogger("stems")
router = APIRouter(prefix="/stems", tags=["stems"])

STEMS = ("vocals", "drums", "bass", "guitar", "piano", "other")
STEMS_DIR = Path(os.environ.get("STEMS_DIR", "/stems"))
WORKER_STALE_S = 90            # the worker writes a heartbeat every 15 s
MAX_QUEUE = 20                 # waiting jobs, everyone together
MAX_PER_USER = 5               # waiting/working jobs one person can have
VOL_MAX, EQ_DB = 1.5, 12.0
HASH = re.compile(r"^[0-9a-f]{64}$")
FILE = re.compile(r"^(manifest\.json|(?:" + "|".join(STEMS) + r")_\d{1,4}\.opus)$")
SONG_ID = r"^[A-Za-z0-9_.:-]{1,120}$"
PRESET_NAME = re.compile(r"^[^\x00-\x1f]{1,40}$")
ACTIVE = ("queued", "processing")


# ---------------------------------------------------------------- mixer settings (pure, tested)

def _num(v, lo: float, hi: float, default: float) -> float:
    try:
        x = float(v)
    except (TypeError, ValueError):
        return default
    if x != x:                      # NaN
        return default
    return round(min(hi, max(lo, x)), 3)


def default_mix() -> dict:
    return {"version": 1, "enabled": True, "master": 1.0,
            "stems": {s: {"on": True, "vol": 1.0, "mute": False, "solo": False, "eq": {"low": 0.0, "mid": 0.0, "high": 0.0}}
                      for s in STEMS}}


def clean_mix(d) -> dict:
    """Mixer settings from an app, made safe: known stems only, volumes 0–150 %, EQ ±12 dB."""
    out = default_mix()
    if not isinstance(d, dict):
        return out
    out["enabled"] = bool(d.get("enabled", True))
    out["master"] = _num(d.get("master", 1.0), 0.0, VOL_MAX, 1.0)
    stems = d.get("stems") if isinstance(d.get("stems"), dict) else {}
    for s in STEMS:
        v = stems.get(s)
        if not isinstance(v, dict):
            continue
        eq = v.get("eq") if isinstance(v.get("eq"), dict) else {}
        out["stems"][s] = {
            "on": bool(v.get("on", True)), "vol": _num(v.get("vol", 1.0), 0.0, VOL_MAX, 1.0),
            "mute": bool(v.get("mute", False)), "solo": bool(v.get("solo", False)),
            "eq": {b: _num(eq.get(b, 0.0), -EQ_DB, EQ_DB, 0.0) for b in ("low", "mid", "high")},
        }
    return out


def safe_file(file_hash: str, name: str) -> Path:
    """The path of one stems file, or 404 for anything that isn't one (no way out of STEMS_DIR)."""
    if not HASH.match(file_hash) or not FILE.match(name):
        raise HTTPException(404, "No such file")
    p = STEMS_DIR / file_hash / name
    if not p.is_file():
        raise HTTPException(404, "No such file")
    return p


def worker_state(now: dt.datetime | None = None) -> dict:
    """The worker's last heartbeat (written by services/stems-worker into app_settings)."""
    hb = appsettings.state_get("stems_worker") or {}
    now = now or dt.datetime.now(dt.timezone.utc)
    seen = hb.get("seenAt")
    online = False
    if seen:
        try:
            online = (now - dt.datetime.fromisoformat(seen)).total_seconds() < WORKER_STALE_S
        except ValueError:
            online = False
    return {**hb, "online": online}


def availability(enabled: bool, worker: dict) -> tuple[bool, str | None]:
    """Can a new split be started? (Stems already made play either way.)"""
    if not enabled:
        return False, "Instrument separation is switched off on this server."
    if not worker.get("online"):
        return False, "The separation worker isn't running on this server."
    if worker.get("blocked"):
        return False, worker["blocked"]
    return True, None


# ---------------------------------------------------------------- state of one song

def _job_view(j: dict | None) -> dict:
    if not j:
        return {"state": "none"}
    return {"state": j["status"], "jobId": j["id"], "progress": round(float(j["progress"] or 0), 3),
            "message": j["message"], "createdAt": j["created_at"].isoformat() if j.get("created_at") else None}


def song_state(song_id: str) -> dict:
    with db.conn() as c:
        row = c.execute("""SELECT ss.file_hash, ss.path, s.manifest, lt.path AS now_path
                           FROM stem_songs ss JOIN stem_sets s ON s.file_hash = ss.file_hash
                           LEFT JOIN LATERAL (SELECT path FROM library_tracks WHERE song_id = ss.song_id LIMIT 1) lt ON true
                           WHERE ss.song_id = %s""", (song_id,)).fetchone()
        job = c.execute("SELECT * FROM stem_jobs WHERE song_id = %s ORDER BY created_at DESC LIMIT 1", (song_id,)).fetchone()
        if row and (row["now_path"] is None or row["path"] is None or row["now_path"] == row["path"]):
            c.execute("UPDATE stem_sets SET used_at = now() WHERE file_hash = %s AND used_at < now() - interval '1 hour'",
                      (row["file_hash"],))
            return {"state": "completed", "hash": row["file_hash"], "manifest": row["manifest"], "progress": 1.0}
    view = _job_view(job)
    if row and view["state"] == "completed":
        view = {"state": "none", "message": "The song's file changed since it was split."}
    return view


# ---------------------------------------------------------------- endpoints

@router.get("/status")
def status(_: Principal = Depends(current_user)):
    s = appsettings.all_settings()
    w = worker_state()
    ok, reason = availability(s["stems_enabled"], w)
    with db.conn() as c:
        q = c.execute("SELECT count(*) FILTER (WHERE status = 'queued') AS queued, "
                      "count(*) FILTER (WHERE status = 'processing') AS processing FROM stem_jobs").fetchone()
    return {"enabled": s["stems_enabled"], "available": ok, "reason": reason, "stems": [x for x in (w.get("stems") or STEMS) if x in STEMS],
            "worker": {k: w.get(k) for k in ("online", "model", "seenAt", "threads", "memLimitMb", "peakMb", "secondsPerMinute", "blocked", "waiting", "busy")},
            "queued": q["queued"], "processing": q["processing"]}


@router.get("/song/{song_id}")
def get_song(song_id: str = PathParam(..., pattern=SONG_ID), _: Principal = Depends(current_user)):
    out = song_state(song_id)
    ok, reason = availability(appsettings.get("stems_enabled"), worker_state())
    return {**out, "available": ok, "reason": reason}


class SplitBody(BaseModel):
    title: str | None = Field(None, max_length=300)
    artist: str | None = Field(None, max_length=300)


@router.post("/song/{song_id}", dependencies=[Depends(rate_limit("stems-split", 30, 3600))])
def split(body: SplitBody, song_id: str = PathParam(..., pattern=SONG_ID), user: Principal = Depends(current_user)):
    now = song_state(song_id)
    if now["state"] in ("completed", "queued", "processing"):
        return now
    ok, reason = availability(appsettings.get("stems_enabled"), worker_state())
    if not ok:
        raise HTTPException(503, reason)
    with db.conn() as c:
        n = c.execute("SELECT count(*) FILTER (WHERE status = 'queued') AS all_q, "
                      "count(*) FILTER (WHERE requested_by = %s AND status IN ('queued','processing')) AS mine FROM stem_jobs",
                      (user.username,)).fetchone()
        if n["all_q"] >= MAX_QUEUE:
            raise HTTPException(429, "The server already has a lot of songs waiting to be split. Try again later.")
        if n["mine"] >= MAX_PER_USER:
            raise HTTPException(429, f"You already have {MAX_PER_USER} songs waiting to be split.")
        c.execute("""INSERT INTO stem_jobs (song_id, title, artist, requested_by, message)
                     VALUES (%s, %s, %s, %s, %s) ON CONFLICT DO NOTHING""",
                  (song_id, body.title, body.artist, user.username, "Waiting for the server"))
    return song_state(song_id)


@router.delete("/song/{song_id}/job")
def cancel(song_id: str = PathParam(..., pattern=SONG_ID), user: Principal = Depends(current_user)):
    with db.conn() as c:
        r = c.execute("""UPDATE stem_jobs SET status = 'cancelled', finished_at = now(), message = 'Cancelled'
                         WHERE song_id = %s AND status IN ('queued','processing') AND (requested_by = %s OR %s)
                         RETURNING id""", (song_id, user.username, user.admin)).fetchone()
    if not r:
        raise HTTPException(404, "Nothing to cancel")
    return song_state(song_id)


@router.get("/file/{file_hash}/{name}")
def get_file(file_hash: str, name: str, _: Principal = Depends(current_user)):
    p = safe_file(file_hash, name)
    kind = "application/json" if name.endswith(".json") else "audio/ogg"
    return FileResponse(p, media_type=kind, headers={"Cache-Control": "private, max-age=31536000, immutable"})


# ---------------------------------------------------------------- mixer settings and presets

@router.get("/mix/{song_id}")
def get_mix(song_id: str = PathParam(..., pattern=SONG_ID), user: Principal = Depends(current_user)):
    with db.conn() as c:
        r = c.execute("SELECT settings FROM stem_mixes WHERE username = %s AND song_id = %s", (user.username, song_id)).fetchone()
    return {"saved": bool(r), "settings": clean_mix(r["settings"]) if r else default_mix()}


@router.put("/mix/{song_id}", dependencies=[Depends(rate_limit("stems-mix", 600, 3600))])
def put_mix(body: dict, song_id: str = PathParam(..., pattern=SONG_ID), user: Principal = Depends(current_user)):
    s = clean_mix(body)
    with db.conn() as c:
        c.execute("""INSERT INTO stem_mixes (username, song_id, settings) VALUES (%s, %s, %s)
                     ON CONFLICT (username, song_id) DO UPDATE SET settings = EXCLUDED.settings, updated_at = now()""",
                  (user.username, song_id, Jsonb(s)))
    return {"saved": True, "settings": s}


@router.delete("/mix/{song_id}")
def delete_mix(song_id: str = PathParam(..., pattern=SONG_ID), user: Principal = Depends(current_user)):
    with db.conn() as c:
        c.execute("DELETE FROM stem_mixes WHERE username = %s AND song_id = %s", (user.username, song_id))
    return {"saved": False, "settings": default_mix()}


@router.get("/presets")
def presets(user: Principal = Depends(current_user)):
    with db.conn() as c:
        rows = c.execute("SELECT name, settings FROM stem_presets WHERE username = %s ORDER BY name", (user.username,)).fetchall()
    return {"presets": [{"name": r["name"], "settings": clean_mix(r["settings"])} for r in rows]}


@router.put("/presets/{name}", dependencies=[Depends(rate_limit("stems-preset", 120, 3600))])
def put_preset(name: str, body: dict, user: Principal = Depends(current_user)):
    name = name.strip()
    if not PRESET_NAME.match(name):
        raise HTTPException(400, "A preset name is 1 to 40 characters")
    with db.conn() as c:
        n = c.execute("SELECT count(*) AS n FROM stem_presets WHERE username = %s AND name <> %s", (user.username, name)).fetchone()["n"]
        if n >= 50:
            raise HTTPException(400, "You have 50 presets already. Delete one first.")
        c.execute("""INSERT INTO stem_presets (username, name, settings) VALUES (%s, %s, %s)
                     ON CONFLICT (username, name) DO UPDATE SET settings = EXCLUDED.settings, updated_at = now()""",
                  (user.username, name, Jsonb(clean_mix(body))))
    return presets(user)


@router.delete("/presets/{name}")
def delete_preset(name: str, user: Principal = Depends(current_user)):
    with db.conn() as c:
        c.execute("DELETE FROM stem_presets WHERE username = %s AND name = %s", (user.username, name.strip()))
    return presets(user)


# ---------------------------------------------------------------- admin: jobs, cache, on/off

@router.get("/jobs")
def jobs(_: Principal = Depends(require_admin)):
    with db.conn() as c:
        rows = c.execute("""SELECT id, song_id, title, artist, status, progress, message, requested_by, created_at,
                            started_at, finished_at, peak_mb, seconds FROM stem_jobs ORDER BY created_at DESC LIMIT 100""").fetchall()
    return {"jobs": [{**r, "created_at": r["created_at"].isoformat(),
                      "started_at": r["started_at"].isoformat() if r["started_at"] else None,
                      "finished_at": r["finished_at"].isoformat() if r["finished_at"] else None} for r in rows]}


@router.get("/cache")
def cache(_: Principal = Depends(require_admin)):
    with db.conn() as c:
        rows = c.execute("""SELECT s.file_hash, s.model, s.bytes, s.created_at, s.used_at,
                            coalesce(json_agg(DISTINCT ss.song_id) FILTER (WHERE ss.song_id IS NOT NULL), '[]') AS songs,
                            (array_agg(j.title ORDER BY j.created_at DESC))[1] AS title,
                            (array_agg(j.artist ORDER BY j.created_at DESC))[1] AS artist
                            FROM stem_sets s LEFT JOIN stem_songs ss ON ss.file_hash = s.file_hash
                            LEFT JOIN stem_jobs j ON j.file_hash = s.file_hash AND j.status = 'completed'
                            GROUP BY s.file_hash ORDER BY s.used_at DESC""").fetchall()
    total = sum(r["bytes"] for r in rows)
    disk = shutil.disk_usage(STEMS_DIR) if STEMS_DIR.exists() else None
    return {"sets": [{"hash": r["file_hash"], "model": r["model"], "bytes": r["bytes"], "songs": r["songs"],
                      "title": r["title"], "artist": r["artist"],
                      "createdAt": r["created_at"].isoformat(), "usedAt": r["used_at"].isoformat()} for r in rows],
            "bytes": total, "diskFree": disk.free if disk else None}


@router.delete("/cache/{file_hash}")
def delete_cache(file_hash: str, _: Principal = Depends(require_admin)):
    if not HASH.match(file_hash):
        raise HTTPException(404, "No such stems")
    with db.conn() as c:
        busy = c.execute("SELECT 1 FROM stem_jobs WHERE file_hash = %s AND status = 'processing'", (file_hash,)).fetchone()
        if busy:
            raise HTTPException(409, "Those stems are being made right now")
        c.execute("DELETE FROM stem_sets WHERE file_hash = %s", (file_hash,))     # stem_songs go with it
    shutil.rmtree(STEMS_DIR / file_hash, ignore_errors=True)
    return cache(_)


class StemsSettings(BaseModel):
    enabled: bool


@router.put("/settings")
def put_settings(body: StemsSettings, admin: Principal = Depends(require_admin)):
    appsettings.put({"stems_enabled": body.enabled}, admin.username)
    return status(admin)
