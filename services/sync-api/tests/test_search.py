"""Spotify-style search: catalog only, the same song/album once, pages of 10 fetched together."""
from app import catalog
from app.library import dedupe_albums, dedupe_artists, dedupe_tracks, only_relevant, relevant


def tr(i, title, artist="Gorillaz", playable=False):
    return {"spotifyId": i, "title": title, "artists": [artist], "playable": playable, "liked": False}


def test_remasters_and_features_are_the_same_song():
    out = dedupe_tracks([
        tr("1", "Feel Good Inc."),
        tr("2", "Feel Good Inc. - 2011 Remaster"),
        tr("3", "Feel Good Inc. (feat. De La Soul)", playable=True),
        tr("4", "Feel Good Inc.", artist="Some Cover Band"),
        tr("5", "Feel Good Inc. - Live"),
    ])
    # the playable version replaces the first one, in the first one's place; covers and live stay
    assert [t["spotifyId"] for t in out] == ["3", "4", "5"]


def test_album_editions_show_once():
    def al(i, name, playable=0, artist="Gorillaz"):
        return {"spotifyId": i, "name": name, "artists": [artist], "playableTracks": playable}
    out = dedupe_albums([al("a", "Demon Days"), al("b", "Demon Days (Deluxe Edition)", playable=3),
                         al("c", "Demon Days - Single"), al("d", "Plastic Beach"), al("e", "Demon Days", artist="Other")])
    # another artist's album with the same name is a repeat too
    assert [a["spotifyId"] for a in out] == ["b", "d"]


def test_spotifys_unrelated_padding_is_dropped():
    q = "bohemian rhapsody"
    assert relevant(q, "Bohemian Rhapsody - Live Aid", "Queen", "A Night At The Opera")
    assert relevant(q, "I Want To Break Free", "Queen", "Bohemian Rhapsody (The Original Soundtrack)")  # by album
    assert not relevant(q, "RODBELIK", "Ktyb", "GAGA")
    assert not relevant(q, "SECRET", "4lfa", "SECRET")
    assert relevant("bohemain rapsody", "Bohemian Rhapsody", "Queen")  # typos
    assert relevant("feel good inc", "I Feel Good", "Jah Love")
    assert not relevant("feel good inc", "squabble up", "Kendrick Lamar", "GNX")
    assert relevant("usseewa", "うっせぇわ", "Ado")  # another script: Spotify matched a transliteration
    assert not relevant("feel good inc", "夢心地", "Someone", rank=5)  # ...but not far down the list
    q = "billie eilish birds of a feather"
    assert relevant(q, "BLUE", "Billie Eilish", "HIT ME HARD AND SOFT")
    assert relevant(q, "Birds of a Feather - vocal", "Party Tyme")
    assert not relevant(q, "Two Birds", "Regina Spektor", "Far")
    assert not relevant(q, "Abda Bill", "Ktyb", "Mixtape, Vol. 2")
    assert not relevant(q, "The Nerve", "Sideshow Tylt, Choice", "2 of a kind")
    assert not relevant(q, "millies", "fantumm", "millies")
    assert relevant("ado", "Fluorescent Adolescent", "Arctic Monkeys")
    assert relevant("daft punk", "Starboy", "The Weeknd, Daft Punk")
    assert relevant("billie eilish birds of a feather", "Billie Eilish", any_word=True)  # artist cards
    assert not relevant("billie eilish birds of a feather", "Drake", any_word=True)
    assert relevant("beyonce", "Halo", "Beyoncé")


def test_filter_never_empties_the_results():
    items = [{"t": "Zzz"}, {"t": "Yyy"}]
    assert only_relevant("abc", items, lambda i: (i["t"],)) == items
    assert only_relevant("zzz", items, lambda i: (i["t"],)) == [{"t": "Zzz"}]


def test_artists_with_the_same_name_show_once():
    out = dedupe_artists([{"name": "Ado", "spotifyId": "1"}, {"name": "ADO", "spotifyId": "2"}, {"name": "Adoy", "spotifyId": "3"}])
    assert [a["spotifyId"] for a in out] == ["1", "3"]


