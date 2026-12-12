"""The separation worker: takes queued jobs from Postgres (stem_jobs, see sync-api migration 012), one at a
time, and splits each song in a child process that exits afterwards (so all its memory goes back).

Safety on a small shared server (it must never take memory other containers need):
  - the container has its own memory cap and no swap (compose), and this process asks the kernel to pick
    it first if memory runs out (oom_score_adj 1000): a split can fail, the rest of the server can't;
  - before every 7.8 s window it checks the whole host's free memory (/proc/meminfo inside a container
    shows the host's) and memory pressure, and waits while either is short;
  - lowest CPU priority (nice 19), 1–2 threads, one job at a time;
  - nothing runs unless an admin switched the feature on (app_settings stems_enabled).
It writes a heartbeat (app_settings "state:stems_worker") every 15 s; the apps read it to say whether
splitting is possible right now and why not.
"""
from __future__ import annotations

import datetime as dt
import hashlib
import json
import logging
import multiprocessing as mp
import os
import random
import resource
import shutil
import string
import time
import urllib.parse
import urllib.request
from pathlib import Path

import psycopg
from psycopg.rows import dict_row
from psycopg.types.json import Jsonb

from . import dsp, separate

log = logging.getLogger("stems-worker")
DB = os.environ["DATABASE_URL"]
STEMS_DIR = Path(os.environ.get("STEMS_DIR", "/stems"))
# "dsp": signal processing (dsp.py), 4 stems, little memory. "model": the htdemucs_6s AI model, 6 stems,
# which needs well over 1.3 GB on this server (measured 2026-12-12).
METHOD = os.environ.get("STEMS_METHOD", "dsp")
MODEL = os.environ.get("STEMS_MODEL", "/models/htdemucs_6s.onnx")
MODEL_NAME = "dsp-v1" if METHOD == "dsp" else os.environ.get("STEMS_MODEL_NAME", "htdemucs_6s")
STEM_NAMES = dsp.STEMS if METHOD == "dsp" else separate.STEMS
THREADS = int(os.environ.get("STEMS_THREADS", "2"))
NEED_MB = int(os.environ.get("STEMS_NEED_MB", "600" if METHOD == "dsp" else "1100"))
HOST_RESERVE_MB = int(os.environ.get("STEMS_HOST_RESERVE_MB", "400"))   # left for everything else on the host
PRESSURE_MAX = float(os.environ.get("STEMS_PRESSURE_MAX", "10"))  # host memory "some avg10" (%)
MAX_MINUTES = float(os.environ.get("STEMS_MAX_MINUTES", "15"))
NAVIDROME = os.environ.get("NAVIDROME_URL", "http://navidrome:4533")
HEARTBEAT_S = 15


# ---------------------------------------------------------------- small helpers

def db():
    return psycopg.connect(DB, row_factory=dict_row, autocommit=True)


def setting(c, key: str, default):
    r = c.execute("SELECT value FROM app_settings WHERE key = %s", (key,)).fetchone()
    return r["value"] if r else default


def heartbeat(**extra) -> None:
    with db() as c:
        prev = setting(c, "state:stems_worker", {}) or {}
        hb = {**prev, "seenAt": dt.datetime.now(dt.timezone.utc).isoformat(), "model": MODEL_NAME, "threads": THREADS,
              "memLimitMb": mem_limit_mb(), "needMb": NEED_MB, "stems": list(STEM_NAMES), **extra}
        c.execute("""INSERT INTO app_settings (key, value, updated_by) VALUES ('state:stems_worker', %s, 'stems-worker')
                     ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()""", (Jsonb(hb),))


def mem_limit_mb() -> int | None:
    try:
        v = Path("/sys/fs/cgroup/memory.max").read_text().strip()
        return None if v == "max" else int(v) // 2**20
    except (OSError, ValueError):
        return None


def host_available_mb() -> int | None:
    try:
        for line in Path("/proc/meminfo").read_text().splitlines():
            if line.startswith("MemAvailable:"):
                return int(line.split()[1]) // 1024
    except OSError:
        pass
    return None


def own_mb() -> int:
    """Memory this process already holds (a running split counts it as its own, not as taken)."""
    try:
        for line in Path("/proc/self/status").read_text().splitlines():
            if line.startswith("VmRSS:"):
                return int(line.split()[1]) // 1024
    except OSError:
        pass
    return 0


def pressure() -> float:
    try:
        first = Path("/proc/pressure/memory").read_text().splitlines()[0]
        return float(first.split("avg10=")[1].split()[0])
    except (OSError, IndexError, ValueError):
        return 0.0


def room(held_mb: int = 0) -> str | None:
    """Why a window can't run now (None = it can). held_mb: what the split already holds, which it reuses."""
    lim = mem_limit_mb()
    if lim is not None and lim < NEED_MB:
        return f"The worker's memory cap ({lim} MB) is below what the model needs ({NEED_MB} MB)."
    avail = host_available_mb()
    if avail is not None and avail + held_mb < NEED_MB + HOST_RESERVE_MB:
        return f"Waiting for free memory on the server ({avail} MB free, {NEED_MB + HOST_RESERVE_MB} MB needed)."
    if pressure() > PRESSURE_MAX:
        return "Waiting: the server is short of memory right now."
    return None


