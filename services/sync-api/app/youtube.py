"""YouTube source: yt-dlp finds the song's video and fetches its audio stream, FFmpeg transcodes it to MP3.

The video is chosen from a YouTube search for "artist - title": title words must be in the video
title, one of the song's artists in the title or channel, and the length close to Spotify's. When the
video writes names in another script ("Masayuki Suzuki" vs "鈴木雅之") the artist can't be compared, so
it neither helps nor hurts. Covers, live, karaoke,
slowed/sped-up and similar versions are rejected unless the Spotify title says so. "Artist - Topic"
channels (YouTube's auto-generated album audio) and "official audio" uploads are preferred.

If YouTube starts asking yt-dlp to prove it isn't a bot, YouTube downloads pause for BOT_PAUSE seconds
instead of hammering it. yt-dlp breaks when YouTube changes; rebuilding the image picks up the latest.
"""
from __future__ import annotations

import logging
import os
import re
import subprocess
import time
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from .songsource import Fetched, NotFound, SourceError, artist_words, display_title, other_version_penalty, phrase_in, \
    title_words, tokens

log = logging.getLogger("youtube")
ACCEPT_SCORE = 3.0
NAME = "youtube"
FFMPEG = os.environ.get("FFMPEG", "ffmpeg")
MP3_QUALITY = os.environ.get("YOUTUBE_MP3_QUALITY", "2")     # LAME VBR: 0 best ... 9 smallest; 2 is ~190 kbps
MAX_BYTES = 80 * 1024 ** 2
SEARCH_RESULTS = 8
BOT_PAUSE = 3600

_blocked_until = 0.0


@dataclass(frozen=True)
class Video:
    id: str
    title: str
    channel: str
    duration_s: int | None

    @property
    def url(self) -> str:
        return f"https://www.youtube.com/watch?v={self.id}"


class YouTubeError(Exception):
    def __init__(self, message: str, temporary: bool = True):
        super().__init__(message)
        self.temporary = temporary


def blocked() -> bool:
    return time.monotonic() < _blocked_until


def _ydl(extra: dict | None = None):
    import yt_dlp     # imported lazily: it's big, and only the song worker needs it
    opts = {"quiet": True, "no_warnings": True, "noprogress": True, "noplaylist": True, "socket_timeout": 30,
            "retries": 3, "cachedir": False, "logger": _QuietLogger()}
    return yt_dlp.YoutubeDL(opts | (extra or {}))


class _QuietLogger:
    def debug(self, msg): pass
    def info(self, msg): pass
    def warning(self, msg): pass
    def error(self, msg): log.debug("yt-dlp: %s", msg)


_PERMANENT = ("video unavailable", "private video", "has been removed", "not available in your country",
              "confirm your age", "members-only", "this live event", "premieres in", "copyright")


def _error(e: Exception) -> YouTubeError:
    """yt-dlp's error -> a short reason; bot checks pause YouTube downloads for a while."""
    global _blocked_until
    text = re.sub(r"\x1b\[[0-9;]*m", "", str(e)).replace("ERROR: ", "")
    low = text.lower()
    if any(p in low for p in _PERMANENT):
        return YouTubeError(text.split(": ", 1)[-1][:200], temporary=False)
    if "not a bot" in low or "sign in to confirm" in low or "http error 429" in low:
        _blocked_until = time.monotonic() + BOT_PAUSE
        return YouTubeError("YouTube is asking to confirm this server isn't a bot; YouTube downloads pause for an hour.")
    return YouTubeError(f"yt-dlp: {text[:200]}")


def search(query: str, n: int = SEARCH_RESULTS) -> list[Video]:
    """YouTube search results (no download)."""
    try:
        with _ydl({"extract_flat": "in_playlist", "skip_download": True}) as y:
            info = y.extract_info(f"ytsearch{n}:{query}", download=False) or {}
    except Exception as e:  # noqa: BLE001 - yt-dlp raises DownloadError and friends
        raise _error(e) from e
    out = []
    for e in info.get("entries") or []:
        if not e or not e.get("id") or len(e["id"]) != 11:
            continue
        dur = e.get("duration")
        out.append(Video(e["id"], e.get("title") or "", e.get("channel") or e.get("uploader") or "",
                         int(dur) if dur else None))
    return out


