"""Spotify -> local library matching.

Order of evidence (best first):
  0. the user's decision (approved song / rejected songs)  -> "user", 1.0
  1. ISRC equal                                            -> "isrc", 1.0
  2. MusicBrainz recording id equal                        -> "musicbrainz", 0.995
  3. same artist + title + album (normalized)              -> "exact", 0.93..0.99
  4. same artist + title, different/unknown album          -> "normalized", 0.88..0.96
  5. fuzzy title/artist/album with duration check          -> score; >= MATCH is a match,
                                                              AMBIGUOUS..MATCH is "ambiguous" (needs approval)
     same album + same track number + same length is supporting evidence (+TRACKNO_BONUS); it
     never overrides a duration mismatch, so a live/edit/remix of a different length isn't taken
Several local files that are the same recording are reported as duplicates of the chosen one.
A Spotify track is only ever "matched" to a song that exists in Navidrome; everything else is
"missing". Metadata alone never makes a track playable.
"""
from __future__ import annotations

import logging
import threading
import time
from dataclasses import dataclass, field
from difflib import SequenceMatcher

from psycopg.types.json import Jsonb

from . import db, navidrome
from .normalize import clean_artist, clean_title, fold

log = logging.getLogger(__name__)

MATCH = 0.86
AMBIGUOUS = 0.70
DURATION_OK_S = 3
DURATION_MAX_S = 15
TRACKNO_BONUS = 0.05
_lock = threading.Lock()


# ---------------------------------------------------------------- pure matching

@dataclass(frozen=True)
class LocalTrack:
    song_id: str
    title: str
    artists: tuple[str, ...]
    album: str | None = None
    duration_s: int | None = None
    isrc: tuple[str, ...] = ()
    mb_recording_id: str | None = None
    track: int | None = None

    @property
    def title_key(self) -> str:
        return clean_title(self.title)

    @property
    def artist_keys(self) -> tuple[str, ...]:
        keys = []
        for a in self.artists:
            # "A & B", "A, B", "A feat. B" in one tag -> the full credit and every name count
            for part in [a, *_split_artists(a)]:
                k = clean_artist(part)
                if k and k not in keys:
                    keys.append(k)
        return tuple(keys)


@dataclass(frozen=True)
class SpotifyTrack:
    spotify_id: str
    title: str
    artists: tuple[str, ...]
    album: str | None = None
    duration_ms: int | None = None
    isrc: str | None = None
    mb_recording_ids: tuple[str, ...] = ()
    approved: str | None = None                  # song id the user confirmed
    rejected: frozenset = frozenset()            # song ids the user said are NOT this track
    track_number: int | None = None


@dataclass
class MatchResult:
    status: str                 # matched | ambiguous | missing
    song_id: str | None = None
    confidence: float = 0.0
    method: str | None = None
    duplicate_ids: list[str] = field(default_factory=list)
    candidates: list[dict] = field(default_factory=list)


def _split_artists(name: str) -> list[str]:
    import re
    parts = re.split(r"\s*(?:,|&|\bfeat\.|\bfeat\b|\bft\.|\bft\b|\bfeaturing\b|/|;)\s*", name or "", flags=re.I)
    return [p for p in parts if p.strip()] or [name or ""]


def _ratio(a: str, b: str) -> float:
    if not a or not b:
        return 0.0
    if a == b:
        return 1.0
    return SequenceMatcher(None, a, b).ratio()


def _duration_delta(sp: SpotifyTrack, lt: LocalTrack) -> int | None:
    if not sp.duration_ms or not lt.duration_s:
        return None
    return abs(round(sp.duration_ms / 1000) - lt.duration_s)


