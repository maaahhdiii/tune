"""Soulseek source (through slskd's REST API): finds the song in other users' shares and downloads it.

Unlike YouTube this is asynchronous: start() searches, ranks the files and enqueues the best one; the
engine then calls poll() every tick until the transfer finishes, fails or stalls, and moves on to the next
candidate (other users / other files) when it does. Files are MP3 (>= 192 kbps) or FLAC.

A file is accepted only when its name has the song's title words, its folder path has the artist (or the
album), its length is within a few seconds of Spotify's, and it isn't another version (live, remix, cover...)
the Spotify title doesn't mention. Users with a free upload slot, short queues and fast uploads rank first.

slskd: https://github.com/slskd/slskd (SLSKD_URL, optional SLSKD_API_KEY sent as X-API-Key). Its finished
downloads land under SLSKD_DOWNLOADS (the same folder mounted in both containers); the file is found there
by name and size, so slskd's exact folder layout doesn't matter.
"""
from __future__ import annotations

import logging
import os
import time
import uuid
from pathlib import Path
from urllib.parse import quote

import httpx

from .songsource import Fetched, NotFound, SourceError, artist_words, display_title, other_version_penalty, \
    title_words, tokens

log = logging.getLogger("soulseek")
NAME = "soulseek"

SLSKD_URL = os.environ.get("SLSKD_URL", "").rstrip("/")
SLSKD_API_KEY = os.environ.get("SLSKD_API_KEY", "").strip()
DOWNLOADS = Path(os.environ.get("SLSKD_DOWNLOADS", "/soulseek"))
SEARCH_WAIT = 25            # seconds of responses we collect per search
MAX_CANDIDATES = 6
STALL_QUEUED = 20 * 60      # remotely queued this long without starting -> next candidate
STALL_PROGRESS = 10 * 60    # no new bytes for this long -> next candidate
MIN_MP3_KBPS = 192
MAX_FLAC_BYTES = 200 * 1024 * 1024
FORMATS = ("mp3", "flac")


def _u(user: str) -> str:
    return quote(user, safe="")


def configured() -> bool:
    return bool(SLSKD_URL)


def _client() -> httpx.Client:
    headers = {"X-API-Key": SLSKD_API_KEY} if SLSKD_API_KEY else {}
    return httpx.Client(base_url=f"{SLSKD_URL}/api/v0", headers=headers, timeout=20)


def _call(c: httpx.Client, method: str, path: str, **kw) -> httpx.Response:
    try:
        r = c.request(method, path, **kw)
    except httpx.HTTPError as e:
        raise SourceError(f"slskd unreachable ({type(e).__name__})") from e
    if r.status_code in (401, 403):
        raise SourceError("slskd refused Tune's request (check SLSKD_API_KEY)", temporary=False)
    if r.status_code == 429 or r.status_code >= 500:
        raise SourceError(f"slskd is busy ({r.status_code})")
    return r


def status() -> dict:
    """{"configured", "connected", "loggedIn", "username"} for the settings screen."""
    if not configured():
        return {"configured": False}
    try:
        with _client() as c:
            r = c.get("/server")
            s = r.json() if r.status_code == 200 else {}
    except (httpx.HTTPError, ValueError):
        return {"configured": True, "connected": False}
    return {"configured": True, "connected": bool(s.get("isConnected")), "loggedIn": bool(s.get("isLoggedIn")),
            "username": s.get("username")}


# ---------------------------------------------------------------- ranking

def _basename(remote: str) -> str:
    return remote.replace("\\", "/").rstrip("/").rsplit("/", 1)[-1]


def _ext(remote: str, given: str | None) -> str:
    e = (given or "").lower().lstrip(".")
    return e or (_basename(remote).rsplit(".", 1)[-1].lower() if "." in _basename(remote) else "")


