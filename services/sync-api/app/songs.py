"""Downloads, one song at a time, with fallback sources: Soulseek first, then YouTube (order is a setting).

This is how Tune gets music: any Spotify song (imported, or found with search) can be downloaded, and
automatic mode works through the missing songs, liked ones first. One job per song:

  queued -> searching -> downloading -> done   (file saved; Navidrome + the matcher make it playable)
                     `-> the source doesn't have it / keeps failing -> next source -> ... -> not_found | failed

  * Soulseek (soulseek.py, through slskd): searches, ranks files (title, artist, length, quality, peer
    speed), downloads the best one and falls back to the next users' files when a transfer fails or stalls.
  * YouTube (youtube.py): yt-dlp picks the best matching video and fetches its audio; FFmpeg makes an MP3.

Every file gets the Spotify metadata written into it (title, artists, album, track/disc number, year,
ISRC, cover) and is saved as /music/Tune/<album artist>/<album>/<NN - title>.<mp3|flac>. Navidrome's watcher
picks it up and the library watcher re-matches: the ISRC (or exact title/artist/album) links it to the
Spotify track, which becomes playable in the app. Nothing is deleted except on an explicit request.

Limits: one search/conversion at a time, `songs_per_hour` source attempts per hour, at most
SOULSEEK_MAX_ACTIVE Soulseek transfers at once, and nothing while the disk has under MIN_FREE_BYTES free.
"""
from __future__ import annotations

import logging
import os
import re
import shutil
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, Query
from psycopg.types.json import Jsonb
from pydantic import BaseModel, Field

from . import appsettings, db, soulseek, youtube
from .auth import Principal, current_user, rate_limit, require_admin
from .normalize import song_key
from .songsource import Fetched, NotFound, SourceError

log = logging.getLogger("songs")
router = APIRouter(prefix="/songs", tags=["songs"])

MUSIC_DIR = Path(os.environ.get("SONGS_DIR", "/music/Tune"))
WORK_DIR = Path(os.environ.get("SONGS_WORK_DIR", str(MUSIC_DIR / ".incoming")))
MIN_FREE_BYTES = int(float(os.environ.get("SONGS_MIN_FREE_GB", "3")) * 1024 ** 3)
SOURCES = {"soulseek": soulseek, "youtube": youtube}
LABELS = {"soulseek": "Soulseek", "youtube": "YouTube"}
MAX_ATTEMPTS = 3              # temporary errors per source before moving on
SOULSEEK_MAX_ACTIVE = 3
STUCK_AFTER = timedelta(minutes=20)
SCAN_GRACE = timedelta(minutes=30)
AUTO_BATCH = 20
JSON_COLS = {"pick", "candidates", "tried"}

_lock = threading.Lock()


def retry_delay(attempts: int) -> timedelta:
    return timedelta(minutes=10 * 2 ** max(0, attempts - 1))


def enabled_sources(order: list[str] | None = None) -> list[str]:
    """Configured sources, in the given order (None: the settings' order). Soulseek only when slskd is configured.
    A source that's paused for now (YouTube asking for a bot check) still counts: its jobs wait instead of failing."""
    order = list(appsettings.get("song_sources")) if order is None else order
    return [s for s in order if s in SOURCES and (s != "soulseek" or soulseek.configured())]


# ---------------------------------------------------------------- files and tags

_UNSAFE = re.compile(r'[<>:"/\\|?*\x00-\x1f]+')


def safe_name(text: str, fallback: str = "Unknown") -> str:
    t = _UNSAFE.sub(" ", text or "").strip().strip(".")
    t = re.sub(r"\s+", " ", t)[:120].strip()
    return t or fallback


def target_path(meta: dict, fmt: str) -> Path:
    artist = safe_name(meta.get("album_artist") or (meta.get("artists") or [""])[0], "Unknown artist")
    album = safe_name(meta.get("album") or "", "Singles")
    title = safe_name(meta["title"], "Untitled")
    n = meta.get("track_number")
    name = f"{int(n):02d} - {title}.{fmt}" if n else f"{title}.{fmt}"
    return MUSIC_DIR / artist / album / name


def _id3(path: Path, meta: dict, cover: tuple[bytes, str] | None) -> None:
    from mutagen.id3 import APIC, ID3, TALB, TDRC, TIT2, TPE1, TPE2, TPOS, TRCK, TSRC, TXXX, ID3NoHeaderError

    old_cover = None
    try:
        old = ID3(path)
        pics = old.getall("APIC")
        old_cover = pics[0] if pics else None
        old.delete(path)
    except ID3NoHeaderError:
        pass
    tags = ID3()
    artists = meta.get("artists") or ["Unknown artist"]
    tags.add(TIT2(encoding=3, text=meta["title"]))
    tags.add(TPE1(encoding=3, text=artists))
    tags.add(TPE2(encoding=3, text=meta.get("album_artist") or artists[0]))
    if meta.get("album"):
        tags.add(TALB(encoding=3, text=meta["album"]))
    if meta.get("track_number"):
        total = meta.get("total_tracks")
        tags.add(TRCK(encoding=3, text=f"{meta['track_number']}/{total}" if total else str(meta["track_number"])))
    if meta.get("disc_number"):
        tags.add(TPOS(encoding=3, text=str(meta["disc_number"])))
    if meta.get("year"):
        tags.add(TDRC(encoding=3, text=meta["year"]))
    if meta.get("isrc"):
        tags.add(TSRC(encoding=3, text=meta["isrc"].upper()))
    if meta.get("source_url"):
        tags.add(TXXX(encoding=3, desc="TUNE_SOURCE", text=meta["source_url"]))
    if meta.get("spotify_id"):
        tags.add(TXXX(encoding=3, desc="SPOTIFY_TRACK_ID", text=meta["spotify_id"]))
    if cover:
        tags.add(APIC(encoding=3, mime=cover[1], type=3, desc="Cover", data=cover[0]))
    elif old_cover is not None:
        tags.add(old_cover)
    tags.save(path, v2_version=4)