class LibraryIndex:
    """In-memory index of the local library for fast candidate lookup."""

    def __init__(self, tracks: list[LocalTrack]):
        self.tracks = tracks
        self.by_isrc: dict[str, list[LocalTrack]] = {}
        self.by_mbid: dict[str, list[LocalTrack]] = {}
        self.by_id: dict[str, LocalTrack] = {}
        self.by_title: dict[str, list[LocalTrack]] = {}
        self.by_artist: dict[str, list[LocalTrack]] = {}
        for t in tracks:
            self.by_id[t.song_id] = t
            if t.mb_recording_id:
                self.by_mbid.setdefault(t.mb_recording_id.lower(), []).append(t)
            for code in t.isrc:
                self.by_isrc.setdefault(code.upper(), []).append(t)
            self.by_title.setdefault(t.title_key, []).append(t)
            for k in t.artist_keys:
                self.by_artist.setdefault(k, []).append(t)

    def artist_candidates(self, artist_keys: list[str]) -> list[LocalTrack]:
        """Tracks whose artist is equal or very close to one of the Spotify artists."""
        seen: dict[str, LocalTrack] = {}
        for sk in artist_keys:
            for lk, tracks in self.by_artist.items():
                if lk == sk or _ratio(lk, sk) >= 0.85 or (len(sk) > 3 and (lk.startswith(sk + " ") or sk.startswith(lk + " "))):
                    for t in tracks:
                        seen[t.song_id] = t
        return list(seen.values())


def score(sp: SpotifyTrack, lt: LocalTrack) -> float:
    """0..1 similarity of a Spotify track and a local file (ISRC not considered here)."""
    sp_artists = [clean_artist(a) for a in sp.artists if a]
    artist = max((_ratio(s, l) for s in sp_artists for l in lt.artist_keys), default=0.0)
    title = _ratio(clean_title(sp.title), lt.title_key)
    album = _ratio(fold(sp.album or ""), fold(lt.album or "")) if sp.album and lt.album else 0.5
    s = 0.60 * title + 0.28 * artist + 0.12 * album
    d = _duration_delta(sp, lt)
    if d is not None:
        if d > DURATION_MAX_S:
            return 0.0                     # different recording/edit
        if d > DURATION_OK_S:
            s -= 0.04 + 0.01 * (d - DURATION_OK_S)
        elif (sp.track_number and lt.track and sp.track_number == lt.track and sp.album and lt.album
              and fold(sp.album) == fold(lt.album)):
            s += TRACKNO_BONUS             # same position on the same album, same length
    return max(0.0, min(1.0, s))


def _pick(sp: SpotifyTrack, cands: list[LocalTrack]) -> tuple[LocalTrack, list[str]]:
    """Best candidate (closest duration, then album) and the other ones as duplicates."""
    def key(t: LocalTrack):
        d = _duration_delta(sp, t)
        return (d if d is not None else 99, -_ratio(fold(sp.album or ""), fold(t.album or "")), t.song_id)
    ordered = sorted(cands, key=key)
    return ordered[0], [t.song_id for t in ordered[1:]]


