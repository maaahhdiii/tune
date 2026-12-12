"""Per-song engine against a real Postgres (wiped: never point it at the real database)."""
import os

import pytest

DSN = os.environ.get("TEST_DATABASE_URL")
pytestmark = pytest.mark.skipif(not DSN, reason="TEST_DATABASE_URL not set")


@pytest.fixture()
def env(monkeypatch, tmp_path):
    monkeypatch.setenv("DATABASE_URL", DSN or "")
    import psycopg
    with psycopg.connect(DSN, autocommit=True) as c:
        c.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public;")
    from app import db, soulseek, songs
    db.init(DSN)
    songs.reset_cache()
    monkeypatch.setattr(songs, "MUSIC_DIR", tmp_path / "Tune")
    monkeypatch.setattr(songs, "WORK_DIR", tmp_path / "work")
    monkeypatch.setattr(songs, "fetch_cover", lambda url: None)
    monkeypatch.setattr(soulseek, "configured", lambda: True)
    with db.conn() as c:
        for tid, title in (("t1", "Get Lucky"), ("t2", "Instant Crush"), ("t3", "Lose Yourself to Dance")):
            c.execute("""INSERT INTO spotify_tracks (spotify_id, title, artist_names, album_name, duration_ms, isrc, norm_key)
                         VALUES (%s, %s, '{Daft Punk}', 'Random Access Memories', 248000, %s, %s)""",
                      (tid, title, f"USQX9130010{tid[-1]}", tid))
    yield songs
    db.close()


def _job(songs, tid="t1"):
    from app import db
    with db.conn() as c:
        return dict(c.execute("SELECT * FROM song_jobs WHERE spotify_id = %s", (tid,)).fetchone())


def _claim(songs, tid="t1"):
    from app import db
    with db.conn() as c:
        c.execute("UPDATE song_jobs SET status = 'searching', attempts = attempts + 1, started_at = now() "
                  "WHERE spotify_id = %s", (tid,))
    return _job(songs, tid)


def _rows(tids):
    from app import missing
    rows = missing._load()
    return [r for r in rows if r["spotify_id"] in tids]


def test_falls_back_from_soulseek_to_youtube_then_gives_up(env, monkeypatch):
    songs = env
    from app import soulseek, youtube
    from app.songsource import NotFound
    assert songs.queue_tracks(_rows({"t1"}), "manual", "admin") == {"queued": 1, "alreadyQueued": 0}
    job = _job(songs)
    assert job["sources"] == ["soulseek", "youtube"] and job["source"] == "soulseek"

    monkeypatch.setattr(soulseek, "find", lambda job, prefer="mp3": [])
    assert songs.run_step(_claim(songs)) == "next"
    job = _job(songs)
    assert (job["status"], job["source"], len(job["tried"])) == ("queued", "youtube", 1)

    def nothing(job, workdir, on_pick=None):
        raise NotFound("No YouTube video matched.")
    monkeypatch.setattr(youtube, "fetch", nothing)
    assert songs.run_step(_claim(songs)) == "not_found"
    job = _job(songs)
    assert job["status"] == "not_found" and "Soulseek" in job["message"] and "YouTube" in job["message"]
    assert songs.track_jobs(0)["t1"]["status"] == "not_found"


def test_temporary_errors_retry_then_move_on(env, monkeypatch):
    songs = env
    from app import soulseek
    from app.songsource import SourceError

    def busy(job, prefer="mp3"):
        raise SourceError("slskd is busy (503)")
    monkeypatch.setattr(soulseek, "find", busy)
    songs.queue_tracks(_rows({"t1"}), "manual", "admin")
    for _ in range(songs.MAX_ATTEMPTS - 1):
        assert songs.run_step(_claim(songs)) == "retry"
        assert _job(songs)["status"] == "queued" and _job(songs)["source"] == "soulseek"
    assert songs.run_step(_claim(songs)) == "next"
    assert _job(songs)["source"] == "youtube"


