"""Listening: the history both apps send, and what is built from it.

  * POST /library/listens: the apps send what was listened to (30 s or more; nothing in a private session).
    The phone also sends the history it kept before this existed, once.
  * GET /library/stats: "Your stats" (Spotify Wrapped, any time): minutes, top songs, artists and genres,
    and when in the day you listen, for the last 4 weeks, 6 months, this year or all time.
  * GET /library/mixes: Made for you for the PC, built like the phone's (data/mixes/MixBuilder.kt): Daily Mix
    1-6 by the genres you play, Discover Weekly (new on Monday), Release Radar (new on Friday), On Repeat.
    The same all day: the shuffles are seeded with the user and the day.
  * POST /library/prompt-playlist: a playlist from a sentence ("chill 90s rock for a rainy night"). Rules, not
    an AI model: moods, genres, decades and years, artists in your library, "my favourites", "new", "songs I
    haven't heard". Nothing leaves the server.
"""
from __future__ import annotations

import datetime as dt
import random
import re
import threading
from zoneinfo import ZoneInfo, available_timezones

from fastapi import APIRouter, Depends, HTTPException, Query
from pydantic import BaseModel, Field

from . import db, navidrome
from .auth import Principal, current_user, rate_limit
from .normalize import clean_artist

router = APIRouter(prefix="/library", tags=["listening"])

MIN_LISTEN_MS = 30_000


# ---------------------------------------------------------------- listens

class Listen(BaseModel):
    songId: str = Field(min_length=1, max_length=100)
    title: str | None = Field(None, max_length=300)
    artist: str | None = Field(None, max_length=300)
    artistId: str | None = Field(None, max_length=100)
    album: str | None = Field(None, max_length=300)
    albumId: str | None = Field(None, max_length=100)
    genre: str | None = Field(None, max_length=100)
    coverArt: str | None = Field(None, max_length=200)
    listenedMs: int = Field(ge=0, le=6 * 3600_000)
    playedAt: dt.datetime


class Listens(BaseModel):
    listens: list[Listen] = Field(max_length=500)
    device: str | None = Field(None, max_length=60)


@router.post("/listens", dependencies=[Depends(rate_limit("listens", 600, 3600))])
def add_listens(body: Listens, user: Principal = Depends(current_user)):
    now = dt.datetime.now(dt.timezone.utc)
    rows = [x for x in body.listens if x.listenedMs >= MIN_LISTEN_MS and x.playedAt.tzinfo and x.playedAt <= now + dt.timedelta(hours=1)]
    # songs played from Spotify pages come without a genre (stats and mixes need it): ask Navidrome, a few at a time
    looked: dict[str, dict] = {}
    for x in rows:
        if (not x.genre or not x.artistId) and x.songId not in looked and len(looked) < 40:
            try:
                looked[x.songId] = navidrome.call("getSong", user.subsonic, {"id": x.songId}).get("song") or {}
            except navidrome.NavidromeError:
                looked[x.songId] = {}
        s = looked.get(x.songId) or {}
        x.genre = x.genre or s.get("genre")
        x.artistId = x.artistId or s.get("artistId")
        x.albumId = x.albumId or s.get("albumId")
        x.coverArt = x.coverArt or s.get("coverArt")
    with db.conn() as c:
        for x in rows:
            c.execute("""INSERT INTO listens (username, song_id, title, artist, artist_id, album, album_id, genre, cover_art,
                                              listened_ms, played_at, device)
                         VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)
                         ON CONFLICT (username, song_id, played_at) DO UPDATE SET listened_ms = GREATEST(listens.listened_ms, EXCLUDED.listened_ms)""",
                      (user.username, x.songId, x.title, x.artist, x.artistId, x.album, x.albumId, x.genre, x.coverArt,
                       x.listenedMs, x.playedAt, body.device))
    return {"saved": len(rows)}


# ---------------------------------------------------------------- stats

RANGES = {"month": 28, "6months": 182, "year": None, "all": None}


def _since(rng: str, tz: ZoneInfo) -> dt.datetime | None:
    now = dt.datetime.now(tz)
    if rng == "year":
        return now.replace(month=1, day=1, hour=0, minute=0, second=0, microsecond=0)
    days = RANGES[rng]
    return now - dt.timedelta(days=days) if days else None


def _tz(name: str | None) -> ZoneInfo:
    if name and name in available_timezones():
        return ZoneInfo(name)
    return ZoneInfo("UTC")


