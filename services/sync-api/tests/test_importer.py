"""Importer integration test against a real Postgres with a fake Spotify client.

Run with:  TEST_DATABASE_URL=postgresql://user:pw@host/db_test pytest
The database is wiped, so never point this at the real one.
"""
import os

import pytest

DSN = os.environ.get("TEST_DATABASE_URL")
pytestmark = pytest.mark.skipif(not DSN, reason="TEST_DATABASE_URL not set")

ME = "me_user"


def track(tid, title, artist="Artist A", isrc=None, album=None, **extra):
    t = {"id": tid, "type": "track", "name": title, "artists": [{"id": "ar1", "name": artist}],
         "duration_ms": 200000, "disc_number": 1, "track_number": 1, "explicit": False,
         "external_ids": {"isrc": isrc} if isrc else {}}
    if album is not False:
        t["album"] = album or {"id": "al1", "name": "Album One", "artists": [{"name": artist}],
                               "images": [{"url": "http://img/1"}], "external_ids": {"upc": "0001"}}
    t.update(extra)
    return t


class FakeClient:
    def __init__(self, data):
        self.data = data
        self.calls = 0
        self.fetched = []

    def get(self, url, params=None):
        self.calls += 1
        return {"id": ME}

    def paginate(self, url, params=None, key=None):
        self.calls += 1
        self.fetched.append(url)
        FakeClient.last_fetched = self.fetched
        if url not in self.data:
            from app.spotify.client import SpotifyError
            raise SpotifyError(403, url, "forbidden")
        yield from self.data[url]


@pytest.fixture()
def database(monkeypatch):
    monkeypatch.setenv("DATABASE_URL", DSN)
    monkeypatch.setenv("SPOTIFY_CLIENT_ID", "x")
    monkeypatch.setenv("PUBLIC_URL", "https://example")
    monkeypatch.setenv("TOKEN_ENCRYPTION_KEY", "A" * 43 + "=")
    import psycopg
    with psycopg.connect(DSN, autocommit=True) as c:
        c.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public;")
    from app import db
    db.init(DSN)
    yield db
    db.close()


def library(playlist_items, liked, snapshot="s1"):
    return {
        "/me/playlists": [
            {"id": "pl_mine", "name": "Mine", "owner": {"id": ME}, "snapshot_id": snapshot, "items": {"total": 3}},
            {"id": "pl_other", "name": "Someone else's", "owner": {"id": "other"}, "snapshot_id": "x"},
        ],
        "/playlists/pl_mine/items": playlist_items,
        "/me/tracks": liked,
        "/me/albums": [{"added_at": "2024-01-01T00:00:00Z", "album": {
            "id": "al2", "name": "Saved Album", "artists": [{"name": "Artist B"}], "total_tracks": 1,
            "tracks": {"items": [track("t9", "Album Song", "Artist B", album=False)], "next": None}}}],
        "/me/following": [{"id": "ar1", "name": "Artist A", "genres": ["pop"]}],
    }


def test_full_import_and_incremental(database):
    from app.spotify.importer import Importer, Stats

    items = [
        {"added_at": "2024-01-01T00:00:00Z", "item": track("t1", "Song One", isrc="ISRC1")},
        {"added_at": "2024-01-02T00:00:00Z", "item": {"id": "ep1", "type": "episode", "name": "Podcast"}},
        {"added_at": "2024-01-03T00:00:00Z", "track": track("t2", "Song Two (feat. X)")},  # old key still handled
        {"added_at": "2024-01-04T00:00:00Z", "item": {"id": None, "is_local": True, "name": "local.mp3"}},
    ]
    liked = [{"added_at": "2024-02-01T00:00:00Z", "track": track("t1", "Song One", isrc="ISRC1")}]

    stats = Stats()
    Importer(FakeClient(library(items, liked)), ME, stats).run()
    assert stats.errors == []
    assert stats.playlists_changed == 1 and stats.playlists_metadata_only == 1
    assert stats.skipped_items == 2 and stats.playlist_items == 2
    assert stats.liked_total == 1 and stats.saved_albums == 1 and stats.followed_artists == 1

    with database.conn() as c:
        rows = c.execute("SELECT position, track_id FROM spotify_playlist_tracks "
                         "WHERE playlist_id='pl_mine' ORDER BY position").fetchall()
        assert [(r["position"], r["track_id"]) for r in rows] == [(0, "t1"), (1, "t2")]
        assert c.execute("SELECT isrc FROM spotify_tracks WHERE spotify_id='t1'").fetchone()["isrc"] == "ISRC1"
        assert c.execute("SELECT norm_key FROM spotify_tracks WHERE spotify_id='t2'").fetchone()["norm_key"] \
            == "artist a|song two"
        t9 = c.execute("SELECT album_id, album_name FROM spotify_tracks WHERE spotify_id='t9'").fetchone()
        assert t9 == {"album_id": "al2", "album_name": "Saved Album"}
        other = c.execute("SELECT contents_available, contents_status, contents_error FROM spotify_playlists "
                          "WHERE spotify_id='pl_other'").fetchone()
        assert other["contents_available"] is False
        # a followed playlist is requested (not skipped because of its owner), and the refusal is explained
        assert other["contents_status"] == "forbidden" and "HTTP 403" in other["contents_error"]
        mine = c.execute("SELECT contents_status, contents_error, skipped_items FROM spotify_playlists "
                         "WHERE spotify_id='pl_mine'").fetchone()
        assert mine["contents_status"] == "partial" and mine["skipped_items"] == 2
        assert "local file" in mine["contents_error"] and "podcast episode" in mine["contents_error"]
    assert "/playlists/pl_other/items" in FakeClient.last_fetched

    # Same snapshot -> playlist items are not fetched again.
    client = FakeClient(library(items, []))
    stats = Stats()
    Importer(client, ME, stats).run()
    assert "/playlists/pl_mine/items" not in client.fetched
    assert stats.playlists_unchanged == 1 and stats.liked_removed == 1

    # New snapshot + reordered -> replaced in the new order; a vanished playlist is flagged deleted.
    data = library([{"item": track("t2", "Song Two")}, {"item": track("t1", "Song One")}], [], snapshot="s2")
    data["/me/playlists"] = data["/me/playlists"][:1]
    Importer(FakeClient(data), ME, Stats()).run()
    with database.conn() as c:
        rows = c.execute("SELECT track_id FROM spotify_playlist_tracks WHERE playlist_id='pl_mine' "
                         "ORDER BY position").fetchall()
        assert [r["track_id"] for r in rows] == ["t2", "t1"]
        # ISRC learned earlier is not wiped by a later object without external_ids
        assert c.execute("SELECT isrc FROM spotify_tracks WHERE spotify_id='t1'").fetchone()["isrc"] == "ISRC1"
        assert c.execute("SELECT deleted FROM spotify_playlists WHERE spotify_id='pl_other'").fetchone()["deleted"]