def source_url(song_id: str) -> str:
    salt = "".join(random.choices(string.ascii_lowercase + string.digits, k=10))
    token = hashlib.md5((os.environ["NAVIDROME_PASSWORD"] + salt).encode()).hexdigest()
    q = urllib.parse.urlencode({"id": song_id, "u": os.environ["NAVIDROME_USER"], "t": token, "s": salt,
                                "v": "1.16.1", "c": "tune-stems"})
    return f"{NAVIDROME}/rest/download?{q}"


# ---------------------------------------------------------------- one job (in a child process)

def _update(job_id: int, **cols) -> None:
    sets = ", ".join(f"{k} = %s" for k in cols)
    with db() as c:
        c.execute(f"UPDATE stem_jobs SET {sets} WHERE id = %s AND status = 'processing'", (*cols.values(), job_id))


def run_job(job: dict) -> None:
    try:
        os.nice(19)
    except OSError:
        pass
    try:
        Path("/proc/self/oom_score_adj").write_text("1000")
    except OSError:
        pass
    work = STEMS_DIR / ".work" / str(job["id"])
    shutil.rmtree(work, ignore_errors=True)
    work.mkdir(parents=True)
    started = time.monotonic()
    last = [0.0]

    def check():
        with db() as c:
            r = c.execute("SELECT status FROM stem_jobs WHERE id = %s", (job["id"],)).fetchone()
        if not r or r["status"] != "processing":
            raise separate.Cancelled()
        waited = False
        while (why := room(own_mb())) is not None:
            if not waited:
                _update(job["id"], message=why)
                waited = True
            time.sleep(5)
            with db() as c:
                r = c.execute("SELECT status FROM stem_jobs WHERE id = %s", (job["id"],)).fetchone()
            if not r or r["status"] != "processing":
                raise separate.Cancelled()
        if waited:
            _update(job["id"], message="Splitting")

    def progress(lo, hi, msg):
        def f(x):
            now = time.monotonic()
            if now - last[0] >= 2 or x >= 1:
                last[0] = now
                _update(job["id"], progress=round(lo + (hi - lo) * x, 3), message=msg)
        return f

    try:
        # 1. the original file, and its fingerprint
        _update(job["id"], message="Reading the song", progress=0.0)
        src = work / "source"
        h = hashlib.sha256()
        with urllib.request.urlopen(source_url(job["song_id"]), timeout=60) as r, open(src, "wb") as f:
            if "xml" in (r.headers.get("Content-Type") or "") or "json" in (r.headers.get("Content-Type") or ""):
                raise RuntimeError("Navidrome didn't send the file")
            while chunk := r.read(1 << 16):
                h.update(chunk); f.write(chunk)
        file_hash = h.hexdigest()
        with db() as c:
            c.execute("UPDATE stem_jobs SET file_hash = %s WHERE id = %s", (file_hash, job["id"]))
            path = (c.execute("SELECT path FROM library_tracks WHERE song_id = %s LIMIT 1", (job["song_id"],)).fetchone() or {}).get("path")
            have = c.execute("SELECT 1 FROM stem_sets WHERE file_hash = %s AND model = %s", (file_hash, MODEL_NAME)).fetchone()
        dest = STEMS_DIR / file_hash
        if have and (dest / "manifest.json").is_file():        # the same file was split before (another id)
            _finish(job, file_hash, path, None, time.monotonic() - started)
            return
        # 2. decode, 3. split, 4. encode
        raw = work / "mix.f32"
        total = separate.decode(str(src), raw, MAX_MINUTES * 60)
        src.unlink()
        check()
        if METHOD == "dsp":
            levels = dsp.split(raw, work, total, progress(0.02, 0.9, "Splitting"), check)
        else:
            _update(job["id"], message="Loading the model", progress=0.02)
            sess = separate.session(MODEL, THREADS)
            levels = separate.split(sess, raw, work, total, progress(0.03, 0.9, "Splitting"), check)
            del sess
        raw.unlink()
        part = STEMS_DIR / (file_hash + ".part")
        shutil.rmtree(part, ignore_errors=True)
        part.mkdir()
        chunks = separate.encode(work, total, part, progress(0.9, 0.99, "Saving the stems"), check, STEM_NAMES)
        seconds = time.monotonic() - started
        m = separate.manifest(file_hash, MODEL_NAME, total, chunks, levels, seconds, STEM_NAMES)
        separate.write_manifest(part, m)
        shutil.rmtree(dest, ignore_errors=True)
        part.rename(dest)
        _finish(job, file_hash, path, m, seconds, total)
    except separate.Cancelled:
        pass                                  # the job row already says cancelled; the files go below
    except Exception as e:  # noqa: BLE001 - every failure ends the job with a reason
        log.exception("job %s failed", job["id"])
        with db() as c:
            c.execute("""UPDATE stem_jobs SET status = 'failed', finished_at = now(), message = %s
                         WHERE id = %s AND status = 'processing'""", (str(e)[:300] or "Failed", job["id"]))
    finally:
        shutil.rmtree(work, ignore_errors=True)
        for p in STEMS_DIR.glob("*.part"):
            shutil.rmtree(p, ignore_errors=True)