def _flac(path: Path, meta: dict, cover: tuple[bytes, str] | None) -> None:
    from mutagen.flac import FLAC, Picture

    f = FLAC(path)
    keep_pictures = not cover
    f.delete()
    if not keep_pictures:
        f.clear_pictures()
    artists = meta.get("artists") or ["Unknown artist"]
    values = {"TITLE": meta["title"], "ARTIST": artists, "ALBUMARTIST": meta.get("album_artist") or artists[0],
              "ALBUM": meta.get("album"), "TRACKNUMBER": str(meta["track_number"]) if meta.get("track_number") else None,
              "TRACKTOTAL": str(meta["total_tracks"]) if meta.get("total_tracks") else None,
              "DISCNUMBER": str(meta["disc_number"]) if meta.get("disc_number") else None, "DATE": meta.get("year"),
              "ISRC": (meta.get("isrc") or "").upper() or None, "TUNE_SOURCE": meta.get("source_url"),
              "SPOTIFY_TRACK_ID": meta.get("spotify_id")}
    for k, v in values.items():
        if v:
            f[k] = v if isinstance(v, list) else [v]
    if cover:
        pic = Picture()
        pic.type, pic.mime, pic.desc, pic.data = 3, cover[1], "Cover", cover[0]
        f.add_picture(pic)
    f.save()


def write_tags(path: Path, fmt: str, meta: dict, cover: tuple[bytes, str] | None) -> None:
    (_flac if fmt == "flac" else _id3)(path, meta, cover)


def fetch_cover(url: str | None) -> tuple[bytes, str] | None:
    import httpx
    if not url:
        return None
    try:
        r = httpx.get(url, timeout=15, follow_redirects=True)
    except httpx.HTTPError:
        return None
    mime = r.headers.get("content-type", "").split(";")[0]
    if r.status_code != 200 or mime not in ("image/jpeg", "image/png") or len(r.content) > 4 * 1024 * 1024:
        return None
    return r.content, mime


def free_bytes() -> int:
    for p in (MUSIC_DIR, MUSIC_DIR.parent):
        try:
            return shutil.disk_usage(p).free
        except OSError:
            continue
    return 0


def _remove_file(path: str) -> bool:
    p = Path(path)
    try:
        if MUSIC_DIR.resolve() not in p.resolve().parents:
            return False
        p.unlink(missing_ok=True)
        for d in (p.parent, p.parent.parent):          # drop album/artist folders that became empty
            if d != MUSIC_DIR and d.exists() and not any(d.iterdir()):
                d.rmdir()
        return True
    except OSError:
        return False


# ---------------------------------------------------------------- job bookkeeping

_cache: tuple[float, dict, dict] | None = None

# ---- one download per song: Spotify lists the same recording on the single, the album, the remaster, the
# deluxe edition and compilations, each with its own track id. Those are "twins": same first artist and
# title (song_key) and lengths within the matcher's tolerance, so the one file matches all of them.
TWIN_MAX_MS = 15_000          # matching.DURATION_MAX_S: a longer gap is another edit (radio edit, live...)
WANTED = ("queued", "searching", "downloading", "done")


def job_key(j: dict) -> str:
    return song_key((j.get("artists") or j.get("artist_names") or [""])[0], j.get("title"))


def twins(a_ms: int | None, b_ms: int | None) -> bool:
    return not a_ms or not b_ms or abs(a_ms - b_ms) <= TWIN_MAX_MS


def find_twin(index: dict[str, list[dict]], key: str, duration_ms: int | None, spotify_id: str | None = None,
              skip_id: int | None = None) -> dict | None:
    """Another job for the same song, preferring the one furthest along (done, downloading...)."""
    if not key:
        return None
    found = [j for j in index.get(key, ()) if j["id"] != skip_id and (not spotify_id or j.get("spotify_id") != spotify_id)
             and twins(duration_ms, j.get("duration_ms"))]
    return min(found, key=lambda j: (WANTED[::-1].index(j["status"]) if j["status"] in WANTED else 9, j["id"]),
               default=None)


def _index(rows) -> dict[str, list[dict]]:
    out: dict[str, list[dict]] = {}
    for r in rows:
        if r["status"] in WANTED and (k := job_key(r)):
            out.setdefault(k, []).append(r)
    return out


def _load_cache(max_age: float) -> tuple[dict, dict]:
    global _cache
    if _cache and time.monotonic() - _cache[0] < max_age:
        return _cache[1], _cache[2]
    try:
        with db.conn() as c:
            rows = c.execute("""SELECT id, spotify_id, title, artists, duration_ms, status, source, message, progress,
                                       finished_at FROM song_jobs WHERE status <> 'cancelled'""").fetchall()
    except Exception:  # noqa: BLE001 - no database (unit tests) or not migrated yet
        return {}, {}
    _cache = (time.monotonic(), {r["spotify_id"]: r for r in rows if r["spotify_id"]}, _index(rows))
    return _cache[1], _cache[2]


