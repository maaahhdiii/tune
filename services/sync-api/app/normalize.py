"""Text normalization shared by import and (later) matching.

Strips noise that differs between Spotify and file tags (featuring credits,
remaster notes, accents, punctuation) but keeps real variants such as
"live", "remix", "acoustic" so different recordings don't collapse together.
"""
import html
import re
import unicodedata
from functools import lru_cache

_BRACKETED_FEAT = re.compile(r"[\(\[][^\)\]]*\b(feat|ft|featuring|with)\b\.?[^\)\]]*[\)\]]", re.I)
_TRAILING_FEAT = re.compile(r"\s+(feat\.?|ft\.?|featuring)\s+.*$", re.I)
_BRACKETED_REMASTER = re.compile(r"[\(\[][^\)\]]*\b(remaster(ed)?|\d{4}\s+mix|deluxe|bonus track)\b[^\)\]]*[\)\]]", re.I)
_DASH_REMASTER = re.compile(r"\s+-\s+[^-]*\b(remaster(ed)?|\d{4}\s+mix)\b.*$", re.I)
_NON_ALNUM = re.compile(r"[^0-9a-z]+")


def _fold(text: str) -> str:
    text = unicodedata.normalize("NFKD", text)
    text = "".join(ch for ch in text if not unicodedata.combining(ch))
    text = text.lower().replace("&", " and ")
    return _NON_ALNUM.sub(" ", text).strip()


def clean_title(title: str) -> str:
    t = title or ""
    t = _BRACKETED_FEAT.sub(" ", t)
    t = _TRAILING_FEAT.sub("", t)
    t = _BRACKETED_REMASTER.sub(" ", t)
    t = _DASH_REMASTER.sub("", t)
    return _fold(t)


def clean_artist(artist: str) -> str:
    a = _TRAILING_FEAT.sub("", artist or "")
    a = _fold(a)
    return a[4:] if a.startswith("the ") else a


def norm_key(primary_artist: str, title: str) -> str:
    return f"{clean_artist(primary_artist)}|{clean_title(title)}"


_NON_WORD_U = re.compile(r"[\W_]+", re.U)


def _ufold(text: str) -> str:
    """Like _fold, but keeps every script (Japanese, Cyrillic, Arabic...) instead of erasing it.
    Accents come off Latin letters only: a Japanese voiced mark changes the word."""
    if text.isascii():
        return _NON_WORD_U.sub(" ", text.lower().replace("&", " and ")).strip()
    out, prev = [], ""
    for ch in unicodedata.normalize("NFKD", text):
        if unicodedata.combining(ch) and prev and ord(prev) < 0x250:
            continue
        out.append(ch)
        prev = ch
    t = unicodedata.normalize("NFKC", "".join(out)).lower().replace("&", " and ")
    return _NON_WORD_U.sub(" ", t).strip()


@lru_cache(maxsize=65536)
def song_key(primary_artist: str | None, title: str | None) -> str:
    """The same song across releases ("Get Lucky" on the single, the album, the deluxe edition, a compilation):
    first artist + title without featuring / remaster notes. "" when either is missing."""
    a = _ufold(_TRAILING_FEAT.sub("", primary_artist or ""))
    a = a[4:] if a.startswith("the ") else a
    t = title or ""
    for rx in (_BRACKETED_FEAT, _BRACKETED_REMASTER):
        t = rx.sub(" ", t)
    t = _ufold(_DASH_REMASTER.sub("", _TRAILING_FEAT.sub("", t)))
    return f"{a}|{t}" if a and t else ""


def fold(text: str) -> str:
    """Public accent/punctuation/case folding (used by search)."""
    return _fold(text or "")


_EDITION = re.compile(r"\s*(?:[-–:(\[]\s*)?\b(?:ep|single|(?:deluxe|expanded|special|anniversary|collector'?s|bonus track)"
                      r"(?:\s+(?:edition|version))?|remaster(?:ed)?(?:\s+\d{4})?(?:\s+(?:edition|version))?)\b\s*[)\]]?\s*$", re.I)
_ARTICLE = re.compile(r"^(the|a|an)\s+(?=\S)")


def strip_edition(title: str) -> str:
    """"X - EP", "X EP", "X - Single", "X (Deluxe Edition)", "X (Remastered 2011)" -> "X" (never empty)."""
    t = title or ""
    for _ in range(3):
        t2 = _EDITION.sub("", t)
        if t2 == t:
            break
        t = t2
    return t.strip() or (title or "")


def album_title_key(title: str | None) -> str:
    """Album identity across releases (search results show an album once): editions (EP/Single/Deluxe/
    Remastered) are releases of the same release group, and a leading "The" is ignored. A different album
    (live, another title) never folds into this one."""
    key = clean_title(strip_edition(title or "")) or clean_title(title or "")
    return _ARTICLE.sub("", key) or key


_TAG = re.compile(r"<[^>]*>")


def plain_text(text: str | None) -> str | None:
    """Spotify playlist descriptions are HTML ("Jorge&#x27;s", <a href=...>): the plain text, or None."""
    if not text:
        return None
    out = html.unescape(_TAG.sub("", text)).strip()
    return out or None