def test_catalog_search_fetches_pages_together(monkeypatch):
    calls = []

    def fake_get(path, params):
        calls.append(params)
        n = params["offset"]
        items = [{"id": f"t{n + k}"} for k in range(10 if n < 30 else 4)]
        out = {"tracks": {"items": items, "total": 34}}
        if "album" in params["type"]:
            out["albums"] = {"items": [{"id": "al1"}]}
            out["artists"] = {"items": [{"id": "ar1"}]}
        return out

    monkeypatch.setattr(catalog, "_get", fake_get)
    monkeypatch.setattr(catalog, "store_tracks", lambda ts, album=None: [t["id"] for t in ts])
    monkeypatch.setattr(catalog, "_upsert_album", lambda c, a: a["id"])
    monkeypatch.setattr(catalog, "_upsert_artist", lambda c, a: a["id"])

    class FakeConn:
        def __enter__(self): return self
        def __exit__(self, *a): return False
    monkeypatch.setattr(catalog.db, "conn", lambda: FakeConn())
    catalog._cache.clear()

    first = catalog.search("q", offset=0, pages=2)
    assert first["tracks"] == [f"t{i}" for i in range(20)]
    assert first["albums"] == ["al1"] and first["artists"] == ["ar1"]
    assert first["next"] == 20
    assert sorted(p["offset"] for p in calls) == [0, 10]
    assert {p["limit"] for p in calls} == {catalog.SEARCH_PAGE}

    last = catalog.search("q", offset=20, pages=2)
    assert last["tracks"] == [f"t{i}" for i in range(20, 34)]
    assert last["next"] is None


def _no_db(monkeypatch):
    class FakeConn:
        def __enter__(self): return self
        def __exit__(self, *a): return False
    monkeypatch.setattr(catalog.db, "conn", lambda: FakeConn())
    monkeypatch.setattr(catalog, "store_tracks", lambda ts, album=None: [t["id"] for t in ts])
    monkeypatch.setattr(catalog, "_upsert_album", lambda c, a: a["id"])
    monkeypatch.setattr(catalog, "_upsert_artist", lambda c, a: a["id"])
    catalog._cache.clear()


def test_search_returns_peoples_playlists(monkeypatch):
    _no_db(monkeypatch)

    def fake_get(path, params):
        assert "playlist" in params["type"]
        return {"tracks": {"items": [], "total": 0},
                "playlists": {"items": [None, {"id": "p1", "name": "ADO PLAYLIST", "images": [{"url": "img"}],
                                               "owner": {"id": "u1", "display_name": "Deadlynx"}, "items": {"total": 442}}]}}
    monkeypatch.setattr(catalog, "_get", fake_get)
    out = catalog.search("ado", pages=1)
    assert out["playlists"] == [{"spotifyId": "p1", "name": "ADO PLAYLIST", "description": None, "owner": "Deadlynx",
                                 "image": "img", "total": 442, "source": "catalog", "contentsAvailable": True}]
    assert relevant("ado", "ADO PLAYLIST", "Deadlynx", any_word=True)


def test_playlist_reads_every_page_in_order_and_skips_episodes(monkeypatch):
    _no_db(monkeypatch)

    def fake_get(path, params=None):
        if path == "/playlists/p1":
            return {"id": "p1", "name": "Mix", "owner": {"display_name": "Sam"}, "items": {"total": 120}}
        n = params["offset"]
        items = [{"item": {"id": f"t{n + k}", "type": "track"}} for k in range(min(50, 120 - n))]
        if n == 0:
            items[1] = {"item": {"id": "e1", "type": "episode"}}
            items[2] = {"item": {"id": "t0", "type": "track"}}        # the same song twice: shown once
        return {"items": items}
    monkeypatch.setattr(catalog, "_get", fake_get)
    out = catalog.playlist("p1")
    assert out["name"] == "Mix" and out["owner"] == "Sam" and out["skipped"] == 1 and not out["partial"]
    assert out["tracks"][:3] == ["t0", "t3", "t4"] and out["tracks"][-1] == "t119" and len(out["tracks"]) == 118


def test_closed_playlists_explain_why(monkeypatch):
    _no_db(monkeypatch)

    def fake_get(path, params=None):
        raise catalog.CatalogError('Spotify said 404: {"error": "not found"}')
    monkeypatch.setattr(catalog, "_get", fake_get)
    import pytest
    with pytest.raises(catalog.CatalogError, match="private"):
        catalog.playlist("37i9dQZF1DX")