def track_jobs(max_age: float = 10.0) -> dict[str, dict]:
    """Jobs by Spotify track id (cancelled ones left out), cached briefly for the list endpoints."""
    return _load_cache(max_age)[0]


def job_for_track(r: dict) -> dict | None:
    """The track's own job, or its twin's: one download serves every release of the song."""
    sid = r.get("spotify_id")
    own = track_jobs().get(sid) if sid else None
    return own or find_twin(_load_cache(10.0)[1], job_key(r), r.get("duration_ms"), sid)


def reset_cache() -> None:
    global _cache
    _cache = None


def job_state(job: dict) -> tuple[str, str] | None:
    """The track state the app shows for a job (the existing state names, so the app needs no change)."""
    st, label = job["status"], LABELS.get(job.get("source"), job.get("source") or "")
    if st == "queued":
        return "queued", job.get("message") or f"Waiting to download from {label}."
    if st == "searching":
        return "searching", f"Searching {label}."
    if st == "downloading":
        return "downloading", job.get("message") or f"Downloading from {label}."
    if st == "done":
        done = job.get("finished_at")
        if done and datetime.now(timezone.utc) - done < SCAN_GRACE:
            return "scanning", f"Downloaded from {label}. Waiting for Navidrome to scan the file."
        return "imported", (f"Downloaded from {label}, but the file couldn't be matched to this song. "
                            "Check it in Missing music, or retry with another source.")
    if st == "not_found":
        return "unavailable", job.get("message") or "None of the sources had this song."
    if st == "failed":
        return "failed", job.get("message") or "The download failed."
    return None


def _update(jid: int, **cols) -> None:
    vals = [Jsonb(v) if k in JSON_COLS else v for k, v in cols.items()]
    sets = ", ".join(f"{k} = %s" for k in cols)
    with db.conn() as c:
        c.execute(f"UPDATE song_jobs SET {sets}, updated_at = now() WHERE id = %s", (*vals, jid))
    reset_cache()


def _now() -> datetime:
    return datetime.now(timezone.utc)


def advance(job: dict, result: str, message: str) -> str:
    """The current source gave up on this song: next source, or the end."""
    src = job["source"]
    tried = list(job.get("tried") or []) + [{"source": src, "result": result, "message": message,
                                             "at": _now().isoformat()}]
    order = list(job["sources"] or [])
    rest = order[order.index(src) + 1:] if src in order else []
    nxt = next((s for s in enabled_sources(rest) if s), None)
    if nxt:
        _update(job["id"], status="queued", source=nxt, attempts=0, next_try_at=_now(), pick=None, candidates=[],
                progress=None, tried=tried, message=f"{LABELS[src]}: {message} Trying {LABELS[nxt]} next.")
        return "next"
    final = "not_found" if all(t["result"] == "not_found" for t in tried) else "failed"
    summary = " ".join(f"{LABELS.get(t['source'], t['source'])}: {t['message']}" for t in tried)
    _update(job["id"], status=final, tried=tried, pick=None, candidates=[], progress=None, finished_at=_now(),
            message=summary[:1000])
    return final


def _temporary(job: dict, e: Exception) -> str:
    if job["attempts"] < MAX_ATTEMPTS:
        _update(job["id"], status="queued", next_try_at=_now() + retry_delay(job["attempts"]),
                message=f"{LABELS[job['source']]}: {e} Retrying automatically.")
        return "retry"
    return advance(job, "failed", str(e))


def _meta(job: dict) -> dict:
    meta = {"title": job["title"], "artists": list(job["artists"] or []), "album": job["album"],
            "spotify_id": job["spotify_id"]}
    if not job["spotify_id"]:
        return meta
    with db.conn() as c:
        r = c.execute("""SELECT st.title, st.artist_names, st.album_name, st.track_number, st.disc_number, st.isrc,
                                coalesce(st.image_url, sa.image_url) AS image, sa.artist_names AS album_artists,
                                sa.release_date, sa.total_tracks
                         FROM spotify_tracks st LEFT JOIN spotify_albums sa ON sa.spotify_id = st.album_id
                         WHERE st.spotify_id = %s""", (job["spotify_id"],)).fetchone()
    if r:
        meta.update(title=r["title"], artists=list(r["artist_names"] or meta["artists"]), album=r["album_name"],
                    track_number=r["track_number"], disc_number=r["disc_number"], isrc=r["isrc"], image=r["image"],
                    album_artist=(r["album_artists"] or [None])[0], year=(r["release_date"] or "")[:4] or None,
                    total_tracks=r["total_tracks"])
    return meta


