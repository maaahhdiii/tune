"""Volume normalisation: how loud each song is, so the apps can play every song at the same level.

Spotify plays everything at about -14 LUFS. Navidrome's files have no ReplayGain tags, so the server
measures each song once with FFmpeg's EBU R128 filter (in the background, at the lowest CPU priority,
a little at a time) and keeps the result in song_loudness. The apps ask for the gain of the songs
they're about to play (GET /library/loudness?ids=…); songs not measured yet go to the front of the line.

FFmpeg reads each song from Navidrome's own /rest/download (the original file), with the service
account: Navidrome's Subsonic "path" is a made-up Artist/Album/NN - Title name, not the real file.
"""
from __future__ import annotations

import logging
import os
import re
import subprocess
import threading
import time
from urllib.parse import urlencode

from fastapi import APIRouter, Depends, HTTPException, Query

from . import db, navidrome
from .auth import Principal, current_user

log = logging.getLogger("loudness")
router = APIRouter(prefix="/library", tags=["loudness"])

TARGET_LUFS = -14.0          # Spotify's "Normal"
MAX_BOOST = 6.0              # never raise a quiet song more than this
MAX_CUT = -15.0
HEADROOM = -1.0              # a boost stops 1 dB below the song's true peak (no clipping)
FFMPEG = os.environ.get("FFMPEG", "ffmpeg")
BUDGET_S = 20                # seconds of measuring per scheduler tick (once a minute)
FILE_TIMEOUT_S = 180

_counted = 0                        # songs measured since start (logged every 100)
_failed = 0
_wanted: dict[str, float] = {}      # song ids the apps asked about that aren't measured yet (asked at)
_lock = threading.Lock()


def gain_db(lufs: float | None, peak_db: float | None) -> float | None:
    """The gain that brings a song to TARGET_LUFS, without clipping when it's raised."""
    if lufs is None:
        return None
    g = TARGET_LUFS - lufs
    if g > 0 and peak_db is not None:
        g = min(g, HEADROOM - peak_db)
    return round(max(MAX_CUT, min(MAX_BOOST, g)), 2)


def source_url(song_id: str) -> str:
    """The original file, from Navidrome (download, not stream: nothing is transcoded or shown as playing)."""
    q = urlencode({"id": song_id, "v": "1.16.1", "c": "tune-sync", **navidrome.service_auth()})
    return f"{navidrome.NAVIDROME_URL}/rest/download?{q}"


_I = re.compile(r"I:\s+(-?[\d.]+|-inf)\s+LUFS")
_PEAK = re.compile(r"Peak:\s+(-?[\d.]+|-inf)\s+dBFS")


def parse(output: str) -> tuple[float | None, float | None]:
    """Integrated loudness and peak from the ebur128 summary (the last ones FFmpeg prints)."""
    i = _I.findall(output)
    p = _PEAK.findall(output)
    val = lambda xs: None if not xs or xs[-1] == "-inf" else float(xs[-1])  # noqa: E731
    return val(i), val(p)


def measure(song_id: str) -> tuple[float | None, float | None]:
    # sample peak, not true peak: true peak oversamples 4x and takes several times longer on this small server;
    # HEADROOM covers the difference
    cmd = [FFMPEG, "-nostats", "-hide_banner", "-nostdin", "-rw_timeout", "30000000", "-i", source_url(song_id),
           "-map", "0:a:0", "-af", "ebur128=peak=sample:framelog=quiet", "-f", "null", "-"]
    try:
        cmd = ["nice", "-n", "19", *cmd]
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=FILE_TIMEOUT_S, errors="replace")
    except FileNotFoundError:          # no `nice` in the image
        r = subprocess.run(cmd[3:], capture_output=True, text=True, timeout=FILE_TIMEOUT_S, errors="replace")
    lufs, peak = parse(r.stderr)
    if lufs is None and r.returncode != 0:
        last = (r.stderr.strip().splitlines() or ["ffmpeg failed"])[-1]
        raise RuntimeError(re.sub(r"([?&](t|s|u)=)[^&\s]+", r"\1…", last)[:200])     # no credentials in the table
    return lufs, peak