def test_soulseek_skips_offline_users_and_switches_on_failure(env, monkeypatch):
    songs = env
    from app import soulseek
    from app.songsource import NotFound
    cands = [{"user": "off", "filename": "a\\Get Lucky.mp3", "size": 9_000_000, "format": "mp3"},
             {"user": "on", "filename": "b\\Get Lucky.flac", "size": 30_000_000, "format": "flac"}]
    monkeypatch.setattr(soulseek, "find", lambda job, prefer="mp3": [dict(c) for c in cands])

    def enqueue(cand):
        if cand["user"] == "off":
            raise NotFound("off is offline")
    monkeypatch.setattr(soulseek, "enqueue", enqueue)
    songs.queue_tracks(_rows({"t1"}), "manual", "admin")
    assert songs.run_step(_claim(songs)) == "downloading"
    job = _job(songs)
    assert job["status"] == "downloading" and job["pick"]["user"] == "on" and job["candidates"] == []
    assert songs.job_state(job)[0] == "downloading"

    monkeypatch.setattr(soulseek, "poll", lambda cand: ("failed", "on: rejected"))
    monkeypatch.setattr(soulseek, "cancel", lambda cand, remove_file=True: None)
    songs.poll_soulseek()
    job = _job(songs)
    assert (job["status"], job["source"]) == ("queued", "youtube") and "rejected" in job["message"]


def test_success_tags_and_saves_the_file(env, monkeypatch, tmp_path):
    songs = env
    from mutagen.id3 import ID3
    from app import youtube
    from app.songsource import Fetched

    def fetch(job, workdir, on_pick=None):
        workdir.mkdir(parents=True, exist_ok=True)
        p = workdir / "dl.mp3.part"
        p.write_bytes(b"\xff\xfb\x90\x00" + b"\x00" * 50_000)
        on_pick({"url": "https://www.youtube.com/watch?v=5NV6Rdv1a3I", "title": "Daft Punk - Get Lucky"})
        return Fetched(p, "mp3", {"url": "https://www.youtube.com/watch?v=5NV6Rdv1a3I"}, {})
    monkeypatch.setattr(youtube, "fetch", fetch)
    songs.queue_tracks(_rows({"t1"}), "manual", "admin", ["youtube"])
    assert songs.run_step(_claim(songs)) == "done"
    job = _job(songs)
    path = songs.MUSIC_DIR / "Daft Punk" / "Random Access Memories" / "Get Lucky.mp3"
    assert job["status"] == "done" and job["file_path"] == str(path) and path.exists()
    assert ID3(path)["TSRC"].text == ["USQX91300101"]
    assert songs.job_state(job)[0] == "scanning"
    assert not list((tmp_path / "work").iterdir())


def test_auto_queue_takes_only_missing_songs(env, monkeypatch):
    songs = env
    from app import db
    with db.conn() as c:
        c.execute("""INSERT INTO library_tracks (song_id, title, artist, album, title_key, artist_keys, album_key)
                     VALUES ('s1', 'Get Lucky', 'Daft Punk', 'RAM', 'get lucky', '{daft punk}', 'ram')""")
        c.execute("INSERT INTO track_matches (spotify_id, status, song_id) VALUES ('t1', 'matched', 's1')")
    assert songs.auto_queue() == {"queued": 2}                  # t1 is playable already
    assert {r for r in songs.track_jobs(0)} == {"t2", "t3"}
    assert songs.auto_queue() == {}                             # nothing new to add
    # A cancelled song is never queued again automatically.
    with db.conn() as c:
        c.execute("UPDATE song_jobs SET status = 'cancelled' WHERE spotify_id = 't2'")
    assert songs.auto_queue() == {}


def test_catalog_tracks_stay_out_of_missing_until_downloaded(env, monkeypatch):
    songs = env
    from app import catalog, db, missing
    t = {"id": "c1", "name": "Feel Good Inc.", "artists": [{"id": "a1", "name": "Gorillaz"}], "duration_ms": 222000,
         "external_ids": {"isrc": "GBAYE0500172"}, "track_number": 6, "disc_number": 1,
         "album": {"id": "al1", "name": "Demon Days", "artists": [{"name": "Gorillaz"}], "images": [{"url": "http://i"}]}}
    assert catalog.store_tracks([t]) == ["c1"]
    assert "c1" not in {r["spotify_id"] for r in missing._load()}
    assert "c1" in {r["spotify_id"] for r in missing._load(include_catalog=True)}
    monkeypatch.setattr(catalog, "connected", lambda: True)
    assert len(songs._tracks_for("track", "c1")) == 1
    songs.queue_tracks(songs._tracks_for("track", "c1"), "manual", "admin")
    songs.reset_cache()
    assert "c1" in {r["spotify_id"] for r in missing._load()}              # downloading: now listed
    with db.conn() as c:
        assert c.execute("SELECT status FROM track_matches WHERE spotify_id = 'c1'").fetchone()["status"] == "missing"
        assert c.execute("SELECT origin FROM spotify_tracks WHERE spotify_id = 'c1'").fetchone()["origin"] == "catalog"