def score_file(f: dict, peer: dict, title: str, artists: list[str], album: str | None, duration_s: int | None,
               prefer: str = "mp3") -> float | None:
    remote = f.get("filename") or ""
    ext = _ext(remote, f.get("extension"))
    if ext not in FORMATS:
        return None
    size = int(f.get("size") or 0)
    if size < 500 * 1024 or (ext == "flac" and size > MAX_FLAC_BYTES):
        return None
    kbps = f.get("bitRate")
    if ext == "mp3" and kbps and int(kbps) < MIN_MP3_KBPS:
        return None
    parts = remote.replace("\\", "/").split("/")
    name_words = tokens(parts[-1].rsplit(".", 1)[0])
    path_words = set(tokens(" ".join(parts[:-1])))
    want = title_words(title)
    if not want or not all(w in name_words for w in want):
        return None
    s = 3.0
    artist = artist_words(artists)
    in_path = path_words | set(name_words)
    if artist and all(w in in_path for w in artist):
        s += 1.5
    elif album and (aw := tokens(display_title(album))) and all(w in in_path for w in aw):
        s += 0.5
    else:
        return None                 # nothing ties the file to this artist
    extra = len(name_words) - len(want) - sum(w in name_words for w in artist)
    s -= 0.15 * max(0, extra - 2)   # "01 - Song.mp3" beats "Song (Club Mix) [Bootleg].mp3"
    s -= other_version_penalty(name_words + [parts[-2].lower()] if len(parts) > 1 else name_words, title)
    length = f.get("length")
    if duration_s and length:
        diff = abs(int(length) - duration_s)
        if diff > max(6, duration_s * 0.04):
            return None
        s += 1.0 - diff / 6
    elif duration_s:
        s -= 0.5                    # can't check the length
    if ext == prefer:
        s += 1.0
    if ext == "mp3":
        s += 0.5 if (kbps or 0) >= 320 else 0.0
    if peer.get("hasFreeUploadSlot"):
        s += 1.0
    s -= min(2.0, 0.1 * int(peer.get("queueLength") or 0))
    s += min(1.0, int(peer.get("uploadSpeed") or 0) / 2_000_000)
    return s


def rank(responses: list[dict], title: str, artists: list[str], album: str | None, duration_ms: int | None,
         prefer: str = "mp3") -> list[dict]:
    dur = round(duration_ms / 1000) if duration_ms else None
    best_per_user: dict[str, dict] = {}
    for peer in responses or []:
        user = peer.get("username")
        if not user:
            continue
        for f in peer.get("files") or []:
            if f.get("isLocked"):
                continue
            sc = score_file(f, peer, title, artists, album, dur, prefer)
            if sc is None:
                continue
            cand = {"user": user, "filename": f["filename"], "size": int(f.get("size") or 0),
                    "format": _ext(f["filename"], f.get("extension")), "bitRate": f.get("bitRate"),
                    "length": f.get("length"), "score": round(sc, 2)}
            if user not in best_per_user or sc > best_per_user[user]["score"]:
                best_per_user[user] = cand
    return sorted(best_per_user.values(), key=lambda x: -x["score"])[:MAX_CANDIDATES]


# ---------------------------------------------------------------- search + transfers

def search(c: httpx.Client, text: str) -> list[dict]:
    sid = str(uuid.uuid4())
    r = _call(c, "POST", "/searches", json={"id": sid, "searchText": text, "searchTimeout": 15000, "responseLimit": 100,
                                             "fileLimit": 5000, "filterResponses": True})
    if r.status_code >= 400:
        raise SourceError(f"slskd search refused ({r.status_code}): {r.text[:120]}")
    deadline = time.monotonic() + SEARCH_WAIT
    try:
        while time.monotonic() < deadline:
            time.sleep(3)
            st = _call(c, "GET", f"/searches/{sid}").json()
            if st.get("isComplete") or "Completed" in str(st.get("state")):
                break
        return _call(c, "GET", f"/searches/{sid}/responses").json() or []
    finally:
        try:
            c.put(f"/searches/{sid}")            # stop it if still running
            c.delete(f"/searches/{sid}")
        except httpx.HTTPError:
            pass


def queries(title: str, artists: list[str], album: str | None) -> list[str]:
    t = " ".join(tokens(display_title(title)))
    a = " ".join(tokens(artists[0])) if artists else ""
    out = [f"{a} {t}".strip()]
    if album and a:
        out.append(f"{a} {' '.join(tokens(display_title(album)))}")
    return out


def find(job: dict, prefer: str = "mp3") -> list[dict]:
    """Ranked candidates for the song (empty: Soulseek doesn't have it)."""
    with _client() as c:
        for q in queries(job["title"], job["artists"] or [], job.get("album")):
            cands = rank(search(c, q), job["title"], job["artists"] or [], job.get("album"), job.get("duration_ms"),
                         prefer)
            if cands:
                return cands
    return []