def finalize(job: dict, got: Fetched) -> None:
    """Tags the downloaded file with the song's metadata and moves it into the library."""
    meta = _meta(job)
    meta["source_url"] = got.pick.get("url") or (f"soulseek://{got.pick.get('user')}/{got.pick.get('filename')}"
                                                 if got.pick.get("user") else None)
    if not meta["title"] or not meta["artists"]:               # a bare YouTube link without metadata
        t, a = youtube.title_from_video(got.info.get("title") or "", got.info.get("channel"))
        meta["title"] = meta["title"] or t
        meta["artists"] = meta["artists"] or a or ["Unknown artist"]
        _update(job["id"], title=meta["title"], artists=meta["artists"])
    dest = target_path(meta, got.fmt)
    if dest.exists() and str(dest) != (job.get("file_path") or ""):
        dest = dest.with_name(f"{dest.stem} [{job['id']}]{dest.suffix}")
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_name(dest.name + ".part")
    try:
        shutil.move(str(got.path), tmp)                         # may cross filesystems (Soulseek downloads)
        try:
            write_tags(tmp, got.fmt, meta, fetch_cover(meta.get("image")))
        except Exception as e:  # noqa: BLE001 - mutagen raises many types for broken files
            raise SourceError(f"the file is damaged ({type(e).__name__})", temporary=False) from e
        os.replace(tmp, dest)
    finally:
        tmp.unlink(missing_ok=True)
    old = job.get("file_path")
    if old and old != str(dest):
        _remove_file(old)
    size = dest.stat().st_size
    _update(job["id"], status="done", file_path=str(dest), file_size=size, file_format=got.fmt, progress=1.0,
            pick=got.pick, finished_at=_now(), message=f"Saved from {LABELS[job['source']]}. "
                                                       "Navidrome adds it to the library within a minute.")
    log.info("song saved", extra={"job": job["id"], "source": job["source"], "format": got.fmt, "bytes": size})


# ---------------------------------------------------------------- running sources

def _run_youtube(job: dict) -> str:
    WORK_DIR.mkdir(parents=True, exist_ok=True)

    def picked(p: dict) -> None:
        _update(job["id"], status="downloading", pick=p,
                message=f"Downloading from YouTube: {p.get('title') or p['url']}")
    got = None
    try:
        got = youtube.fetch(job, WORK_DIR, picked)
        finalize(job, got)
        return "done"
    finally:
        if got and got.path.exists():
            got.path.unlink(missing_ok=True)


def _soulseek_try_next(job: dict, cands: list[dict], reason: str | None) -> str:
    busy: SourceError | None = None
    while cands:
        cand = cands.pop(0)
        try:
            soulseek.enqueue(cand)
        except NotFound as e:
            reason = str(e)
            continue
        except SourceError as e:
            # slskd couldn't take this one right now: try the next file; if none works, retry the song later
            if not e.temporary:
                raise
            busy, reason = e, str(e)
            continue
        cand.update(enqueuedAt=time.time(), bytes=0)
        _update(job["id"], status="downloading", pick=cand, candidates=cands, progress=0.0,
                message=f"Downloading from Soulseek ({cand['format'].upper()}, from {cand['user']}).")
        return "downloading"
    if busy is not None:
        return _temporary(job, busy)
    return advance(job, "not_found", f"no user could deliver it ({reason})." if reason else
                   "no matching file (title, artist, length and quality).")


def _run_soulseek(job: dict) -> str:
    cands = soulseek.find(job, appsettings.get("soulseek_prefer"))
    return _soulseek_try_next(job, cands, None)


def _twin_step(job: dict) -> str | None:
    """Before searching: the same song from another release, already saved or on its way? Then don't fetch it twice."""
    if not job.get("artists") or job.get("youtube_url"):
        return None
    with db.conn() as c:
        rows = c.execute("""SELECT id, spotify_id, title, artists, duration_ms, status, source, file_path, file_size,
                                   file_format FROM song_jobs
                            WHERE id <> %s AND artists[1] = %s AND status IN ('searching', 'downloading', 'done')""",
                         (job["id"], job["artists"][0])).fetchall()
    twin = find_twin(_index(rows), job_key(job), job.get("duration_ms"), job.get("spotify_id"), job["id"])
    if not twin:
        return None
    if twin["status"] == "done":
        _update(job["id"], status="done", source=twin["source"], file_path=twin["file_path"], file_size=twin["file_size"],
                file_format=twin["file_format"], progress=None, finished_at=_now(),
                message=f"Same song as download #{twin['id']}: already saved, so it isn't downloaded twice.")
        return "duplicate"
    _update(job["id"], status="queued", next_try_at=_now() + timedelta(minutes=10), attempts=max(0, job["attempts"] - 1),
            message="Waiting: the same song is downloading from another album.")
    return "waiting"


def run_step(job: dict) -> str:
    """Runs the job's current source on a claimed job; returns what happened."""
    if (twin := _twin_step(job)) is not None:
        return twin
    if free_bytes() < MIN_FREE_BYTES:
        _update(job["id"], status="queued", next_try_at=_now() + timedelta(hours=1), attempts=max(0, job["attempts"] - 1),
                message=f"Paused: less than {MIN_FREE_BYTES // 1024 ** 3} GB free on the music disk.")
        return "paused"
    if job["source"] not in enabled_sources([job["source"]]):
        return advance(job, "failed", "this source isn't configured.")
    if job["source"] == "youtube" and youtube.blocked():
        _update(job["id"], status="queued", next_try_at=_now() + timedelta(hours=1), attempts=max(0, job["attempts"] - 1),
                message="YouTube downloads are paused: YouTube asked to confirm this server isn't a bot. "
                        "Tune tries again later.")
        return "paused"
    try:
        return _run_soulseek(job) if job["source"] == "soulseek" else _run_youtube(job)
    except NotFound as e:
        return advance(job, "not_found", str(e))
    except SourceError as e:
        return _temporary(job, e) if e.temporary else advance(job, "failed", str(e))
    except OSError as e:
        log.warning("song file error: %s", e)
        return advance(job, "failed", f"couldn't write the file to the music folder ({type(e).__name__}).")


