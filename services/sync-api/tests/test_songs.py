"""Song downloads: YouTube (yt-dlp) and Soulseek choice, tagging, track states (no network)."""
from datetime import datetime, timedelta, timezone

import pytest

from app import soulseek, songs, youtube
from app.youtube import Video

# ---------------------------------------------------------------- YouTube choice

def _v(title, channel="Someone", dur=249, vid="aaaaaaaaaaa"):
    return Video(vid, title, channel, dur)


def test_youtube_prefers_official_audio_over_live_and_covers():
    vids = [_v("Daft Punk - Get Lucky (Live at Coachella)", "fan", 260, "live0000000"),
            _v("Get Lucky - Daft Punk (Piano Cover)", "pianist", 250, "cover000000"),
            _v("Daft Punk - Get Lucky (Official Audio) ft. Pharrell Williams", "Daft Punk", 249, "official000"),
            _v("Get Lucky", "Daft Punk - Topic", 248, "topic000000")]
    best, sc = youtube.choose(vids, "Get Lucky (feat. Pharrell Williams & Nile Rodgers)", ["Daft Punk"], 248_000)
    assert best.id in ("official000", "topic000000") and sc >= youtube.ACCEPT_SCORE
    assert youtube.score(vids[0], "Get Lucky", ["Daft Punk"], 248) < youtube.ACCEPT_SCORE
    assert youtube.score(vids[1], "Get Lucky", ["Daft Punk"], 248) < youtube.ACCEPT_SCORE


def test_youtube_rejects_wrong_length_and_wrong_song():
    assert youtube.score(_v("Daft Punk - Get Lucky (Official Audio)", dur=369), "Get Lucky", ["Daft Punk"], 248) is None
    assert youtube.score(_v("Daft Punk - One More Time"), "Get Lucky", ["Daft Punk"], 248) is None
    assert youtube.choose([], "Get Lucky", ["Daft Punk"], 248_000) is None


def test_youtube_keeps_versions_the_title_asks_for():
    v = _v("Nirvana - Where Did You Sleep Last Night (Live)", "Nirvana", 307)
    assert youtube.score(v, "Where Did You Sleep Last Night - Live", ["Nirvana"], 308) >= youtube.ACCEPT_SCORE


def test_youtube_non_latin_titles():
    v = _v("عمرو دياب - تملي معاك", "Amr Diab", 271)
    assert youtube.score(v, "تملي معاك", ["عمرو دياب"], 270) >= youtube.ACCEPT_SCORE


def test_youtube_artist_written_in_another_script():
    """Spotify says "Masayuki Suzuki", YouTube's official channel says "鈴木雅之"."""
    title, artists = "DADDY ! DADDY ! DO ! - From THE FIRST TAKE", ["Masayuki Suzuki", "鈴木愛理"]
    v = _v("DADDY ! DADDY ! DO ! - From THE FIRST TAKE", "鈴木雅之 Official YouTube Channel", 251)
    assert youtube.score(v, title, artists, 251) >= youtube.ACCEPT_SCORE
    # the second listed artist counts too
    assert youtube.score(_v("Get Lucky", "Pharrell Williams", 248), "Get Lucky", ["Daft Punk", "Pharrell Williams"], 248) \
        >= youtube.ACCEPT_SCORE
    # a Latin-script channel naming someone else is still marked down
    assert youtube.score(_v("Get Lucky", "Random Covers", 248), "Get Lucky", ["Daft Punk"], 248) < youtube.ACCEPT_SCORE


@pytest.mark.parametrize("url,vid", [
    ("https://www.youtube.com/watch?v=5NV6Rdv1a3I&list=RD5NV", "5NV6Rdv1a3I"),
    ("https://youtu.be/5NV6Rdv1a3I?si=x", "5NV6Rdv1a3I"),
    ("https://music.youtube.com/watch?v=5NV6Rdv1a3I", "5NV6Rdv1a3I"),
    ("https://m.youtube.com/shorts/5NV6Rdv1a3I", "5NV6Rdv1a3I"),
    ("https://example.com/watch?v=5NV6Rdv1a3I", None),
    ("https://www.youtube.com/watch?v=short", None),
    ("not a url", None),
])
def test_video_id(url, vid):
    assert youtube.video_id(url) == vid