@router.get("/stats")
def stats(range: str = Query("month", pattern="^(month|6months|year|all)$"), tz: str | None = Query(None, max_length=60),
          user: Principal = Depends(current_user)):
    zone = _tz(tz)
    since = _since(range, zone) or dt.datetime(1970, 1, 1, tzinfo=dt.timezone.utc)
    p = (user.username, since)
    with db.conn() as c:
        tot = c.execute("""SELECT count(*) AS plays, coalesce(sum(listened_ms), 0) AS ms, count(DISTINCT song_id) AS songs,
                                  count(DISTINCT coalesce(artist_id, artist)) AS artists, count(DISTINCT (played_at AT TIME ZONE %s)::date) AS days,
                                  min(played_at) AS first
                           FROM listens WHERE username = %s AND played_at >= %s""", (str(zone), *p)).fetchone()
        songs = c.execute("""SELECT song_id, max(title) AS title, max(artist) AS artist, max(artist_id) AS artist_id, max(album) AS album,
                                    max(album_id) AS album_id, max(cover_art) AS cover_art, max(genre) AS genre,
                                    count(*) AS plays, sum(listened_ms) AS ms
                             FROM listens WHERE username = %s AND played_at >= %s
                             GROUP BY song_id ORDER BY count(*) DESC, sum(listened_ms) DESC LIMIT 50""", p).fetchall()
        artists = c.execute("""SELECT max(artist) AS name, max(artist_id) AS artist_id, count(*) AS plays, sum(listened_ms) AS ms,
                                      (array_agg(cover_art ORDER BY played_at DESC))[1] AS cover_art
                               FROM listens WHERE username = %s AND played_at >= %s AND artist IS NOT NULL
                               GROUP BY coalesce(artist_id, artist) ORDER BY sum(listened_ms) DESC LIMIT 10""", p).fetchall()
        genres = c.execute("""SELECT genre AS name, count(*) AS plays, sum(listened_ms) AS ms
                              FROM listens WHERE username = %s AND played_at >= %s AND coalesce(genre, '') <> ''
                              GROUP BY genre ORDER BY sum(listened_ms) DESC LIMIT 8""", p).fetchall()
        hours = c.execute("""SELECT extract(hour FROM played_at AT TIME ZONE %s)::int AS h, sum(listened_ms) AS ms
                             FROM listens WHERE username = %s AND played_at >= %s GROUP BY 1""", (str(zone), *p)).fetchall()
    by_hour = [0] * 24
    for r in hours:
        by_hour[r["h"]] = round(r["ms"] / 60000)
    return {
        "range": range,
        "minutes": round(tot["ms"] / 60000), "plays": tot["plays"], "songs": tot["songs"], "artists": tot["artists"],
        "days": tot["days"], "since": tot["first"].isoformat() if tot["first"] else None,
        "topSongs": [{"id": r["song_id"], "title": r["title"], "artist": r["artist"], "artistId": r["artist_id"], "album": r["album"],
                      "albumId": r["album_id"], "coverArt": r["cover_art"], "genre": r["genre"], "plays": r["plays"],
                      "minutes": round(r["ms"] / 60000)} for r in songs],
        "topArtists": [{"name": r["name"], "artistId": r["artist_id"], "coverArt": r["cover_art"], "plays": r["plays"],
                        "minutes": round(r["ms"] / 60000)} for r in artists],
        "topGenres": [{"name": r["name"], "plays": r["plays"], "minutes": round(r["ms"] / 60000)} for r in genres],
        "byHour": by_hour,
    }


# ---------------------------------------------------------------- Made for you (like the phone's MixBuilder)

DAILY_SIZE, WEEKLY_SIZE, MAX_DAILY, MIN_SONGS = 50, 30, 6, 8
_mix_cache: dict[tuple[str, int], list[dict]] = {}
_mix_lock = threading.Lock()


def _song_stats(username: str, days: int) -> list[dict]:
    with db.conn() as c:
        return c.execute("""SELECT song_id, max(title) AS title, max(artist) AS artist, max(artist_id) AS artist_id, max(album) AS album,
                                   max(album_id) AS album_id, max(cover_art) AS cover_art, max(genre) AS genre,
                                   count(*) AS plays, sum(listened_ms) AS ms
                            FROM listens WHERE username = %s AND played_at > now() - make_interval(days => %s)
                            GROUP BY song_id""", (username, days)).fetchall()


def _weight(s: dict) -> int:
    return max(0, s["ms"] or 0) + s["plays"] * 30_000