def score(v: Video, title: str, artists: list[str], duration_s: int | None) -> float | None:
    """How well a search result fits the song; None when it clearly isn't it."""
    want = title_words(title)
    if not want:
        return None
    vt, ch = tokens(v.title), tokens(v.channel)
    vt_set = set(vt)
    hit = sum(w in vt_set for w in want) / len(want)
    if hit < 0.75:
        return None
    s = 2.0 * hit
    s += _artist_points(artists, vt_set | set(ch), v.title + " " + v.channel)
    if ch[-1:] == ["topic"]:                   # "Artist - Topic": YouTube's auto-generated album audio
        s += 1.0
    if phrase_in("official audio", vt) or "audio" in vt_set:
        s += 0.5
    s -= other_version_penalty(vt, title)
    if v.duration_s is not None and v.duration_s > 20 * 60:
        return None
    if duration_s and v.duration_s:
        diff = abs(v.duration_s - duration_s)
        tol = max(8.0, duration_s * 0.07)
        if diff > 3 * tol:
            return None
        s += 1.5 * (1 - min(diff, tol) / tol) - (1.0 if diff > tol else 0.0)
    return s


def _latin(text: str) -> bool:
    return any(ch.isalpha() for ch in text) and all(ord(ch) < 0x250 for ch in text if ch.isalpha())


def _artist_points(artists: list[str], seen: set[str], raw: str) -> float:
    """+1.5 when any listed artist is named; 0 when the video writes names in another script
    ("Masayuki Suzuki" vs "鈴木雅之") so we can't tell; -1 when it plainly names someone else."""
    named = [w for a in artists if (w := artist_words([a]))]
    if not named:
        return 0.0
    if any(all(x in seen for x in w) for w in named):
        return 1.5
    if all(_latin(a) for a in artists[:1]) and re.search(r"[^\x00-ɏ\W\d_]", raw):
        return 0.0
    return -1.0


def choose(videos: list[Video], title: str, artists: list[str], duration_ms: int | None) -> tuple[Video, float] | None:
    dur = round(duration_ms / 1000) if duration_ms else None
    scored = [(v, sc) for v in videos if (sc := score(v, title, artists, dur)) is not None]
    if not scored:
        return None
    best = max(scored, key=lambda x: x[1])
    return best if best[1] >= ACCEPT_SCORE else None


def search_queries(title: str, artists: list[str]) -> list[str]:
    t = display_title(title)
    a = artists[0] if artists else ""
    return [f"{a} - {t}".strip(" -"), f"{a} {t} audio".strip()]


_YT_ID = re.compile(r"^[\w-]{11}$")


def video_id(url: str) -> str | None:
    """YouTube / YouTube Music / youtu.be / shorts link -> video id."""
    try:
        u = urlparse((url or "").strip())
    except ValueError:
        return None
    host = (u.hostname or "").lower().removeprefix("www.").removeprefix("m.").removeprefix("music.")
    if host == "youtu.be":
        vid = u.path.strip("/").split("/")[0]
    elif host == "youtube.com":
        if u.path == "/watch":
            vid = (parse_qs(u.query).get("v") or [""])[0]
        elif u.path.startswith(("/shorts/", "/embed/", "/live/")):
            parts = u.path.split("/")
            vid = parts[2] if len(parts) > 2 else ""
        else:
            vid = ""
    else:
        return None
    return vid if _YT_ID.match(vid or "") else None