def test_title_from_video():
    assert youtube.title_from_video("Daft+Punk+-+Get+Lucky+(Official+Audio)") == ("Get Lucky", ["Daft Punk"])
    assert youtube.title_from_video("Just+a+title") == ("Just a title", [])


# ---------------------------------------------------------------- Soulseek choice

def _f(name, size=9_000_000, kbps=320, length=248, ext=None, locked=False):
    return {"filename": name, "size": size, "bitRate": kbps, "length": length, "extension": ext, "isLocked": locked}


def test_soulseek_rank():
    responses = [
        {"username": "fast", "hasFreeUploadSlot": True, "queueLength": 0, "uploadSpeed": 3_000_000, "files": [
            _f("@@a\\Music\\Daft Punk\\Random Access Memories\\08 - Get Lucky.mp3"),
            _f("@@a\\Music\\Daft Punk\\Alive\\Get Lucky (Live).mp3"),
        ]},
        {"username": "slow", "hasFreeUploadSlot": False, "queueLength": 40, "uploadSpeed": 50_000, "files": [
            _f("@@b\\Daft Punk - Random Access Memories (2013) [FLAC]\\08. Get Lucky.flac", size=60_000_000, kbps=None),
        ]},
        {"username": "bad", "hasFreeUploadSlot": True, "files": [
            _f("@@c\\Daft Punk\\RAM\\08 - Get Lucky.mp3", kbps=128),               # too low quality
            _f("@@c\\Daft Punk\\RAM\\08 - Get Lucky (Radio Edit).mp3", length=200),  # wrong length
            _f("@@c\\Daft Punk\\RAM\\08 - Get Lucky.m4a", ext="m4a"),              # format not taken
            _f("@@c\\Daft Punk\\RAM\\08 - Get Lucky.flac", locked=True),
        ]},
        {"username": "other", "hasFreeUploadSlot": True, "files": [
            _f("@@d\\Covers\\Get Lucky.mp3"),                                      # nothing says Daft Punk
        ]},
    ]
    title, artists, album = "Get Lucky (feat. Pharrell Williams & Nile Rodgers)", ["Daft Punk"], "Random Access Memories"
    mp3 = soulseek.rank(responses, title, artists, album, 248_000, "mp3")
    assert [c["user"] for c in mp3] == ["fast", "slow"]
    assert mp3[0]["filename"].endswith("08 - Get Lucky.mp3") and mp3[0]["format"] == "mp3"
    flac = soulseek.rank(responses, title, artists, album, 248_000, "flac")
    slow = lambda cands: next(c for c in cands if c["user"] == "slow")  # noqa: E731
    assert slow(flac)["format"] == "flac" and slow(flac)["score"] > slow(mp3)["score"]


def test_soulseek_queries():
    assert soulseek.queries("Get Lucky (feat. Pharrell)", ["Daft Punk"], "Random Access Memories") == [
        "daft punk get lucky", "daft punk random access memories"]


# ---------------------------------------------------------------- files

def test_target_path_and_safe_names():
    p = songs.target_path({"title": 'What? / Why: "Now"', "artists": ["AC/DC"], "album": "Back in Black",
                           "track_number": 3}, "mp3")
    assert p.parts[-3:] == ("AC DC", "Back in Black", "03 - What Why Now.mp3")
    p = songs.target_path({"title": "Song", "artists": [], "album": None}, "flac")
    assert p.parts[-3:] == ("Unknown artist", "Singles", "Song.flac")