def _stat_song(s: dict) -> dict:
    return {"id": s["song_id"], "title": s["title"], "artist": s["artist"], "artistId": s["artist_id"], "album": s["album"],
            "albumId": s["album_id"], "coverArt": s["cover_art"], "genre": s["genre"]}


def spread(songs: list[dict]) -> list[dict]:
    """The same artist never twice in a row, where that's possible."""
    left, out = list(songs), []
    while left:
        i = next((k for k, s in enumerate(left) if not s.get("artist") or not out or s.get("artist") != out[-1].get("artist")), 0)
        out.append(left.pop(i))
    return out


def favourite_genres(stats: list[dict]) -> list[str]:
    w: dict[str, int] = {}
    for s in stats:
        if s["genre"]:
            w[s["genre"]] = w.get(s["genre"], 0) + _weight(s)
    return [g for g, _ in sorted(w.items(), key=lambda x: -x[1])]


def daily(stats: list[dict], pool: list[dict], rnd: random.Random, size: int = DAILY_SIZE) -> list[dict]:
    by_id = {s["id"]: s for s in pool}
    fav = sorted(stats, key=_weight, reverse=True)[:size]
    rnd.shuffle(fav)
    familiar = [by_id.get(s["song_id"]) or _stat_song(s) for s in fav[: int(size * 0.4)]]
    taken = {s["id"] for s in familiar}
    artists = {s["artist"] for s in stats if s["artist"]}
    rest = [s for s in pool if s["id"] not in taken]
    rnd.shuffle(rest)
    theirs = [s for s in rest if s.get("artist") in artists]
    others = [s for s in rest if s.get("artist") not in artists]
    k = int(size * 0.35)
    fresh = (theirs[:k] + others + theirs[k:])[: size - len(familiar)]
    out = familiar + fresh
    rnd.shuffle(out)
    return spread(out)


def _subtitle(songs: list[dict]) -> str:
    seen: list[str] = []
    for s in songs:
        a = s.get("artist")
        if a and a not in seen:
            seen.append(a)
        if len(seen) == 3:
            break
    return ", ".join(seen) + (" and more" if seen else "")


def _random_songs(auth: dict, size: int, **filters) -> list[dict]:
    try:
        return navidrome.call("getRandomSongs", auth, {"size": size, **{k: v for k, v in filters.items() if v is not None}}) \
            .get("randomSongs", {}).get("song") or []
    except navidrome.NavidromeError:
        return []