def match_track(sp: SpotifyTrack, index: LibraryIndex) -> MatchResult:
    ok = lambda ts: [t for t in ts if t.song_id not in sp.rejected]   # noqa: E731

    # 0. the user's own decision wins while that song still exists
    if sp.approved and sp.approved in index.by_id:
        return MatchResult("matched", sp.approved, 1.0, "user")

    # 1. ISRC
    if sp.isrc:
        hits = ok(index.by_isrc.get(sp.isrc.upper(), []))
        if hits:
            best, dups = _pick(sp, hits)
            return MatchResult("matched", best.song_id, 1.0, "isrc", dups)

    # 2. MusicBrainz recording id
    hits = ok([t for m in sp.mb_recording_ids for t in index.by_mbid.get(m.lower(), [])])
    if hits:
        best, dups = _pick(sp, list({t.song_id: t for t in hits}.values()))
        return MatchResult("matched", best.song_id, 0.995, "musicbrainz", dups)

    # 3./4. exact normalized artist + title, with or without the same album
    title_key = clean_title(sp.title)
    sp_artist_keys = [clean_artist(a) for a in sp.artists if a]
    exact = ok([t for t in index.by_title.get(title_key, []) if set(t.artist_keys) & set(sp_artist_keys)])
    exact_ok = [t for t in exact if (_duration_delta(sp, t) or 0) <= DURATION_MAX_S]
    if exact_ok:
        same_album = [t for t in exact_ok if sp.album and t.album and fold(sp.album) == fold(t.album)]
        best, _ = _pick(sp, same_album or exact_ok)
        dups = [t.song_id for t in sorted(exact_ok, key=lambda t: t.song_id) if t.song_id != best.song_id]  # same recording elsewhere
        d = _duration_delta(sp, best)
        close = d is None or d <= DURATION_OK_S
        if same_album:
            return MatchResult("matched", best.song_id, 0.99 if close else 0.93, "exact", dups)
        return MatchResult("matched", best.song_id, 0.96 if close else 0.88, "normalized", dups)

    # 5. fuzzy within the artist's tracks
    scored = sorted(((score(sp, t), t) for t in ok(index.artist_candidates(sp_artist_keys))),
                    key=lambda x: (-x[0], x[1].song_id))
    scored = [(s, t) for s, t in scored if s >= AMBIGUOUS]
    if not scored:
        return MatchResult("missing")
    top_score, top = scored[0]
    cands = [{"song_id": t.song_id, "title": t.title, "artist": ", ".join(t.artists), "album": t.album,
              "score": round(s, 3)} for s, t in scored[:5]]
    if top_score >= MATCH:
        same = [t for s, t in scored if s >= MATCH and t.title_key == top.title_key]
        best, dups = _pick(sp, same)
        return MatchResult("matched", best.song_id, round(top_score, 3), "fuzzy", dups, cands)
    return MatchResult("ambiguous", top.song_id, round(top_score, 3), "fuzzy", [], cands)


# ---------------------------------------------------------------- database run

def _load_spotify(ids: list[str] | None = None) -> list[SpotifyTrack]:
    with db.conn() as c:
        rows = c.execute("SELECT spotify_id, title, artist_names, album_name, duration_ms, isrc, mb_recording_ids, "
                         "track_number FROM spotify_tracks" + (" WHERE spotify_id = ANY(%s)" if ids is not None else ""),
                         (ids,) if ids is not None else None).fetchall()
        decisions: dict[str, dict] = {}
        for d in c.execute("SELECT spotify_id, song_id, decision FROM match_decisions"):
            e = decisions.setdefault(d["spotify_id"], {"approved": None, "rejected": set()})
            if d["decision"] == "approved":
                e["approved"] = d["song_id"]
            else:
                e["rejected"].add(d["song_id"])
    out = []
    for r in rows:
        dec = decisions.get(r["spotify_id"], {})
        out.append(SpotifyTrack(r["spotify_id"], r["title"], tuple(r["artist_names"] or ()), r["album_name"],
                                r["duration_ms"], r["isrc"], tuple(r["mb_recording_ids"] or ()),
                                dec.get("approved"), frozenset(dec.get("rejected") or ()), r["track_number"]))
    return out


def recording_key(album: str, title: str) -> str:
    return f"album:{fold(album)}|{clean_title(title)}"


def _rel(path: str) -> str:
    p = path.replace("\\", "/")
    for root in ("/music/", "/data/music/"):
        if p.startswith(root):
            return p[len(root):]
    return p.lstrip("/")