def test_mp3_tags_roundtrip(tmp_path):
    from mutagen.id3 import ID3
    f = tmp_path / "x.mp3"
    f.write_bytes(b"\xff\xfb\x90\x00" + b"\x00" * 4000)
    meta = {"title": "Get Lucky", "artists": ["Daft Punk", "Pharrell Williams"], "album_artist": "Daft Punk",
            "album": "Random Access Memories", "track_number": 8, "total_tracks": 13, "disc_number": 1, "year": "2013",
            "isrc": "usqx91300108", "source_url": "https://www.youtube.com/watch?v=5NV6Rdv1a3I", "spotify_id": "sp1"}
    songs.write_tags(f, "mp3", meta, (b"\xff\xd8jpeg", "image/jpeg"))
    t = ID3(f)
    assert t["TIT2"].text == ["Get Lucky"] and t["TPE1"].text == ["Daft Punk", "Pharrell Williams"]
    assert t["TSRC"].text == ["USQX91300108"] and t["TRCK"].text == ["8/13"] and t["TALB"].text == ["Random Access Memories"]
    assert t.getall("APIC")[0].data == b"\xff\xd8jpeg"
    songs.write_tags(f, "mp3", meta | {"title": "Again"}, None)          # re-tag keeps the cover
    t = ID3(f)
    assert t["TIT2"].text == ["Again"] and len(t.getall("APIC")) == 1


# ---------------------------------------------------------------- states shown in the app

def test_job_states():
    now = datetime.now(timezone.utc)
    assert songs.job_state({"status": "searching", "source": "soulseek"})[0] == "searching"
    assert songs.job_state({"status": "downloading", "source": "youtube", "message": None})[0] == "downloading"
    assert songs.job_state({"status": "done", "source": "youtube", "finished_at": now})[0] == "scanning"
    assert songs.job_state({"status": "done", "source": "youtube", "finished_at": now - timedelta(hours=2)})[0] == "imported"
    assert songs.job_state({"status": "not_found", "source": "youtube", "message": "x"}) == ("unavailable", "x")
    assert songs.job_state({"status": "cancelled", "source": "youtube"}) is None


def test_track_state_uses_song_jobs(monkeypatch):
    from app import missing
    jobs = {}
    monkeypatch.setattr(songs, "track_jobs", lambda max_age=10.0: jobs)
    row = {"spotify_id": "t1", "match_status": "missing", "local_exists": False, "album_name": None,
           "artist_names": ["A"]}
    assert missing.track_state(row)[0] == "missing"                     # no job yet: can be downloaded
    jobs["t1"] = {"id": 1, "status": "downloading", "source": "soulseek", "message": "Downloading", "progress": 0.5}
    assert missing.track_state(row) == ("downloading", "Downloading")
    assert missing.state_fields(row | {"song_id": None})["progress"] == 0.5
    row |= {"match_status": "matched", "local_exists": True}
    assert missing.track_state(row)[0] == "in_library"                  # playable always wins
    row |= {"match_status": "missing", "local_exists": False}
    jobs["t1"] = {"id": 1, "status": "not_found", "source": "youtube", "message": "none"}
    assert missing.track_state(row) == ("unavailable", "none")
    jobs["t1"] = {"id": 1, "status": "cancelled", "source": "youtube", "message": "Cancelled."}
    assert missing.track_state(row)[0] == "missing"


def test_settings_validation():
    from app import appsettings
    assert appsettings._valid("song_sources", ["youtube", "soulseek", "youtube", "bogus"]) == ["youtube", "soulseek"]
    assert appsettings._valid("song_sources", ["bogus"]) is None
    assert appsettings._valid("soulseek_prefer", "flac") == "flac"
    assert appsettings._valid("soulseek_prefer", "wav") is None


# ---------------------------------------------------------------- regressions

def test_last_source_ends_the_job_instead_of_looping(monkeypatch):
    """advance() with no sources left must finish the job, not fall back to the settings' order."""
    from app import appsettings
    monkeypatch.setattr(appsettings, "get", lambda k: ["youtube"])
    assert songs.enabled_sources([]) == []
    assert songs.enabled_sources(None) == ["youtube"]
    updates = {}
    monkeypatch.setattr(songs, "_update", lambda jid, **cols: updates.update(cols))
    job = {"id": 6, "source": "youtube", "sources": ["youtube"], "tried": []}
    assert songs.advance(job, "not_found", "No match.") == "not_found"
    assert updates["status"] == "not_found" and len(updates["tried"]) == 1