def _next_batch(limit: int) -> list[dict]:
    with _lock:
        asked = sorted(_wanted, key=_wanted.get)[:limit]
    with db.conn() as c:
        rows = []
        if asked:
            rows = c.execute("""SELECT lt.song_id, lt.path FROM library_tracks lt
                                LEFT JOIN song_loudness sl ON sl.song_id = lt.song_id
                                WHERE lt.song_id = ANY(%s) AND (sl.song_id IS NULL OR sl.path IS DISTINCT FROM lt.path)""",
                             (asked,)).fetchall()
            with _lock:
                for a in asked:
                    if a not in {r["song_id"] for r in rows}:
                        _wanted.pop(a, None)
        if len(rows) < limit:
            rows += c.execute("""SELECT lt.song_id, lt.path FROM library_tracks lt
                                 LEFT JOIN song_loudness sl ON sl.song_id = lt.song_id
                                 WHERE lt.path IS NOT NULL AND (sl.song_id IS NULL OR sl.path IS DISTINCT FROM lt.path)
                                 ORDER BY lt.seen_at DESC LIMIT %s""", (limit - len(rows),)).fetchall()
    seen, out = set(), []
    for r in rows:
        if r["song_id"] not in seen:
            seen.add(r["song_id"]); out.append(r)
    return out


def tick(budget_s: float = BUDGET_S) -> dict:
    """Measures songs for up to [budget_s] seconds. Called by the scheduler once a minute."""
    start, done, failed = time.monotonic(), 0, 0
    while time.monotonic() - start < budget_s:
        batch = _next_batch(5)
        if not batch:
            break
        for r in batch:
            if time.monotonic() - start >= budget_s:
                break
            lufs = peak = None
            err = None
            try:
                lufs, peak = measure(r["song_id"])
                if lufs is None:
                    err = "silent"
            except Exception as e:  # noqa: BLE001 - one bad file shouldn't stop the rest
                err = str(e)[:200]
            with db.conn() as c:
                c.execute("""INSERT INTO song_loudness (song_id, path, lufs, peak_db, error, measured_at)
                             VALUES (%s,%s,%s,%s,%s, now()) ON CONFLICT (song_id) DO UPDATE SET path = EXCLUDED.path,
                             lufs = EXCLUDED.lufs, peak_db = EXCLUDED.peak_db, error = EXCLUDED.error, measured_at = now()""",
                          (r["song_id"], r["path"], lufs, peak, err))
            with _lock:
                _wanted.pop(r["song_id"], None)
            done += 1
            failed += err is not None
    global _counted, _failed
    before, _counted, _failed = _counted, _counted + done, _failed + failed
    if done and _counted // 100 > before // 100:
        log.info("measured the loudness of %d songs since start (%d could not be measured)", _counted, _failed)
    return {"measured": done, "failed": failed} if done else {}


@router.get("/loudness")
def loudness(ids: str = Query("", max_length=20000), _: Principal = Depends(current_user)):
    """{"gains": {songId: dB}} for the songs measured; the others are measured next."""
    wanted = [i for i in dict.fromkeys(x.strip() for x in ids.split(",")) if i][:500]
    if not wanted:
        raise HTTPException(422, "Give the song ids (ids=a,b,c)")
    with db.conn() as c:
        rows = c.execute("SELECT song_id, lufs, peak_db FROM song_loudness WHERE song_id = ANY(%s)", (wanted,)).fetchall()
    gains = {r["song_id"]: gain_db(r["lufs"], r["peak_db"]) for r in rows}
    missing = [i for i in wanted if i not in gains]
    if missing:
        now = time.time()
        with _lock:
            for i in missing[:100]:
                _wanted.setdefault(i, now)
            while len(_wanted) > 2000:
                _wanted.pop(min(_wanted, key=_wanted.get))
    return {"gains": {k: v for k, v in gains.items() if v is not None}, "target": TARGET_LUFS}


@router.get("/loudness/summary")
def summary(_: Principal = Depends(current_user)):
    with db.conn() as c:
        r = c.execute("""SELECT (SELECT count(*) FROM library_tracks WHERE path IS NOT NULL) AS total,
                                (SELECT count(*) FROM song_loudness WHERE lufs IS NOT NULL) AS measured""").fetchone()
    return {"total": r["total"], "measured": r["measured"]}