def store_library(songs: list[dict], recordings: dict[str, str] | None = None) -> list[LocalTrack]:
    tracks = []
    recordings = recordings or {}
    with db.conn() as c:
        c.execute("CREATE TEMP TABLE seen (song_id TEXT PRIMARY KEY) ON COMMIT DROP")
        for s in songs:
            artists = tuple(a.get("name") for a in (s.get("artists") or []) if a.get("name")) or ((s.get("artist"),) if s.get("artist") else ())
            path = _rel(s.get("path") or "")
            mbid = (s.get("musicBrainzId") or recordings.get(path)
                    or recordings.get(recording_key(s.get("album") or "", s.get("title") or "")))
            lt = LocalTrack(s["id"], s.get("title") or "", artists, s.get("album"), s.get("duration"),
                            tuple(s.get("isrc") or ()), mbid or None, s.get("track"))
            tracks.append(lt)
            c.execute("""
                INSERT INTO library_tracks (song_id, title, artist, artists, album, album_id, artist_id, cover_art,
                                            duration_s, track, year, isrc, title_key, artist_keys, album_key,
                                            mb_recording_id, path, seen_at)
                VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s, now())
                ON CONFLICT (song_id) DO UPDATE SET
                  title=EXCLUDED.title, artist=EXCLUDED.artist, artists=EXCLUDED.artists, album=EXCLUDED.album,
                  album_id=EXCLUDED.album_id, artist_id=EXCLUDED.artist_id, cover_art=EXCLUDED.cover_art,
                  duration_s=EXCLUDED.duration_s, track=EXCLUDED.track, year=EXCLUDED.year, isrc=EXCLUDED.isrc,
                  title_key=EXCLUDED.title_key, artist_keys=EXCLUDED.artist_keys, album_key=EXCLUDED.album_key,
                  mb_recording_id=EXCLUDED.mb_recording_id, path=EXCLUDED.path, seen_at=now()""",
                (lt.song_id, lt.title, s.get("artist"), list(artists), lt.album, s.get("albumId"), s.get("artistId"),
                 s.get("coverArt"), lt.duration_s, s.get("track"), s.get("year"), list(lt.isrc), lt.title_key,
                 list(lt.artist_keys), fold(lt.album or ""), lt.mb_recording_id, path or None))
            c.execute("INSERT INTO seen VALUES (%s) ON CONFLICT DO NOTHING", (lt.song_id,))
        c.execute("DELETE FROM library_tracks WHERE song_id NOT IN (SELECT song_id FROM seen)")
    return tracks


def rebuild_search_index() -> int:
    """Folded text of every Spotify item, so search ignores accents, case and punctuation."""
    with db.conn() as c:
        rows = []
        # Catalog items (seen in a search or an album page) aren't the user's library: Spotify search finds them.
        for r in c.execute("SELECT spotify_id, title, artist_names, album_name FROM spotify_tracks WHERE origin <> 'catalog'"):
            rows.append(("track", r["spotify_id"], fold(" ".join([r["title"], *(r["artist_names"] or []), r["album_name"] or ""]))))
        for r in c.execute("""SELECT spotify_id, name, artist_names FROM spotify_albums a WHERE saved OR EXISTS
                                (SELECT 1 FROM spotify_tracks st WHERE st.album_id = a.spotify_id AND st.origin <> 'catalog')"""):
            rows.append(("album", r["spotify_id"], fold(" ".join([r["name"], *(r["artist_names"] or [])]))))
        for r in c.execute("""SELECT spotify_id, name FROM spotify_artists WHERE followed OR spotify_id IN
                                (SELECT unnest(artist_ids) FROM spotify_tracks WHERE origin <> 'catalog')"""):
            rows.append(("artist", r["spotify_id"], fold(r["name"])))
        for r in c.execute("SELECT spotify_id, name, owner_name FROM spotify_playlists WHERE NOT deleted"):
            rows.append(("playlist", r["spotify_id"], fold(" ".join([r["name"], r["owner_name"] or ""]))))
        c.execute("DELETE FROM spotify_search")
        with c.cursor() as cur:
            cur.executemany("INSERT INTO spotify_search (kind, spotify_id, text) VALUES (%s,%s,%s) ON CONFLICT DO NOTHING", rows)
    return len(rows)