def enqueue(cand: dict) -> None:
    with _client() as c:
        try:
            r = c.post(f"/transfers/downloads/{_u(cand['user'])}", json=[{"filename": cand["filename"], "size": cand["size"]}])
        except httpx.HTTPError as e:
            raise SourceError(f"slskd unreachable ({type(e).__name__})") from e
    if r.status_code in (401, 403):
        raise SourceError("slskd refused Tune's request (check SLSKD_API_KEY)", temporary=False)
    # slskd answers 500 when the user is offline ("UserOfflineException"): that's this file, not slskd, so the
    # next candidate is tried instead of retrying the same offline user forever
    if r.status_code == 404 or "offline" in r.text.lower():
        raise NotFound(f"{cand['user']} is offline")
    if r.status_code == 429 or r.status_code >= 500:
        raise SourceError(f"slskd is busy ({r.status_code})")
    if r.status_code >= 400:
        raise NotFound(f"{cand['user']} refused the download ({r.status_code})")


def _transfer(c: httpx.Client, cand: dict) -> dict | None:
    r = _call(c, "GET", f"/transfers/downloads/{_u(cand['user'])}")
    if r.status_code == 404:
        return None
    for d in (r.json() or {}).get("directories") or []:
        for f in d.get("files") or []:
            if f.get("filename") == cand["filename"]:
                return f
    return None


def locate(cand: dict, since: float) -> Path | None:
    """The finished file under the downloads folder (same name and size, newest first)."""
    name = _basename(cand["filename"])
    hits = []
    for p in DOWNLOADS.rglob("*"):
        if ".incomplete" in p.parts:              # slskd's unfinished files
            continue
        try:
            if p.is_file() and not p.name.endswith((".part", ".incomplete")) and p.stat().st_size == cand["size"] \
                    and (p.name == name or p.stem.startswith(name.rsplit(".", 1)[0][:40])) and p.stat().st_mtime >= since - 60:
                hits.append(p)
        except OSError:
            continue
    return max(hits, key=lambda p: p.stat().st_mtime) if hits else None


def poll(cand: dict) -> tuple[str, object]:
    """("done", Fetched) | ("waiting", progress 0..1 or None) | ("failed", reason). cand holds bookkeeping."""
    now = time.time()
    with _client() as c:
        t = _transfer(c, cand)
    if t is None:
        if now - cand.get("enqueuedAt", now) > 120:
            return "failed", "slskd lost the download"
        return "waiting", None
    state = str(t.get("state") or "")
    done = int(t.get("bytesTransferred") or 0)
    if "Succeeded" in state:
        path = locate(cand, cand.get("enqueuedAt", now))
        if not path:
            return "failed", "slskd finished, but the file wasn't found in the downloads folder"
        return "done", Fetched(path, cand["format"], dict(cand))
    if "Completed" in state:                     # Errored / Rejected / TimedOut / Cancelled / Failed
        return "failed", f"{cand['user']}: {state.replace('Completed, ', '').lower() or 'failed'}"
    if done > cand.get("bytes", 0):
        cand["bytes"], cand["movedAt"] = done, now
    started = done > 0 or "InProgress" in state
    if not started and now - cand.get("enqueuedAt", now) > STALL_QUEUED:
        return "failed", f"{cand['user']} kept it queued too long"
    if started and now - cand.get("movedAt", cand.get("enqueuedAt", now)) > STALL_PROGRESS:
        return "failed", f"the download from {cand['user']} stalled"
    pct = t.get("percentComplete")
    return "waiting", (float(pct) / 100 if pct is not None else None)


def cancel(cand: dict, remove_file: bool = True) -> None:
    try:
        with _client() as c:
            t = _transfer(c, cand)
            if t and t.get("id"):
                c.delete(f"/transfers/downloads/{_u(cand['user'])}/{t['id']}", params={"remove": "true"})
    except (SourceError, httpx.HTTPError):
        pass
    if remove_file:
        p = locate(cand, cand.get("enqueuedAt", time.time()))
        if p:
            p.unlink(missing_ok=True)