def build_mixes(user: Principal, day: dt.date) -> list[dict]:
    seed = day.toordinal() * 7919 + sum(map(ord, user.username))
    rnd = random.Random(seed)
    auth = user.subsonic
    stats90 = _song_stats(user.username, 90)
    stats30 = _song_stats(user.username, 30)
    genres = favourite_genres(stats90)
    if len(genres) < 3:
        try:
            lib = navidrome.call("getGenres", auth).get("genres", {}).get("genre") or []
        except navidrome.NavidromeError:
            lib = []
        big = [g["value"] for g in sorted(lib, key=lambda g: -g.get("songCount", 0)) if g.get("songCount", 0) >= 15 and g.get("value")]
        genres += [g for g in big if g not in genres][: 3 - len(genres)]
    genres = genres[:MAX_DAILY]
    pools = {g: _random_songs(auth, 200, genre=g) for g in genres}
    mixes = []
    for g in genres:
        songs = daily([s for s in stats90 if s["genre"] == g], pools[g], rnd)
        if len(songs) >= MIN_SONGS:
            n = len([m for m in mixes if m["id"].startswith("daily:")]) + 1
            mixes.append({"id": f"daily:{n}", "title": f"Daily Mix {n}", "kind": "daily", "genre": g, "subtitle": _subtitle(songs), "songs": songs})

    # Discover Weekly: songs never played, your genres first; the same all week (seeded with the Monday)
    monday = day - dt.timedelta(days=day.weekday())
    wr = random.Random(monday.toordinal() * 31 + seed % 1000)
    with db.conn() as c:
        played = {r["song_id"] for r in c.execute("SELECT DISTINCT song_id FROM listens WHERE username = %s", (user.username,))}
    cands = {s["id"]: s for s in [x for p in pools.values() for x in p] + _random_songs(auth, 300)}.values()
    fresh = [s for s in cands if s["id"] not in played]
    wr.shuffle(fresh)
    rank = set(genres)
    in_taste = [s for s in fresh if s.get("genre") in rank]
    outside = [s for s in fresh if s.get("genre") not in rank]
    k = int(WEEKLY_SIZE * 0.7)
    disc = (in_taste[:k] + outside + in_taste[k:])[:WEEKLY_SIZE]
    wr.shuffle(disc)
    if len(disc) >= MIN_SONGS:
        mixes.append({"id": "discover", "title": "Discover Weekly", "kind": "discover", "subtitle": "New to you, picked for you every Monday",
                      "songs": spread(disc)})

    # Release Radar: 1-3 songs from each of the newest albums, the artists you play first (new on Friday)
    friday = day - dt.timedelta(days=(day.weekday() - 4) % 7)
    fr = random.Random(friday.toordinal() * 17 + seed % 1000)
    try:
        newest = navidrome.call("getAlbumList2", auth, {"type": "newest", "size": 10}).get("albumList2", {}).get("album") or []
    except navidrome.NavidromeError:
        newest = []
    yours = {s["artist"] for s in stats90 if s["artist"]}
    albums = []
    for a in newest:
        try:
            albums.append(navidrome.call("getAlbum", auth, {"id": a["id"]}).get("album", {}).get("song") or [])
        except navidrome.NavidromeError:
            pass
    albums = sorted([a for a in albums if a], key=lambda a: not any(s.get("artist") in yours for s in a))
    per = max(1, min(3, WEEKLY_SIZE // len(albums))) if albums else 0
    radar = []
    for a in albums:
        a = list(a)
        fr.shuffle(a)
        radar += a[:per]
    if len(radar) >= MIN_SONGS:
        mixes.append({"id": "radar", "title": "Release Radar", "kind": "radar", "subtitle": "The newest music on your server, every Friday",
                      "songs": radar[:WEEKLY_SIZE]})

    rep = sorted([s for s in stats30 if s["plays"] >= 2], key=lambda s: (-s["plays"], -(s["ms"] or 0)))[:WEEKLY_SIZE]
    if rep:
        mixes.append({"id": "repeat", "title": "On Repeat", "kind": "repeat", "subtitle": "Songs you can't stop playing",
                      "songs": [_stat_song(s) for s in rep]})
    return mixes


@router.get("/mixes")
def mixes(tz: str | None = Query(None, max_length=60), user: Principal = Depends(current_user)):
    day = dt.datetime.now(_tz(tz)).date()
    key = (user.username, day.toordinal())
    with _mix_lock:
        hit = _mix_cache.get(key)
    if hit is None:
        hit = build_mixes(user, day)
        with _mix_lock:
            for k in [k for k in _mix_cache if k[1] < day.toordinal() - 1]:
                _mix_cache.pop(k, None)
            if hit:
                _mix_cache[key] = hit
    return {"day": day.isoformat(), "mixes": hit}


# ---------------------------------------------------------------- a playlist from a sentence

MOODS: dict[str, list[str]] = {
    "chill": ["chill", "lo-fi", "lofi", "ambient", "acoustic", "jazz", "soul", "r&b", "indie", "downtempo", "trip hop"],
    "relax": ["chill", "ambient", "acoustic", "jazz", "classical", "lo-fi"],
    "calm": ["ambient", "acoustic", "classical", "chill", "piano"],
    "workout": ["rock", "metal", "electronic", "edm", "hip-hop", "hip hop", "rap", "dance", "drum and bass", "trap", "punk"],
    "gym": ["rock", "metal", "electronic", "edm", "hip-hop", "rap", "trap"],
    "run": ["electronic", "dance", "edm", "pop", "hip-hop", "drum and bass"],
    "energy": ["rock", "electronic", "edm", "dance", "metal", "punk"],
    "party": ["dance", "pop", "electronic", "edm", "house", "hip-hop", "reggaeton", "disco", "funk"],
    "dance": ["dance", "house", "edm", "electronic", "disco", "pop"],
    "sad": ["indie", "acoustic", "singer-songwriter", "alternative", "soul", "blues", "folk"],
    "heartbreak": ["indie", "acoustic", "soul", "r&b", "pop", "singer-songwriter"],
    "melancholy": ["indie", "alternative", "folk", "ambient", "post-rock"],
    "happy": ["pop", "funk", "disco", "reggae", "dance", "soul", "k-pop"],
    "feel good": ["pop", "funk", "disco", "soul", "reggae"],
    "summer": ["pop", "reggae", "dance", "latin", "reggaeton", "house"],
    "focus": ["ambient", "classical", "instrumental", "lo-fi", "jazz", "soundtrack", "post-rock", "electronic"],
    "study": ["lo-fi", "ambient", "classical", "instrumental", "jazz", "soundtrack"],
    "sleep": ["ambient", "classical", "piano", "lo-fi", "chill"],
    "night": ["chill", "jazz", "r&b", "electronic", "synthwave", "ambient", "lo-fi"],
    "rain": ["lo-fi", "jazz", "acoustic", "indie", "ambient", "chill"],
    "road trip": ["rock", "pop", "indie", "alternative", "country", "classic rock"],
    "drive": ["rock", "synthwave", "pop", "indie", "electronic", "alternative"],
    "romantic": ["r&b", "soul", "pop", "jazz", "acoustic"],
    "love": ["r&b", "soul", "pop", "jazz"],
    "angry": ["metal", "punk", "hardcore", "rock", "rap"],
    "epic": ["soundtrack", "metal", "symphonic", "classical", "post-rock"],
}
# other ways to say the same moods
for _alias, _mood in {"driving": "drive", "relaxing": "relax", "chilling": "chill", "running": "run", "partying": "party",
                      "studying": "study", "sleeping": "sleep", "rainy": "rain", "upbeat": "happy", "mellow": "chill",
                      "workout": "workout", "training": "workout"}.items():
    MOODS.setdefault(_alias, MOODS[_mood])
_FAV = re.compile(r"\b(my )?(favou?rites?|most played|top songs|on repeat|i love)\b")
_NEW = re.compile(r"\b(new|newest|latest|recent(ly added)?|fresh)\b")
_UNHEARD = re.compile(r"\b(never (heard|played)|haven'?t (heard|played)|new to me|discover|unheard)\b")
_SIZE = re.compile(r"\b(\d{1,3})\s*(songs|tracks)\b")
_DECADE = re.compile(r"\b(?:(19|20)?([0-9])0)'?s\b")
_YEAR = re.compile(r"\b(19[5-9]\d|20[0-3]\d)\b")


class Prompt(BaseModel):
    prompt: str = Field(min_length=2, max_length=300)


def understand(prompt: str, genres: list[str], artists: dict[str, str]) -> dict:
    """What the sentence asks for: genres, years, artists and flags. [artists]: clean name -> display name."""
    p = " " + re.sub(r"\s+", " ", prompt.lower()) + " "
    out: dict = {"genres": [], "moodGenres": [], "moods": [], "artists": [], "years": None, "favourites": bool(_FAV.search(p)),
                 "new": bool(_NEW.search(p)) and not _UNHEARD.search(p), "unheard": bool(_UNHEARD.search(p)), "size": 30}
    m = _SIZE.search(p)
    if m:
        out["size"] = max(10, min(100, int(m.group(1))))
    m = _DECADE.search(p)
    if m:
        century = m.group(1) or ("20" if m.group(2) in "012" else "19")
        start = int(century + m.group(2) + "0")
        out["years"] = (start, start + 9)
    else:
        y = _YEAR.findall(p)
        if y:
            ys = sorted(int(x) for x in y)
            out["years"] = (ys[0], 2100) if re.search(r"\b(since|after|from)\b", p) and len(ys) == 1 else (ys[0], ys[-1])
    low = {g.lower(): g for g in genres}
    for gl, g in low.items():
        if len(gl) >= 3 and re.search(r"(?<![a-z])" + re.escape(gl) + r"(?![a-z])", p):
            out["genres"].append(g)
    for mood, gs in MOODS.items():
        if re.search(r"(?<![a-z])" + re.escape(mood) + r"(ing|y|s)?(?![a-z])", p):
            out["moods"].append(mood)
            for want in gs:   # library genres that contain a mood's genre ("rock" -> "Alternative Rock")
                out["moodGenres"] += [g for gl, g in low.items() if want in gl and g not in out["moodGenres"]]
    # a genre you name wins over the ones a mood suggests ("chill rock" is rock); a mood alone uses its genres
    if not out["genres"]:
        out["genres"] = out["moodGenres"]
    folded = clean_artist(prompt)
    for key, name in artists.items():
        if len(key) >= 3 and re.search(r"(?<![a-z0-9])" + re.escape(key) + r"(?![a-z0-9])", folded):
            out["artists"].append(name)
    return out


def _title(prompt: str) -> str:
    t = prompt.strip().rstrip(".!?")
    return (t[:1].upper() + t[1:])[:60]


@router.post("/prompt-playlist", dependencies=[Depends(rate_limit("prompt-pl", 60, 3600))])
def prompt_playlist(body: Prompt, user: Principal = Depends(current_user)):
    auth = user.subsonic
    try:
        genres = [g["value"] for g in navidrome.call("getGenres", auth).get("genres", {}).get("genre") or [] if g.get("value")]
    except navidrome.NavidromeError:
        genres = []
    with db.conn() as c:
        rows = c.execute("SELECT DISTINCT artist, artist_id FROM library_tracks WHERE artist IS NOT NULL").fetchall()
    artists = {clean_artist(r["artist"]): r["artist"] for r in rows}
    ids = {r["artist"]: r["artist_id"] for r in rows}
    q = understand(body.prompt, genres, artists)
    if not (q["genres"] or q["artists"] or q["years"] or q["favourites"] or q["new"] or q["unheard"]):
        raise HTTPException(422, "Try naming a mood, a genre, an artist or a decade, like “chill 90s rock” or “workout hip-hop”.")
    size = q["size"]
    y0, y1 = q["years"] or (None, None)
    pool: dict[str, dict] = {}

    def add(songs):
        for s in songs:
            if s.get("id") and s["id"] not in pool:
                pool[s["id"]] = s
    for name in q["artists"]:
        aid = ids.get(name)
        if aid:
            try:
                a = navidrome.call("getArtist", auth, {"id": aid}).get("artist", {})
                for al in (a.get("album") or [])[:8]:
                    add(navidrome.call("getAlbum", auth, {"id": al["id"]}).get("album", {}).get("song") or [])
                add(navidrome.call("getSimilarSongs2", auth, {"id": aid, "count": 40}).get("similarSongs2", {}).get("song") or [])
            except navidrome.NavidromeError:
                pass
    for g in q["genres"][:8]:
        add(_random_songs(auth, 80, genre=g, fromYear=y0, toYear=y1 if y1 and y1 < 2100 else None))
    if q["favourites"]:
        add([_stat_song(s) for s in sorted(_song_stats(user.username, 365), key=_weight, reverse=True)[: size * 2]])
    if q["new"]:
        try:
            for a in (navidrome.call("getAlbumList2", auth, {"type": "newest", "size": 12}).get("albumList2", {}).get("album") or []):
                add(navidrome.call("getAlbum", auth, {"id": a["id"]}).get("album", {}).get("song") or [])
        except navidrome.NavidromeError:
            pass
    if not pool and (q["years"] or q["unheard"]):
        add(_random_songs(auth, 300, fromYear=y0, toYear=y1 if y1 and y1 < 2100 else None))
    songs = list(pool.values())
    if q["years"]:
        dated = [s for s in songs if s.get("year") and y0 <= s["year"] <= y1]
        # songs without a year only when there aren't enough with one
        songs = dated if len(dated) >= size // 2 else dated + [s for s in songs if not s.get("year")]
    if q["unheard"]:
        with db.conn() as c:
            played = {r["song_id"] for r in c.execute("SELECT DISTINCT song_id FROM listens WHERE username = %s", (user.username,))}
        songs = [s for s in songs if s["id"] not in played]
    if q["genres"] and q["artists"]:
        # both asked: songs that match both first
        gs = {g.lower() for g in q["genres"]}
        songs.sort(key=lambda s: not ((s.get("genre") or "").lower() in gs and s.get("artist") in q["artists"]))
    rnd = random.Random()
    head, tail = songs[: size // 2], songs[size // 2:]
    rnd.shuffle(tail)
    picked = head + tail
    rnd.shuffle(picked)
    picked = spread(picked[:size])
    if not picked:
        raise HTTPException(404, "Nothing on your server matches that yet. Try something broader.")
    understood = ([f"mood: {', '.join(q['moods'])}"] if q["moods"] else []) + \
        ([f"genres: {', '.join(q['genres'][:6])}"] if q["genres"] else []) + \
        ([f"artists: {', '.join(q['artists'])}"] if q["artists"] else []) + \
        ([f"years: {y0}–{y1 if y1 < 2100 else 'now'}"] if q["years"] else []) + \
        (["your favourites"] if q["favourites"] else []) + (["newly added"] if q["new"] else []) + \
        (["songs you haven't played"] if q["unheard"] else [])
    return {"title": _title(body.prompt), "understood": understood, "songs": picked}