def test_youtube_errors(monkeypatch):
    monkeypatch.setattr(youtube, "_blocked_until", 0.0)
    e = youtube._error(Exception("ERROR: [youtube] abc: Video unavailable. This video is private"))
    assert not e.temporary and not youtube.blocked()
    e = youtube._error(Exception("ERROR: [youtube] abc: Sign in to confirm your age. This video may be inappropriate"))
    assert not e.temporary and not youtube.blocked()
    e = youtube._error(Exception("ERROR: [youtube] abc: Unable to download webpage: timed out"))
    assert e.temporary and not youtube.blocked()
    e = youtube._error(Exception("ERROR: [youtube] abc: Sign in to confirm you\u2019re not a bot."))
    assert e.temporary and youtube.blocked()


def test_title_from_video():
    assert youtube.title_from_video("Gorillaz - Feel Good Inc. (Official Video)") == ("Feel Good Inc.", ["Gorillaz"])
    assert youtube.title_from_video("Feel Good Inc.", "Gorillaz - Topic") == ("Feel Good Inc.", ["Gorillaz"])
    assert youtube.title_from_video("", None) == ("Untitled", [])


def test_youtube_jobs_wait_while_youtube_is_blocked(monkeypatch):
    monkeypatch.setattr(youtube, "blocked", lambda: True)
    monkeypatch.setattr(songs, "free_bytes", lambda: 10 ** 12)
    monkeypatch.setattr(songs, "enabled_sources", lambda order=None: ["youtube"])
    updates = {}
    monkeypatch.setattr(songs, "_update", lambda jid, **cols: updates.update(cols))
    called = []
    monkeypatch.setattr(youtube, "fetch", lambda *a, **k: called.append(1))
    assert songs.run_step({"id": 1, "source": "youtube", "sources": ["youtube"], "attempts": 1}) == "paused"
    assert updates["status"] == "queued" and "bot" in updates["message"] and not called


def test_fetch_downloads_then_transcodes(monkeypatch, tmp_path):
    """yt-dlp's audio stream goes through FFmpeg; the original stream file is removed."""
    monkeypatch.setattr(youtube, "search", lambda q, n=8: [Video("official000", "Daft Punk - Get Lucky (Official Audio)",
                                                                  "Daft Punk", 249)])

    def fake_download(url, workdir, stem):
        p = workdir / f"{stem}.webm"
        p.write_bytes(b"x" * 100)
        return p, {"title": "Daft Punk - Get Lucky (Official Audio)", "channel": "Daft Punk", "duration": 249,
                   "acodec": "opus"}
    converted = []

    def fake_mp3(src, dest):
        converted.append(src.suffix)
        dest.write_bytes(b"ID3" + b"\0" * 20000)
    monkeypatch.setattr(youtube, "download_audio", fake_download)
    monkeypatch.setattr(youtube, "to_mp3", fake_mp3)
    picks = []
    got = youtube.fetch({"id": 5, "title": "Get Lucky", "artists": ["Daft Punk"], "duration_ms": 248_000}, tmp_path,
                        picks.append)
    assert got.fmt == "mp3" and got.path.exists() and converted == [".webm"]
    assert not (tmp_path / "job-5.webm").exists() and picks[0]["url"].endswith("official000")
    assert got.pick["sourceCodec"] == "opus"


def test_ffmpeg_command_makes_mp3(monkeypatch, tmp_path):
    seen = {}

    class R:
        returncode, stderr = 0, ""

    def fake_run(cmd, **kw):
        seen["cmd"] = cmd
        (tmp_path / "out.mp3").write_bytes(b"\xff\xfb" * 10000)
        return R()
    monkeypatch.setattr(youtube.subprocess, "run", fake_run)
    youtube.to_mp3(tmp_path / "in.webm", tmp_path / "out.mp3")
    cmd = seen["cmd"]
    assert cmd[0] == youtube.FFMPEG and "libmp3lame" in cmd and "-vn" in cmd and cmd[-1].endswith("out.mp3")
