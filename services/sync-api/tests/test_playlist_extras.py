from contextlib import contextmanager

import pytest
from fastapi import HTTPException

from app import playlists
from app.auth import Principal
from app.playlists import Folder, Layout, Removal, SongsBody

me = Principal("panda", False, {"u": "panda", "t": "t", "s": "s"}, "bearer")
friend = Principal("guest", False, {"u": "guest", "t": "t", "s": "s"}, "bearer")


def test_picture_types_are_checked_by_their_bytes():
    assert playlists._mime(b"\xff\xd8\xff\xe0rest") == "image/jpeg"
    assert playlists._mime(b"\x89PNG\r\n\x1a\nrest") == "image/png"
    assert playlists._mime(b"RIFF\0\0\0\0WEBPVP8 ") == "image/webp"
    assert playlists._mime(b"<svg onload=alert(1)>") is None


def test_layout_is_cleaned():
    out = playlists._clean(Layout(
        pins=["sp:liked:me", "folder:f1", "folder:gone", "sp:liked:me"],
        folders=[Folder(id="f1", name="Chill", items=["srv:playlist:a", "srv:playlist:a", "folder:f1"]),
                 Folder(id="f2", name="Gym", items=["srv:playlist:a", "srv:playlist:b"])]))
    assert out["pins"] == ["sp:liked:me", "folder:f1"]                     # duplicates and missing folders dropped
    assert out["folders"][0]["items"] == ["srv:playlist:a"]                # no folders inside folders
    assert out["folders"][1]["items"] == ["srv:playlist:b"]                # a playlist sits in one folder only


def test_layout_limits():
    with pytest.raises(HTTPException) as e:
        playlists._clean(Layout(pins=[f"srv:playlist:{i}" for i in range(5)]))
    assert e.value.status_code == 422
    with pytest.raises(HTTPException):
        playlists._clean(Layout(pins=["bad key with spaces"]))


class FakeDb:
    def __init__(self, collab):
        self.collab = collab

    def execute(self, sql, args=()):
        class R:
            def __init__(self, row): self.row = row
            def fetchone(self): return self.row
        return R({"x": 1} if "playlist_collab" in sql and (args[0], args[1]) in self.collab else None)


def setup(monkeypatch, owner, entries, collab=()):
    calls = []
    fake = FakeDb(set(collab))

    @contextmanager
    def conn():
        yield fake
    monkeypatch.setattr(playlists.db, "conn", conn)
    monkeypatch.setattr(playlists, "_playlist", lambda pid, auth: {"owner": owner, "entry": [{"id": e} for e in entries]})
    monkeypatch.setattr(playlists, "owner_auth", lambda o: {"u": o, "t": "owner", "s": "s"})
    monkeypatch.setattr(playlists.navidrome, "call", lambda ep, auth, params=None, post=False: calls.append((ep, auth["u"], params)) or {})
    return calls


def test_owner_changes_songs_with_their_own_login(monkeypatch):
    calls = setup(monkeypatch, "panda", ["s1", "s2", "s3"])
    out = playlists.change_songs("p1", SongsBody(add=["s9"], remove=[Removal(index=0, id="s1"), Removal(index=2, id="s3")]), me)
    assert out == {"added": 1, "removed": 2}
    ep, who, params = calls[0]
    assert ep == "updatePlaylist" and who == "panda"
    assert ("songIdToAdd", "s9") in params
    assert [v for k, v in params if k == "songIndexToRemove"] == ["2", "0"]   # highest first


def test_others_need_a_collaborative_playlist(monkeypatch):
    setup(monkeypatch, "panda", ["s1"])
    with pytest.raises(HTTPException) as e:
        playlists.change_songs("p1", SongsBody(add=["s9"]), friend)
    assert e.value.status_code == 403


def test_collaborators_change_songs_as_the_owner(monkeypatch):
    calls = setup(monkeypatch, "panda", ["s1"], collab=[("p1", "panda")])
    playlists.change_songs("p1", SongsBody(add=["s9"]), friend)
    assert calls[0][1] == "panda"


def test_stale_removals_are_refused(monkeypatch):
    calls = setup(monkeypatch, "panda", ["s1", "s2"])
    with pytest.raises(HTTPException) as e:
        playlists.change_songs("p1", SongsBody(remove=[Removal(index=1, id="s1")]), me)
    assert e.value.status_code == 409 and not calls