def title_from_video(name: str, channel: str | None = None) -> tuple[str, list[str]]:
    """A video title ("Artist - Song (Official Audio)") -> (title, [artist]); the channel is the fallback artist."""
    t = (name or "").strip()
    t = re.sub(r"\s*[\(\[][^\)\]]*\b(official|audio|video|lyrics?|clip|hd|hq|visuali[sz]er)\b[^\)\]]*[\)\]]", "", t,
               flags=re.I)
    if " - " in t:
        a, s = t.split(" - ", 1)
        return s.strip() or t, [a.strip()]
    ch = re.sub(r"\s*-\s*Topic$", "", (channel or "").strip())
    return t or "Untitled", [ch] if ch else []


def download_audio(url: str, workdir: Path, stem: str) -> tuple[Path, dict]:
    """yt-dlp: the best audio-only stream, as YouTube serves it (webm/opus or m4a)."""
    for old in workdir.glob(f"{stem}.*"):
        old.unlink(missing_ok=True)
    try:
        with _ydl({"format": "bestaudio/best", "outtmpl": str(workdir / f"{stem}.%(ext)s"), "max_filesize": MAX_BYTES,
                   "overwrites": True, "continuedl": False}) as y:
            info = y.extract_info(url, download=True) or {}
    except Exception as e:  # noqa: BLE001
        raise _error(e) from e
    files = [p for p in workdir.glob(f"{stem}.*") if not p.name.endswith((".part", ".ytdl"))]
    if not files:
        raise YouTubeError("yt-dlp finished without an audio file (too big, or the stream was cut).")
    return files[0], info


def to_mp3(src: Path, dest: Path) -> None:
    """FFmpeg: any audio -> MP3 (LAME VBR), no video, no source tags (Tune writes its own)."""
    cmd = [FFMPEG, "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-i", str(src), "-vn", "-map_metadata", "-1",
           "-c:a", "libmp3lame", "-q:a", MP3_QUALITY, "-f", "mp3", str(dest)]
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=600)
    except FileNotFoundError as e:
        raise YouTubeError("FFmpeg isn't installed on the server.", temporary=False) from e
    except subprocess.TimeoutExpired as e:
        raise YouTubeError("FFmpeg took too long to convert the audio.") from e
    if r.returncode != 0 or not dest.exists() or dest.stat().st_size < 10_000:
        dest.unlink(missing_ok=True)
        raise YouTubeError(f"FFmpeg couldn't convert the audio: {(r.stderr or '').strip()[-200:]}", temporary=False)


def fetch(job: dict, workdir: Path, on_pick=None) -> Fetched:
    """Blocking: search (unless the job has a link), fetch the audio stream, transcode to MP3."""
    stem = f"job-{job['id']}"
    src = None
    try:
        if job.get("youtube_url"):
            pick = {"url": job["youtube_url"], "title": None, "channel": None, "given": True}
        else:
            found = None
            for q in search_queries(job["title"], job["artists"] or []):
                found = choose(search(q), job["title"], job["artists"] or [], job["duration_ms"])
                if found:
                    break
            if not found:
                raise NotFound("No YouTube video matched this song closely enough (title, artist and length).")
            v, sc = found
            pick = {"url": v.url, "title": v.title, "channel": v.channel, "durationS": v.duration_s, "score": round(sc, 2)}
        if on_pick:
            on_pick(pick)
        src, info = download_audio(pick["url"], workdir, stem)
        mp3 = workdir / f"{stem}.mp3.part"
        to_mp3(src, mp3)
    except YouTubeError as e:
        raise SourceError(str(e), e.temporary) from e
    finally:
        if src is not None:
            src.unlink(missing_ok=True)
    info = {"title": info.get("title"), "channel": info.get("channel") or info.get("uploader"),
            "durationS": info.get("duration"), "codec": info.get("acodec"), "abr": info.get("abr")}
    if pick.get("given"):
        pick |= {"title": info["title"], "channel": info["channel"], "durationS": info["durationS"]}
    return Fetched(mp3, "mp3", pick | {"size": mp3.stat().st_size, "sourceCodec": info["codec"]}, info)
