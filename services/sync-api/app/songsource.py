"""Shared pieces of the per-song sources (soulseek.py, youtube.py) used by the job engine in songs.py."""
from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass, field
from pathlib import Path

from .normalize import clean_artist, clean_title


class SourceError(RuntimeError):
    """The source failed. temporary=True: worth retrying the same source later (busy, network)."""

    def __init__(self, message: str, temporary: bool = True):
        super().__init__(message)
        self.temporary = temporary


class NotFound(RuntimeError):
    """The source doesn't have this song (the next source is tried)."""


@dataclass
class Fetched:
    path: Path                 # the downloaded file (the engine tags and moves it)
    fmt: str                   # "mp3" | "flac"
    pick: dict = field(default_factory=dict)
    info: dict = field(default_factory=dict)


_FEAT = re.compile(r"[\(\[][^\)\]]*\b(feat|ft|featuring|with|remaster(ed)?|\d{4}\s+mix)\b\.?[^\)\]]*[\)\]]", re.I)
_TRAILING = re.compile(r"\s+(feat\.?|ft\.?|featuring)\s+.*$|\s+-\s+[^-]*\b(remaster(ed)?|\d{4}\s+mix)\b.*$", re.I)
_NONWORD = re.compile(r"[\W_]+", re.U)

# Versions that are a different recording than the studio track (unless the Spotify title says so).
OTHER_VERSIONS = ("live", "cover", "karaoke", "instrumental", "remix", "8d", "slowed", "sped up", "nightcore", "reverb",
                  "acoustic", "piano version", "tutorial", "reaction", "teaser", "trailer", "bass boosted", "1 hour",
                  "10 hours", "loop", "mashup", "lesson", "how to play", "drum cover", "guitar cover", "concert",
                  "unplugged", "extended", "a cappella", "acapella", "demo", "radio rip")


def tokens(text: str) -> list[str]:
    """Unicode-aware folding (keeps Arabic, Cyrillic, CJK... that the ASCII fold would erase)."""
    t = unicodedata.normalize("NFKD", text or "")
    t = "".join(ch for ch in t if not unicodedata.combining(ch)).lower().replace("&", " and ")
    return _NONWORD.sub(" ", t).split()


def display_title(title: str) -> str:
    """"Song (feat. X) - Remastered 2011" -> "Song" for searching."""
    t = _FEAT.sub(" ", title or "")
    t = _TRAILING.sub("", t)
    return re.sub(r"\s+", " ", t).strip() or (title or "")


def title_words(title: str) -> list[str]:
    return clean_title(title).split() or tokens(display_title(title))


def artist_words(artists: list[str]) -> list[str]:
    if not artists:
        return []
    return clean_artist(artists[0]).split() or tokens(artists[0])


def phrase_in(phrase: str, words: list[str]) -> bool:
    return f" {phrase} " in f" {' '.join(words)} "


def other_version_penalty(candidate_words: list[str], title: str, per_hit: float = 2.5) -> float:
    """Penalty for "live", "remix", "cover"... in a candidate when the Spotify title doesn't have them."""
    want = tokens(title)
    return sum(per_hit for bad in OTHER_VERSIONS if phrase_in(bad, candidate_words) and not phrase_in(bad, want))