def poll_soulseek() -> dict:
    out = {"saved": 0, "switched": 0}
    with db.conn() as c:
        jobs = c.execute("SELECT * FROM song_jobs WHERE status = 'downloading' AND source = 'soulseek'").fetchall()
    for job in jobs:
        # one song's trouble never stops the others (an error here used to stall the whole queue)
        try:
            _poll_one(dict(job), out)
        except Exception as e:  # noqa: BLE001
            log.warning("soulseek job %s: %s", job["id"], e)
            try:
                _temporary(dict(job), e if isinstance(e, SourceError) else SourceError(str(e)))
            except Exception:  # noqa: BLE001
                log.exception("couldn't requeue soulseek job %s", job["id"])
    return {k: v for k, v in out.items() if v}


def _poll_one(job: dict, out: dict) -> None:
    cand = dict(job["pick"] or {})
    try:
        what, val = soulseek.poll(cand)
    except SourceError as e:
        log.info("slskd poll failed: %s", e)
        return
    if what == "waiting":
        if val is not None or cand != job["pick"]:
            _update(job["id"], progress=val, pick=cand)
        return
    if what == "done":
        try:
            finalize(job, val)
            try:
                soulseek.cancel(cand, remove_file=False)   # clears slskd's record; the file was moved
            except SourceError as e:
                log.info("slskd cleanup failed: %s", e)
            out["saved"] += 1
            return
        except (SourceError, OSError) as e:
            val = str(e)
    try:
        soulseek.cancel(cand)
    except SourceError as e:
        log.info("slskd cancel failed: %s", e)
    out["switched"] += 1
    _soulseek_try_next(job, list(job["candidates"] or []), str(val))


def tick() -> dict:
    """Scheduler entry (every 30 s): follows Soulseek transfers, then starts the next queued job."""
    if not _lock.acquire(blocking=False):
        return {}
    try:
        with db.conn() as c:
            c.execute("""UPDATE song_jobs SET status = 'queued', message = 'Interrupted; retrying.', updated_at = now()
                         WHERE status = 'searching' AND updated_at < now() - %s""", (STUCK_AFTER,))
            c.execute("""UPDATE song_jobs SET status = 'queued', message = 'Interrupted; retrying.', updated_at = now()
                         WHERE status = 'downloading' AND source = 'youtube' AND updated_at < now() - %s""",
                      (STUCK_AFTER,))
        try:
            out = poll_soulseek() if soulseek.configured() else {}
        except Exception:  # noqa: BLE001  (following transfers must never stop new songs from starting)
            log.exception("following Soulseek transfers failed")
            out = {}
        per_hour = int(appsettings.get("songs_per_hour"))
        with db.conn() as c:
            used = c.execute("SELECT count(*) AS n FROM song_jobs WHERE started_at > now() - interval '1 hour' "
                             "AND origin NOT IN ('manual', 'link')").fetchone()["n"]
            # Songs someone picked (Download, a link) go first and aren't held back by the hourly pace,
            # which is for the background work (automatic mode, "download all").
            picked_only = used >= per_hour
            sl_busy = c.execute("SELECT count(*) AS n FROM song_jobs WHERE status = 'downloading' AND source = 'soulseek'"
                                ).fetchone()["n"] >= SOULSEEK_MAX_ACTIVE
            job = c.execute("""
                UPDATE song_jobs SET status = 'searching', message = NULL, attempts = attempts + 1,
                       started_at = now(), updated_at = now()
                WHERE id = (SELECT id FROM song_jobs WHERE status = 'queued' AND next_try_at <= now()
                              AND (source <> 'soulseek' OR NOT %s)
                              AND (NOT %s OR origin IN ('manual', 'link'))
                            ORDER BY origin NOT IN ('manual', 'link'), (origin = 'auto'), id LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING *""", (sl_busy, picked_only)).fetchone()
        reset_cache()
        if job:
            st = run_step(dict(job))
            out[st] = out.get(st, 0) + 1
        return out
    finally:
        _lock.release()


def kick() -> None:
    threading.Thread(target=tick, daemon=True, name="songs-now").start()