def _finish(job: dict, file_hash: str, path: str | None, m: dict | None, seconds: float, total: int | None = None) -> None:
    peak = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss // 1024
    with db() as c:
        if m is not None:
            size = sum(p.stat().st_size for p in (STEMS_DIR / file_hash).iterdir())
            c.execute("""INSERT INTO stem_sets (file_hash, model, manifest, bytes) VALUES (%s, %s, %s, %s)
                         ON CONFLICT (file_hash) DO UPDATE SET manifest = EXCLUDED.manifest, bytes = EXCLUDED.bytes,
                         model = EXCLUDED.model, created_at = now(), used_at = now()""", (file_hash, MODEL_NAME, Jsonb(m), size))
        c.execute("""INSERT INTO stem_songs (song_id, file_hash, path) VALUES (%s, %s, %s)
                     ON CONFLICT (song_id) DO UPDATE SET file_hash = EXCLUDED.file_hash, path = EXCLUDED.path""",
                  (job["song_id"], file_hash, path))
        c.execute("""UPDATE stem_jobs SET status = 'completed', progress = 1, finished_at = now(), message = 'Ready',
                     peak_mb = %s, seconds = %s WHERE id = %s""", (peak, round(seconds, 1), job["id"]))
    if total:
        spm = round(seconds / (total / separate.SR / 60), 1)
        heartbeat(peakMb=peak, secondsPerMinute=spm)
        log.info("job %s done: %s", job["id"], json.dumps({"peakMb": peak, "seconds": round(seconds, 1), "secondsPerMinute": spm}))


# ---------------------------------------------------------------- the loop

def claim() -> dict | None:
    with db() as c:
        return c.execute("""UPDATE stem_jobs SET status = 'processing', started_at = now(), progress = 0, message = 'Starting'
                            WHERE id = (SELECT id FROM stem_jobs WHERE status = 'queued' ORDER BY created_at
                                        LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING *""").fetchone()


def recover() -> None:
    """Jobs left 'processing' by a restart go back to the queue (their files are half made)."""
    with db() as c:
        c.execute("UPDATE stem_jobs SET status = 'queued', progress = 0, message = 'Waiting for the server' WHERE status = 'processing'")
    shutil.rmtree(STEMS_DIR / ".work", ignore_errors=True)
    for p in STEMS_DIR.glob("*.part"):
        shutil.rmtree(p, ignore_errors=True)


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    STEMS_DIR.mkdir(parents=True, exist_ok=True)
    (STEMS_DIR / ".ndignore").touch(exist_ok=True)     # Navidrome: not music
    recover()
    ctx = mp.get_context("spawn")
    beat = 0.0
    while True:
        try:
            with db() as c:
                enabled = bool(setting(c, "stems_enabled", False))
            why = room() if enabled else None
            lim = mem_limit_mb()
            blocked = why if (why and lim is not None and lim < NEED_MB) else None    # waiting for memory isn't "blocked"
            if time.monotonic() - beat >= HEARTBEAT_S:
                heartbeat(blocked=blocked, waiting=why, busy=None)
                beat = time.monotonic()
            job = claim() if enabled and why is None else None
            if not job:
                time.sleep(5)
                continue
            log.info("job %s: song %s", job["id"], job["song_id"])
            p = ctx.Process(target=run_job, args=(job,), daemon=True)
            p.start()
            limit = time.monotonic() + 3 * 3600
            while p.is_alive() and time.monotonic() < limit:
                p.join(HEARTBEAT_S)
                heartbeat(blocked=None, waiting=None, busy=job["id"])
                beat = time.monotonic()
            if p.is_alive():
                p.kill()
                p.join()
            if p.exitcode not in (0, None):
                reason = ("The server ran out of memory while splitting this song." if p.exitcode in (-9, 137)
                          else f"The split stopped unexpectedly (code {p.exitcode}).")
                with db() as c:
                    c.execute("""UPDATE stem_jobs SET status = 'failed', finished_at = now(), message = %s
                                 WHERE id = %s AND status = 'processing'""", (reason, job["id"]))
                shutil.rmtree(STEMS_DIR / ".work" / str(job["id"]), ignore_errors=True)
        except Exception:  # noqa: BLE001 - a database hiccup shouldn't end the worker
            log.exception("worker loop")
            time.sleep(15)


if __name__ == "__main__":
    main()
