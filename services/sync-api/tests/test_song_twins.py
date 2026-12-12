"""One download per song: the same recording on the single, the album, the remaster and compilations."""
from app import songs
from app.normalize import song_key


def test_song_key_ignores_release_notes_but_keeps_versions():
    assert song_key("Nirvana", "Smells Like Teen Spirit") == song_key("Nirvana", "Smells Like Teen Spirit - Remastered 2021")
    assert song_key("Daft Punk", "Get Lucky (feat. Pharrell Williams)") == song_key("Daft Punk", "Get Lucky")
    assert song_key("The Beatles", "Help!") == song_key("Beatles", "Help")
    assert song_key("Nirvana", "Smells Like Teen Spirit (Live)") != song_key("Nirvana", "Smells Like Teen Spirit")
    assert song_key("Deep Purple", "Smoke on the Water") != song_key("Deep Purple", "Smoke on the Water - Radio Edit")


def test_song_key_keeps_every_script():
    """The old ASCII key made every Japanese or Russian title "" -- so they all looked like one song."""
    assert song_key("松田聖子", "青い珊瑚礁") != song_key("松田聖子", "チェリーブラッサム")
    assert song_key("Кино", "Группа крови") != song_key("Кино", "Кукушка")
    assert song_key("鈴木雅之", "ガラス") != song_key("鈴木雅之", "カラス")      # a voiced mark is another word
    assert song_key("", "Song") == "" and song_key("Artist", "") == ""


def _j(i, title, ms, status="queued", sid=None, artist="Nirvana"):
    return {"id": i, "spotify_id": sid or f"s{i}", "title": title, "artists": [artist], "duration_ms": ms,
            "status": status, "origin": "bulk"}


def test_find_twin_needs_close_lengths_and_prefers_the_one_furthest_along():
    rows = [_j(1, "Smells Like Teen Spirit", 301_000), _j(2, "Smells Like Teen Spirit - Remastered", 300_000, "done"),
            _j(3, "Smells Like Teen Spirit", 260_000)]
    index = songs._index(rows)
    key = song_key("Nirvana", "Smells Like Teen Spirit")
    assert songs.find_twin(index, key, 301_000, "new")["id"] == 2           # the saved one wins
    assert songs.find_twin(index, key, 200_000, "new") is None              # nothing that long: another edit
    assert songs.find_twin(index, key, 300_000, "s2", skip_id=2)["id"] == 1  # never its own job
    assert songs.find_twin(index, "", 300_000) is None


def test_job_for_track_falls_back_to_the_twin(monkeypatch):
    rows = [_j(1, "Enter Sandman", 331_000, "downloading", artist="Metallica")]
    monkeypatch.setattr(songs, "_load_cache", lambda max_age: ({"s1": rows[0]}, songs._index(rows)))
    other_release = {"spotify_id": "s9", "title": "Enter Sandman (Remastered)", "artist_names": ["Metallica"],
                     "duration_ms": 332_000}
    assert songs.job_for_track(other_release)["id"] == 1
    assert songs.job_for_track(other_release | {"title": "Enter Sandman (Live)"}) is None