def queue_tracks(rows: list[dict], origin: str, by: str | None, sources: list[str] | None = None) -> dict:
    srcs = enabled_sources(sources)
    if not srcs:
        raise HTTPException(503, "No song source is configured")
    created = existing = 0
    with db.conn() as c:
        index = _index(c.execute("SELECT id, spotify_id, title, artists, duration_ms, status, origin FROM song_jobs "
                                 "WHERE status <> 'cancelled'").fetchall())
        for r in rows:
            twin = find_twin(index, job_key(r), r["duration_ms"], r["spotify_id"])
            if twin and twin["status"] in WANTED:
                # the same song from another release is queued or saved already: that one download serves both
                if twin["status"] == "queued" and origin == "manual" and twin["origin"] != "manual":
                    c.execute("UPDATE song_jobs SET origin = 'manual', next_try_at = now(), updated_at = now() "
                              "WHERE id = %s AND status = 'queued'", (twin["id"],))
                    twin["origin"] = "manual"
                    created += 1
                else:
                    existing += 1
                continue
            row = c.execute("""
                INSERT INTO song_jobs (spotify_id, title, artists, album, duration_ms, sources, source, origin, requested_by)
                VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s)
                ON CONFLICT (spotify_id) DO UPDATE SET status = 'queued', attempts = 0, next_try_at = now(),
                    sources = EXCLUDED.sources, source = EXCLUDED.source, pick = NULL, candidates = '[]', tried = '[]',
                    progress = NULL, message = NULL, origin = EXCLUDED.origin, requested_by = EXCLUDED.requested_by,
                    updated_at = now()
                  WHERE (song_jobs.status IN ('failed', 'not_found', 'cancelled') AND EXCLUDED.origin <> 'auto')
                     -- picking a song that's waiting in the background queue moves it to the front
                     OR (song_jobs.status = 'queued' AND EXCLUDED.origin = 'manual' AND song_jobs.origin <> 'manual')
                RETURNING (xmax = 0) AS inserted""",
                (r["spotify_id"], r["title"], r["artist_names"] or [], r["album_name"], r["duration_ms"], srcs, srcs[0],
                 origin, by)).fetchone()
            if row:                      # new, or re-queued / moved to the front
                created += 1
                if k := job_key(r):      # twins later in this same request (an album and its deluxe edition)
                    index.setdefault(k, []).append({"id": -1 - created, "spotify_id": r["spotify_id"], "status": "queued",
                                                    "duration_ms": r["duration_ms"], "origin": origin})
            else:
                existing += 1
    reset_cache()
    return {"queued": created, "alreadyQueued": existing}


def dedupe_queue() -> dict:
    """Takes out waiting jobs for a song that another release already has a job for (queued before twins were
    recognised). The track keeps showing the twin's state, and that one download makes both playable."""
    with db.conn() as c:
        rows = c.execute("SELECT id, spotify_id, title, artists, duration_ms, status, origin FROM song_jobs "
                         "WHERE status <> 'cancelled' ORDER BY id").fetchall()
        drop, to_front = [], set()
        for group in _index(rows).values():
            keep: list[dict] = []                # one job per cluster of lengths, the one furthest along
            for j in sorted(group, key=lambda j: (WANTED[::-1].index(j["status"]), j["id"])):
                twin = next((k for k in keep if twins(k["duration_ms"], j["duration_ms"])), None)
                if twin is None or j["status"] != "queued":
                    keep.append(j)
                    continue
                drop.append(j["id"])
                if j["origin"] == "manual" and twin["status"] == "queued" and twin["origin"] != "manual":
                    to_front.add(twin["id"])
        if drop:
            c.execute("DELETE FROM song_jobs WHERE id = ANY(%s) AND status = 'queued'", (drop,))
        if to_front:
            c.execute("UPDATE song_jobs SET origin = 'manual', updated_at = now() WHERE id = ANY(%s)", (list(to_front),))
    reset_cache()
    if drop:
        log.info("took %d duplicate songs out of the download queue", len(drop))
    return {"removed": len(drop)} if drop else {}


def auto_queue() -> dict:
    """Automatic mode: keeps up to AUTO_BATCH missing songs queued, liked songs first."""
    if not appsettings.get("songs_auto") or not enabled_sources():
        return {}
    from . import missing
    with db.conn() as c:
        pending = c.execute("SELECT count(*) AS n FROM song_jobs WHERE status = 'queued'").fetchone()["n"]
        known = {r["spotify_id"] for r in c.execute("SELECT spotify_id FROM song_jobs WHERE spotify_id IS NOT NULL")}
    if pending >= AUTO_BATCH:
        return {}
    cands = [r for r in missing._load() if r["spotify_id"] not in known and missing.track_state(r)[0] == "missing"]
    cands.sort(key=lambda r: not r["liked"])
    res = queue_tracks(cands[:AUTO_BATCH - pending], "auto", "tune")
    return {"queued": res["queued"]} if res["queued"] else {}


# ---------------------------------------------------------------- API

def _job_out(r: dict) -> dict:
    return {"id": r["id"], "spotifyId": r["spotify_id"], "title": r["title"], "artists": r["artists"] or [],
            "album": r["album"], "status": r["status"], "source": r["source"], "sources": r["sources"],
            "message": r["message"], "progress": r["progress"], "pick": r["pick"], "tried": r["tried"],
            "file": r["file_path"], "size": r["file_size"], "format": r["file_format"], "origin": r["origin"],
            "requestedBy": r["requested_by"], "createdAt": r["created_at"], "updatedAt": r["updated_at"],
            "finishedAt": r["finished_at"], "nextTryAt": r["next_try_at"] if r["status"] == "queued" else None}


@router.get("/summary")
def summary(_: Principal = Depends(current_user)):
    with db.conn() as c:
        counts = {r["status"]: r["n"] for r in c.execute("SELECT status, count(*) AS n FROM song_jobs GROUP BY status")}
        used = c.execute("SELECT count(*) AS n FROM song_jobs WHERE started_at > now() - interval '1 hour'").fetchone()["n"]
    v = appsettings.all_settings()
    return {"counts": counts, "auto": v["songs_auto"], "perHour": v["songs_per_hour"], "startedLastHour": used,
            "youtubePaused": youtube.blocked(),
            "order": v["song_sources"], "enabled": enabled_sources(), "soulseekPrefer": v["soulseek_prefer"],
            "soulseek": soulseek.status(), "freeGb": round(free_bytes() / 1024 ** 3, 1), "folder": str(MUSIC_DIR)}


