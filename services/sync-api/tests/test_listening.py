import random

from app import listening

GENRES = ["Rock", "Alternative Rock", "Hip-Hop", "Jazz", "Lo-Fi", "Pop", "Classical"]
ARTISTS = {"maneskin": "Måneskin", "ado": "Ado", "nine inch nails": "Nine Inch Nails"}


def test_moods_decades_and_sizes():
    q = listening.understand("chill 90s jazz, 40 songs", GENRES, ARTISTS)
    assert q["years"] == (1990, 1999) and q["size"] == 40
    assert q["genres"] == ["Jazz"] and "Lo-Fi" in q["moodGenres"] and "chill" in q["moods"]      # the genre you name wins
    assert "Lo-Fi" in listening.understand("something chill", GENRES, ARTISTS)["genres"]


def test_artists_and_mood_genres_inside_longer_names():
    q = listening.understand("Songs like Måneskin for driving", GENRES, ARTISTS)
    assert q["artists"] == ["Måneskin"]
    assert "Alternative Rock" in q["genres"] and "Rock" in q["genres"]          # "drive" asks for rock


def test_years_and_flags():
    q = listening.understand("my favourites since 2015", GENRES, ARTISTS)
    assert q["favourites"] and q["years"] == (2015, 2100)
    q = listening.understand("rock I haven't heard", GENRES, ARTISTS)
    assert q["unheard"] and not q["new"]
    q = listening.understand("2010s pop", GENRES, ARTISTS)
    assert q["years"] == (2010, 2019)
    assert listening.understand("ado", GENRES, ARTISTS)["artists"] == ["Ado"]
    assert listening.understand("adolescent pop", GENRES, ARTISTS)["artists"] == []      # whole words only


def test_spread_keeps_one_artist_from_playing_twice_in_a_row():
    songs = [{"id": str(i), "artist": a} for i, a in enumerate("AAABBC")]
    out = listening.spread(songs)
    assert all(x["artist"] != y["artist"] for x, y in zip(out, out[1:]))


def test_daily_mix_is_the_same_for_the_same_seed():
    pool = [{"id": f"s{i}", "artist": f"a{i % 7}", "genre": "Rock"} for i in range(120)]
    stats = [{"song_id": f"s{i}", "title": "t", "artist": f"a{i % 7}", "artist_id": None, "album": None, "album_id": None,
              "cover_art": None, "genre": "Rock", "plays": i % 5 + 1, "ms": 60_000 * i} for i in range(30)]
    a = listening.daily(stats, pool, random.Random(7))
    b = listening.daily(stats, pool, random.Random(7))
    assert [s["id"] for s in a] == [s["id"] for s in b] and len(a) == listening.DAILY_SIZE
    assert len({s["id"] for s in a}) == len(a)