def run_matching(trigger: str = "manual") -> dict:
    """Indexes the Navidrome library and (re)matches every Spotify track. Returns stats."""
    if not _lock.acquire(blocking=False):
        return {"running": True}
    run_id = None
    try:
        with db.conn() as c:
            run_id = c.execute("INSERT INTO match_runs (trigger) VALUES (%s) RETURNING id", (trigger,)).fetchone()["id"]
        rebuild_search_index()
        songs = navidrome.all_songs()
        index = LibraryIndex(store_library(songs))
        stats = {"library_songs": len(songs), "spotify_tracks": 0, "matched": 0, "ambiguous": 0, "missing": 0,
                 "by_user": 0, "by_isrc": 0, "by_musicbrainz": 0, "by_exact": 0, "by_normalized": 0, "by_fuzzy": 0,
                 "with_duplicates": 0}
        results = []
        for sp in _load_spotify():
            r = match_track(sp, index)
            stats["spotify_tracks"] += 1
            stats[r.status] += 1
            if r.status == "matched":
                stats[f"by_{r.method}"] += 1
            if r.duplicate_ids:
                stats["with_duplicates"] += 1
            results.append((sp.spotify_id, r.status, r.song_id, r.confidence, r.method, r.duplicate_ids, Jsonb(r.candidates)))
        with db.conn() as c:
            c.execute("DELETE FROM track_matches")
            with c.cursor() as cur:
                cur.executemany("""INSERT INTO track_matches (spotify_id, status, song_id, confidence, method, duplicate_ids, candidates)
                                   VALUES (%s,%s,%s,%s,%s,%s,%s)""", results)
            c.execute("UPDATE match_runs SET finished_at = now(), status = 'ok', stats = %s WHERE id = %s", (Jsonb(stats), run_id))
        log.info("matching done: %s", stats)
        return stats
    except Exception as e:  # noqa: BLE001
        log.exception("matching failed")
        if run_id:
            with db.conn() as c:
                c.execute("UPDATE match_runs SET finished_at = now(), status = 'failed', error = %s WHERE id = %s", (str(e)[:500], run_id))
        return {"error": str(e)[:200]}
    finally:
        _lock.release()


_db_index: tuple[float, LibraryIndex] | None = None


def index_from_db(max_age: float = 120.0) -> LibraryIndex:
    """The library index from the last stored scan (no Navidrome call), cached briefly."""
    global _db_index
    if _db_index and time.monotonic() - _db_index[0] < max_age:
        return _db_index[1]
    with db.conn() as c:
        rows = c.execute("SELECT song_id, title, artist, artists, album, duration_s, isrc, mb_recording_id, track "
                         "FROM library_tracks").fetchall()
    idx = LibraryIndex([LocalTrack(r["song_id"], r["title"], tuple(r["artists"] or ([r["artist"]] if r["artist"] else [])),
                                   r["album"], r["duration_s"], tuple(r["isrc"] or ()), r["mb_recording_id"], r["track"])
                        for r in rows])
    _db_index = (time.monotonic(), idx)
    return idx


def match_new(ids: list[str]) -> int:
    """Matches Spotify tracks that have no match yet (just found in the catalog), without a full run."""
    if not ids:
        return 0
    with db.conn() as c:
        done = {r["spotify_id"] for r in c.execute("SELECT spotify_id FROM track_matches WHERE spotify_id = ANY(%s)", (ids,))}
    todo = [i for i in ids if i not in done]
    if not todo:
        return 0
    index = index_from_db()
    with db.conn() as c:
        for sp in _load_spotify(todo):
            r = match_track(sp, index)
            c.execute("""INSERT INTO track_matches (spotify_id, status, song_id, confidence, method, duplicate_ids, candidates)
                         VALUES (%s,%s,%s,%s,%s,%s,%s) ON CONFLICT (spotify_id) DO NOTHING""",
                      (sp.spotify_id, r.status, r.song_id, r.confidence, r.method, r.duplicate_ids, Jsonb(r.candidates)))
    return len(todo)


def is_running() -> bool:
    return _lock.locked()


def trigger(trigger_name: str = "manual") -> bool:
    if is_running():
        return False
    threading.Thread(target=run_matching, args=(trigger_name,), daemon=True, name=f"match-{trigger_name}").start()
    return True