@router.get("/jobs")
def jobs(status: str | None = None, limit: int = Query(100, ge=1, le=500), offset: int = Query(0, ge=0),
         _: Principal = Depends(current_user)):
    with db.conn() as c:
        rows = c.execute("""SELECT * FROM song_jobs WHERE (%(s)s::text IS NULL OR status = %(s)s)
                            ORDER BY status NOT IN ('searching', 'downloading'), updated_at DESC
                            LIMIT %(l)s OFFSET %(o)s""", {"s": status, "l": limit, "o": offset}).fetchall()
    return [_job_out(r) for r in rows]


class RequestBody(BaseModel):
    kind: str = Field(pattern="^(track|playlist|album|artist|liked|all)$")
    id: str | None = Field(None, max_length=300)     # Spotify track/playlist/album/artist id (album: or an album key)
    sources: list[str] | None = None      # e.g. ["youtube"] to skip Soulseek; default: the configured order


def _tracks_for(kind: str, ident: str | None) -> list[dict]:
    from . import catalog, missing
    # Songs found with search or on an album/artist page come from the Spotify catalog: fetch what isn't stored.
    if kind == "track" and ident and not ident.startswith("file:") and catalog.connected():
        catalog.ensure_track(ident)
    elif kind == "album" and ident and "|" not in ident and catalog.connected():
        catalog.ensure_album(ident)
    elif kind == "artist" and ident and catalog.connected():
        catalog.ensure_artist(ident)
    stored_playlist = True
    if kind == "playlist":
        with db.conn() as c:
            stored_playlist = bool(c.execute("SELECT 1 FROM spotify_playlists WHERE spotify_id = %s AND NOT deleted",
                                             (ident,)).fetchone())
    rows = missing._load(include_catalog=kind in ("track", "album", "artist") or not stored_playlist)
    if kind == "playlist":
        if stored_playlist:
            with db.conn() as c:
                ids = {r["track_id"] for r in c.execute(
                    "SELECT track_id FROM spotify_playlist_tracks WHERE playlist_id = %s", (ident,))}
        else:                       # someone else's playlist found with search
            try:
                ids = set(catalog.playlist(ident)["tracks"]) if catalog.connected() else set()
            except catalog.CatalogError as e:
                raise HTTPException(404, str(e))
        rows = [r for r in rows if r["spotify_id"] in ids]
    elif kind == "track":
        rows = [r for r in rows if r["spotify_id"] == ident]
    elif kind == "album":
        rows = [r for r in rows if r["album_id"] == ident
                or missing.album_key((r["artist_names"] or [""])[0], r["album_name"]) == ident]
    elif kind == "artist":
        with db.conn() as c:
            ids = {r["spotify_id"] for r in c.execute("SELECT spotify_id FROM spotify_tracks WHERE %s = ANY(artist_ids)",
                                                       (ident,))}
        rows = [r for r in rows if r["spotify_id"] in ids]
    elif kind == "liked":
        rows = [r for r in rows if r["liked"]]
    # Never re-download what's playable, nor guess for songs waiting on the user's match decision.
    return [r for r in rows if missing.track_state(r)[0] not in ("in_library", "needs_review")]


def _check_sources(sources: list[str] | None) -> list[str] | None:
    if sources is None:
        return None
    bad = [s for s in sources if s not in SOURCES]
    if bad or not sources:
        raise HTTPException(422, f"Sources must be among {sorted(SOURCES)}")
    if not enabled_sources(sources):
        raise HTTPException(503, "None of those sources is configured")
    return sources


@router.post("/requests", dependencies=[Depends(rate_limit("songs", 300, 3600))])
def create_request(body: RequestBody, user: Principal = Depends(require_admin)):
    if body.kind in ("track", "playlist", "album", "artist") and not body.id:
        raise HTTPException(422, "id is required for this kind")
    rows = _tracks_for(body.kind, body.id)
    # Everything the user picks goes first; "all my liked / missing songs" is background work at the hourly pace.
    origin = "bulk" if body.kind in ("liked", "all") else "manual"
    res = queue_tracks(rows, origin, user.username, _check_sources(body.sources))
    if res["queued"] or res["alreadyQueued"]:
        kick()
    return res | {"note": None if rows else "Nothing to download: those songs are playable already."}


class LinkBody(BaseModel):
    url: str = Field(max_length=500)
    spotifyId: str | None = Field(None, max_length=100)     # use this video for that song (replaces a wrong pick)
    title: str | None = Field(None, max_length=300)
    artists: list[str] | None = None
    album: str | None = Field(None, max_length=300)


@router.post("/links", dependencies=[Depends(rate_limit("songs", 300, 3600))])
def add_link(body: LinkBody, user: Principal = Depends(require_admin)):
    vid = youtube.video_id(body.url)
    if not vid:
        raise HTTPException(422, "Not a YouTube video link")
    url = f"https://www.youtube.com/watch?v={vid}"
    with db.conn() as c:
        if body.spotifyId:
            t = c.execute("SELECT spotify_id, title, artist_names, album_name, duration_ms FROM spotify_tracks "
                          "WHERE spotify_id = %s", (body.spotifyId,)).fetchone()
            if not t:
                raise HTTPException(404, "Unknown track")
            busy = c.execute("SELECT 1 FROM song_jobs WHERE spotify_id = %s AND status IN ('searching', 'downloading')",
                             (body.spotifyId,)).fetchone()
            if busy:
                raise HTTPException(409, "This song is downloading right now; try again when it's done")
            row = c.execute("""
                INSERT INTO song_jobs (spotify_id, title, artists, album, duration_ms, sources, source, youtube_url,
                                       origin, requested_by)
                VALUES (%s, %s, %s, %s, %s, '{youtube}', 'youtube', %s, 'link', %s)
                ON CONFLICT (spotify_id) DO UPDATE SET youtube_url = EXCLUDED.youtube_url, sources = '{youtube}',
                    source = 'youtube', status = 'queued', attempts = 0, next_try_at = now(), pick = NULL,
                    candidates = '[]', tried = '[]', progress = NULL, message = NULL, origin = 'link',
                    requested_by = EXCLUDED.requested_by, updated_at = now()
                RETURNING *""", (t["spotify_id"], t["title"], t["artist_names"] or [], t["album_name"], t["duration_ms"],
                                 url, user.username)).fetchone()
        else:
            row = c.execute("""
                INSERT INTO song_jobs (title, artists, album, sources, source, youtube_url, origin, requested_by)
                VALUES (%s, %s, %s, '{youtube}', 'youtube', %s, 'link', %s) RETURNING *""",
                (body.title or "", [a for a in (body.artists or []) if a][:10], body.album, url, user.username)).fetchone()
    reset_cache()
    kick()
    return _job_out(row)


class RetryBody(BaseModel):
    sources: list[str] | None = None


@router.post("/jobs/{job_id}/retry", dependencies=[Depends(rate_limit("songs", 300, 3600))])
def retry(job_id: int, body: RetryBody | None = None, _: Principal = Depends(require_admin)):
    srcs = enabled_sources(_check_sources(body.sources if body else None))
    with db.conn() as c:
        cur = c.execute("SELECT youtube_url FROM song_jobs WHERE id = %s", (job_id,)).fetchone()
        if cur and cur["youtube_url"] and not (body and body.sources):
            srcs = ["youtube"]                                   # a job from a link keeps its link
        row = c.execute("""UPDATE song_jobs SET status = 'queued', attempts = 0, next_try_at = now(), message = NULL,
                                  sources = %s, source = %s, pick = NULL, candidates = '[]', tried = '[]', progress = NULL,
                                  youtube_url = CASE WHEN %s THEN youtube_url ELSE NULL END, updated_at = now()
                           WHERE id = %s AND status NOT IN ('searching', 'downloading') RETURNING *""",
                        (srcs, srcs[0], srcs == ["youtube"], job_id)).fetchone()
    if not row:
        raise HTTPException(404, "No such job, or it's downloading right now")
    reset_cache()
    kick()
    return _job_out(row)


@router.delete("/jobs/{job_id}")
def cancel(job_id: int, deleteFile: bool = False, _: Principal = Depends(require_admin)):
    with db.conn() as c:
        row = c.execute("SELECT * FROM song_jobs WHERE id = %s", (job_id,)).fetchone()
        if not row:
            raise HTTPException(404, "No such job")
        if row["status"] == "searching" or (row["status"] == "downloading" and row["source"] == "youtube"):
            raise HTTPException(409, "It's downloading right now; try again in a minute")
    if row["status"] == "downloading" and row["source"] == "soulseek" and row["pick"]:
        soulseek.cancel(dict(row["pick"]))
    removed = bool(deleteFile and row["file_path"] and _remove_file(row["file_path"]))
    _update(job_id, status="cancelled", progress=None, message="Cancelled" + (" and the file deleted." if removed else "."),
            **({"file_path": None} if removed else {}))
    return {"cancelled": True, "fileDeleted": removed}


@router.get("/search/youtube", dependencies=[Depends(rate_limit("songs-search", 60, 3600))])
def search_youtube(q: str = Query(..., min_length=2, max_length=200), spotifyId: str | None = None,
                   _: Principal = Depends(require_admin)):
    """YouTube results to pick from by hand (scored against the Spotify track when one is given)."""
    try:
        videos = youtube.search(q)
    except youtube.YouTubeError as e:
        raise HTTPException(502, str(e)) from e
    t = None
    if spotifyId:
        with db.conn() as c:
            t = c.execute("SELECT title, artist_names, duration_ms FROM spotify_tracks WHERE spotify_id = %s",
                          (spotifyId,)).fetchone()
    out = []
    for v in videos:
        sc = youtube.score(v, t["title"], t["artist_names"] or [],
                           round(t["duration_ms"] / 1000) if t["duration_ms"] else None) if t else None
        out.append({"id": v.id, "url": v.url, "title": v.title, "channel": v.channel, "durationS": v.duration_s,
                    "score": round(sc, 2) if sc is not None else None})
    return out


@router.get("/search/soulseek", dependencies=[Depends(rate_limit("songs-search", 60, 3600))])
def search_soulseek(spotifyId: str, _: Principal = Depends(require_admin)):
    """The Soulseek files Tune would choose for a song, best first (takes ~25 s)."""
    if not soulseek.configured():
        raise HTTPException(503, "Soulseek (slskd) is not configured")
    with db.conn() as c:
        t = c.execute("SELECT spotify_id AS id, title, artist_names AS artists, album_name AS album, duration_ms "
                      "FROM spotify_tracks WHERE spotify_id = %s", (spotifyId,)).fetchone()
    if not t:
        raise HTTPException(404, "Unknown track")
    try:
        return soulseek.find(dict(t), appsettings.get("soulseek_prefer"))
    except SourceError as e:
        raise HTTPException(502, str(e)) from e
